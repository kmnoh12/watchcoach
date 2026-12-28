package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioCommand

class CardioService : Service(), SensorEventListener {
    private val store by lazy { CardioStore(this) }
    private val notifier by lazy { WearForegroundNotifier(this, 4103) }
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())
    private val tracker = WearHeartRateTracker()
    private var session: CardioSession? = null
    private var pulse = 0
    private var registered = false
    private var counterBase: Int? = null
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var lastSaved = 0L
    private val checkpoint = Runnable { persist(); trace?.flush() }
    private var trace: CardioTrace? = null
    private var countingByTotal = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        notifier.createChannel()
        notifier.enterForeground(false)
        val current = session ?: store.current()
        if (current == null || current.editing) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val now = SystemClock.elapsedRealtime()
        val command = intent?.getStringExtra("control")?.let(CardioCommand::decode)
        session = when {
            command != null -> current.apply(command, now)
            intent?.action == PAUSE -> current.pause(now).copy(watchSequence = current.watchSequence + 1)
            intent?.action == RESUME -> current.resume(now).copy(watchSequence = current.watchSequence + 1)
            intent?.action == FINISH -> current.finish(now).copy(watchSequence = current.watchSequence + 1)
            else -> current
        }
        if (intent?.action == REFRESH_SENSORS) unregister()
        if (session?.runningSince != null) register() else unregister()
        if (!persist()) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        session?.takeIf { it.revision > 0 }?.let(store::sendState)
        if (session?.editing == true) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun register() {
        if (registered) return
        registered = true
        var needsWakeLock = false
        if (checkSelfPermission(Manifest.permission.BODY_SENSORS) == PackageManager.PERMISSION_GRANTED) {
            val heart = sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE, true)
                ?: sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE)
            if (heart != null && sensors.registerListener(this, heart, SensorManager.SENSOR_DELAY_NORMAL)) {
                needsWakeLock = !heart.isWakeUpSensor
            }
        }
        if (session?.settings?.machine != CardioMachine.BIKE &&
            checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED) {
            // The counter is a hardware running total, so late or skipped events lose nothing.
            // The per-step detector drops steps on the wrist and is only the fallback.
            val step = sensors.getDefaultSensor(Sensor.TYPE_STEP_COUNTER, true)
                ?: sensors.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
                ?: sensors.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR, true)
                ?: sensors.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
            countingByTotal = step?.type == Sensor.TYPE_STEP_COUNTER
            if (step != null && sensors.registerListener(this, step, SensorManager.SENSOR_DELAY_NORMAL)) {
                needsWakeLock = needsWakeLock || !step.isWakeUpSensor
                session = session?.let { it.copy(steps = it.steps ?: 0) }
            }
        }
        // Raw wrist motion for the interval estimate: development build, treadmills only.
        val running = session
        if (!BuildConfig.STORE_BUILD && running?.settings?.treadmill == true) {
            trace = CardioTrace(this, running.id)
            val motion = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (motion != null && sensors.registerListener(this, motion, 40_000)) needsWakeLock = true
            // The interval estimate still wants the time of each step.
            if (countingByTotal) sensors.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
                ?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        }
        if (needsWakeLock) {
            val power = getSystemService(android.os.PowerManager::class.java)
            wakeLock = power.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "watchcoach:cardio").apply {
                acquire(6 * 60 * 60 * 1000L)
            }
        }
    }

    private fun unregister() {
        sensors.unregisterListener(this)
        trace?.close()
        trace = null
        registered = false
        counterBase = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        tracker.resetAll()
        pulse = 0
        latestPulse = 0
    }

    override fun onSensorChanged(event: SensorEvent) {
        val current = session ?: return
        val since = current.runningSince ?: return
        if (event.timestamp / 1_000_000 < since) return
        val at = current.elapsed(event.timestamp / 1_000_000)
        if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            trace?.motion(at, event.values)
            if (!handler.hasCallbacks(checkpoint)) handler.postDelayed(checkpoint, 10_000)
            return
        }
        when (event.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> {
                trace?.step(at)
                if (!countingByTotal) session = current.sample(true, null)
            }
            Sensor.TYPE_STEP_COUNTER -> {
                val count = event.values[0].toInt()
                val previous = counterBase
                counterBase = count
                if (previous != null && count >= previous) session = current.copy(steps = (current.steps ?: 0) + count - previous)
            }
            Sensor.TYPE_HEART_RATE -> {
                val result = tracker.processSample(pulse, event.values.firstOrNull(), event.accuracy, event.timestamp,
                    SystemClock.elapsedRealtimeNanos(), current.id, "WORKING")
                pulse = result.heartRate
                latestPulse = pulse
                lastPulseAt = SystemClock.elapsedRealtime()
                if (result.phonePayload != null) {
                    trace?.heart(at, pulse)
                    session = current.sample(false, pulse)
                }
                if (result.restartRaw != null) {
                    sensors.unregisterListener(this, event.sensor)
                    sensors.registerListener(this, event.sensor, SensorManager.SENSOR_DELAY_NORMAL)
                }
            }
        }
        live = session
        if (!handler.hasCallbacks(checkpoint)) {
            handler.postDelayed(checkpoint, (lastSaved + 10_000 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        }
    }

    private fun persist(): Boolean {
        handler.removeCallbacks(checkpoint)
        val snapshot = session ?: return false
        if (!store.persist(snapshot)) return false
        lastSaved = SystemClock.elapsedRealtime()
        live = session
        sendBroadcast(Intent(STATE).setPackage(packageName))
        return true
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onDestroy() {
        handler.removeCallbacks(checkpoint)
        unregister()
        session?.takeUnless { it.editing }?.let { store.persist(it) }
        live = null
        notifier.stopForeground()
        super.onDestroy()
    }

    companion object {
        const val STATE = "dev.kyungmin.watchcoach.CARDIO_STATE"
        const val PAUSE = "pause"
        const val RESUME = "resume"
        const val FINISH = "finish"
        const val REFRESH_SENSORS = "refresh_sensors"
        private var latestPulse = 0
        private var lastPulseAt = 0L
        internal var live: CardioSession? = null
            private set
        fun pulse() = if (SystemClock.elapsedRealtime() - lastPulseAt < 15_000) latestPulse else 0
    }
}
