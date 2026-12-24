package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.LocalDate

/** docs/APP_QA5_20261201.md: back from a preview, routine edits that could not be saved, record delete side effects. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppQa5Test {
    private fun field(activity: MainActivity, name: String): Any? =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun call(activity: MainActivity, name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(activity, *args)
    @Suppress("UNCHECKED_CAST")
    private fun routines(activity: MainActivity) = field(activity, "routines") as MutableList<WorkoutRoutine>

    private fun launch() = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()

    // QA5-01: the system back gesture on an exercise preview went home; the on-screen arrow went back to the routine.
    @Test fun systemBackFromAnExercisePreviewReturnsToItsRoutine() {
        val controller = launch()
        try {
            val activity = controller.get()
            val routine = routines(activity)[1]
            call(activity, "showRoutine", routine, false, null, null, false, false)
            call(activity, "showExercisePreview", routine, 2)
            assertEquals("ACTIVE", field(activity, "currentScreen").toString())
            @Suppress("DEPRECATION") activity.onBackPressed()
            assertEquals("ROUTINE", field(activity, "currentScreen").toString())
            assertEquals(routine.id, (field(activity, "selectedRoutine") as WorkoutRoutine).id)
            assertNull("Leaving the preview drops it", field(activity, "previewWorkout"))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun freePreviewReturnsToFreeListWithEditsWithoutStartingOrSavingRoutine() {
        val controller = launch()
        try {
            val activity = controller.get()
            val librarySize = routines(activity).size
            val free = call(activity, "freeRoutine") as WorkoutRoutine
            free.exercises += call(activity, "newRoutineExercise", WorkoutData.catalog.first { it.id == "dumbbell_curl" }) as RoutineExercise
            call(activity, "showFreeWorkout")
            call(activity, "showExercisePreview", free, 0)
            assertEquals("ACTIVE", field(activity, "currentScreen").toString())
            val actions = field(activity, "workoutActions") as dev.kyungmin.watchcoach.phone.ui.WorkoutActions
            val count = free.exercises.first().sets.size
            actions.onAddSet(0)
            @Suppress("DEPRECATION") activity.onBackPressed()
            assertEquals("FREE", field(activity, "currentScreen").toString())
            assertNull(field(activity, "previewWorkout"))
            assertNull(field(activity, "activeWorkout"))
            assertEquals(librarySize, routines(activity).size)
            assertEquals(count + 1, (call(activity, "freeRoutine") as WorkoutRoutine).exercises.first().sets.size)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    // QA5-02: a routine made in the app kept "운동을 추가해 주세요" under its name after exercises were added.
    @Test fun aNewRoutinesMuscleLineFollowsItsExercises() {
        val curl = WorkoutData.catalog.first { it.id == "dumbbell_curl" }
        val press = WorkoutData.catalog.first { it.id == "leg_press" }
        val routine = WorkoutRoutine("custom_1", "새 루틴", EMPTY_ROUTINE_MUSCLES, "기록 없음", mutableListOf())
        assertEquals(EMPTY_ROUTINE_MUSCLES, routine.muscleSummary())
        routine.exercises += RoutineExercise(curl, mutableListOf(PlannedSet(10.0, 10)))
        routine.exercises += RoutineExercise(press, mutableListOf(PlannedSet(100.0, 10)))
        routine.exercises += RoutineExercise(curl, mutableListOf(PlannedSet(10.0, 10)))
        assertEquals("${curl.bodyCategory}, ${press.bodyCategory}", routine.muscleSummary())
        // A starter routine keeps its written line; emptied, it asks for exercises again.
        val starter = WorkoutData.defaultRoutines().first()
        assertEquals(starter.muscles, starter.muscleSummary())
        starter.exercises.clear()
        assertEquals(EMPTY_ROUTINE_MUSCLES, starter.muscleSummary())
    }

    // QA5-03: adding or removing an exercise whose save failed still changed the list on screen, and the next
    // successful save (a rename, a start) quietly wrote it.
    @Test fun aRoutineEditThatCouldNotBeSavedLeavesTheListAsStored() {
        val controller = launch()
        try {
            val activity = controller.get()
            val failing = RoutineLibraryStore(File(activity.filesDir, "qa5-failing.json")) { _, _ -> throw IOException("disk full") }
            failing.load().getOrThrow()
            MainActivity::class.java.getDeclaredField("routineLibraryStore\$delegate").apply { isAccessible = true }
                .set(activity, lazyOf(failing))
            val routine = routines(activity)[0]
            val before = routine.exercises.map { it.exercise.id }

            val added = call(activity, "addRoutineExercise", routine, WorkoutData.catalog.first { it.id == "dumbbell_curl" }) as Boolean
            assertFalse(added)
            assertEquals(before, routine.exercises.map { it.exercise.id })

            call(activity, "removeExerciseWithUndo", routine, 1, null, {})
            assertEquals(before, routine.exercises.map { it.exercise.id })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    /** The list already shows a move or a removal, so neither pops anything up. */
    @Test fun movingOrRemovingARoutineExerciseShowsNoNotice() {
        val controller = launch()
        try {
            val activity = controller.get()
            val routine = routines(activity)[0]
            val before = routine.exercises.map { it.exercise.id }
            org.robolectric.shadows.ShadowToast.reset()
            call(activity, "moveRoutineExercise", routine, 0, 1, null, false)
            call(activity, "finishRoutineMove", routine)
            call(activity, "removeExerciseWithUndo", routine, 2, null, {})
            assertEquals(listOf(before[1], before[0]) + before.drop(3), routine.exercises.map { it.exercise.id })
            assertEquals(null, org.robolectric.shadows.ShadowToast.getLatestToast())
            val overlays = MainActivity::class.java.getDeclaredField("overlays").apply { isAccessible = true }.get(activity)
                as dev.kyungmin.watchcoach.phone.ui.OverlayState
            assertEquals(null, overlays.undo)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun snapshot(id: String, routineId: String, startedAtMs: Long) =
        WorkoutSnapshot(sessionId = id, routineId = routineId, exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(PlannedSetSnapshot(0, "dumbbell_curl", 0, 10, 10.0, true, exerciseName = "덤벨 컬", performedReps = 10,
                repSource = SetRepSource.MANUAL, setId = "$id-set", attemptId = "a")),
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = startedAtMs, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())

    // QA5-04: deleting the routine's latest workout left the home row on "오늘" / "N일째 쉬는 루틴" for a deleted day.
    @Test fun deletingARoutinesLatestRecordMovesItsLastDayBack() {
        val controller = launch()
        try {
            val activity = controller.get()
            val routine = routines(activity)[2]
            val zone = java.time.ZoneId.systemDefault()
            val older = LocalDate.of(2026, 11, 20)
            val newer = LocalDate.of(2026, 11, 27)
            val store = FinishedWorkoutStore(RuntimeEnvironment.getApplication())
            store.finish(snapshot("old", routine.id, older.atTime(18, 0).atZone(zone).toInstant().toEpochMilli()), routine.name, 40)
            store.finish(snapshot("new", routine.id, newer.atTime(18, 0).atZone(zone).toInstant().toEpochMilli()), routine.name, 40)
            routines(activity)[2] = routine.copy(lastPerformedEpochDay = newer.toEpochDay())

            fun delete(sessionId: String, day: LocalDate) {
                val record = WorkoutRecord(day.toString(), routine.name, 40, 1, 100.0, sessionId)
                val outcome = requireNotNull(call(activity, "deleteRecordsNow", listOf(record), null))
                fun field(name: String) = outcome.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(outcome)
                assertEquals(0, field("failed"))
                call(activity, "afterRecordsDeleted", field("days"))
            }
            delete("new", newer)
            assertEquals(older.toEpochDay(), routines(activity)[2].lastPerformedEpochDay)
            delete("old", older)
            assertNull(routines(activity)[2].lastPerformedEpochDay)
            // The saved library holds the same, so a restart shows it too.
            val saved = RoutineLibraryStore(activity).load().getOrThrow()!!.routines.first { it.id == routine.id }
            assertNull(saved.lastPerformedEpochDay)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
