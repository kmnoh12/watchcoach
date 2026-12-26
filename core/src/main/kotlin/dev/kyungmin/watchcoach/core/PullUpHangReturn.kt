package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/** Compact preparation reference shared by live counting, restart and phone replay. */
class HangReference private constructor(internal val direction: DoubleArray, internal val magnitude: Double) {
    fun encode() = (direction.toList() + magnitude).joinToString(",")

    companion object {
        const val KEY = "hangReference"

        fun decode(value: String?): HangReference? {
            val parts = value?.split(',') ?: return null
            if (parts.size != 4) return null
            val values = parts.map { it.toDoubleOrNull() ?: return null }
            if (values.size != 4 || values.any { !it.isFinite() } || values[3] !in 8.5..11.2) return null
            val direction = values.take(3).toDoubleArray()
            if (direction.sumOf { it * it } !in 0.999..1.001) return null
            return HangReference(direction, values[3])
        }

        fun from(samples: Iterable<SensorSample>): HangReference? {
            val sum = DoubleArray(3)
            var magSum = 0.0
            var count = 0
            for (sample in samples) {
                if (sample.sensorAccuracy == 0) continue
                val m = magnitudeOf(sample)
                if (!m.isFinite() || m !in 6.0..14.0) continue
                sum[0] += sample.accelerationX.toDouble()
                sum[1] += sample.accelerationY.toDouble()
                sum[2] += sample.accelerationZ.toDouble()
                magSum += m
                count++
            }
            val norm = sqrt(sum.sumOf { it * it })
            if (count < 3 || norm < 0.01) return null
            for (i in sum.indices) sum[i] /= norm
            return HangReference(sum, (magSum / count).coerceIn(8.5, 11.2))
        }
    }
}

private fun magnitudeOf(s: SensorSample): Double = sqrt(
    s.accelerationX.toDouble() * s.accelerationX +
        s.accelerationY.toDouble() * s.accelerationY +
        s.accelerationZ.toDouble() * s.accelerationZ,
)

internal class PullUpHangReturn(
    private val unified: Boolean = false,
    private val recoverInitialHang: Boolean = false,
    private val distinguishSwing: Boolean = false,
    private val recoverPreparedHang: Boolean = false,
) {
    companion object {
        const val UNIFIED_MAX_CYCLE_NS = 6_000_000_000L
        private const val RECOVERY_DEPARTURE_NS = 3_000_000_000L
    }

    private var active = HangReturnState(unified, watchForNewHang = recoverInitialHang, distinguishSwing = distinguishSwing)
    private var proposed: HangReturnState? = null
    private var proposedAt = 0L
    private var recoveryClosed = !recoverInitialHang
    val candidateStartNs: Long? get() = active.candidateStartNs?.takeIf { !distinguishSwing || active.working }
    val lastMotionNs: Long get() = active.lastMotionNs

    fun reset() {
        active = HangReturnState(unified, watchForNewHang = recoverInitialHang, distinguishSwing = distinguishSwing)
        proposed = null
        recoveryClosed = !recoverInitialHang
    }

    fun prime(samples: Iterable<SensorSample>) {
        val reference = HangReference.from(samples)
        if (unified && reference != null) prime(reference)
    }

    fun prime(reference: HangReference) {
        active.prime(reference, recoverPreparedHang)
        proposed = null
        recoveryClosed = !recoverPreparedHang
    }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        val event = active.add(sample)
        if (recoveryClosed) return event
        // An established return keeps its original time. Recovery never buffers or backfills counts.
        if (event != null) {
            proposed = null
            recoveryClosed = true
            return event
        }
        val alternate = proposed
        if (alternate == null) {
            proposed = active.takeReplacement()
            proposedAt = sample.timestampNs
            return null
        }
        val recovered = alternate.add(sample)
        if (recovered != null && active.blocked &&
            recovered.startTimestampNs - proposedAt <= RECOVERY_DEPARTURE_NS) {
            active = alternate
            proposed = null
            recoveryClosed = true
            return recovered
        }
        if (!alternate.anchored || sample.timestampNs - proposedAt > RECOVERY_DEPARTURE_NS &&
            alternate.candidateStartNs == null) {
            proposed = null
            recoveryClosed = true
        }
        return null
    }
}

/** A complete excursion of gravity away from the hanging wrist and back, never a gyro peak. */
private class HangReturnState(
    private val unified: Boolean,
    private val watchForNewHang: Boolean = false,
    private val recovered: Boolean = false,
    private val distinguishSwing: Boolean = false,
) {
    companion object {
        private const val UNIFIED_MAX_CYCLE_NS = PullUpHangReturn.UNIFIED_MAX_CYCLE_NS
        private const val WINDOW_NS = 300_000_000L
        private const val ANCHOR_SPAN_NS = 240_000_000L
        private const val MAX_GAP_NS = 150_000_000L
        private const val UNIFIED_MAX_HANG_DEG = 45.0
        private const val UNIFIED_MAX_BASE_DEG = 15.0
        private const val UNIFIED_DEPARTURE_DEG = 7.0
        private const val UNIFIED_MIN_PROMINENCE_DEG = 9.5
        private const val UNIFIED_RETURN_FRACTION = 0.30
        private const val UNIFIED_RETURN_HOLD_NS = 80_000_000L
        private const val UNIFIED_MIN_REP_NS = 400_000_000L
        private const val RECOVERED_MIN_REP_NS = 700_000_000L
        private const val RECOVERED_EARLY_VALLEY_NS = 300_000_000L
        private const val MAX_OLD_RETURN_DEG =
            UNIFIED_MAX_BASE_DEG + UNIFIED_RETURN_FRACTION * (UNIFIED_MAX_HANG_DEG - UNIFIED_MAX_BASE_DEG)
        private const val UNIFIED_QUIET_RATE = 0.22
        private const val UNIFIED_QUIET_HOLD_NS = 350_000_000L
        private const val UNIFIED_DYNAMIC_MARGIN = 0.25
        private const val UNIFIED_MIN_DYNAMIC_SAMPLES = 2
    }

    // Only past samples. At 50 Hz this delays the observed crossing by about 150 ms.
    private val window = ArrayDeque<SensorSample>()
    private val hang = DoubleArray(3)
    private val direction = DoubleArray(3)
    private var hangMagnitude = 9.81
    var anchored = false
        private set
    private var settling = false
    private var displaced = false
    private var quietSince: Long? = null
    private var returnedAt: Long? = null
    private var peakAt = 0L
    private var peak = 0.0
    private var localMin = 0.0
    private var candidateBase = 0.0
    // Rotation alone changes gravity direction but preserves its magnitude. Require
    // repeated dynamic samples of both signs, not a single bump when gripping the bar.
    private var rising = 0
    private var falling = 0
    private var observed = 0
    private var speed = 0.0
    // A pendulum turns the wrist smoothly. Pulling changes the load on the bar,
    // producing quicker changes in acceleration magnitude even with the same tilt.
    private var loadVariation = 0.0
    private var heldAtTop = false
    private var previousMagnitude = 0.0
    private val loadedTurn get() = speed >= 0.6 && loadVariation >= 16.0
    val working get() = loadVariation >= 8.0 || peak - candidateBase >= 16.0
    var lastMotionNs = 0L
        private set
    private var completed = false
    private var initialHangWasStill = false
    private var preparedHang = false
    private var alternateStillSince: Long? = null
    val blocked: Boolean get() = !settling && (displaced || returnFarFromHang)
    private var returnFarFromHang = false
    private var replacement: HangReturnState? = null

    fun takeReplacement(): HangReturnState? = replacement.also { replacement = null }
    var candidateStartNs: Long? = null
        private set

    fun reset() {
        window.clear()
        lastMotionNs = 0L
        hangMagnitude = 9.81
        anchored = false
        displaced = false
        settling = false
        quietSince = null
        completed = false
        initialHangWasStill = false
        preparedHang = false
        alternateStillSince = null
        replacement = null
        returnFarFromHang = false
        localMin = 0.0
        candidateBase = 0.0
        candidateStartNs = null
        returnedAt = null
    }

    /** Uses a still hang captured before counting as the initial gravity base. */
    fun prime(reference: HangReference, allowReplacement: Boolean) {
        reset()
        reference.direction.copyInto(hang)
        hangMagnitude = reference.magnitude
        anchored = true
        // The prepared grip may precede the actual hang. Use the same stillness
        // proposal and loaded return checks as for an unprimed start.
        initialHangWasStill = allowReplacement
        preparedHang = allowReplacement
    }

    private fun windowMeanMagnitude(): Double {
        var sum = 0.0
        for (sample in window) sum += magnitudeOf(sample)
        return (sum / window.size.coerceAtLeast(1)).coerceIn(8.5, 11.2)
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

    fun add(s: SensorSample): ProfiledMotionRepEvent? = if (unified) addUnified(s) else addFrozenV20(s)

    private fun addFrozenV20(s: SensorSample): ProfiledMotionRepEvent? {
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

    private fun addUnified(s: SensorSample): ProfiledMotionRepEvent? {
        val t = s.timestampNs
        val previous = window.lastOrNull()?.timestampNs
        if (previous != null && t - previous !in 1L..MAX_GAP_NS) {
            interrupt()
        }
        val rate = sqrt(s.gyroscopeX.toDouble() * s.gyroscopeX + s.gyroscopeY.toDouble() * s.gyroscopeY +
            s.gyroscopeZ.toDouble() * s.gyroscopeZ)
        if (s.sensorAccuracy == 0 || !rate.isFinite()) {
            interrupt()
            return null
        }
        window.addLast(s)
        while (t - window.first().timestampNs > WINDOW_NS) window.removeFirst()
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
            if (t - window.first().timestampNs >= ANCHOR_SPAN_NS) {
                direction.copyInto(hang)
                hangMagnitude = windowMeanMagnitude()
                anchored = true
                initialHangWasStill = watchForNewHang && !settling && window.all(::isStill)
                localMin = 0.0
            }
            return null
        }
        val angle = Math.toDegrees(acos(hang.indices.sumOf { hang[it] * direction[it] }.coerceIn(-1.0, 1.0)))
        // Protect the next pull even before the smoothed tilt crosses the departure
        // threshold. A smooth swing alone should not keep resetting the end timer.
        if (distinguishSwing && previous != null && rate >= 0.5 && angle <= UNIFIED_MAX_HANG_DEG) {
            val change = abs(magnitudeOf(s) - magnitudeOf(window[window.lastIndex - 1]))
            if (change >= 17.5 * (t - previous) / 1e9) lastMotionNs = t
        }
        returnFarFromHang = angle > MAX_OLD_RETURN_DEG
        if (angle > UNIFIED_MAX_HANG_DEG) displaced = true
        // A second still pose is only a proposal. Stillness alone cannot submit an event.
        if (initialHangWasStill && !completed && angle > UNIFIED_MAX_BASE_DEG &&
            (if (preparedHang) rate <= UNIFIED_QUIET_RATE else isStill(s))) {
            val stillSince = alternateStillSince ?: t.also { alternateStillSince = it }
            // A few noisy accelerometer readings need not erase a steady grip.
            // Require a quiet wrist throughout and a majority near gravity.
            if (t - stillSince >= ANCHOR_SPAN_NS && (!preparedHang || window.count(::isStill) > window.size / 2)) {
                val alternate = HangReturnState(unified = true, recovered = true, distinguishSwing = distinguishSwing)
                direction.copyInto(alternate.hang)
                alternate.hangMagnitude = windowMeanMagnitude()
                alternate.anchored = true
                window.forEach(alternate.window::addLast)
                replacement = alternate
                initialHangWasStill = false
            }
        } else {
            alternateStillSince = null
        }
        if (displaced && !settling && angle <= UNIFIED_MAX_HANG_DEG) {
            quietSince = null
            if (angle < 8.0) {
                displaced = false
                localMin = angle
            }
            return null
        }
        if (displaced || settling) {
            candidateStartNs = null
            returnedAt = null
            // After completing a rep on the bar, dropping off never re-anchors to a standing/walking pose.
            if (completed && displaced && !settling) return null
            if (rate > UNIFIED_QUIET_RATE) quietSince = null
            else if (t - (quietSince ?: t.also { quietSince = it }) >= UNIFIED_QUIET_HOLD_NS) {
                direction.copyInto(hang)
                hangMagnitude = windowMeanMagnitude()
                initialHangWasStill = false
                settling = false
                displaced = false
                quietSince = null
                completed = false
                localMin = 0.0
            }
            return null
        }
        val start = candidateStartNs
        if (start == null) {
            if (angle < localMin) localMin = angle
            if (localMin <= UNIFIED_MAX_BASE_DEG && angle >= localMin + UNIFIED_DEPARTURE_DEG) {
                candidateStartNs = t
                candidateBase = localMin
                peak = angle
                peakAt = t
                returnedAt = null
                rising = 0
                falling = 0
                speed = rate
                loadVariation = 0.0
                heldAtTop = false
                previousMagnitude = magnitudeOf(window.first())
                for (sample in window) {
                    val m = magnitudeOf(sample)
                    loadVariation += abs(m - previousMagnitude)
                    previousMagnitude = m
                    if (m > hangMagnitude + UNIFIED_DYNAMIC_MARGIN) rising++
                    if (m < hangMagnitude - UNIFIED_DYNAMIC_MARGIN) falling++
                }
            }
            return null
        }
        val magnitude = magnitudeOf(s)
        loadVariation += abs(magnitude - previousMagnitude)
        previousMagnitude = magnitude
        if (magnitude > hangMagnitude + UNIFIED_DYNAMIC_MARGIN) rising++
        if (magnitude < hangMagnitude - UNIFIED_DYNAMIC_MARGIN) falling++
        speed = maxOf(speed, rate)
        if (angle > peak) {
            peak = angle
            peakAt = t
        }
        if (t - start > UNIFIED_MAX_CYCLE_NS) {
            candidateStartNs = null
            returnedAt = null
            if (angle > UNIFIED_MAX_BASE_DEG) displaced = true else localMin = angle
            return null
        }
        // A moving hang can lift the valley above the fixed return band. Only
        // allow that shallower return with independent evidence of a loaded turn.
        if (rate <= UNIFIED_QUIET_RATE && angle >= peak - 2.0 && t - peakAt > 250_000_000L) heldAtTop = true
        val normalReturn = candidateBase + UNIFIED_RETURN_FRACTION * (peak - candidateBase)
        val returnThreshold = if (distinguishSwing && loadedTurn && !heldAtTop)
            maxOf(normalReturn, minOf(peak * 0.65, peak - 7.0)) else normalReturn
        if (angle > returnThreshold) {
            returnedAt = null
            return null
        }
        val crossing = returnedAt ?: t.also { returnedAt = it }
        if (t - crossing < UNIFIED_RETURN_HOLD_NS) return null
        val minRepNs = if (recovered) RECOVERED_MIN_REP_NS else UNIFIED_MIN_REP_NS
        // The replacement may put a mid-stroke valley inside the new return band.
        if (recovered && crossing - start < minRepNs && t - crossing < RECOVERED_EARLY_VALLEY_NS) return null
        candidateStartNs = null
        returnedAt = null
        localMin = angle
        // A slow pull can have little vibration. A short, smooth half-swing
        // cannot establish a rep just because the wrist reached a large angle.
        if (distinguishSwing && loadVariation < 8.0 &&
            (peak - candidateBase < 16.0 || crossing - start < 1_100_000_000L)) return null
        if (distinguishSwing && crossing - start < 800_000_000L &&
            peak - candidateBase < 16.0 && loadVariation < 30.0) return null
        if (minOf(rising, falling) < UNIFIED_MIN_DYNAMIC_SAMPLES) return null
        if (peak - candidateBase < UNIFIED_MIN_PROMINENCE_DEG) return null
        if (crossing - start !in minRepNs..UNIFIED_MAX_CYCLE_NS || peakAt == start) return null
        completed = true
        return ProfiledMotionRepEvent(start, peakAt, t, (t - start) / 1_000_000L, speed,
            Math.toRadians(peak - candidateBase), 0.0, .8)
    }

    private fun isStill(sample: SensorSample): Boolean {
        val x = sample.gyroscopeX.toDouble()
        val y = sample.gyroscopeY.toDouble()
        val z = sample.gyroscopeZ.toDouble()
        return x * x + y * y + z * z <= UNIFIED_QUIET_RATE * UNIFIED_QUIET_RATE &&
            abs(magnitudeOf(sample) - 9.81) < 0.35
    }
}
