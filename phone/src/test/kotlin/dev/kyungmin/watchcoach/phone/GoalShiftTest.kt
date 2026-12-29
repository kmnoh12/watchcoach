package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoalShiftTest {
    private val top = 56.0 to 6
    private val light = 29.0 to 9
    private val retry = 56.0 to 7
    private val normal = listOf(20.0 to 8, top, light)

    private fun checkDay(
        actual: List<Pair<Double, Int>>,
        expected: List<Pair<Double, Int>>,
        edit: PhonePlanEdit? = null,
        pounds: Boolean = false,
        oneArm: Boolean = false,
        superset: Boolean = false,
        move: Boolean = false,
        reload: Boolean = false,
        toggleCarry: Boolean = false,
    ) {
        val screen = Robolectric.buildActivity(MainActivity::class.java).create().start()
        val app = screen.get()
        fun call(name: String, vararg args: Any?) = MainActivity::class.java.declaredMethods
            .single { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(app, *args)
        try {
            val id = if (oneArm) "one_arm_dumbbell_row" else "bench"
            val def = ExerciseDefinition(id, "row", "", "등", "덤벨", pattern = "row")
            val rows = normal.map { PlannedSet(it.first, 8) }.toMutableList()
            val routine = WorkoutRoutine("shift", "시험", "", "", mutableListOf(RoutineExercise(def, rows)))
            if (superset || move) {
                routine.exercises += RoutineExercise(def.copy(id = "other"), mutableListOf(PlannedSet(10.0, 8)))
                if (superset) routine.exercises.toggleSuperset(0)
            }
            @Suppress("UNCHECKED_CAST")
            val routines = MainActivity::class.java.getDeclaredField("routines").apply { isAccessible = true }
                .get(app) as MutableList<WorkoutRoutine>
            routines.add(0, routine)
            val unit = if (pounds) setOf(id) else emptySet()
            WorkoutUnitStore(app).saveDefaultUnitIsPounds(pounds)
            var active: MainActivity.ActiveWorkout? = null
            call("startWorkout", routine, 0, 0, { workout: MainActivity.ActiveWorkout -> active = workout })
            val day = requireNotNull(active)
            if (edit != null) assertEquals(true, call("editActivePlan", day, edit))
            if (move) assertTrue(RoutineListEditor.moveExercise(day.routine, 0, 1, day))
            val item = day.routine.exercises.single { it.exercise.id == id }
            if (reload) {
                val last = ExerciseLog(id, 1, actual.map { LoggedSet(it.first, it.second, 8) }, equipment = def.equipment)
                ExerciseHistoryStore(app).add(last)
                RoutineListEditor.loadLastSets(item, last)
            }
            assertEquals(actual.size, item.sets.size)
            item.sets.zip(actual).forEach { (set, value) ->
                set.weightKg = value.first
                set.completed = true
                set.repSource = SetRepSource.MANUAL
                set.performedReps = value.second
                if (oneArm) set.unilateral = UnilateralProgress().recorded(value.second, SetRepSource.MANUAL, value.second)
            }
            day.routine.exercises.filter { it !== item }.forEach {
                it.sets.single().apply { completed = true; performedReps = 8; repSource = SetRepSource.MANUAL }
            }
            day.poundExercises.clear()
            day.poundExercises.addAll(unit)
            WorkoutUnitStore(app).save(day.sessionId, unit)
            call("recordWorkoutLog", day)
            if (toggleCarry) {
                val carry = CarryOverStore(app)
                assertTrue(carry.setCarry(day.sessionId, false))
                call("applyCarryChoice", day.sessionId, false)
                assertEquals(3, routine.exercises.single().sets.size)
                assertTrue(loadResultPresentation(app, day.sessionId).nextGoals.isEmpty())
                assertTrue(carry.setCarry(day.sessionId, true))
                call("applyCarryChoice", day.sessionId, true)
            }
            val saved = RoutineLibraryStore(app).load().getOrThrow()!!.routines.single { it.id == routine.id }
            val next = saved.exercises.single { it.exercise.id == id }
            assertEquals(actual.size, next.sets.size)
            if (superset) assertTrue(saved.exercises.all { it.sets.all { set -> set.superset != null } })
            if (move) assertSame(next, saved.exercises.last())
            val goal = loadResultPresentation(app, day.sessionId).nextGoals.single { it.exerciseId == id }
            repeat(2) { ProgressionPlanStore(app).prefill(saved, unit).getOrThrow() }
            val targets = next.sets.map { it.weightKg to it.targetReps }
            assertEquals(expected, targets)
            val weight = if (pounds) "123.5lb" else "56kg"
            val reps = expected.single { it.first == 56.0 }.second
            assertEquals(app.getString(R.string.result_weight_reps, weight, reps.toString()), goal.target)
        } finally {
            screen.stop().destroy()
        }
    }

    @Test fun normalDay() = checkDay(normal, listOf(normal.first(), retry, light))
    @Test fun deleteFirst() = checkDay(listOf(top, light), listOf(retry, light), PhonePlanEdit.RemoveSet(0, 0))
    @Test fun carryOffAndOn() = checkDay(listOf(top, light), listOf(retry, light), PhonePlanEdit.RemoveSet(0, 0),
        toggleCarry = true)
    @Test fun deleteFirstAfterMeetingGoal() = checkDay(listOf(56.0 to 8, light), listOf(56.0 to 9, light),
        PhonePlanEdit.RemoveSet(0, 0))
    @Test fun deleteMiddle() = checkDay(listOf(top, light), listOf(retry, light), PhonePlanEdit.RemoveSet(0, 1))
    @Test fun deleteLast() = checkDay(listOf(top, light), listOf(retry, light), PhonePlanEdit.RemoveSet(0, 2))
    @Test fun append() = checkDay(normal + light, listOf(normal.first(), retry, light, light), PhonePlanEdit.AddSet(0))
    @Test fun insert() = checkDay(listOf(normal.first(), light, top, light), listOf(normal.first(), light, retry, light),
        PhonePlanEdit.DuplicateSet(0, 0))
    @Test fun insertedSetIsHeaviest() = checkDay(listOf(normal.first(), top, light, light), listOf(normal.first(), retry, light, light),
        PhonePlanEdit.DuplicateSet(0, 0))
    @Test fun moveExercise() = checkDay(listOf(top, light), listOf(retry, light), PhonePlanEdit.RemoveSet(0, 0), move = true)
    @Test fun reloadLast() = checkDay(listOf(top, light), listOf(retry, light), reload = true)
    @Test fun pounds() = checkDay(listOf(top, light), listOf(retry, light), PhonePlanEdit.RemoveSet(0, 0), pounds = true)
    @Test fun oneArm() = checkDay(listOf(top, light), listOf(retry, light), PhonePlanEdit.RemoveSet(0, 0), oneArm = true)
    @Test fun superset() = checkDay(listOf(top, light), listOf(retry, light), PhonePlanEdit.RemoveSet(0, 0), superset = true)
}
