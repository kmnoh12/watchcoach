package dev.kyungmin.watchcoach.core

import kotlin.math.sqrt

/**
 * An overhand/neutral bar stroke may fold back along its strongest wrist axis on the way up.
 * Even its endpoint can be close to the hang at the top. Compare both *paths* at equal angular
 * distances, not equal times: an eccentric leg may be much slower or interrupted by a hold.
 * Signed gyro integrals describe a local wrist trace, not the height of the lifter or a 3D pose.
 */
internal class BarGripReturnDetector(private val profile: ExerciseTrackingProfile, useNeutralTilt: Boolean = false,
                                     recoverTiltPhase: Boolean = false, private val requireDeparture: Boolean = false,
                                     private val countThroughCenter: Boolean = false,
                                     private val requireCompletedReturn: Boolean = false, learnPreparedHang: Boolean = false,
                                     private val reportMissedReturn: Boolean = false) {
    private companion object {
        const val QUIET = 0.16 // rad/s; below this, do not integrate stationary bias/noise
        const val MIN_LEG = 0.23 // radians of observable one-way wrist travel
        const val PATH_TOLERANCE = 0.14 // fraction of one-way travel, including endpoint misclosure
        const val MAX_GAP = 450_000_000L
        const val HANG_COS = 0.992546 // within 7 degrees of known hang gravity after loss
        // A real Watch8 pull-up (2026-11-03) stopped at the hang with its stroke retraced to 0.17-0.20 of a leg; a top hold
        // or a lift that loops back to the start stays far above this.
        const val NEAR_RETRACE = 0.30
    }

    private val setup = StartPoseStabilityGate(StartPoseGateConfig(stableDurationMs = StartPoseGateConfig.WORKOUT_HOLD_MS,
        requireSetupMotion = false, maxGyroMagnitude = QUIET, maxSampleGapMs = 150))
    private val workingHang = if (learnPreparedHang) PreparedPullUpHang(QUIET) else null
    private val bias = DoubleArray(3)
    private val hang = DoubleArray(3)
    private var n = 0
    var anchored = false
        private set
    private var unanchoredStart = false
    private var lastNs = 0L
    private var previousSample: SensorSample? = null
    private var lost = false
    // Trunk work may instead be observable in translation. Claim it only after a measured angular
    // excursion from the prepared pose. Keep that direction: gravity cannot distinguish yaw endpoints.
    private var departure: Point? = null
    private var quietAtOrigin = false
    private var incomingArc = 0.0
    private var confirmedReturn = false
    private var rotating = false
    /** A whole stroke stopped quietly on a nearly retraced path the return check refused: this path missed a rep. */
    var missedReturn = false
        private set
    val provisionalRotation: Boolean get() = requireCompletedReturn && !confirmedReturn && departure != null && rotating
    /** When the first measured excursion from the prepared pose was seen, while no return has closed yet. */
    val departureNs: Long? get() = departure?.t?.takeIf { !confirmedReturn }
    val ownsSignal: Boolean get() =
        anchored && (!requireDeparture || departure != null && (!requireCompletedReturn || confirmedReturn))

    private data class Point(val arc: Double, val x: Double, val y: Double, val z: Double, val t: Long)
    private val trace = ArrayList<Point>()
    private var peak = 0.0
    private var lastX = 0.0; private var lastY = 0.0; private var lastZ = 0.0
    private var lastRate = 0.0
    private val tilt = if (useNeutralTilt) NeutralTiltReturnDetector(profile, recoverTiltPhase) else null
    private var gyroChosen = false
    private var needsHandoffHold = false
    val candidateStartNs: Long? get() = if (tilt != null && !gyroChosen) tilt.candidateStartNs
        else trace.firstOrNull()?.t?.takeIf { trace.last().arc >= MIN_LEG }

    fun reset() {
        workingHang?.reset()
        previousSample = null
        setup.reset(); anchored = false; unanchoredStart = false; lost = false; lastNs = 0L; n = 0
        tilt?.reset(); gyroChosen = false; needsHandoffHold = false
        departure = null; quietAtOrigin = false; incomingArc = 0.0
        confirmedReturn = false; rotating = false; missedReturn = false
        bias.fill(0.0); hang.fill(0.0); clearStroke()
    }

    // No start pose can be inferred from a stream opened mid-stroke. Keep its original peak
    // detector; never switch half way through a set. Prep and ordinary sample delivery both qualify.
    fun observeSetup(s: SensorSample, preparing: Boolean = false) {
        if (!preparing && (anchored || unanchoredStart)) return
        val observation = setup.observe(s)
        if (!observation.stable) {
            n = 0; anchored = false
            if (!preparing) unanchoredStart = true
            return
        }
        n++
        val g = doubleArrayOf(s.gyroscopeX.toDouble(), s.gyroscopeY.toDouble(), s.gyroscopeZ.toDouble())
        val a = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
        for (i in 0..2) { bias[i] += (g[i] - bias[i]) / n; hang[i] += (a[i] - hang[i]) / n }
        anchored = observation.ready
        if (anchored && preparing) workingHang?.prepare()
        lastNs = s.timestampNs
    }

    fun add(s: SensorSample): ProfiledMotionRepEvent? {
        val t = s.timestampNs
        if (t <= lastNs) return null
        val gap = t - lastNs; lastNs = t
        val x = s.gyroscopeX - bias[0]; val y = s.gyroscopeY - bias[1]; val z = s.gyroscopeZ - bias[2]
        val rate = sqrt(x * x + y * y + z * z)
        rotating = false
        if (s.sensorAccuracy == 0 || !rate.isFinite() || gap > MAX_GAP ||
            trace.isNotEmpty() && t - trace.first().t > profile.maximumRepMs * 1_000_000L) {
            previousSample = null
            workingHang?.interrupt(strokeInProgress())
            clearStroke(); lost = true
            quietAtOrigin = false; incomingArc = 0.0
            tilt?.lose(sensorGap = gap > MAX_GAP && s.sensorAccuracy != 0 && rate < QUIET)
            if (needsHandoffHold) setup.reset()
            return null
        }
        val previous = previousSample
        if (workingHang != null) previousSample = s
        when (workingHang?.observe(s, hang, trace.isNotEmpty() || (!lost && tilt?.inProgressOrLost == true))) {
            PreparedPullUpHang.Observation.SETTLING -> return null
            PreparedPullUpHang.Observation.ANCHORED -> {
                clearStroke()
                tilt?.reset()
                gyroChosen = false
                lost = false
                needsHandoffHold = false
                return null
            }
            else -> Unit
        }
        if (tilt != null && !gyroChosen) {
            if (rate < QUIET) {
                lost = false // The tilt path owns its hang and lift-phase checks after loss.
                return tilt.add(s, gap, hang)?.also { workingHang?.reset() }
            }
            // Give the gyro exclusive ownership. Never splice half a tilt stroke into a gyro stroke.
            needsHandoffHold = tilt.inProgressOrLost
            if (needsHandoffHold) { setup.reset(); lost = true }
            gyroChosen = true; tilt.reset()
        }
        rotating = rate >= QUIET
        if (lost) {
            val a = s.accelerationX.toDouble(); val b = s.accelerationY.toDouble(); val c = s.accelerationZ.toDouble()
            val magnitude = sqrt(a * a + b * b + c * c)
            val atHang = rate < QUIET && magnitude in 6.0..14.0 &&
                a * hang[0] + b * hang[1] + c * hang[2] >= HANG_COS * magnitude * sqrt(hang.sumOf { it * it })
            if (requireDeparture) {
                // At a fast reversal the accelerometer includes braking, not just gravity.
                // When no quiet origin is visible, require a measured incoming leg followed by
                // a fresh launch in the original direction. Never integrate across the loss.
                val out = departure ?: return null
                if (rate < QUIET) { quietAtOrigin = atHang; return null }
                val signed = (x * out.x + y * out.y + z * out.z) / sqrt(out.x*out.x + out.y*out.y + out.z*out.z)
                if (signed <= 0.0) { incomingArc -= signed * gap / 1e9; quietAtOrigin = false; return null }
                if (!quietAtOrigin && incomingArc < MIN_LEG) { incomingArc = 0.0; return null }
                lost = false
            } else {
                if (atHang && (!needsHandoffHold || setup.observe(s).ready)) { lost = false; needsHandoffHold = false }
                else if (needsHandoffHold && !atHang) setup.reset()
                return null
            }
        }
        val quiet = !rotating
        val reversed = lastRate > 0 && x * lastX + y * lastY + z * lastZ < -0.5 * rate * lastRate
        var event = if (quiet || reversed) completedReturn() else null
        if (reportMissedReturn && quiet && event == null && (misclosure() ?: 1.0) <= NEAR_RETRACE) missedReturn = true
        if (event != null) clearStroke()
        if (!quiet) {
            if (trace.isEmpty()) trace.add(Point(0.0, 0.0, 0.0, 0.0, t - gap))
            val p = trace.last(); val dt = gap / 1e9
            trace.add(Point(p.arc + rate * dt, p.x + x * dt, p.y + y * dt, p.z + z * dt, t))
            if (requireDeparture && departure == null) {
                val tip = trace.last()
                if (tip.x * tip.x + tip.y * tip.y + tip.z * tip.z >= MIN_LEG * MIN_LEG) departure = tip
            }
            peak = maxOf(peak, rate)
            if (countThroughCenter && event == null) event = splitAtCenter(p, trace.last(), rate)
            lastX = x; lastY = y; lastZ = z; lastRate = rate
        }
        if (event != null) {
            confirmedReturn = true
            workingHang?.rememberReturn(if (quiet) s else previous, hang)
        }
        return event
    }

    private fun strokeInProgress(): Boolean = trace.isNotEmpty() || tilt?.inProgressOrLost == true

    // A twist can return through center at full speed. Split the sample at that crossing
    // so its remaining travel starts the opposite excursion without an artificial pause.
    private fun splitAtCenter(previous: Point, next: Point, rate: Double): ProfiledMotionRepEvent? {
        val axis = trace.firstOrNull { it.arc >= MIN_LEG } ?: return null
        val before = previous.x * axis.x + previous.y * axis.y + previous.z * axis.z
        val after = next.x * axis.x + next.y * axis.y + next.z * axis.z
        if (before <= 0.0 || after > 0.0) return null
        val center = pointAt(previous.arc + (next.arc - previous.arc) * (before / (before - after)))
        trace[trace.lastIndex] = center
        val event = completedReturn()
        if (event == null) {
            trace[trace.lastIndex] = next
            return null
        }
        clearStroke()
        trace.add(Point(0.0, 0.0, 0.0, 0.0, center.t))
        if (next.arc > center.arc) {
            trace.add(Point(next.arc - center.arc, next.x - center.x, next.y - center.y, next.z - center.z, next.t))
        }
        peak = rate
        return event
    }

    private fun pointAt(arc: Double): Point {
        val i = trace.binarySearchBy(arc) { it.arc }
        if (i >= 0) return trace[i]
        val b = trace[-i - 1]; val a = trace[-i - 2]; val f = (arc - a.arc) / (b.arc - a.arc)
        return Point(arc, a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, a.z + (b.z - a.z) * f, a.t + ((b.t - a.t) * f).toLong())
    }

    private fun completedReturn(): ProfiledMotionRepEvent? {
        val worst = misclosure()?.takeIf { it <= PATH_TOLERANCE } ?: return null
        val end = trace.last(); val start = trace.first().t
        return ProfiledMotionRepEvent(start, pointAt(end.arc / 2).t, end.t, (end.t - start) / 1_000_000L, peak, end.arc, 0.0, 1.0 - worst)
    }

    /** Worst distance between the way out and the way back at equal arc, per leg; null if not a whole stroke. */
    private fun misclosure(): Double? {
        val end = trace.lastOrNull() ?: return null
        val ms = (end.t - trace.first().t) / 1_000_000L; val leg = end.arc / 2
        if (leg < MIN_LEG || ms !in profile.minimumRepMs..profile.maximumRepMs) return null
        var worst = 0.0
        for (i in 0..3) {
            val d = leg * i / 4; val a = pointAt(d); val b = pointAt(end.arc - d)
            val x = b.x - a.x; val y = b.y - a.y; val z = b.z - a.z
            worst = maxOf(worst, sqrt(x * x + y * y + z * z) / leg)
        }
        return worst
    }

    private fun clearStroke() { trace.clear(); peak = 0.0; lastRate = 0.0 }
}
