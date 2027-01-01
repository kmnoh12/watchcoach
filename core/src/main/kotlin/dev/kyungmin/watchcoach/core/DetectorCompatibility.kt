package dev.kyungmin.watchcoach.core

/**
 * A phone reads a set only if it knows the detector that counted it; an older one keeps the raw set but its analysis
 * fails. Phones name the detector changes they know on their heartbeat, and the watch counts an exercise the way it did
 * before a change until the phone has named it. Phones from before this list name nothing.
 *
 * To ship a new detector version, add one [Change] per piece of work. Changes are named, not told apart by version id,
 * because separate work can end up with the same id for different exercises. Never edit a shipped change (a phone that
 * names it knows only what it was then): more exercises or another version is another change.
 */
object DetectorCompatibility {
    /** [exercises] moved from version [replaces] to [id]. [name] goes on the wire: unique, without `,` or `|`. */
    internal class Change(val name: String, val id: String, val replaces: String, val exercises: Set<String>)

    internal const val SLOW_RAISE_RETURN = "cycle-axis-return-family-v46"

    // Each opening guard keeps the underlying detector's return rules and the previous wire version.
    internal val gripGuards = listOf(
        Change("grip-reverse-fly", "multi-axis-return-family-v7", "multi-axis-return-family-v4",
            setOf("crossover_reverse_fly", "single_arm_cable_reverse_fly")),
        Change("grip-machine-reverse-fly", "multi-axis-return-family-v7", "multi-axis-return-family-v5",
            setOf("machine_reverse_fly")),
        Change("grip-lat-pull", "pull-return-family-v11", "pull-return-family-v10", setOf("lat_pull_down")),
        Change("grip-plate-pull", "pull-return-family-v11", "pull-return-family-v9", setOf("machine_pulldown_plate")),
        Change("grip-one-arm-pull", "pull-return-family-v11", "pull-return-family-v7", setOf("one_arm_lat_pull_down")),
        Change("grip-straight-arm", "cycle-axis-return-family-v39", "cycle-axis-return-family-v33",
            setOf("straight_arm_pulldown")),
        Change("grip-dip", "press-return-family-v11", "press-return-family-v9", setOf("machine_dip")),
    )

    internal val latReturnTilt = Change("lat-return-tilt", "pull-return-family-v12", "pull-return-family-v11", setOf("lat_pull_down"))

    /**
     * 2027-01-01: reps pulled, raised or let back at another pace among normal ones went uncounted. Each keeps the rules of
     * the version it replaces and only stops dropping such a rep.
     */
    internal val tempoChanges = listOf(
        Change("uneven-lat-tempo", "pull-return-family-v14", "pull-return-family-v12", setOf("lat_pull_down")),
        Change("uneven-pulldown-tempo", "pull-return-family-v14", "pull-return-family-v11",
            setOf("machine_pulldown_plate", "one_arm_lat_pull_down")),
        Change("uneven-dip-tempo", "press-return-family-v12", "press-return-family-v11", setOf("machine_dip")),
        Change("slow-dumbbell-raise-return", SLOW_RAISE_RETURN, "cycle-axis-return-family-v43", setOf("dumbbell_lateral_raise")),
        Change("slow-cable-raise-return", SLOW_RAISE_RETURN, "cycle-axis-return-family-v40", setOf("one_arm_cable_lateral")),
        Change("slow-machine-raise-return", SLOW_RAISE_RETURN, "cycle-axis-return-family-v33", setOf("machine_lateral_raise")),
        Change("slow-straight-arm-return", SLOW_RAISE_RETURN, "cycle-axis-return-family-v39", setOf("straight_arm_pulldown")),
        Change("slow-external-rotation", ForearmRotationRepDetector.SLOW_ROTATION, "forearm-rotation-family-v4",
            setOf("external_rotation", "single_arm_cable_external_rotation")),
        Change("slow-pullover", ForearmRotationRepDetector.SLOW_ARC, "arc-return-family-v2",
            setOf("dumbbell_pullover", "barbell_pullover", "cable_pullover", "machine_pullover")),
    )

    internal val CHANGES = tempoChanges + listOf(
        latReturnTilt,
        Change("pulldown-opening-vote", "pull-return-family-v13", "pull-return-family-v5",
            ProfiledMotionRepDetector.REVOTED_PULLDOWNS),
        Change("slow-lunge-return", LungeTravel.ID, LungeTravel.WALK_FILTER, LungeTravel.exercises),
        Change("lunge-walking-filter", LungeTravel.WALK_FILTER, "vertical-press-return-family-v2", LungeTravel.exercises),
        Change("thruster-squat-press-return", ThrusterReturnDetector.ID, "vertical-press-return-family-v2", setOf("thruster")),
        Change("slow-bench-return", ProfiledMotionRepDetector.SLOW_BENCH_RETURN, "translation-press-return-family-v11",
            setOf("flat_bench", "smith_flat_bench_press", "smith_incline_bench_press")),
        Change("slow-decline-bench", ProfiledMotionRepDetector.SLOW_BENCH_RETURN, "translation-press-return-family-v7",
            setOf("decline_barbell_bench_press")),
        Change("flat-bench-rest", "translation-press-return-family-v11", "translation-press-return-family-v10",
            setOf("flat_bench")),
        Change("smith-bench-rest", "translation-press-return-family-v11", "translation-press-return-family-v7",
            setOf("smith_flat_bench_press", "smith_incline_bench_press")),
        Change("held-bench-descent", "translation-press-return-family-v10", "translation-press-return-family-v7",
            setOf("flat_bench")),
        Change("reverse-fly-pause-return", "multi-axis-return-family-v8", "multi-axis-return-family-v7",
            setOf("machine_reverse_fly", "single_arm_cable_reverse_fly")),
    ) + gripGuards + listOf(
        Change("stable-cable-lateral-axis", ProfiledMotionRepDetector.STABLE_CABLE_RAISE, "cycle-axis-return-family-v33",
            setOf("one_arm_cable_lateral")),
        Change("split-raise-return", ProfiledMotionRepDetector.SPLIT_RAISE_RETURN,
            ProfiledMotionRepDetector.STABLE_DUMBBELL_RAISE, setOf("dumbbell_lateral_raise")),
        Change("stable-dumbbell-lateral-axis", ProfiledMotionRepDetector.STABLE_DUMBBELL_RAISE, "cycle-axis-return-family-v32",
            setOf("dumbbell_lateral_raise")),
        Change("slow-machine-bench", MachineBenchPressPath.ID, MachineBenchPressPath.V4_ID,
            setOf("flat_machine_bench_press")),
        Change("flat-machine-bench-return", MachineBenchPressPath.V4_ID, MachineBenchPressPath.V3_ID,
            setOf("flat_machine_bench_press")),
        Change("dumbbell-extension-return", ProfiledMotionRepDetector.DUMBBELL_EXTENSION_RETURN,
            ProfiledMotionRepDetector.EXTENSION_OPENING_REVERSAL, setOf("dumbbell_triceps_extension")),
        Change("extension-opening-reversal", ProfiledMotionRepDetector.EXTENSION_OPENING_REVERSAL, "cycle-axis-return-family-v15",
            setOf("dumbbell_triceps_extension")),
        Change("push-up-refresh-reference", ProfiledMotionRepDetector.REFRESH_PUSH_UP_REFERENCE, "cycle-axis-return-family-v34",
            setOf("push_up")),
        Change("push-up-impact-return", "cycle-axis-return-family-v34", "cycle-axis-return-family-v24",
            setOf("push_up")),
        Change("recover-prepared-hang", ProfiledMotionRepDetector.RECOVER_PREPARED_HANG, ProfiledMotionRepDetector.SWING_RETURN,
            ProfiledMotionRepDetector.ALL_HANG_PULL_UPS),
        Change("pushdown-rep-duration", "flexion-extension-pose-v11", "flexion-extension-pose-v9",
            setOf("cable_pushdown")),
        Change("tate-press-pose", ProfiledMotionRepDetector.TATE_PRESS_POSE, "flexion-extension-pose-v5", setOf("tate_press")),
        Change("lying-extension-return", "flexion-extension-pose-v10", "flexion-extension-pose-v9",
            setOf("ez_lying_extension")),
        Change("counted-start-pose", "flexion-extension-pose-v9", "flexion-extension-pose-v8",
            ProfiledMotionRepDetector.COUNTED_START_POSES),
        Change("additional-counted-start-poses", "flexion-extension-pose-v9", "flexion-extension-pose-v8",
            ProfiledMotionRepDetector.ADDITIONAL_COUNTED_START_POSES),
        Change("recover-curl-bottom", "flexion-extension-pose-v8", "flexion-extension-pose-v5",
            ProfiledMotionRepDetector.RECOVERABLE_POSES - ProfiledMotionRepDetector.SHORT_RETURN_EXTENSIONS - "rope_hammer_curl"),
        Change("recover-extension-bottom", "flexion-extension-pose-v8", "flexion-extension-pose-v6",
            ProfiledMotionRepDetector.SHORT_RETURN_EXTENSIONS),
        Change("recover-rope-bottom", "flexion-extension-pose-v8", "flexion-extension-pose-v7", setOf("rope_hammer_curl")),
        Change("late-cycle-peak", "cycle-axis-return-family-v33", "cycle-axis-return-family-v15",
            setOf("machine_lateral_raise", "one_arm_cable_lateral")),
        Change("late-pulldown-peak", "cycle-axis-return-family-v33", "cycle-axis-return-family-v17",
            setOf("straight_arm_pulldown")),
        Change("turned-grip-raise", "cycle-axis-return-family-v32", "cycle-axis-return-family-v30",
            setOf("dumbbell_lateral_raise")),
        Change("chest-press-push-first", "press-return-family-v10", "press-return-family-v8",
            setOf("chest_press", "machine_chest_press_plate")),
        Change("fly-pace-change", "multi-axis-return-family-v6", "multi-axis-return-family-v5", setOf("machine_fly")),
        Change("clean-press-finish", "vertical-press-return-family-v5", "vertical-press-return-family-v3",
            setOf("machine_shoulder_press", "dumbbell_shoulder_press", "smith_shoulder_press")),
        Change("late-raise-peak", "cycle-axis-return-family-v30", "cycle-axis-return-family-v26",
            setOf("dumbbell_lateral_raise")),
        Change("dumbbell-row-velocity", ProfiledMotionRepDetector.RECENTER_DUMBBELL_ROW, "cycle-axis-return-family-v15",
            setOf("one_arm_dumbbell_row")),
        Change("bilateral-dumbbell-row-velocity", ProfiledMotionRepDetector.RECENTER_DUMBBELL_ROW, "cycle-axis-return-family-v15",
            setOf("bent_over_dumbbell_row")),
        Change("rack-pull-height", ProfiledMotionRepDetector.RACK_PULL_HEIGHT_RETURN, "cycle-axis-return-family-v15", setOf("rack_pull")),
        Change("uneven-row-tempo", ProfiledMotionRepDetector.UNEVEN_ROW_TEMPO, "cycle-axis-return-family-v27",
            ProfiledMotionRepDetector.SETTLED_ROWS),
        Change("row-missed-returns", "cycle-axis-return-family-v27", "cycle-axis-return-family-v15",
            setOf("seated_row", "cable_seated_row", "machine_row_plate", "high_row_machine")),
        Change("resumed-lateral-raise", "cycle-axis-return-family-v26", "cycle-axis-return-family-v19",
            setOf("dumbbell_lateral_raise")),
        Change("slow-incline-bench", ProfiledMotionRepDetector.SLOW_BENCH_RETURN, "translation-press-return-family-v9",
            setOf("incline_bench")),
        Change("incline-first-descent", "translation-press-return-family-v9", "translation-press-return-family-v8",
            setOf("incline_bench")),
        Change("incline-soft-lowering", "translation-press-return-family-v8", "translation-press-return-family-v7",
            setOf("incline_bench")),
        Change("plate-press-travel", "vertical-press-return-family-v4", "vertical-press-return-family-v3",
            setOf("machine_shoulder_press_plate")),
        Change("all-grip-hang-return", "cycle-axis-return-family-v25", "cycle-axis-return-family-v20",
            setOf("pull_up", "weighted_pull_up", "assisted_pull_up")),
        Change("chin-neutral-hang-return", "cycle-axis-return-family-v25", "cycle-axis-return-family-v15",
            setOf("chin_up", "assisted_chin_up", "neutral_grip_pull_up")),
        Change("recover-initial-hang", ProfiledMotionRepDetector.RECOVER_INITIAL_HANG, "cycle-axis-return-family-v25",
            ProfiledMotionRepDetector.ALL_HANG_PULL_UPS),
        Change("swing-hang-return", ProfiledMotionRepDetector.SWING_RETURN, ProfiledMotionRepDetector.RECOVER_INITIAL_HANG,
            ProfiledMotionRepDetector.ALL_HANG_PULL_UPS),
        Change("push-up-short-hold", "cycle-axis-return-family-v24", "cycle-axis-return-family-v23",
            setOf("push_up", "diamond_push_up", "decline_push_up", "incline_push_up")),
        Change("plank-recovery", "cycle-axis-return-family-v23", "cycle-axis-return-family-v22",
            setOf("push_up", "diamond_push_up", "decline_push_up", "incline_push_up")),
        Change("plank-return", "cycle-axis-return-family-v22", "cycle-axis-return-family-v15",
            setOf("push_up", "diamond_push_up", "decline_push_up")),
        Change("incline-plank-return", "cycle-axis-return-family-v22", "cycle-axis-return-family-v18",
            setOf("incline_push_up")),
        Change("overhand-hang-return", "cycle-axis-return-family-v20", "cycle-axis-return-family-v15",
            setOf("pull_up", "weighted_pull_up", "assisted_pull_up")),
        Change("shallow-rope-curl", "flexion-extension-pose-v6", "flexion-extension-pose-v5",
            setOf("rope_hammer_curl")),
        Change("relative-rope-curl", "flexion-extension-pose-v7", "flexion-extension-pose-v6",
            setOf("rope_hammer_curl")),
        Change("measured-cable-rows", "cycle-axis-return-family-v21", "cycle-axis-return-family-v15",
            setOf("single_arm_cable_seated_row", "seated_cable_row_close")),
        Change("single-arm-raise-opening", "cycle-axis-return-family-v19", "cycle-axis-return-family-v15",
            setOf("single_arm_dumbbell_lateral_raise")),
        Change("lat-return-travel", "pull-return-family-v10", "pull-return-family-v8", setOf("lat_pull_down")),
        Change("lat-opening-twitch", "pull-return-family-v8", "pull-return-family-v7", setOf("lat_pull_down")),
        Change("pulldown-opening-twitch", "pull-return-family-v9", "pull-return-family-v5",
            setOf("machine_pulldown_plate")),
        Change("still-shoulder-return", "vertical-press-return-family-v3", "vertical-press-return-family-v2",
            setOf("machine_shoulder_press", "machine_shoulder_press_plate", "dumbbell_shoulder_press", "smith_shoulder_press")),
        Change("settled-fly-start", "multi-axis-return-family-v5", "multi-axis-return-family-v4", setOf("machine_fly")),
        Change("short-extension-returns", "flexion-extension-pose-v6", "flexion-extension-pose-v5",
            setOf("machine_triceps_extension", "cable_pushdown", "rope_extension")),
    )

    /**
     * A rest in the middle of a set is taken out of the detector's clock ([RestCompressor]). A profile carries it as the
     * id marker `+rest1`, which a phone gets only if it announces [REST_CHANGE]; an older phone keeps the clock as it was.
     */
    const val REST_CHANGE = "rest-compression"
    internal const val REST_MARK = "rest1"
    /** Both markers require this capability. A timer-only change keeps the original rep clock. */
    const val MOTION_AWARE_REST_CHANGE = "motion-aware-rest"
    internal const val MOTION_AWARE_REST_MARK = "rest2"
    private const val LONG_PAUSE_MARK = "pause1"

    /**
     * Engines checked as a group. Some shared versions need a narrower exercise check below.
     */
    private val REST_ENGINES: Set<String> = setOf(
        "flexion-extension-pose-v8", "flexion-extension-pose-v9", "flexion-extension-pose-v10", "flexion-extension-pose-v11",
        ProfiledMotionRepDetector.TATE_PRESS_POSE,
        "press-return-family-v10", "press-return-family-v11", MachineBenchPressPath.V4_ID, MachineBenchPressPath.ID,
        "translation-press-return-family-v9",
        "vertical-press-return-family-v2", "vertical-press-return-family-v4", "vertical-press-return-family-v5", LungeTravel.WALK_FILTER, LungeTravel.ID,
        "multi-axis-return-family-v4", "multi-axis-return-family-v6", "multi-axis-return-family-v7",
        "multi-axis-return-family-v8", "arc-return-family-v2", "forearm-rotation-family-v4", "pull-return-family-v11", "pull-return-family-v12",
        "pull-return-family-v14", "press-return-family-v12", ForearmRotationRepDetector.SLOW_ROTATION, ForearmRotationRepDetector.SLOW_ARC,
    ) + listOf(15, 16, 33, 35, 37, 38, 39, 40).map { "cycle-axis-return-family-v$it" }

    // The same clock change added a rep on flat bench, lost reps on Smith incline
    // and introduced misses on seated row. Keep those paths on their original clock.
    private val REST_EXERCISES = mapOf(
        "one_arm_cable_lateral" to setOf(SLOW_RAISE_RETURN),
        "machine_lateral_raise" to setOf(SLOW_RAISE_RETURN),
        "straight_arm_pulldown" to setOf(SLOW_RAISE_RETURN),
        "smith_flat_bench_press" to setOf("translation-press-return-family-v7", "translation-press-return-family-v11",
            ProfiledMotionRepDetector.SLOW_BENCH_RETURN),
        "incline_bench" to setOf(ProfiledMotionRepDetector.SLOW_BENCH_RETURN),
        "cable_seated_row" to setOf("cycle-axis-return-family-v27", ProfiledMotionRepDetector.UNEVEN_ROW_TEMPO),
        "rack_pull" to setOf(ProfiledMotionRepDetector.RACK_PULL_HEIGHT_RETURN),
    )

    // The new clock helped these paths in replay. Other presses keep their existing compression:
    // admitting weak motion there lost reps after a genuine 3–5 s hold.
    private val MOTION_AWARE_REST_EXERCISES = mapOf(
        "romanian_deadlift_dumbbell" to setOf("cycle-axis-return-family-v15"),
        "stiff_leg_deadlift" to setOf("cycle-axis-return-family-v15"),
        "trap_bar_deadlift" to setOf("cycle-axis-return-family-v15"),
        "rack_pull" to setOf(ProfiledMotionRepDetector.RACK_PULL_HEIGHT_RETURN),
        "cable_seated_row" to setOf("cycle-axis-return-family-v27", ProfiledMotionRepDetector.UNEVEN_ROW_TEMPO),
    )
    private val LONG_PAUSE_EXERCISES = setOf(
        "flat_bench", "incline_bench", "smith_flat_bench_press", "smith_incline_bench_press",
        "flat_machine_bench_press", "chest_press", "machine_chest_press_plate",
    )

    internal fun restCompressed(profile: ExerciseTrackingProfile): Boolean =
        profile.id.hasMarker(REST_MARK) || motionAwareRest(profile)

    internal fun motionAwareRest(profile: ExerciseTrackingProfile): Boolean = profile.id.hasMarker(MOTION_AWARE_REST_MARK)

    internal fun allowsLongMidSetPause(profile: ExerciseTrackingProfile): Boolean =
        motionAwareRest(profile) || profile.id.hasMarker(LONG_PAUSE_MARK)

    fun withoutRestMarkers(profileId: String): String =
        profileId.split('+').filterNot { it == REST_MARK || it == MOTION_AWARE_REST_MARK || it == LONG_PAUSE_MARK }
            .joinToString("+")

    private fun String.hasMarker(marker: String): Boolean = substringAfter('+', "").split('+').contains(marker)

    /** What this build tells the watch it knows. */
    val announced: Set<String> = CHANGES.map { it.name }.toSet() + REST_CHANGE + MOTION_AWARE_REST_CHANGE

    fun forPhone(profile: ExerciseTrackingProfile, phoneKnows: Set<String>): ExerciseTrackingProfile =
        forPhone(profile, phoneKnows, CHANGES)

    /** Undoes, one after another, the changes to this exercise that the phone does not know. */
    internal fun forPhone(profile: ExerciseTrackingProfile, phoneKnows: Set<String>, changes: List<Change>): ExerciseTrackingProfile {
        var id = profile.id
        repeat(changes.size) {
            val change = changes.firstOrNull { it.id == id && profile.exerciseId in it.exercises } ?: return@repeat
            if (change.name !in phoneKnows) id = change.replaces
        }
        val base = id.substringBefore('+')
        val checked = base in REST_ENGINES || base in REST_EXERCISES[profile.exerciseId].orEmpty()
        val motionAware = MOTION_AWARE_REST_CHANGE in phoneKnows
        if (REST_CHANGE in phoneKnows && checked && !restCompressed(profile)) {
            val mark = if (motionAware && base in MOTION_AWARE_REST_EXERCISES[profile.exerciseId].orEmpty())
                MOTION_AWARE_REST_MARK else REST_MARK
            id = base + "+" + mark + id.substring(base.length)
        }
        if (motionAware && profile.exerciseId in LONG_PAUSE_EXERCISES && base == profile.id.substringBefore('+') &&
            !id.hasMarker(LONG_PAUSE_MARK)) {
            id += "+$LONG_PAUSE_MARK"
        }
        return if (id == profile.id) profile else profile.copy(id = id)
    }
}
