package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.AssistedExercise
import dev.kyungmin.watchcoach.core.ExerciseHistoryCodec
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.ProgressionDefaults
import dev.kyungmin.watchcoach.core.UnilateralExercises
import dev.kyungmin.watchcoach.core.roundPounds

/** Product starting estimates, not measured strength norms. Dumbbells use one dumbbell's mass. */
internal object ExerciseDefaults {
    private val largeMuscleGroups = setOf("가슴", "등", "하체")

    private val cableSmallMuscle = setOf("curl", "triceps_pushdown", "triceps_extension", "rear_delt", "front_raise", "rotation", "chest_fly")

    /**
     * Heavy compound lifts: barbell, dumbbell, smith and plate-machine bench presses, barbell and T-bar rows,
     * loaded squats, barbell deadlifts and leg presses, barbell overhead presses, whole-body barbell lifts. Machine chest presses, pulldowns and
     * other large-muscle work stay in the middle tier on purpose.
     */
    private val heavyCompoundIds = setOf(
        "flat_bench", "incline_bench", "decline_barbell_bench_press", "dumbbell_bench", "incline_dumbbell_bench_press",
        "decline_dumbbell_bench_press", "smith_flat_bench_press", "smith_incline_bench_press", "flat_machine_bench_press",
        "incline_machine_bench_press_plate", "decline_machine_bench_press_plate", "floor_press_barbell",
        "lying_tbar_row", "machine_tbar_row", "tbar_row_landmine", "barbell_row",
        "barbell_squat", "front_squat", "smith_squat", "hack_squat", "pendulum_squat", "box_squat", "zercher_squat", "belt_squat", "overhead_squat",
        "rack_pull", "romanian_deadlift_barbell", "stiff_leg_deadlift", "conventional_deadlift", "sumo_deadlift", "trap_bar_deadlift",
        "leg_press", "leg_press_horizontal",
        "barbell_overhead_press", "seated_barbell_overhead_press", "push_press", "close_grip_bench_press",
        "power_clean", "hang_clean", "snatch", "thruster",
    )

    /** Full deadlifts rest longest; RDL, stiff-leg and rack pulls stay with the other heavy compounds. */
    private val deadliftIds = setOf("conventional_deadlift", "sumo_deadlift", "trap_bar_deadlift")

    fun restGroup(exercise: ExerciseDefinition): RestMuscleGroup = when {
        exercise.id in deadliftIds -> RestMuscleGroup.DEADLIFT
        exercise.id in heavyCompoundIds -> RestMuscleGroup.HEAVY
        exercise.pattern == "calf" -> RestMuscleGroup.SMALL
        exercise.bodyCategory in largeMuscleGroups -> RestMuscleGroup.LARGE
        else -> RestMuscleGroup.SMALL
    }

    const val SHORT_REST_SECONDS = 60

    /**
     * One minute is enough for rotator-cuff rotations, which are light warm-ups, and for one-arm shoulder and arm work,
     * where each arm also rests while the other one works. One-arm back and chest work and one-leg work keep their tier.
     */
    fun restsShort(exercise: ExerciseDefinition): Boolean = exercise.pattern == "rotation" ||
        exercise.id in UnilateralExercises.ids && restGroup(exercise) == RestMuscleGroup.SMALL

    fun restSeconds(exercise: ExerciseDefinition): Int =
        if (restsShort(exercise)) SHORT_REST_SECONDS else restGroup(exercise).defaultSeconds

    /** Stored in [WorkoutProfile.experience]; anything else (blank or older free text) counts as [NEW]. */
    enum class TrainingLevel { NEW, NOVICE, INTERMEDIATE, ADVANCED }

    private val isolationPatterns = setOf("curl", "triceps_pushdown", "triceps_extension", "lateral_raise", "front_raise",
        "rear_delt", "rotation", "chest_fly", "pullover", "leg_extension", "leg_curl", "calf", "shrug", "forearm",
        "core_flexion", "core_stability", "core_rotation")
    private val lowerCompoundPatterns = setOf("leg_press", "squat", "hinge", "hip", "lunge")

    /** What a sex changes in a starting weight. [weightKg] is the reference lifter, the shares are of body weight. */
    private class Build(val upperMachine: Double, val other: Double, val weightKg: Double, val muscleShare: Double,
        val leanShare: Double, val healthyBmi: Double, val assistance: List<Double>)

    private val man = Build(1.0, 1.0, 75.0, 0.45, 0.83, 25.0, listOf(0.6, 0.5, 0.3, 0.2))
    /** Upper-body machine and cable work starts at about half the men's weight for women (20 kg -> 10, 10 kg -> 5). */
    private val woman = Build(0.5, 0.65, 60.0, 0.39, 0.72, 23.0, listOf(0.7, 0.6, 0.45, 0.3))
    private val between = Build(0.75, 0.825, 67.5, 0.42, 0.775, 24.0, listOf(0.65, 0.55, 0.375, 0.25))

    /** Not chosen (or "other", which older versions offered) starts halfway, not at the men's weight. */
    private fun build(profile: WorkoutProfile?) = when (profile?.gender) { "MALE" -> man; "FEMALE" -> woman; else -> between }

    /**
     * Estimated weight for about ten controlled repetitions, deliberately on the light side. The base numbers are a
     * first-month 75 kg lifter; the level multipliers follow the spread between the beginner, novice and intermediate
     * standards published by strengthlevel.com, held below them. Every profile field is optional.
     * For assisted machines the number is the assistance, so it falls as the lifter gets stronger.
     */
    fun startingWeight(exercise: ExerciseDefinition, profile: WorkoutProfile? = null): Double? {
        if (exercise.equipment == "맨몸" && exercise.id !in setOf("weighted_dip", "weighted_pull_up")) return null
        val build = build(profile)
        val level = TrainingLevel.entries.firstOrNull { it.name == profile?.experience } ?: TrainingLevel.NEW
        if (AssistedExercise.matches(exercise.id, exercise.name)) {
            val share = build.assistance[level.ordinal] +
                (if ((profile?.ageYears ?: 0) >= 60) 0.05 else 0.0)
            return generatedWeight(ProgressionDefaults.roundWeight(
                (profile?.weightKg ?: build.weightKg) * share, exercise.equipment,
            ))
        }
        val base = when {
            exercise.id in setOf("weighted_dip", "weighted_pull_up") -> 5.0
            exercise.equipment == "덤벨" -> when (exercise.pattern) {
                "lateral_raise", "front_raise", "rear_delt", "rotation" -> 4.0
                "curl", "triceps_extension", "chest_fly" -> 6.0
                "squat", "hinge", "row", "shrug", "pullover" -> 12.0
                else -> 8.0
            }
            exercise.equipment == "바벨" -> when (exercise.pattern) {
                "squat", "hinge", "row", "shrug" -> 30.0
                "curl", "triceps_extension", "rotation" -> 10.0
                else -> 20.0
            }
            // Cable lateral raises and external rotations start at 5 kg for everyone; scaling would only make them heavier.
            exercise.equipment == "케이블" && exercise.pattern in setOf("lateral_raise", "rotation") -> return generatedWeight(5.0)
            exercise.equipment == "케이블" && exercise.pattern in cableSmallMuscle -> 10.0
            exercise.equipment in setOf("머신", "핀 머신", "케이블") -> when (exercise.pattern) {
                "leg_press" -> 60.0
                "squat", "hinge", "hip" -> 30.0
                "rotation", "lateral_raise", "front_raise", "rear_delt" -> 10.0
                else -> 20.0
            }
            else -> 10.0
        }
        val upperMachine = exercise.equipment in setOf("머신", "핀 머신", "케이블") &&
            exercise.pattern !in lowerCompoundPatterns && exercise.pattern !in setOf("leg_extension", "leg_curl", "calf")
        val gender = if (upperMachine) build.upperMachine else build.other
        val age = when (profile?.ageYears) { in 1..17 -> 0.75; in 40..59 -> 0.9; in 60..120 -> 0.8; else -> 1.0 }
        // Overhead and incline pressing is weaker than flat pressing.
        val angle = when {
            exercise.pattern == "shoulder_press" && upperMachine -> 0.75
            exercise.id.startsWith("incline_") && exercise.pattern == "chest_press" -> 0.85
            else -> 1.0
        }
        val experience = when {
            exercise.equipment == "바벨" && exercise.pattern == "row" -> listOf(1.0, 1.25, 1.6, 2.0)
            exercise.pattern in isolationPatterns -> listOf(1.0, 1.25, 1.75, 2.0)
            exercise.pattern in lowerCompoundPatterns -> listOf(1.0, 1.35, 1.9, 2.4)
            else -> listOf(1.0, 1.5, 2.25, 3.0) // 75 kg man, bench: 20, 30, 45, 60
        }[level.ordinal]
        val kg = base * gender * age * angle * experience * bodyFactor(profile)
        return roundGeneratedWeight(kg, exercise)
    }

    /**
     * Body size relative to the reference lifter (75 kg man, 60 kg woman, or halfway). Muscle mass is the best clue, then body
     * fat, then body weight; with a height, weight above a healthy BMI does not count as strength.
     */
    private fun bodyFactor(profile: WorkoutProfile?): Double {
        if (profile == null) return 1.0
        val build = build(profile)
        val reference = build.weightKg
        val weight = profile.weightKg
        val muscle = profile.skeletalMuscleKg
        val fat = profile.bodyFatPercent
        val height = profile.heightCm?.div(100)
        val equivalent = when {
            muscle != null -> muscle / build.muscleShare
            weight == null -> reference
            fat != null -> weight * (1 - fat / 100) / build.leanShare
            height != null -> minOf(weight, build.healthyBmi * height * height)
            else -> weight
        }
        return (equivalent / reference).coerceIn(0.6, 1.4)
    }

    /** The empty bar: 20 kg for presses, squats and rows, 10 kg (EZ or short bar) for arm work. */
    private fun emptyBar(exercise: ExerciseDefinition) =
        if (exercise.pattern in setOf("curl", "triceps_extension", "rotation", "forearm")) 10.0 else 20.0

    /** Rounds to a weight that is easy to load: barbells in 10 kg steps (arm work 5 kg) and never below the bar. */
    private fun roundGeneratedWeight(weightKg: Double, exercise: ExerciseDefinition, dumbbellStep: Boolean = true): Double =
        generatedWeight(kilogramStep(weightKg, exercise, dumbbellStep))

    private fun generatedWeight(rounded: Double): Double {
        if (!poundSteps || rounded <= 0) return rounded
        // A plate or pin in a pound gym: whole 5 lb, so 20 kg shows as 45 and not 44.1.
        return WeightUnit.LB.toKg(roundPounds(WeightUnit.LB.fromKg(rounded)).coerceAtLeast(5.0))
    }

    /** Set from the unit picked in Settings when the app starts and when it changes. */
    @Volatile var poundSteps = false

    private fun kilogramStep(weightKg: Double, exercise: ExerciseDefinition, dumbbellStep: Boolean): Double = when {
        exercise.equipment == "바벨" -> emptyBar(exercise).let { bar ->
            val step = if (bar < 20.0) 5.0 else 10.0
            (kotlin.math.floor(weightKg / step + 0.5) * step).coerceAtLeast(bar)
        }
        exercise.equipment == "덤벨" && !dumbbellStep -> kotlin.math.floor(weightKg + 0.5).coerceAtLeast(1.0)
        else -> ProgressionDefaults.roundWeight(weightKg, exercise.equipment)
    }

    /** Warm-up load before [working]; an assisted machine warms up with one step more help, not less weight. */
    fun warmupWeight(exercise: ExerciseDefinition, working: Double?, fraction: Double = 0.5): Double? = working?.let {
        if (AssistedExercise.matches(exercise.id, exercise.name)) generatedWeight(it + 10.0)
        else roundGeneratedWeight(it * fraction, exercise)
    }

    fun newExercise(exercise: ExerciseDefinition, profile: WorkoutProfile? = null,
        history: List<ExerciseLog> = emptyList(),
        firstWorkoutRestSeconds: Int = restSeconds(exercise),
    ): RoutineExercise {
        val exerciseHistory = history.filter { it.exerciseId == exercise.id }
        val hasCompletedSet = exerciseHistory.any { log -> log.sets.any { it.completed } }
        val shortOneArm = exercise.id in UnilateralExercises.ids && restsShort(exercise)
        val rest = if (hasCompletedSet && !shortOneArm) restSeconds(exercise) else firstWorkoutRestSeconds
        exercise.cardioMachine?.let { machine ->
            return RoutineExercise(exercise, mutableListOf(PlannedSet(null, 0,
                cardioSettings = dev.kyungmin.watchcoach.core.CardioSettings(machine))), rest)
        }
        if (exercise.kind == dev.kyungmin.watchcoach.core.ExerciseKind.HOLD) return RoutineExercise(exercise,
            MutableList(3) { PlannedSet(startingWeight(exercise, profile), 0, targetDurationSeconds = 30) }, rest)
        val ownHistory = exerciseHistory.filter { targetHistoryEquipment(it.exerciseId, it.equipment, exercise) == exercise.equipment }
        val own = latestWithWorkingSets(ownHistory)
        // Any matching history rules out borrowing, even if none of its sets is usable.
        val similar = if (ownHistory.isEmpty() && exercise.pattern.isNotBlank()) {
            val relatedIds = WorkoutData.catalog.filter { it.id != exercise.id && it.pattern == exercise.pattern }.map { it.id }.toSet()
            latestWithWorkingSets(history.filter { it.exerciseId in relatedIds })
        } else null
        val source = own ?: similar
        if (source != null) return RoutineExercise(exercise, workingSets(source).map { set ->
            val equipment = targetHistoryEquipment(source.exerciseId, source.equipment)
            PlannedSet(if (own != null) set.weightKg else relatedWeight(set.weightKg, equipment, exercise), set.reps)
        }.toMutableList(), rest)
        val starting = startingWeight(exercise, profile)
        val fractions = listOf(0.5, 0.7, 0.85, 1.0)
        val reps = listOf(15, 12, 10, 8)
        return RoutineExercise(exercise, fractions.mapIndexed { index, fraction ->
            val weight = if (index == 0) warmupWeight(exercise, starting, fraction) else starting?.let {
                if (AssistedExercise.matches(exercise.id, exercise.name)) it else roundGeneratedWeight(it * fraction, exercise)
            }
            PlannedSet(weight, reps[index],
                setType = if (index == 0 && starting != null) SetType.WARMUP else SetType.NORMAL)
        }.toMutableList(), rest)
    }

    private fun latestWithWorkingSets(history: List<ExerciseLog>): ExerciseLog? =
        history.filter { workingSets(it).isNotEmpty() }
            .maxWithOrNull(compareBy<ExerciseLog> { it.epochDay }.thenBy { it.startedAtMs }
                .thenBy { it.sessionId.orEmpty() }.thenBy { it.exerciseIndex }.thenBy { it.exerciseId }
                .thenBy { it.routineId.orEmpty() }.thenBy { ExerciseHistoryCodec.encode(listOf(it)) })

    internal fun workingSets(log: ExerciseLog) = log.sets.filter { set ->
        set.completed && set.repsEntered && !set.isWarmup && set.reps >= 0 &&
            set.weightKg?.let { it.isFinite() && it >= 0 } != false
    }

    /** Starting estimate for a different exercise in the same movement pattern. */
    internal fun relatedWeight(weightKg: Double?, sourceEquipment: String, exercise: ExerciseDefinition, dumbbellStep: Boolean = true): Double? {
        if (weightKg == null || weightKg == 0.0) return weightKg
        val converted = when {
            sourceEquipment == exercise.equipment -> weightKg
            exercise.equipment == "덤벨" -> roundGeneratedWeight(weightKg / 3, exercise, dumbbellStep)
            sourceEquipment == "덤벨" -> generatedWeight(ProgressionDefaults.roundWeight(weightKg * 3, exercise.equipment))
            else -> weightKg
        }
        // Related shoulder work must not seed a cable lateral raise above its fixed starting load.
        return if (exercise.equipment == "케이블" && exercise.pattern == "lateral_raise")
            minOf(converted, requireNotNull(startingWeight(exercise))) else converted
    }
}
