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

/** Tapping the check on a row drawn before the watch finished the first arm must not also finish the other arm. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StaleScreenCheckTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun stored() = SessionStore(app).loadActive().getOrThrow()!!
    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
    private fun call(owner: Any, name: String, vararg args: Any?): Any? =
        owner.javaClass.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(owner, *args)
    private fun actions(activity: MainActivity) = field(activity, "workoutActions") as WorkoutActions
    private fun model(activity: MainActivity) = call(activity, "buildWorkoutModel", field(activity, "activeWorkout")) as WorkoutUiModel

    private fun seedFirstArm() {
        assertFalse(OneArmSetting.isEnabled(app))
        val set = PlannedSetSnapshot(0, "single_arm_cable_reverse_fly", 0, 12, 5.0, false, exerciseName = "원암 케이블 리버스 플라이",
            restSeconds = 60, setId = "set-0", attemptId = "attempt-0", identityRequired = true)
        assertTrue(SessionStore(app).saveActive(WorkoutSnapshot(sessionId = "screen-race", routineId = "r", routineName = "r",
            exerciseIndex = 0, setIndex = 0, plannedSets = listOf(set), performedReps = mapOf("single_arm_cable_reverse_fly" to 0),
            phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1,
            pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())))
    }

    private fun watchFinishesFirstArm() {
        val completion = WearSync.liveState("screen-race", "single_arm_cable_reverse_fly", "원암 케이블 리버스 플라이",
            0, 12, 12, 5.0, 80, "SET_COMPLETE", false, completionId = "first-arm", setId = "set-0", attemptId = "attempt-0")
        PhoneSessionController(SessionStore(app)) { _, _ -> }.receiveCompletion(completion, 1_000).getOrThrow()
        assertEquals(UnilateralStage.OTHER_SIDE_WORKING, stored().plannedSets.single().unilateral!!.stage)
    }

    @Test fun aCheckDrawnBeforeTheWatchFinishedTheFirstArmIsRefused() {
        seedFirstArm()
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity = controller.get()
            call(activity, "refreshActiveSession")
            val drawn = model(activity).exercises.single().sets.single()
            val screenRevision = drawn.expectedRevision ?: error("row must carry the revision it was drawn with")

            watchFinishesFirstArm() // Screen has not refreshed yet.

            actions(activity).onToggleSet(0, 0, screenRevision)

            val after = stored().plannedSets.single()
            assertFalse(after.completed)
            assertEquals(UnilateralStage.OTHER_SIDE_WORKING, after.unilateral!!.stage)
            assertNull(after.unilateral!!.otherReps)
            assertEquals(WorkoutPhase.WORKING, stored().phase)
        } finally { controller.destroy() }
    }

    @Test fun aCheckOnTheRefreshedScreenCompletesTheOtherSideAsBefore() {
        seedFirstArm()
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity = controller.get()
            call(activity, "refreshActiveSession")
            watchFinishesFirstArm()
            call(activity, "refreshActiveSession")
            val fresh = model(activity).exercises.single().sets.single()
            val screenRevision = fresh.expectedRevision ?: error("row must carry the revision it was drawn with")

            actions(activity).onToggleSet(0, 0, screenRevision)

            val after = stored().plannedSets.single()
            assertTrue(after.completed)
            assertEquals(12, after.performedReps)
            assertEquals(12, after.unilateral!!.otherReps)
            assertTrue(after.unilateral!!.otherReps != null)
        } finally { controller.destroy() }
    }
}
