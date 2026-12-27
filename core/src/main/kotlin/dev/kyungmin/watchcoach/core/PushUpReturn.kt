package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.sqrt

/** Fixed hands: integrate one short wrist excursion, learn its axis, count on the return.
 * The sign comes from the first stroke, so either wrist and display orientation work. */
internal class PushUpReturn(
    private val recover: Boolean,
    quickStart: Boolean,
    private val rejectImpactReturn: Boolean,
    private val refreshOpening: Boolean,
) {
    // A short top pause can establish the reference. Require a clearer first excursion
    // so a small adjustment during setup does not teach the wrong axis.
    private val referenceHoldNs = if (quickStart) 180_000_000L else 380_000_000L
    private val openingAmplitude = if (quickStart) .22 else .125

    private val history = ArrayDeque<SensorSample>()
    private var returns = 0
    private var disturbance = 0L
    private var leavingSince = 0L
    var recovered: List<ProfiledMotionRepEvent> = emptyList()
        private set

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
        history.clear()
        recovered = emptyList()
        disturbance = 0L
        returns = 0
        leavingSince = 0L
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
        recovered = emptyList()
        if (settled) return null
        val t = s.timestampNs
        val dt = t - last
        val rate = doubleArrayOf(s.gyroscopeX.toDouble(), s.gyroscopeY.toDouble(), s.gyroscopeZ.toDouble())
        val speed = rate.norm()
        val acc = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
        val gravity = acc.norm()
        if (recover && s.sensorAccuracy == 0 && completed && dt in 1..100_000_000L) {
            // Discard an unreliable sample without forgetting the learned axis.
            clearStroke()
            return null
        }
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

        if (recover && !preparing && returns == 0) {
            // Never recover across a hand impact, even while still waiting for a quiet pose.
            if (speed > 3.6 || gravity !in 6.7..13.0) history.clear() else history.addLast(s)
            while (history.isNotEmpty() && (history.size > 2400 || t - history.first().timestampNs > 20_000_000_000L)) history.removeFirst()
        }
        if (!anchored || preparing) {
            if (speed > .46 || gravity !in 8.4..11.2) {
                anchored = false
                quiet = 0L
            } else if (quiet == 0L) quiet = t
            else if (t - quiet >= referenceHoldNs) {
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
        if (recover && completed) {
            // An impact or a poor opening template is not evidence of standing up.
            val inconsistent = speed > 5.0 || gravity !in 4.0..16.0 ||
                distance > amplitude * 2.5 + .25 || distance - stroke > .45
            if (returns >= 3 && inconsistent) disturbance = t
            val disturbed = disturbance != 0L && t - disturbance <= 900_000_000L
            if (returns >= 3 && (tilt > 1.05 || disturbed && tilt > .55)) {
                if (leavingSince == 0L) leavingSince = t
                if (t - leavingSince >= 120_000_000L) settled = true
                clearStroke()
                return null
            }
            leavingSince = 0L
            if (disturbed || inconsistent) {
                if (returns < 3 && (distance > .45 || speed > 3 || returns == 1 && gravity > 16)) {
                    completed = false
                    anchored = false
                    amplitude = 0.0
                    quiet = 0L
                }
                clearStroke()
                return null
            }
        } else if (distance > 1.35 || tilt > 1.20 || speed > 5.0 || gravity !in 4.0..16.0 ||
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
        // A setup movement can leave a large, unclosed excursion while the wrist
        // is already cycling around a new pose. Refresh only after a reversal and
        // a sustained offset, once the wrist stops returning toward the original pose.
        if (refreshOpening && !completed && t - peakTime >= 1_000_000_000L &&
            stroke < peak * .8 && tilt > .225 && speed < .46 && gravity in 8.4..11.2 &&
            rate.indices.sumOf { rate[it] * summit[it] } >= 0.0) {
            for (i in top.indices) top[i] = smooth[i] / m
            clearStroke()
            return null
        }
        if (t - start > MAX_CYCLE_NS) {
            clearStroke()
            return null
        }
        if (stroke > peak * .50 || !completed && tilt > .225 && stroke > 0) return null
        // Reject a twist around gravity or an unfinished first return before learning the axis.
        val openingReturn = tilt < .23 && distance < peak * .83 && peak < 1.13 &&
            abs(top.indices.sumOf { top[it] * summit[it] }) < peak * .72
        // After learning the axis, a real return still comes back toward the start pose;
        // turning the wrist onto another axis while standing up leaves 3D travel well past peak.
        // Pushing off the floor can reverse the learned axis in a short jolt.
        // Keep small strokes when the hand is steady and full strokes even on a hard return.
        val impact = rejectImpactReturn && returns >= 3 && peak < amplitude * .70 && gravity > 10.7
        val completedReturn = completed && distance < peak * 1.35 && !impact
        val event = if ((completedReturn || !completed && openingReturn) && maxRate >= .12 &&
            peak >= maxOf(if (completed) .125 else openingAmplitude, amplitude * .43) && t - start >= 250_000_000L &&
            peakTime - start >= 50_000_000L && t - peakTime >= 65_000_000L) {
            if (!completed) {
                for (i in axis.indices) axis[i] = summit[i] / peak
                if (recover && returns == 0) {
                    recovered = earlierReturns(start, peak)
                    history.clear()
                }
                amplitude = peak
                completed = true
            } else amplitude += .2 * (peak - amplitude)
            returns += recovered.size + 1
            ProfiledMotionRepEvent(start, peakTime, t, (t - start) / 1_000_000L, maxRate, peak, 0.0, .8)
        } else null
        clearStroke()
        return event
    }

    // Look back only after the first verified return supplies a signed axis and amplitude.
    // Require contiguous full out-and-back strokes, ending next to the learned stroke.
    private fun earlierReturns(start: Long, size: Double): List<ProfiledMotionRepEvent> {
        val matches = mutableListOf<ProfiledMotionRepEvent>()
        var previous = 0L
        var low = 0L
        var high = 0L
        var position = 0.0
        var maximum = 0.0
        var speed = 0.0
        for (s in history) {
            val t = s.timestampNs
            if (t >= start) break
            val rate = axis[0] * s.gyroscopeX + axis[1] * s.gyroscopeY + axis[2] * s.gyroscopeZ
            if (previous == 0L) low = t else position += rate * (t - previous) / 1e9
            previous = t
            speed = maxOf(speed, abs(rate))
            if (position > maximum) {
                maximum = position
                high = t
            }
            if (maximum >= size * .58 && position <= maximum * .40) {
                if (maximum <= size * 1.7 && high - low >= 150_000_000L && t - high >= 100_000_000L &&
                    t - low in 420_000_000L..5_000_000_000L && speed < 3.6) {
                    matches += ProfiledMotionRepEvent(low, high, t, (t - low) / 1_000_000L, speed, maximum, 0.0, .65)
                } else matches.clear()
            } else if (position > 0) continue
            low = t
            position = 0.0
            maximum = 0.0
            speed = 0.0
        }
        var next = start
        return matches.asReversed().takeWhile {
            val near = next - it.endTimestampNs < 900_000_000L
            next = it.startTimestampNs
            near
        }.reversed()
    }
}
