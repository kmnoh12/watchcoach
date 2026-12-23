package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.sqrt

/** Fixed hands: integrate one short wrist excursion, learn its axis, count on the return.
 * The sign comes from the first stroke, so either wrist and display orientation work. */
internal class PushUpReturn {
    companion object {
        const val MAX_CYCLE_NS = 8_000_000_000L
    }

    private val top = DoubleArray(3)
    private val smooth = DoubleArray(3)
    private val travel = DoubleArray(3)
    private val axis = DoubleArray(3)
    private val summit = DoubleArray(3)
    private var last = 0L
    private var quiet = 0L
    private var anchored = false
    private var completed = false
    private var peak = 0.0
    private var peakTime = 0L
    private var maxRate = 0.0
    private var amplitude = 0.0
    var candidateStartNs: Long? = null
        private set
    var settled = false
        private set

    fun reset() {
        last = 0L
        smooth.fill(0.0)
        amplitude = 0.0
        quiet = 0L
        anchored = false
        completed = false
        settled = false
        clearStroke()
    }

    private fun clearStroke() {
        travel.fill(0.0)
        peak = 0.0
        maxRate = 0.0
        candidateStartNs = null
    }

    private fun DoubleArray.norm() = sqrt(sumOf { it * it })
    private fun DoubleArray.projection() = indices.sumOf { this[it] * axis[it] }

    fun prime(samples: Iterable<SensorSample>) {
        // Only establish a quiet reference. Never commit a stroke during preparation.
        for (sample in samples) observe(sample, preparing = true)
    }

    fun add(s: SensorSample) = observe(s, preparing = false)

    private fun observe(s: SensorSample, preparing: Boolean): ProfiledMotionRepEvent? {
        if (settled) return null
        val t = s.timestampNs
        val dt = t - last
        val rate = doubleArrayOf(s.gyroscopeX.toDouble(), s.gyroscopeY.toDouble(), s.gyroscopeZ.toDouble())
        val speed = rate.norm()
        val acc = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
        val gravity = acc.norm()
        if (s.sensorAccuracy == 0 || !speed.isFinite() || !gravity.isFinite() || last != 0L && dt !in 0..150_000_000L) {
            reset()
            return null
        }
        // Millisecond timestamps may repeat. They contribute no angular displacement.
        if (dt == 0L) return null
        val alpha = if (last == 0L) 1.0 else dt / (dt + 75_000_000.0)
        last = t
        for (i in smooth.indices) smooth[i] += alpha * (acc[i] - smooth[i])
        val m = smooth.norm()
        if (m < 1) { reset(); return null }

        if (!anchored || preparing) {
            if (speed > .46 || gravity !in 8.4..11.2) {
                anchored = false
                quiet = 0L
            } else if (quiet == 0L) quiet = t
            else if (t - quiet >= 380_000_000L) {
                anchored = true
                for (i in top.indices) top[i] = smooth[i] / m
            }
            return null
        }
        if (!completed && speed < .14 && gravity in 8.7..10.9) {
            if (quiet == 0L) quiet = t
            if (t - quiet >= 300_000_000L && peak < .18) {
                clearStroke()
                for (i in top.indices) top[i] = smooth[i] / m
            }
        } else quiet = 0L
        for (i in travel.indices) travel[i] += rate[i] * dt / 1e9
        val distance = travel.norm()
        // Chord distance between gravity directions, independent of the display orientation.
        val tilt = sqrt(top.indices.sumOf { i ->
            val x = smooth[i] / m - top[i]
            x * x
        })
        val stroke = when {
            completed -> travel.projection()
            peak > .095 -> travel.indices.sumOf { travel[it] * summit[it] } / peak
            else -> distance
        }
        val start = candidateStartNs
        if (distance > 1.35 || tilt > 1.20 || speed > 5.0 || gravity !in 4.0..16.0 ||
            !completed && (speed > 3.6 || gravity !in 6.7..13.0) ||
            completed && (distance > amplitude * 2.5 + .25 || distance - stroke > .45)) {
            // A large change of posture before the first rep needs a fresh stable start.
            if (completed) settled = true else reset()
            return null
        }
        if (start == null && stroke < .075) {
            if (stroke < 0 || !completed && speed < .085) travel.fill(0.0)
            if (!completed && speed < .15) for (i in top.indices) top[i] += (smooth[i] / m - top[i]) * alpha * .25
            return null
        }
        if (start == null) candidateStartNs = t
        maxRate = maxOf(maxRate, speed)
        if (stroke > peak || !completed && distance > peak && stroke > .08) {
            peak = if (completed) stroke else distance
            peakTime = t
            travel.copyInto(summit)
        }
        if (start == null) return null
        if (t - start > MAX_CYCLE_NS) {
            clearStroke()
            return null
        }
        if (stroke > peak * .50 || !completed && tilt > .225 && stroke > 0) return null
        // Reject a twist around gravity or an unfinished first return before learning the axis.
        val openingReturn = tilt < .23 && distance < peak * .83 && peak < 1.13 &&
            abs(top.indices.sumOf { top[it] * summit[it] }) < peak * .72
        val event = if ((completed || openingReturn) && maxRate >= .12 &&
            peak >= maxOf(.125, amplitude * .43) && t - start >= 250_000_000L &&
            peakTime - start >= 50_000_000L && t - peakTime >= 65_000_000L) {
            if (!completed) {
                for (i in axis.indices) axis[i] = summit[i] / peak
                amplitude = peak
                completed = true
            } else amplitude += .2 * (peak - amplitude)
            ProfiledMotionRepEvent(start, peakTime, t, (t - start) / 1_000_000L, maxRate, peak, 0.0, .8)
        } else null
        clearStroke()
        return event
    }
}
