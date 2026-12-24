package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.os.Looper
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSessionReducer
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Two workout endings that were left out: swiping a finished workout away and deleting its last open set. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FlowLeftoversTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val curl = "dumbbell_curl"
    private val routineId = "flow-leftovers-routine"

    private fun saveRoutine() {
        val routine = WorkoutData.defaultRoutines().first().copy(id = routineId, name = "흐름 확인 루틴", lastPerformedEpochDay = null)
        val store = RoutineLibraryStore(app)
        assertTrue(store.load().isSuccess)
        assertTrue(store.save(RoutineLibrary(listOf(routine), emptyList())).isSuccess)
    }

    private fun set(exerciseId: String, index: Int, completed: Boolean) = PlannedSetSnapshot(
        0, exerciseId, index, 10, 20.0, completed,
        performedReps = if (completed) 10 else null,
        repSource = if (completed) SetRepSource.MANUAL else null,
        exerciseName = WorkoutData.catalog.first { it.id == exerciseId }.name,
        equipment = WorkoutData.catalog.first { it.id == exerciseId }.equipment,
        restSeconds = 90, exerciseRestSeconds = 90,
        setId = "$exerciseId-$index", attemptId = "try-$exerciseId-$index", identityRequired = true,
    )

    private fun snapshot(sessionId: String, sets: List<PlannedSetSnapshot>, startedAtMs: Long = System.currentTimeMillis()) = WorkoutSnapshot(
        sessionId = sessionId, routineId = routineId, exerciseIndex = 0, setIndex = 0, plannedSets = sets,
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = startedAtMs, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = sets.filter { it.completed }.lastOrNull()?.setId, captureStates = emptyMap(),
    )

    private fun dayOf(atMs: Long) = Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
    private fun stored() = SessionStore(app).loadActive().getOrThrow()!!
    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)
    private fun actions(activity: MainActivity) = field(activity, "workoutActions") as WorkoutActions
    private fun onScreen(block: (MainActivity) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try { block(controller.get()) } finally { controller.destroy() }
    }
    private fun seedOpenLastSet(sessionId: String): WorkoutSnapshot {
        val before = snapshot(sessionId, listOf(set(curl, 0, completed = true), set(curl, 1, completed = false)))
            .copy(setIndex = 1)
        SessionStore(app).loadActive()
        assertTrue(SessionStore(app).saveActive(before))
        return stored()
    }

    @Test fun swipingAwayAfterTheLastSetIsCompletedUpdatesTheRoutinesLastDay() {
        saveRoutine()
        val startedAtMs = System.currentTimeMillis() - 2 * 86_400_000L
        val finished = snapshot("flow-swipe", listOf(set(curl, 0, completed = true)), startedAtMs)
        SessionStore(app).loadActive()
        assertTrue(SessionStore(app).saveActive(finished))
        assertTrue(WorkoutTermination(app).stopRemoved().isSuccess)
        assertTrue(FinishedWorkoutStore(app).has("flow-swipe"))
        assertEquals(dayOf(startedAtMs),
            RoutineLibraryStore(app).load().getOrThrow()!!.routines.single { it.id == routineId }.lastPerformedEpochDay)
    }

    @Test fun deletingTheLastOpenSetFinishesTheWorkout() {
        saveRoutine()
        val seeded = seedOpenLastSet("flow-delete")
        val day = dayOf(seeded.startedAtMs)
        onScreen { activity ->
            actions(activity).onRemoveSet(0, 1)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_000))
            assertTrue("The finished workout is recorded", FinishedWorkoutStore(app).has("flow-delete"))
            assertNull("The active session closes", SessionStore(app).loadActive().getOrThrow())
            assertNull("The workout screen closes", field(activity, "activeWorkout"))
            assertEquals(day,
                RoutineLibraryStore(app).load().getOrThrow()!!.routines.single { it.id == routineId }.lastPerformedEpochDay)
        }
    }

    @Test fun undoingTheDeletionOfTheLastOpenSetKeepsTheWorkoutRunning() {
        saveRoutine()
        seedOpenLastSet("flow-undo")
        onScreen { activity ->
            actions(activity).onRemoveSet(0, 1)
            actions(activity).onUndoRemoveSet()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_000))
            assertFalse("An undone delete leaves no finished record", FinishedWorkoutStore(app).has("flow-undo"))
            assertNotNull("An undone delete keeps the workout active", field(activity, "activeWorkout"))
            val active = stored()
            assertEquals(listOf("$curl-0", "$curl-1"), active.plannedSets.map { it.setId })
            assertEquals("$curl-1", WorkoutSessionReducer.nextPendingSet(active)!!.setId)
            assertNull("An undone delete is not a last workout",
                RoutineLibraryStore(app).load().getOrThrow()!!.routines.single { it.id == routineId }.lastPerformedEpochDay)
        }
    }
}
