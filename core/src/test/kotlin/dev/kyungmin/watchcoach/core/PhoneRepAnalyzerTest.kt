package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PhoneRepAnalyzerTest {
    @Test
    fun verticalPressReplayExcludesSmallStrokesFromCountsAndMetrics() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_shoulder_press")
            .copy(id = "vertical-press-return-family-v1")
        val records = buildList {
            fun stroke(distance: Double) {
                repeat(55) { i ->
                    val acceleration = distance * 2 * kotlin.math.PI / (1.1 * 1.1) * kotlin.math.sin(2 * kotlin.math.PI * i / 55)
                    add(SensorCaptureRecord(SensorSample(size * 20_000_000L, 0f, 0f, (9.80665 + acceleration).toFloat(), 0f, 0f, 0f, 3)))
                }
            }
            stroke(0.0)
            stroke(0.12)
            stroke(-0.12)
            stroke(0.0)
            stroke(0.40)
            stroke(-0.40)
            stroke(0.0)
        }
        val detector = ProfiledMotionRepDetector(profile)
        val candidates = records.mapNotNull { detector.add(it.sample) }
        assertEquals(listOf(false, true), candidates.map(VerticalRepAmplitude::accepts))
        val replay = PhoneRepAnalyzer.analyze(SensorCaptureDocument(2, 50.0, records), profile, 1)
        assertEquals(1, replay.result.phoneReanalyzedReps)
        assertEquals(candidates.last().endTimestampNs, replay.events.single().endTimestampNs)
    }

    @Test
    fun zeroWatchCountNeedsMotionInsideTheDetectedCycle() {
        val profile = ExerciseTrackingProfiles.resolve("crossover_reverse_fly")
        fun replay(rate: Float, watch: Int, acceleration: Float = 0f): SetAnalysisResult {
            val records = (0..250).map { i ->
                val speed = when (i) {
                    in 50..89 -> rate
                    in 90..129 -> -rate
                    else -> 0f
                }
                val vertical = 9.8f + acceleration * kotlin.math.sign(speed)
                SensorCaptureRecord(SensorSample(i * 20_000_000L, 0f, 0f, vertical, speed, 0f, 0f, 3))
            }
            return PhoneRepAnalyzer.analyze(SensorCaptureDocument(2, 50.0, records), profile, watch).result
        }

        val quiet = replay(0.2f, 0)
        assertEquals(1, quiet.phoneReanalyzedReps)
        assertEquals(null, quiet.confirmedReps)
        // Settling the hands on the grips is above the activity floor but weaker than any recorded set.
        val settling = replay(0.5f, 0)
        assertEquals(1, settling.phoneReanalyzedReps)
        assertEquals(null, settling.confirmedReps)
        assertEquals(1, replay(1.2f, 0).confirmedReps)
        assertEquals(1, replay(0.2f, 0, acceleration = 1f).confirmedReps)
        assertEquals(1, replay(0.2f, 1).confirmedReps)
    }

    @Test
    fun refusesUnqualifiedGenericMotionInsteadOfFabricatingReps() {
        val records = buildList {
            var timestamp = 0L
            repeat(3) { rep ->
                repeat(20) { index ->
                    add(SensorCaptureRecord(
                        SensorSample(
                            timestampNs = timestamp,
                            accelerationX = 0f,
                            accelerationY = 0f,
                            accelerationZ = 9.8f,
                            gyroscopeX = (0.8f + index / 100f),
                            gyroscopeY = 0f,
                            gyroscopeZ = 0f,
                        ),
                        heartRateBpm = 120 + rep,
                    ))
                    timestamp += 50_000_000L
                }
                repeat(10) {
                    add(SensorCaptureRecord(
                        SensorSample(timestamp, 0f, 0f, 9.8f, 0f, 0f, 0f),
                        heartRateBpm = 118,
                    ))
                    timestamp += 50_000_000L
                }
            }
        }
        val output = PhoneRepAnalyzer.analyze(
            SensorCaptureDocument(SensorCaptureFormat.FORMAT_VERSION, 20.0, records),
            watchDetectedReps = 4,
        )
        assertEquals(null, output.result.watchDetectedReps)
        assertEquals(null, output.result.phoneReanalyzedReps)
        assertTrue(output.events.isEmpty())
        assertEquals(0.0, output.result.analysisConfidence)
        assertEquals(RepSource.MANUAL, output.result.repSource)
        assertEquals(TrackingMode.MANUAL_REQUIRED, output.result.trackingMode)
        assertEquals(CapabilityTier.D_MANUAL_REQUIRED, output.result.capabilityTier)
        assertEquals(null, output.result.repConfidence)
        assertEquals(null, output.result.wristMotionSpeed)
        assertEquals(null, output.result.wristMotionRange)
        assertEquals(null, output.result.tempoConsistency)
    }
}
