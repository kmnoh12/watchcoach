package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.Intent
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Deleting, undoing, pausing and starting while a set, a rest or the opening countdown runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InterruptedSetTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val curl = "dumbbell_curl"; private val press = "leg_press"
    private fun stored() = SessionStore(app).loadActive().getOrThrow()!!
    private fun next() = WorkoutSessionReducer.nextPendingSet(stored())
    private fun command() = WearSync.parse(PhoneCommandOutbox(app).pending()!!)

    private fun seed(vararg exercises: Pair<String, Int>, done: Int = 0, change: (WorkoutSnapshot) -> WorkoutSnapshot = { it }): WorkoutSnapshot {
        val sets = exercises.flatMapIndexed { e, (id, count) -> List(count) { i ->
            val definition = WorkoutData.catalog.first { it.id == id }
            PlannedSetSnapshot(e, id, i, 10, 20.0, e == 0 && i < done, performedReps = if (e == 0 && i < done) 10 else null,
                repSource = if (e == 0 && i < done) SetRepSource.WATCH else null, exerciseName = definition.name, equipment = definition.equipment,
                restSeconds = 90, exerciseRestSeconds = 90, setId = "$id-$i", attemptId = "try-$id-$i", identityRequired = true)
        } }
        val snapshot = WorkoutSnapshot(sessionId = "phone-interrupted", routineId = "routine", exerciseIndex = 0, setIndex = done.coerceAtMost(exercises[0].second - 1),
            plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = System.currentTimeMillis(), pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = sets.getOrNull(done - 1)?.let { SetIdentity.completionKey("phone-interrupted", it) }, captureStates = emptyMap())
        val store = SessionStore(app); store.loadActive()
        check(store.saveActive(change(snapshot)))
        return stored()
    }
    private fun resting(snapshot: WorkoutSnapshot) = snapshot.copy(phase = WorkoutPhase.RESTING, restEndAtMs = System.currentTimeMillis() + 60_000)

    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)
    private fun actions(activity: MainActivity) = field(activity, "workoutActions") as WorkoutActions
    private fun call(activity: MainActivity, name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(activity, *args)
    private fun onScreen(block: (MainActivity) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try { block(controller.get()) } finally { controller.destroy() }
    }

    @Test fun anEmptiedPlanTellsTheWatchThatTheWorkoutMayStillGoOnButTheFinishDoesNot() {
        seed(curl to 2, done = 1)
        onScreen { activity ->
            actions(activity).onRemoveSet(0, 1)
            assertEquals("COMPLETE", command()[1])
            assertTrue(WearSync.mayGoOn(command()))
            actions(activity).onUndoRemoveSet()
            assertEquals(listOf("SYNC", "$curl-1"), command().let { listOf(it[1], it[13]) })
            call(activity, "finishWorkout")
            assertEquals("COMPLETE", command()[1])
            assertFalse(WearSync.mayGoOn(command()))
        }
    }
}
