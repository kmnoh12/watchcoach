package dev.kyungmin.watchcoach.core

/**
 * Marks one planned set as part of a superset group (묶음). Every grouped set carries its own link, like the other
 * exercise fields of a plan, so set edits (copy, remove, undo) keep it without extra bookkeeping.
 * A set without a link follows today's exercise-by-exercise order.
 */
data class SupersetLink(val groupId: String, val transitionSeconds: Int = DEFAULT_TRANSITION_SECONDS) {
    init {
        require(groupId.matches(ID)) { "Invalid superset group id" }
        require(transitionSeconds in TRANSITION_RANGE) { "Invalid superset transition" }
    }

    fun encode(): String = "$groupId,$transitionSeconds"

    companion object {
        const val DEFAULT_TRANSITION_SECONDS = 10
        val TRANSITION_RANGE = 0..30
        private val ID = Regex("[A-Za-z0-9._-]{1,64}")

        /** Null for an ungrouped set. An unreadable value also means ungrouped: a bad link must never lose a workout. */
        fun decode(value: String?): SupersetLink? {
            val fields = value.orEmpty().split(',')
            if (!fields[0].matches(ID)) return null
            return SupersetLink(fields[0], (fields.getOrNull(1)?.toIntOrNull() ?: DEFAULT_TRANSITION_SECONDS).coerceIn(TRANSITION_RANGE))
        }
    }
}

/** What grouping needs to know about a set and an exercise, whether it comes from a routine or a running workout. */
data class SupersetSet(val setType: String = "NORMAL", val completed: Boolean = false, val link: SupersetLink? = null)
data class SupersetExercise(val name: String, val sets: List<SupersetSet>)

/** The set being done ([working]) or, during a rest, the set that comes next. */
data class SupersetCurrent(val exerciseIndex: Int, val setIndex: Int, val working: Boolean)

/** Why an exercise cannot join a group right now, for greying it out. */
enum class SupersetRefusal {
    /** Some sets are already done, and it is not the exercise being done now. */
    ALREADY_STARTED,
    /** Nothing is left to group: no sets, only warm-ups, or the last set is already under way. */
    NO_SETS_LEFT,
}

/** Sets one exercise does alone after the shared rounds. [letter] is its place in the group: A, B, C... */
data class SupersetExtra(val exerciseIndex: Int, val letter: String, val name: String, val sets: Int)

/**
 * [roundMembers] lists, per round, the exercises that take part; with 3+ exercises later rounds can be smaller.
 * Warm-ups come before round 1 and are not counted.
 */
data class SupersetSummary(val roundMembers: List<List<Int>>, val individual: SupersetExtra?) {
    val rounds: Int get() = roundMembers.size

    /** "2라운드 + A 개별 2세트"; pass [label] to use exercise names instead of letters. */
    fun text(label: (SupersetExtra) -> String = { it.letter }): String =
        listOfNotNull("${rounds}라운드".takeIf { rounds > 0 }, individual?.let { "${label(it)} 개별 ${it.sets}세트" }).joinToString(" + ")
}

/**
 * The plan after a grouping change. [order] lists the old exercise positions in their new order, and [links] holds the
 * link of every set in that new order. The caller moves its exercises, writes the links and remaps its cursor.
 */
data class SupersetEdit(val order: List<Int>, val links: List<List<SupersetLink?>>) {
    fun newIndexOf(oldIndex: Int): Int = order.indexOf(oldIndex)
    fun apply(exercises: List<SupersetExercise>): List<SupersetExercise> = order.mapIndexed { index, old ->
        exercises[old].copy(sets = exercises[old].sets.mapIndexed { i, set -> set.copy(link = links[index][i]) })
    }
}

/**
 * Grouping rules shared by the routine editor and the running workout. Pure: nothing here saves or sends anything.
 * A group is always 2+ neighbouring exercises, and its sets run to the end of each exercise.
 */
object Supersets {
    /**
     * Round of each set: warm-ups before the first work set are round 0, and a drop set or a later warm-up stays in the
     * round of the work set before it, so it never uses up a round of its own.
     */
    internal fun rounds(setTypes: List<String>): List<Int> {
        var round = 0
        return setTypes.map { type ->
            if (type != "WARMUP" && !(type == "DROP" && round > 0)) round += 1
            round
        }
    }

    /** Null when the exercise can join a group now. In a routine editor there is no [current]. */
    fun refusal(exercises: List<SupersetExercise>, index: Int, current: SupersetCurrent? = null): SupersetRefusal? {
        val sets = exercises[index].sets
        val start = when {
            sets.none { it.completed } -> 0
            // A done set of a running group: its rounds are under way, so it cannot be regrouped.
            index != current?.exerciseIndex || sets.any { it.completed && it.link != null } -> return SupersetRefusal.ALREADY_STARTED
            else -> joinStart(exercises, index, current)
        }
        val joining = sets.drop(start)
        if (joining.any { it.completed }) return SupersetRefusal.ALREADY_STARTED
        return if (joining.none { it.setType != "WARMUP" }) SupersetRefusal.NO_SETS_LEFT else null
    }

    /** An untouched exercise joins whole; the one under way joins from the set after the one being done. */
    private fun joinStart(exercises: List<SupersetExercise>, index: Int, current: SupersetCurrent?): Int =
        if (current == null || exercises[index].sets.none { it.completed }) 0
        else current.setIndex + if (current.working) 1 else 0

    /**
     * Groups [indices], pulling them next to each other. Null when fewer than two are given or one of them is refused.
     * During a workout the exercise being done leads the group, so its next set is followed by the others.
     * Also used to change a group's members: pass the full new member list.
     */
    fun group(exercises: List<SupersetExercise>, indices: Collection<Int>, groupId: String,
              transitionSeconds: Int = SupersetLink.DEFAULT_TRANSITION_SECONDS, current: SupersetCurrent? = null): SupersetEdit? {
        val chosen = indices.toSortedSet()
        if (chosen.size < 2 || chosen.any { it !in exercises.indices || refusal(exercises, it, current) != null }) return null
        val lead = current?.exerciseIndex?.takeIf { it in chosen } ?: chosen.first()
        val members = listOf(lead) + (chosen - lead)
        val order = exercises.indices.filter { it == lead || it !in chosen }.flatMap { if (it == lead) members else listOf(it) }
        val link = SupersetLink(groupId, transitionSeconds)
        val linked = order.map { old ->
            val start = joinStart(exercises, old, current)
            exercises[old].copy(sets = exercises[old].sets.mapIndexed { i, set ->
                when {
                    old in chosen -> set.copy(link = link.takeIf { i >= start })
                    set.link?.groupId == groupId -> set.copy(link = null)
                    else -> set
                }
            })
        }
        return SupersetEdit(order, normalizedLinks(linked))
    }

    /**
     * Takes the whole group apart. [currentExerciseIndex] moves in front of the other former members, because the
     * workout only ever goes forward and would otherwise leave their remaining sets behind.
     */
    fun ungroup(exercises: List<SupersetExercise>, groupId: String, currentExerciseIndex: Int? = null): SupersetEdit {
        val members = members(exercises, groupId)
        val lead = currentExerciseIndex?.takeIf { it in members }
        val order = if (lead == null) exercises.indices.toList() else reordered(exercises, members, listOf(lead) + (members - lead))
        return SupersetEdit(order, normalizedLinks(order.map { exercises[it].unlinked(groupId) }))
    }

    /**
     * Takes one exercise out of its group. It lands right after the group, or right before it when it is the exercise
     * being done, so neither side is left behind. A group left with one exercise is taken apart.
     */
    fun removeMember(exercises: List<SupersetExercise>, index: Int, currentExerciseIndex: Int? = null): SupersetEdit {
        val groupId = groupIdOf(exercises[index]) ?: return SupersetEdit(exercises.indices.toList(), exercises.links())
        val members = members(exercises, groupId)
        if (members.size <= 2) return ungroup(exercises, groupId, currentExerciseIndex)
        val rest = members - index
        val order = reordered(exercises, members, if (index == currentExerciseIndex) listOf(index) + rest else rest + index)
        return SupersetEdit(order, normalizedLinks(order.map { if (it == index) exercises[it].unlinked(groupId) else exercises[it] }))
    }

    /** New links with the group's transition changed; the exercise order stays. */
    fun setTransition(exercises: List<SupersetExercise>, groupId: String, seconds: Int): List<List<SupersetLink?>> =
        exercises.links().map { sets -> sets.map { if (it?.groupId == groupId) it.copy(transitionSeconds = seconds) else it } }

    /**
     * Moves one exercise. Inside its group it only changes places; dragged out it leaves the group; an outside exercise
     * dropped between two members slides past the group instead of splitting it.
     */
    fun move(exercises: List<SupersetExercise>, from: Int, to: Int): SupersetEdit {
        val order = exercises.indices.toMutableList().apply { add(to, removeAt(from)) }
        val before = order.getOrNull(to - 1)?.let { groupIdOf(exercises[it]) }
        if (before != null && before != groupIdOf(exercises[from]) && before == order.getOrNull(to + 1)?.let { groupIdOf(exercises[it]) }) {
            order.removeAt(to)
            val group = order.indices.filter { groupIdOf(exercises[order[it]]) == before }
            order.add(if (to > from) group.last() + 1 else group.first(), from)
        }
        return SupersetEdit(order, normalizedLinks(order.map(exercises::get)))
    }

    /**
     * Repairs links after any other list change (exercise deleted, replaced, restored): members must be neighbours, one
     * exercise belongs to one group, and a group of one is no group. Valid links come back unchanged.
     */
    fun normalizedLinks(exercises: List<SupersetExercise>): List<List<SupersetLink?>> {
        val ids = exercises.map(::groupIdOf)
        val runs = mutableMapOf<String, IntRange>()
        var start = 0
        while (start < ids.size) {
            var end = start
            while (end + 1 < ids.size && ids[end + 1] == ids[start]) end += 1
            ids[start]?.let { id -> if ((runs[id]?.count() ?: 0) < end - start + 1) runs[id] = start..end }
            start = end + 1
        }
        return exercises.mapIndexed { index, exercise ->
            val run = ids[index]?.let(runs::get)?.takeIf { index in it && it.count() >= 2 }
                ?: return@mapIndexed exercise.sets.map { null }
            val link = exercises[run.first].sets.last { it.link != null }.link
            val first = exercise.sets.indexOfFirst { it.link?.groupId == ids[index] }
            exercise.sets.indices.map { if (it >= first) link else null }
        }
    }

    /** For a routine built from a record: whole exercises are grouped again (even one that joined midway), under new ids. */
    fun linksForRoutine(exercises: List<SupersetExercise>, newId: () -> String): List<List<SupersetLink?>> {
        val ids = mutableMapOf<String, String>()
        return normalizedLinks(exercises.map { exercise ->
            val link = exercise.sets.lastOrNull { it.link != null }?.link
            exercise.copy(sets = exercise.sets.map { set -> set.copy(link = link?.let { it.copy(groupId = ids.getOrPut(it.groupId, newId)) }) })
        })
    }

    /** Positions of a group's exercises, in the order they are done. */
    fun members(exercises: List<SupersetExercise>, groupId: String): List<Int> =
        exercises.indices.filter { groupIdOf(exercises[it]) == groupId }

    /** What the group will do. To preview a grouping, call [group] and summarize its applied result. */
    fun summary(exercises: List<SupersetExercise>, groupId: String): SupersetSummary {
        val members = members(exercises, groupId)
        val counts = members.map { index -> rounds(exercises[index].sets.filter { it.link != null }.map { it.setType }).maxOrNull() ?: 0 }
        val roundMembers = (1..(counts.maxOrNull() ?: 0)).map { round -> members.filterIndexed { i, _ -> counts[i] >= round } }
        val shared = roundMembers.takeWhile { it.size >= 2 }
        val alone = roundMembers.drop(shared.size)
        return SupersetSummary(shared, alone.firstOrNull()?.single()?.let {
            SupersetExtra(it, letter(members.indexOf(it)), exercises[it].name, alone.size)
        })
    }

    /** A, B, C... for an exercise's place in its group. */
    fun letter(position: Int): String = if (position in 0..25) ('A' + position).toString() else "${position + 1}"

    fun groupIdOf(exercise: SupersetExercise): String? = exercise.sets.lastOrNull { it.link != null }?.link?.groupId

    private fun SupersetExercise.unlinked(groupId: String) =
        copy(sets = sets.map { if (it.link?.groupId == groupId) it.copy(link = null) else it })

    private fun List<SupersetExercise>.links() = map { exercise -> exercise.sets.map { it.link } }

    /** The members' slots are neighbours, so writing them in [arranged] order leaves everything else in place. */
    private fun reordered(exercises: List<SupersetExercise>, members: List<Int>, arranged: List<Int>): List<Int> {
        val slots = members.zip(arranged).toMap()
        return exercises.indices.map { slots[it] ?: it }
    }
}

/** The running plan as grouping sees it. */
fun WorkoutSnapshot.supersetExercises(): List<SupersetExercise> =
    plannedSets.groupBy { it.exerciseIndex }.toSortedMap().values.map { sets ->
        SupersetExercise(sets.first().exerciseName.ifBlank { sets.first().exerciseId },
            sets.sortedBy { it.setIndex }.map { SupersetSet(it.setType, it.completed, it.superset) })
    }
