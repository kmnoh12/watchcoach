package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/** Motion families describe the observable wrist cycle, not whole-body form. */
enum class MotionFamily {
    FLEXION_EXTENSION,
    PRESS_RETURN,
    VERTICAL_PRESS_RETURN,
    TRANSLATION_PRESS_RETURN,
    PULL_RETURN,
    MULTI_AXIS_RETURN,
    ARC_RETURN,
    FOREARM_ROTATION,
    CYCLE_AXIS_RETURN,
    UNOBSERVABLE_MANUAL;

    val sharedAlgorithmId: String
        get() = when (this) {
            FLEXION_EXTENSION -> "flexion-extension-pose-v5"
            PRESS_RETURN -> "press-return-family-v8"
            VERTICAL_PRESS_RETURN -> "vertical-press-return-family-v2"
            TRANSLATION_PRESS_RETURN -> "translation-press-return-family-v7"
            PULL_RETURN -> "pull-return-family-v5"
            MULTI_AXIS_RETURN -> "multi-axis-return-family-v4"
            ARC_RETURN -> "arc-return-family-v2"
            FOREARM_ROTATION -> "forearm-rotation-family-v4"
            CYCLE_AXIS_RETURN -> "cycle-axis-return-family-v15"
            UNOBSERVABLE_MANUAL -> "manual-required-v3"
        }

    /** Accepted only to replay an explicitly frozen historical detector. */
    val legacyAlgorithmId: String?
        get() = when (this) {
            PRESS_RETURN -> "press-return-family-v3"
            PULL_RETURN -> "pull-return-family-v3"
            MULTI_AXIS_RETURN, FOREARM_ROTATION -> sharedAlgorithmId.removeSuffix("v4") + "v3"
            CYCLE_AXIS_RETURN -> "cycle-axis-return-family-v1"
            else -> null
        }

    fun supportsAlgorithm(id: String): Boolean = id == sharedAlgorithmId || id == legacyAlgorithmId ||
        (this == VERTICAL_PRESS_RETURN && id in setOf("vertical-press-return-family-v1", "vertical-press-return-family-v3", "vertical-press-return-family-v4", "vertical-press-return-family-v5", LungeTravel.WALK_FILTER, LungeTravel.ID, ThrusterReturnDetector.ID)) ||
        (this == FLEXION_EXTENSION && id in setOf("flexion-extension-pose-v4", "flexion-extension-pose-v6", "flexion-extension-pose-v7", "flexion-extension-pose-v8", "flexion-extension-pose-v9", "flexion-extension-pose-v10", "flexion-extension-pose-v11",
            ProfiledMotionRepDetector.TATE_PRESS_POSE)) ||
        (this == PRESS_RETURN && id in setOf("press-return-family-v4", "press-return-family-v5", "press-return-family-v6",
            "press-return-family-v7", "press-return-family-v9", "press-return-family-v10", "press-return-family-v11", "press-return-family-v12")) ||
        (this == PULL_RETURN && id in setOf("pull-return-family-v4", "pull-return-family-v6", "pull-return-family-v7", "pull-return-family-v8", "pull-return-family-v9", "pull-return-family-v10", "pull-return-family-v11", "pull-return-family-v12", "pull-return-family-v13", "pull-return-family-v14")) ||
        (this == MULTI_AXIS_RETURN && id in setOf("multi-axis-return-family-v5", "multi-axis-return-family-v6", "multi-axis-return-family-v7", "multi-axis-return-family-v8")) ||
        (this == ARC_RETURN && id in setOf("arc-return-family-v1", ForearmRotationRepDetector.SLOW_ARC)) ||
        (this == FOREARM_ROTATION && id == ForearmRotationRepDetector.SLOW_ROTATION) ||
        (this == TRANSLATION_PRESS_RETURN && id in setOf(MachineBenchPressPath.ID, MachineBenchPressPath.V4_ID, MachineBenchPressPath.V3_ID, MachineBenchPressPath.V2_ID, MachineBenchPressPath.LEGACY_ID, "translation-press-return-family-v1",
            "translation-press-return-family-v2", "translation-press-return-family-v3", "translation-press-return-family-v4",
            "translation-press-return-family-v5", "translation-press-return-family-v6", "translation-press-return-family-v8", "translation-press-return-family-v9", "translation-press-return-family-v10", "translation-press-return-family-v11", ProfiledMotionRepDetector.SLOW_BENCH_RETURN)) ||
        (this == CYCLE_AXIS_RETURN && id in setOf(
            ProfiledMotionRepDetector.RECOVER_INITIAL_HANG, ProfiledMotionRepDetector.SWING_RETURN,
            ProfiledMotionRepDetector.RECOVER_PREPARED_HANG,
            ProfiledMotionRepDetector.RECENTER_DUMBBELL_ROW,
            ProfiledMotionRepDetector.REFRESH_PUSH_UP_REFERENCE,
            ProfiledMotionRepDetector.DUMBBELL_EXTENSION_RETURN, ProfiledMotionRepDetector.EXTENSION_OPENING_REVERSAL, "cycle-axis-return-family-v39",
            ProfiledMotionRepDetector.STABLE_CABLE_RAISE, ProfiledMotionRepDetector.STABLE_DUMBBELL_RAISE,
            ProfiledMotionRepDetector.SPLIT_RAISE_RETURN, DetectorCompatibility.SLOW_RAISE_RETURN,
            ProfiledMotionRepDetector.RACK_PULL_HEIGHT_RETURN, ProfiledMotionRepDetector.UNEVEN_ROW_TEMPO,
            "cycle-axis-return-family-v2", "cycle-axis-return-family-v3", "cycle-axis-return-family-v4",
            "cycle-axis-return-family-v5", "cycle-axis-return-family-v6", "cycle-axis-return-family-v7",
            "cycle-axis-return-family-v8", "cycle-axis-return-family-v9", "cycle-axis-return-family-v10",
            "cycle-axis-return-family-v11", "cycle-axis-return-family-v12", "cycle-axis-return-family-v13",
            "cycle-axis-return-family-v14", "cycle-axis-return-family-v16", "cycle-axis-return-family-v17", "cycle-axis-return-family-v18", "cycle-axis-return-family-v19", "cycle-axis-return-family-v20", "cycle-axis-return-family-v21", "cycle-axis-return-family-v22", "cycle-axis-return-family-v23", "cycle-axis-return-family-v24", "cycle-axis-return-family-v25", "cycle-axis-return-family-v26", "cycle-axis-return-family-v27", "cycle-axis-return-family-v30", "cycle-axis-return-family-v32", "cycle-axis-return-family-v33", "cycle-axis-return-family-v34",
        ))

    val displayLabel: String
        get() = when (this) {
            FLEXION_EXTENSION -> "굴곡-신전 공통 측정"
            PRESS_RETURN -> "프레스-복귀 공통 측정"
            VERTICAL_PRESS_RETURN -> "상하 프레스-복귀 측정"
            TRANSLATION_PRESS_RETURN -> "이동 프레스-복귀 측정"
            PULL_RETURN -> "당김-복귀 공통 측정"
            MULTI_AXIS_RETURN -> "다축 왕복 공통 측정"
            ARC_RETURN -> "원호 왕복 공통 측정"
            FOREARM_ROTATION -> "전완 회전 공통 측정"
            CYCLE_AXIS_RETURN -> "주기 축 왕복 공통 측정"
            UNOBSERVABLE_MANUAL -> "수동 측정"
        }
}

data class ProfiledMotionRepEvent(
    val startTimestampNs: Long,
    val turnaroundTimestampNs: Long,
    val endTimestampNs: Long,
    val durationMs: Long,
    val peakMotionRate: Double,
    val motionDisplacement: Double,
    val trajectorySpread: Double,
    val confidence: Double,
    val cueDelayMs: Long = 0L,
)

/**
 * Deterministic, profile-driven repetition detector for non-rotation exercises.
 *
 * Flexion/extension uses departure from and return to the starting wrist tilt.
 * Other families retain their existing signed-signal cycle detector below.
 * Each exercise supplies a motion family; that family supplies shared thresholds. The detector only
 * claims a rep after two valid, opposite-direction lobes (out and back) and can
 * require multi-axis trajectory spread for arc/fly movements. It does not claim
 * joint position, shoulder fixation, load travel, or strict form.
 */
class ProfiledMotionRepDetector(
    private val profile: ExerciseTrackingProfile,
    /** Watch X axis sign toward the hand ([ForearmAxis]); fixes when a press counts. */
    private val handwardX: Int = ForearmAxis.DEFAULT_HANDWARD_X,
    /** Return timing from an earlier set of this exercise: rep 1's buzz uses it instead of a family guess. */
    private val cueSeed: CueTiming? = null,
    /** Watch Y axis sign toward the top of the upright display ([ForearmAxis.displayUpY]). */
    private val displayUpY: Int = 1,
    forearmSideKnown: Boolean = true,
) {
    companion object {
        private const val GRAVITY_FILTER_ALPHA = 0.10
        private const val MAX_SAMPLE_GAP_MS = 450L
        private const val MOTION_GYRO_FLOOR = 0.25
        internal const val MOTION_ACCELERATION_FLOOR = 0.25
        private const val FINISHED_STILL_NS = 2_500_000_000L
        private const val HELD_REP_STILL_NS = 4_000_000_000L
        private const val JOLT_NS = 1_500_000_000L
        private const val MOTION_BASELINE_TAU_S = 1.5
        private const val MOTION_SMOOTHING_TAU_S = 0.15
        private const val OVERHEAD_SET_END_MOTION_FRACTION = 0.30
        private const val OVERHEAD_SET_END_MAX_MOTION_SCALE = 5.0

        /** Provisional (no plate-press capture yet): a lobe this large that failed validation still shows which way the press goes. */
        private const val PHASE_LOBE_MIN_MS = 30L
        private const val PHASE_LOBE_FRACTION = 0.15

        /** A truncated opening press and the return that follows it are one rep when they are this close. */
        private const val OPENING_RESCUE_GAP_MS = 500L

        /** The pull alone is half a rep: it must not reach the counter before the handle comes back. */
        private val GUARDED_CABLE_ROWS = setOf("single_arm_cable_seated_row", "seated_cable_row_close")
        private val SEATED_ROWS = setOf("seated_row", "cable_seated_row", "seated_cable_row_close",
            "single_arm_machine_seated_row", "single_arm_cable_seated_row")

        /** Straight-arm pulldown and pullovers: the first lobe is the pull, so count at the return or 10 reps read 11 (virtual-watch replay). */
        private val RETURN_COUNTED = setOf("straight_arm_pulldown", "cable_pullover", "machine_pullover") + setOf(
            // Squats and hinges (virtual-watch tier 3): the wrist travels with the body, a rep is done when the lifter stands again.
            "squat", "goblet_squat", "dumbbell_goblet_squat", "smith_squat", "box_squat", "zercher_squat", "overhead_squat",
            "dumbbell_deadlift", "conventional_deadlift", "sumo_deadlift", "good_morning", "kettlebell_swing",
        )

        /** Deadlifts and hinges counted from the wrist's height change in metres instead of acceleration size (tempo independent). */
        private val HINGE_DISPLACEMENT = setOf(
            "sumo_deadlift", "trap_bar_deadlift", "conventional_deadlift", "dumbbell_deadlift",
            "romanian_deadlift_barbell", "romanian_deadlift_dumbbell", "stiff_leg_deadlift", "good_morning",
        )

        /** Translation-routed pushdowns whose forearm rotates ~66 deg around the elbow, lagging the slow gravity LPF on rep 1. */
        private val GYRO_GRAVITY_PUSHDOWNS = setOf("single_arm_cable_pushdown", "reverse_grip_pushdown")

        /** Flexion-extension curls that pronate at the top and lower pronated, inverting X/Z gravity while forearm Y matches bottom. */
        private val PRONATION_INVARIANT_POSES = setOf("zottman_curl")

        /** Rowing strokes with strong linear travel whose minor forearm pitch wiggle double-peaks in gyro. */
        private val DYN_ONLY_ROWS = setOf("one_arm_dumbbell_row")

        private val TRUNK_RETURNS = setOf("sit_up", "decline_sit_up", "crunch", "cable_crunch", "cable_seated_crunch",
            "cable_standing_crunch", "russian_twist", "woodchopper_cable", "ab_wheel_rollout", "pallof_press")

        /** The load rides on the torso (back, front rack, overhead, elbows, chest), so the wrist rises and
         * falls with the body and tilts with the trunk. Hanging-dumbbell squats tilt the wrist ~3 deg and stay
         * on the cycle-axis path; plain and front squat already count on their returns there. */
        private val TORSO_LOADED_SQUATS = setOf("barbell_squat", "box_squat", "dumbbell_goblet_squat",
            "overhead_squat", "smith_squat", "zercher_squat")

        private val PUSH_UPS = setOf("push_up", "incline_push_up", "diamond_push_up", "decline_push_up")
        private const val PLANK_RETURN = "cycle-axis-return-family-v23"
        private const val QUICK_PLANK_RETURN = "cycle-axis-return-family-v24"
        private const val IMPACT_GUARDED_PUSH_UP = "cycle-axis-return-family-v34"
        internal const val REFRESH_PUSH_UP_REFERENCE = "cycle-axis-return-family-v37"
        internal fun usesQuickPushUp(profile: ExerciseTrackingProfile) =
            profile.family == MotionFamily.CYCLE_AXIS_RETURN && profile.exerciseId in PUSH_UPS &&
                profile.id.substringBefore('+') in setOf(QUICK_PLANK_RETURN, IMPACT_GUARDED_PUSH_UP, REFRESH_PUSH_UP_REFERENCE)

        fun usesPlankReturn(profile: ExerciseTrackingProfile) = usesQuickPushUp(profile) ||
            profile.family == MotionFamily.CYCLE_AXIS_RETURN && profile.exerciseId in PUSH_UPS &&
                profile.id.substringBefore('+') in setOf(PLANK_RETURN, "cycle-axis-return-family-v22")

        private const val HANG_RETURN = "cycle-axis-return-family-v20"
        private const val ALL_GRIP_HANG_RETURN = "cycle-axis-return-family-v25"
        internal const val RECOVER_INITIAL_HANG = "cycle-axis-return-family-v29"
        internal const val SWING_RETURN = "cycle-axis-return-family-v31"
        internal const val RECOVER_PREPARED_HANG = "cycle-axis-return-family-v35"
        internal const val DUMBBELL_EXTENSION_RETURN = "cycle-axis-return-family-v42"
        internal const val EXTENSION_OPENING_REVERSAL = "cycle-axis-return-family-v38"
        internal const val STABLE_CABLE_RAISE = "cycle-axis-return-family-v40"
        internal const val STABLE_DUMBBELL_RAISE = "cycle-axis-return-family-v41"
        internal const val SPLIT_RAISE_RETURN = "cycle-axis-return-family-v43"
        internal const val RECENTER_DUMBBELL_ROW = "cycle-axis-return-family-v36"
        internal const val TATE_PRESS_POSE = "flexion-extension-pose-v12"
        internal const val RACK_PULL_HEIGHT_RETURN = "cycle-axis-return-family-v44"
        private val RECENTERED_DUMBBELL_ROWS = DYN_ONLY_ROWS + "bent_over_dumbbell_row"
        private val OVERHAND_PULL_UPS = setOf("pull_up", "weighted_pull_up", "assisted_pull_up")
        internal val ALL_HANG_PULL_UPS = OVERHAND_PULL_UPS + setOf("chin_up", "assisted_chin_up", "neutral_grip_pull_up")

        internal fun usesUnifiedHangReturn(profile: ExerciseTrackingProfile) =
            profile.family == MotionFamily.CYCLE_AXIS_RETURN && profile.exerciseId in ALL_HANG_PULL_UPS &&
                when (profile.id.substringBefore('+')) {
                    ALL_GRIP_HANG_RETURN, RECOVER_INITIAL_HANG, SWING_RETURN, RECOVER_PREPARED_HANG -> true
                    else -> false
                }

        fun usesSwingReturn(profile: ExerciseTrackingProfile) =
            usesUnifiedHangReturn(profile) && profile.id.substringBefore('+') in setOf(SWING_RETURN, RECOVER_PREPARED_HANG)

        fun usesHangReturn(profile: ExerciseTrackingProfile) = usesUnifiedHangReturn(profile) ||
            profile.family == MotionFamily.CYCLE_AXIS_RETURN && profile.exerciseId in OVERHAND_PULL_UPS &&
                profile.id.substringBefore('+') == HANG_RETURN

        internal fun currentAlgorithmId(exerciseId: String, family: MotionFamily): String {
            val base = baseAlgorithmId(exerciseId, family)
            val guarded = DetectorCompatibility.gripGuards.firstOrNull {
                it.replaces == base && exerciseId in it.exercises
            }?.id ?: base
            val tilt = DetectorCompatibility.latReturnTilt
            val before = if (guarded == tilt.replaces && exerciseId in tilt.exercises) tilt.id else guarded
            return DetectorCompatibility.tempoChanges.firstOrNull { it.replaces == before && exerciseId in it.exercises }?.id ?: before
        }

        private fun baseAlgorithmId(exerciseId: String, family: MotionFamily): String = when {
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId in ALL_HANG_PULL_UPS -> RECOVER_PREPARED_HANG
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId == "rack_pull" -> RACK_PULL_HEIGHT_RETURN
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId == "dumbbell_triceps_extension" -> DUMBBELL_EXTENSION_RETURN
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId in RECENTERED_DUMBBELL_ROWS -> RECENTER_DUMBBELL_ROW
            family == MotionFamily.FLEXION_EXTENSION && exerciseId == "cable_pushdown" -> "flexion-extension-pose-v11"
            family == MotionFamily.FLEXION_EXTENSION && exerciseId == "tate_press" -> TATE_PRESS_POSE
            family == MotionFamily.FLEXION_EXTENSION && exerciseId == "ez_lying_extension" -> "flexion-extension-pose-v10"
            family == MotionFamily.FLEXION_EXTENSION &&
                (exerciseId in COUNTED_START_POSES || exerciseId in ADDITIONAL_COUNTED_START_POSES) -> "flexion-extension-pose-v9"
            family == MotionFamily.FLEXION_EXTENSION && exerciseId in RECOVERABLE_POSES -> "flexion-extension-pose-v8"
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId in GUARDED_CABLE_ROWS -> "cycle-axis-return-family-v21"
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId in SETTLED_ROWS -> UNEVEN_ROW_TEMPO
            family == MotionFamily.CYCLE_AXIS_RETURN &&
                exerciseId == "dumbbell_lateral_raise" -> SPLIT_RAISE_RETURN
            family == MotionFamily.CYCLE_AXIS_RETURN &&
                exerciseId == "one_arm_cable_lateral" -> STABLE_CABLE_RAISE
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId in LATE_PEAK_CYCLES -> "cycle-axis-return-family-v33"
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId == "single_arm_dumbbell_lateral_raise" ->
                "cycle-axis-return-family-v19"
            family == MotionFamily.MULTI_AXIS_RETURN && exerciseId in PAUSE_RETURN_REVERSE_FLIES -> "multi-axis-return-family-v8"
            family == MotionFamily.MULTI_AXIS_RETURN && exerciseId == "machine_fly" -> "multi-axis-return-family-v6"
            family == MotionFamily.MULTI_AXIS_RETURN && exerciseId in SETTLED_FLY_STARTS -> "multi-axis-return-family-v5"
            family == MotionFamily.PULL_RETURN && exerciseId == "lat_pull_down" -> "pull-return-family-v10"
            family == MotionFamily.PULL_RETURN && exerciseId in OPENING_TWITCH_PULLDOWNS -> "pull-return-family-v9"
            family == MotionFamily.PULL_RETURN && exerciseId in REVOTED_PULLDOWNS -> "pull-return-family-v13"
            family == MotionFamily.PULL_RETURN && exerciseId in RETURN_POSE_PULLDOWNS -> "pull-return-family-v7"
            family == MotionFamily.TRANSLATION_PRESS_RETURN && exerciseId in SLOW_BENCHES -> SLOW_BENCH_RETURN
            family == MotionFamily.VERTICAL_PRESS_RETURN && exerciseId in LungeTravel.exercises -> LungeTravel.ID
            family == MotionFamily.VERTICAL_PRESS_RETURN && exerciseId == "thruster" -> ThrusterReturnDetector.ID
            family == MotionFamily.VERTICAL_PRESS_RETURN && exerciseId == "machine_shoulder_press_plate" ->
                "vertical-press-return-family-v4"
            family == MotionFamily.VERTICAL_PRESS_RETURN && exerciseId in SHOULDER_PRESSES -> "vertical-press-return-family-v5"
            family == MotionFamily.CYCLE_AXIS_RETURN && (exerciseId == "goblet_squat" || exerciseId in TORSO_LOADED_SQUATS) ->
                "cycle-axis-return-family-v16"
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId in PREPARED_PULL_AND_RAISE_RETURNS ->
                "cycle-axis-return-family-v17"
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId == "push_up" -> REFRESH_PUSH_UP_REFERENCE
            family == MotionFamily.CYCLE_AXIS_RETURN && exerciseId in PUSH_UPS -> QUICK_PLANK_RETURN
            family == MotionFamily.PRESS_RETURN && exerciseId in FOREARM_CHEST_PRESSES -> "press-return-family-v10"
            family == MotionFamily.PRESS_RETURN && exerciseId == "machine_dip" ->
                "press-return-family-v9"
            else -> family.sharedAlgorithmId
        }

        internal const val SLOW_BENCH_RETURN = "translation-press-return-family-v12"

        /** Translation press v11 ([AdaptivePressDetector]): the benches replayed with rests at eight phases of a rep. */
        private val RESTED_BENCHES = setOf("flat_bench", "smith_flat_bench_press", "smith_incline_bench_press")
        private val SLOW_BENCHES = RESTED_BENCHES + setOf("decline_barbell_bench_press", "incline_bench")

        /** Press v10 ([AdaptivePressDetector]): the seated chest presses with recorded sets open with a push toward the hand. */
        private val FOREARM_CHEST_PRESSES = setOf("chest_press", "machine_chest_press_plate")

        /** Cycle axis v33 ([CycleAxisRepDetector]): the exercises with recorded sets where the rest after the last rep counted. */
        private val LATE_PEAK_CYCLES = setOf("machine_lateral_raise", "one_arm_cable_lateral", "straight_arm_pulldown")

        /** Cycle axis v27 ([RowReturnStopDetector]): the rows with recorded sets of their own on that detector. */
        /** Row v27 that also counts a rep with one slow half ([RowReturnStopDetector]). */
        internal const val UNEVEN_ROW_TEMPO = "cycle-axis-return-family-v45"
        internal val SETTLED_ROWS = setOf("seated_row", "cable_seated_row", "machine_row_plate", "high_row_machine")

        /** Pull v7: a return that does not end in the set's own top-of-rep wrist pose waits for the next rep to count. */
        private val RETURN_POSE_PULLDOWNS = setOf("lat_pull_down", "one_arm_lat_pull_down")

        /** Pull v9 is v5 plus the opening-twitch check that v8 adds to v7. */
        private val OPENING_TWITCH_PULLDOWNS = setOf("machine_pulldown_plate")

        /**
         * Pull v13 is v9 that reads the pull direction from the arms-up pose until the first rep counts. Only the wide machine has
         * recordings; on 46 recorded sets of other pulldowns v13 changed no total against v9.
         */
        internal val REVOTED_PULLDOWNS = setOf(
            "wide_pulldown_machine", "machine_pulldown_pin", "single_arm_machine_pulldown_pin", "single_arm_machine_pulldown_plate",
            "machine_front_pulldown_pin", "machine_front_pulldown_plate", "reverse_lat_pull_down",
            "v_bar_lat_pulldown", "mag_grip_lat_pulldown", "behind_neck_lat_pulldown", "rope_lat_pulldown",
        )

        /** Vertical press v5 ([VerticalPressRepDetector]): the shoulder presses with recorded sets of their own. */
        private val SHOULDER_PRESSES = setOf("machine_shoulder_press",
            "dumbbell_shoulder_press", "smith_shoulder_press")

        /** Multi-axis v5: the small settle after a still preparation does not choose which end of the stroke counts. */
        private val SETTLED_FLY_STARTS = setOf("machine_reverse_fly", "machine_fly")

        /** Multi-axis v8: a mid-set breather at the handles does not push the next reverse-fly rep past maximumRepMs. */
        private val PAUSE_RETURN_REVERSE_FLIES = setOf("machine_reverse_fly", "single_arm_cable_reverse_fly")

        /**
         * Flexion-extension v6 also counts a deep rep that turns around short of the start ([ReturnToPoseRepDetector]).
         * Only where recorded sets showed such reps merging (2026-10-17, 11-03, 12-22): elsewhere it gained no rep in the
         * recordings, and handling the grip can look the same, so add an exercise only with a recorded set that needs it.
         */
        internal val SHORT_RETURN_EXTENSIONS = setOf("machine_triceps_extension", "cable_pushdown", "rope_extension")
        // A still hold 20–30 degrees from the working pose hid returns on recorded sets of these exercises.
        internal val COUNTED_START_POSES = setOf("ez_biceps_curl", "incline_hammer_curl", "rope_hammer_curl", "cable_pushdown")
        // A tilted hold hid at least half the returns in saved motion or MM-Fit curls.
        internal val ADDITIONAL_COUNTED_START_POSES = setOf(
            "barbell_biceps_curl", "preacher_curl", "incline_curl", "dumbbell_curl", "rope_extension", "ez_lying_extension",
        )
        internal val RECOVERABLE_POSES = ExerciseMotionCatalog.explicitBindings
            .filter { it.family == MotionFamily.FLEXION_EXTENSION && it.exerciseId !in PRONATION_INVARIANT_POSES &&
                !it.exerciseId.endsWith("_press") }
            .map { it.exerciseId }.toSet()

        private val BAR_PULL_UPS = setOf("pull_up", "weighted_pull_up", "neutral_grip_pull_up", "assisted_pull_up")

        private val FIXED_HAND_PRESS_RETURNS = setOf(
            "decline_push_up", "diamond_push_up", "chest_dip", "weighted_dip", "assisted_dip",
        )

        /** Note #45: after the last rep the arms come down from overhead, a departure that never returns. */
        private val OVERHEAD_EXTENSIONS = setOf("cable_overhead_extension", "single_arm_cable_overhead_extension",
            "rope_overhead_extension")

        private val PREPARED_PULL_AND_RAISE_RETURNS = setOf(
            "inverted_row", "lying_tbar_row", "cable_upright_row", "straight_arm_pulldown",
            "cable_front_raise", "single_arm_cable_front_raise",
        )

        /** These guided presses use an explicit quiet preparation to separate wrist pitch from travel. */
        private val MACHINE_CHEST_PRESSES = setOf("chest_press", "machine_chest_press_plate",
            "incline_machine_chest_press_pin", "incline_machine_chest_press_plate", "decline_machine_chest_press")

        private val PREPARED_BENCH_PRESSES = setOf(
            "smith_flat_bench_press", "smith_close_grip_bench_press", "smith_decline_close_grip_bench_press",
            "incline_dumbbell_bench_press", "single_arm_dumbbell_bench_press", "guillotine_press",
        )

        /**
         * Barbell (and incline smith) bench presses start unracked with arms extended at the top, so each rep
         * lowers first (DOWN) and finishes on the press-up (UP). Carrying gravity from the stream prevents wrist
         * tilt during the opening lowering from flipping the detector into machine-bench (UP -> DOWN) phase.
         */
        private val BARBELL_TOP_START_BENCHES = setOf(
            "flat_bench", "incline_bench", "decline_barbell_bench_press",
            "close_grip_bench_press", "smith_incline_bench_press",
        )

        /**
         * Rowing exercises routed to direct causal return-stop detection ([RowReturnStopDetector]).
         * Scoped strictly to rows so lateral/front raises, straight-arm pulldowns, face pulls,
         * squats, and pull-ups keep their existing [CycleAxisRepDetector] behavior unchanged.
         */
        private val ROW_RETURN_STOP_EXERCISES = setOf(
            "seated_row", "cable_seated_row", "seated_cable_row_close",
            "single_arm_machine_seated_row", "single_arm_cable_seated_row",
            "one_arm_cable_row", "barbell_row", "bent_over_dumbbell_row", "one_arm_dumbbell_row",
            "lying_tbar_row", "machine_row_plate", "single_arm_plate_loaded_row",
            "high_row_machine", "single_arm_high_row_machine", "machine_tbar_row", "tbar_row_landmine",
            "chest_supported_dumbbell_row", "single_arm_chest_supported_dumbbell_row",
            "seal_row", "meadows_row", "inverted_row",
        )
    }

    private val measurementRecipe = ExerciseMeasurementContracts.resolve(profile.exerciseId).recipe
    private val tempoChange = DetectorCompatibility.tempoChanges.firstOrNull {
        it.id == profile.id.substringBefore('+') && profile.exerciseId in it.exercises
    }
    private val wireId = tempoChange?.replaces ?: profile.id.substringBefore('+')
    // A rest in the middle of a set is left out of the clock the counters see; see [RestCompressor].
    private val rest = if (DetectorCompatibility.restCompressed(profile))
        RestCompressor(motionAware = DetectorCompatibility.motionAwareRest(profile)) else null
    val allowsLongMidSetPause: Boolean = DetectorCompatibility.allowsLongMidSetPause(profile)
    private fun real(shiftedNs: Long) = rest?.toReal(shiftedNs) ?: shiftedNs
    private fun ProfiledMotionRepEvent.inRealTime() = if (rest == null) this else copy(
        startTimestampNs = real(startTimestampNs), turnaroundTimestampNs = real(turnaroundTimestampNs),
        endTimestampNs = real(endTimestampNs),
    )
    private val trackReturnTilt = wireId == DetectorCompatibility.latReturnTilt.id && profile.exerciseId in DetectorCompatibility.latReturnTilt.exercises
    private val guardedId = if (trackReturnTilt) DetectorCompatibility.latReturnTilt.replaces else wireId
    private val gripGuard = DetectorCompatibility.gripGuards.firstOrNull {
        it.id == guardedId && profile.exerciseId in it.exercises
    }
    private val splitRaiseReturn = wireId == SPLIT_RAISE_RETURN && profile.exerciseId == "dumbbell_lateral_raise"
    private val boundedPushdown = wireId == "flexion-extension-pose-v11" && profile.exerciseId == "cable_pushdown"
    private val algorithmId = gripGuard?.replaces ?: when {
        splitRaiseReturn -> STABLE_DUMBBELL_RAISE
        boundedPushdown -> "flexion-extension-pose-v9"
        else -> wireId
    }
    // Saved snapshots select the behavior that existed at that revision, including the v4 row guard.
    private val cycleVersion = if (profile.family == MotionFamily.CYCLE_AXIS_RETURN && profile.family.supportsAlgorithm(algorithmId))
        algorithmId.substringAfterLast('v').toInt() else 0
    private val slowBenchReturn = algorithmId == SLOW_BENCH_RETURN && profile.exerciseId in SLOW_BENCHES
    private val verifyInclineDescent = algorithmId == "translation-press-return-family-v9" ||
        slowBenchReturn && profile.exerciseId == "incline_bench"
    private val restedBench = algorithmId == "translation-press-return-family-v11" ||
        slowBenchReturn && profile.exerciseId in RESTED_BENCHES
    private val legacyLobes = algorithmId == profile.family.legacyAlgorithmId
    // Machine benches (handles start at the chest) choose their press detector and cue on their own path.
    private val machineBench = MachineBenchPressPath.forProfile(profile, algorithmId)
    private val barbellTopStartBench = profile.family == MotionFamily.TRANSLATION_PRESS_RETURN &&
        algorithmId in setOf("translation-press-return-family-v7", "translation-press-return-family-v8",
            "translation-press-return-family-v9", "translation-press-return-family-v10", "translation-press-return-family-v11",
            SLOW_BENCH_RETURN) && profile.exerciseId in BARBELL_TOP_START_BENCHES
    private val press = if (!legacyLobes &&
        profile.family in setOf(MotionFamily.PRESS_RETURN, MotionFamily.TRANSLATION_PRESS_RETURN) &&
        measurementRecipe == MeasurementRecipe.CHEST_PRESS
    ) machineBench?.pressDetector() ?: AdaptivePressDetector(
        bench = profile.family == MotionFamily.TRANSLATION_PRESS_RETURN,
        gravityMode = when {
            barbellTopStartBench -> AdaptivePressDetector.GravityMode.NONE
            algorithmId in setOf("translation-press-return-family-v4", "translation-press-return-family-v5",
                "translation-press-return-family-v6", "translation-press-return-family-v7", "translation-press-return-family-v11",
                SLOW_BENCH_RETURN) && profile.exerciseId in PREPARED_BENCH_PRESSES ->
                AdaptivePressDetector.GravityMode.PREPARED
            algorithmId in setOf("press-return-family-v5", "press-return-family-v6", "press-return-family-v7", "press-return-family-v8", "press-return-family-v10") &&
                profile.exerciseId in MACHINE_CHEST_PRESSES ->
                AdaptivePressDetector.GravityMode.PREPARED
            else -> AdaptivePressDetector.GravityMode.NONE
        },
        streamGravity = barbellTopStartBench,
        heldDescent = algorithmId == "translation-press-return-family-v10" ||
            restedBench && profile.exerciseId == "flat_bench",
        bridgeRests = restedBench,
        recoverSlowReturn = slowBenchReturn,
        allowSoftLowering = barbellTopStartBench && (algorithmId == "translation-press-return-family-v8" || verifyInclineDescent),
        verifyFirstDescent = barbellTopStartBench && verifyInclineDescent,
        openingDirection = if (barbellTopStartBench) AdaptivePressDetector.OpeningDirection.DOWN
            else AdaptivePressDetector.OpeningDirection.ANY,
        openingPushX = if (algorithmId == "press-return-family-v10") handwardX else 0,
    ) else null
    val rackSettled: Boolean get() = plank?.settled == true || press?.rackSettled == true
    // Note #43: machine chest presses release a rep while the handles are still braking; from press v8 the cue waits
    // for the stop. Machine benches take their cue from their own path.
    private val machineBenchStopCue = if (press != null && algorithmId != "press-return-family-v8") machineBench?.stopCue() else null
    // Seated chest presses wait a share of the set's tempo instead; their counting is still press v8.
    private val seatedChestTempoCue = if (press != null && algorithmId in setOf("press-return-family-v8", "press-return-family-v10") && profile.isSeatedChestPress)
        RepTempoCue(0.15, firstDelayMs = 300L, maxDelayMs = 500L) else null
    private val pressStopCue = if (press != null && algorithmId == "press-return-family-v8" && seatedChestTempoCue == null)
        PressReturnStopCue() else machineBenchStopCue
    private val tempoCue = if (press != null && pressStopCue == null) seatedChestTempoCue ?: machineBench?.tempoCue() else null
    private val recordedSetCue = RecordedSetCues.forExercise(profile.exerciseId)

    private val lyingExtensionReturn = algorithmId == "flexion-extension-pose-v10" && profile.exerciseId == "ez_lying_extension"
    private val tatePressPose = algorithmId == TATE_PRESS_POSE && profile.exerciseId == "tate_press"
    private val shallowExtensionPose = profile.exerciseId in OVERHEAD_EXTENSIONS || tatePressPose
    private val countedStartPose = algorithmId == "flexion-extension-pose-v9" || lyingExtensionReturn
    private val poseCounter = if (profile.family == MotionFamily.FLEXION_EXTENSION)
        ReturnToPoseRepDetector(
            profile.minimumRepMs,
            maximumRepMs = if (boundedPushdown) profile.maximumRepMs * 2 else Long.MAX_VALUE,
            pronationInvariant = profile.exerciseId in PRONATION_INVARIANT_POSES,
            recoverBottom = countedStartPose || tatePressPose || algorithmId == "flexion-extension-pose-v8",
            // The ninth rep on 2026-12-28 returned to about 22° before the next swing.
            returnTilt = if (lyingExtensionReturn) 23 * PI / 180 else PI / 9,
            countShortReturns = algorithmId in setOf("flexion-extension-pose-v6", "flexion-extension-pose-v8", "flexion-extension-pose-v9") &&
                profile.exerciseId in SHORT_RETURN_EXTENSIONS,
            relativeRopeCurl = algorithmId in setOf("flexion-extension-pose-v7", "flexion-extension-pose-v8", "flexion-extension-pose-v9") &&
                profile.exerciseId == "rope_hammer_curl",
            allowShallowRopeCurl = algorithmId == "flexion-extension-pose-v6" && profile.exerciseId == "rope_hammer_curl",
            // Overhead, the wrist tilts less per rep: full reps of 56-59 degrees went uncounted, and the first of a set
            // only 45 (2026-12-26: 10 counted as 8 and 3).
            departureTilt = if (shallowExtensionPose) 2 * PI / 9 else PI / 3,
        ) else null
    private val thrusterCounter = if (profile.family == MotionFamily.VERTICAL_PRESS_RETURN &&
        profile.exerciseId == "thruster" && algorithmId == ThrusterReturnDetector.ID) ThrusterReturnDetector(profile) else null
    private val verticalCounter = if (profile.family == MotionFamily.VERTICAL_PRESS_RETURN && thrusterCounter == null)
        VerticalPressRepDetector(profile) else null
    // Recorded shoulder presses, whose wrist turns in every rep: see [setEndCandidateNs].
    private val turningPress = verticalCounter != null &&
        (profile.exerciseId in SHOULDER_PRESSES || profile.exerciseId == "machine_shoulder_press_plate")
    private val translationCounter = if (press == null && profile.family == MotionFamily.TRANSLATION_PRESS_RETURN)
        TranslationPressRepDetector(profile, rotateGravityByGyro = profile.exerciseId in GYRO_GRAVITY_PUSHDOWNS) else null
    private val rackPullHeightReturn = profile.exerciseId == "rack_pull" && algorithmId == RACK_PULL_HEIGHT_RETURN
    private val hingeCounter = if (profile.family == MotionFamily.CYCLE_AXIS_RETURN &&
        (profile.exerciseId in HINGE_DISPLACEMENT || rackPullHeightReturn))
        HingeDisplacementRepDetector() else null
    private val gobletCounter = if (cycleVersion >= 6 && profile.exerciseId == "goblet_squat" ||
        cycleVersion >= 13 && profile.exerciseId in TORSO_LOADED_SQUATS) GobletSquatReturnDetector(profile,
        settleOnSpin = cycleVersion >= 13, chainRejectedReturn = cycleVersion >= 13,
        recoverObservedBoundaries = cycleVersion >= 16) else null
    // Other pull-up grips have different within-stroke reversals. Frozen v1 keeps its peak detector; newer versions use hangReturn.
    private val chinCounter = if (profile.family == MotionFamily.CYCLE_AXIS_RETURN && !legacyLobes && !usesUnifiedHangReturn(profile) &&
        profile.exerciseId in setOf("chin_up", "assisted_chin_up")) ChinUpReturnDetector(profile, learnPreparedHang = cycleVersion >= 12) else null
    private val preparedMachineDip = algorithmId in setOf("press-return-family-v6", "press-return-family-v7", "press-return-family-v8", "press-return-family-v9") &&
        profile.exerciseId == "machine_dip"
    // v6 kept the dip's excursion counter paused through every unconfirmed wrist turn for the whole set. When the
    // prepared hold was not the working pose (e.g. ready while standing, then gripping the handles), no return to it
    // ever closes and the set loses most of its reps. v7 hands the set back after one maximum rep without a return.
    private val releaseUnconfirmedDip = algorithmId in setOf("press-return-family-v7", "press-return-family-v8") && profile.exerciseId == "machine_dip"
    private val preparedPullOrRaise = cycleVersion >= 14 && profile.exerciseId in PREPARED_PULL_AND_RAISE_RETURNS
    private val preparedWristReturn = preparedMachineDip || preparedPullOrRaise ||
        (cycleVersion >= 8 && profile.exerciseId in TRUNK_RETURNS) || (cycleVersion >= 9 && profile.exerciseId in FIXED_HAND_PRESS_RETURNS) ||
        (cycleVersion >= 18 && profile.exerciseId == "incline_push_up")
    private val requireCompletedWristReturn = preparedMachineDip || preparedPullOrRaise || cycleVersion >= 11 && profile.exerciseId in setOf(
        "pallof_press", "cable_crunch", "cable_seated_crunch", "cable_standing_crunch", "ab_wheel_rollout",
    )
    private val keepWristFallback = preparedMachineDip && algorithmId == "press-return-family-v9" ||
        preparedPullOrRaise && cycleVersion >= 17
    private var lastWristReturn: ProfiledMotionRepEvent? = null
    private var lastWristEmissionNs = 0L
    private var wristPeriodNs = 0L
    private val wristFallbackEvents = ArrayDeque<Pair<ProfiledMotionRepEvent, Long>>()
    private var fallbackPausedForRotation = false
    private var hasWristPreparation = false
    private var fallbackCommitted = false
    // A pull-up that starts from a still hang hands the set to the bar path. On a real Watch8 set (2026-11-03, 10 saved)
    // the hang-to-hang strokes retraced only to 0.17-0.20 of a leg, so the bar path merged reps (1 of 10 primed at the
    // hang). The unanchored cycle counter counts that set 10/10. From v15 the cycle counter keeps running unprimed in
    // the shadow until the bar path counts; if the bar path first refuses a nearly retraced stroke that stopped at the
    // hang, the set goes to the cycle counter with the reps it already found. Clean retraced strokes keep the bar path.
    // The neutral grip counts quiet-gyro strokes on its tilt path, where a refused gyro stroke is no such evidence.
    private val shadowBarPullUp = cycleVersion >= 15 && profile.exerciseId in BAR_PULL_UPS && profile.exerciseId != "neutral_grip_pull_up"
    private var barCounted = false
    private var pullUpHandedBack = false
    private val shadowEvents = ArrayDeque<Pair<ProfiledMotionRepEvent, Long>>() // event, cue time
    private val plank = if (usesPlankReturn(profile)) PushUpReturn(
        recover = cycleVersion >= 23,
        quickStart = usesQuickPushUp(profile),
        rejectImpactReturn = algorithmId == IMPACT_GUARDED_PUSH_UP || algorithmId == REFRESH_PUSH_UP_REFERENCE,
        refreshOpening = algorithmId == REFRESH_PUSH_UP_REFERENCE,
    ) else null
    /** Earlier strokes confirmed by this sample. Consume with the current return, once. */
    val recoveredPushUps: List<ProfiledMotionRepEvent> get() = plank?.recovered.orEmpty().map { it.inRealTime() }
    private val swingReturn = usesSwingReturn(profile)
    private val hangReturn = if (usesHangReturn(profile)) PullUpHangReturn(
        unified = usesUnifiedHangReturn(profile),
        recoverInitialHang = algorithmId == RECOVER_INITIAL_HANG || swingReturn,
        distinguishSwing = swingReturn,
        recoverPreparedHang = algorithmId == RECOVER_PREPARED_HANG,
    ) else null
    private val barCounter = if (plank != null || hangReturn != null) null else if (preparedWristReturn) BarGripReturnDetector(
            profile, requireDeparture = true,
            countThroughCenter = cycleVersion >= 10 && profile.exerciseId == "russian_twist",
            requireCompletedReturn = requireCompletedWristReturn,
        )
        else if (cycleVersion >= 3 && profile.exerciseId in BAR_PULL_UPS)
        BarGripReturnDetector(profile, useNeutralTilt = cycleVersion >= 5 && profile.exerciseId == "neutral_grip_pull_up",
            recoverTiltPhase = cycleVersion >= 7, learnPreparedHang = cycleVersion >= 12, reportMissedReturn = shadowBarPullUp) else null
    private val recenterDumbbellRow = algorithmId == RECENTER_DUMBBELL_ROW && profile.exerciseId in RECENTERED_DUMBBELL_ROWS
    private val rowReturnStopCounter = if (profile.family == MotionFamily.CYCLE_AXIS_RETURN &&
        hingeCounter == null &&
        profile.exerciseId in ROW_RETURN_STOP_EXERCISES
    ) RowReturnStopDetector(
        dynOnly = recenterDumbbellRow || profile.exerciseId in DYN_ONLY_ROWS,
        recenterVelocity = recenterDumbbellRow,
        requireMeasuredStroke = cycleVersion >= 4 &&
            (profile.exerciseId == "seated_row" || profile.exerciseId == "cable_seated_row" ||
                cycleVersion >= 21 && profile.exerciseId in GUARDED_CABLE_ROWS),
        watchForMissedReturns = cycleVersion == 27 || algorithmId == UNEVEN_ROW_TEMPO,
        holdTurnedReturn = cycleVersion == 27 || algorithmId == UNEVEN_ROW_TEMPO,
        unevenTempo = algorithmId == UNEVEN_ROW_TEMPO,
    ) else null
    private val cycleCountOnReturn = profile.family == MotionFamily.CYCLE_AXIS_RETURN &&
        hingeCounter == null && rowReturnStopCounter == null && (
        measurementRecipe in setOf(MeasurementRecipe.LATERAL_RAISE, MeasurementRecipe.ROW) ||
            profile.exerciseId in SEATED_ROWS || profile.exerciseId in RETURN_COUNTED
    )
    private val dumbbellExtension = if (algorithmId == DUMBBELL_EXTENSION_RETURN &&
        profile.exerciseId == "dumbbell_triceps_extension"
    ) DumbbellExtensionReturn(handwardX, displayUpY, forearmSideKnown) else null
    private val cycleCounter = if (profile.family == MotionFamily.CYCLE_AXIS_RETURN && dumbbellExtension == null &&
        plank == null && hangReturn == null && hingeCounter == null && rowReturnStopCounter == null && chinCounter == null && gobletCounter == null
    ) CycleAxisRepDetector(
        countOnReturn = cycleCountOnReturn,
        phaseKernel = false,
        dynOnly = profile.exerciseId in DYN_ONLY_ROWS,
        requireOpeningRotation = measurementRecipe == MeasurementRecipe.LATERAL_RAISE,
        validateOpeningLift = cycleVersion in setOf(19, 26, 30, 32, 41),
        validateResumedRaise = cycleVersion in setOf(26, 30, 32, 41),
        validateLatePeak = cycleVersion in setOf(30, 32, 33, 40, 41),
        recoverTurnedGrip = cycleVersion in setOf(32, 41),
        confirmOpeningReversal = algorithmId == EXTENSION_OPENING_REVERSAL,
        stableAxisSign = algorithmId in setOf(STABLE_CABLE_RAISE, STABLE_DUMBBELL_RAISE),
        rejectSplitReturn = splitRaiseReturn,
        slowReturns = tempoChange != null,
        handwardX = handwardX,
        displayUpY = displayUpY,
    ).also { if (gripGuard != null) it.guardOpening() } else null
    private val arcCounter = if (profile.family == MotionFamily.ARC_RETURN) ForearmRotationRepDetector(profile, compressRest = false) else null
    private val excursionCounter = if (press == null && !legacyLobes &&
        (algorithmId == profile.family.sharedAlgorithmId ||
            profile.family == MotionFamily.PRESS_RETURN && algorithmId in setOf("press-return-family-v4", "press-return-family-v5", "press-return-family-v6", "press-return-family-v7", "press-return-family-v9") ||
            profile.family == MotionFamily.PULL_RETURN && algorithmId in setOf("pull-return-family-v4", "pull-return-family-v6", "pull-return-family-v7", "pull-return-family-v8", "pull-return-family-v9", "pull-return-family-v10", "pull-return-family-v13") ||
            profile.family == MotionFamily.MULTI_AXIS_RETURN && algorithmId in setOf("multi-axis-return-family-v5", "multi-axis-return-family-v6", "multi-axis-return-family-v8")) &&
        profile.family in setOf(MotionFamily.PULL_RETURN, MotionFamily.MULTI_AXIS_RETURN, MotionFamily.PRESS_RETURN)
    ) ExcursionRepDetector(profile, handwardX,
        openingMotion = if (gripGuard != null || algorithmId == "multi-axis-return-family-v8") OpeningMotion() else null,
        // v5: a lifter-ended pulldown set counts the last return already past halfway (ENGINE_COMPLAINTS #3).
        countSetEndReturn = algorithmId in setOf("pull-return-family-v5", "pull-return-family-v6", "pull-return-family-v7", "pull-return-family-v8", "pull-return-family-v9", "pull-return-family-v10", "pull-return-family-v13") && profile.family == MotionFamily.PULL_RETURN,
        stabilizeReverseFlyStart = algorithmId in setOf("multi-axis-return-family-v5", "multi-axis-return-family-v6") ||
            algorithmId == "multi-axis-return-family-v8" && profile.exerciseId in SETTLED_FLY_STARTS,
        unevenTempo = tempoChange != null || algorithmId == "pull-return-family-v13",
        countDistinctCycles = algorithmId in setOf("multi-axis-return-family-v6", "multi-axis-return-family-v8"),
        requireActiveSetEndReturn = algorithmId in setOf("pull-return-family-v6", "pull-return-family-v7", "pull-return-family-v8", "pull-return-family-v10"),
        // v7: an end-of-set motion that does not finish back in the set's top-of-rep pose is not counted (2026-12-21).
        requireReturnPose = algorithmId in setOf("pull-return-family-v7", "pull-return-family-v8", "pull-return-family-v10"),
        requireFullPull = algorithmId == "pull-return-family-v10",
        trackReturnTilt = trackReturnTilt,
        rejectOpeningTwitch = algorithmId in setOf("pull-return-family-v8", "pull-return-family-v9", "pull-return-family-v10", "pull-return-family-v13"),
        revoteOpening = algorithmId == "pull-return-family-v13",
    ) else null
    private val cueScheduler = UnifiedCueScheduler(
        family = profile.family,
        returnScale = RepCueDelay.returnScale(profile.exerciseId),
        suppressReturnDelay = rowReturnStopCounter != null,
        seed = cueSeed,
    )

    /** Return timing this set measured, for [cueSeed] of the next set of this exercise; null before any measurement. */
    val cueTiming: CueTiming? get() = cueScheduler.timing()

    private var lastTimestampNs = 0L
    private var motionSampleNs = 0L
    private var accelerationBaseline = Double.NaN
    private var accelerationDeviation = 0.0
    private var gravityInitialized = false
    private val gravity = DoubleArray(3)
    private var lockedAxis = -1
    private var direction = 0
    private var lobeStartNs = 0L
    private var lobeDisplacement = 0.0
    private var lobePeakRate = 0.0
    private var lobeMainEnergy = 0.0
    private var lobeSecondaryEnergy = 0.0
    private var pendingStartNs = 0L
    private var pendingTurnaroundNs = 0L
    private var pendingPeakRate = 0.0
    private var pendingDisplacement = 0.0
    private var pendingSpread = 0.0
    private var pendingDirection = 0
    private var lastCommittedEndNs = Long.MIN_VALUE
    private var refractoryUntilNs = 0L

    // Which signed lobe is the "out" half (the press) on the locked axis, learned from the first meaningful lobe of the set
    // and kept across lobe resets. Used only to recognise a cut-off opening press.
    private var outSign = 0
    private var outAxis = -1
    private var rejectedOutStartNs = 0L
    private var rejectedOutEndNs = 0L
    private var rejectedOutPeak = 0.0
    private var rejectedOutDisplacement = 0.0
    private var rejectedOutSpread = 0.0

    // Pose counting previously allowed long top holds without a maximum duration.
    // Bound set-end grace at 12s, preserving slow returns; this policy still needs Watch8 validation.
    val maximumCycleNs: Long get() = if (plank != null) PushUpReturn.MAX_CYCLE_NS else if (hangReturn != null && usesUnifiedHangReturn(profile)) PullUpHangReturn.UNIFIED_MAX_CYCLE_NS else if (preparedWristReturn) profile.maximumRepMs * 1_000_000L else thrusterCounter?.maximumCycleNs ?: gobletCounter?.maximumCycleNs ?: translationCounter?.maximumCycleNs ?: verticalCounter?.maximumCycleNs ?: hingeCounter?.maximumCycleNs ?: rowReturnStopCounter?.maximumCycleNs ?: cycleCounter?.maximumCycleNs ?: if (poseCounter != null) poseCandidateBoundNs() else profile.maximumRepMs * 1_000_000L

    // flexion-extension v5, overhead extensions only: an open departure holds the set open for 2.5 of this set's own
    // reps (3-12 s) instead of always 12 s. Lowering the bar after the last rep is such a departure, so with the 12 s
    // bound and the small motion of holding a cable overhead the set waited 10-19 s (2026-12-02 sets) to end.
    private val boundOverheadCandidate = algorithmId in setOf("flexion-extension-pose-v5", "flexion-extension-pose-v8") &&
        profile.exerciseId in OVERHEAD_EXTENSIONS
    private val poseRepMs = ArrayDeque<Long>()
    private val poseRepPeakGyro = ArrayDeque<Double>()
    // Holding a cable overhead (or racking it) after the set keeps the wrist at a few tenths of rad/s, far below the
    // reps (2026-12-02: 0.4-1.0 rad/s after the set against 3+ rad/s peaks), which kept refreshing the motion clock.
    // Once two reps are seen, set-end motion has to reach 30% of this set's median rep peak.
    private fun motionScale(): Double {
        if (!boundOverheadCandidate && !relativeRaiseMotion || poseRepPeakGyro.size < 2) return 1.0
        val sorted = poseRepPeakGyro.sorted()
        val median = if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
        return (OVERHEAD_SET_END_MOTION_FRACTION * median / MOTION_GYRO_FLOOR).coerceIn(1.0, OVERHEAD_SET_END_MAX_MOTION_SCALE)
    }
    // cycle-axis v30: dumbbells hanging at the sides after the last raise sway at 0.25-0.4 rad/s against 2-3 rad/s in the reps,
    // and kept five of 46 recorded sets open for 11-27 s. The same share of the set's own speed applies.
    private val relativeRaiseMotion = cycleVersion in setOf(30, 32, 41)
    private var raisePeakGyro = 0.0
    private var raisePeakSinceNs = 0L
    private fun poseCandidateBoundNs(): Long {
        if (!boundOverheadCandidate || poseRepMs.size < 2) return 12_000_000_000L
        val sorted = poseRepMs.sorted()
        val median = if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
        return (median * 5 / 2 * 1_000_000L).coerceIn(3_000_000_000L, 12_000_000_000L)
    }

    /** Latest sample that looked like working motion, even when no complete rep was accepted. */
    private var motionNs: Long = 0L
    val lastMotionNs: Long get() = real(motionNs)

    /** Start of the departure the counters are still waiting on to return, if any. */
    val candidateStartNs: Long? get() = candidateStartShiftedNs?.let(::real)

    private val candidateStartShiftedNs: Long? get() = if (thrusterCounter != null) thrusterCounter.candidateStartNs else if (plank != null) plank.candidateStartNs else if (hangReturn != null) hangReturn.candidateStartNs else if (gobletCounter != null) gobletCounter.candidateStartNs else if (barCounter?.ownsSignal == true && !pullUpHandedBack && !fallbackCommitted) barCounter.candidateStartNs else if (chinCounter != null) chinCounter.candidateStartNs else arcCounter?.candidateStartNs ?: if (press != null || rowReturnStopCounter != null || cycleCounter != null || hingeCounter != null || excursionCounter != null) null else translationCounter?.candidateStartNs ?: verticalCounter?.candidateStartNs ?: poseCounter?.candidateStartNs ?: pendingStartNs.takeIf { it > 0L }
        ?: lobeStartNs.takeIf { it > 0L && lobeDisplacement >= profile.minimumLobeDisplacement }

    /** Latest sample in which the wrist really turned. */
    private var lastTurnNs = 0L

    /**
     * What [SetEndGate] may wait for. Curls and triceps after the target: hands that come to rest away from the starting pose
     * (bar racked, handle let go) looked like a rep still out and held the set open for up to 12 s. Inside 1,533 recorded reps
     * the wrist never rested longer than 1.9 s, so an open departure lets go once the wrist has not turned for
     * [FINISHED_STILL_NS], or [HELD_REP_STILL_NS] when it went as far as a rep (an extra one held at the top).
     * Shoulder presses: braking the last lowering read as a new press that never came back down and held the set for 8 s;
     * inside 807 recorded reps the wrist never rested longer than 0.6 s. Vertical movements without recorded sets (lunges,
     * other overhead presses) keep the full wait.
     * Before the target nothing changes.
     */
    fun setEndCandidateNs(nowNs: Long, targetReached: Boolean): Long? {
        thrusterCounter?.let { return it.setEndCandidateNs(targetReached)?.let(::real) }
        return candidateStartShiftedNs?.takeUnless {
            targetReached && (poseCounter != null || turningPress || plank != null) && lastTurnNs > 0L &&
                (rest?.toShifted(nowNs) ?: nowNs) - lastTurnNs >= if (poseCounter?.departed == false || plank != null) FINISHED_STILL_NS else HELD_REP_STILL_NS
        }?.let(::real)
    }

    /** Include weak motion observed on the original clock. The last jolt of a pose-based return counts only briefly. */
    fun setEndMotionNs(targetReached: Boolean): Long =
        maxOf(real(if (targetReached && poseCounter != null && lastTurnNs > 0L) minOf(motionNs, lastTurnNs + JOLT_NS) else motionNs),
            rest?.lastSlowMotionNs ?: 0L)

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        if (rest == null) return addShifted(sample)
        // Slow lunges can stay below the ordinary stillness threshold for most of the stroke.
        val stillAccel = if (verticalCounter?.slowLunge == true) .06 else RestCompressor.STILL_ACCEL
        val shifted = rest.map(sample, stillAccel) ?: return null
        val event = addShifted(shifted)
        if (event != null) rest.armed = true
        return event?.inRealTime()
    }

    private fun addShifted(sample: SensorSample): ProfiledMotionRepEvent? {
        thrusterCounter?.let {
            val event = it.add(sample)
            motionNs = it.lastMotionNs
            return event
        }
        if (press == null && !swingReturn) trackMotion(sample)
        plank?.let { return it.add(sample) }
        hangReturn?.let {
            val event = it.add(sample)
            if (swingReturn) motionNs = it.lastMotionNs
            return event
        }
        dumbbellExtension?.let { return it.add(sample) }
        gobletCounter?.let { return it.add(sample) } // Standing is already observed. No predictive cue delay.
        chinCounter?.let { return it.add(sample) } // Already at the observed return; no predictive cue delay.
        if (pullUpHandedBack) return shadowPullUp(sample)
        if (keepWristFallback && hasWristPreparation && !fallbackCommitted) return addPreparedWristSample(sample)
        if (wristFallbackEvents.isNotEmpty()) {
            cueScheduler.observe(sample)
            detectSample(sample)?.let { queueWristFallback(it, sample.timestampNs) }
            return releaseWristFallback(sample.timestampNs)
        }
        if (!preparedWristReturn || hasWristPreparation && !fallbackCommitted) barCounter?.let {
            it.observeSetup(sample)
            if (it.anchored) {
                val event = it.add(sample)
                if (it.ownsSignal && shadowBarPullUp && !barCounted) {
                    if (event != null) { barCounted = true; shadowEvents.clear(); return event }
                    if (it.missedReturn) pullUpHandedBack = true
                    return shadowPullUp(sample)
                }
                if (it.ownsSignal) return event // Observed return; no additional cue delay or peak flush.
                val unconfirmedSinceNs = it.departureNs
                if (releaseUnconfirmedDip && it.provisionalRotation && unconfirmedSinceNs != null &&
                    sample.timestampNs - unconfirmedSinceNs > profile.maximumRepMs * 1_000_000L) {
                    // No return to the prepared pose within a rep: the excursion counter (as in v5) owns the rest.
                    hasWristPreparation = false
                    fallbackPausedForRotation = false
                } else if (it.provisionalRotation && !preparedPullOrRaise) {
                    // Pulls and raises can also have an observable linear stroke during wrist adjustment;
                    // they keep their existing detector active until either path returns a complete event.
                    // Do not learn a translation cycle from the gravity change of an unconfirmed turn.
                    if (!fallbackPausedForRotation) {
                        cycleCounter?.beginCounting()
                        excursionCounter?.reset()
                    }
                    fallbackPausedForRotation = true
                    return null
                }
                fallbackPausedForRotation = false
            }
        }
        cueScheduler.observe(sample)
        pressStopCue?.observe(sample)
        val event = detectSample(sample) ?: return null
        pressStopCue?.takeIf { it !== machineBenchStopCue || press != null && machineBench?.cueAtStop(press) == true }
            ?.let { return event.copy(cueDelayMs = it.onRelease(sample.timestampNs)) }
        tempoCue?.let { return event.copy(cueDelayMs = it.onRelease(sample.timestampNs)) }
        if (boundOverheadCandidate) {
            poseRepMs.addLast(event.durationMs); while (poseRepMs.size > 5) poseRepMs.removeFirst()
            poseRepPeakGyro.addLast(event.peakMotionRate); while (poseRepPeakGyro.size > 5) poseRepPeakGyro.removeFirst()
        }
        // Reps held back over a turned grip arrive on consecutive samples: together they show one swing's speed, not several.
        if (relativeRaiseMotion && sample.timestampNs - raisePeakSinceNs >= 300_000_000L) {
            poseRepPeakGyro.addLast(raisePeakGyro); while (poseRepPeakGyro.size > 5) poseRepPeakGyro.removeFirst()
            raisePeakGyro = 0.0; raisePeakSinceNs = sample.timestampNs
        }
        if (preparedWristReturn) fallbackCommitted = true // Never hand off a partially counted set.
        // After the bookkeeping above: overhead extension set-end still needs every rep.
        val cueDelayMs = recordedSetCue?.onRelease(sample.timestampNs) ?: cueScheduler.schedule(event, sample.timestampNs)
        // A short return is reported after its stop: the cue is already due.
        return event.copy(cueDelayMs = if (poseCounter?.lastReturnWasShort == true) 0L else cueDelayMs)
    }

    private fun addPreparedWristSample(sample: SensorSample): ProfiledMotionRepEvent? {
        val wrist = requireNotNull(barCounter)
        val now = sample.timestampNs
        wrist.observeSetup(sample)
        val rotation = if (wrist.anchored) wrist.add(sample) else null
        cueScheduler.observe(sample)
        val departure = if (preparedMachineDip) wrist.departureNs else null
        if (rotation == null && departure != null && now - departure > maximumCycleNs) {
            // The initial rotation never returned to the prepared pose. Keep completed working strokes
            // found after it, and drop excursion state learned while moving onto the handles.
            fallbackCommitted = true
            excursionCounter?.reset()
            if (wristFallbackEvents.isNotEmpty()) {
                detectSample(sample)
                return releaseWristFallback(now)
            }
            return detectSample(sample)?.let { it.copy(cueDelayMs = cueScheduler.schedule(it, now)) }
        }
        val fallback = detectSample(sample)

        if (rotation != null) {
            // The first wrist trace excludes the quiet ends of the stroke, so it cannot set cadence.
            wristPeriodNs = if (lastWristReturn != null)
                (now - lastWristEmissionNs).coerceIn(profile.minimumRepMs * 1_000_000L, maximumCycleNs)
            else maximumCycleNs
            lastWristReturn = rotation
            lastWristEmissionNs = now
            wristFallbackEvents.clear()
            return rotation
        }

        val last = lastWristReturn
        // A cycle-axis peak is reported slightly after the physical return and has no separate turnaround.
        // Compare the middle of its measured cycle (or the observed turn) to the already accepted return.
        if (fallback != null) {
            val turn = if (fallback.turnaroundTimestampNs < fallback.endTimestampNs) fallback.turnaroundTimestampNs
                else fallback.startTimestampNs + (fallback.endTimestampNs - fallback.startTimestampNs) / 2
            if ((last == null || turn > last.endTimestampNs) &&
                (departure == null || fallback.startTimestampNs > departure)
            ) queueWristFallback(fallback, now)
        }
        if (wristFallbackEvents.isEmpty()) return null
        // Wrist confirmation can arrive after its backdated end, on the cadence boundary itself.
        if (last != null && now - lastWristEmissionNs <= wristPeriodNs) return null
        if (departure != null) return null

        fallbackCommitted = true
        return releaseWristFallback(now)
    }

    private fun queueWristFallback(event: ProfiledMotionRepEvent, now: Long) {
        val cueNs = now + cueScheduler.schedule(event, now) * 1_000_000L
        wristFallbackEvents.addLast(event to cueNs)
    }

    private fun releaseWristFallback(now: Long): ProfiledMotionRepEvent? {
        val (event, cueNs) = wristFallbackEvents.removeFirstOrNull() ?: return null
        return event.copy(cueDelayMs = ((cueNs - now) / 1_000_000L).coerceAtLeast(0L))
    }

    private fun shadowPullUp(sample: SensorSample): ProfiledMotionRepEvent? {
        cueScheduler.observe(sample)
        val now = sample.timestampNs
        detectSample(sample)?.let { shadowEvents.addLast(it to now + cueScheduler.schedule(it, now) * 1_000_000L) }
        if (!pullUpHandedBack) return null
        // Reps found before the hand-back go out one per sample; their cue keeps what is left of its delay.
        val (event, cueNs) = shadowEvents.removeFirstOrNull() ?: return null
        return event.copy(cueDelayMs = ((cueNs - now) / 1_000_000L).coerceAtLeast(0L))
    }

    private fun detectSample(sample: SensorSample): ProfiledMotionRepEvent? {
        press?.let { val event = it.add(sample); motionNs = it.lastMotionNs; return event }
        arcCounter?.let { return it.add(sample)?.asProfiledEvent() }
        translationCounter?.let { return it.add(sample) }
        verticalCounter?.let { return it.add(sample) }
        hingeCounter?.let { return it.add(sample) }
        rowReturnStopCounter?.let { return it.add(sample) }
        cycleCounter?.let { return it.add(sample) }
        poseCounter?.let { return it.add(sample) }
        excursionCounter?.let { return it.add(sample) }
        if (sample.sensorAccuracy == 0) { resetAll(); lastTimestampNs = 0L; return null }
        val timestampNs = sample.timestampNs
        if (lastTimestampNs > 0L && timestampNs <= lastTimestampNs) return null
        val dtMs = if (lastTimestampNs > 0L) {
            ((timestampNs - lastTimestampNs) / 1_000_000L).coerceAtLeast(0L)
        } else {
            0L
        }
        lastTimestampNs = timestampNs
        if (dtMs > MAX_SAMPLE_GAP_MS) resetAll()

        val vector = featureVector(sample)
        val candidateAxis = vector.indices.maxByOrNull { abs(vector[it]) } ?: return null
        if (lockedAxis < 0 && abs(vector[candidateAxis]) >= profile.minimumFeatureRate) {
            lockedAxis = candidateAxis
        }
        if (lockedAxis < 0) return null

        val projected = vector[lockedAxis]
        val magnitude = abs(projected)
        if (timestampNs < refractoryUntilNs) return null

        if (magnitude < profile.minimumFeatureRate) {
            return if (direction != 0) closeLobe(timestampNs) else null
        }

        val nextDirection = if (projected >= 0.0) 1 else -1
        if (direction == 0) {
            startLobe(timestampNs, nextDirection, magnitude)
            return null
        }

        if (nextDirection != direction) {
            val completed = closeLobe(timestampNs)
            if (lockedAxis < 0) lockedAxis = candidateAxis
            startLobe(timestampNs, nextDirection, magnitude)
            return completed
        }

        if (dtMs in 1..MAX_SAMPLE_GAP_MS) {
            lobeDisplacement += magnitude * dtMs / 1_000.0
            lobeMainEnergy += magnitude * dtMs / 1_000.0
            lobeSecondaryEnergy += secondaryMagnitude(vector) * dtMs / 1_000.0
        }
        lobePeakRate = max(lobePeakRate, magnitude)
        return null
    }

    fun finish(): ProfiledMotionRepEvent? = finishShifted()?.inRealTime()

    private fun finishShifted(): ProfiledMotionRepEvent? {
        dumbbellExtension?.let { return it.finish() }
        if (plank != null || hangReturn != null || thrusterCounter != null) return null
        arcCounter?.let { return it.finish()?.asProfiledEvent() }
        excursionCounter?.let { return it.finishOpenReturn() } // null unless a v5 pulldown return was cut off
        press?.let { return it.finish() }
        if (translationCounter != null || verticalCounter != null || rowReturnStopCounter != null || cycleCounter != null || hingeCounter != null || chinCounter != null || gobletCounter != null || excursionCounter != null) return null
        if (poseCounter != null) return null // A partial return never becomes a rep when the set ends.
        if (!legacyLobes) { resetAll(); return null } // Only observed quiet/reversal closes a new-engine lobe.
        if (direction == 0 || lastTimestampNs == 0L) return null
        val result = closeLobe(lastTimestampNs)
        resetActiveLobe()
        return result
    }

    /**
     * Ends the stationary preparation window without throwing away the gravity
     * estimate learned from the user's real starting pose.
     */
    /** Offline end of stream: every rep still undelivered (the cycle engine confirms reps with a delay). */
    fun finishAll(): List<ProfiledMotionRepEvent> = finishAllShifted().map { it.inRealTime() }

    private fun finishAllShifted(): List<ProfiledMotionRepEvent> {
        if (pullUpHandedBack) {
            val completed = shadowEvents.map { it.first.copy(cueDelayMs = 0L) }
            shadowEvents.clear()
            return completed + cycleCounter?.finishAll().orEmpty()
        }
        if (barCounter?.ownsSignal == true && !fallbackCommitted) return emptyList()
        val queued = if (fallbackCommitted) wristFallbackEvents.map { it.first.copy(cueDelayMs = 0L) } else emptyList()
        wristFallbackEvents.clear()
        // On the rack pull the offline settle could turn wrist release and integrator drift into an extra rep.
        if (rackPullHeightReturn) return queued
        return queued + (translationCounter?.finishAll() ?: hingeCounter?.finishAll() ?: rowReturnStopCounter?.finishAll()
            ?: cycleCounter?.finishAll() ?: listOfNotNull(finishShifted()))
    }

    fun beginCounting() {
        dumbbellExtension?.reset()
        press?.reset()
        pressStopCue?.reset()
        tempoCue?.reset()
        recordedSetCue?.reset()
        poseRepMs.clear(); poseRepPeakGyro.clear(); raisePeakGyro = 0.0; raisePeakSinceNs = 0L; lastTurnNs = 0L
        arcCounter?.beginCounting()
        translationCounter?.beginCounting()
        thrusterCounter?.reset()
        verticalCounter?.beginCounting()
        hingeCounter?.beginCounting()
        plank?.reset()
        hangReturn?.reset()
        gobletCounter?.reset()
        chinCounter?.beginCounting()
        barCounter?.reset()
        hasWristPreparation = false; fallbackCommitted = false; fallbackPausedForRotation = false
        lastWristReturn = null; lastWristEmissionNs = 0L; wristPeriodNs = 0L; wristFallbackEvents.clear()
        barCounted = false; pullUpHandedBack = false; shadowEvents.clear()
        rowReturnStopCounter?.beginCounting()
        cycleCounter?.beginCounting()
        poseCounter?.reset()
        excursionCounter?.beginCounting()
        resetActiveLobe()
        pendingStartNs = 0L
        pendingTurnaroundNs = 0L
        pendingPeakRate = 0.0
        pendingDisplacement = 0.0
        pendingSpread = 0.0
        pendingDirection = 0
        lastCommittedEndNs = Long.MIN_VALUE
        refractoryUntilNs = 0L
        lockedAxis = -1
        lastTimestampNs = 0L
        motionNs = 0L
        rest?.reset()
        forgetPhase()
    }

    /** Restore the same prepared hang without counting preparation as movement. */
    fun primeHang(reference: HangReference) {
        if (swingReturn) hangReturn?.prime(reference)
    }

    /**
     * Primes the underlying rep detector with stable preparation samples without updating
     * motion-idle tracking or emitting repetitions.
     */
    fun prime(samples: Iterable<SensorSample>) {
        thrusterCounter?.let { it.prime(samples); return }
        plank?.let { it.prime(samples); return }
        hangReturn?.let { it.prime(samples); return }
        val iterator = samples.iterator()
        if (!iterator.hasNext()) return
        when {
            press != null -> { press.prime(samples); return }
            arcCounter != null -> return
            translationCounter != null -> {
                while (iterator.hasNext()) translationCounter.add(iterator.next())
                translationCounter.beginCounting()
            }
            verticalCounter != null -> {
                while (iterator.hasNext()) verticalCounter.add(iterator.next())
                verticalCounter.beginCounting()
            }
            hingeCounter != null -> hingeCounter.prime(samples)
            gobletCounter != null -> gobletCounter.prime(samples)
            chinCounter != null -> chinCounter.prime(samples)
            barCounter != null -> {
                for (s in samples) barCounter.observeSetup(s, preparing = true)
                hasWristPreparation = preparedWristReturn
                // v15 pull-ups: the shadow/fallback cycle counter stays unprimed, as on the real sets it counts right.
                // A swaying hang in its 20 s window added half-cycle peaks (2026-11-03: 10 -> 13 reps).
                if (preparedWristReturn || !barCounter.anchored && !shadowBarPullUp) cycleCounter?.prime(samples)
                if (preparedPullOrRaise) rowReturnStopCounter?.prime(samples)
                if (preparedMachineDip) excursionCounter?.prime(samples)
            }
            rowReturnStopCounter != null -> rowReturnStopCounter.prime(samples)
            cycleCounter != null -> cycleCounter.prime(samples)
            // Overhead extensions and counted-start profiles learn the working pose from the first counted samples after the buzz.
            poseCounter != null -> {
                if (shallowExtensionPose || countedStartPose) return
                while (iterator.hasNext()) poseCounter.add(iterator.next())
            }
            excursionCounter != null -> excursionCounter.prime(samples)
            else -> while (iterator.hasNext()) {
                val sample = iterator.next()
                if (sample.sensorAccuracy == 0) {
                    resetAll()
                    lastTimestampNs = 0L
                } else {
                    featureVector(sample)
                }
            }
        }
    }

    private fun ForearmRotationRepEvent.asProfiledEvent() = ProfiledMotionRepEvent(
        startTimestampNs = startTimestampNs,
        turnaroundTimestampNs = turnaroundTimestampNs,
        endTimestampNs = endTimestampNs,
        durationMs = durationMs,
        peakMotionRate = peakAngularVelocity,
        motionDisplacement = angularDisplacement,
        trajectorySpread = 0.0,
        confidence = confidence,
    )

    private fun trackMotion(sample: SensorSample) {
        if (sample.sensorAccuracy == 0) return
        val gyro = sample.gyroMagnitude
        val acceleration = sample.accelerationMagnitude
        if (gyro.isFinite() && gyro >= MOTION_GYRO_FLOOR) lastTurnNs = sample.timestampNs
        if (relativeRaiseMotion && gyro.isFinite()) raisePeakGyro = max(raisePeakGyro, gyro)
        // The accelerometer magnitude of a motionless Watch8 sits 0.07-0.21 m/s^2 off 9.80665 and varies between sessions
        // (recorded captures). Measured against that fixed value a still wrist read as moving a third of the time and the
        // set never ended, so movement is a deviation from a slow baseline, smoothed against single noisy samples.
        val t = sample.timestampNs
        var accelerationMoving = false
        if (acceleration.isFinite()) {
            val dtS = if (motionSampleNs > 0L && t > motionSampleNs) ((t - motionSampleNs) / 1e9).coerceAtMost(0.5) else 0.0
            if (accelerationBaseline.isNaN()) accelerationBaseline = acceleration
            else accelerationBaseline += (acceleration - accelerationBaseline) * (1.0 - exp(-dtS / MOTION_BASELINE_TAU_S))
            accelerationDeviation += (abs(acceleration - accelerationBaseline) - accelerationDeviation) *
                (1.0 - exp(-dtS / MOTION_SMOOTHING_TAU_S))
            accelerationMoving = accelerationDeviation >= MOTION_ACCELERATION_FLOOR * motionScale()
        }
        motionSampleNs = t
        val abandonedOverheadDeparture = boundOverheadCandidate && poseRepMs.size >= 2 &&
            poseCounter?.candidateStartNs?.let { t - it >= poseCandidateBoundNs() } == true
        if (!abandonedOverheadDeparture && (gyro.isFinite() && gyro >= MOTION_GYRO_FLOOR * motionScale() || accelerationMoving)) {
            motionNs = t
        }
    }

    private fun featureVector(sample: SensorSample): DoubleArray {
        val acceleration = doubleArrayOf(
            sample.accelerationX.toDouble(),
            sample.accelerationY.toDouble(),
            sample.accelerationZ.toDouble(),
        )
        if (!gravityInitialized) {
            acceleration.copyInto(gravity)
            gravityInitialized = true
            return doubleArrayOf(0.0, 0.0, 0.0)
        }
        for (index in acceleration.indices) {
            gravity[index] = gravity[index] * (1.0 - GRAVITY_FILTER_ALPHA) +
                acceleration[index] * GRAVITY_FILTER_ALPHA
        }
        val dynamic = DoubleArray(3) { index -> acceleration[index] - gravity[index] }
        val gyro = doubleArrayOf(
            sample.gyroscopeX.toDouble(),
            sample.gyroscopeY.toDouble(),
            sample.gyroscopeZ.toDouble(),
        )
        return when (profile.signal) {
            TrackingSignal.ROTATION_ENERGY -> gyro
            TrackingSignal.DYNAMIC_ACCELERATION -> dynamic
            TrackingSignal.COMBINED_MOTION -> DoubleArray(3) { index ->
                gyro[index] + dynamic[index] * 0.12
            }
            TrackingSignal.FOREARM_ROTATION -> gyro
            TrackingSignal.UNOBSERVABLE_FROM_WRIST -> doubleArrayOf(0.0, 0.0, 0.0)
        }
    }

    private fun secondaryMagnitude(vector: DoubleArray): Double = sqrt(
        vector.indices
            .filter { it != lockedAxis }
            .sumOf { vector[it] * vector[it] },
    )

    private fun startLobe(timestampNs: Long, nextDirection: Int, magnitude: Double) {
        direction = nextDirection
        lobeStartNs = timestampNs
        lobeDisplacement = 0.0
        lobePeakRate = magnitude
        lobeMainEnergy = 0.0
        lobeSecondaryEnergy = 0.0
    }

    private fun closeLobe(endTimestampNs: Long): ProfiledMotionRepEvent? {
        if (direction == 0 || lobeStartNs == 0L) return null
        val durationMs = ((endTimestampNs - lobeStartNs) / 1_000_000L).coerceAtLeast(0L)
        val spread = lobeSecondaryEnergy / lobeMainEnergy.coerceAtLeast(1e-6)
        val valid = durationMs in profile.minimumLobeMs..profile.maximumLobeMs &&
            lobeDisplacement >= profile.minimumLobeDisplacement &&
            spread >= profile.minimumTrajectorySpread
        if (!valid) {
            if (!legacyLobes) {
                noteRejectedLobe(endTimestampNs, durationMs, spread)
                // A brief twitch between the press and its return (or from the haptic motor) is not a movement:
                // it must not throw away the half rep already seen. Over-long or single-axis lobes still reset.
                if (durationMs <= profile.maximumLobeMs &&
                    (durationMs < profile.minimumLobeMs || lobeDisplacement < profile.minimumLobeDisplacement)) {
                    resetActiveLobe()
                    return null
                }
            }
            resetAll()
            return null
        }
        if (!legacyLobes) rescueTruncatedOpeningPress()

        val result = if (pendingStartNs == 0L || !legacyLobes && pendingDirection == direction) {
            pendingStartNs = lobeStartNs
            pendingTurnaroundNs = endTimestampNs
            pendingPeakRate = lobePeakRate
            pendingDisplacement = lobeDisplacement
            pendingSpread = spread
            pendingDirection = direction
            null
        } else {
            val repDurationMs = ((endTimestampNs - pendingStartNs) / 1_000_000L).coerceAtLeast(0L)
            val separated = lastCommittedEndNs == Long.MIN_VALUE ||
                (pendingStartNs - lastCommittedEndNs) / 1_000_000L >= profile.minimumSeparationMs
            val repValid = repDurationMs in profile.minimumRepMs..profile.maximumRepMs && separated
            val event = if (repValid) {
                ProfiledMotionRepEvent(
                    startTimestampNs = pendingStartNs,
                    turnaroundTimestampNs = pendingTurnaroundNs,
                    endTimestampNs = endTimestampNs,
                    durationMs = repDurationMs,
                    peakMotionRate = max(pendingPeakRate, lobePeakRate),
                    motionDisplacement = pendingDisplacement + lobeDisplacement,
                    trajectorySpread = (pendingSpread + spread) / 2.0,
                    confidence = confidence(repDurationMs, pendingDisplacement + lobeDisplacement, spread),
                )
            } else {
                null
            }
            if (event != null) {
                lastCommittedEndNs = endTimestampNs
                refractoryUntilNs = endTimestampNs + profile.minimumSeparationMs * 1_000_000L
            }
            pendingStartNs = 0L
            pendingTurnaroundNs = 0L
            pendingPeakRate = 0.0
            pendingDisplacement = 0.0
            pendingSpread = 0.0
            pendingDirection = 0
            event
        }
        resetActiveLobe()
        return result
    }

    private fun meaningfulLobe(durationMs: Long): Boolean =
        durationMs >= PHASE_LOBE_MIN_MS && lobeDisplacement >= profile.minimumLobeDisplacement * PHASE_LOBE_FRACTION

    private fun forgetPhase() {
        outSign = 0
        outAxis = -1
        rejectedOutStartNs = 0L
        rejectedOutEndNs = 0L
    }

    /** A lobe too short or small to count still tells which way the press goes, and may be the cut-off start of the first rep. */
    private fun noteRejectedLobe(endTimestampNs: Long, durationMs: Long, spread: Double) {
        if (!meaningfulLobe(durationMs)) return
        if (outSign != 0 && lockedAxis != outAxis) forgetPhase()
        if (outSign == 0) { outSign = direction; outAxis = lockedAxis }
        if (direction == outSign) {
            rejectedOutStartNs = lobeStartNs
            rejectedOutEndNs = endTimestampNs
            rejectedOutPeak = lobePeakRate
            rejectedOutDisplacement = lobeDisplacement
            rejectedOutSpread = spread
        }
    }

    /**
     * The first press can be cut off by the start of counting, leaving only its return lobe valid. Pairing that return with the
     * next press shifted the whole set by half a cycle: the count and cue fired at every lift and the last return was left over.
     * When a rejected press lobe sits right before a valid return and nothing has been counted yet, the two are the first rep.
     * Later lone returns are left alone: dropping them cost real reps on recorded sets.
     */
    private fun rescueTruncatedOpeningPress() {
        if (outSign != 0 && lockedAxis != outAxis) forgetPhase()
        if (outSign == 0) { outSign = direction; outAxis = lockedAxis }
        if (pendingStartNs != 0L || direction == outSign) return
        val rescuable = rejectedOutEndNs > 0L && lastCommittedEndNs == Long.MIN_VALUE &&
            lobeStartNs - rejectedOutEndNs in 0L..OPENING_RESCUE_GAP_MS * 1_000_000L
        if (rescuable) {
            pendingStartNs = rejectedOutStartNs
            pendingTurnaroundNs = rejectedOutEndNs
            pendingPeakRate = rejectedOutPeak
            pendingDisplacement = rejectedOutDisplacement
            pendingSpread = rejectedOutSpread
            pendingDirection = outSign
            rejectedOutEndNs = 0L
        } else if (lastCommittedEndNs == Long.MIN_VALUE) {
            // Nothing counted yet, so the earlier guess may have been a stray movement: take this lobe as the press.
            outSign = direction
            outAxis = lockedAxis
        }
    }

    private fun confidence(durationMs: Long, displacement: Double, spread: Double): Double {
        val targetDuration = (profile.minimumRepMs + profile.maximumRepMs) / 2.0
        val durationScore = (1.0 - abs(durationMs - targetDuration) / targetDuration).coerceIn(0.0, 1.0)
        val displacementScore = ((displacement / (profile.minimumLobeDisplacement * 2.0)) - 1.0)
            .coerceIn(0.0, 1.0)
        val spreadScore = if (profile.minimumTrajectorySpread <= 0.0) 1.0 else
            (spread / profile.minimumTrajectorySpread).coerceIn(0.0, 1.0)
        return (0.50 + durationScore * 0.20 + displacementScore * 0.20 + spreadScore * 0.10)
            .coerceIn(0.0, 1.0)
    }

    private fun resetActiveLobe() {
        direction = 0
        lobeStartNs = 0L
        lobeDisplacement = 0.0
        lobePeakRate = 0.0
        lobeMainEnergy = 0.0
        lobeSecondaryEnergy = 0.0
    }

    private fun resetAll() {
        resetActiveLobe()
        pendingStartNs = 0L
        pendingTurnaroundNs = 0L
        pendingPeakRate = 0.0
        pendingDisplacement = 0.0
        pendingSpread = 0.0
        pendingDirection = 0
        lockedAxis = -1
        refractoryUntilNs = 0L
    }
}
