package dev.kyungmin.watchcoach.phone

import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.TwoDeviceSimulationTest.Broken
import dev.kyungmin.watchcoach.phone.TwoDeviceSimulationTest.Do
import dev.kyungmin.watchcoach.phone.TwoDeviceSimulationTest.Step
import dev.kyungmin.watchcoach.phone.ui.SetField
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
import dev.kyungmin.watchcoach.wear.WearCommandService
import dev.kyungmin.watchcoach.wear.WearWorkoutService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** The emulator relay is where both apps hand over a message; here it goes into the simulated link. */
@Implements(EmulatorBridgeClient::class)
class LinkedBridge {
    @Implementation fun start() = Unit
    @Implementation fun stop() = Unit
    @Implementation fun send(path: String, payload: String): Boolean { sink?.invoke(path, payload); return true }
    companion object { var sink: ((String, String) -> Unit)? = null }
}

/** No Play services: both apps then use only the relay. */
@Implements(Wearable::class)
class NoWearable {
    companion object {
        var offlineNodes = false
        @JvmStatic @Implementation fun getNodeClient(context: Context): com.google.android.gms.wearable.NodeClient {
            check(offlineNodes) { "no data layer" }
            return object : com.google.android.gms.wearable.NodeClient(context, com.google.android.gms.common.api.GoogleApi.Settings.DEFAULT_SETTINGS) {
                override fun getConnectedNodes() = com.google.android.gms.tasks.Tasks.forResult(emptyList<com.google.android.gms.wearable.Node>())
                override fun getLocalNode() = error("offline")
                override fun getCompanionPackageForNode(nodeId: String) = error("offline")
                override fun getNodeId(nodeId: String) = error("offline")
            }
        }
        @JvmStatic @Implementation fun getMessageClient(context: Context): com.google.android.gms.wearable.MessageClient = error("no data layer")
        @JvmStatic @Implementation fun getDataClient(context: Context): com.google.android.gms.wearable.DataClient = error("no data layer")
    }
}

/**
 * Random workouts over the real phone (screen actions, services, stores) and the real watch service. They share one virtual
 * clock and a link that delays, repeats, loses and reorders messages; either process can die. Whenever the link has been
 * good for a while both devices must agree, and nothing done may be lost, repeated or passed over.
 *
 * SIM_SEEDS=100-200 runs other seeds and SIM_OUT=<file> writes each failure with its shortest sequence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["dev.kyungmin.watchcoach"], shadows = [LinkedBridge::class, NoWearable::class])
class TwoDeviceSimulationTest {
    enum class Do { START, START_BY_CHECK, START_ON_WATCH, REP, SET, CHECK, UNCHECK, ADD, DELETE, UNDO, DELETE_EXERCISE, MOVE, CHAIN, PAGE, PAUSE, SKIP,
        LONGER, SHORTER, EDIT, WATCH_FINISH, WATCH_PAUSE, WATCH_SKIP, WATCH_LONGER, WATCH_SHORTER, WATCH_EDIT, WATCH_OPEN, WAIT, LINK_OFF, LINK_ON,
        KILL_WATCH, KILL_PHONE, SETTLE, FINISH, WEIGHT, OTHER_SIDE }
    data class Step(val what: Do, val n: Int) { override fun toString() = "$what:$n" }
    class Broken(message: String) : AssertionError(message)

    private val weights = listOf(Do.REP to 6, Do.SET to 22, Do.CHECK to 7, Do.UNCHECK to 3, Do.ADD to 3, Do.DELETE to 6, Do.UNDO to 6, Do.DELETE_EXERCISE to 2,
        Do.MOVE to 3, Do.CHAIN to 5, Do.PAGE to 2, Do.PAUSE to 5, Do.SKIP to 8, Do.LONGER to 2, Do.SHORTER to 2, Do.EDIT to 3, Do.WATCH_FINISH to 4,
        Do.WATCH_PAUSE to 5, Do.WATCH_SKIP to 7, Do.WATCH_LONGER to 2, Do.WATCH_SHORTER to 2, Do.WATCH_EDIT to 3, Do.WATCH_OPEN to 2, Do.WAIT to 12,
        Do.LINK_OFF to 3, Do.LINK_ON to 5, Do.KILL_WATCH to 3, Do.KILL_PHONE to 3, Do.SETTLE to 9)

    private fun plan(seed: Int): List<Step> {
        val length = if (seed % 5 == 0) 80 else 32
        val random = Random(seed)
        val all = weights.flatMap { (what, weight) -> List(weight) { what } }
        val start = listOf(Do.START, Do.START, Do.START_ON_WATCH, Do.START_BY_CHECK).random(random)
        return listOf(Step(start, random.nextInt(1000))) + List(length) { Step(all.random(random), random.nextInt(1000)) } +
            Step(Do.SETTLE, 0) + Step(Do.FINISH, 0) + Step(Do.SETTLE, 0)
    }

    private fun failure(seed: Int, steps: List<Step>, trace: File? = null): Throwable? {
        val devices = TwoDevices(seed)
        return try { devices.run(steps); null } catch (error: Throwable) { error } finally { devices.close(); trace?.appendText("--- $seed\n${devices.log.joinToString("\n")}\n") }
    }

    /** Drops steps while the same kind of failure stays. */
    private fun shortest(seed: Int, steps: List<Step>, kind: String): List<Step> {
        var best = steps
        var size = best.size / 2
        while (size >= 1) {
            var at = 0
            while (at < best.size) {
                val shorter = best.filterIndexed { i, _ -> i !in at until at + size }
                if (failure(seed, shorter)?.message?.substringBefore(':') == kind) best = shorter else at += size
            }
            size /= 2
        }
        return best
    }

    @Test fun bothDevicesAgreeAndNothingIsLostWhateverTheLinkDoes() {
        val seeds = System.getenv("SIM_SEEDS")?.split('-')?.let { (it[0].toInt()..it.last().toInt()).toList() } ?: SEEDS
        val out = System.getenv("SIM_OUT")?.let(::File)
        val failures = mutableListOf<String>()
        for (seed in seeds) {
            val steps = plan(seed)
            val error = failure(seed, steps, System.getenv("SIM_TRACE")?.let(::File)) ?: continue
            val short = if (out != null) shortest(seed, steps, error.message.orEmpty().substringBefore(':')) else steps
            val last = if (out != null) TwoDevices(seed).also { runCatching { it.run(short) }; it.close() }.log.takeLast(120).joinToString("\n") else ""
            failures += "seed $seed: $error\n  $short"
            out?.appendText("=== ${failures.last()}\n${failure(seed, short)?.stackTraceToString()?.lines()?.take(14)?.joinToString("\n")}\n$last\n")
        }
        out?.appendText("ran ${seeds.first()}..${seeds.last()}, failed ${failures.size}\n")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun watchMixKeepsCountsAndReleasesTheWorkout() {
        val range = System.getenv("WATCH_MIX_SEEDS")?.split('-')?.map(String::toInt) ?: listOf(6, 7)
        val actions = listOf(Do.REP, Do.SET, Do.WATCH_FINISH, Do.WATCH_PAUSE, Do.WATCH_SKIP,
            Do.WATCH_LONGER, Do.WATCH_SHORTER, Do.OTHER_SIDE, Do.PAGE, Do.ADD, Do.DELETE, Do.WEIGHT,
            Do.PAUSE, Do.LINK_OFF, Do.LINK_ON, Do.KILL_WATCH, Do.WATCH_OPEN)
        for (seed in range.first()..range.last()) {
            val random = Random(seed)
            val steps = listOf(Step(Do.START, 0), Step(Do.WAIT, 2), Step(Do.SET, 0), Step(Do.OTHER_SIDE, 0)) +
                actions.shuffled(random).map { Step(it, random.nextInt(1000)) } +
                listOf(Step(Do.SETTLE, 0), Step(Do.WATCH_FINISH, 1), Step(Do.SETTLE, 0),
                    Step(Do.FINISH, 0), Step(Do.SETTLE, 0))
            val devices = TwoDevices(seed, watchMix = true)
            try {
                devices.run(steps)
            } catch (error: Throwable) {
                throw AssertionError("seed $seed: $steps\n${devices.log.takeLast(35).joinToString("\n")}", error)
            } finally {
                devices.close()
            }
        }
    }

    @Test fun cardioMix() {
        val seeds = System.getenv("CARDIO_MIX_SEEDS")?.split('-')?.map(String::toInt) ?: listOf(17)
        for (seed in seeds.first()..seeds.last()) {
            val devices = TwoDevices(seed, cardioMix = true)
            try {
                devices.runCardio()
            } catch (error: Throwable) {
                throw AssertionError("seed $seed\n${devices.log.takeLast(25).joinToString("\n")}", error)
            } finally {
                devices.close()
            }
        }
    }

    @Test fun cardioReturnsAfterSwitchingExercises() {
        val devices = TwoDevices(17, cardioMix = true)
        try {
            devices.runCardio(returnToCardio = true)
        } catch (error: Throwable) {
            throw AssertionError(devices.log.takeLast(25).joinToString("\n"), error)
        } finally {
            devices.close()
        }
    }

    @Test fun finishingAfterSwitchingKeepsCardioAndItsLateWatchMeasurement() {
        val devices = TwoDevices(17, cardioMix = true)
        try {
            devices.finishAfterSwitchingFromCardio()
        } finally {
            devices.close()
        }
    }

    private companion object { val SEEDS = (1..24) + listOf(98, 101, 205, 233, 2730, 2765) }
}

/** The watch has its own storage although both apps live in one test process. */
private class WatchContext(base: Context) : ContextWrapper(base) {
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = super.getSharedPreferences("watch_$name", mode)
    override fun getFilesDir(): File = File(super.getFilesDir(), "watch").apply { mkdirs() }
    override fun getApplicationContext(): Context = this
}

private class TwoDevices(private val seed: Int, private val watchMix: Boolean = false, private val cardioMix: Boolean = false) {
    private val app get() = RuntimeEnvironment.getApplication()
    private val watchContext = WatchContext(app)
    private val random = Random(seed * 31 + 7)
    val log = mutableListOf<String>()
    private val now get() = android.os.SystemClock.uptimeMillis()
    private val began: Long
    private fun note(text: String) { log += "%7.2f %s".format((now - began) / 1000.0, text) }

    // --- Link --------------------------------------------------------------------------------------------------------
    private class Message(val at: Long, val order: Int, val path: String, val payload: String, val toWatch: Boolean)
    private val inFlight = mutableListOf<Message>()
    private var order = 0
    private var linked = true
    private var good = false
    private val toWatchPaths = setOf(WearSync.PATH_COMMAND, WearSync.PATH_SET_ACK, WearSync.PATH_MANUAL_ACK, WearSync.PATH_WORKOUT_OFFER, WearSync.PATH_WORKOUT_CONTROL_ACK,
        WearSync.PATH_HEARTBEAT, WearSync.PATH_SET_RECORD, WearSync.PATH_PATTERN_PROFILE, WearSync.PATH_ACK_V3, WearSync.PATH_CLOCK_REQUEST, "/watchcoach/watch/overview",
        WearSync.PATH_PLAN, WearSync.PATH_AWAY_ACK)

    private val fromThreads = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, String>>()   // crash reports and the like

    private fun send(path: String, payload: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) { fromThreads += path to payload; return }
        val toWatch = path in toWatchPaths || path == WearSync.PATH_PAIR && payload.contains("phone")
        val fields = if (path == WearSync.PATH_LIVE) WearSync.parse(payload) else emptyList()
        if (fields.getOrNull(9) == "SET_COMPLETE") measured(fields)
        if (watchMix && path == WearSync.PATH_MANUAL_SET) {
            val typed = ManualSetCommand.fromEnvelope(WireCodec.decode(payload))
            val set = saved()?.plannedSets?.singleOrNull { it.setId == typed.setId }
            if (set?.completed == false && set.unilateral?.holdsRest != true && set.attemptId == typed.attemptId)
                typedCounts.putIfAbsent(typed.setId, typed.performedReps)
        }
        if (path == WearSync.PATH_AWAY) doneAway(AwayReport.decode(payload))
        val quiet = path in setOf(WearSync.PATH_STATE, WearSync.PATH_HEARTBEAT) || path == WearSync.PATH_LIVE && fields.getOrNull(9) != "SET_COMPLETE"
        val lost = !linked || !good && random.nextInt(100) < 20
        if (!quiet) note("  ${if (toWatch) "phone>" else "watch>"} ${path.removePrefix("/watchcoach/")} ${payload.take(150)}${if (lost) "  LOST" else ""}")
        if (lost) return
        // Guarantee a late repeat even when the random link happens to deliver everything in order.
        if (watchMix && good && fields.getOrNull(9) == "SET_COMPLETE")
            inFlight += Message(now + 2_000, order++, path, payload, false)
        repeat(if (!good && random.nextInt(100) < 12) 2 else 1) {
            inFlight += Message(now + if (good) 40 else listOf(30L, 60L, 150L, 400L, 1_500L, 4_000L).random(random) + random.nextLong(40), order++, path, payload, toWatch)
        }
    }

    private fun deliver() {
        while (true) {
            val next = inFlight.filter { it.at <= now }.minWithOrNull(compareBy({ it.at }, { it.order })) ?: return
            inFlight -= next
            if (!linked) continue
            val listener: Service = if (next.toWatch) Robolectric.buildService(WearCommandService::class.java).get().also { base(it, watchContext) }
                else Robolectric.buildService(PhoneWearListenerService::class.java).get()
            listener.javaClass.getDeclaredMethod("handlePayload", String::class.java, String::class.java).apply { isAccessible = true }.invoke(listener, next.path, next.payload)
            startServices()
        }
    }

    // --- Processes ---------------------------------------------------------------------------------------------------
    private var watch: WearWorkoutService? = null
    private var phoneService: PhoneWorkoutService? = null
    private var screen: ActivityController<MainActivity>? = null
    private var startIds = 0
    private val activity get() = screen!!.get()

    private fun field(target: Any, name: String): Any? = declared(target, name).get(target)
    private fun declared(target: Any, name: String) = generateSequence<Class<*>>(target.javaClass) { it.superclass }
        .firstNotNullOf { type -> type.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }
    private fun base(target: Any, context: Context) = declared(target, "mBase").set(target, context)

    private class Direct : AbstractExecutorService() {
        override fun execute(command: Runnable) = command.run()
        override fun shutdown() = Unit
        override fun shutdownNow() = mutableListOf<Runnable>()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }
    private class DirectPool : ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) { override fun execute(command: Runnable) = command.run() }

    private fun startServices() {
        while (true) {
            val intent = shadowOf(app).nextStartedService ?: return
            when (intent.component?.className) {
                WearWorkoutService::class.java.name -> startWatch(intent)
                PhoneWorkoutService::class.java.name -> startPhoneService(intent)
            }
        }
    }

    private fun startWatch(intent: Intent?) {
        val service = watch ?: Robolectric.buildService(WearWorkoutService::class.java).let { controller ->
            controller.get().also {
                base(it, watchContext)
                declared(it, "outboundExecutor").set(it, DirectPool()); declared(it, "captureTransferExecutor").set(it, DirectPool())
                watch = it
                controller.create()
            }
        }
        service.onStartCommand(intent, 0, ++startIds)
        if (shadowOf(service).isStoppedBySelf) {
            if (watchMix || cardioMix) checkReleased(service)
            service.onDestroy()
            silence(service)
            watch = null
        }
    }

    private fun startPhoneService(intent: Intent?) {
        val service = phoneService ?: Robolectric.buildService(PhoneWorkoutService::class.java).let { controller ->
            controller.get().also {
                @Suppress("UNCHECKED_CAST") val bridge = (field(it, "wearBridge\$delegate") as Lazy<PhoneWearBridge>).value
                declared(bridge, "outboundExecutor").set(bridge, Direct())
                phoneService = it
                controller.create()
            }
        }
        service.onStartCommand(intent, 0, ++startIds)
    }

    private fun reapPhoneService() {
        val service = phoneService?.takeIf { shadowOf(it).isStoppedBySelf } ?: return
        service.onDestroy(); silence(service); phoneService = null
    }
    private fun silence(target: Any) = (field(target, "handler") as Handler).removeCallbacksAndMessages(null)

    private fun killWatch() {
        val service = watch ?: return
        silence(service)
        val wake = WearWorkoutService::class.java.getDeclaredMethod("getRestWake").apply { isAccessible = true }.invoke(service)
        wake.javaClass.declaredMethods.first { it.name == "cancel" }.apply { isAccessible = true }.invoke(wake, false)
        Class.forName("dev.kyungmin.watchcoach.wear.WatchSessionTally").getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        watch = null
    }
    private fun killPhone() {
        phoneService?.let { service ->
            silence(service)
            @Suppress("UNCHECKED_CAST") val changed = field(service, "notificationChanged") as SharedPreferences.OnSharedPreferenceChangeListener
            listOf(SessionStore.PREFS_NAME, "workout-live-count").forEach { app.getSharedPreferences(it, 0).unregisterOnSharedPreferenceChangeListener(changed) }
        }
        phoneService = null
        screen?.get()?.let { silence(it); runCatching { it.unregisterReceiver(field(it, "wearReceiver") as android.content.BroadcastReceiver) } }
        screen = null
    }
    fun close() {
        NoWearable.offlineNodes = false
        LinkedBridge.sink = null
        killWatch(); killPhone()
        shadowOf(app).clearBroadcastIntents()
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun openPhone() { if (screen == null) screen = Robolectric.buildActivity(MainActivity::class.java).create().start(); startServices() }

    init {
        ShadowBuild.setFingerprint("generic")
        LinkedBridge.sink = null
        shadowOf(Looper.getMainLooper()).idle()
        File(app.dataDir, "shared_prefs").listFiles().orEmpty().forEach { app.getSharedPreferences(it.name.removeSuffix(".xml"), 0).edit().clear().commit() }
        app.filesDir.deleteRecursively(); app.filesDir.mkdirs()
        while (shadowOf(app).nextStartedService != null) Unit
        if (now < 1_000_000_000_000L) ShadowSystemClock.advanceBy(Duration.ofMillis(1_700_000_000_000L))
        began = now
        LinkedBridge.sink = ::send
    }

    private fun pass(ms: Long) {
        if (cardioMix) {
            shadowOf(Looper.getMainLooper()).idle()
            startServices()
        }
        val until = now + ms
        while (now < until) {
            val interval = if (cardioMix) 200 else 100
            val step = (inFlight.minOfOrNull { it.at } ?: Long.MAX_VALUE).coerceIn(now + 10, now + interval).coerceAtMost(until) - now
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
            while (true) fromThreads.poll()?.let { (path, payload) -> send(path, payload) } ?: break
            startServices(); reapPhoneService(); deliver()
            if (!cardioMix) follow(byUser = null)
        }
    }

    // --- What must stay true ------------------------------------------------------------------------------------------
    private var last: WorkoutSnapshot? = null
    private val done = linkedMapOf<String, Pair<String, Int?>>()             // set -> attempt, reps
    private val counted = linkedMapOf<String, Pair<String, Int>>()           // attempt the watch finished -> set, reps
    private val typedCounts = linkedMapOf<String, Int>()
    private val receipts = mutableMapOf<String, String>()                    // attempt -> completion id
    private fun saved() = SessionStore(app).loadActive().getOrThrow()

    /** The watch reports a finished set. Repeats carry the same id; another id would be a second measurement. */
    private fun measured(fields: List<String>) {
        val set = fields[17]; val attempt = fields[18]; val id = fields[16]
        val known = receipts.put(attempt, id)
        if (known != null && known != id) throw Broken("MEASURED TWICE: attempt $attempt finished as $known and $id")
        val snapshot = saved() ?: return
        // Checked off on the phone first: that count stands, also when only the first arm is done.
        val open = WorkoutSessionReducer.nextPendingSet(snapshot)?.takeIf { it.unilateral?.holdsRest != true }
        if (known == null && !snapshot.paused && snapshot.phase == WorkoutPhase.WORKING && open?.attemptId == attempt)
            counted[attempt] = set to fields[5].toInt()
    }

    /** Sets the watch did alone: each must be in the phone's workout in the end, with its count unless somebody chose another. */
    private fun doneAway(report: AwayReport) {
        val snapshot = saved()?.takeIf { it.sessionId == report.sessionId } ?: return
        report.entries.forEach { entry ->
            if (entry is AwayEntry.Edit) { correcting = true; return@forEach }
            val done = entry as AwayEntry.Done
            if (!awayKnown.add(done.id)) return@forEach
            val set = snapshot.plannedSets.firstOrNull { it.setId == done.setId } ?: return@forEach
            if (!set.completed) away[done.setId] = done.reps else if (set.repSource == SetRepSource.ESTIMATED) correcting = true
        }
    }
    private val awayKnown = mutableSetOf<String>()
    private val away = mutableMapOf<String, Int?>()                          // set the watch finished alone -> reps

    private fun reachable(snapshot: WorkoutSnapshot): Set<String> {
        val ids = linkedSetOf<String>(); var plan = snapshot
        while (true) {
            val next = WorkoutSessionReducer.nextPendingSet(plan) ?: return ids
            ids += next.setId
            plan = plan.copy(exerciseIndex = next.exerciseIndex, setIndex = next.setIndex, phase = WorkoutPhase.RESTING, pausedRestRemainingMs = 0,
                plannedSets = plan.plannedSets.map { if (it.setId == next.setId) it.copy(completed = true) else it })
        }
    }
    private fun passedOver(snapshot: WorkoutSnapshot) = snapshot.plannedSets.filter { !it.completed }.map { it.setId }.toSet() - reachable(snapshot)

    /** Compares the saved workout with how it was before; [byUser] is the phone action in between, if any. */
    private fun follow(byUser: Step?) {
        val before = last; val current = saved()
        if (current == before) return
        last = current
        if (current == null) return
        note("phone: " + describe(current))
        val sets = current.plannedSets.associateBy { it.setId }
        if (watchMix && sets.size != current.plannedSets.size) throw Broken("DUPLICATE SET")
        done.forEach { (id, was) ->
            val set = sets[id] ?: throw Broken("SET GONE: finished set $id vanished after $byUser")
            if (!set.completed || set.attemptId != was.first) throw Broken("SET UNDONE: finished set $id is open again after $byUser")
            if (set.performedReps != was.second && !correcting) throw Broken("REPS CHANGED: $id had ${was.second}, now ${set.performedReps} after $byUser")
        }
        current.plannedSets.filter { it.completed }.forEach { done[it.setId] = it.attemptId to it.performedReps }
        // Whatever was chosen, skipped or reordered, the workout must still come to every unfinished set.
        val left = passedOver(current)
        if (left.isNotEmpty()) throw Broken("PASSED OVER: $left after $byUser")
    }
    private fun describe(s: WorkoutSnapshot): String = "${s.phase} next=${WorkoutSessionReducer.nextPendingSet(s)?.let { short(it) }} end=${if (s.restEndAtMs > 0) (s.restEndAtMs - began) / 1000.0 else 0} left=${s.pausedRestRemainingMs} rev=${s.restRev}/${s.watchRestSeq} " +
        s.plannedSets.joinToString(" ") { short(it) + (if (it.completed) "=${it.performedReps}" else if (it.unilateral?.holdsRest == true) "~${it.unilateral?.watchReps}" else "") + (it.superset?.let { g -> "($g)" } ?: "") }
    private fun short(set: PlannedSetSnapshot) = "${set.exerciseIndex}.${set.setIndex}/${set.setId.take(3)}/${set.attemptId.take(3)}"

    private fun disagreement(): String? {
        val service = watch
        fun of(name: String) = service?.let { field(it, name) }
        val snapshot = saved()
        val next = snapshot?.let(WorkoutSessionReducer::nextPendingSet)
        val session = of("sessionId") as String? ?: ""
        val seen = "watch session=${session.take(8)} set=${(of("setId") as String?)?.take(3)}/${(of("attemptId") as String?)?.take(3)} running=${of("running")} resting=${of("resting")} paused=${of("paused")} " +
            "end=${(of("restEndAtMs") as Long?)?.let { if (it > 0) (it - began) / 1000.0 else 0 }} left=${of("pausedRestRemainingMs")} reps=${of("reps")} pending=${of("pendingCompletion") != null}"
        fun differ(kind: String) = "$kind: phone ${snapshot?.let(::describe)} | $seen"
        if (snapshot == null || next == null && snapshot.phase == WorkoutPhase.WORKING) return if (session.isEmpty()) null else differ("WATCH NOT ENDED")
        if (session != snapshot.sessionId) return differ("WATCH NOT IN WORKOUT")
        if (of("setId") != next?.setId.orEmpty() || of("attemptId") != next?.attemptId.orEmpty()) return differ("OTHER SET")
        val left = of("pausedRestRemainingMs") as Long
        return when {
            snapshot.paused -> if (of("paused") != true || kotlin.math.abs(left - snapshot.pausedRestRemainingMs) > 1_500) differ("OTHER PHASE") else null
            snapshot.phase == WorkoutPhase.RESTING -> if (of("resting") != true) differ("OTHER PHASE")
                else if (kotlin.math.abs(of("restEndAtMs") as Long - snapshot.restEndAtMs) > 1_500) differ("OTHER REST") else null
            next?.unilateral?.holdsRest == true -> if (of("running") == true || (of("unilateralProgress") as UnilateralProgress?)?.stage != next.unilateral?.stage) differ("OTHER ARM") else null
            else -> if (of("running") != true) differ("OTHER PHASE") else null
        }
    }

    private fun checkReleased(service: WearWorkoutService) {
        val sensors = field(service, "sensorManager") as android.hardware.SensorManager
        if (field(service, "registeredHeartPeriod") != null || shadowOf(sensors).getListeners().contains(service) ||
            !shadowOf(service).isForegroundStopped) throw Broken("WATCH STILL ACTIVE AFTER FINISH")
    }

    private fun settle() {
        linked = true; good = true
        openPhone()
        if (watch == null) startWatch(null)
        pass(12_000)
        // A rest may end just now; a real disagreement stays.
        var wrong = disagreement()
        repeat(5) { if (wrong != null) { pass(12_000); wrong = disagreement() } }
        wrong?.let { note(it); throw Broken(it) }
        val snapshot = saved()
        if (watchMix && snapshot == null) watch?.let(::checkReleased)
        if (snapshot != null) typedCounts.forEach { (id, count) ->
            val set = snapshot.plannedSets.singleOrNull { it.setId == id } ?: return@forEach
            val actual = if (set.unilateral?.holdsRest == true) set.unilateral?.watchReps else set.performedReps.takeIf { set.completed }
            if (actual != count) throw Broken("TYPED COUNT LOST: $id expected $count, got $actual")
        }
        typedCounts.clear()
        if (snapshot != null) counted.forEach { (attempt, of) ->
            val set = snapshot.plannedSets.firstOrNull { it.setId == of.first } ?: throw Broken("COUNT LOST: set ${of.first} of a counted attempt vanished")
            // The first arm of a one-arm set is kept while the other one works.
            val reps = if (set.unilateral?.holdsRest == true) set.unilateral?.watchReps else set.performedReps.takeIf { set.completed }
            if (reps == null || set.attemptId != attempt || reps != of.second && !correcting)
                throw Broken("COUNT LOST: watch counted ${of.second} for ${of.first.take(3)}/${attempt.take(3)}, phone has ${short(set)} ${set.completed} ${set.performedReps}")
        }
        if (snapshot != null) away.forEach { (id, reps) ->
            val set = snapshot.plannedSets.firstOrNull { it.setId == id } ?: return@forEach   // deleted on the phone
            if (!set.completed || set.performedReps != reps && !correcting) throw Broken("AWAY SET LOST: $id done alone with $reps, phone has ${set.completed} ${set.performedReps}")
        }
        away.clear()
        counted.clear(); correcting = false
        good = false
    }

    // --- What people do -----------------------------------------------------------------------------------------------
    private fun call(name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(activity, *args)
    private val actions get() = field(activity, "workoutActions") as WorkoutActions
    private val workout get() = field(activity, "activeWorkout")
    private val routine get() = field(workout!!, "routine") as WorkoutRoutine
    private var undoAt = 0L

    private fun freshRoutine(): WorkoutRoutine {
        fun item(id: String, sets: Int) = RoutineExercise(WorkoutData.catalog.first { it.id == id }, MutableList(sets) { PlannedSet(20.0, 8) }, 30)
        @Suppress("UNCHECKED_CAST") val routines = field(activity, "routines") as MutableList<WorkoutRoutine>
        return WorkoutRoutine("sim", "시험", "", "", mutableListOf(item(if (seed % 3 == 0) "single_arm_dumbbell_curl" else "dumbbell_curl", 3), item(if (seed % 3 == 1) WorkoutData.catalog.first { it.kind == ExerciseKind.HOLD }.id else "cable_pushdown", 2), item("leg_press", 2)))
            .also { fresh -> routines.removeAll { it.id == "sim" }; routines.add(0, fresh) }
    }

    /** A phone action on one set forgets what was expected of it. */
    private fun forget(setId: String?) {
        done.remove(setId)
        away.remove(setId)
        typedCounts.remove(setId)
        counted.entries.removeAll { it.value.first == setId }
    }

    private fun watchCommand(command: String, more: Intent.() -> Unit = {}) {
        val service = watch ?: return
        startWatch(Intent().putExtra("command", command).putExtra("session", field(service, "sessionId") as String)
            .putExtra("setId", field(service, "setId") as String).putExtra("attemptId", field(service, "attemptId") as String).apply(more))
        startServices()
    }
    private fun outbox() = Class.forName("dev.kyungmin.watchcoach.wear.WatchWorkoutOutbox").getConstructor(Context::class.java).newInstance(watchContext) as dev.kyungmin.watchcoach.wear.WatchWorkoutOutbox
    private fun control(action: WatchWorkoutAction) {
        val service = watch ?: return
        if (!outbox().supportsControls() || outbox().pending().isNotEmpty()) return
        val set = field(service, "setId") as String; val attempt = field(service, "attemptId") as String
        if (set.isBlank() || attempt.isBlank()) return
        watchCommand("WORKOUT_CONTROL_SUBMIT") { putExtra("payload", WatchWorkoutControl(java.util.UUID(random.nextLong(), random.nextLong()).toString(), action,
            field(service, "sessionId") as String, set, attempt).encode()) }
    }

    fun run(steps: List<Step>) {
        openPhone(); startWatch(Intent()); good = true
        startWatchScreen(); pass(500); good = watchMix
        for (step in steps) {
            note("[$step]")
            val phoneAction = act(step)
            startServices()
            if (screen != null) shadowOf(Looper.getMainLooper()).idle()
            follow(step.takeIf { phoneAction })
            pass(listOf(50L, 300L, 1_000L, 2_500L)[step.n % 4])
            if (watchMix && step.what == Do.OTHER_SIDE) good = false
        }
    }
    private fun startWatchScreen() = send(WearSync.PATH_WATCH_UI_READY, WearSync.watchUiReady(watch?.let { field(it, "sessionId") as String }.orEmpty()))

    // CardioStore uses the data layer directly. Drain its real durable queue into the
    // same link as the commands, with a second, late delivery of each measurement.
    private fun deliverCardio(attempt: String, legacy: Boolean = false): CardioRecord {
        val queue = watchContext.getSharedPreferences("cardio", 0)
        val stored = requireNotNull(queue.getString("measurement:$attempt", null))
        val raw = if (legacy) CardioMeasurement.decode(stored).encodeV1() else stored
        send(CardioMeasurement.PATH, raw)
        inFlight += Message(now + 500, order++, CardioMeasurement.PATH, raw, false)
        pass(600)
        return CardioMeasurement.decode(raw).record
    }

    private fun liveCardio(): CardioRecord {
        val sensors = WearWorkoutService::class.java.getDeclaredMethod("getCardio").apply { isAccessible = true }.invoke(watch)
        return sensors.javaClass.getDeclaredMethod("live").apply { isAccessible = true }.invoke(sensors) as CardioRecord
    }

    private fun feed(sensor: Sensor, value: Float) {
        val event = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(1)
        event.sensor = sensor
        event.accuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
        event.timestamp = android.os.SystemClock.elapsedRealtimeNanos()
        event.values[0] = value
        requireNotNull(watch).onSensorChanged(event)
    }

    fun finishAfterSwitchingFromCardio() {
        NoWearable.offlineNodes = true
        shadowOf(app).grantPermissions(android.Manifest.permission.ACTIVITY_RECOGNITION, android.Manifest.permission.BODY_SENSORS)
        val manager = shadowOf(app.getSystemService(SensorManager::class.java))
        val step = ShadowSensor.newInstance(Sensor.TYPE_STEP_DETECTOR).also(manager::addSensor)
        val pulse = ShadowSensor.newInstance(Sensor.TYPE_HEART_RATE).also(manager::addSensor)
        openPhone()
        good = true
        startWatch(Intent())
        startWatchScreen()
        val plan = WorkoutRoutine("sim", "혼합", "", "", mutableListOf(
            ExerciseDefaults.newExercise(WorkoutData.catalog.single { it.id == CardioMachine.TREADMILL.exerciseId }),
            RoutineExercise(WorkoutData.catalog.single { it.id == "leg_press" }, mutableListOf(PlannedSet(20.0, 8)), 30),
        ))
        call("startWorkout", plan, 0, 0, null)
        actions.onSkipRest()
        pass(60_000)
        repeat(8) { feed(step, 1f) }
        feed(pulse, 140f)
        val measuredBeforeSwitch = liveCardio()
        actions.onPageSettled(1)
        pass(5_000)
        val switched = requireNotNull(saved())
        val frozen = switched.plannedSets[0]
        val elapsed = requireNotNull(frozen.completedDurationMs)
        assertTrue(elapsed >= 60_000)
        assertEquals("leg_press", field(requireNotNull(watch), "exerciseId"))
        assertEquals(1, call("savableSets"))
        actions.onToggleSet(1, 0)
        pass(300)
        assertTrue(requireNotNull(saved()).plannedSets[1].completed)
        finish()
        pass(300)

        val store = FinishedWorkoutStore(app)
        fun record() = store.allEvidence().single().snapshot.plannedSets[0].cardioRecord!!
        assertEquals(elapsed, record().elapsedMs)
        val measured = deliverCardio(frozen.attemptId)
        assertEquals(measuredBeforeSwitch.steps, measured.steps)
        assertEquals(measuredBeforeSwitch.averageBpm, measured.averageBpm)
        assertEquals(8, record().steps)
        assertEquals(140, record().averageBpm)
        assertEquals(elapsed, record().elapsedMs)
        assertEquals(record(), CardioHistory(app).load().single())
        assertEquals(record(), loadResultPresentation(app, switched.sessionId).cardioRows.single())
    }

    fun runCardio(returnToCardio: Boolean = false) {
        NoWearable.offlineNodes = true
        val permissions = arrayOf(android.Manifest.permission.ACTIVITY_RECOGNITION, android.Manifest.permission.BODY_SENSORS)
        shadowOf(app).denyPermissions(*permissions)
        val manager = shadowOf(app.getSystemService(SensorManager::class.java))
        fun sensor(type: Int) = ShadowSensor.newInstance(type).also(manager::addSensor)
        val step = sensor(Sensor.TYPE_STEP_DETECTOR)
        val pulse = sensor(Sensor.TYPE_HEART_RATE)
        val pressure = sensor(Sensor.TYPE_PRESSURE)
        sensor(Sensor.TYPE_ACCELEROMETER)
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
        val midnight = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        ShadowSystemClock.advanceBy(Duration.ofMillis(midnight - System.currentTimeMillis() - 15_000))
        openPhone()
        good = true
        startWatch(Intent())
        startWatchScreen()
        pass(200)
        log.clear()
        val machines = listOf(CardioMachine.TREADMILL, CardioMachine.STAIRS, CardioMachine.STAIRWELL, CardioMachine.BIKE).shuffled(random)
        fun cardio(machine: CardioMachine) = ExerciseDefaults.newExercise(WorkoutData.catalog.single { it.id == machine.exerciseId })
        val strength = RoutineExercise(WorkoutData.catalog.single { it.id == "leg_press" }, mutableListOf(PlannedSet(20.0, 8)), 30)
        val strengthIndex = if (returnToCardio) machines.size else 1
        val plan = WorkoutRoutine("sim", "혼합", "", "", machines.map(::cardio).toMutableList().apply { add(strengthIndex, strength) })
        call("startWorkout", plan, 0, 0, null)
        actions.onSkipRest()
        pass(300)
        val session = requireNotNull(saved()).sessionId
        val expected = mutableMapOf<String, CardioRecord>()
        for (index in plan.exercises.indices) {
            val machine = plan.exercises[index].exercise.cardioMachine
            if (machine == null) {
                if (returnToCardio) actions.onPageSettled(index)
                actions.onToggleSet(index, 0)
                pass(200)
                actions.onSkipRest()
                pass(300)
                continue
            }
            note("[$machine]")
            val start = requireNotNull(saved()).plannedSets[index].workingStartedAtMs
            assertTrue(start > 0)
            var paused = 0L
            var steps = 0
            val beats = mutableListOf<Int>()
            var earlier = liveCardio()
            assertEquals(machine, earlier.settings.machine)
            if (index == 0) {
                assertNull(earlier.steps)
                assertNull(field(watch!!, "registeredHeartPeriod"))
                shadowOf(app).grantPermissions(*permissions)
                watchCommand("PERMISSIONS")
                assertNotNull(field(watch!!, "registeredHeartPeriod"))
            }
            fun verify() {
                val current = liveCardio()
                val elapsed = System.currentTimeMillis() - start - paused
                assertEquals(elapsed, SetClock.holdElapsedMs(saved()!!, System.currentTimeMillis()))
                assertEquals(elapsed.toDouble(), current.elapsedMs.toDouble(), 100.0)
                assertTrue("clock absent on $machine", field(watch!!, "holdClockValue") as Long >= 0)
                assertEquals(saved()!!.plannedSets[index].cardioSettings, current.settings)
                assertEquals(steps.takeUnless { machine == CardioMachine.BIKE }, current.steps)
                assertEquals(beats.takeIf { it.isNotEmpty() }?.average()?.let { Math.round(it).toInt() }, current.averageBpm)
                assertTrue(current.elapsedMs >= earlier.elapsedMs)
                assertTrue((current.climbedM ?: 0) >= (earlier.climbedM ?: 0))
                assertTrue((current.distanceKm ?: 0.0) >= (earlier.distanceKm ?: 0.0))
                assertTrue("$machine calories ${earlier.kcal} to ${current.kcal} at ${current.elapsedMs}", current.kcal >= earlier.kcal)
                earlier = current
            }
            fun sample(bpm: Int) {
                pass(5_200)
                if (machine != CardioMachine.BIKE) repeat(8) { feed(step, 1f); steps++ }
                feed(pulse, bpm.toFloat())
                beats += bpm
                verify()
            }
            fun climbStairs() {
                repeat(16) { second ->
                    feed(pressure, 1000f - 0.036f * second)
                    pass(1_000)
                }
                assertTrue(liveCardio().climbedM!! >= FLOOR_METERS)
            }
            sample(120)
            if (returnToCardio) {
                if (machine == CardioMachine.STAIRWELL) climbStairs()
                actions.onExerciseInfo(strengthIndex)
                pass(1_000)
                verify()
                call("showActiveWorkout", null, false)
                repeat(2) { trip ->
                    val leftAt = System.currentTimeMillis()
                    actions.onPageSettled(strengthIndex)
                    pass(3_000)
                    assertEquals("strength is actually running", "leg_press", field(requireNotNull(watch), "exerciseId"))
                    feed(step, 1f)
                    feed(pulse, 180f)
                    if (trip == 0) {
                        killPhone(); killWatch()
                        openPhone(); startWatch(null)
                        pass(300)
                    } else linked = false
                    val returnedAt = System.currentTimeMillis()
                    actions.onPageSettled(index)
                    pass(300)
                    paused += returnedAt - leftAt
                    assertEquals("same $machine attempt on return", earlier.id, saved()!!.plannedSets[index].attemptId)
                    if (!linked) {
                        assertEquals("leg_press", field(requireNotNull(watch), "exerciseId"))
                        linked = true
                        startWatchScreen()
                        pass(400)
                    }
                    verify()
                }
                if (machine == CardioMachine.TREADMILL) {
                    // Neither switch reaches the watch. Its mixed samples cannot be assigned to either exercise.
                    val leftAt = System.currentTimeMillis()
                    linked = false
                    actions.onPageSettled(strengthIndex)
                    pass(5_000)
                    assertEquals(machine, liveCardio().settings.machine)
                    repeat(3) { feed(step, 1f) }
                    feed(pulse, 180f)
                    val returnedAt = System.currentTimeMillis()
                    actions.onPageSettled(index)
                    pass(300)
                    paused += returnedAt - leftAt
                    linked = true
                    startWatchScreen()
                    pass(400)
                    verify()
                }
            }
            val changes = listOf("setting", "pause", "link", "phone", "watch", "undo").shuffled(random)
            for (change in changes) {
                note(change)
                when (change) {
                    "setting" -> {
                        val settings = earlier.settings.adjust(false, 2).adjust(true, if (machine == CardioMachine.BIKE) 100 else 2)
                        actions.onCardioChange(index, settings)
                        pass(300)
                    }
                    "pause" -> {
                        val onWatch = index % 2 == 0
                        if (onWatch) control(WatchWorkoutAction.WORKOUT_PAUSE) else actions.onTogglePause()
                        pass(2_000)
                        assertTrue(saved()!!.paused)
                        assertEquals(true, field(watch!!, "paused"))
                        val at = saved()!!.pausedSinceMs
                        assertEquals((at - start - paused).toDouble(), liveCardio().elapsedMs.toDouble(), 100.0)
                        assertNull(field(watch!!, "registeredHeartPeriod"))
                        if (onWatch) control(WatchWorkoutAction.WORKOUT_RESUME) else actions.onTogglePause()
                        pass(300)
                        assertFalse(saved()!!.paused)
                        paused = saved()!!.totalPausedMs - saved()!!.plannedSets[index].workingPausedAtStartMs
                    }
                    "link" -> {
                        val delayed = PhoneCommandOutbox(app).enqueue(PhoneSessionController.command(saved()!!, "SET"))
                        linked = false
                        startWatchScreen()
                        pass(600)
                        if (machine != CardioMachine.BIKE) {
                            feed(step, 1f)
                            steps++
                        }
                        linked = true
                        startWatchScreen()
                        inFlight += Message(now + 250, order++, WearSync.PATH_COMMAND, delayed, true)
                        pass(400)
                    }
                    "undo" -> if (index < plan.exercises.lastIndex) {
                        val next = index + 1
                        val id = saved()!!.plannedSets[next].setId
                        call("removeExerciseWithUndo", routine, next, workout, {})
                        assertFalse(saved()!!.plannedSets.any { it.setId == id })
                        val overlays = field(activity, "overlays") as dev.kyungmin.watchcoach.phone.ui.OverlayState
                        requireNotNull(overlays.undo).onUndo.invoke()
                        assertEquals(id, saved()!!.plannedSets[next].setId)
                        pass(300)
                    }
                    "phone" -> { killPhone(); openPhone(); pass(300) }
                    "watch" -> {
                        watch!!.onDestroy()
                        silence(watch!!)
                        watch = null
                        startWatch(null)
                        assertEquals("restart $machine", earlier.elapsedMs, liveCardio().elapsedMs)
                        startWatchScreen()
                        pass(300)
                    }
                }
                verify()
            }
            if (!returnToCardio && machine == CardioMachine.STAIRWELL) climbStairs()
            sample(140)
            val end = System.currentTimeMillis()
            if (index == plan.exercises.lastIndex) finish() else actions.onToggleSet(index, 0)
            pass(300)
            val store = FinishedWorkoutStore(app)
            fun record() = (saved() ?: store.allEvidence().single().snapshot).plannedSets[index].cardioRecord!!
            assertEquals(end - start - paused, record().elapsedMs)
            val measured = deliverCardio(earlier.id)
            val row = record()
            assertEquals(measured.copy(startedMs = row.startedMs, elapsedMs = row.elapsedMs), row)
            assertEquals(earlier.elapsedMs.toDouble(), measured.elapsedMs.toDouble(), 100.0)
            assertEquals(earlier.steps, row.steps)
            assertEquals(earlier.averageBpm, row.averageBpm)
            assertEquals(earlier.climbedM, row.climbedM)
            assertEquals(earlier.kcal, row.kcal)
            // The watch receives the stop 40 ms later. The phone uses its own stop time.
            assertEquals(earlier.distanceKm ?: 0.0, row.distanceKm ?: 0.0, 0.0002)
            expected[row.id] = row
            if (saved() != null) {
                if (machine == CardioMachine.TREADMILL) {
                    val edited = row.settings.adjust(true, 2)
                    actions.onCardioChange(index, edited)
                    assertEquals(edited, record().settings)
                    deliverCardio(earlier.id)
                    assertEquals(edited, record().settings)
                    assertEquals(row.steps, record().steps)
                    assertEquals(row.averageBpm, record().averageBpm)
                    expected[row.id] = record()
                }
                actions.onSkipRest()
                pass(300)
            }
        }
        assertNull(saved())
        assertNull(disagreement())
        watch?.let(::checkReleased)
        assertTrue(phoneService == null || shadowOf(phoneService!!).isForegroundStopped)
        val store = FinishedWorkoutStore(app)
        val evidence = store.allEvidence().single()
        assertEquals(session, evidence.snapshot.sessionId)
        assertTrue(evidence.snapshot.plannedSets[strengthIndex].completed)
        assertEquals(expected, CardioHistory(app).load().associateBy { it.id })
        assertTrue(evidence.finishedAtMs >= midnight && evidence.snapshot.startedAtMs < midnight)
        assertTrue(store.editSets(session, mapOf((strengthIndex to 0) to RecordSetEdit(reps = 10))))
        assertEquals(10, store.allEvidence().single().snapshot.plannedSets[strengthIndex].performedReps)
        assertEquals(expected, CardioHistory(app).load().associateBy { it.id })
        assertEquals(session, WorkoutLogStore(app).load().single().sessionId)
        val extra = expected.values.first().copy(id = java.util.UUID.randomUUID().toString(), startedMs = evidence.snapshot.startedAtMs)
        assertTrue(CardioHistory(app).receive(extra))
        assertEquals(2, WorkoutLogStore(app).load().size)
        assertTrue(store.delete(extra.id))
        assertFalse(CardioHistory(app).receive(extra))
        assertEquals(expected, CardioHistory(app).load().associateBy { it.id })
        assertEquals(session, WorkoutLogStore(app).load().single().sessionId)
        if (returnToCardio) {
            // A legacy-format result may arrive twice. Its elapsed time must not replace or add to the phone's clock.
            expected.values.forEach { row ->
                deliverCardio(row.id, legacy = true)
                assertEquals(row.elapsedMs, CardioHistory(app).load().single { it.id == row.id }.elapsedMs)
            }
            val abandonPlan = plan.copy(exercises = mutableListOf(strength, cardio(CardioMachine.BIKE), strength))
            call("startWorkout", abandonPlan, 0, 0, null)
            actions.onSkipRest()
            actions.onToggleSet(0, 0)
            pass(300)
            actions.onSkipRest()
            pass(3_000)
            val abandoned = requireNotNull(saved()).plannedSets[1]
            actions.onPageSettled(2)
            pass(300)
            finish()
            pass(300)
            assertNull(saved())
            val unfinished = store.allEvidence().single { it.snapshot.sessionId != session }.snapshot.plannedSets[1]
            assertFalse(unfinished.completed)
            assertNull(unfinished.cardioRecord)
            assertTrue(CardioHistory(app).load().none { it.id == abandoned.attemptId })
            val queue = watchContext.getSharedPreferences("cardio", 0)
            assertFalse(queue.contains("measurement:${abandoned.attemptId}"))
            assertFalse(queue.all.keys.any { it.startsWith("suspended:") })
        }
    }

    /** Whether it was an action on the phone's workout. */
    private fun act(step: Step): Boolean {
        val n = step.n
        when (step.what) {
            Do.WAIT -> { pass(listOf(500L, 4_000L, 11_000L, 32_000L)[n % 4]); return false }
            Do.SETTLE -> { settle(); return false }
            Do.LINK_OFF -> { linked = false; return false }
            Do.LINK_ON -> { linked = true; return false }
            Do.KILL_WATCH -> { killWatch(); pass(n * 5L); if (watch == null) startWatch(null); startServices(); return false }
            Do.KILL_PHONE -> { killPhone(); pass(n * 5L); openPhone(); return false }
            Do.WATCH_OPEN -> { startWatchScreen(); return false }
            Do.OTHER_SIDE -> {
                val service = watch ?: return false
                if ((field(service, "unilateralProgress") as UnilateralProgress?)?.stage == UnilateralStage.AWAITING_OTHER_SIDE) {
                    control(WatchWorkoutAction.START_OTHER_SIDE)
                    pass(1_000)
                }
                if ((field(service, "unilateralProgress") as UnilateralProgress?)?.stage == UnilateralStage.OTHER_SIDE_WORKING)
                    control(WatchWorkoutAction.COMPLETE_OTHER_SIDE)
                return false
            }
            Do.START_ON_WATCH -> {
                good = true
                call("showRoutine", freshRoutine(), false, null, null, false, false); startServices(); pass(1_000); good = false
                val offer = outbox().offer() ?: throw Broken("NO OFFER: the watch never got the routine")
                watchCommand("WORKOUT_CONTROL_SUBMIT") { putExtra("payload", WatchWorkoutControl("start-$n", WatchWorkoutAction.START_PREPARED, offer.sessionId,
                    offer.setId, offer.attemptId, planHash = offer.planHash).encode()) }
                return false
            }
            Do.REP, Do.SET -> {
                val service = watch ?: return false
                if ((field(service, "unilateralProgress") as UnilateralProgress?)?.stage == UnilateralStage.OTHER_SIDE_WORKING) {
                    if (n % 3 == 0) pass(20_000) else control(if (n % 3 == 1) WatchWorkoutAction.COMPLETE_OTHER_SIDE else WatchWorkoutAction.FINISH_WATCH_SIDE_ONLY)
                    return false
                }
                if (field(service, "running") != true) return false
                if (field(field(service, "setClock")!!, "holdExercise") == true) { pass(n * 20L); control(WatchWorkoutAction.COMPLETE_MANUAL_SET); return false }
                declared(service, "measurementReady").set(service, true)
                val rep = WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }
                repeat(if (step.what == Do.REP) 1 + n % 3 else 8 - n % 2) { if (watch === service && field(service, "running") == true) { rep.invoke(service); pass(1_200) } }
                if (step.what == Do.SET) pass(9_000)
                return false
            }
            Do.WATCH_FINISH -> {
                val service = watch ?: return false
                if (field(service, "running") != true || field(service, "setId") == "") return false
                if (watchMix && field(field(service, "setClock")!!, "holdExercise") == true) {
                    control(WatchWorkoutAction.COMPLETE_MANUAL_SET)
                    return false
                }
                if (n % 2 == 0) { control(WatchWorkoutAction.COMPLETE_MANUAL_SET); return false }
                val outbox = Class.forName("dev.kyungmin.watchcoach.wear.ManualSetOutbox").getConstructor(Context::class.java).newInstance(watchContext)
                val set = field(service, "setId") as String; val attempt = field(service, "attemptId") as String; val session = field(service, "sessionId") as String
                if (outbox.javaClass.getMethod("latest", String::class.java, String::class.java, String::class.java).invoke(outbox, session, set, attempt) != null) return false
                correcting = true   // a count typed on the wrist replaces the phone timer's estimate
                watchCommand("MANUAL_SUBMIT") { putExtra("payload", WireCodec.encode(ManualSetCommand(java.util.UUID(random.nextLong(), random.nextLong()).toString(), session,
                    field(service, "exerciseId") as String, field(service, "setIndex") as Int, set, attempt, 5, 0, ManualSetOperation.COMPLETE)
                    .toEnvelope(android.os.SystemClock.elapsedRealtime(), now))) }
                return false
            }
            Do.WATCH_PAUSE -> {
                val service = watch ?: return false
                when {
                    field(service, "resting") == true -> watchCommand("REST_PAUSE")
                    field(service, "paused") == true -> if (field(service, "pausedRestRemainingMs") as Long > 0) watchCommand("REST_RESUME") else control(WatchWorkoutAction.WORKOUT_RESUME)
                    field(service, "running") == true && field(service, "reps") == 0 -> control(WatchWorkoutAction.WORKOUT_PAUSE)
                }
                return false
            }
            Do.WATCH_SKIP -> { if (watch?.let { field(it, "resting") } == true) control(WatchWorkoutAction.NEXT_SET); return false }
            Do.WATCH_LONGER, Do.WATCH_SHORTER -> {
                val service = watch ?: return false
                if (field(service, "resting") == true || field(service, "pausedRestRemainingMs") as Long > 0)
                    watchCommand("REST_ADJUST") { putExtra("deltaSeconds", if (step.what == Do.WATCH_LONGER) 10 else -10) }
                return false
            }
            Do.WATCH_EDIT -> {
                if (watch?.let { field(it, "resting") } != true) return false
                val previous = n % 2 == 0
                watchCommand("EDIT_SET") { putExtra("which", if (previous) "PREVIOUS" else "NEXT"); putExtra("reps", 6 + n % 5) }
                if (previous) correcting = true
                return false
            }
            else -> Unit
        }
        if (screen == null) return false
        if (step.what in setOf(Do.START, Do.START_BY_CHECK)) {
            if (workout != null) return false
            val fresh = freshRoutine()
            if (step.what == Do.START) call("startWorkout", fresh, 0, 0, null)
            else { call("showExercisePreview", fresh, 0); actions.onToggleSet(0, 0) }
            return true
        }
        if (workout == null) return false
        val exercises = routine.exercises
        val e = n % exercises.size; val s = (n / 7) % exercises[e].sets.size
        val set = exercises[e].sets[s]
        when (step.what) {
            Do.CHECK -> {
                // Usually the set being done; sometimes any other open one.
                val next = saved()?.let(WorkoutSessionReducer::nextPendingSet)
                if (n % 4 != 0 && next != null) { forget(next.setId); actions.onToggleSet(next.exerciseIndex, next.setIndex) }
                else if (!set.completed) { forget(set.setId); actions.onToggleSet(e, s) }
            }
            Do.UNCHECK -> if (set.completed) { forget(set.setId); saved()?.let(WorkoutSessionReducer::nextPendingSet)?.let { forget(it.setId) }; actions.onToggleSet(e, s) }
            Do.ADD -> actions.onAddSet(e)
            Do.DELETE -> if (exercises[e].sets.size > 1) { forget(set.setId); actions.onRemoveSet(e, s); undoAt = now }
            Do.UNDO -> if (now - undoAt < 6_000) {
                counted.clear(); undoAt = 0
                (field(activity, "overlays") as dev.kyungmin.watchcoach.phone.ui.OverlayState).undo?.onUndo?.invoke()
            }
            Do.DELETE_EXERCISE -> if (exercises.size > 1 && exercises[e].sets.none { it.completed }) {
                exercises[e].sets.forEach { forget(it.setId) }
                call("removeExerciseWithUndo", routine, e, workout, {}); undoAt = now
            }
            Do.MOVE -> { val to = (n / 5) % exercises.size
                if (to != e) { call("moveRoutineExercise", routine, e, to, workout, false); call("finishRoutineMove", routine) } }
            Do.CHAIN -> if (exercises.size > 1) call("toggleSupersetChain", routine, n % (exercises.size - 1), workout)
            Do.PAGE -> { if (!watchMix) counted.clear(); actions.onPageSettled(e) }
            Do.WEIGHT -> {
                actions.onEditValue(e, s, SetField.WEIGHT, "${20 + n % 10}")
                actions.onEditFinished()
            }
            Do.PAUSE -> actions.onTogglePause()
            Do.SKIP -> actions.onSkipRest()
            Do.LONGER -> actions.onAdjustRest(10)
            Do.SHORTER -> actions.onAdjustRest(-10)
            Do.EDIT -> { forget(set.setId); actions.onEditValue(e, s, SetField.REPS, "${5 + n % 9}"); actions.onEditFinished() }
            Do.FINISH -> finish()
            else -> Unit
        }
        return true
    }
    private var correcting = false   // a corrected count is on its way from the watch

    private fun finish() {
        val snapshot = saved() ?: return
        call("finishWorkout"); startServices()
        if (saved() != null) throw Broken("NOT FINISHED: the workout is still open")
        val finished = done.filterKeys { id -> snapshot.plannedSets.any { it.setId == id } }
        val record = FinishedWorkoutStore(app).evidenceForSessions(setOf(snapshot.sessionId)).firstOrNull()?.snapshot
        if (finished.isNotEmpty() && record == null) throw Broken("RECORD LOST: ${finished.size} finished sets")
        finished.forEach { (id, was) ->
            val kept = record!!.plannedSets.firstOrNull { it.setId == id }
            if (kept?.completed != true || kept.performedReps != was.second) throw Broken("RECORD WRONG: $id had ${was.second}, record ${kept?.performedReps}")
        }
        last = null
    }
}
