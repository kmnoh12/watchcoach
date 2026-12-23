package dev.kyungmin.watchcoach.core

import kotlin.math.acos
import kotlin.math.sqrt

/** A complete excursion of gravity away from the hanging wrist and back, never a gyro peak. */
internal class PullUpHangReturn {
    // Only past samples. At 50 Hz this delays the observed crossing by about 150 ms.
    private val window = ArrayDeque<SensorSample>()
    private val hang = DoubleArray(3)
    private val direction = DoubleArray(3)
    private var anchored = false
    private var settling = false
    private var displaced = false
    private var quietSince: Long? = null
    private var returnedAt: Long? = null
    private var peakAt = 0L
    private var peak = 0.0
    // Rotation alone changes gravity direction but preserves its magnitude. Require
    // repeated dynamic samples of both signs, not a single bump when gripping the bar.
    private var rising = 0
    private var falling = 0
    private var observed = 0
    private var speed = 0.0
    private var completed = false
    var candidateStartNs: Long? = null
        private set

    fun reset() {
        window.clear()
        anchored = false
        displaced = false
        settling = false
        quietSince = null
        completed = false
        candidateStartNs = null
        returnedAt = null
    }

    private fun normalize(v: DoubleArray): Boolean {
        val n = sqrt(v.sumOf { it * it })
        if (!n.isFinite() || n < 0.01) return false
        for (i in v.indices) v[i] /= n
        return true
    }

    // Before the first good accelerometer sample a gyro callback can have no gravity yet.
    // Only a discontinuity in an established trace needs a new quiet hold.
    private fun interrupt() {
        val wasTracking = anchored || settling
        reset()
        settling = wasTracking
    }

    fun add(s: SensorSample): ProfiledMotionRepEvent? {
        val t = s.timestampNs
        val previous = window.lastOrNull()?.timestampNs
        if (previous != null && t - previous !in 1L..150_000_000L) {
            interrupt()
        }
        val rate = sqrt(s.gyroscopeX.toDouble() * s.gyroscopeX + s.gyroscopeY.toDouble() * s.gyroscopeY +
            s.gyroscopeZ.toDouble() * s.gyroscopeZ)
        if (s.sensorAccuracy == 0 || !rate.isFinite()) {
            interrupt()
            return null
        }
        window.addLast(s)
        while (t - window.first().timestampNs > 300_000_000L) window.removeFirst()
        direction.fill(0.0)
        for (sample in window) {
            direction[0] += sample.accelerationX.toDouble()
            direction[1] += sample.accelerationY.toDouble()
            direction[2] += sample.accelerationZ.toDouble()
        }
        if (!normalize(direction)) {
            interrupt()
            return null
        }
        if (!anchored) {
            if (t - window.first().timestampNs >= 240_000_000L) {
                direction.copyInto(hang)
                anchored = true
            }
            return null
        }
        val angle = Math.toDegrees(acos(hang.indices.sumOf { hang[it] * direction[it] }.coerceIn(-1.0, 1.0)))
        // Reacquire after mounting/dismounting. Never join the two sides of a change of posture.
        if (angle > 35) displaced = true
        if (displaced && !settling && angle <= 35) {
            // A brief large swing is not a new baseline. Wait for the original hang.
            quietSince = null
            if (angle < 5) displaced = false
            return null
        }
        if (displaced || settling) {
            candidateStartNs = null
            returnedAt = null
            if (rate > .16) quietSince = null
            else if (t - (quietSince ?: t.also { quietSince = it }) >= 400_000_000L) {
                direction.copyInto(hang)
                settling = false
                displaced = false
                quietSince = null
                completed = false
            }
            return null
        }
        val start = candidateStartNs
        if (start == null) {
            // Demand a distinct first departure after setup. Allow a slightly smaller stroke with fatigue.
            val departure = if (completed) 7.0 else 9.0
            if (angle >= departure) {
                candidateStartNs = t
                rising = 0
                falling = 0
                observed = 0
                peakAt = t
                peak = angle
                speed = rate
            } else if (completed && angle < 5) {
                // Follow small grip drift only in a confirmed hang, never at the top.
                val weight = (t - (previous ?: t)) / 2_000_000_000.0
                for (i in hang.indices) hang[i] += weight * (direction[i] - hang[i])
                normalize(hang)
            }
            return null
        }
        val magnitude = sqrt(s.accelerationX.toDouble() * s.accelerationX +
            s.accelerationY.toDouble() * s.accelerationY + s.accelerationZ.toDouble() * s.accelerationZ)
        observed++
        if (magnitude > 9.81 + .35) rising++
        if (magnitude < 9.81 - .35) falling++
        speed = maxOf(speed, rate)
        if (angle > peak) {
            peak = angle
            peakAt = t
        }
        // Do not split a double peak at its shallow middle dip. Require a sustained return.
        if (angle >= 5) {
            returnedAt = null
            return null
        }
        val crossing = returnedAt ?: t.also { returnedAt = it }
        if (t - crossing < 120_000_000L) return null
        // A shallow valley early in the ascent can be followed by the real return.
        // Retain only a brief valley. A sustained early return cancels the stroke.
        if (crossing - start < 750_000_000L && t - crossing < 300_000_000L) return null
        candidateStartNs = null
        returnedAt = null
        if (minOf(rising, falling) * 10 < observed) return null
        if (crossing - start !in 750_000_000L..4_000_000_000L || peakAt == start) return null
        completed = true
        return ProfiledMotionRepEvent(start, peakAt, t, (t - start) / 1_000_000L, speed,
            Math.toRadians(peak), 0.0, .8)
    }
}
