package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import dev.kyungmin.watchcoach.core.*
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** The watch keeps going by the phone's plan while the phone is silent, and waits exactly as before without one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["dev.kyungmin.watchcoach"]) // The service then runs on the test's clock.
class AwayWorkoutServiceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var controller: org.robolectric.android.controller.ServiceController<WearWorkoutService>
    private val service get() = controller.get()
    private var startId = 0
    /** Only the service's own classes read the wall clock from the virtual one. */
    private val now get() = android.os.SystemClock.uptimeMillis()
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun <T> value(name: String): T { @Suppress("UNCHECKED_CAST") return field(name).get(service) as T }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun away(): AwayWorkout = WearWorkoutService::class.java.getDeclaredMethod("getAway").apply { isAccessible = true }.invoke(service) as AwayWorkout
    private fun report() = away().report(value("sessionId"), AwayReport(value("sessionId"), 0, value("setId"), value("attemptId")))
    private fun done() = report()?.entries.orEmpty().filterIsInstance<AwayEntry.Done>()

    private fun set(exercise: Int, id: String, index: Int, group: String? = null, rest: Int = 20) = PlannedSetSnapshot(exercise, id, index, 8, 20.0 + exercise, false,
        exerciseName = id, restSeconds = rest, setId = "s$exercise$index", attemptId = "a$exercise$index", identityRequired = true, superset = group)
    private val twoExercises = listOf(set(0, "dumbbell_curl", 0), set(0, "dumbbell_curl", 1), set(1, "cable_pushdown", 0))
    private fun workout(sets: List<PlannedSetSnapshot>) = WorkoutSnapshot(sessionId = "w", routineId = "r", exerciseIndex = 0, setIndex = 0, plannedSets = sets,
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1, pausedSinceMs = 0,
        totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    private var revision = 0L
    private fun fromPhone(payload: String) {
        val fields = WearSync.parse(payload).toMutableList().also { it[10] = (++revision).toString() }
        service.onStartCommand(WearCommandService.commandIntent(app, fields[1], fields), 0, ++startId); pass(300)
    }
    private fun begin(sets: List<PlannedSetSnapshot>, plan: Boolean = true) {
        if (plan) assertNotNull(AwayWorkout.receive(app, WatchPlan.of(workout(sets), 1, UnilateralFirstSidePolicy.BOTH_SIDES, true, emptySet(), emptyMap()).encode()))
        fromPhone(WearSync.workoutCommand(workout(sets), "SET", null, now))
    }
    /** Time with the phone in reach: it says so every three seconds. */
    private fun near(ms: Long) = repeat((ms / 1_000).toInt()) {
        if (it % 3 == 0) service.onStartCommand(Intent().putExtra("command", "HEARTBEAT"), 0, ++startId)
        pass(1_000)
    }
    private fun loseLink() { field("paired").set(service, true); WearWorkoutService::class.java.getDeclaredMethod("resetForPhoneDisconnect").apply { isAccessible = true }.invoke(service); pass(50) }
    private fun doSet(reps: Int) {
        assertTrue("a set is open", value("running"))
        field("measurementReady").set(service, true)
        repeat(reps) { WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service); pass(50) }
        WearWorkoutService::class.java.getDeclaredMethod("completeSet", Boolean::class.java).apply { isAccessible = true }.invoke(service, false)
        pass(50)
    }
    private fun at() = "${value<String>("setId")} run=${value<Boolean>("running")} rest=${value<Boolean>("resting")}"
    private fun control(action: WatchWorkoutAction) {
        service.onStartCommand(Intent().putExtra("command", "WORKOUT_CONTROL_SUBMIT").putExtra("payload", WatchWorkoutControl(java.util.UUID.randomUUID().toString(),
            action, "w", value("setId"), value("attemptId")).encode()), 0, ++startId); pass(50)
    }
    private fun ack(here: Boolean) {
        service.onStartCommand(Intent().putExtra("command", "AWAY_ACK").putExtra("payload", AwayAck("w", report()!!.seq, here).encode()), 0, ++startId); pass(50)
    }

    @Before fun open() {
        if (now < 1_000_000_000_000L) ShadowSystemClock.advanceBy(Duration.ofMillis(1_700_000_000_000L))
        controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    }
    @After fun close() { controller.destroy() }

    @Test fun setAfterSetAndIntoTheNextExerciseThenWaits() {
        begin(twoExercises); loseLink()
        doSet(8); assertEquals("s01 run=false rest=true", at())
        pass(20_500); assertEquals("s01 run=true rest=false", at())
        doSet(7); pass(20_500); assertEquals("s10 run=true rest=false", at())
        assertEquals("cable_pushdown", value("exerciseId")); assertEquals(21.0, value<Double?>("weightKg")!!, 0.0)
        doSet(6); pass(60_000)
        assertEquals(" run=false rest=false", at()); assertEquals("w", value("sessionId"))
        assertEquals(listOf("s00" to 8, "s01" to 7, "s10" to 6), done().map { it.setId to it.reps })
    }

    @Test fun withoutAPlanItWaitsAsBefore() {
        begin(twoExercises, plan = false); loseLink()
        doSet(8); pass(60_000)
        assertEquals("s00 run=false rest=false", at()); assertNotNull(value<String?>("pendingCompletion")); assertFalse(away().active)
    }

    @Test fun aPhoneThatAnswersInTimeLeadsAsBefore() {
        begin(twoExercises)
        doSet(8); pass(1_000); assertFalse(away().active)
        val sent = WearSync.parse(value<String?>("pendingCompletion")!!)
        service.onStartCommand(Intent().putExtra("command", "SET_ACK").putExtra("payload", listOf("1", "w", sent[2], sent[4], sent[16], sent[17], sent[18]).joinToString("|")), 0, ++startId)
        val resting = workout(twoExercises.mapIndexed { i, s -> if (i == 0) s.copy(completed = true, performedReps = 8) else s })
            .copy(setIndex = 1, phase = WorkoutPhase.RESTING, restEndAtMs = now + 20_000, restRev = 1)
        fromPhone(WearSync.workoutCommand(resting, "REST", 20, now))
        near(21_000); assertEquals("s01 run=false rest=false", at())
        fromPhone(WearSync.workoutCommand(resting.copy(phase = WorkoutPhase.WORKING, restEndAtMs = 0, restRev = 2), "SET", null, now))
        near(10_000)
        assertEquals("s01 run=true rest=false", at()); assertFalse(away().active); assertNull(report())
    }

    @Test fun skipWorksWithoutThePhone() {
        begin(twoExercises); loseLink(); doSet(8)
        control(WatchWorkoutAction.NEXT_SET)
        assertEquals("s01 run=true rest=false", at()); assertTrue(WatchWorkoutOutbox(app).pending().isEmpty())
    }

    @Test fun aCountTypedForAnEarlierSetGoesAlong() {
        begin(twoExercises)
        assertTrue(ManualSetOutbox(app).enqueue(ManualSetCommand("typed", "w", "dumbbell_curl", 0, "s00", "a00", 9, 0, ManualSetOperation.COMPLETE)))
        val resting = workout(twoExercises.mapIndexed { i, s -> if (i == 0) s.copy(completed = true, performedReps = 8) else s }).copy(setIndex = 1, phase = WorkoutPhase.RESTING, restEndAtMs = now + 5_000, restRev = 1)
        fromPhone(WearSync.workoutCommand(resting, "REST", 5, now)); loseLink(); pass(6_000)
        assertEquals("s01 run=true rest=false", at())
        val typed = done().single(); assertEquals("s00" to 9, typed.setId to typed.reps); assertEquals(SetRepSource.MANUAL, typed.source)
        assertTrue(ManualSetOutbox(app).pending().isEmpty())
    }

    @Test fun aRestartKeepsTheSetsAndGoesOn() {
        begin(twoExercises); loseLink(); doSet(8); pass(1_000)
        controller.destroy(); controller = Robolectric.buildService(WearWorkoutService::class.java).create(); pass(100)
        assertEquals("s01 run=false rest=true", at()); assertEquals(listOf(8), done().map { it.reps })
        pass(20_500); doSet(5)
        assertEquals(listOf("s00" to 8, "s01" to 5), done().map { it.setId to it.reps })
    }

    @Test fun anOldPhoneStateCannotTakeItBackButACaughtUpOneLeads() {
        begin(twoExercises); loseLink(); doSet(8); pass(20_500)
        val stale = workout(twoExercises)
        fromPhone(WearSync.workoutCommand(stale, "SET", null, now))
        assertEquals("s01 run=true rest=false", at())
        ack(here = true); assertTrue(done().isEmpty())
        val current = workout(twoExercises.mapIndexed { i, s -> if (i == 0) s.copy(completed = true, performedReps = 8) else s }).copy(setIndex = 1, restRev = 1)
        fromPhone(WearSync.workoutCommand(current, "SET", null, now))
        assertEquals("s01 run=true rest=false", at()); assertFalse(away().active)
    }

    @Test fun aCountedSetIsFinishedBeforeThePhoneLeadsElsewhere() {
        begin(twoExercises); loseLink(); doSet(8); pass(20_500)
        field("measurementReady").set(service, true)
        WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service); pass(50)
        ack(here = false)
        val elsewhere = workout(twoExercises.mapIndexed { i, s -> if (i == 0) s.copy(completed = true, performedReps = 8) else s }).copy(exerciseIndex = 1, setIndex = 0, restRev = 3)
        fromPhone(WearSync.workoutCommand(elsewhere, "SET", null, now))
        assertEquals("s01 run=true rest=false", at())
        doSet(3); assertEquals(listOf("s01" to 4), done().map { it.setId to it.reps })
        ack(here = false)
        fromPhone(WearSync.workoutCommand(elsewhere, "SET", null, now))
        assertEquals("s10 run=true rest=false", at())
    }

    @Test fun aSupersetAlternates() {
        begin(listOf(set(0, "dumbbell_curl", 0, "g"), set(0, "dumbbell_curl", 1, "g"), set(1, "cable_pushdown", 0, "g"), set(1, "cable_pushdown", 1, "g"))); loseLink()
        val order = mutableListOf<String>()
        repeat(4) { order += value<String>("setId"); doSet(8); pass(21_000) }
        assertEquals(listOf("s00", "s10", "s01", "s11"), order)
    }

    @Test fun aOneArmSetWaitsForTheOtherArm() {
        begin(listOf(set(0, "single_arm_dumbbell_curl", 0), set(0, "single_arm_dumbbell_curl", 1))); loseLink()
        doSet(8)
        assertEquals(UnilateralStage.OTHER_SIDE_WORKING, value<UnilateralProgress?>("unilateralProgress")?.stage)
        assertTrue(done().isEmpty())
        control(WatchWorkoutAction.COMPLETE_OTHER_SIDE)
        assertEquals("s01 run=false rest=true", at())
        val set = done().single(); assertEquals(8, set.reps); assertEquals(UnilateralStage.BOTH_COMPLETE, set.unilateral?.stage); assertEquals(8, set.unilateral?.otherReps)
    }

    @Test fun anAnswerThatGotLostDoesNotTurnTheFirstArmIntoTheSecond() {
        val sets = listOf(set(0, "single_arm_dumbbell_curl", 0), set(0, "single_arm_dumbbell_curl", 1))
        begin(sets); doSet(8)
        val arm = UnilateralProgress(UnilateralStage.OTHER_SIDE_WORKING, 8, SetRepSource.WATCH, otherStartedAtMs = now)
        fromPhone(WearSync.workoutCommand(workout(sets.mapIndexed { i, s -> if (i == 0) s.copy(unilateral = arm) else s }).copy(restRev = 1), "SYNC", null, now)
            .let { command -> WearSync.parse(command).toMutableList().also { it[11] = "WORKING" }.joinToString("|") })
        assertNotNull(value<String?>("pendingCompletion"))
        loseLink(); pass(10_000)
        assertEquals("s00 run=false rest=false", at()); assertTrue(done().isEmpty())
        control(WatchWorkoutAction.COMPLETE_OTHER_SIDE)
        assertEquals("s01 run=false rest=true", at()); assertEquals(listOf(8), done().map { it.reps })
    }

    @Test fun aHeldFirstArmDoesNotKeepThePhoneOutForever() {
        val sets = listOf(set(0, "single_arm_dumbbell_curl", 0), set(0, "single_arm_dumbbell_curl", 1))
        begin(sets); loseLink(); doSet(8)
        ack(here = false); assertTrue(done().isEmpty())
        fun elsewhere() = fromPhone(WearSync.workoutCommand(workout(sets.mapIndexed { i, s -> if (i == 0) s.copy(completed = true, performedReps = 8) else s }).copy(setIndex = 1, restRev = 2), "SET", null, now))
        elsewhere(); assertEquals(listOf(8), done().map { it.reps })
        ack(here = false); elsewhere()
        assertEquals("s01 run=true rest=false", at()); assertFalse(away().active)
    }

    @Test fun aPausedFirstArmStillLetsTheWorkoutEndAfterARestart() {
        begin(listOf(set(0, "single_arm_dumbbell_curl", 0), set(0, "single_arm_dumbbell_curl", 1))); loseLink()
        doSet(7)
        controller.destroy(); controller = Robolectric.buildService(WearWorkoutService::class.java).create(); pass(100)
        ack(here = true)
        val arm = value<UnilateralProgress?>("unilateralProgress")!!
        val sets = listOf(set(0, "single_arm_dumbbell_curl", 0).copy(unilateral = arm), set(0, "single_arm_dumbbell_curl", 1))
        fromPhone(WearSync.workoutCommand(workout(sets).copy(restRev = 1), "SYNC", null, now)
            .let { command -> WearSync.parse(command).toMutableList().also { it[11] = "PAUSED" }.joinToString("|") })
        assertTrue(value("paused"))
        fromPhone(WearSync.richCommand("COMPLETE", "w", "", "", 0, 0, null, 0) + "|0")
        assertNull("The first arm was already delivered", value("pendingCompletion"))
        assertEquals("", value("sessionId"))
    }

    @Test fun theFinishOnThePhoneStillGetsTheSets() {
        begin(listOf(set(0, "single_arm_dumbbell_curl", 0), set(0, "single_arm_dumbbell_curl", 1))); loseLink()
        doSet(8)
        fromPhone(WearSync.richCommand("COMPLETE", "w", "", "", 0, 0, null, 0) + "|0")
        assertEquals("", value("sessionId"))
        assertEquals(listOf(8), done().map { it.reps })
        assertTrue(AwayWorkout.waiting(org.json.JSONObject(app.getSharedPreferences("workout-runtime", 0).getString("state", null)!!)))
    }
}
