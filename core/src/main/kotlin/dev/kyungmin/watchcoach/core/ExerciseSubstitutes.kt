package dev.kyungmin.watchcoach.core

/** What the substitute ranking needs to know about an exercise. [pattern] is the movement family, e.g. "row". */
data class SubstituteCandidate(
    val id: String,
    val muscles: List<String>,
    val bodyCategory: String,
    val equipment: String,
    val pattern: String,
    val favorite: Boolean = false,
    /** Each muscle's share of a set ([BodyLoad.partWeights]); empty when unknown (custom exercises). */
    val parts: Map<String, Double> = emptyMap(),
)

/**
 * Picks replacements for an exercise: the same movement first (a seated row is
 * replaced by other rows), then other work for the same main muscle. A
 * replacement on the same equipment ranks ahead of one that needs a different
 * machine, so the closest feel comes first.
 *
 * The movement name alone is not enough: an upright row is a "row" and hip adduction and abduction are both "hip". So
 * when the trained muscles are known, a candidate must share enough of them, and the same movement only counts when it
 * works the source's main muscle hard too. Equipment never makes an unrelated exercise a substitute.
 */
object ExerciseSubstitutes {
    private const val MIN_SIMILARITY = 0.3
    /** The source's main muscle must get this much of the candidate's strongest share to be the same movement. */
    private const val SAME_MOVER = 0.7

    /** 1 for the same muscle mix, 0 for no shared muscle (cosine of the shares). */
    private fun similarity(a: Map<String, Double>, b: Map<String, Double>): Double {
        fun norm(m: Map<String, Double>) = kotlin.math.sqrt(m.values.sumOf { it * it })
        return a.entries.sumOf { (part, share) -> share * (b[part] ?: 0.0) } / (norm(a) * norm(b))
    }

    fun rank(source: SubstituteCandidate, pool: List<SubstituteCandidate>, limit: Int = 6): List<SubstituteCandidate> {
        fun score(c: SubstituteCandidate): Int {
            var s = 0
            val known = source.parts.isNotEmpty() && c.parts.isNotEmpty()
            val sameMover = !known || (c.parts[source.parts.maxByOrNull { it.value }!!.key] ?: 0.0) >= SAME_MOVER * c.parts.values.max()
            if (source.pattern.isNotEmpty() && c.pattern == source.pattern && sameMover) s += 100
            if (source.muscles.firstOrNull() != null && source.muscles.first() == c.muscles.firstOrNull()) s += 30
            s += source.muscles.intersect(c.muscles.toSet()).size * 10
            if (c.bodyCategory == source.bodyCategory) s += 15
            if (known) {
                val similarity = similarity(source.parts, c.parts)
                if (similarity < MIN_SIMILARITY) return 0
                s += (similarity * 20).toInt()
            }
            if (s > 0 && c.equipment == source.equipment) s += 5
            return s
        }
        return pool
            .filter { it.id != source.id && score(it) > 0 }
            .sortedWith(compareByDescending<SubstituteCandidate> { score(it) }.thenByDescending { it.favorite }.thenBy { it.id })
            .take(limit)
    }
}
