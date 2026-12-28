package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Cardio sits in a routine like any exercise: set the machine beforehand, start, and it runs with those values in its turn. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardioRoutineFlowTest {
    @Test fun valuesSetBeforeTheStartStayInTheRoutineAndReachTheWatchInTheirTurn() {
        val app = RuntimeEnvironment.getApplication()
        fun item(id: String) = ExerciseDefaults.newExercise(WorkoutData.catalog.single { it.id == id }, null, emptyList(), 60)
        val library = RoutineLibrary(listOf(WorkoutRoutine("custom_mixed", "섞은 루틴", "하체", "오늘",
            mutableListOf(item("leg_press"), item("cardio_incline"), item("leg_press")))), emptyList())
        RoutineLibraryStore(app).apply { load().getOrThrow() }.save(library).getOrThrow()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun call(name: String, vararg args: Any?) = MainActivity::class.java.declaredMethods
            .single { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(activity, *args)
        fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
        @Suppress("UNCHECKED_CAST") val routine = (field("routines") as List<WorkoutRoutine>).single { it.id == "custom_mixed" }

        call("showExercisePreview", routine, 1)
        val chosen = CardioSettings(CardioMachine.INCLINE, speedTenths = 52, gradeHalves = 24)
        (field("workoutActions") as WorkoutActions).onCardioChange(1, chosen)
        assertNull(SessionStore(app).loadActive().getOrThrow())
        val saved = RoutineLibraryStore(app).load().getOrThrow()!!.routines.single { it.id == "custom_mixed" }
        assertEquals(chosen, saved.exercises[1].sets.single().cardioSettings)

        call("startWorkout", routine, 0, 0, null)
        val store = SessionStore(app)
        val started = store.loadActive().getOrThrow()!!
        val now = System.currentTimeMillis()
        val turn = started.copy(phase = WorkoutPhase.WORKING, restEndAtMs = 0, exerciseIndex = 1, setIndex = 0,
            plannedSets = started.plannedSets.map { if (it.exerciseIndex == 0) it.copy(completed = true, performedReps = 10, repSource = SetRepSource.MANUAL) else it })
        check(store.saveActive(turn))
        val current = store.loadActive().getOrThrow()!!
        assertEquals("cardio_incline", WorkoutSessionReducer.nextPendingSet(current)!!.exerciseId)
        val command = WearSync.parse(WearSync.withSetClock(PhoneSessionController.command(current, "SET"), current, now))
        assertEquals("cardio_incline", command[3])
        assertEquals(chosen, CardioSettings.decode(command[40]))
    }

    @Test fun legacyCardioTargetDurationIsNotSentToWatchOrShownBeforeCompletionWhileHoldKeepsItsTarget() {
        val app = RuntimeEnvironment.getApplication()
        val cardio = ExerciseDefaults.newExercise(WorkoutData.catalog.single { it.id == "cardio_incline" }, null, emptyList(), 60).apply {
            sets.single().targetDurationSeconds = 1200 // legacy 0.2.62 target time left in routine
        }
        val plank = ExerciseDefaults.newExercise(WorkoutData.catalog.first { it.kind == ExerciseKind.HOLD }, null, emptyList(), 60).apply {
            sets.first().targetDurationSeconds = 45
        }
        val routine = WorkoutRoutine("legacy_cardio", "유산소+버티기", "전신", "오늘", mutableListOf(cardio, plank))
        val workout = MainActivity.ActiveWorkout(routine = routine, startedAtMs = System.currentTimeMillis() - 5_000L)

        val snapshot = ActiveWorkoutSnapshotMapper.toSnapshot(app, workout, 0L, 0L)
        val cardioSnap = snapshot.plannedSets.first { it.exerciseId == "cardio_incline" }
        val holdSnap = snapshot.plannedSets.first { it.exerciseKind == ExerciseKind.HOLD }
        assertNull("cardio must not carry legacy targetDurationSeconds", cardioSnap.targetDurationSeconds)
        assertEquals(45, holdSnap.targetDurationSeconds)

        val wire = WearSync.parse(WearSync.workoutCommand(snapshot, "SET", null, System.currentTimeMillis()))
        assertEquals("", wire[29])

        // Routine list subtitle hides legacy target time for incomplete cardio, and shows actual time once completed.
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val subtitleMethod = MainActivity::class.java.getDeclaredMethod("routineSubtitle", RoutineExercise::class.java).apply { isAccessible = true }
        val beforeSubtitle = subtitleMethod.invoke(activity, cardio) as String
        assertFalse("legacy 20:00 target leaked into routine list: $beforeSubtitle", beforeSubtitle.contains("20:00"))

        cardio.sets.single().completed = true
        cardio.sets.single().durationSeconds = 900
        val afterSubtitle = subtitleMethod.invoke(activity, cardio) as String
        assertTrue("completed actual time 15:00 should appear: $afterSubtitle", afterSubtitle.contains("15:00"))
    }
}
