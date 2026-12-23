package dev.kyungmin.watchcoach.core

/**
 * What a coach compares when one exercise has to stand in for another.
 *
 * [moves] is the joint action with its angle; the first is the main one (a thruster is a squat and an overhead press).
 * Angles only have a meaning within their action, one step being a clear change of feel:
 * press -2 dip, -1 decline, 0 flat, 1 incline, 2 landmine, 3.5 overhead; pull 0 vertical, 0.5 front pulldown, 1.5 high row, 3 row;
 * curl and triceps by upper arm: -1 behind the body, 0 at the side, 1 in front, 2 overhead.
 */
data class ExerciseTraits(
    val moves: List<Pair<String, Double>>,
    /** O overhand, U underhand, N neutral, - when it does not matter. */
    val grip: Char = '-',
    /** s seated or against a pad, l lying, f standing free, b the body is the load. */
    val posture: Char = '-',
    /** 0 a gym basic, 1 common, 2 a specialist variation. */
    val level: Int = 1,
    /** The exercise this is a version of (one-arm, alternating, or with other weights), "1:" in front when it is done one side at a time. */
    val base: String = "",
    /** Exercises on the same station are all blocked when somebody is using it; empty when each has its own. */
    val station: String = "",
) {
    val oneSided get() = base.startsWith("1:")
    val group get() = base.removePrefix("1:")

    companion object {
        fun of(id: String): ExerciseTraits? = table[id]

        val ids: Set<String> get() = table.keys

        // id  action@angle[,second action@angle]  grip  posture  level  [exercise it is a version of, 1: when one side at a time, = when only that way]
        private val table: Map<String, ExerciseTraits> = """
            pull_up pull@0 O b 0
            assisted_pull_up pull@0 O b 1
            assisted_chin_up pull@0 U b 1
            weighted_pull_up pull@0 O b 2
            chin_up pull@0 U b 1
            neutral_grip_pull_up pull@0 N b 1
            lat_pull_down pull@0 O s 0
            reverse_lat_pull_down pull@0 U s 1
            one_arm_lat_pull_down pull@0 N s 1 1:lat_pull_down
            v_bar_lat_pulldown pull@0 N s 1
            mag_grip_lat_pulldown pull@0 N s 1
            rope_lat_pulldown pull@0 N s 2
            behind_neck_lat_pulldown pull@0 O s 2
            wide_pulldown_machine pull@0 O s 1
            machine_pulldown_pin pull@0 O s 0
            single_arm_machine_pulldown_pin pull@0 O s 1 1:machine_pulldown_pin
            machine_pulldown_plate pull@0 O s 0
            single_arm_machine_pulldown_plate pull@0 O s 1 1:machine_pulldown_plate
            machine_front_pulldown_pin pull@0.5 N s 1
            machine_front_pulldown_plate pull@0.5 N s 1
            high_row_machine pull@1.5 N s 1
            single_arm_high_row_machine pull@1.5 N s 1 1:high_row_machine
            seated_row pull@3 N s 0
            single_arm_machine_seated_row pull@3 N s 1 1:seated_row
            machine_row_plate pull@3 N s 0
            single_arm_plate_loaded_row pull@3 N s 1 1:machine_row_plate
            cable_seated_row pull@3 N s 0
            single_arm_cable_seated_row pull@3 N s 1 1:cable_seated_row
            one_arm_cable_row pull@3 N s 1 1:cable_seated_row
            seated_cable_row_close pull@3 O s 1
            lying_tbar_row pull@3 O s 0
            machine_tbar_row pull@3 N f 1
            tbar_row_landmine pull@3 N f 1
            barbell_row pull@3 O f 0
            bent_over_dumbbell_row pull@3 N f 0
            one_arm_dumbbell_row pull@3 N s 0 =
            chest_supported_dumbbell_row pull@3 N s 1
            single_arm_chest_supported_dumbbell_row pull@3 N s 1 1:chest_supported_dumbbell_row
            seal_row pull@3 O s 2
            meadows_row pull@3 O f 2 =
            inverted_row pull@3 O b 1
            straight_arm_pulldown pullover@0 O f 1
            cable_pullover pullover@0 N l 2
            machine_pullover pullover@0 N s 1
            dumbbell_pullover pullover@0 N l 0
            barbell_pullover pullover@0 O l 1

            flat_bench press@0 O l 0
            guillotine_press press@0 O l 2
            floor_press_barbell press@0 O l 2
            dumbbell_bench press@0 O l 0
            single_arm_dumbbell_bench_press press@0 O l 1 1:dumbbell_bench
            hex_press press@0,fly@0 N l 2
            smith_flat_bench_press press@0 O l 1
            flat_machine_bench_press press@0 O l 1
            chest_press press@0 O s 0
            machine_chest_press_plate press@0 O s 0
            push_up press@0 O b 0
            incline_push_up press@-0.5 O b 1
            decline_push_up press@1 O b 1
            incline_bench press@1 O l 0
            incline_dumbbell_bench_press press@1 O l 0
            smith_incline_bench_press press@1 O l 1
            incline_machine_bench_press_plate press@1 O l 1
            incline_machine_chest_press_pin press@1 O s 0
            incline_machine_chest_press_plate press@1 O s 0
            decline_barbell_bench_press press@-1 O l 1
            decline_dumbbell_bench_press press@-1 O l 1
            decline_machine_bench_press_plate press@-1 O l 1
            decline_machine_chest_press press@-1 O s 1
            landmine_press press@2 N f 2
            single_arm_landmine_press press@2 N f 2 1:landmine_press
            chest_dip press@-2 N b 0
            weighted_dip press@-2 N b 1
            assisted_dip press@-2 N b 1
            machine_dip press@-2,triceps@0 N s 1
            close_grip_bench_press press@0 O l 0
            smith_close_grip_bench_press press@0 O l 1
            smith_decline_close_grip_bench_press press@-1 O l 2
            jm_press press@0,triceps@1 O l 2
            smith_jm_press press@0,triceps@1 O l 2
            diamond_push_up press@0 O b 1

            machine_fly fly@0 N s 0
            cable_fly_mid fly@0 N f 0
            cable_fly_high fly@-1 N f 1
            cable_fly_low fly@1 N f 1
            incline_dumbbell_fly fly@1 N l 1

            barbell_overhead_press press@3.5 O f 0
            seated_barbell_overhead_press press@3.5 O s 1
            smith_shoulder_press press@3.5 O f 0
            smith_seated_shoulder_press press@3.5 O s 0
            machine_shoulder_press press@3.5 O s 0
            machine_shoulder_press_plate press@3.5 O s 0
            viking_press press@3.5 N f 1
            dumbbell_shoulder_press press@3.5 O s 0
            single_arm_dumbbell_shoulder_press press@3.5 O s 1 1:dumbbell_shoulder_press
            arnold_press press@3.5 O s 1
            landmine_shoulder_press press@2 N f 2
            push_press press@3.5 O f 2
            bradford_press press@3.5 O s 2
            cuban_press rotation@0,press@3.5 O f 2

            dumbbell_lateral_raise lateral@0 O f 0
            single_arm_dumbbell_lateral_raise lateral@0 O f 1 1:dumbbell_lateral_raise
            one_arm_cable_lateral lateral@0 O f 0 =
            machine_lateral_raise lateral@0 O s 0
            single_arm_machine_lateral_raise lateral@0 O f 1 1:machine_lateral_raise
            dumbbell_front_raise front@0 O f 0
            cable_front_raise front@0 O f 0
            single_arm_cable_front_raise front@0 O f 1 1:cable_front_raise
            plate_front_raise front@0 N f 1
            upright_row_barbell upright@0 O f 1
            upright_row_dumbbell upright@0 O f 1
            cable_upright_row upright@0 O f 1
            machine_reverse_fly rear@0 N s 0
            single_arm_reverse_pec_deck rear@0 N s 1 1:machine_reverse_fly
            crossover_reverse_fly rear@0 N f 0
            single_arm_cable_reverse_fly rear@0 N f 1 1:crossover_reverse_fly
            dumbbell_rear_delt_fly rear@0 N f 0
            seated_dumbbell_rear_delt_fly rear@0 N s 1
            incline_dumbbell_rear_delt_fly rear@0 N s 1
            face_pull rear@0.5,rotation@0.5 N f 0
            external_rotation rotation@0 N f 0
            single_arm_cable_external_rotation rotation@0 N f 0 1:external_rotation
            barbell_shrug shrug@0 O f 0
            dumbbell_shrug shrug@0 N f 0
            machine_shrug shrug@0 N s 1

            dumbbell_curl curl@0 U f 0
            single_arm_dumbbell_curl curl@0 U f 1 1:dumbbell_curl
            alternating_dumbbell_curl curl@0 U f 1 1:dumbbell_curl
            barbell_biceps_curl curl@0 U f 0
            ez_biceps_curl curl@0 U f 0
            cable_curl curl@0 U f 0
            single_arm_cable_curl curl@0 U f 1 1:cable_curl
            drag_curl curl@-0.5 U f 2
            dumbbell_drag_curl curl@-0.5 U f 2
            cable_drag_curl curl@-0.5 U f 2
            incline_curl curl@-1 U s 0
            bayesian_curl curl@-1 U f 1
            single_arm_bayesian_curl curl@-1 U f 1 1:bayesian_curl
            preacher_curl curl@1 U s 0
            preacher_curl_dumbbell curl@1 U s 1
            single_arm_dumbbell_preacher_curl curl@1 U s 1 1:preacher_curl_dumbbell
            single_arm_incline_bench_curl curl@1 U f 2 1:preacher_curl_dumbbell
            concentration_curl curl@1 U s 1 =
            spider_curl curl@1 U s 2
            hammer_curl curl@0 N f 0
            single_arm_hammer_curl curl@0 N f 1 1:hammer_curl
            alternating_hammer_curl curl@0 N f 1 1:hammer_curl
            cross_body_hammer_curl curl@0 N f 1
            rope_hammer_curl curl@0 N f 0
            incline_hammer_curl curl@-1 N s 1
            reverse_curl curl@0 O f 1
            dumbbell_reverse_curl curl@0 O f 1
            zottman_curl curl@0 N f 2

            cable_pushdown triceps@0 O f 0
            rope_extension triceps@0 N f 0
            reverse_grip_pushdown triceps@0 U f 2
            single_arm_cable_pushdown triceps@0 O f 1 1:cable_pushdown
            kickback_dumbbell triceps@-1 N f 1
            dumbbell_seated_kickback triceps@-1 N s 2
            single_arm_dumbbell_kickback triceps@-1 N f 1 1:kickback_dumbbell
            kickback_cable triceps@-1 N f 1 =
            machine_triceps_extension triceps@1 N s 0
            ez_lying_extension triceps@1 O l 0
            skullcrusher_barbell triceps@1 O l 1
            skullcrusher_dumbbell triceps@1 N l 1
            rolling_triceps_extension triceps@1 N l 2
            tate_press triceps@1 O l 2
            cable_overhead_extension triceps@2 O f 0
            rope_overhead_extension triceps@2 N f 0
            single_arm_cable_overhead_extension triceps@2 N f 1 1:cable_overhead_extension
            dumbbell_triceps_extension triceps@2 N f 0

            barbell_squat knee@0 - f 0
            front_squat knee@0 - f 1
            goblet_squat knee@0 - f 1
            dumbbell_goblet_squat knee@0 - f 1 goblet_squat
            dumbbell_squat knee@0 - f 1
            squat knee@0 - b 0
            box_squat knee@0 - f 2
            zercher_squat knee@0 - f 2
            overhead_squat knee@0 - f 2
            smith_squat knee@0 - f 0
            belt_squat knee@0.5 - f 1
            hack_squat knee@0.5 - s 0
            pendulum_squat knee@0.5 - s 1
            leg_press knee@1 - s 0
            leg_press_horizontal knee@1 - s 0
            single_leg_press knee@1,lunge@0 - s 1 1:leg_press
            leg_extension extension@0 - s 0
            sissy_squat extension@0.25,knee@0 - b 2
            bulgarian_split_squat lunge@0 - f 0
            reverse_lunge lunge@0 - f 0
            walking_lunge_dumbbell lunge@0 - f 0
            walking_lunge_barbell lunge@0 - f 1 walking_lunge_dumbbell
            step_up lunge@0 - f 1
            curtsy_lunge lunge@1 - f 2
            lateral_lunge lunge@2,adduction@0 - f 1
            cossack_squat lunge@2,adduction@0 - b 2
            hip_adduction adduction@0 - s 0
            romanian_deadlift_barbell hinge@0 - f 0
            romanian_deadlift_dumbbell hinge@0 - f 0
            stiff_leg_deadlift hinge@0 - f 1
            good_morning hinge@0.5 - f 2
            hyperextension hinge@1 - s 0
            conventional_deadlift hinge@1 - f 0
            dumbbell_deadlift hinge@1 - f 1
            rack_pull hinge@1 - f 1
            trap_bar_deadlift hinge@1.25 - f 1
            sumo_deadlift hinge@1.25,adduction@0.5 - f 1
            kettlebell_swing hinge@1,clean@1 - f 2
            seated_leg_curl legcurl@0 - s 0
            lying_leg_curl legcurl@0 - l 0
            standing_leg_curl legcurl@0 - f 1 =
            nordic_curl legcurl@0 - b 2
            hip_thrust_barbell thrust@0 - l 0
            hip_thrust_machine thrust@0 - s 0
            glute_bridge thrust@0 - b 1
            cable_kickback_glute kick@0 - f 1 =
            cable_glute_kickback kick@0 - f 0 =
            machine_glute_kickback kick@0 - f 0 =
            hip_abduction abduction@0 - s 0
            standing_calf_raise calf@0 - f 0
            leg_press_calf_raise calf@0 - s 1
            seated_calf_raise calf@1 - s 0

            crunch flexion@0 - b 0
            cable_crunch flexion@0 - s 0
            cable_seated_crunch flexion@0 - s 1
            cable_standing_crunch flexion@0 - f 2
            sit_up flexion@0.5 - b 0
            decline_sit_up flexion@0.5 - b 0
            bicycle_crunch flexion@0.5,twist@0.5 - b 1
            hanging_leg_raise legraise@0 - b 0
            hanging_knee_raise legraise@0 - b 0
            lying_leg_raise legraise@0.5 - b 0
            hanging_windshield_wiper twist@0.5,legraise@0 - b 2
            russian_twist twist@0 - b 0
            machine_torso_rotation twist@0 - s 0
            woodchopper_cable twist@0 - f 0
            plank brace@0 - b 0
            hollow_hold brace@0 - b 1
            ab_wheel_rollout brace@0.5 - b 0
            dead_bug brace@0.5 - b 0
            side_plank brace@1 - b 0
            pallof_press brace@1,twist@1 - f 1

            wrist_curl wrist@0 - s 0
            reverse_wrist_curl wrist@1 - s 0
            plate_pinch grip@0 - f 1
            farmers_carry grip@0 - f 0
            power_clean clean@0 - f 0
            hang_clean clean@0 - f 0
            snatch clean@0.5 - f 1
            thruster clean@1,knee@0,press@3.5 - f 1
        """.trimIndent().lines().filter { it.isNotBlank() }.associate { line ->
            val f = line.split(' ')
            val moves = f[1].split(',').map { it.substringBefore('@') to it.substringAfter('@').toDouble() }
            val base = when (val b = f.getOrNull(5)) { null -> f[0]; "=" -> "1:${f[0]}"; else -> b }
            f[0] to ExerciseTraits(moves, f[2][0], f[3][0], f[4].toInt(), base, stations[f[0]].orEmpty())
        }

        private val stations: Map<String, String> get() = listOf(
            "랫풀다운" to "lat_pull_down reverse_lat_pull_down one_arm_lat_pull_down v_bar_lat_pulldown mag_grip_lat_pulldown rope_lat_pulldown behind_neck_lat_pulldown",
            "어시스트" to "assisted_pull_up assisted_chin_up assisted_dip",
            "플라이" to "machine_fly machine_reverse_fly single_arm_reverse_pec_deck",
            "레그 프레스" to "leg_press single_leg_press leg_press_calf_raise",
            "로우 케이블" to "cable_seated_row single_arm_cable_seated_row one_arm_cable_row seated_cable_row_close",
            "랜드마인" to "tbar_row_landmine meadows_row landmine_press single_arm_landmine_press landmine_shoulder_press",
            "스미스" to "smith_flat_bench_press smith_incline_bench_press smith_close_grip_bench_press smith_decline_close_grip_bench_press " +
                "smith_jm_press smith_shoulder_press smith_seated_shoulder_press smith_squat",
        ).flatMap { (station, ids) -> ids.split(' ').map { it to station } }.toMap()
    }
}
