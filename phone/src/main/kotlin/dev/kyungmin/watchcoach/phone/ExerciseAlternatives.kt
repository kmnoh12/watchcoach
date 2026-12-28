package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.BodyLoad
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.ExerciseSubstitutes
import dev.kyungmin.watchcoach.core.ExerciseTraits
import dev.kyungmin.watchcoach.core.SubstituteCandidate

/**
 * Exercises offered instead of [exercise], best first. A saved routine may hold an old definition, so the catalog's own one is
 * used; a custom exercise is compared as the catalog exercise its name describes, or else by its own muscles. [history] and
 * [favorites] put what the user does often ahead of equally close ones.
 */
internal fun exerciseAlternatives(
    exercise: ExerciseDefinition,
    history: List<ExerciseLog> = emptyList(),
    favorites: Set<String> = WorkoutData.catalog.filter { it.favorite }.map { it.id }.toSet(),
    today: Long = java.time.LocalDate.now().toEpochDay(),
): List<ExerciseDefinition> {
    if (exercise.cardioMachine != null) return emptyList()
    val byId = WorkoutData.catalog.filter { it.cardioMachine == null }.associateBy { it.id }
    val days = history.filter { log -> log.sets.any { it.completed && !it.isWarmup } }.groupBy({ it.exerciseId }, { it.epochDay })
    fun candidate(e: ExerciseDefinition): SubstituteCandidate {
        val known = if (ExerciseTraits.of(e.id) != null) e
            else byId[WorkoutData.retiredExerciseReplacements[e.id]] ?: describedBy(e.name)
        val traits = known?.let { ExerciseTraits.of(it.id) }
        return SubstituteCandidate(
            e.id, e.equipment, if (known === e) traits else traits?.copy(base = e.id, station = ""),
            known?.let { BodyLoad.referencePartWeights(it.bodyCategory, it.pattern, it.id) }.orEmpty(),
            ExerciseSubstitutes.preference(days[e.id].orEmpty(), today, e.id in favorites), listedMuscles(e),
        )
    }
    return ExerciseSubstitutes.rank(candidate(byId[exercise.id] ?: exercise), byId.values.map(::candidate)).mapNotNull { byId[it.id] }
}

private val muscleNames: Set<String> by lazy {
    WorkoutData.catalog.filter { it.id in WorkoutData.builtInExerciseIds }
        .flatMap { BodyLoad.referencePartWeights(it.bodyCategory, it.pattern, it.id).keys + it.bodyCategory }.toSet()
}

/** The muscles and then the body part of [e], in the names the catalog uses; empty for "전체" and "사용자 정의". */
private fun listedMuscles(e: ExerciseDefinition): List<String> = (e.muscles.split(",") + e.bodyCategory)
    .map { when (val m = it.trim()) { "대퇴" -> "대퇴사두"; "복근", "복사근" -> "코어"; "승모" -> "상부승모"; else -> m } }.filter { it in muscleNames }.distinct()

/** The built-in exercise a custom name means: it must contain the movement (the last word, "컬"), and then as many of the other words as possible. */
internal fun describedBy(name: String): ExerciseDefinition? {
    val typed = name.replace(" ", "")
    return WorkoutData.catalog.filter { it.id in WorkoutData.builtInExerciseIds }.mapNotNull { item ->
        val words = item.name.substringBefore('(').split(' ').filter { it.isNotEmpty() }
        val movement = words.last()
        val found = if (movement.length > 1) movement in typed else name.split(' ').any { it.endsWith(movement) }
        if (!found) null else item to words.sumOf { if (it in typed) it.length * 10 else -it.length }
    }.maxByOrNull { it.second }?.first
}
