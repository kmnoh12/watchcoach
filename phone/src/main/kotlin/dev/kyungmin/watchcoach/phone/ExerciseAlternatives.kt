package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.BodyLoad
import dev.kyungmin.watchcoach.core.ExerciseSubstitutes
import dev.kyungmin.watchcoach.core.SubstituteCandidate

/** Catalog exercises offered instead of [exercise]. A saved routine may hold an old definition, so the catalog's own one is used. */
internal fun exerciseAlternatives(exercise: ExerciseDefinition): List<ExerciseDefinition> {
    fun ExerciseDefinition.candidate() = SubstituteCandidate(
        id, muscles.split(", "), bodyCategory, equipment, pattern, favorite, BodyLoad.partWeights(bodyCategory, pattern, id),
    )
    val byId = WorkoutData.catalog.associateBy { it.id }
    return ExerciseSubstitutes
        .rank((byId[exercise.id] ?: exercise).candidate(), WorkoutData.catalog.map { it.candidate() })
        .mapNotNull { byId[it.id] }
}
