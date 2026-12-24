package dev.kyungmin.watchcoach.core

/** How hard each body part was worked recently, for the muscle map. */
object BodyLoad {
    /** About this many sets a week on one part counts as fully worked. */
    const val FULL_SETS = 12

    /** Sets per body part over the last [days] days ending at [today], from the logs of every exercise. */
    fun setsByPart(logs: List<ExerciseLog>, partOf: (String) -> String?, today: Long, days: Int = 7): Map<String, Int> =
        logs.filter { it.epochDay in (today - days + 1)..today }
            .mapNotNull { log -> partOf(log.exerciseId)?.let { part -> part to log.sets.count { it.completed && it.repsEntered } } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, counts) -> counts.sum() }

    /** 0..1 per part, 1 meaning [FULL_SETS] or more. */
    fun intensity(sets: Map<String, Int>): Map<String, Double> =
        sets.mapValues { (_, count) -> (count.toDouble() / FULL_SETS).coerceIn(0.0, 1.0) }

    /**
     * Days until a part is fully recovered after a hard session, i.e. where its [recoveryLeft] curve reaches zero
     * (rule-of-thumb gym convention, not a measured value).
     */
    val RECOVERY_DAYS = mapOf(
        "가슴" to 4.0, "광배근" to 4.0, "대원근" to 4.0, "기립근" to 4.0, "이두" to 3.0, "삼두" to 3.0,
        "전면어깨" to 3.0, "측면어깨" to 3.0, "후면어깨" to 3.0, "코어" to 3.0, "상부승모" to 3.0, "중앙승모" to 3.0,
        "대퇴사두" to 5.0, "햄스트링" to 5.0, "둔근" to 5.0, "내전근" to 3.0, "종아리" to 3.0, "전완" to 3.0,
    )

    /** The legs are split into these parts; [StatsAnalytics.muscleGroup] folds them back into "하체". */
    val LEG_PARTS = listOf("대퇴사두", "햄스트링", "둔근", "내전근", "종아리")

    /** The back is split into these parts (기립근 is the lower back); [StatsAnalytics.muscleGroup] folds them back into "등". */
    val BACK_PARTS = listOf("상부승모", "중앙승모", "대원근", "광배근", "기립근")

    /**
     * How much of a session's fatigue is left, by hours since it started: it stays at full strength for the first day
     * (soreness builds up to about a day later), then eases off slowly and drops faster towards the end. The points are
     * for a session that fills the colour (about [FULL_FATIGUE_SETS] sets); a smaller session is the same shape, lighter.
     */
    private val CURVE_BIG = RecoveryCurve(doubleArrayOf(0.0, 24.0, 48.0, 72.0, 96.0), doubleArrayOf(1.0, 1.0, 0.8, 0.5, 0.0))
    private val CURVE_LEGS = RecoveryCurve(doubleArrayOf(0.0, 24.0, 48.0, 72.0, 96.0, 120.0), doubleArrayOf(1.0, 1.0, 0.9, 0.6, 0.3, 0.0))
    private val CURVE_SMALL = RecoveryCurve(doubleArrayOf(0.0, 24.0, 48.0, 72.0), doubleArrayOf(1.0, 1.0, 0.55, 0.0))

    /** Share of fatigue left on [part] [ageHours] after a session (1 at the start, 0 once recovered). */
    fun recoveryLeft(part: String, ageHours: Double): Double = when (part) {
        "가슴", "광배근", "대원근", "기립근" -> CURVE_BIG
        "하체", "대퇴사두", "햄스트링", "둔근" -> CURVE_LEGS
        else -> CURVE_SMALL
    }.at(ageHours)

    /** Smooth, monotone curve through the given points (Fritsch-Carlson), 1 before the first and 0 after the last. */
    private class RecoveryCurve(private val x: DoubleArray, private val y: DoubleArray) {
        private val m: DoubleArray = slopes()

        private fun slopes(): DoubleArray {
            val n = x.size
            val h = DoubleArray(n - 1) { x[it + 1] - x[it] }
            val d = DoubleArray(n - 1) { (y[it + 1] - y[it]) / h[it] }
            val s = DoubleArray(n)
            for (i in 1 until n - 1) {
                s[i] = if (d[i - 1] * d[i] <= 0.0) 0.0 else {
                    val w1 = 2 * h[i] + h[i - 1]; val w2 = h[i] + 2 * h[i - 1]
                    (w1 + w2) / (w1 / d[i - 1] + w2 / d[i])
                }
            }
            s[0] = edge(h[0], h[1], d[0], d[1])
            s[n - 1] = edge(h[n - 2], h[n - 3], d[n - 2], d[n - 3])
            return s
        }

        private fun edge(h0: Double, h1: Double, d0: Double, d1: Double): Double {
            val v = ((2 * h0 + h1) * d0 - h0 * d1) / (h0 + h1)
            return when {
                v * d0 <= 0.0 -> 0.0
                d0 * d1 <= 0.0 && kotlin.math.abs(v) > 3 * kotlin.math.abs(d0) -> 3 * d0
                else -> v
            }
        }

        fun at(t: Double): Double {
            if (t <= x.first()) return y.first()
            if (t >= x.last()) return y.last()
            var i = 0
            while (t >= x[i + 1]) i++
            val h = x[i + 1] - x[i]
            val s = (t - x[i]) / h
            val s2 = s * s; val s3 = s2 * s
            val v = (2 * s3 - 3 * s2 + 1) * y[i] + (s3 - 2 * s2 + s) * h * m[i] +
                (-2 * s3 + 3 * s2) * y[i + 1] + (s3 - s2) * h * m[i + 1]
            return v.coerceIn(0.0, 1.0)
        }
    }

    /**
     * The parts a set of this exercise tires, each with the share of the set it counts for. The shoulder is split into
     * front, side and rear: presses mainly hit the front and a fifth on the side (triceps 0.4 a set), raises and rows their own head.
     * Chest presses add front-shoulder load too (0.5 a set, incline 0.8, decline 0.2) and triceps 0.5. Shrugs load the upper trapezius.
     * These weights paint muscles; sets per stats group are counted with [groupWeights].
     */
    fun partWeights(body: String, pattern: String, exerciseId: String = ""): Map<String, Double> {
        val reference = referencePartWeights(body, pattern, exerciseId)
        // Pulling down also draws the shoulder blades down and together. Hanging free, the lower back braces the body as well.
        if (body == "등" && pattern == "vertical_pull") return reference + ("중앙승모" to 0.4) +
            if (exerciseId in HANGING_PULLS) mapOf("기립근" to 0.2) else emptyMap()
        return when (exerciseId) {
            "farmers_carry" -> reference + mapOf("상부승모" to 0.6, "코어" to 0.4)
            "rack_pull" -> reference + mapOf("상부승모" to 0.6, "중앙승모" to 0.5)
            "conventional_deadlift" -> reference + mapOf("기립근" to 0.8, "상부승모" to 0.4, "중앙승모" to 0.3)
            "stiff_leg_deadlift" -> reference + mapOf("기립근" to 0.6, "상부승모" to 0.25)
            "romanian_deadlift_barbell", "romanian_deadlift_dumbbell" ->
                reference + mapOf("기립근" to 0.5, "상부승모" to 0.2)
            "straight_arm_pulldown" -> reference - "가슴" + ("삼두" to 0.3)
            "barbell_row", "bent_over_dumbbell_row", "tbar_row_landmine" -> reference + ("기립근" to 0.35)
            "meadows_row" -> reference + ("기립근" to 0.3)
            "power_clean", "hang_clean" -> cleanWeights
            "snatch" -> cleanWeights + ("중앙승모" to 0.3)
            "face_pull" -> reference + ("중앙승모" to 0.7)
            "cuban_press" -> reference + ("중앙승모" to 0.3)
            else -> reference
        }
    }

    private val HANGING_PULLS = setOf("pull_up", "chin_up", "neutral_grip_pull_up", "weighted_pull_up", "assisted_pull_up", "assisted_chin_up")

    private val cleanWeights = mapOf("둔근" to 0.5, "대퇴사두" to 0.5, "햄스트링" to 0.4,
        "기립근" to 0.5, "상부승모" to 0.5, "전면어깨" to 0.4, "코어" to 0.4)

    /** Established muscle shares used for regional statistics and substitute ranking. */
    fun referencePartWeights(body: String, pattern: String, exerciseId: String = ""): Map<String, Double> = when {
        // Whole-body lifts and swings are spread over the big movers.
        // A swing is a hip hinge; a thruster is a front squat into an overhead press, with no pull in it.
        body == "전신" -> if (pattern == "hinge") mapOf("둔근" to 1.0, "햄스트링" to 0.8, "기립근" to 0.4, "코어" to 0.4)
            else if (exerciseId == "thruster") mapOf("대퇴사두" to 0.8, "전면어깨" to 0.8, "둔근" to 0.6, "삼두" to 0.5, "코어" to 0.5)
            // Cleans and snatches: the lower back holds the pull from the floor, the upper trapezius finishes it.
            else mapOf("대퇴사두" to 0.4, "둔근" to 0.4, "기립근" to 0.4, "상부승모" to 0.2, "전면어깨" to 0.5, "코어" to 0.4)
        // Movements listed under two body parts load both, whichever list they sit in.
        // Pullovers standing or on a machine are lat work; the lying ones load the chest more. The machine dip keeps the torso upright.
        pattern == "pullover" -> if (body == "등") mapOf("광배근" to 1.0, "대원근" to 0.9, "가슴" to 0.4)
            else mapOf("가슴" to 0.7, "광배근" to 0.5, "대원근" to 0.45)
        exerciseId == "machine_dip" -> mapOf("삼두" to 1.0, "가슴" to 0.6, "전면어깨" to 0.4)
        pattern == "dip" -> mapOf("가슴" to 1.0, "삼두" to 0.8, "전면어깨" to 0.5)
        else -> partWeightsOf(body, pattern, exerciseId)
    }

    /**
     * The share of a set each stats group is credited with, at most one. Painting a muscle more finely must not change set
     * counts, so helpers that only the paint shows (the middle trapezius in rear-delt flies, the extra rear shoulder in rows)
     * are left at what they always counted.
     */
    fun groupWeights(body: String, pattern: String, exerciseId: String = ""): Map<String, Double> {
        val parts = referencePartWeights(body, pattern, exerciseId).toMutableMap()
        if (pattern == "rear_delt" && exerciseId != "face_pull") parts -= "중앙승모"
        if (body == "등" && pattern == "row") parts["후면어깨"] = 0.4
        return StatsAnalytics.groupShares(parts).mapValues { it.value.coerceAtMost(1.0) }
    }

    private fun partWeightsOf(body: String, pattern: String, exerciseId: String): Map<String, Double> = when (body) {
        "어깨" -> when (pattern) {
            // A Cuban press rotates the arms out under load before the press.
            "shoulder_press" -> if (exerciseId == "cuban_press") mapOf("후면어깨" to 0.8, "측면어깨" to 0.7, "전면어깨" to 0.7, "상부승모" to 0.4, "삼두" to 0.3)
                else mapOf("전면어깨" to 1.0, "측면어깨" to 0.2, "삼두" to 0.4)
            "front_raise" -> mapOf("전면어깨" to 1.0)
            "lateral_raise" -> mapOf("측면어깨" to 1.0)
            "row" -> mapOf("측면어깨" to 1.0, "상부승모" to 0.5)
            // Pulling the arms back also squeezes the shoulder blades together; turning them out hardly does.
            "rear_delt" -> mapOf("후면어깨" to 1.0, "중앙승모" to 0.4)
            "rotation" -> mapOf("후면어깨" to 1.0)
            "shrug" -> mapOf("상부승모" to 1.0)
            else -> emptyMap()
        }
        // Chest presses also load the front shoulder, incline ones the most, decline ones the least.
        // Lats and teres major work together in every pull. Pulldowns and pull-ups get the middle and lower trapezius in [partWeights] only; rows add it and
        // the rear shoulder clearly and its upper part a little. Hinges are lower-back work that also drives the legs.
        "등" -> when (pattern) {
            "hinge" -> when (exerciseId) {
                "good_morning" -> mapOf("햄스트링" to 1.0, "둔근" to 0.8, "기립근" to 0.7)
                "hyperextension" -> mapOf("기립근" to 1.0, "둔근" to 0.7, "햄스트링" to 0.6)
                else -> mapOf("기립근" to 1.0, "햄스트링" to 0.4, "둔근" to 0.4, "상부승모" to 0.3)
            }
            "row" -> mapOf("광배근" to 1.0, "대원근" to 0.9, "중앙승모" to 0.6, "이두" to 0.6, "후면어깨" to 0.5, "상부승모" to 0.25)
            else -> mapOf("광배근" to 1.0, "대원근" to 0.9, "이두" to 0.6, "후면어깨" to 0.4)
        }
        "가슴" -> if (pattern == "push_up") mapOf("가슴" to 1.0, "삼두" to 0.5, "전면어깨" to 0.5)
        else if (pattern == "chest_press") mapOf("가슴" to 1.0, "전면어깨" to when { "incline" in exerciseId -> 0.8; "decline" in exerciseId -> 0.2; else -> 0.5 }, "삼두" to 0.5) else mapOf("가슴" to 1.0)
        // Push-ups and close-grip presses work chest, triceps and front shoulder together, in a different mix.
        "삼두" -> when (pattern) {
            "chest_press" -> mapOf("삼두" to 1.0, "가슴" to 0.5, "전면어깨" to 0.3)
            "push_up" -> mapOf("삼두" to 1.0, "가슴" to 0.5, "전면어깨" to 0.5)
            else -> mapOf("삼두" to 1.0)
        }
        // Neutral grips bring in the forearm (brachioradialis); an overhand grip makes it the main mover.
        "이두" -> when {
            "reverse_curl" in exerciseId -> mapOf("전완" to 1.0, "이두" to 0.7)
            "hammer_curl" in exerciseId || exerciseId == "zottman_curl" -> mapOf("이두" to 1.0, "전완" to 0.6)
            else -> mapOf("이두" to 1.0)
        }
        "코어" -> mapOf(body to 1.0)
        "하체" -> legWeights(pattern, exerciseId)
        else -> if (body in RECOVERY_DAYS) mapOf(body to 1.0) else emptyMap()
    }

    /**
     * The legs by movement: squats, presses and lunges drive the quads with the glutes and adductors, hinges the hamstrings
     * and glutes (full deadlifts also the quads and the back), curls the hamstrings, hip work its own muscle, calf raises the calves.
     */
    private fun legWeights(pattern: String, exerciseId: String): Map<String, Double> = when (pattern) {
        "squat" -> if (exerciseId == "sissy_squat") mapOf("대퇴사두" to 1.0)
            else mapOf("대퇴사두" to 1.0, "둔근" to 0.7, "내전근" to if (exerciseId == "cossack_squat") 0.8 else 0.5)
        "leg_press" -> mapOf("대퇴사두" to 1.0, "둔근" to 0.5, "내전근" to 0.3)
        "lunge" -> mapOf("대퇴사두" to 1.0, "둔근" to 0.8, "내전근" to if (exerciseId == "lateral_lunge") 0.8 else 0.3)
        "leg_extension" -> mapOf("대퇴사두" to 1.0)
        "leg_curl" -> mapOf("햄스트링" to 1.0)
        "hip" -> when (exerciseId) {
            "hip_adduction" -> mapOf("내전근" to 1.0)
            "hip_abduction" -> mapOf("둔근" to 1.0)
            "hip_thrust_barbell", "hip_thrust_machine", "glute_bridge" -> mapOf("둔근" to 1.0, "햄스트링" to 0.4)
            else -> mapOf("둔근" to 1.0)
        }
        "hinge" -> when (exerciseId) {
            "romanian_deadlift_barbell", "romanian_deadlift_dumbbell", "stiff_leg_deadlift" -> mapOf("햄스트링" to 1.0, "둔근" to 0.8, "기립근" to 0.3)
            "sumo_deadlift" -> mapOf("둔근" to 1.0, "햄스트링" to 0.6, "대퇴사두" to 0.5, "내전근" to 0.6, "기립근" to 0.5, "상부승모" to 0.3)
            "trap_bar_deadlift" -> mapOf("둔근" to 1.0, "대퇴사두" to 0.7, "햄스트링" to 0.6, "기립근" to 0.5, "상부승모" to 0.3)
            else -> mapOf("둔근" to 1.0, "햄스트링" to 0.8, "대퇴사두" to 0.4, "기립근" to 0.5, "상부승모" to 0.3)
        }
        "calf" -> mapOf("종아리" to 1.0)
        else -> mapOf("대퇴사두" to 1.0, "둔근" to 0.5)
    }

    /** This many un-recovered sets on one part paint it at full strength. */
    const val FULL_FATIGUE_SETS = 15

    /** Session time, with local noon for legacy records that only have a date. */
    fun startedAtMs(log: ExerciseLog, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long =
        log.startedAtMs.takeIf { it > 0 } ?: java.time.LocalDate.ofEpochDay(log.epochDay)
            .atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    /** Date-only callers keep their noon-to-noon interpretation. */
    fun fatigueByPart(logs: List<ExerciseLog>, weightsOf: (String) -> Map<String, Double>?, today: Long): Map<String, Double> =
        fatigueByPartAt(logs, weightsOf, java.time.LocalDate.ofEpochDay(today)
            .atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())

    /** Accumulated fatigue at an instant; future sessions contribute nothing. */
    fun fatigueByPartAt(
        logs: List<ExerciseLog>, weightsOf: (String) -> Map<String, Double>?, atMs: Long,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): Map<String, Double> {
        val units = HashMap<String, Double>()
        for (log in logs) {
            val start = startedAtMs(log, zone)
            if (start > atMs) continue
            val sets = log.sets.count { it.completed && it.repsEntered }
            if (sets == 0) continue
            val ageHours = (atMs - start) / 3_600_000.0
            for ((part, weight) in weightsOf(log.exerciseId).orEmpty()) {
                if (part !in RECOVERY_DAYS) continue
                val left = recoveryLeft(part, ageHours)
                if (left > 0.0 && weight > 0) units.merge(part, sets * weight * left, Double::plus)
            }
        }
        return units.mapValues { (it.value / FULL_FATIGUE_SETS).coerceIn(0.0, 1.0) }
    }
}
