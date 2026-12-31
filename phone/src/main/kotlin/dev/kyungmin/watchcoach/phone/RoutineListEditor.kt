package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.SetIdentity
import kotlin.math.max

/**
 * Pure routine and exercise list editing helpers: reordering, superset toggling,
 * removal/undo cursor updates, substitution, last-set loading, and library restoration.
 */
internal object RoutineListEditor {
    internal data class SupersetToggleState(
        val order: List<Int>,
        val before: List<RoutineExercise>,
        val links: List<List<String?>>,
    )

    internal data class RemoveExercisePlan(
        val removed: RoutineExercise,
        val removedGroup: String?,
        val partners: Set<String>,
        val removedBrowsedPage: Boolean,
        val removedCurrentSet: Int?,
    )

    fun restoreFreeExercises(
        freeExercises: MutableList<RoutineExercise>,
        freeIds: List<String>,
        freeSupersets: List<String>,
        newRoutineExercise: (ExerciseDefinition) -> RoutineExercise,
    ) {
        freeExercises.clear()
        freeIds.forEachIndexed { index, id ->
            val exercise = WorkoutData.catalog.firstOrNull { it.id == id } ?: return@forEachIndexed
            val group = freeSupersets.getOrNull(index)?.takeIf { it.isNotEmpty() }
            freeExercises += newRoutineExercise(exercise).also { item -> item.sets.forEach { it.superset = group } }
        }
        freeExercises.repairSupersets()
    }

    /** Replaces the not-yet-started sets of an exercise with what was done last time. */
    fun loadLastSets(item: RoutineExercise, last: ExerciseLog) {
        if (item.sets.any { it.completed }) return
        val group = item.sets.lastOrNull()?.superset
        item.sets.clear()
        last.sets.forEach {
            item.sets += PlannedSet(
                it.weightKg,
                it.targetReps ?: it.reps,
                setType = if (it.isWarmup) SetType.WARMUP else SetType.NORMAL,
                targetDurationSeconds = it.targetDurationSeconds,
                superset = group,
            )
        }
    }

    fun moveExercise(
        routine: WorkoutRoutine,
        from: Int,
        to: Int,
        active: MainActivity.ActiveWorkout?,
    ): Boolean {
        if (from !in routine.exercises.indices || to !in routine.exercises.indices || from == to) return false
        val item = routine.exercises.removeAt(from)
        routine.exercises.add(to, item)
        active?.let {
            if (it.routine === routine) {
                it.exerciseIndex = adjustedIndexAfterMove(it.exerciseIndex, from, to)
                it.restingPageIndex = it.restingPageIndex?.let { page -> adjustedIndexAfterMove(page, from, to) }
            }
        }
        return true
    }

    fun applySupersetToggle(
        routine: WorkoutRoutine,
        index: Int,
        workout: MainActivity.ActiveWorkout?,
        resting: Boolean,
    ): SupersetToggleState? {
        if (routine.exercises.chainStates().getOrNull(index) == null) return null
        val before = routine.exercises.toList()
        val links = before.supersetSets().map { sets -> sets.map { it.group } }
        val order = routine.exercises.toggleSuperset(index, workout?.exerciseIndex, resting = resting) ?: return null
        workout?.let {
            order.indexOf(it.exerciseIndex).takeIf { i -> i >= 0 }?.let { i -> it.exerciseIndex = i }
            // Let the rest page follow the new next exercise.
            it.restingPageIndex = null
        }
        return SupersetToggleState(order, before, links)
    }

    fun rollbackSupersetToggle(routine: WorkoutRoutine, state: SupersetToggleState) {
        state.before.forEachIndexed { i, item -> routine.exercises[i] = item }
        state.before.applySupersets(state.links)
    }

    fun repairAfterMove(routine: WorkoutRoutine, workout: MainActivity.ActiveWorkout?): Boolean {
        val page = workout?.restingPageIndex?.let { routine.exercises.getOrNull(it) }
        val current = workout?.let { routine.exercises.repairAfterMove(it.exerciseIndex) }
        if (workout != null && current != null) {
            workout.exerciseIndex = current
            workout.restingPageIndex = page?.let { shown -> routine.exercises.indexOfFirst { it === shown } }
        }
        return current != null
    }

    fun applyExerciseRemoval(
        routine: WorkoutRoutine,
        index: Int,
        active: MainActivity.ActiveWorkout?,
        runningBeforeRemoval: MainActivity.ActiveWorkout?,
    ): RemoveExercisePlan {
        val removed = routine.exercises[index]
        val removedGroup = removed.sets.lastOrNull()?.superset
        val partners = routine.exercises.flatMap { it.sets }
            .filter { removedGroup != null && it.superset == removedGroup }
            .map { it.setId }.toSet()
        val removedBrowsedPage = runningBeforeRemoval?.restingPageIndex == index
        val removedCurrentSet = runningBeforeRemoval?.takeIf { it.exerciseIndex == index }?.setIndex
        routine.exercises.removeAt(index)
        active?.let {
            if (it.routine === routine) {
                val removedCurrent = it.exerciseIndex == index
                if (it.exerciseIndex > index) it.exerciseIndex -= 1
                else if (it.exerciseIndex >= routine.exercises.size) it.exerciseIndex = max(0, routine.exercises.lastIndex)
                if (removedCurrent) it.setIndex = 0
                // Its superset partners may stand before it with open sets; going on past the group would leave those behind.
                if (removedCurrent && routine.exercises.getOrNull(index)?.sets?.none { set -> set.setId in partners } != false) {
                    routine.exercises.indexOfFirst { item -> item.sets.any { set -> set.setId in partners && !set.completed } }
                        .takeIf { i -> i >= 0 }?.let { i ->
                            it.exerciseIndex = i
                            it.setIndex = routine.exercises[i].groupedOpenSet() ?: 0
                        }
                }
                // A removed exercise can be a rest-time page; keep browsing the same one when it was at or after it.
                val page = it.restingPageIndex ?: return@let
                it.restingPageIndex = when {
                    page == index -> null
                    page > index -> page - 1
                    else -> page
                }
            }
        }
        return RemoveExercisePlan(removed, removedGroup, partners, removedBrowsedPage, removedCurrentSet)
    }

    fun restoreRemovedExercise(
        routine: WorkoutRoutine,
        index: Int,
        plan: RemoveExercisePlan,
        running: MainActivity.ActiveWorkout?,
        activeRestEndAtMs: Long,
        pausedRestRemainingMs: Long,
        beginEdit: (MainActivity.ActiveWorkout) -> Unit,
        renewInterruptedAttempt: (MainActivity.ActiveWorkout) -> Unit,
    ): Boolean {
        if (routine.exercises.any { item -> item.sets.any { set -> plan.removed.sets.any { it.setId == set.setId } } }) {
            return false
        }
        val currentExercise = running?.let { routine.exercises.getOrNull(it.exerciseIndex) }
        val currentPage = running?.restingPageIndex?.let { routine.exercises.getOrNull(it) }
        running?.let(beginEdit)
        val working = activeRestEndAtMs <= 0L && pausedRestRemainingMs <= 0L
        if (plan.removedCurrentSet != null && working) running?.let(renewInterruptedAttempt)
        routine.exercises.add(index.coerceAtMost(routine.exercises.size), plan.removed)
        routine.exercises.relink(plan.partners, plan.removedGroup)
        running?.let { workout ->
            currentExercise?.let { current -> workout.exerciseIndex = routine.exercises.indexOfFirst { it === current } }
            if (plan.removedCurrentSet != null) {   // It was the one being done, so it is again, from the start of its set.
                workout.exerciseIndex = routine.exercises.indexOfFirst { it === plan.removed }
                workout.setIndex = plan.removedCurrentSet
                if (working) renewInterruptedAttempt(workout)
            }
            val page = currentPage ?: plan.removed.takeIf {
                plan.removedBrowsedPage && (activeRestEndAtMs > 0L || pausedRestRemainingMs > 0L)
            }
            workout.restingPageIndex = page?.let { current -> routine.exercises.indexOfFirst { it === current }.takeIf { it >= 0 } }
        }
        return true
    }

    fun applySubstitution(
        routine: WorkoutRoutine,
        index: Int,
        replacement: ExerciseDefinition,
        running: MainActivity.ActiveWorkout?,
        newRoutineExercise: (ExerciseDefinition) -> RoutineExercise,
        beginEdit: (MainActivity.ActiveWorkout) -> Unit,
    ): RoutineExercise {
        val previous = routine.exercises[index]
        val next = newRoutineExercise(replacement).copy(restSeconds = previous.restSeconds).takingSupersetOf(previous)
        if (running != null) {
            beginEdit(running)
            previous.sets.forEachIndexed { setIndex, set ->
                running.analyses.remove(SetIdentity.key(previous.exercise.id, setIndex, set.setId, set.attemptId))
            }
            val key = ActiveWorkoutSnapshotMapper.workoutExerciseKey(previous)
            running.setIndexByExercise.remove(key)
            running.selectedSetIndexByExercise.remove(key)
            running.scrollYByExercise.remove(key)
            if (running.exerciseIndex == index) {
                running.setIndex = 0
                running.selectedEditSetIndex = 0
                running.scrollY = 0
            }
        }
        routine.exercises[index] = next
        return previous
    }

    fun applyRestoredLibrary(
        context: Context,
        routines: MutableList<WorkoutRoutine>,
        saved: RoutineLibrary,
        newRoutineExercise: (ExerciseDefinition) -> RoutineExercise,
        saveLibrary: () -> Boolean,
    ) {
        routines.clear()
        routines.addAll(saved.routines)
        routines.forEach { routine ->
            routine.exercises.replaceAll { item ->
                WorkoutData.retiredExerciseReplacements[item.exercise.id]
                    ?.let { id -> WorkoutData.catalog.firstOrNull { it.id == id } }
                    ?.let { newRoutineExercise(it).copy(restSeconds = item.restSeconds).takingSupersetOf(item) } ?: item
            }
        }
        WorkoutData.catalog.removeAll { it.id !in WorkoutData.builtInExerciseIds }
        WorkoutData.catalog.addAll(saved.customExercises.filter { it.id !in WorkoutData.retiredExerciseReplacements })
        // Keep inline definitions usable too, without inventing a new ID.
        saved.routines.flatMap { it.exercises }.forEach { item ->
            if (WorkoutData.catalog.none { it.id == item.exercise.id }) WorkoutData.catalog += item.exercise
        }
        DefaultRestSetting.liftSavedRoutines(context, routines) { saveLibrary() }   // one time: 3-tier rest floor
        DefaultRestSetting.shortenOneArmRests(context, routines) { saveLibrary() }
    }
}
