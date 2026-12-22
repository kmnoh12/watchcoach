package dev.kyungmin.watchcoach.core

/** What the pause after a set is for. */
enum class SupersetRestKind {
    /** Today's rest: an ungrouped set, the same exercise again, or leaving the group. */
    NORMAL,
    /** 종목 전환: the next exercise of the same round. */
    TRANSITION,
    /** 라운드 휴식: a shared round is finished and the group goes on. */
    ROUND,
}

/** [next] is null after the last set of the workout, where today's rest still runs. */
data class SupersetRest(val kind: SupersetRestKind, val seconds: Int, val next: PlannedSetSnapshot?)

/**
 * Where a grouped workout stands. [set] is the set being done, or the one coming up while resting.
 * [round] counts from 1 and is 0 for warm-ups; above [rounds] the exercise is on its individual sets.
 */
data class SupersetProgress(
    val groupId: String,
    val set: PlannedSetSnapshot,
    val letter: String,
    val round: Int,
    val rounds: Int,
    /** The rest after [set] and the step after that, e.g. for "다음: B". */
    val after: SupersetRest,
) {
    val individual: Boolean get() = round > rounds
}

/**
 * Decides the next step of a workout with groups. Stateless: everything comes from the saved snapshot, so a restart,
 * an undo or a plan edit resumes at the right round without any extra state to restore.
 *
 * Without groups every answer equals [WorkoutSessionReducer]'s.
 */
object SupersetPlanner {
    /**
     * The set to do now, or the next one while resting; null when nothing is left ahead.
     * While working, the cursor wins, so opening another exercise or undoing a set does exactly that set. After a set, a
     * group continues with its earliest unfinished round, and only then does the workout move past the group.
     */
    fun nextSet(snapshot: WorkoutSnapshot): PlannedSetSnapshot? =
        if (snapshot.plannedSets.none { it.superset != null }) sequentialNext(snapshot) else groupedNext(snapshot)

    /** Today's rule, kept here so the reducer can later delegate to the planner. */
    private fun sequentialNext(snapshot: WorkoutSnapshot): PlannedSetSnapshot? = snapshot.plannedSets.firstOrNull {
        !it.completed && (it.exerciseIndex > snapshot.exerciseIndex ||
            it.exerciseIndex == snapshot.exerciseIndex && it.setIndex >= snapshot.setIndex)
    }

    internal fun groupedNext(snapshot: WorkoutSnapshot): PlannedSetSnapshot? {
        val resting = snapshot.phase == WorkoutPhase.RESTING || snapshot.pausedRestRemainingMs > 0
        val here = snapshot.plannedSets.filter { it.exerciseIndex == snapshot.exerciseIndex }
        here.firstOrNull { !it.completed && it.setIndex >= snapshot.setIndex && (!resting || it.superset == null) }?.let { return it }
        val groupId = here.lastOrNull { it.superset != null }?.superset?.groupId
        groupId?.let { id -> firstOpen(snapshot, id)?.let { return it } }
        val passed = snapshot.plannedSets.filter { groupId != null && it.superset?.groupId == groupId }.maxOfOrNull { it.exerciseIndex }
            ?: snapshot.exerciseIndex
        val ahead = snapshot.plannedSets.firstOrNull { !it.completed && it.exerciseIndex > passed } ?: return null
        return ahead.superset?.let { firstOpen(snapshot, it.groupId) } ?: ahead
    }

    /**
     * How long to rest after [set], and for what. Works both just before the set is completed and during its rest.
     * A round rest is the finished set's own rest setting, i.e. that of the round's last exercise.
     */
    fun restAfter(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot): SupersetRest {
        val (exerciseIndex, setIndex) = cursorAfter(snapshot, set)
        val next = nextSet(snapshot.copy(
            plannedSets = snapshot.plannedSets.map { if (it.isSameSet(set)) it.copy(completed = true) else it },
            exerciseIndex = exerciseIndex, setIndex = setIndex, phase = WorkoutPhase.RESTING, pausedRestRemainingMs = 0))
        val link = set.superset
        if (link == null || next?.superset?.groupId != link.groupId) return SupersetRest(SupersetRestKind.NORMAL, set.restSeconds, next)
        val rounds = roundsOf(snapshot, link.groupId)
        val round = rounds.of(set)
        return when {
            round == rounds.of(next) && next.exerciseIndex != set.exerciseIndex ->
                SupersetRest(SupersetRestKind.TRANSITION, link.transitionSeconds, next)
            round != rounds.of(next) && rounds.sharedBy(round) >= 2 -> SupersetRest(SupersetRestKind.ROUND, set.restSeconds, next)
            else -> SupersetRest(SupersetRestKind.NORMAL, set.restSeconds, next)
        }
    }

    /** The rest now running (or paused), from the last completed set; null when the workout is not resting. */
    fun currentRest(snapshot: WorkoutSnapshot): SupersetRest? {
        if (snapshot.phase != WorkoutPhase.RESTING && snapshot.pausedRestRemainingMs <= 0) return null
        val done = snapshot.plannedSets.firstOrNull {
            it.completed && SetIdentity.completionKey(snapshot.sessionId, it) == snapshot.lastCompletedSetKey
        } ?: return null
        return restAfter(snapshot, done)
    }

    /**
     * Cursor to save when [set] is completed. A grouped set keeps the cursor on itself: today's "+1" would point at the
     * same exercise's next set, which is not what comes next.
     */
    fun cursorAfter(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot): Pair<Int, Int> {
        if (set.superset != null) return set.exerciseIndex to set.setIndex
        val last = snapshot.plannedSets.filter { it.exerciseIndex == set.exerciseIndex }.maxOf { it.setIndex }
        return set.exerciseIndex to (set.setIndex + 1).coerceAtMost(last)
    }

    /**
     * Ends the rest and puts the cursor on the next set, or past the last exercise when the workout is done. A 0 s
     * transition calls this in the same save as the completion. A workout pause stays on; ending a paused rest is the
     * caller's decision, as in [WorkoutSessionReducer.advanceAfterRest].
     */
    fun startNext(snapshot: WorkoutSnapshot): WorkoutSnapshot {
        val next = nextSet(snapshot)
        val finished = (snapshot.plannedSets.maxOfOrNull { it.exerciseIndex } ?: snapshot.exerciseIndex) + 1
        return snapshot.copy(exerciseIndex = next?.exerciseIndex ?: finished, setIndex = next?.setIndex ?: 0,
            phase = if (snapshot.paused) WorkoutPhase.PAUSED else WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0)
    }

    /** Null when the current (or coming) set is not in a group. */
    fun progress(snapshot: WorkoutSnapshot): SupersetProgress? {
        val set = nextSet(snapshot) ?: return null
        val groupId = set.superset?.groupId ?: return null
        val rounds = roundsOf(snapshot, groupId)
        val members = snapshot.plannedSets.filter { it.superset?.groupId == groupId }.map { it.exerciseIndex }.distinct().sorted()
        return SupersetProgress(groupId, set, Supersets.letter(members.indexOf(set.exerciseIndex)), rounds.of(set),
            rounds.shared, restAfter(snapshot, set))
    }

    /** The set grouping rules should treat as current, for [Supersets.group] during a workout. */
    fun current(snapshot: WorkoutSnapshot): SupersetCurrent? = nextSet(snapshot)?.let {
        SupersetCurrent(it.exerciseIndex, it.setIndex,
            working = snapshot.phase != WorkoutPhase.RESTING && snapshot.pausedRestRemainingMs <= 0)
    }

    private fun firstOpen(snapshot: WorkoutSnapshot, groupId: String): PlannedSetSnapshot? {
        val rounds = roundsOf(snapshot, groupId)
        return snapshot.plannedSets.filter { !it.completed && it.superset?.groupId == groupId }
            .minWithOrNull(compareBy({ rounds.of(it) }, { it.exerciseIndex }, { it.setIndex }))
    }

    private class Rounds(private val byPosition: Map<Pair<Int, Int>, Int>) {
        fun of(set: PlannedSetSnapshot): Int = byPosition[set.exerciseIndex to set.setIndex] ?: 0
        fun sharedBy(round: Int): Int = byPosition.filterValues { it == round }.keys.distinctBy { it.first }.size
        val shared: Int get() = (byPosition.values.maxOrNull() ?: 0).let { last -> (1..last).count { sharedBy(it) >= 2 } }
    }

    private fun roundsOf(snapshot: WorkoutSnapshot, groupId: String): Rounds = Rounds(
        snapshot.plannedSets.filter { it.superset?.groupId == groupId }.groupBy { it.exerciseIndex }.values.flatMap { unsorted ->
            val sets = unsorted.sortedBy { it.setIndex }
            sets.zip(Supersets.rounds(sets.map { it.setType })) { set, round -> (set.exerciseIndex to set.setIndex) to round }
        }.toMap())

    private fun PlannedSetSnapshot.isSameSet(other: PlannedSetSnapshot) =
        exerciseIndex == other.exerciseIndex && setIndex == other.setIndex
}
