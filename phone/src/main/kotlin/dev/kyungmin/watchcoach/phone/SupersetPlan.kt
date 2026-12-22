package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.SupersetSet
import dev.kyungmin.watchcoach.core.Supersets

/** The phone's exercise lists as the grouping rules see them; the rules themselves live in core. */
internal fun List<RoutineExercise>.supersetSets(): List<List<SupersetSet>> =
    map { item -> item.sets.map { SupersetSet(it.setType.storageValue, it.completed, it.superset) } }

internal fun List<RoutineExercise>.applySupersets(groups: List<List<String?>>) =
    zip(groups).forEach { (item, ids) -> item.sets.zip(ids).forEach { (set, id) -> set.superset = id } }

/** After any list edit: only neighbours stay linked. */
internal fun List<RoutineExercise>.repairSupersets() {
    if (any { item -> item.sets.any { it.superset != null } }) applySupersets(Supersets.normalized(supersetSets()))
}

/**
 * [repairSupersets] after exercises were dragged while the one at [current] is being done. When that takes its group
 * apart, partners with open sets may stand before it, where an ungrouped workout never returns. As after unlinking,
 * the current side then comes first and the unfinished exercises from there on follow it in the order they were put.
 * Returns the new position of the current exercise, or null when the order stays.
 */
internal fun MutableList<RoutineExercise>.repairAfterMove(current: Int): Int? {
    fun group(index: Int) = this[index].sets.lastOrNull()?.superset
    fun open(index: Int) = this[index].sets.any { !it.completed }
    val old = getOrNull(current)?.let { group(current) }
    val partners = if (old == null) emptyList() else indices.filter { group(it) == old }
    repairSupersets()
    if (old == null) return null
    val now = group(current)
    val side = if (now == null) current..current else indices.filter { group(it) == now }.let { it.first()..it.last() }
    val stranded = partners.firstOrNull { it < side.first && open(it) } ?: return null
    val behind = (stranded until side.first).filter(::open)
    val moved = behind.map { this[it] }
    addAll(side.last + 1, moved)
    behind.asReversed().forEach { removeAt(it) }
    return current - behind.size
}

/** One entry per gap between two exercises: linked, open, or null when there is nothing to link. */
internal fun List<RoutineExercise>.chainStates(): List<Boolean?> = supersetSets().let { sets ->
    (0 until sets.lastIndex).map { index -> if (Supersets.canToggle(sets, index)) Supersets.isLinked(sets, index) else null }
}

/** Taps the chain below [index]; returns the old positions in their new order, or null when nothing changed. */
internal fun MutableList<RoutineExercise>.toggleSuperset(index: Int, current: Int? = null, resting: Boolean = false): List<Int>? {
    val edit = Supersets.toggle(supersetSets(), index, current, resting) ?: return null
    val before = toList()
    edit.order.forEachIndexed { slot, old -> this[slot] = before[old] }
    applySupersets(edit.groups)
    return edit.order
}

/** A replaced exercise keeps the chain of the one it replaces. */
internal fun RoutineExercise.takingSupersetOf(previous: RoutineExercise) = also {
    val group = previous.sets.lastOrNull()?.superset
    sets.forEach { it.superset = group }
}

/** Where a grouped exercise goes on, whatever page position was remembered for it; null when it is not grouped. */
internal fun RoutineExercise.groupedOpenSet(): Int? =
    if (sets.none { it.superset != null }) null else sets.indexOfFirst { !it.completed }.takeIf { it >= 0 }

/** Undoing a removal brings back the chain its partners lost with it. */
internal fun List<RoutineExercise>.relink(setIds: Set<String>, group: String?) = forEach { item ->
    item.sets.forEach { if (it.superset == null && it.setId in setIds) it.superset = group }
}
