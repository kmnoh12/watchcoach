package dev.kyungmin.watchcoach.core

import kotlin.math.sqrt

/** A quiet start at the bar or a completed return can establish the working gravity. */
internal class PreparedPullUpHang(quietRate: Double) {
    enum class Observation { UNCHANGED, SETTLING, ANCHORED }

    private val hold = StartPoseStabilityGate(StartPoseGateConfig(
        stableDurationMs = 100,
        maxGyroMagnitude = quietRate,
        maxOrientationDrift = .1221, // 7 degrees as a unit-vector chord
        maxSampleGapMs = 150,
        requireSetupMotion = false,
    ))
    private var prepared = false
    private var canLearnFromStillness = false

    fun prepare() {
        hold.reset()
        prepared = true
        canLearnFromStillness = true
    }

    fun reset() {
        hold.reset()
        prepared = false
        canLearnFromStillness = false
    }

    fun interrupt(strokeInProgress: Boolean) {
        hold.reset()
        if (strokeInProgress) canLearnFromStillness = false
    }

    fun observe(sample: SensorSample, hang: DoubleArray, strokeInProgress: Boolean): Observation {
        if (strokeInProgress) canLearnFromStillness = false
        if (!canLearnFromStillness) return Observation.UNCHANGED
        val x = sample.accelerationX.toDouble()
        val y = sample.accelerationY.toDouble()
        val z = sample.accelerationZ.toDouble()
        val magnitude = sqrt(x * x + y * y + z * z)
        val dot = x * hang[0] + y * hang[1] + z * hang[2]
        if (magnitude !in 6.0..14.0 || dot >= .992546 * magnitude * sqrt(hang.sumOf { it * it })) {
            hold.reset()
            return Observation.UNCHANGED
        }
        val observation = hold.observe(sample)
        if (!observation.stable) {
            canLearnFromStillness = false
            return Observation.UNCHANGED
        }
        if (!observation.ready) return Observation.SETTLING
        rememberReturn(sample, hang)
        return Observation.ANCHORED
    }

    fun rememberReturn(sample: SensorSample?, hang: DoubleArray) {
        if (!prepared) return
        if (sample != null) {
            val x = sample.accelerationX.toDouble()
            val y = sample.accelerationY.toDouble()
            val z = sample.accelerationZ.toDouble()
            if (sqrt(x * x + y * y + z * z) in 6.0..14.0) {
                hang[0] = x
                hang[1] = y
                hang[2] = z
            }
        }
        reset()
    }
}
