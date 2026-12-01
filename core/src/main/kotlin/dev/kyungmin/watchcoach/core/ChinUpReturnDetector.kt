package dev.kyungmin.watchcoach.core

import kotlin.math.sqrt

/**
 * Underhand bar grips can reverse their largest gyro component before reaching the top.
 * A turn here means the *3D* angular velocity points back along the incoming stroke. A
 * stop alone is not a turn. At the bottom, comparable travel on the two legs and a small
 * residual across all axes are evidence of a return, not just two equal-sized peaks.
 * The signed integrals cancel on a retraced path; they are not a reconstructed body pose.
 */
internal class ChinUpReturnDetector(private val profile: ExerciseTrackingProfile, learnPreparedHang: Boolean = false) {
    private val workingHang = if (learnPreparedHang) PreparedPullUpHang(ACTIVE_RAD_S) else null
    private var lastNs = 0L
    private var previousSample: SensorSample? = null
    private var startNs = 0L
    private var turnNs = 0L
    private var lastActiveNs = 0L
    private var outward = 0.0
    private var returning = 0.0
    private var peakRate = 0.0
    private var lastRate = 0.0
    private val lastGyro = DoubleArray(3)
    private val integral = DoubleArray(3)
    private val bias = DoubleArray(3)
    private val hang = DoubleArray(3)
    private var waitForHang = false

    val candidateStartNs: Long? get() = startNs.takeIf { outward >= MIN_STROKE_RAD }

    fun beginCounting() {
        workingHang?.reset()
        previousSample = null
        clearStroke()
        lastNs = 0L
        waitForHang = false
        bias.fill(0.0)
        hang.fill(0.0)
    }

    fun prime(samples: Iterable<SensorSample>) {
        // Stationary preparation supplies gyro bias and the initial gravity reference.
        var n = 0
        for (s in samples) {
            if (s.sensorAccuracy == 0 || s.timestampNs <= lastNs) continue
            val g = gyro(s)
            val a = acceleration(s)
            if (norm(g) !in 0.0..ACTIVE_RAD_S || norm(a) !in 6.0..14.0) continue
            n++
            for (i in 0..2) {
                bias[i] += (g[i] - bias[i]) / n
                hang[i] += (a[i] - hang[i]) / n
            }
            lastNs = s.timestampNs
        }
        if (n > 0) workingHang?.prepare()
    }

    fun add(s: SensorSample): ProfiledMotionRepEvent? {
        val t = s.timestampNs
        if (t <= lastNs) return null
        val gap = if (lastNs > 0L) t - lastNs else 0L
        lastNs = t
        val g = gyro(s)
        for (i in 0..2) g[i] -= bias[i]
        val rate = norm(g)
        if (s.sensorAccuracy == 0 || !rate.isFinite() || gap > MAX_GAP_NS ||
            startNs > 0L && t - startNs > profile.maximumRepMs * 1_000_000L) {
            previousSample = null
            workingHang?.interrupt(startNs > 0L)
            clearStroke()
            waitForHang = true
            return null
        }
        val previous = previousSample
        if (workingHang != null) previousSample = s
        when (workingHang?.observe(s, hang, startNs > 0L)) {
            PreparedPullUpHang.Observation.SETTLING -> return null
            PreparedPullUpHang.Observation.ANCHORED -> {
                clearStroke()
                waitForHang = false
                return null
            }
            else -> Unit
        }
        if (waitForHang) {
            // A descent immediately after a dropout is not the start of a new ascent.
            val a = acceleration(s)
            if (rate < ACTIVE_RAD_S && norm(a) in 6.0..14.0 &&
                (norm(hang) == 0.0 || dot(a, hang) >= HANG_COS * norm(a) * norm(hang))) waitForHang = false
            return null
        }
        if (rate < ACTIVE_RAD_S) {
            if (startNs == 0L && norm(hang) == 0.0) {
                val a = acceleration(s)
                if (norm(a) in 6.0..14.0) a.copyInto(hang)
            }
            if (turnNs != 0L && t - lastActiveNs >= SETTLED_NS) {
                completedReturn()?.let {
                    workingHang?.rememberReturn(s, hang)
                    clearStroke()
                    return it
                }
            }
            return null
        }

        var event: ProfiledMotionRepEvent? = null
        if (lastRate > 0.0 && dot(g, lastGyro) < TURN_COS * rate * lastRate) {
            if (turnNs != 0L) {
                // No bottom pause: this sample opens the next stroke, not the preceding one.
                event = completedReturn()
                if (event != null) workingHang?.rememberReturn(previous, hang)
                clearStroke()
            } else if (outward >= MIN_STROKE_RAD) {
                turnNs = lastActiveNs
            } else clearStroke()
        }
        if (startNs == 0L) startNs = t
        val dt = gap / 1e9
        if (turnNs == 0L) outward += rate * dt else returning += rate * dt
        for (i in 0..2) integral[i] += g[i] * dt
        g.copyInto(lastGyro)
        lastActiveNs = t
        lastRate = rate
        peakRate = maxOf(peakRate, rate)
        return event
    }

    private fun completedReturn(): ProfiledMotionRepEvent? {
        val durationMs = (lastActiveNs - startNs) / 1_000_000L
        if (durationMs !in profile.minimumRepMs..profile.maximumRepMs ||
            minOf(outward, returning) < MATCH_FRACTION * maxOf(outward, returning)) return null
        val residual = norm(integral)
        if (residual > maxOf(CLOSURE_RAD, RESIDUAL_FRACTION * outward)) return null
        return ProfiledMotionRepEvent(startNs, turnNs, lastActiveNs, durationMs, peakRate,
            outward + returning, 0.0, (1.0 - residual / outward).coerceIn(0.0, 1.0))
    }

    private fun clearStroke() {
        startNs = 0L; turnNs = 0L; lastActiveNs = 0L; lastRate = 0.0
        outward = 0.0; returning = 0.0; peakRate = 0.0
        integral.fill(0.0)
    }

    private fun gyro(s: SensorSample) = doubleArrayOf(s.gyroscopeX.toDouble(), s.gyroscopeY.toDouble(), s.gyroscopeZ.toDouble())
    private fun acceleration(s: SensorSample) = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun norm(a: DoubleArray) = sqrt(dot(a, a))

    private companion object {
        // Provisional wrist observability/closure tolerances, not a whole-body ROM criterion.
        const val ACTIVE_RAD_S = 0.18
        const val MIN_STROKE_RAD = 0.23
        const val TURN_COS = -0.5 // >120 degrees between non-quiet velocity vectors
        const val MATCH_FRACTION = 0.8
        const val RESIDUAL_FRACTION = 0.15
        const val CLOSURE_RAD = 0.07
        const val HANG_COS = 0.992546 // within 7 degrees of known hang gravity, after a gap only
        const val SETTLED_NS = 80_000_000L
        const val MAX_GAP_NS = 450_000_000L
    }
}
