package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExerciseTrackingProfileTest {
    private val countedStartExercises = setOf(
        "ez_biceps_curl", "incline_hammer_curl", "rope_hammer_curl", "cable_pushdown",
        "barbell_biceps_curl", "preacher_curl", "incline_curl", "dumbbell_curl", "rope_extension", "ez_lying_extension",
    )

    private val versionedPaths = mapOf(
        "cycle-axis-return-family-v16" to setOf("goblet_squat", "barbell_squat", "box_squat",
            "dumbbell_goblet_squat", "overhead_squat", "smith_squat", "zercher_squat"),
        "cycle-axis-return-family-v17" to setOf("inverted_row", "lying_tbar_row", "cable_upright_row",
            "cable_front_raise", "single_arm_cable_front_raise"),
        "cycle-axis-return-family-v42" to setOf("dumbbell_triceps_extension"),
        "cycle-axis-return-family-v37" to setOf("push_up"),
        "cycle-axis-return-family-v24" to setOf("incline_push_up", "diamond_push_up", "decline_push_up"),
        // One relative hang-return engine for all bar grips (overhand, chin-up, neutral-grip).
        "cycle-axis-return-family-v35" to setOf("pull_up", "weighted_pull_up", "assisted_pull_up",
            "chin_up", "assisted_chin_up", "neutral_grip_pull_up"),
        "cycle-axis-return-family-v46" to setOf("dumbbell_lateral_raise", "one_arm_cable_lateral", "machine_lateral_raise",
            "straight_arm_pulldown"),
        "forearm-rotation-family-v5" to setOf("external_rotation", "single_arm_cable_external_rotation"),
        "arc-return-family-v3" to setOf("dumbbell_pullover", "barbell_pullover", "cable_pullover", "machine_pullover"),
        "cycle-axis-return-family-v44" to setOf("rack_pull"),
        "cycle-axis-return-family-v19" to setOf("single_arm_dumbbell_lateral_raise"),
        "cycle-axis-return-family-v21" to setOf("single_arm_cable_seated_row", "seated_cable_row_close"),
        "cycle-axis-return-family-v45" to setOf("seated_row", "cable_seated_row", "machine_row_plate", "high_row_machine"),
        "cycle-axis-return-family-v36" to setOf("one_arm_dumbbell_row", "bent_over_dumbbell_row"),
        "flexion-extension-pose-v10" to setOf("ez_lying_extension"),
        "flexion-extension-pose-v11" to setOf("cable_pushdown"),
        "flexion-extension-pose-v12" to setOf("tate_press"),
        "flexion-extension-pose-v9" to (countedStartExercises - setOf("ez_lying_extension", "cable_pushdown")),
        "flexion-extension-pose-v8" to ExerciseMotionCatalog.explicitBindings.filter {
            it.family == MotionFamily.FLEXION_EXTENSION && it.recipe in setOf(MeasurementRecipe.CURL, MeasurementRecipe.TRICEPS_EXTENSION) &&
                it.exerciseId !in countedStartExercises && it.exerciseId !in setOf("zottman_curl", "tate_press")
        }.map { it.exerciseId }.toSet(),
        "multi-axis-return-family-v8" to setOf("machine_reverse_fly", "single_arm_cable_reverse_fly"),
        "multi-axis-return-family-v7" to setOf("crossover_reverse_fly"),
        "multi-axis-return-family-v6" to setOf("machine_fly"),
        "press-return-family-v12" to setOf("machine_dip"),
        "press-return-family-v10" to setOf("chest_press", "machine_chest_press_plate"),
        "pull-return-family-v13" to ProfiledMotionRepDetector.REVOTED_PULLDOWNS,
        "pull-return-family-v14" to setOf("lat_pull_down", "one_arm_lat_pull_down", "machine_pulldown_plate"),
        "translation-press-return-family-v12" to setOf("flat_bench", "smith_flat_bench_press",
            "smith_incline_bench_press", "decline_barbell_bench_press", "incline_bench"),
        "vertical-press-return-family-v7" to setOf("reverse_lunge", "lateral_lunge", "curtsy_lunge",
            "walking_lunge_dumbbell", "walking_lunge_barbell"),
        "vertical-press-return-family-v4" to setOf("machine_shoulder_press_plate"),
        "vertical-press-return-family-v5" to setOf("machine_shoulder_press",
            "dumbbell_shoulder_press", "smith_shoulder_press"),
        "vertical-press-return-family-v8" to setOf("thruster"),
    )

    @Test
    fun everyCatalogExerciseResolvesToAnExplicitMotionContract() {
        val ids = ExerciseCapabilityMatrix.standardExerciseIds()
        assertEquals(251, ids.size)

        val profiles = ids.map { exerciseId ->
            ExerciseTrackingProfiles.resolve(exerciseId)
        }
        assertEquals(ids.toSet(), profiles.map { it.exerciseId }.toSet())
        assertEquals(207, profiles.count { it.mode != TrackingMode.MANUAL_REQUIRED })
        assertEquals(44, profiles.count { it.mode == TrackingMode.MANUAL_REQUIRED })
        profiles.filter { it.mode != TrackingMode.MANUAL_REQUIRED }.forEach { profile ->
            assertNotEquals(MotionFamily.UNOBSERVABLE_MANUAL, profile.family)
            val expectedId = MachineBenchPressPath.currentAlgorithmId(profile.exerciseId, profile.family)
                ?: versionedPaths.entries.singleOrNull { profile.exerciseId in it.value }?.key
                ?: profile.family.sharedAlgorithmId
            assertEquals(expectedId, profile.id, "Algorithm version for ${profile.exerciseId}")
        }
    }

    @Test
    fun sameMotionFamilyUsesOneSharedDetectorConfigurationPerAlgorithm() {
        ExerciseMotionCatalog.explicitBindings
            // Machine benches have their own path and id (MachineBenchPressPath).
            .filter { it.family != MotionFamily.UNOBSERVABLE_MANUAL && it.exerciseId !in MachineBenchPressPath.EXERCISES }
            .groupBy { it.family }
            .forEach { (family, bindings) ->
                val fingerprints = bindings.map { binding ->
                    ExerciseTrackingProfiles.resolve(binding.exerciseId).detectorFingerprint()
                }.toSet()
                fingerprints.groupBy { it.algorithmId }.forEach { (algorithm, configs) ->
                    assertEquals(1, configs.size, "${family.name}: $algorithm")
                }
            }
    }

    @Test
    fun knownBenchEquipmentSharesOneDetectorConfiguration() {
        val flat = ExerciseTrackingProfiles.resolve("flat_bench", "바벨 플랫 벤치 프레스")
        val incline = ExerciseTrackingProfiles.resolve("incline_bench", "바벨 인클라인 벤치 프레스")
        val future = ExerciseTrackingProfiles.resolve("dumbbell_bench", "덤벨 벤치 프레스")

        assertEquals(MotionFamily.TRANSLATION_PRESS_RETURN, future.family)
        assertEquals(TrackingMode.WRIST_IMU_CAUTION, future.mode)
        assertEquals(CapabilityTier.B_AUTO_COUNT_LIMITED_METRICS, future.capabilityTier)
        assertEquals(flat.detectorFingerprint(), incline.copy(id = flat.id).detectorFingerprint())
        val legacyFlat = DetectorCompatibility.forPhone(flat, emptySet())
        assertEquals(legacyFlat.detectorFingerprint(), future.detectorFingerprint())
    }

    @Test
    fun unregisteredExerciseNamesNeverGrantAutomaticMeasurement() {
        listOf("unregistered_spider_curl" to "덤벨 스파이더 컬", "one_arm_row" to "원암 로우",
            "cable_lateral_raise" to "케이블 레터럴 레이즈", "custom_exercise" to "새 사용자 운동")
            .forEach { (id, name) ->
                assertEquals(TrackingMode.MANUAL_REQUIRED, ExerciseTrackingProfiles.resolve(id, name).mode)
            }
    }

    @Test
    fun machineLowerBodyTermsWinBeforePressAndCurlInference() {
        listOf(
            "hack_leg_press" to "핵 레그 프레스",
            "lying_leg_curl" to "라잉 레그 컬",
        ).forEach { (id, name) ->
            val profile = ExerciseTrackingProfiles.resolve(id, name)
            assertEquals(TrackingMode.MANUAL_REQUIRED, profile.mode, id)
            assertEquals(MotionFamily.UNOBSERVABLE_MANUAL, profile.family, id)
        }
    }

    @Test
    fun lowerBodyWristOnlyExercisesAreNeverConfidentlyAutoCounted() {
        val profile = ExerciseTrackingProfiles.resolve("leg_press", "머신 레그 프레스")
        assertEquals(TrackingMode.MANUAL_REQUIRED, profile.mode)

        val records = listOf(
            SensorCaptureRecord(SensorSample(1L, 0f, 0f, 9.8f, 1f, 0f, 0f)),
            SensorCaptureRecord(SensorSample(2L, 0f, 0f, 9.8f, 2f, 0f, 0f)),
            SensorCaptureRecord(SensorSample(3L, 0f, 0f, 9.8f, 1f, 0f, 0f)),
        )
        val output = PhoneRepAnalyzer.analyze(
            SensorCaptureDocument(SensorCaptureFormat.FORMAT_VERSION, 20.0, records),
            "leg_press",
            "머신 레그 프레스",
            watchDetectedReps = 12,
        )
        assertEquals(RepSource.MANUAL, output.result.repSource)
        assertNull(output.result.watchDetectedReps)
        assertNull(output.result.phoneReanalyzedReps)
        assertNull(output.result.confirmedReps)
        assertEquals(CapabilityTier.D_MANUAL_REQUIRED, output.result.capabilityTier)
        assertEquals(null, output.result.repConfidence)
        assertEquals(null, output.result.wristMotionSpeed)
        assertEquals(null, output.result.wristMotionRange)
        assertEquals(null, output.result.tempoConsistency)
    }

    @Test
    fun pulldownProfileCountsOnlyCompletedPullAndReturnCycles() {
        val records = buildList {
            var timestamp = 0L
            repeat(3) { rep ->
                repeat(20) { index ->
                    add(SensorCaptureRecord(SensorSample(timestamp, 0f, 0f, 9.8f, (0.7f + index / 100f), 0f, 0f), 120 + rep))
                    timestamp += 50_000_000L
                }
                repeat(20) {
                    add(SensorCaptureRecord(SensorSample(timestamp, 0f, 0f, 9.8f, 0f, 0f, 0f), 118))
                    timestamp += 50_000_000L
                }
                repeat(20) { index ->
                    add(SensorCaptureRecord(SensorSample(timestamp, 0f, 0f, 9.8f, -(0.7f + index / 100f), 0f, 0f), 120 + rep))
                    timestamp += 50_000_000L
                }
                repeat(20) {
                    add(SensorCaptureRecord(SensorSample(timestamp, 0f, 0f, 9.8f, 0f, 0f, 0f), 118))
                    timestamp += 50_000_000L
                }
            }
        }
        val output = PhoneRepAnalyzer.analyze(
            SensorCaptureDocument(SensorCaptureFormat.FORMAT_VERSION, 20.0, records),
            "lat_pull_down",
            "랫 풀다운",
            watchDetectedReps = 3,
        )
        assertEquals(3, output.result.phoneReanalyzedReps)
        assertEquals(3, output.events.size)
        assertEquals("pull-return-family-v14", output.result.algorithmVersion)
        assertEquals(CapabilityTier.B_AUTO_COUNT_LIMITED_METRICS, output.result.capabilityTier)
        assertTrue(output.result.signalQuality != null)
    }

    private data class DetectorFingerprint(
        val algorithmId: String,
        val signal: TrackingSignal,
        val minimumRepMs: Long,
        val maximumRepMs: Long,
        val minimumSeparationMs: Long,
        val minimumRelativeRom: Double,
        val minimumFeatureRate: Double,
        val minimumLobeDisplacement: Double,
        val minimumLobeMs: Long,
        val maximumLobeMs: Long,
        val minimumTrajectorySpread: Double,
    )

    private fun ExerciseTrackingProfile.detectorFingerprint() = DetectorFingerprint(
        id, signal, minimumRepMs, maximumRepMs, minimumSeparationMs,
        minimumRelativeRom, minimumFeatureRate, minimumLobeDisplacement,
        minimumLobeMs, maximumLobeMs, minimumTrajectorySpread,
    )
}
