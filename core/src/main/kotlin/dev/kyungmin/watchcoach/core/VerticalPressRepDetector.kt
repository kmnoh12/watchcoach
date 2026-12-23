package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

data class VerticalPressSignal(val timestampNs: Long, val acceleration: Double, val velocityProxy: Double)

/**
 * Causal vertical press candidate. V2 reverses the stroke order only for descending lunges.
 * Gravity direction/bias: 2.5 s time constant; leaky integration: 0.75 s; smoothing: 80 ms.
 * The signed velocity proxy preserves ascent/return, but is NOT physical velocity or joint ROM.
 * No camera, target count, set-length percentile, future samples, or end-of-set completion.
 * Constants are frozen with this algorithm ID; changing them requires a new version.
 */
class VerticalPressRepDetector(
    private val profile: ExerciseTrackingProfile = ExerciseTrackingProfiles.resolve("dumbbell_shoulder_press"),
) {
    val maximumCycleNs: Long get() = profile.maximumRepMs * 1_000_000L

    private val descending = profile.id.substringBefore('+') == "vertical-press-return-family-v2" &&
        profile.exerciseId in setOf("bulgarian_split_squat", "walking_lunge_dumbbell", "walking_lunge_barbell",
            "reverse_lunge", "lateral_lunge", "curtsy_lunge")
    private var brakingImpulse = 0.0

    /**
     * V3: after the weight lands, the leaky velocity keeps sinking for a second or two on a wrist that no longer moves,
     * and closed as a return (machine shoulder press 2026-11-24, 12-09: one rep more while sitting still). A return ends
     * with the hand still moving or just stopped, so one that closes on a wrist already still is not a rep.
     */
    private val rejectShortPress = profile.id.substringBefore('+') == "vertical-press-return-family-v4"
    private val ascents = ArrayList<Double>()
    private val rejectStillReturn = rejectShortPress || profile.id.substringBefore('+') == "vertical-press-return-family-v3"
    private var slowMagnitude = 0.0
    private var turnActivity = 0.0
    private var shakeActivity = 0.0
    private var lastMovingNs = 0L
    // How much this set's own reps move, so a slow lifter's gentle return is not taken for stillness.
    private var repTurnSum = 0.0
    private var repShakeSum = 0.0
    private var repSamples = 0
    private val repTurns = ArrayList<Double>()
    private val repShakes = ArrayList<Double>()

    private var lastNs: Long? = null
    private var gravity: DoubleArray? = null
    private var bias = 9.80665
    private var velocity = 0.0
    private var smoothed = 0.0
    private var direction = 0
    private var startNs = 0L
    private var area = 0.0
    private var peak = 0.0
    private var minimumMagnitude = Double.POSITIVE_INFINITY
    private var maximumMagnitude = Double.NEGATIVE_INFINITY
    private var quietNs: Long? = null
    private var lastCommittedEndNs: Long? = null
    private data class Ascent(val start: Long, val turn: Long, val area: Double, val peak: Double,
        val minimumMagnitude: Double, val maximumMagnitude: Double)
    private var ascent: Ascent? = null
    var latestSignal: VerticalPressSignal? = null
        private set
    val candidateStartNs: Long? get() = ascent?.start ?: startNs.takeIf { direction == 1 }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        val a = doubleArrayOf(sample.accelerationX.toDouble(), sample.accelerationY.toDouble(), sample.accelerationZ.toDouble())
        if (sample.sensorAccuracy == 0 || a.any { !it.isFinite() } || sample.timestampNs < 0) {
            reset(); return null
        }
        val previous = lastNs
        if (previous != null && sample.timestampNs <= previous) return null
        if (gravity == null || previous != null && sample.timestampNs - previous > 450_000_000L) {
            reset(); gravity = a; lastNs = sample.timestampNs; return null
        }
        val t = sample.timestampNs
        val dt = (t - requireNotNull(previous)) / 1e9
        lastNs = t
        val g = requireNotNull(gravity)
        val alpha = 1.0 - exp(-dt / 2.5)
        for (i in 0..2) g[i] += (a[i] - g[i]) * alpha
        val magnitude = sqrt(g.sumOf { it * it })
        if (magnitude < 1.0) { reset(); return null }
        val projected = a.indices.sumOf { a[it] * g[it] / magnitude }
        bias += (projected - bias) * alpha
        val acceleration = projected - bias
        velocity = exp(-dt / .75) * velocity + acceleration * dt
        smoothed += (velocity - smoothed) * (1.0 - exp(-dt / .08))
        latestSignal = VerticalPressSignal(t, acceleration, smoothed)
        val rawMagnitude = sqrt(a.sumOf { it * it })
        if (rejectStillReturn) {
            val turn = sqrt((sample.gyroscopeX * sample.gyroscopeX + sample.gyroscopeY * sample.gyroscopeY +
                sample.gyroscopeZ * sample.gyroscopeZ).toDouble())
            val fast = 1.0 - exp(-dt / .2)
            if (slowMagnitude == 0.0) slowMagnitude = rawMagnitude
            slowMagnitude += (rawMagnitude - slowMagnitude) * (1.0 - exp(-dt))
            if (turn.isFinite()) turnActivity += (turn - turnActivity) * fast
            shakeActivity += (abs(rawMagnitude - slowMagnitude) - shakeActivity) * fast
            if (turnActivity > stillLevel(repTurns) || shakeActivity > stillLevel(repShakes)) lastMovingNs = t
            repTurnSum += turnActivity; repShakeSum += shakeActivity; repSamples++
        }
        val phaseRate = if (descending) -smoothed else smoothed
        val next = when { phaseRate > profile.minimumFeatureRate -> 1; phaseRate < -profile.minimumFeatureRate -> -1; else -> 0 }
        var event: ProfiledMotionRepEvent? = null
        if (direction != 0) {
            minimumMagnitude = minOf(minimumMagnitude, rawMagnitude)
            maximumMagnitude = maxOf(maximumMagnitude, rawMagnitude)
            area += abs(smoothed) * dt
            peak = max(peak, abs(smoothed))
            // The leaky velocity rebounds above zero even when the wrist stays at the bottom.
            // An actual rise must also be braked by measured downward acceleration, not exponential decay.
            if (descending && direction == -1) brakingImpulse = maxOf(0.0, brakingImpulse - acceleration * dt)
            if (next != 0 && next != direction) event = close(t)
            // Return has slowed after its negative peak. Both signed lobes must already be valid.
            else if (direction == -1 && phaseRate > -peak * .5 && area >= profile.minimumLobeDisplacement) event = close(t)
            else if (abs(smoothed) < profile.minimumFeatureRate / 2) {
                val quiet = quietNs
                if (quiet == null) quietNs = t
                else if (t - quiet >= 120_000_000L) event = close(t)
            } else quietNs = null
            if (direction != 0 && t - startNs > profile.maximumLobeMs * 1_000_000L) close(t)
        }
        if (direction == 0 && next != 0) {
            direction = next; startNs = t; area = 0.0; peak = abs(smoothed); quietNs = null
            if (next == 1) { repTurnSum = 0.0; repShakeSum = 0.0; repSamples = 0 }
            brakingImpulse = 0.0
            minimumMagnitude = rawMagnitude; maximumMagnitude = rawMagnitude
        }
        if (ascent?.let { t - it.start > maximumCycleNs } == true) ascent = null
        return event
    }

    /** Keep only the gravity estimate acquired during the stationary preparation interval. */
    fun beginCounting() {
        velocity = 0.0; smoothed = 0.0; direction = 0; ascent = null; quietNs = null
        startNs = 0; area = 0.0; peak = 0.0; latestSignal = null
        lastCommittedEndNs = null
        repTurnSum = 0.0; repShakeSum = 0.0; repSamples = 0; ascents.clear(); repTurns.clear(); repShakes.clear()
    }

    private fun close(t: Long): ProfiledMotionRepEvent? {
        if (descending && direction == -1 && brakingImpulse < maxOf(profile.minimumFeatureRate, peak * .35)) {
            // A bottom hold may split the return into a filter tail and a later, genuine ascent.
            // Retain the measured descent; its normal cycle deadline still applies.
            direction = 0; quietNs = null; return null
        }
        val valid = t - startNs in profile.minimumLobeMs * 1_000_000L..profile.maximumLobeMs * 1_000_000L &&
            area >= profile.minimumLobeDisplacement
        var result: ProfiledMotionRepEvent? = null
        if (valid && direction == 1) ascent = Ascent(startNs, t, area, peak, minimumMagnitude, maximumMagnitude)
        else if (valid && direction == -1 && ascent != null) {
            val up = requireNotNull(ascent)
            // A rotating gravity vector alone can fool a lagging direction filter. Translation
            // must also change raw acceleration magnitude by at least 0.35 m/s² over the cycle.
            val translationSpan = maxOf(up.maximumMagnitude, maximumMagnitude) - minOf(up.minimumMagnitude, minimumMagnitude)
            val separated = lastCommittedEndNs?.let { up.start - it >= profile.minimumSeparationMs * 1_000_000L } ?: true
            // A small lift while releasing the handles can precede a large drop. Compare the
            // lift alone with this set's completed presses, independent of the target or load.
            val shortPress = rejectShortPress && ascents.size >= LEARNED_REPS &&
                up.area < 0.5 * ascents.sorted()[ascents.size / 2]
            if (!shortPress && t - up.start in profile.minimumRepMs * 1_000_000L..maximumCycleNs && translationSpan >= .35 && separated &&
                !(rejectStillReturn && t - lastMovingNs >= STILL_BEFORE_CLOSE_NS)) {
                result = ProfiledMotionRepEvent(up.start, up.turn, t, (t - up.start) / 1_000_000,
                    max(up.peak, peak), up.area + area, 0.0, .65)
                if (rejectShortPress) ascents += up.area
                lastCommittedEndNs = t
                if (rejectStillReturn && repSamples > 0) {
                    repTurns += repTurnSum / repSamples; repShakes += repShakeSum / repSamples
                }
            }
            ascent = null
        } else ascent = null
        direction = 0; quietNs = null
        return result
    }

    private companion object {
        // 873 recorded shoulder-press counts: a return inside a set closes on a moving wrist (0 s still); the ones after the
        // weight landed close 0.3-1.3 s after the wrist last moved a quarter as much as in this set's reps.
        const val STILL_LEVEL = .15
        const val STILL_FRACTION = .25
        const val STILL_BEFORE_CLOSE_NS = 250_000_000L
        const val LEARNED_REPS = 2
    }

    private fun stillLevel(reps: List<Double>): Double =
        if (reps.size < LEARNED_REPS) STILL_LEVEL else max(STILL_LEVEL, STILL_FRACTION * reps.sorted()[reps.size / 2])

    private fun reset() {
        slowMagnitude = 0.0; turnActivity = 0.0; shakeActivity = 0.0; lastMovingNs = 0L
        gravity = null; bias = 9.80665; lastNs = null; beginCounting()
    }
}
