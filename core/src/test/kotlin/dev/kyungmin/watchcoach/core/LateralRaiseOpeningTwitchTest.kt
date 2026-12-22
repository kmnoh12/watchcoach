package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LateralRaiseOpeningTwitchTest {
    @Test
    fun openingTwitchDoesNotCountBeforeTheFirstLiftAndReturn() {
        for (id in listOf("dumbbell_lateral_raise", "single_arm_dumbbell_lateral_raise")) checkOpening(id)
    }

    private fun checkOpening(id: String) {
        val capture = SensorCaptureFormat.read(
            checkNotNull(javaClass.getResourceAsStream("/captures/lateral-raise-opening-twitch.kcs"))
        )
        val samples = capture.records.map(SensorRecordQuality::forCounting)
        val first = samples.first()
        val profile = ExerciseTrackingProfiles.resolve(id)
        val detector = ProfiledMotionRepDetector(profile)
        // Workout exports start after the ready buzz. Recreate a valid still hold with a
        // brief wrist shift at the end; the recording supplies every counting sample.
        val preparation = (61 downTo 1).map { step ->
            first.copy(
                timestampNs = first.timestampNs - step * 20_000_000L,
                gyroscopeX = if (step <= 10) -0.55f else 0f,
                gyroscopeY = 0f,
                gyroscopeZ = 0f,
            )
        }
        val gate = StartPoseStabilityGate(StartPoseGateConfig.forProfile(profile).copy(
            requireSetupMotion = false,
            stableDurationMs = StartPoseGateConfig.WORKOUT_HOLD_MS,
        ))
        assertTrue(preparation.map { gate.observe(it) }.last().ready)

        detector.beginCounting()
        detector.prime(preparation)
        val events = samples.mapNotNull { detector.add(it) }
        // The watch reported 16. The first real return peak is around 2.44 s;
        // all 15 repetitions must arrive via the streaming path.
        val firstPeakMs = (events.first().endTimestampNs - first.timestampNs) / 1_000_000L
        assertTrue(firstPeakMs in 2_300L..2_600L, "first counted peak at ${firstPeakMs} ms")
        assertEquals(15, events.size)
    }
}
