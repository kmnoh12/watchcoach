package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The exercise list opened by the real screen: each exercise is picked once, and only this visit's picks come out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SelectOnceSessionTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private fun field(activity: MainActivity, name: String): Any? =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun call(activity: MainActivity, name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(activity, *args)

    private fun onScreen(block: (MainActivity) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try { block(controller.get()) } finally { controller.pause().stop().destroy() }
    }

    private fun exercise(activity: MainActivity, id: String) =
        call(activity, "newRoutineExercise", WorkoutData.catalog.first { it.id == id }) as RoutineExercise

    @Suppress("UNCHECKED_CAST")
    private fun routine(activity: MainActivity, vararg ids: String): WorkoutRoutine =
        (field(activity, "routines") as List<WorkoutRoutine>).first().also { routine ->
            routine.exercises.clear()
            ids.forEach { routine.exercises += exercise(activity, it) }
        }

    /** Everything about the list that a removal must leave alone. */
    private fun picture(items: List<RoutineExercise>) = items.map { item -> Triple(item.exercise.id, item.restSeconds, item.sets.map { it.toString() }) }

    private fun picks(activity: MainActivity) = field(activity, "libraryPicks") as LibraryPicks
    private fun tap(activity: MainActivity, id: String) = picks(activity).toggle(WorkoutData.catalog.first { it.id == id })
    private fun checked(activity: MainActivity, id: String) = id in picks(activity).added()
    private fun removable(activity: MainActivity, id: String) = id in picks(activity).removable()

    @Test fun aRoutineTakesAPickOnceAndGivesOnlyThatOneBack() = onScreen { activity ->
        val routine = routine(activity, "incline_bench", "cable_pushdown")
        routine.exercises.forEach { item -> item.sets.forEach { it.superset = "s1" } }
        call(activity, "openRoutineLibrary", routine, null)
        val before = picture(routine.exercises)

        assertTrue(checked(activity, "incline_bench"))
        assertFalse(removable(activity, "incline_bench"))
        tap(activity, "incline_bench")
        assertEquals(before, picture(routine.exercises))
        assertTrue(checked(activity, "incline_bench"))

        assertFalse(checked(activity, "flat_bench"))
        tap(activity, "flat_bench")
        assertEquals(listOf("incline_bench", "cable_pushdown", "flat_bench"), routine.exercises.map { it.exercise.id })
        assertTrue(removable(activity, "flat_bench"))
        assertTrue(checked(activity, "flat_bench"))

        tap(activity, "flat_bench")
        assertEquals(before, picture(routine.exercises))
        assertFalse(checked(activity, "flat_bench"))
        assertFalse(checked(activity, "flat_bench"))
    }

    @Test fun anEmptyNewRoutineAndFreeWorkoutCanBeEmptiedAgain() = onScreen { activity ->
        val routine = routine(activity)
        call(activity, "openRoutineLibrary", routine, null)
        tap(activity, "flat_bench"); assertEquals(1, routine.exercises.size)
        tap(activity, "flat_bench"); assertTrue(routine.exercises.isEmpty())

        call(activity, "openFreeLibrary")
        @Suppress("UNCHECKED_CAST")
        val free = field(activity, "freeExercises") as MutableList<RoutineExercise>
        tap(activity, "incline_bench"); tap(activity, "flat_bench")
        assertEquals(listOf("incline_bench", "flat_bench"), free.map { it.exercise.id })
        tap(activity, "flat_bench")
        assertEquals(listOf("incline_bench"), free.map { it.exercise.id })
        // Opened again, what was picked before belongs to the workout.
        call(activity, "openFreeLibrary")
        tap(activity, "incline_bench")
        assertEquals(listOf("incline_bench"), free.map { it.exercise.id })
    }

    @Test fun anOldRoutineWithTheSameExerciseTwiceStaysAsItIs() = onScreen { activity ->
        val routine = routine(activity, "flat_bench", "flat_bench")
        call(activity, "openRoutineLibrary", routine, null)
        val before = picture(routine.exercises)
        assertTrue(checked(activity, "flat_bench"))
        tap(activity, "flat_bench")
        assertEquals(before, picture(routine.exercises))
    }

    private fun seedRunning() {
        fun set(exercise: Int, id: String, index: Int, group: String?, done: Boolean) =
            PlannedSetSnapshot(exercise, id, index, 10, 20.0, done, exerciseName = WorkoutData.catalog.first { it.id == id }.name,
                restSeconds = 90, exerciseRestSeconds = 90, setId = "$id-$index", attemptId = "try-$id-$index",
                identityRequired = true, superset = group)
        val sets = listOf("incline_bench" to "s1", "cable_pushdown" to "s1", "lat_pull_down" to null)
            .flatMapIndexed { e, (id, group) -> List(2) { set(e, id, it, group, e == 0 && it == 0) } }
        val store = SessionStore(app); store.loadActive()
        check(store.saveActive(WorkoutSnapshot(sessionId = "phone-once", routineId = "routine", exerciseIndex = 1, setIndex = 0,
            plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = System.currentTimeMillis(), pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())))
    }

    private fun stored() = SessionStore(app).loadActive().getOrThrow()!!.let { s ->
        Triple(s.exerciseIndex, s.setIndex, s.plannedSets.map { listOf(it.exerciseId, it.setId, it.completed, it.targetReps, it.weightKg, it.superset) })
    }

    private fun running(activity: MainActivity): Pair<Any, WorkoutRoutine> {
        val workout = field(activity, "activeWorkout")!!
        val routine = workout.javaClass.getDeclaredField("routine").apply { isAccessible = true }.get(workout) as WorkoutRoutine
        return workout to routine
    }

    @Test fun aRunningWorkoutTakesBackItsPickWithoutANoticeOrAnyOtherChange() {
        seedRunning()
        onScreen { activity ->
            val (workout, routine) = running(activity)
            call(activity, "openRoutineLibrary", routine, workout)
                val before = picture(routine.exercises)
            val storedBefore = stored()
            tap(activity, "incline_bench")   // has a finished set
            tap(activity, "flat_bench")
            assertTrue(stored().third.any { it[0] == "flat_bench" })
            tap(activity, "flat_bench")
            assertEquals(before, picture(routine.exercises))
            assertEquals(storedBefore, stored())
        }
    }

    @Test fun aPickWithAFinishedSetCanNoLongerBeTakenBack() {
        seedRunning()
        onScreen { activity ->
            val (workout, routine) = running(activity)
            call(activity, "openRoutineLibrary", routine, workout)
                tap(activity, "flat_bench")
            routine.exercises.last().sets[0].completed = true
            tap(activity, "flat_bench")
            assertEquals("flat_bench", routine.exercises.last().exercise.id)
            assertTrue(checked(activity, "flat_bench"))
            assertFalse(removable(activity, "flat_bench"))
        }
    }
}
