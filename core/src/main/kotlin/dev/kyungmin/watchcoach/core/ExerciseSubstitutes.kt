package dev.kyungmin.watchcoach.core

/** What the substitute ranking needs to know about an exercise, besides its [traits]. */
data class SubstituteCandidate(
    val id: String,
    val equipment: String,
    /** Null when unknown (a custom exercise whose name says nothing). */
    val traits: ExerciseTraits?,
    /** Each muscle's share of a set ([BodyLoad.referencePartWeights]). */
    val parts: Map<String, Double> = emptyMap(),
    /** 0..1, how much the user does or likes it ([ExerciseSubstitutes.preference]). */
    val preference: Double = 0.0,
    /** The muscles and body part it is listed under, main one first; all there is to go by without [traits]. */
    val muscles: List<String> = emptyList(),
)

/**
 * Picks replacements for an exercise by how far apart the two feel: the same joint action at the same angle first, then
 * the neighbouring angle, then related actions for the same main muscle. Grip, posture and free weight or machine are
 * smaller differences. What the user does often moves a candidate up, but never past a whole step of angle.
 *
 * Swaps mostly happen because the equipment is taken, so versions on the same station and one-arm versions of the same
 * exercise do not fill the list, and at least [MIN_OTHER_EQUIPMENT] use other equipment when good ones exist.
 */
object ExerciseSubstitutes {
    const val MIN_OTHER_EQUIPMENT = 2
    private const val ANGLE_STEP = 12.0
    /** Less than [ANGLE_STEP], so habits only order candidates that are close anyway. */
    private const val MAX_PREFERENCE = 9.0
    /** Up to here a candidate is a good match; farther ones only fill a list that would be shorter than [SHORT_LIST]. */
    private const val GOOD = 41.0
    private const val FARTHEST = 50.0
    private const val SHORT_LIST = 3
    private const val SAME_STATION_LIMIT = 2

    /** Related actions and their distance; true when their angles can be compared. */
    private val related: Map<Pair<String, String>, Pair<Double, Boolean>> = listOf(
        Triple("pull", "pullover", 28.0 to true), Triple("fly", "press", 42.0 to true), Triple("triceps", "press", 26.0 to false),
        Triple("shrug", "upright", 44.0 to false),
        Triple("shrug", "grip", 46.0 to false), Triple("rear", "rotation", 44.0 to false), Triple("knee", "lunge", 22.0 to false),
        Triple("knee", "extension", 44.0 to false), Triple("hinge", "legcurl", 44.0 to false), Triple("hinge", "thrust", 40.0 to false),
        Triple("thrust", "kick", 22.0 to false), Triple("kick", "abduction", 26.0 to false), Triple("thrust", "abduction", 34.0 to false),
        Triple("flexion", "legraise", 24.0 to false), Triple("flexion", "twist", 34.0 to false), Triple("flexion", "brace", 44.0 to false),
        Triple("legraise", "brace", 34.0 to false), Triple("twist", "brace", 44.0 to false), Triple("wrist", "grip", 38.0 to false),
        Triple("clean", "hinge", 44.0 to false),
    ).flatMap { (a, b, distance) -> listOf((a to b) to distance, (b to a) to distance) }.toMap() +
        // One way only: a raise replaces an upright row, but an upright row is no lateral raise.
        mapOf(("upright" to "lateral") to (46.0 to false))

    /** The body as the load is hard to compare with weights, most of all for the strong leg muscles; core work is mostly bodyweight. */
    private val core = setOf("flexion", "legraise", "twist", "brace")
    private val legs = setOf("knee", "lunge", "hinge", "thrust", "legcurl")
    private val isolation = setOf("fly", "pullover", "triceps", "curl", "lateral", "front", "rear", "rotation", "shrug", "extension",
        "legcurl", "kick", "abduction", "adduction", "calf", "wrist", "grip")

    /**
     * 0..1 from how often and how recently an exercise was done: a session counts half after 60 days, and four
     * recent sessions are a habit. A favourite counts as one more session.
     */
    fun preference(sessionDays: Collection<Long>, today: Long, favorite: Boolean): Double =
        ((recentSessions(sessionDays, today) + if (favorite) 1.0 else 0.0) / 4.0).coerceAtMost(1.0)

    /** Sessions weighted by how recent they are: one counts half after 60 days. */
    fun recentSessions(sessionDays: Collection<Long>, today: Long): Double =
        sessionDays.toSet().filter { it <= today }.sumOf { Math.pow(0.5, (today - it) / 60.0) }

    private fun main(parts: Map<String, Double>) = parts.maxByOrNull { it.value }?.key

    private fun gripGap(move: String, a: Char, b: Char): Double = when {
        a == b || a == '-' || b == '-' -> 0.0
        move != "curl" -> 4.0
        // Turning the hand over moves the work from the biceps to the forearm.
        setOf(a, b) == setOf('U', 'O') -> 18.0
        else -> 10.0
    }

    /** For a custom exercise that is only known by muscle: common work for its main muscle, on its own equipment first. */
    private fun muscleDistance(source: SubstituteCandidate, other: SubstituteCandidate, traits: ExerciseTraits): Double? {
        val key = source.muscles.firstOrNull() ?: return null
        if (key != main(other.parts) && key != other.muscles.lastOrNull()) return null
        return levelCost(traits) + (if (source.equipment == other.equipment) 0.0 else 3.0) +
            4.0 * source.muscles.drop(1).count { it !in other.parts && it !in other.muscles }
    }

    private fun levelCost(traits: ExerciseTraits) = when (traits.level) { 0 -> 0.0; 1 -> 2.0; else -> 10.0 }

    /** How different two exercises feel, 0 being the same movement; null when one cannot replace the other. */
    private fun distance(source: SubstituteCandidate, other: SubstituteCandidate): Double? {
        val b = other.traits ?: return null
        val a = source.traits ?: return muscleDistance(source, other, b)
        val sameMain = source.parts.isEmpty() || other.parts.isEmpty() || main(source.parts) == main(other.parts)
        val move = a.moves.first().first
        val byMove = a.moves.flatMapIndexed { i, (moveA, angleA) ->
            b.moves.mapIndexedNotNull { j, (moveB, angleB) ->
                val step = kotlin.math.abs(angleA - angleB) * ANGLE_STEP
                val base = if (moveA == moveB) step else related[moveA to moveB]?.let { (far, angles) -> far + if (angles) step else 0.0 }
                // A shared second action is only part of the exercise.
                base?.plus((i + j) * 8.0)
            }
        }.minOrNull()?.plus(if (sameMain) 0.0 else 25.0)
        // Otherwise other work of the same kind that loads the source's main muscle almost as much as its own.
        val key = main(source.parts)
        val byMuscle = 46.0.takeIf {
            key != null && (other.parts[key] ?: 0.0) >= 0.8 * other.parts.values.max() && (move in isolation) == (b.moves.first().first in isolation)
        }
        var d = listOfNotNull(byMove, byMuscle).minOrNull() ?: return null
        d += gripGap(move, a.grip, b.grip)
        if (move !in core && a.posture != b.posture)
            d += if (a.posture != 'b' && b.posture != 'b') 3.0 else if (move in legs) 10.0 else 5.0
        if (a.oneSided != b.oneSided) d += 2.0
        d += levelCost(b)
        // The same exercise done with one arm on the same equipment helps least when that equipment is taken.
        val sameStation = a.station.isNotEmpty() && a.station == b.station
        if (a.group == b.group && (sameStation || source.equipment == other.equipment)) d = maxOf(d, GOOD + 1)
        else if (sameStation) d += 4.0
        return d
    }

    fun rank(source: SubstituteCandidate, pool: List<SubstituteCandidate>, limit: Int = 6): List<SubstituteCandidate> {
        class Match(val c: SubstituteCandidate, val distance: Double) {
            val score = distance - c.preference * MAX_PREFERENCE
            val group = c.traits!!.group
            val otherEquipment = c.equipment != source.equipment &&
                (c.traits!!.station.isEmpty() || c.traits.station != source.traits?.station)
        }
        val left = pool.filter { it.id != source.id }
            .mapNotNull { c -> distance(source, c)?.takeIf { it <= FARTHEST }?.let { Match(c, it) } }
            // Stable sorts: equal candidates keep the catalogue's order, which lists the basic version first.
            .sortedBy { it.score }.distinctBy { it.group }.toMutableList()
        val picked = mutableListOf<Match>()
        while (picked.size < limit) {
            val next = left.filter { m ->
                (m.distance <= GOOD || picked.size < SHORT_LIST) &&
                    (m.c.traits!!.station.isEmpty() || picked.count { it.c.traits!!.station == m.c.traits.station } < SAME_STATION_LIMIT)
            }.minByOrNull { m ->
                // Each further one on equipment already in the list says a little less.
                m.score + if (m.distance <= GOOD) minOf(6, 3 * picked.count { it.c.equipment == m.c.equipment }) else 100
            } ?: break
            picked += next
            left -= next
        }
        val others = left.filter { it.otherEquipment && it.distance <= GOOD }.toMutableList()
        while (others.isNotEmpty() && picked.count { it.otherEquipment } < MIN_OTHER_EQUIPMENT) {
            if (picked.size >= limit) picked.remove(picked.last { !it.otherEquipment })
            picked += others.removeAt(0)
        }
        return picked.map { it.c }
    }
}
