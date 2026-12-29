package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
import android.os.PowerManager
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.CardioIntervals
import dev.kyungmin.watchcoach.core.CardioPace
import dev.kyungmin.watchcoach.core.LiveCardioPace
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.ClimbMeter
import dev.kyungmin.watchcoach.core.LiveStairs
import dev.kyungmin.watchcoach.core.StairPath

/** Live cardio sensors and development trace inputs for the current timed exercise. Heart rate stays with the workout owner. */
internal class CardioSensors(private val owner: WearWorkoutService, private val sensors: SensorManager) {
    private val store = CardioStore(owner)
    private val registered = mutableListOf<Sensor>()
    private var session: CardioSession? = null
    private var counterBase: Int? = null
    private var trace: CardioTrace? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var checkpointAt = 0L
    private var climb = ClimbMeter()
    private var path = StairPath()
    private var pace: CardioIntervals.Live? = null
    private var paceSentAt = -1L
    private var sentStairs = 0
    private var stairsSentAt = 0L

    /** Watch 0.2.49 and older saved a running attempt with its steps but without the time since it started; [savedAtMs] closes it. */
    fun restore(encoded: String, savedAtMs: Long?) {
        val saved = CardioSession.decode(encoded)
        session = saved.pause(savedAtMs ?: saved.runningSince ?: 0L)
    }

    /** The times go with the steps counted up to now, or a restart would spread those steps over a shorter time. */
    fun saved(): String? = session?.pause(SystemClock.elapsedRealtime())?.encode()
    fun live() = session?.record(SystemClock.elapsedRealtime())

    fun update(settings: CardioSettings) {
        val current = session?.takeIf { it.settings.machine == settings.machine } ?: return
        if (current.settings == settings) return
        val now = SystemClock.elapsedRealtime()
        trace?.settings(current.elapsed(now), settings)
        val changedPace = settings.paceValue != current.settings.paceValue
        session = current.accruePace(now).copy(settings = settings,
            paceValue = if (changedPace) settings.paceValue else current.paceValue,
            paceCadence = if (changedPace) null else current.paceCadence)
        if (changedPace && settings.livePace) {
            pace = CardioIntervals.Live(settings)
            sendPace(now)
        }
    }

    fun syncElapsed(elapsedMs: Long) {
        val current = session ?: return
        // A clock correction is not a new sensor registration. Samples taken before
        // the correction can still arrive in a batch, and measured time stays local.
        val runningMs = current.elapsed(SystemClock.elapsedRealtime()) - current.elapsedMs
        session = current.copy(elapsedMs = elapsedMs.coerceAtLeast(0L) - runningMs)
    }

    fun start(settings: CardioSettings, sessionId: String, setId: String, attemptId: String, elapsedMs: Long) {
        if (session?.runningSince != null && session?.id == attemptId) {
            syncElapsed(elapsedMs)
            return
        }
        if (runCatching { java.util.UUID.fromString(attemptId).toString() }.getOrNull() != attemptId) return
        if (session?.id != attemptId) session = store.suspended(sessionId, setId, attemptId)
        val now = SystemClock.elapsedRealtime()
        val weight = WatchHomeStore(owner).overview()?.optDouble("weightKg")?.takeIf { it in 1.0..300.0 } ?: 70.0
        val prior = session?.takeIf { it.id == attemptId }
        if (prior == null) {
            pace = null
            paceSentAt = -1L
        } else {
            update(settings)
        }
        session = (session?.takeIf { it.id == attemptId } ?: CardioSession(settings, weight, (System.currentTimeMillis() - elapsedMs).coerceAtLeast(1),
            null, attemptId, elapsedMs = elapsedMs, measuredMs = 0L)).copy(settings = settings, elapsedMs = elapsedMs, runningSince = now, paceSince = now)
        checkpointAt = now
        registerSteps(settings.machine)
        climb = ClimbMeter() // height changed during a pause is not part of it
        if (settings.machine == CardioMachine.STAIRWELL && register(preferred(Sensor.TYPE_PRESSURE), SensorManager.SENSOR_DELAY_NORMAL)) {
            session = session?.climb(0.0)
            path = StairPath()
            if (session?.steps != null) session = session?.let { it.copy(stairs = it.stairs ?: LiveStairs(it.id)) }
            sendStairs()
        }
        if (settings.livePace && register(preferred(Sensor.TYPE_ACCELEROMETER), 40_000, 1_000_000)) {
            val current = requireNotNull(session)
            pace = pace ?: CardioIntervals.Live(settings, current.paceValue)
            session = current.copy(pace = current.pace ?: CardioPace())
            sendPace(now)
        }
        if (!BuildConfig.STORE_BUILD) {
            trace = CardioTrace(owner, attemptId).also { it.settings(elapsedMs, settings) }
            if (registered.none { it.type == Sensor.TYPE_ACCELEROMETER })
                register(sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), 40_000)
            register(sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE), 40_000)
        }
        if (registered.any { !it.isWakeUpSensor }) {
            wakeLock = owner.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "watchcoach:cardio").apply {
                    acquire(6 * 60 * 60 * 1000L)
                }
        }
    }

    private fun register(sensor: Sensor?, period: Int, latency: Int = 0): Boolean {
        if (sensor == null || !sensors.registerListener(owner, sensor, period, latency)) return false
        registered.add(sensor)
        return true
    }

    private fun preferred(type: Int) = sensors.getDefaultSensor(type, true) ?: sensors.getDefaultSensor(type)

    private fun registerSteps(machine: CardioMachine) {
        if (machine == CardioMachine.BIKE ||
            owner.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return
        val counter = register(preferred(Sensor.TYPE_STEP_COUNTER), SensorManager.SENSOR_DELAY_NORMAL)
        if (counter || register(preferred(Sensor.TYPE_STEP_DETECTOR), SensorManager.SENSOR_DELAY_NORMAL))
            session = session?.let { it.copy(steps = it.steps ?: 0) }
        // the counter reports late and in lumps; the detector gives each step its own time
        if (counter && (!BuildConfig.STORE_BUILD || machine == CardioMachine.STAIRWELL))
            register(preferred(Sensor.TYPE_STEP_DETECTOR), SensorManager.SENSOR_DELAY_NORMAL)
    }

    /** The step permission was given while this cardio is already running. */
    fun startSteps() {
        val current = session?.takeIf { it.runningSince != null } ?: return
        if (registered.any { it.type == Sensor.TYPE_STEP_COUNTER || it.type == Sensor.TYPE_STEP_DETECTOR }) return
        registerSteps(current.settings.machine)
        if (current.settings.machine == CardioMachine.STAIRWELL && registered.any { it.type == Sensor.TYPE_PRESSURE } && session?.steps != null) {
            session = session?.let { it.copy(stairs = it.stairs ?: LiveStairs(it.id)) }
            sendStairs()
        }
    }

    private fun sendPace(now: Long) {
        val current = session?.takeIf { it.pace != null } ?: return
        paceSentAt = now
        if (!store.supportsPace()) return
        owner.sendPace(LiveCardioPace(current.id, current.settings.machine, current.settings.paceValue,
            current.paceValue, System.currentTimeMillis()))
    }

    private fun motion(current: CardioSession, at: Long, values: FloatArray) {
        trace?.motion(current.elapsed(at), values)
        val live = pace ?: return
        if (current.pace == null) return
        val now = SystemClock.elapsedRealtime()
        if (live.sample(at, values[0], values[1], values[2])) {
            session = current.accruePace(now).copy(paceValue = live.value, paceCadence = live.cadence)
            if (current.paceValue != live.value) sendPace(now)
        }
        // An unchanged reading recovers from a lost live message or a late heartbeat without a new timer.
        if (paceSentAt < 0 || now - paceSentAt >= PACE_REFRESH_MS) sendPace(now)
    }

    /** The steps so far, whole: also sent when the phone asks where the workout is. */
    fun sendStairs() {
        val stairs = session?.stairs ?: return
        sentStairs = stairs.total
        stairsSentAt = SystemClock.elapsedRealtime()
        owner.sendStairs(stairs)
    }

    private fun stairs(ways: List<Int>) {
        session = session?.let { it.copy(stairs = it.stairs?.plus(ways)) }
        val total = session?.stairs?.total ?: return
        if (total > sentStairs && SystemClock.elapsedRealtime() - stairsSentAt >= STAIRS_EVERY_MS) sendStairs()
    }

    fun pause() {
        if (session?.runningSince != null && session?.stairs != null) {
            stairs(path.finish())
            if ((session?.stairs?.total ?: 0) > sentStairs) sendStairs()
        }
        registered.forEach { sensors.unregisterListener(owner, it) }
        registered.clear()
        trace?.close()
        trace = null
        counterBase = null
        pace?.gap()
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        session = session?.pause(SystemClock.elapsedRealtime())
    }

    fun finish(sessionId: String, setId: String, attemptId: String, completed: Boolean) {
        val current = session ?: return
        pause()
        val paused = requireNotNull(session)
        if (completed && current.id == attemptId && sessionId.isNotEmpty() && setId.isNotEmpty()) store.queue(sessionId, setId, paused)
        session = null
        pace = null
    }

    fun suspend(sessionId: String, setId: String, attemptId: String) {
        if (session?.id != attemptId || sessionId.isEmpty() || setId.isEmpty()) return
        pause()
        store.suspend(sessionId, setId, requireNotNull(session))
        session = null
        pace = null
    }

    fun finishSuspensions(sessionId: String, doneAttempts: Set<String>, terminal: Boolean) =
        store.finishSuspensions(sessionId, doneAttempts, terminal)

    fun resumeAfterMissedSwitch(settings: CardioSettings, sessionId: String, setId: String, attemptId: String, elapsedMs: Long) {
        // The latest command excludes a gap this watch did not see. Its aggregate cannot distinguish exercise from gap.
        // Keep the last segment we actually saw end and let the phone fill in the unobserved active time.
        pause()
        session = null
        pace = null
        start(settings, sessionId, setId, attemptId, elapsedMs)
    }

    fun heart(timestampNs: Long, bpm: Int) {
        val current = session ?: return
        val since = current.runningSince ?: return
        val at = timestampNs / 1_000_000L
        if (at < since || bpm !in 20..240) return
        trace?.heart(current.elapsed(at), bpm)
        session = current.sample(false, bpm)
    }

    fun sample(event: SensorEvent) {
        val current = session ?: return
        val since = current.runningSince ?: return
        val at = event.timestamp / 1_000_000L
        if (at < since) {
            // TYPE_STEP_COUNTER delivers its cached total on registration with the timestamp of
            // the last step before start/resume; record it as the baseline without adding steps.
            if (event.sensor.type == Sensor.TYPE_STEP_COUNTER) {
                val count = event.values.firstOrNull()?.takeIf { it.isFinite() && it >= 0f }?.toInt() ?: return
                if (counterBase == null || count > counterBase!!) counterBase = count
            }
            return
        }
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> motion(current, at, event.values)
            Sensor.TYPE_GYROSCOPE -> trace?.rotation(current.elapsed(at), event.values)
            Sensor.TYPE_PRESSURE -> event.values.firstOrNull()?.let {
                trace?.pressure(current.elapsed(at), it)
                session = current.climb(climb.feed(at, it))
                if (current.stairs != null) stairs(path.pressure(at, it))
            }
            Sensor.TYPE_STEP_DETECTOR -> {
                trace?.step(current.elapsed(at))
                if (registered.none { it.type == Sensor.TYPE_STEP_COUNTER }) session = current.sample(true, null)
                if (current.stairs != null) stairs(path.steps(at))
            }
            Sensor.TYPE_STEP_COUNTER -> {
                val count = event.values.firstOrNull()?.takeIf { it.isFinite() && it >= 0f }?.toInt() ?: return
                val previous = counterBase
                counterBase = count
                if (previous != null && count >= previous) {
                    session = current.copy(steps = (current.steps ?: 0) + count - previous)
                    if (current.stairs != null && registered.none { it.type == Sensor.TYPE_STEP_DETECTOR })
                        stairs(path.steps(at, count - previous))
                }
            }
        }
        if (at - checkpointAt >= 10_000L) {
            checkpointAt = at
            trace?.flush()
            owner.checkpointCardio()
        }
    }

    private companion object {
        const val STAIRS_EVERY_MS = 1_000L
        const val PACE_REFRESH_MS = 15_000L
    }
}
