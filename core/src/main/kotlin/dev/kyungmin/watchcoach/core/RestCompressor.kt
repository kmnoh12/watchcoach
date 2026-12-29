package dev.kyungmin.watchcoach.core

import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Takes a mid-set rest out of the detector's clock.
 *
 * A lifter who stops in the middle of a set to catch a breath (3-8 s, wrist still, pose held) made many
 * detectors see one very long repetition: past its maximum duration, past its timeouts, with half-reps dropped. Instead
 * of teaching each detector about rests, the detector is fed a clock on which the rest lasts only [keepNs]:
 * samples of a still stretch beyond that are not delivered, and every later sample is shifted back by what was
 * left out. Rests shorter than [keepNs] and everything before the first motion pass through untouched, so
 * a set without a still stretch that long is delivered sample for sample as it was.
 *
 * Outputs of the detector (event times, candidate start, last motion) are in the shifted clock; [toReal] turns them
 * back into the watch's monotonic time, and [toShifted] turns a "now" from the outside world into the shifted clock.
 * While a rest is still going on nothing is committed yet, so [toShifted] of "now" keeps running in real time and
 * time-based set-end rules see the true stillness.
 */
internal class RestCompressor(
    /** Longer than the hold at the top or bottom of a slow repetition, shorter than a breather. */
    private val keepNs: Long = 1_200_000_000L,
) {
    /** Rests are left out only once the set has its first counted rep: waiting to start is not a mid-set rest. */
    var armed = false
    companion object {
        const val STILL_GYRO = 0.15
        const val STILL_ACCEL = 0.25
        private const val FAST_ACCEL_TAU_S = 0.20
        private const val MAX_SAMPLE_GAP_NS = 450_000_000L
    }

    private var lastNs = Long.MIN_VALUE
    private var accelInit = false
    private val fastAccel = DoubleArray(3)
    private var stillStartNs = Long.MIN_VALUE
    private var motionSeen = false
    private var lastFedNs = Long.MIN_VALUE
    private var dropping = false
    private var offsetNs = 0L
    private val segmentStart = ArrayList<Long>()
    private val segmentOffset = ArrayList<Long>()

    fun reset() {
        lastNs = Long.MIN_VALUE
        accelInit = false
        fastAccel.fill(0.0)
        stillStartNs = Long.MIN_VALUE
        motionSeen = false
        armed = false
        lastFedNs = Long.MIN_VALUE
        dropping = false
        offsetNs = 0L
        segmentStart.clear()
        segmentOffset.clear()
    }

    /** The sample as the detector should see it, or null while it sits inside a left-out rest. */
    fun map(sample: SensorSample, stillAccel: Double = STILL_ACCEL): SensorSample? {
        val t = sample.timestampNs
        val ax = sample.accelerationX.toDouble()
        val ay = sample.accelerationY.toDouble()
        val az = sample.accelerationZ.toDouble()
        val gx = sample.gyroscopeX.toDouble()
        val gy = sample.gyroscopeY.toDouble()
        val gz = sample.gyroscopeZ.toDouble()
        val valid = t >= 0L && sample.sensorAccuracy != 0 &&
            ax.isFinite() && ay.isFinite() && az.isFinite() && gx.isFinite() && gy.isFinite() && gz.isFinite()
        if (!valid || lastNs == Long.MIN_VALUE || t <= lastNs) {
            if (valid && lastNs == Long.MIN_VALUE) {
                lastNs = t
                fastAccel[0] = ax; fastAccel[1] = ay; fastAccel[2] = az; accelInit = true
            }
            // Anything unusual is not a rest: hand it on as is (shifted) and let the detector decide.
            if (!valid) stillStartNs = Long.MIN_VALUE
            if (dropping) commit(lastNs, t)
            lastFedNs = t
            return shifted(sample)
        }
        val dtNs = t - lastNs
        val previousNs = lastNs
        lastNs = t
        val alpha = 1.0 - exp(-(dtNs.coerceAtMost(MAX_SAMPLE_GAP_NS) / 1e9) / FAST_ACCEL_TAU_S)
        val dx = ax - fastAccel[0]
        val dy = ay - fastAccel[1]
        val dz = az - fastAccel[2]
        val accelDeviation = sqrt(dx * dx + dy * dy + dz * dz)
        fastAccel[0] += dx * alpha; fastAccel[1] += dy * alpha; fastAccel[2] += dz * alpha
        val still = dtNs <= MAX_SAMPLE_GAP_NS && sqrt(gx * gx + gy * gy + gz * gz) < STILL_GYRO && accelDeviation < stillAccel
        if (!still) {
            if (dropping) commit(previousNs, t)
            stillStartNs = Long.MIN_VALUE
            motionSeen = true
            lastFedNs = t
            return shifted(sample)
        }
        if (stillStartNs == Long.MIN_VALUE) stillStartNs = previousNs
        if (!armed || !motionSeen || t - stillStartNs < keepNs) {
            lastFedNs = t
            return shifted(sample)
        }
        dropping = true
        return null
    }

    // The last delivered sample and the dropped one right before [resumeNs] are one sample period apart in the shifted clock.
    private fun commit(previousNs: Long, resumeNs: Long = previousNs) {
        if (!dropping) return
        dropping = false
        offsetNs += previousNs - lastFedNs
        segmentStart += resumeNs - offsetNs
        segmentOffset += offsetNs
    }

    private fun shifted(sample: SensorSample): SensorSample =
        if (offsetNs == 0L) sample else sample.copy(timestampNs = sample.timestampNs - offsetNs)

    /** An outside time (monotonic) on the detector's clock. */
    fun toShifted(realNs: Long): Long = realNs - offsetNs

    /** A time on the detector's clock back as the watch's monotonic time; 0 stays 0 (not set). */
    fun toReal(shiftedNs: Long): Long {
        if (shiftedNs == 0L) return 0L
        var i = segmentStart.size - 1
        while (i >= 0) {
            if (shiftedNs >= segmentStart[i]) return shiftedNs + segmentOffset[i]
            i--
        }
        return shiftedNs
    }
}
