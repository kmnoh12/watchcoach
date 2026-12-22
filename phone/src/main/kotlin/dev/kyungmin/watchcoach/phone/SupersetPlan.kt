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
