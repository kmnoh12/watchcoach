package dev.kyungmin.watchcoach.core

/**
 * Exercises whose buzz ran 0.2-0.4 s ahead of the end of the return on the user's recorded sets (2026-12-13,
 * "fix every exercise whose timing is off"). Each waits a share of the set's own rep period ([RepTempoCue]); only
 * the cue moves, counts and event times are unchanged.
 *
 * Listed only where two independent readings agreed (wrist-travel velocity and wrist rotation, gyro-tracked,
 * zero-phase; for reverse flies, principal gyro-axis angular stop and gravity-frame yaw stop): free and smith
 * benches, shoulder presses, curls, triceps extensions, and reverse flies. Raises, chest flies, rows and pulldowns
 * are not here: the two readings disagreed or already sat on the stop. Exercises without recordings keep their
 * family's cue, so add one only with recorded sets.
 */
internal object RecordedSetCues {
    private const val MAX_DELAY_MS = 600L

    /** Exercise to (share of the rep period, hold-back of the first rep in ms). */
    private val TUNED: Map<String, Pair<Double, Long>> = mapOf(
        "flat_bench" to (0.11 to 300L),
        "smith_flat_bench_press" to (0.15 to 340L),
        "incline_bench" to (0.11 to 300L),
        "smith_incline_bench_press" to (0.16 to 330L),
        "dumbbell_shoulder_press" to (0.16 to 340L),
        "smith_shoulder_press" to (0.16 to 320L),
        "machine_shoulder_press" to (0.19 to 420L),
        "machine_shoulder_press_plate" to (0.21 to 460L),
        "ez_biceps_curl" to (0.10 to 240L),
        "incline_curl" to (0.17 to 400L),
        "incline_hammer_curl" to (0.11 to 220L),
        "rope_hammer_curl" to (0.09 to 200L),
        "cable_pushdown" to (0.13 to 320L),
        "rope_extension" to (0.16 to 360L),
        "rope_overhead_extension" to (0.12 to 260L),
        "cable_overhead_extension" to (0.16 to 340L),
        "dumbbell_triceps_extension" to (0.24 to 450L),
        "machine_reverse_fly" to (0.16 to 550L),
        "single_arm_cable_reverse_fly" to (0.14 to 550L),
    )

    val exercises: Set<String> get() = TUNED.keys

    fun forExercise(exerciseId: String): RepTempoCue? =
        TUNED[exerciseId]?.let { (share, first) -> RepTempoCue(share, firstDelayMs = first, maxDelayMs = MAX_DELAY_MS) }
}
