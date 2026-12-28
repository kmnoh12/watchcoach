package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Flexion/extension counter: leave the starting wrist tilt, then return to it.
 * Uses gravity-relative tilt only; it does not reconstruct a 3D path or joint angle.
 * 60° departure / 20° return are provisional motion hysteresis, not form criteria.
 */
internal class ReturnToPoseRepDetector(
    private val minimumRepMs: Long,
    /** Compare elevation from the forearm Y axis so pronation/supination around Y does not mask return to the starting angle. */
    private val pronationInvariant: Boolean = false,
    private val relativeRopeCurl: Boolean = false,
    private val allowShallowRopeCurl: Boolean = false,
    /**
     * Flexion-extension v6: a deep rep may stop short of the starting pose. On the pin triceps machine (2026-12-22)
     * the reps swing about 130° and several returns turned around 24-31° from the start, so the fixed 20° never
     * closed them and two reps merged into one. Such a return counts once it has stopped, see [closeShortReturn].
     */
    private val countShortReturns: Boolean = false,
    private val recoverBottom: Boolean = false,
    /** How far from the starting tilt a rep has to go. */
    private val departureTilt: Double = DEPARTURE_TILT,
    private val returnTilt: Double = RETURN_TILT,
    private val maximumRepMs: Long = Long.MAX_VALUE,
) {
    private val filtered = DoubleArray(3)
    private val baselineSum = DoubleArray(3)
    private var baselineCount = 0
    private var baseline: DoubleArray? = null
    private var recovery: BottomRecovery? = null
    private var recoveredSwing = 0.0
    private var lastTimestampNs = 0L
    private var invalidGravitySinceNs = 0L
    private var waitForBottom = false
    /** The open departure went as far as a rep. */
    var departed = false
        private set
    private var startNs = 0L
    private var peakNs = 0L
    private var previousRepTilt = 0.0
    private var peakTilt = 0.0
    private var peakGyro = 0.0
    // Online 3D dominant rotation axis (SO(3)-invariant) learned from the set's own gyro covariance.
    // Projecting gravity perpendicular to this axis cancels cos(flare) shrinkage and out-of-plane
    // elbow-flare / grip-shift offsets without needing per-variant axes or thresholds.
    private val gyroCov = DoubleArray(9)
    private val rotationAxis = DoubleArray(3)
    private var axisReady = false
    /** Lowest tilt since the peak (to within [SHORT_RETURN_STILL]), and when it was reached. */
    private var troughTilt = 0.0
    private var troughNs = 0L
    /** Furthest this cycle's gravity tilt strayed from its projection onto the set's own swing plane. */
    private var offPlane = 0.0
    /** Tilt where the last short return ended: the next rep is measured from there until the starting pose is reached. */
    private var restTilt = 0.0

    /** True when the latest event is a short return, reported after its stop was observed rather than on the way back. */
    var lastReturnWasShort = false
        private set

    val candidateStartNs: Long? get() = startNs.takeIf { it > 0L }

    fun reset() {
        previousRepTilt = 0.0
        baseline = null
        recovery = null
        recoveredSwing = 0.0
        baselineCount = 0
        baselineSum.fill(0.0)
        lastTimestampNs = 0L
        invalidGravitySinceNs = 0L
        waitForBottom = false
        gyroCov.fill(0.0)
        rotationAxis.fill(0.0)
        axisReady = false
        lastReturnWasShort = false
        resetCycle()
    }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        val t = sample.timestampNs
        val values = doubleArrayOf(sample.accelerationX.toDouble(), sample.accelerationY.toDouble(), sample.accelerationZ.toDouble())
        val gyro = doubleArrayOf(sample.gyroscopeX.toDouble(), sample.gyroscopeY.toDouble(), sample.gyroscopeZ.toDouble())
        if (t <= 0L || sample.sensorAccuracy == 0 || values.any { !it.isFinite() } || gyro.any { !it.isFinite() }) {
            resetCycle(); waitForBottom = true
            return null
        }
        if (lastTimestampNs != 0L && t <= lastTimestampNs) {
            resetCycle(); waitForBottom = true
            return null
        }
        val dt = if (lastTimestampNs == 0L) 0.0 else (t - lastTimestampNs) / 1e9
        lastTimestampNs = t
        if (baseline == null) {
            val norm = norm(values)
            if (norm !in 6.0..14.0) return null
            for (axis in 0..2) baselineSum[axis] += values[axis]
            if (++baselineCount < BASELINE_SAMPLES) return null
            for (axis in 0..2) filtered[axis] = baselineSum[axis] / baselineCount
            val mean = norm(filtered)
            baseline = DoubleArray(3) { filtered[it] / mean }
            if (recoverBottom) {
                // Before the first usable pose there is no swing to interrupt.
                waitForBottom = false
                recovery = BottomRecovery(baseline!!)
            }
            return null
        }
        if (dt > 0.45) {
            resetCycle(); waitForBottom = true
            values.copyInto(filtered)
        } else {
            val alpha = 1.0 - exp(-dt / 0.15)
            for (axis in 0..2) filtered[axis] += alpha * (values[axis] - filtered[axis])
        }
        val magnitude = norm(filtered)
        if (magnitude !in 6.0..14.0) {
            // Tolerate brief dynamic acceleration, but do not bridge a sustained
            // loss of the gravity estimate. Match the existing 450ms sample-gap boundary.
            if (invalidGravitySinceNs == 0L) invalidGravitySinceNs = t
            if (t - invalidGravitySinceNs >= 450_000_000L) {
                resetCycle()
                waitForBottom = true
                return null
            }
            if (!pronationInvariant || magnitude < 1.5) return null
        } else {
            invalidGravitySinceNs = 0L
        }
        val reference = baseline!!
        val gyroRate = norm(gyro)
        if (!pronationInvariant && dt > 0.0 && dt <= 0.45 && gyroRate > AXIS_GYRO_FLOOR) {
            val mem = 1.0 - exp(-dt / AXIS_MEMORY_TAU_S)
            for (r in 0..2) {
                for (c in 0..2) {
                    gyroCov[r * 3 + c] = gyroCov[r * 3 + c] * (1.0 - mem) + gyro[r] * gyro[c] * mem
                }
            }
            if (!axisReady) {
                for (c in 0..2) rotationAxis[c] = gyro[c] / gyroRate
                axisReady = true
            } else {
                repeat(2) {
                    val nx = gyroCov[0] * rotationAxis[0] + gyroCov[1] * rotationAxis[1] + gyroCov[2] * rotationAxis[2]
                    val ny = gyroCov[3] * rotationAxis[0] + gyroCov[4] * rotationAxis[1] + gyroCov[5] * rotationAxis[2]
                    val nz = gyroCov[6] * rotationAxis[0] + gyroCov[7] * rotationAxis[1] + gyroCov[8] * rotationAxis[2]
                    val nn = sqrt(nx * nx + ny * ny + nz * nz)
                    if (nn > 1e-9) {
                        rotationAxis[0] = nx / nn
                        rotationAxis[1] = ny / nn
                        rotationAxis[2] = nz / nn
                    }
                }
            }
        }
        var stray = 0.0
        val tilt = if (pronationInvariant) {
            val uY = (filtered[1] / magnitude).coerceIn(-1.0, 1.0)
            val uR = sqrt((1.0 - uY * uY).coerceAtLeast(0.0))
            val bY = reference[1].coerceIn(-1.0, 1.0)
            val bR = sqrt((1.0 - bY * bY).coerceAtLeast(0.0))
            acos((uY * bY + uR * bR).coerceIn(-1.0, 1.0))
        } else {
            val ux = filtered[0] / magnitude
            val uy = filtered[1] / magnitude
            val uz = filtered[2] / magnitude
            val rawTilt = acos((ux * reference[0] + uy * reference[1] + uz * reference[2]).coerceIn(-1.0, 1.0))
            projectedTilt(reference, ux, uy, uz, rawTilt).also { stray = abs(rawTilt - it) }
        }
        if (waitForBottom) {
            recovery = null
            if (tilt <= RETURN_TILT) waitForBottom = false
            return null
        }
        recovery?.observe(filtered, magnitude, gyroRate)?.let { swing ->
            val bottom = swing.bottom
            val peak = swing.peak
            baseline = bottom
            // Apply the rack guard in the same swing plane as the rep counter.
            recoveredSwing = projectedTilt(bottom, peak[0], peak[1], peak[2], swing.span)
            recovery = null
            resetCycle()
            return null
        }
        if (tilt > restTilt + returnTilt && startNs == 0L) startNs = t
        if (tilt > peakTilt) { peakTilt = tilt; peakNs = t; troughTilt = tilt; troughNs = t }
        if (tilt < troughTilt - SHORT_RETURN_STILL) { troughTilt = tilt; troughNs = t }
        peakGyro = max(peakGyro, norm(gyro))
        if (startNs != 0L) offPlane = max(offPlane, stray)
        if (tilt >= max(departureTilt, restTilt + departureTilt - RETURN_TILT)) departed = true
        if (tilt > returnTilt) return if (countShortReturns) closeShortReturn(t) else null

        val durationMs = if (startNs == 0L) 0L else (t - startNs) / 1_000_000L
        // v7: a small rope arc must still resemble the previous completed rep.
        // The first has no reference. Only a full return can update it.
        val shallowCurl = peakTilt >= PI / 4 && when {
            relativeRopeCurl -> durationMs >= 650L && peakTilt >= previousRepTilt * 0.75
            allowShallowRopeCurl -> durationMs >= 2 * minimumRepMs // frozen v6
            else -> false
        }
        val event = if ((departed || shallowCurl) && durationMs in minimumRepMs..maximumRepMs && withinRecoveredSwing()) {
            ProfiledMotionRepEvent(startNs, peakNs, t, durationMs, peakGyro, peakTilt * 2.0, 0.0,
                // Internal excursion score only; this is not an accuracy probability.
                (peakTilt / (PI / 2)).coerceIn(0.0, 1.0))
        } else null
        if (event != null && relativeRopeCurl) previousRepTilt = peakTilt
        if (event != null) recovery = null
        lastReturnWasShort = false
        resetCycle()
        return event
    }

    /**
     * The 60°/20° hysteresis asks the smallest accepted rep to come back two thirds of its swing. A deeper rep that
     * came back the same share and then got no closer for [SHORT_RETURN_SETTLE_NS] (it turned around or it rests
     * there) has ended too. A return still on its way down keeps the ordinary 20° crossing and its timing.
     *
     * Putting the handle down or turning the wrist can also come two thirds of the way back, but it leaves the plane the
     * set swings in. On the recorded sets up to 2026-12-22 the real short returns strayed up to 25° from it (all but one
     * rep at most 21°) and 99% of 922 ordinary reps at most 17°; the handling motions that came back this far strayed
     * 28° or more, except one slow in-plane one at 17°. The margin is thin, so this guard supports the short exercise
     * list that uses short returns; it does not replace it. A refused return merges with the next rep, as before v6.
     */
    private fun closeShortReturn(t: Long): ProfiledMotionRepEvent? {
        if (offPlane > SHORT_RETURN_MAX_OFF_PLANE || !withinRecoveredSwing()) return null
        if (!departed || troughTilt > peakTilt * RETURN_TILT / departureTilt || t - troughNs < SHORT_RETURN_SETTLE_NS) return null
        val durationMs = (troughNs - startNs) / 1_000_000L
        if (startNs == 0L || durationMs !in minimumRepMs..maximumRepMs) return null
        val event = ProfiledMotionRepEvent(startNs, peakNs, troughNs, durationMs, peakGyro, peakTilt * 2.0, 0.0,
            (peakTilt / (PI / 2)).coerceIn(0.0, 1.0))
        val rest = troughTilt
        recovery = null
        resetCycle()
        restTilt = rest
        lastReturnWasShort = true
        return event
    }

    private fun resetCycle() {
        troughTilt = 0.0; troughNs = 0L; restTilt = 0.0; offPlane = 0.0
        departed = false; startNs = 0L; peakNs = 0L; peakTilt = 0.0; peakGyro = 0.0
    }

    private fun projectedTilt(reference: DoubleArray, ux: Double, uy: Double, uz: Double, rawTilt: Double): Double {
        if (!axisReady) return rawTilt
        val ax = rotationAxis[0]; val ay = rotationAxis[1]; val az = rotationAxis[2]
        val uDot = ux * ax + uy * ay + uz * az
        val rDot = reference[0] * ax + reference[1] * ay + reference[2] * az
        val upx = ux - uDot * ax; val upy = uy - uDot * ay; val upz = uz - uDot * az
        val rpx = reference[0] - rDot * ax; val rpy = reference[1] - rDot * ay; val rpz = reference[2] - rDot * az
        val upn = sqrt(upx * upx + upy * upy + upz * upz)
        val rpn = sqrt(rpx * rpx + rpy * rpy + rpz * rpz)
        if (upn < MIN_PLANE_PROJECTION || rpn < MIN_PLANE_PROJECTION) return rawTilt
        val projTilt = acos(((upx * rpx + upy * rpy + upz * rpz) / (upn * rpn)).coerceIn(-1.0, 1.0))
        return minOf(projTilt, rawTilt * MAX_PROJECTION_GAIN)
    }

    private fun norm(v: DoubleArray) = sqrt(v.sumOf { it * it })

    // After a recovery there is less evidence for the correct bottom. A much larger
    // excursion (e.g. lowering an overhead cable to the rack) cannot close a rep.
    private fun withinRecoveredSwing() = recoveredSwing == 0.0 || peakTilt <= 1.5 * recoveredSwing

    /**
     * A misplaced ready pose can hide every return. Look for two matching turnarounds at
     * each end of the swing, using the angle between poses rather than distance to the
     * ready pose. Only the nearer end can become the bottom. Never count the evidence
     * used to move the reference, or move it after a normal rep (e.g. while racking).
     */
    private class BottomRecovery(private val ready: DoubleArray) {
        private val turns = ArrayDeque<DoubleArray>()
        private var origin = ready
        private var farthest = ready
        private var travel = 0.0
        private var peakRate = 0.0

        class Swing(val bottom: DoubleArray, val peak: DoubleArray, val span: Double)

        fun observe(gravity: DoubleArray, magnitude: Double, rate: Double): Swing? {
            val pose = DoubleArray(3) { gravity[it] / magnitude }
            val distance = angle(origin, pose)
            peakRate = max(peakRate, rate)
            if (distance > travel) {
                travel = distance
                farthest = pose
            }
            if (travel < PI / 6 || angle(farthest, pose) < PI / 12) return null
            if (peakRate < 0.5 || turns.isNotEmpty() && travel < PI / 4) turns.clear()
            turns.addLast(farthest)
            origin = farthest
            farthest = pose
            travel = angle(origin, pose)
            peakRate = rate
            if (turns.size < 4) return null
            val first = turns.removeFirst()
            val other = turns[0]
            val previous = turns[1]
            val bottom = turns[2]
            if (angle(first, previous) > RETURN_TILT || angle(other, bottom) > RETURN_TILT) return null
            val span = angle(previous, bottom)
            if (angle(first, other) < PI / 4 || angle(other, previous) < PI / 4 || span < PI / 4) return null
            val offset = angle(ready, bottom)
            if (offset <= RETURN_TILT || offset + PI / 18 >= angle(ready, previous)) return null
            return Swing(bottom, previous, span)
        }

        private fun angle(a: DoubleArray, b: DoubleArray) =
            acos(a.indices.sumOf { a[it] * b[it] }.coerceIn(-1.0, 1.0))
    }

    companion object {
        private const val BASELINE_SAMPLES = 10
        private const val DEPARTURE_TILT = PI / 3
        private const val RETURN_TILT = PI / 9
        private const val SHORT_RETURN_SETTLE_NS = 300_000_000L
        /** Getting closer by less than 1° is the filter settling or a resting hand, not the return going on. */
        private const val SHORT_RETURN_STILL = PI / 180
        private const val SHORT_RETURN_MAX_OFF_PLANE = 24.0 * PI / 180
        private const val AXIS_GYRO_FLOOR = 0.25
        private const val AXIS_MEMORY_TAU_S = 3.0
        private const val MIN_PLANE_PROJECTION = 0.40
        private const val MAX_PROJECTION_GAIN = 2.0
    }
}
