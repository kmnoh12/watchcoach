package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DetectorCompatibilityTest {
    /** Versioned changes only: the rest mark sits beside the version id and is checked in [RestCompressorTest]. */
    private val versionChanges = DetectorCompatibility.announced - DetectorCompatibility.REST_CHANGE -
        DetectorCompatibility.MOTION_AWARE_REST_CHANGE

    private val profiles = ExerciseCapabilityMatrix.standardExerciseIds().map { ExerciseTrackingProfiles.resolve(it) }

    /** Versions phones already read before they announced any change (0.2 builds up to 2026-12-23). Frozen: never add to it. */
    private val beforeAnnouncing = setOf(
        "arc-return-family-v2", "cycle-axis-return-family-v15", "cycle-axis-return-family-v16", "cycle-axis-return-family-v17",
        "cycle-axis-return-family-v18", "cycle-axis-return-family-v19", "flexion-extension-pose-v5", "forearm-rotation-family-v4",
        "machine-bench-press-v2", "machine-bench-press-v3", "manual-required-v3", "multi-axis-return-family-v4",
        "multi-axis-return-family-v5", "press-return-family-v8", "press-return-family-v9", "pull-return-family-v5",
        "pull-return-family-v7", "translation-press-return-family-v7", "vertical-press-return-family-v2",
    )

    @Test fun everyExerciseCanFallBackToAVersionOldPhonesRead() {
        for (profile in profiles) {
            val old = DetectorCompatibility.forPhone(profile, emptySet())
            assertTrue(old.id in beforeAnnouncing, "${profile.exerciseId} uses ${old.id}: add a DetectorCompatibility change for it")
            assertEquals(profile.copy(id = old.id), old)
            assertEquals(old, TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(old)))
            assertEquals(profile, DetectorCompatibility.forPhone(profile, versionChanges))
        }
    }

    @Test fun olderPhonesKeepTheirLungeRules() {
        val profile = ExerciseTrackingProfiles.resolve("reverse_lunge")
        val phone = DetectorCompatibility.announced - "slow-lunge-return"
        assertEquals("vertical-press-return-family-v6+rest1", DetectorCompatibility.forPhone(profile, phone).id)
        assertEquals("vertical-press-return-family-v2+rest1",
            DetectorCompatibility.forPhone(profile, phone - "lunge-walking-filter").id)
    }

    @Test fun olderPhonesKeepTheLyingExtensionReturn() {
        val profile = ExerciseTrackingProfiles.resolve("ez_lying_extension")
        val previous = DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced - "lying-extension-return")
        assertEquals("flexion-extension-pose-v9+rest1", previous.id)
        assertEquals("flexion-extension-pose-v10+rest1", DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced).id)
    }

    @Test fun olderPhonesKeepTheExtensionOpeningReversal() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_triceps_extension")
        val previous = DetectorCompatibility.forPhone(profile, versionChanges - "dumbbell-extension-return")
        assertEquals("cycle-axis-return-family-v38", previous.id)
        assertEquals("cycle-axis-return-family-v15", DetectorCompatibility.forPhone(profile, emptySet()).id)
    }

    @Test fun changesAreNamedOnceAndSafeOnTheWire() {
        val changes = DetectorCompatibility.CHANGES
        assertEquals(changes.size, versionChanges.size)
        assertTrue(changes.all { it.name.matches(Regex("[a-z0-9-]+")) && it.id != it.replaces })
    }

    @Test fun onlyRegisteredExercisesFallBack() {
        assertEquals(setOf("flat_bench", "smith_flat_bench_press", "smith_incline_bench_press", "flat_machine_bench_press", "push_up", "incline_push_up", "diamond_push_up", "decline_push_up",
            "machine_triceps_extension", "cable_pushdown", "rope_extension", "dumbbell_triceps_extension", "tate_press",
            "pull_up", "weighted_pull_up", "assisted_pull_up", "chin_up", "assisted_chin_up", "neutral_grip_pull_up",
            "seated_row", "cable_seated_row", "machine_row_plate", "high_row_machine", "one_arm_dumbbell_row", "bent_over_dumbbell_row", "rack_pull",
            "rope_hammer_curl", "single_arm_cable_seated_row", "seated_cable_row_close", "single_arm_dumbbell_lateral_raise",
            "dumbbell_lateral_raise", "incline_bench", "decline_barbell_bench_press", "lat_pull_down",
            "machine_pulldown_plate", "machine_fly", "machine_shoulder_press", "machine_shoulder_press_plate",
            "dumbbell_shoulder_press", "smith_shoulder_press", "chest_press", "machine_chest_press_plate",
            "machine_lateral_raise", "one_arm_cable_lateral", "straight_arm_pulldown",
            "crossover_reverse_fly", "single_arm_cable_reverse_fly", "machine_reverse_fly", "machine_dip", "one_arm_lat_pull_down",
            "reverse_lunge", "lateral_lunge", "curtsy_lunge", "walking_lunge_dumbbell", "walking_lunge_barbell", "thruster") +
            ProfiledMotionRepDetector.REVOTED_PULLDOWNS + DetectorCompatibility.tempoChanges.flatMap { it.exercises } +
            profiles.filter { it.id in setOf("flexion-extension-pose-v8", "flexion-extension-pose-v9", "flexion-extension-pose-v10") }.map { it.exerciseId },
            profiles.filter { DetectorCompatibility.forPhone(it, setOf("something-newer")).id != it.id }.map { it.exerciseId }.toSet())
    }

    @Test fun recoveryFallsBackToThePreviousPoseRulesForEachExercise() {
        val beforeCountedStart = versionChanges - "pushdown-rep-duration" - "counted-start-pose" - "additional-counted-start-poses"
        val older = beforeCountedStart.filterNot { it.startsWith("recover-") }.toSet()
        for ((exercise, version) in mapOf("barbell_biceps_curl" to 5, "cable_overhead_extension" to 5,
            "cable_pushdown" to 6, "machine_triceps_extension" to 6, "rope_extension" to 6, "rope_hammer_curl" to 7)) {
            val profile = ExerciseTrackingProfiles.resolve(exercise)
            assertEquals("flexion-extension-pose-v8", DetectorCompatibility.forPhone(profile, beforeCountedStart).id)
            assertEquals("flexion-extension-pose-v$version", DetectorCompatibility.forPhone(profile, older).id)
        }
    }

    @Test fun theFirstCountedStartPhoneOnlyKnowsTheOriginalExercises() {
        val phone = versionChanges - "additional-counted-start-poses" - "lying-extension-return"
        for (exercise in listOf("barbell_biceps_curl", "preacher_curl", "incline_curl", "dumbbell_curl", "rope_extension", "ez_lying_extension")) {
            val profile = ExerciseTrackingProfiles.resolve(exercise)
            assertEquals("flexion-extension-pose-v8", DetectorCompatibility.forPhone(profile, phone).id, exercise)
        }
        val original = ExerciseTrackingProfiles.resolve("ez_biceps_curl")
        assertEquals("flexion-extension-pose-v9", DetectorCompatibility.forPhone(original, phone).id)
    }

    /** Two branches gave v20 to different exercises, and one exercise can change twice between phone updates. */
    @Test fun changesSharingAVersionIdAndChainedChangesStaySeparate() {
        val changes = listOf(
            DetectorCompatibility.Change("hang", "v20", "v15", setOf("pull_up")),
            DetectorCompatibility.Change("raise", "v20", "v19", setOf("dumbbell_lateral_raise")),
            DetectorCompatibility.Change("curl-a", "v6", "v5", setOf("rope_hammer_curl")),
            DetectorCompatibility.Change("curl-b", "v7", "v6", setOf("rope_hammer_curl")),
        )
        fun id(exercise: String, current: String, vararg knows: String) =
            DetectorCompatibility.forPhone(ExerciseTrackingProfiles.resolve(exercise).copy(id = current), knows.toSet(), changes).id
        assertEquals("v20", id("pull_up", "v20", "hang"))
        assertEquals("v15", id("pull_up", "v20", "raise"))
        assertEquals("v19", id("dumbbell_lateral_raise", "v20", "hang"))
        assertEquals("v5", id("rope_hammer_curl", "v7"))
        assertEquals("v6", id("rope_hammer_curl", "v7", "curl-a"))
        assertEquals("v7", id("rope_hammer_curl", "v7", "curl-a", "curl-b"))
        assertEquals("v20", id("machine_fly", "v20"))
    }

    @Test fun heartbeatCarriesTheChangesWithoutDisturbingOlderReaders() {
        val new = WearSync.heartbeat("phone", compactRest = true, detectors = setOf("b", "a"))
        assertTrue(WearSync.supportsCompactRest(new), "field 3 is what an older watch reads")
        assertEquals(setOf("a", "b"), WearSync.phoneDetectors(new))
        assertEquals(setOf("a"), WearSync.phoneDetectors(WearSync.heartbeat("phone", detectors = setOf("a"))))
        assertEquals(emptySet(), WearSync.phoneDetectors(WearSync.heartbeat("phone", compactRest = true)))
        assertNull(WearSync.phoneDetectors(WearSync.heartbeat("watch")))
    }
}
