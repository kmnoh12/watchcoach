package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The last exercise in the list is done but the second one was skipped: watch, preview and restore all go to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LeftoverExercisePhoneTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun set(exercise: Int, id: String, done: Boolean) = PlannedSetSnapshot(exercise, id, 0, 10, 20.0, done,
        performedReps = 10.takeIf { done }, repSource = SetRepSource.MANUAL.takeIf { done }, setId = "set-$exercise",
        attemptId = "attempt-$exercise", identityRequired = true, exerciseName = id, restSeconds = 90)

    private fun resting(endsInMs: Long): WorkoutSnapshot {
        val last = set(2, "lat_pull_down", true)
        return WorkoutSnapshot(sessionId = "leftover", routineId = "none", exerciseIndex = 2, setIndex = 0,
            plannedSets = listOf(set(0, "flat_bench", true), set(1, "external_rotation", false), last),
            performedReps = emptyMap(), phase = WorkoutPhase.RESTING, restEndAtMs = System.currentTimeMillis() + endsInMs,
            pausedRestRemainingMs = 0, paused = false, startedAtMs = System.currentTimeMillis() - 600_000, pausedSinceMs = 0,
            totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = SetIdentity.completionKey("leftover", last), captureStates = emptyMap())
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Test fun theWatchAndARestartGoToTheSkippedExercise() {
        val store = SessionStore(app)
        assertTrue(store.saveActive(resting(-1_000)))
        val commands = mutableListOf<String>()
        PhoneSessionController(store) { _, payload -> commands += payload }.advanceRest(System.currentTimeMillis()).getOrThrow()
        assertEquals("external_rotation", WearSync.parse(commands.single())[3])
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val workout = field(controller.get(), "activeWorkout").get(controller.get())!!
            assertEquals(1, field(workout, "exerciseIndex").get(workout))
            assertEquals(1, store.loadActive().getOrThrow()!!.exerciseIndex)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun theRestScreenTurnsToTheSkippedExerciseHalfWay() {
        assertTrue(SessionStore(app).saveActive(resting(30_000)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val workout = field(activity, "activeWorkout").get(activity)!!
            activity.javaClass.declaredMethods.first { it.name == "showNextExerciseMidRest" }.apply { isAccessible = true }
                .invoke(activity, workout)
            assertEquals(1, field(workout, "restingPageIndex").get(workout))
        } finally { controller.pause().stop().destroy() }
    }
}
