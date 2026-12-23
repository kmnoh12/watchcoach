package dev.kyungmin.watchcoach.core

import kotlin.math.max
import kotlin.math.min

/**
 * Puts a watch that delivers motion faster than 50 Hz back on the 20 ms grid the counters were built and checked on.
 *
 * Android may deliver faster than requested. Several counters hold constants per sample (axis learning, gravity filters,
 * buffer caps), so 100-200 Hz learned from a shorter, noisier stretch of movement and counted differently. Converting each
 * constant would change the counts at 50 Hz; averaging a fast stream over 20 ms does not touch them.
 *
 * A stream near 50 Hz (also with lost samples or +-20 % jitter) and a slower one are passed on unchanged, event by event;
 * only gyroscope events without a current accelerometer reading are left out during a short loss.
 * Interpolating slower streams was tried on 717 recorded sets and matched the 50 Hz counts no better than passing them on.
 * Each sensor's events must arrive in time order.
 */
class MotionRateNormalizer {
    fun interface Output { fun motion(accelerometer: Boolean, timestampNs: Long, accuracy: Int, values: FloatArray) }

    private class Reading(val t: Long, val accuracy: Int, val v: FloatArray)

    private val intervals = LongArray(WINDOW)
    private var intervalCount = 0
    private var lastRotationNs = 0L
    private val acceleration = ArrayDeque<Reading>()
    private val rotation = ArrayDeque<Reading>()
    private var nextNs = 0L
    private var deliveredNs = 0L
    private var accelerationNs = 0L

    /** True while events are averaged onto the 20 ms grid instead of passed on. */
    var active = false
        private set

    /** Drops readings of an ended registration. The learned rate belongs to the watch and stays. */
    fun clear() {
        acceleration.clear(); rotation.clear()
        nextNs = 0L; deliveredNs = 0L; accelerationNs = 0L
    }

    fun add(accelerometer: Boolean, timestampNs: Long, accuracy: Int, values: FloatArray, output: Output) {
        if (!accelerometer) learnRate(timestampNs)
        if (!active) {
            if (accelerometer) accelerationNs = timestampNs
            else {
                // A short loss of only the accelerometer is a gap in the motion, like a loss of both. Passed on, the stale
                // pair counted as a broken sensor and reset the counter in the middle of the set.
                if (accelerationNs > 0L && timestampNs - accelerationNs in SensorRecordQuality.MAX_ACCELERATION_AGE_NS + 1 until STALL_NS) return
                deliveredNs = timestampNs
            }
            output.motion(accelerometer, timestampNs, accuracy, values)
            return
        }
        val own = if (accelerometer) acceleration else rotation
        if (own.isNotEmpty() && timestampNs <= own.last().t) clear() // another clock: start over
        own.addLast(Reading(timestampNs, accuracy, values.copyOf(3)))
        drain(output)
    }

    private fun learnRate(t: Long) {
        val interval = t - lastRotationNs
        val known = lastRotationNs > 0L && interval > 0L
        lastRotationNs = t
        if (!known) return
        intervals[intervalCount++ % WINDOW] = interval
        if (intervalCount < MIN_INTERVALS || intervalCount % CHECK_EVERY != 0) return
        val size = min(intervalCount, WINDOW)
        val median = intervals.copyOf(size).also { it.sort() }[size / 2]
        val fast = median < if (active) RELEASE_NS else FAST_NS
        if (fast != active) {
            active = fast
            acceleration.clear(); rotation.clear()
            nextNs = 0L; accelerationNs = 0L
        }
    }

    private fun drain(output: Output) {
        if (acceleration.isEmpty() || rotation.isEmpty()) return
        if (nextNs == 0L) nextNs = max(deliveredNs + GRID_NS, max(acceleration.first().t, rotation.first().t))
        while (rotation.last().t >= nextNs + HALF_NS) {
            val at = nextNs
            val accelerationKnown = acceleration.last().t >= at + HALF_NS
            // One sensor stopped: go on without it, and the counters see a stale accelerometer as they always did.
            if (!accelerationKnown && rotation.last().t - acceleration.last().t < STALL_NS) break
            val resumes = lossEnd(rotation, at) ?: if (accelerationKnown) lossEnd(acceleration, at) else null
            if (resumes != null) { nextNs = resumes; continue }
            if (accelerationKnown) emit(true, acceleration, at, output)
            emit(false, rotation, at, output)
            deliveredNs = at
            nextNs = at + GRID_NS
            trim(acceleration); trim(rotation)
        }
    }

    /** Where data resumes when [at] falls into a real loss: the counters must still see that gap. */
    private fun lossEnd(readings: ArrayDeque<Reading>, at: Long): Long? {
        val after = readings.indexOfFirst { it.t >= at }
        if (after <= 0 || readings[after].t == at) return null
        return readings[after].t.takeIf { it - readings[after - 1].t > LOSS_NS }
    }

    /** Mean over one grid step centred on [at]: removes what a 50 Hz stream cannot carry, without shifting it in time. */
    private fun emit(accelerometer: Boolean, readings: ArrayDeque<Reading>, at: Long, output: Output) {
        val from = max(at - HALF_NS, readings.first().t)
        val to = at + HALF_NS
        val area = DoubleArray(3)
        var accuracy = Int.MAX_VALUE
        for (i in 1 until readings.size) {
            val a = readings[i - 1]; val b = readings[i]
            val start = max(a.t, from); val end = min(b.t, to)
            if (end <= start) continue
            // The value of the line between two readings at the middle of the covered part is its mean there.
            val f = ((start - a.t) + (end - a.t)) / 2.0 / (b.t - a.t)
            for (axis in 0..2) area[axis] += (a.v[axis] + (b.v[axis] - a.v[axis]) * f) * (end - start)
            accuracy = min(accuracy, min(a.accuracy, b.accuracy))
        }
        output.motion(accelerometer, at, accuracy, FloatArray(3) { (area[it] / (to - from)).toFloat() })
    }

    private fun trim(readings: ArrayDeque<Reading>) {
        while (readings.size > 2 && readings[1].t <= nextNs - HALF_NS) readings.removeFirst()
    }

    private companion object {
        const val GRID_NS = 20_000_000L
        const val HALF_NS = GRID_NS / 2
        const val WINDOW = 50
        const val MIN_INTERVALS = 25
        const val CHECK_EVERY = 5
        // In 1009 Watch8 captures the median interval of any 50 samples in a row never fell below 20.0 ms.
        const val FAST_NS = 17_500_000L
        const val RELEASE_NS = 18_500_000L
        const val LOSS_NS = 50_000_000L
        const val STALL_NS = 250_000_000L
    }
}
