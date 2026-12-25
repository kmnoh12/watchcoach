package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import dev.kyungmin.watchcoach.phone.ui.WorkoutUiModel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Small workout-flow defects found by reading the code on 2026-12-24. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FlowFixesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun stored() = SessionStore(app).loadActive().getOrThrow()!!
    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
    private fun call(owner: Any, name: String, vararg args: Any?) =
        owner.javaClass.declaredMethods.first { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(owner, *args)
    private fun actions(activity: MainActivity) = field(activity, "workoutActions") as WorkoutActions
    private fun withActivity(block: (MainActivity) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try { block(controller.get()) } finally { controller.destroy() }
    }
    @Suppress("UNCHECKED_CAST")
    private fun routine(activity: MainActivity) = (field(activity, "routines") as List<WorkoutRoutine>).first()
    private fun definition(id: String) = WorkoutData.catalog.first { it.id == id }

    /** A plank routine opened as a preview, the way tapping the exercise on the routine page does it. */
    private fun plankPreview(activity: MainActivity): WorkoutRoutine = routine(activity).also {
        assertTrue(activity.substituteRoutineExercise(it, 0, definition("plank")))
        call(activity, "showExercisePreview", it, 0)
    }

    @Test fun aHoldCheckedToStartTheWorkoutRecordsItsTarget() = withActivity { activity ->
        plankPreview(activity)
        actions(activity).onToggleSet(0, 0)
        val set = stored().plannedSets.first()
        assertTrue(set.completed)
        assertEquals(set.targetDurationSeconds, set.durationSeconds)
    }

    @Test fun thePreviewsPoundsStayWhenTheWorkoutStarts() = withActivity { activity ->
        plankPreview(activity)
        actions(activity).onToggleUnit(0)
        actions(activity).onToggleSet(0, 0)
        assertEquals(setOf("plank"), WorkoutUnitStore(app).poundExercises(stored().sessionId))
    }

    @Test fun aHoldsLastWeightIsLabelledInTheChosenUnit() = withActivity { activity ->
        FinishedWorkoutStore(app).finish(session(listOf(set("plank", 0, completed = true).copy(weightKg = 20.0, durationSeconds = 30))), "운동", 1)
        MainActivity::class.java.getDeclaredField("historyCache").apply { isAccessible = true }.set(activity, null)
        val routine = plankPreview(activity)
        actions(activity).onToggleUnit(0)
        val preview = field(activity, "previewWorkout")!!
        val model = call(activity, "buildWorkoutModel", preview) as WorkoutUiModel
        assertEquals("plank", routine.exercises.first().exercise.id)
        assertEquals("44.1lb × 0:30", model.exercises.first().sets.first().previous)
    }

    private fun set(id: String, index: Int, completed: Boolean = false, rest: Int = 90) = PlannedSetSnapshot(0, id, index, 10, 20.0, completed,
        performedReps = 10.takeIf { completed }, repSource = SetRepSource.MANUAL.takeIf { completed }, setId = "set-$index",
        attemptId = "attempt-$index", identityRequired = true, exerciseName = id, restSeconds = rest)

    private fun session(sets: List<PlannedSetSnapshot>) = WorkoutSnapshot(sessionId = "flow", routineId = "none", exerciseIndex = 0,
        setIndex = 0, plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0,
        pausedRestRemainingMs = 0, paused = false, startedAtMs = System.currentTimeMillis() - 60_000, pausedSinceMs = 0,
        totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())

    @Test fun aSetAddedDuringTheWorkoutKeepsTheBodyWeight() {
        val profiles = UserProfileStore(app)
        profiles.migrate()
        profiles.saveDeviceProfile((profiles.deviceProfile() ?: DeviceWorkoutProfile(WorkoutProfile())).let {
            it.copy(profile = it.profile.copy(weightKg = 70.0, weightMeasuredOn = "2026-12-01"))
        })
        val started = RoutineExercise(definition("weighted_pull_up"), mutableListOf(PlannedSet(10.0, 8, setId = "set-0")))
        ProgressionPlanStore(app).register("flow", WorkoutRoutine("none", "운동", "등", "오늘", mutableListOf(started)), listOf("set-0")).getOrThrow()
        val logged = ProgressionPlanStore(app).logs(session(listOf(set("weighted_pull_up", 0, true), set("weighted_pull_up", 1, true))), 1)
        assertEquals(listOf<Double?>(70.0, 70.0), logged.single().sets.map { it.bodyWeightKg })
    }

    private fun oneArmDone(): WorkoutSnapshot = session(listOf(set("one_arm_dumbbell_row", 0).copy(unilateral =
        UnilateralProgress(UnilateralStage.AWAITING_OTHER_SIDE, 10, SetRepSource.MANUAL)), set("external_rotation", 0).copy(
        exerciseIndex = 1, setId = "other", attemptId = "other-attempt")))

    @Test fun anExerciseWithOneArmDoneIsNotReplacedOrDeleted() {
        assertTrue(SessionStore(app).saveActive(oneArmDone()))
        withActivity { activity ->
            val running = field(field(activity, "activeWorkout")!!, "routine") as WorkoutRoutine
            assertFalse(activity.substituteRoutineExercise(running, 0, definition("plank")))
            call(activity, "takeBackExercise", running, 0)
            assertEquals("one_arm_dumbbell_row", running.exercises.first().exercise.id)
            assertEquals(10, stored().plannedSets.first().unilateral?.watchReps)
        }
    }

    @Test fun aRestoredRestKeepsTheSetsOwnLength() {
        val end = System.currentTimeMillis() + 100_000
        val done = set("external_rotation", 0, true, rest = 180)
        assertTrue(SessionStore(app).saveActive(session(listOf(done, set("external_rotation", 1))).copy(setIndex = 1,
            phase = WorkoutPhase.RESTING, restEndAtMs = end, lastCompletedSetKey = SetIdentity.completionKey("flow", done))))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try { assertEquals(end - 180_000, field(controller.get(), "activeRestStartAtMs")) }
        finally { controller.pause().stop().destroy() }
    }

    @Test fun aCheckDuringRestSaysToSkipTheRest() {
        val done = set("external_rotation", 0, true)
        assertTrue(SessionStore(app).saveActive(session(listOf(done, set("external_rotation", 1))).copy(setIndex = 1,
            phase = WorkoutPhase.RESTING, restEndAtMs = System.currentTimeMillis() + 100_000,
            lastCompletedSetKey = SetIdentity.completionKey("flow", done))))
        withActivity { activity ->
            actions(activity).onToggleSet(0, 1)
            assertFalse(stored().plannedSets[1].completed)
            assertEquals(app.getString(R.string.workout_skip_rest_first), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test fun peekingAtAnotherExerciseKeepsOneArmAttemptIdentity() {
        val active = oneArmDone().copy(plannedSets = oneArmDone().plannedSets.mapIndexed { i, s ->
            if (i == 0) s.copy(unilateral = UnilateralProgress(UnilateralStage.OTHER_SIDE_WORKING, 10, SetRepSource.WATCH, otherStartedAtMs = System.currentTimeMillis()))
            else s
        })
        assertTrue(SessionStore(app).saveActive(active))
        withActivity { activity ->
            val workout = field(activity, "activeWorkout")!!
            call(activity, "showWorkoutExercise", workout, 1)
            assertEquals("attempt-0", stored().plannedSets.first().attemptId)
            assertEquals(10, stored().plannedSets.first().unilateral?.watchReps)
        }
    }

    @Test fun terminationPreservesPoundsUnit() {
        val done = set("bench_press", 0, true)
        assertTrue(SessionStore(app).saveActive(session(listOf(done))))
        WorkoutUnitStore(app).save("flow", setOf("bench_press"))
        assertTrue(WorkoutTermination(app).stop(saveCompleted = true).isSuccess)
        assertTrue(FinishedWorkoutStore(app).usePounds("flow"))
    }
}
