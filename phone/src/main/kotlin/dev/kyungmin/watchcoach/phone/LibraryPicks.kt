package dev.kyungmin.watchcoach.phone

/**
 * The exercise list picks each exercise once. [visit] holds the set ids of what was added since the list was opened:
 * only those come out again on a second tap ([onRemove], by position), and only while none of their sets is finished.
 */
internal class LibraryPicks(
    private val inWorkout: () -> List<RoutineExercise>,
    private val onSelect: (ExerciseDefinition) -> Boolean,
    private val onRemove: (Int) -> Unit,
    private val visit: MutableSet<String>,
) {
    private fun canTakeBack(item: RoutineExercise) = item.sets.any { it.setId in visit } && item.sets.none { it.completed }

    fun added(): Set<String> = inWorkout().mapTo(mutableSetOf()) { it.exercise.id }
    fun removable(): Set<String> = inWorkout().filter(::canTakeBack).mapTo(mutableSetOf()) { it.exercise.id }

    fun toggle(exercise: ExerciseDefinition) {
        if (inWorkout().none { it.exercise.id == exercise.id }) {
            onSelect(exercise)
            inWorkout().lastOrNull { it.exercise.id == exercise.id }?.let { item -> visit += item.sets.map { it.setId } }
        } else {
            inWorkout().indexOfFirst { it.exercise.id == exercise.id && canTakeBack(it) }.takeIf { it >= 0 }?.let(onRemove)
        }
    }
}
