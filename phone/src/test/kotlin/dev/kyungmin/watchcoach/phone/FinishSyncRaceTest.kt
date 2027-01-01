package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.SharedPreferences
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

/** Finish-moment ANR/deadlock and watch-count race regression guards (F1 & F2). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FinishSyncRaceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SessionStore(app)
    private val now = System.currentTimeMillis()

    private fun set(index: Int, completed: Boolean = false, reps: Int? = if (completed) 10 else null) = PlannedSetSnapshot(
        0, "dumbbell_curl", index, 10, 20.0, completed, exerciseName = "덤벨 컬", restSeconds = 60,
        setId = "set-$index", attemptId = "try-$index", identityRequired = true,
        performedReps = reps, repSource = reps?.let { SetRepSource.WATCH },
    )

    private fun snapshot(id: String = "finish-race", sets: List<PlannedSetSnapshot> = listOf(set(0, true, 10), set(1, false))) =
        WorkoutSnapshot(
            sessionId = id, routineId = "r", routineName = "팔", exerciseIndex = 0, setIndex = 1,
            plannedSets = sets, performedReps = mapOf("dumbbell_curl" to sets.filter { it.completed }.sumOf { it.performedReps ?: 0 }),
            phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = now - 300_000L, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap(),
        )

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
    private fun method(owner: Any, name: String) = owner.javaClass.declaredMethods.first { it.name == name }.apply { isAccessible = true }

    @Test
    fun savedResultAnalysisLoadsWhileWatchHoldsWorkoutLock() {
        val finished = FinishedWorkoutStore(app)
        val cardio = CardioRecord(java.util.UUID.randomUUID().toString(), now - 1_606_000L, 1_606_000,
            CardioSettings(CardioMachine.INCLINE), 183, 216, 125)
        assertTrue(finished.importCardio(cardio, false))
        val strength = snapshot("saved-strength")
        finished.finish(strength, strength.routineName, 5)
        val read = FutureTask {
            SetAnalysisStore(app).loadForSession(cardio.id)
            requireNotNull(WorkoutRecordCoordinator.loadFinishedWorkoutResult(app, strength.sessionId))
        }
        val reader = thread(start = false, isDaemon = true) { read.run() }
        try {
            // A watch completion already owns this lock when it enters the finished store.
            synchronized(WorkoutRuntimeLock.monitor) {
                reader.start()
                reader.join(5_000)
                assertFalse("Result analysis blocked in ${reader.stackTrace.joinToString("\n")}", reader.isAlive)
            }
        } finally {
            reader.join(5_000)
        }
        val past = read.get()
        assertEquals(1, past.completedSets)
        assertEquals(cardio, loadResultPresentation(app, cardio.id).cardioOnly.single())
        assertEquals(1, loadResultPresentation(app, past.sessionId).setCount)
    }

    @Test
    fun finishingWorkoutWhileWearingLockIsContendedDoesNotDeadlock() {
        val snap = snapshot("finish-lock")
        assertTrue(store.saveActive(snap))
        // 1. Deterministic lock-order proof: while a thread holds WorkoutRuntimeLock.monitor (as finishWorkout does),
        // another thread entering WorkoutWearingStore.beginSession (WorkoutWearingStore.lock -> WorkoutRuntimeLock.monitor)
        // must never deadlock with binding or enqueuing COMPLETE.
        val holdingRuntime = CountDownLatch(1)
        lateinit var wearingWorker: Thread
        val finishWorker = thread(start = false, isDaemon = true) {
            synchronized(WorkoutRuntimeLock.monitor) {
                holdingRuntime.countDown()
                while (wearingWorker.state != Thread.State.BLOCKED && wearingWorker.state != Thread.State.TERMINATED) {
                    Thread.sleep(5)
                }
                val complete = WearSync.complete(snap, mayGoOn = false)
                assertEquals(complete, WorkoutWearingStore(app).bind(complete).getOrThrow())
                PhoneCommandOutbox(app).enqueue(complete)
            }
        }
        wearingWorker = thread(start = false, isDaemon = true) {
            holdingRuntime.await()
            WorkoutWearingStore(app).beginSession("other-session", null)
        }
        finishWorker.start(); wearingWorker.start()
        finishWorker.join(5_000); wearingWorker.join(5_000)
        assertFalse("finish worker deadlocked with WorkoutWearingStore", finishWorker.isAlive)
        assertFalse("wearing worker deadlocked with WorkoutRuntimeLock", wearingWorker.isAlive)

        // 2. Main-thread MainActivity.finishWorkout() completes cleanly and enqueues COMPLETE.
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val active = method(activity, "restoreActiveWorkout").invoke(activity)!!
            field(activity, "activeWorkout").set(activity, active)
            method(activity, "finishWorkout").invoke(activity)
            assertNull(store.loadActive().getOrThrow())
            assertEquals("COMPLETE", WearSync.parse(PhoneCommandOutbox(app).pending()!!)[1])
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun awayReportArrivingBetweenRecordAndCloseIsSavedInsteadOfDropped() {
        val snap = snapshot("away-race")
        assertTrue(store.saveActive(snap))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val awayReport = AwayReport(
            sessionId = "away-race", seq = 5L, setId = "", attemptId = "", phase = AwayPhase.WAITING,
            entries = listOf(AwayEntry.Done("done-1", "set-1", "try-1", now - 2_000L, "dumbbell_curl", 1, 8, SetRepSource.WATCH, null, null, null)),
        ).encode()
        val sent = mutableListOf<Pair<String, String>>()
        var awayThread: Thread? = null
        val onRecorded = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            if (awayThread == null) {
                awayThread = thread(isDaemon = true) {
                    PhoneSessionController(SessionStore(app)) { p, v -> sent += p to v }
                        .receiveAway(awayReport, now).getOrThrow()
                }.also { it.join(2_000) }
            }
        }
        val finishedPrefs = app.getSharedPreferences("finished-workouts", Context.MODE_PRIVATE)
        finishedPrefs.registerOnSharedPreferenceChangeListener(onRecorded)
        try {
            val activity = controller.get()
            val active = method(activity, "restoreActiveWorkout").invoke(activity)!!
            field(activity, "activeWorkout").set(activity, active)
            method(activity, "finishWorkout").invoke(activity)
            requireNotNull(awayThread).join(5_000)

            val saved = FinishedWorkoutStore(app).evidenceForSessions(setOf("away-race")).single().snapshot
            assertTrue("away set must be saved in finished workout", saved.plannedSets[1].completed)
            assertEquals(8, saved.plannedSets[1].performedReps)
            assertTrue(sent.any { it.first == WearSync.PATH_AWAY_ACK })
        } finally {
            finishedPrefs.unregisterOnSharedPreferenceChangeListener(onRecorded)
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun finishWorkoutRefreshesResultScreenWithWatchSetMergedAtFinishInstant() {
        val snap = snapshot("merge-result")
        assertTrue(store.saveActive(snap))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val active = method(activity, "restoreActiveWorkout").invoke(activity)!!
            field(activity, "activeWorkout").set(activity, active)

            // Watch completes set-1 in SessionStore right before user taps Finish (UI hasn't refreshed yet).
            val completion = WearSync.liveState("merge-result", "dumbbell_curl", "덤벨 컬", 1, 9, 10, 20.0, 110,
                "SET_COMPLETE", false, completionId = "c-1", setId = "set-1", attemptId = "try-1")
            assertTrue(PhoneSessionController(SessionStore(app)) { _, _ -> }.receiveCompletion(completion, now).getOrThrow() is SetCompletionResult.Applied)

            method(activity, "finishWorkout").invoke(activity)
            val result = field(activity, "lastWorkoutResult").get(activity)!!
            assertEquals("result UI must include the watch set merged during finish", 2, field(result, "completedSets").get(result))
            val saved = FinishedWorkoutStore(app).evidenceForSessions(setOf("merge-result")).single().snapshot
            assertEquals(9, saved.plannedSets[1].performedReps)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun endWorkoutSaveKeepsWatchCountArrivingDuringTermination() {
        val snap = snapshot("end-race")
        assertTrue(store.saveActive(snap))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val count = WearSync.liveState("end-race", "dumbbell_curl", "덤벨 컬", 1, 7, 10, 20.0, 110,
            "SET_COMPLETE", false, completionId = "end-late", setId = "set-1", attemptId = "try-1")
        var listener: Thread? = null
        val onRecorded = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            if (listener == null) {
                listener = thread(isDaemon = true) {
                    PhoneSessionController(SessionStore(app)) { _, _ -> }.receiveCompletion(count, now).getOrThrow()
                }.also { it.join(2_000) }
            }
        }
        val finishedPrefs = app.getSharedPreferences("finished-workouts", Context.MODE_PRIVATE)
        finishedPrefs.registerOnSharedPreferenceChangeListener(onRecorded)
        try {
            val activity = controller.get()
            val active = method(activity, "restoreActiveWorkout").invoke(activity)!!
            field(activity, "activeWorkout").set(activity, active)
            MainActivity::class.java.getDeclaredMethod("endWorkout", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(activity, true)
            requireNotNull(listener).join(5_000)

            val saved = FinishedWorkoutStore(app).evidenceForSessions(setOf("end-race")).single().snapshot
            assertEquals(7, saved.plannedSets[1].performedReps)
        } finally {
            finishedPrefs.unregisterOnSharedPreferenceChangeListener(onRecorded)
            controller.pause().stop().destroy()
        }
    }
}
