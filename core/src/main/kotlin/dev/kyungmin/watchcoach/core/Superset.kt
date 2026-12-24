package dev.kyungmin.watchcoach.core

/** What grouping needs to know about one set, whether it comes from a routine or a running workout. */
data class SupersetSet(val setType: String = "NORMAL", val completed: Boolean = false, val group: String? = null)

/** A plan after a chain was tapped: [order] lists the old exercise positions, [groups] every set's group in that new order. */
data class SupersetEdit(val order: List<Int>, val groups: List<List<String?>>)

/**
 * Superset (묶음) rules, shared by the routine list and the running workout. A group is 2+ neighbouring exercises whose
 * sets carry the same group id. Nothing here saves or sends anything, and nothing extra has to be restored: the next
 * step always follows from the saved plan. Without groups every answer is the ordinary exercise-by-exercise one.
 */
object Supersets {
    /** Time to walk to the next exercise of the same round. */
    const val MOVE_SECONDS = 10

    private val ID = Regex("[A-Za-z0-9._-]{1,64}")

    /** An unreadable id means ungrouped: a bad link must never lose a workout. */
    fun readId(value: String?): String? = value?.takeIf(ID::matches)

    // --- What comes next ---------------------------------------------------------------------------------------------

    /**
     * The set to do now, or the next one while resting; null only when every set is done.
     * While working, the cursor wins, so opening another exercise or undoing a set does exactly that set. After a set, a
     * group goes on with its earliest unfinished round, and only then does the workout move past the group. With nothing
     * left after the cursor, it comes back to the first exercise in list order that still has something to do.
     */
    fun nextSet(snapshot: WorkoutSnapshot): PlannedSetSnapshot? =
        if (snapshot.plannedSets.none { it.superset != null }) snapshot.plannedSets.firstOrNull {
            !it.completed && (it.exerciseIndex > snapshot.exerciseIndex ||
                (it.exerciseIndex == snapshot.exerciseIndex && it.setIndex >= snapshot.setIndex))
        } ?: snapshot.plannedSets.firstOrNull { !it.completed }
        else groupedNext(snapshot)

    internal fun groupedNext(snapshot: WorkoutSnapshot): PlannedSetSnapshot? {
        val resting = snapshot.phase == WorkoutPhase.RESTING || snapshot.pausedRestRemainingMs > 0
        val here = snapshot.plannedSets.filter { it.exerciseIndex == snapshot.exerciseIndex }
        here.firstOrNull { !it.completed && it.setIndex >= snapshot.setIndex && (!resting || it.superset == null) }?.let { return it }
        val group = here.lastOrNull { it.superset != null }?.superset
        group?.let { id -> firstOpen(snapshot, id)?.let { return it } }
        val passed = snapshot.plannedSets.filter { group != null && it.superset == group }.maxOfOrNull { it.exerciseIndex }
            ?: snapshot.exerciseIndex
        val ahead = snapshot.plannedSets.firstOrNull { !it.completed && it.exerciseIndex > passed }
            ?: snapshot.plannedSets.firstOrNull { !it.completed } ?: return null
        return ahead.superset?.let { firstOpen(snapshot, it) } ?: ahead
    }

    /**
     * Rest after [set], asked just before it is completed or during its rest: a short move while the round goes on with
     * another exercise, otherwise the set's own rest. A finished round therefore rests as its last exercise says.
     */
    fun restSeconds(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot): Int =
        if (isMove(snapshot, set)) MOVE_SECONDS else set.restSeconds

    /** Whether the pause after [set] only leads to the round's next exercise. */
    fun isMove(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot): Boolean {
        val group = set.superset ?: return false
        val next = nextSet(snapshot.copy(
            plannedSets = snapshot.plannedSets.map { if (it.position == set.position) it.copy(completed = true) else it },
            exerciseIndex = set.exerciseIndex, setIndex = set.setIndex, phase = WorkoutPhase.RESTING, pausedRestRemainingMs = 0))
        if (next == null || next.superset != group || next.exerciseIndex == set.exerciseIndex) return false
        val rounds = roundsOf(snapshot, group)
        return rounds.getValue(next.position) <= rounds.getValue(set.position)
    }

    /** The set whose rest is running, i.e. the last completed one. */
    fun restingSet(snapshot: WorkoutSnapshot): PlannedSetSnapshot? = snapshot.lastCompletedSetKey?.let { key ->
        snapshot.plannedSets.firstOrNull { it.completed && SetIdentity.completionKey(snapshot.sessionId, it) == key }
    }

    private val PlannedSetSnapshot.position get() = exerciseIndex to setIndex

    private fun firstOpen(snapshot: WorkoutSnapshot, group: String): PlannedSetSnapshot? {
        val rounds = roundsOf(snapshot, group)
        return snapshot.plannedSets.filter { !it.completed && it.superset == group }
            .minWithOrNull(compareBy({ rounds.getValue(it.position) }, { it.exerciseIndex }, { it.setIndex }))
    }

    private fun roundsOf(snapshot: WorkoutSnapshot, group: String): Map<Pair<Int, Int>, Int> =
        snapshot.plannedSets.filter { it.superset == group }.groupBy { it.exerciseIndex }.values.flatMap { sets ->
            sets.sortedBy { it.setIndex }.let { sorted -> sorted.map { it.position }.zip(rounds(sorted.map { it.setType })) }
        }.toMap()

    /**
     * Round of each set: warm-ups before the first work set are round 0, and a drop set or a later warm-up stays in the
     * round of the work set before it, so it never uses up a round of its own.
     */
    private fun rounds(setTypes: List<String>): List<Int> {
        var round = 0
        return setTypes.map { type ->
            if (type != "WARMUP" && !(type == "DROP" && round > 0)) round += 1
            round
        }
    }

    // --- Tapping the chain -------------------------------------------------------------------------------------------

    /** Whether the chain between [index] and the exercise after it is closed. */
    fun isLinked(exercises: List<List<SupersetSet>>, index: Int): Boolean =
        exercises.getOrNull(index)?.let(::groupOf)?.let { it == exercises.getOrNull(index + 1)?.let(::groupOf) } == true

    /** A finished exercise has nothing left to alternate with. */
    fun canToggle(exercises: List<List<SupersetSet>>, index: Int): Boolean = index in 0 until exercises.lastIndex &&
        (isLinked(exercises, index) || listOf(index, index + 1).all { i -> exercises[i].any { !it.completed } })

    /**
     * Links the exercise at [index] with the one after it, or takes that link apart; null when there is nothing to do.
     * Linking next to a group joins it. In a workout, [current] is the exercise being done, or during its rest
     * ([resting]) the one just done: linking then starts with the sets that are left, and after unlinking the current
     * side comes first, because an ungrouped workout goes forward and would only come back to the other side at the end.
     */
    fun toggle(exercises: List<List<SupersetSet>>, index: Int, current: Int? = null, resting: Boolean = false): SupersetEdit? {
        if (!canToggle(exercises, index)) return null
        val ids = exercises.map(::groupOf)
        val first = (index downTo 0).takeWhile { it == index || ids[it] != null && ids[it] == ids[index] }.last()
        val last = (index + 1..exercises.lastIndex).takeWhile { it == index + 1 || ids[it] != null && ids[it] == ids[index + 1] }.last()
        val order = exercises.indices.toMutableList()
        if (isLinked(exercises, index)) {
            val before = (first..index).toList()
            val after = (index + 1..last).toList()
            val fresh = freshId(ids)
            val split = exercises.mapIndexed { i, sets -> if (i in after) sets.map { set -> set.copy(group = set.group?.let { fresh }) } else sets }
            if (current in after && before.any { i -> exercises[i].any { !it.completed } }) {
                (after + before).forEachIndexed { slot, i -> order[first + slot] = i }
            }
            return SupersetEdit(order, normalized(order.map(split::get)))
        }
        val id = ids[index] ?: ids[index + 1] ?: freshId(ids)
        val linked = exercises.mapIndexed { i, sets ->
            if (i !in first..last) return@mapIndexed sets
            val start = if (ids[i] == null) sets.indexOfLast { it.completed }.let { done -> if (resting && i == current && done >= 0) done else done + 1 }
                else roundStart(sets, (first..last).filter { ids[it] == ids[i] }.map(exercises::get))
            sets.mapIndexed { s, set -> set.copy(group = id.takeIf { s >= start }) }
        }
        return SupersetEdit(order, normalized(linked))
    }

    /** Where [sets] stands once the rounds its group has finished are left out, so a newcomer starts level with it. */
    private fun roundStart(sets: List<SupersetSet>, group: List<List<SupersetSet>>): Int {
        fun open(sets: List<SupersetSet>) = sets.any { it.group != null && !it.completed }
        fun numbered(sets: List<SupersetSet>) = sets.indices.filter { sets[it].group != null }.let { at -> at.zip(rounds(at.map { sets[it].setType })) }
        val finished = group.filter(::open).minOfOrNull { member -> numbered(member).filter { member[it.first].completed }.maxOfOrNull { it.second } ?: 0 } ?: 0
        return numbered(sets).firstOrNull { (s, round) -> !sets[s].completed || round > finished }?.first ?: sets.lastIndex
    }

    /**
     * Repairs groups after any other list change (exercise moved, deleted, replaced, restored): only neighbours stay
     * linked, a group of one is no group, and an exercise is grouped from its first linked set to its end.
     */
    fun normalized(exercises: List<List<SupersetSet>>): List<List<String?>> {
        val ids = exercises.map(::groupOf)
        val used = mutableListOf<String?>()
        val result = arrayOfNulls<String>(ids.size)
        var start = 0
        while (start < ids.size) {
            var end = start
            while (end + 1 < ids.size && ids[end + 1] == ids[start]) end += 1
            if (ids[start] != null && end > start) {
                val id = if (ids[start] in used) freshId(ids + used) else ids[start]
                used += id
                (start..end).forEach { result[it] = id }
            }
            start = end + 1
        }
        return exercises.mapIndexed { index, sets ->
            val first = sets.indexOfFirst { it.group != null }
            sets.indices.map { if (it >= first) result[index] else null }
        }
    }

    /** For a routine built from a workout: an exercise that joined midway is grouped as a whole. */
    fun wholeExercises(exercises: List<List<SupersetSet>>): List<List<String?>> =
        normalized(exercises.map { sets -> groupOf(sets).let { id -> sets.map { it.copy(group = id) } } })

    private fun groupOf(sets: List<SupersetSet>): String? = sets.lastOrNull { it.group != null }?.group

    /** Ids only need to differ within one list. */
    private fun freshId(used: List<String?>): String = generateSequence(1) { it + 1 }.map { "s$it" }.first { it !in used }
}

/** The plan with its groups repaired after a set or exercise was added, removed or put back. */
fun WorkoutSnapshot.withRepairedSupersets(): WorkoutSnapshot {
    if (plannedSets.none { it.superset != null }) return this
    val exercises = plannedSets.groupBy { it.exerciseIndex }.toSortedMap().values.map { sets -> sets.sortedBy { it.setIndex } }
    val groups = Supersets.normalized(exercises.map { sets -> sets.map { SupersetSet(it.setType, it.completed, it.superset) } })
    val byPosition = exercises.zip(groups).flatMap { (sets, ids) -> sets.map { it.exerciseIndex to it.setIndex }.zip(ids) }.toMap()
    return copy(plannedSets = plannedSets.map { it.copy(superset = byPosition[it.exerciseIndex to it.setIndex]) })
}
