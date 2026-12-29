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

    private val version = profile.id.substringBefore('+')
    private val lunge = if (version in setOf(LungeTravel.WALK_FILTER, LungeTravel.ID) &&
        profile.exerciseId in LungeTravel.exercises) LungeTravel(version == LungeTravel.ID) else null
    val slowLunge: Boolean get() = lunge?.slowStroke == true
    private val descending = lunge != null || profile.id.substringBefore('+') == "vertical-press-return-family-v2" &&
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
    private val ascentPeaks = ArrayList<Double>()

    /**
     * V5 is v3 with a cleaner finish. The bump of a landing weight opened a press that never came back and kept the set
     * open for a whole maximum rep (8 s) on a wrist that no longer moved; only a rise the size of this set's presses, or a
     * wrist still moving, may wait for its return now. Putting the dumbbells down turns the forearm over, see [putDown].
     */
    private val cleanFinish = profile.id.substringBefore('+') == "vertical-press-return-family-v5"
    private val watchPutDown = cleanFinish && profile.exerciseId == "dumbbell_shoulder_press"
    private val pose = DoubleArray(3) // where gravity points on the watch, 0.25 s average
    private val repEndPose = DoubleArray(3) // sum of the directions this set's reps ended in
    private var calmSinceNs = 0L
    private var longestCalmNs = 0L
    private val rejectStillReturn = rejectShortPress || cleanFinish || profile.id.substringBefore('+') == "vertical-press-return-family-v3"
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
    val candidateStartNs: Long? get() = if (cleanFinish) {
        ascent?.takeUnless { reboundRise(it) }?.start
            ?: startNs.takeIf { direction == 1 && (lastNs ?: 0L) - lastMovingNs < STILL_BEFORE_CLOSE_NS }
    } else ascent?.start ?: startNs.takeIf { direction == 1 }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        val a = doubleArrayOf(sample.accelerationX.toDouble(), sample.accelerationY.toDouble(), sample.accelerationZ.toDouble())
        if (sample.sensorAccuracy == 0 || a.any { !it.isFinite() } || sample.timestampNs < 0) {
            reset(); return null
        }
        val previous = lastNs
        if (previous != null && sample.timestampNs <= previous) return null
        if (gravity == null || previous != null && sample.timestampNs - previous > 450_000_000L) {
            reset(); gravity = a; a.copyInto(pose); lastNs = sample.timestampNs; return null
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
        if (watchPutDown) {
            for (i in 0..2) pose[i] += (a[i] - pose[i]) * (1.0 - exp(-dt / .25))
            // Only a hold with the forearm still upright: lying on the thighs afterwards is quiet too.
            if (repTurns.size >= LEARNED_REPS && !turnedOver() && turnActivity < CALM_FRACTION * repTurns.sorted()[repTurns.size / 2]) {
                if (calmSinceNs == 0L) calmSinceNs = t
                longestCalmNs = max(longestCalmNs, t - calmSinceNs)
            } else calmSinceNs = 0L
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
            if (next == 1) { repTurnSum = 0.0; repShakeSum = 0.0; repSamples = 0; calmSinceNs = 0L; longestCalmNs = 0L }
            brakingImpulse = 0.0
            minimumMagnitude = rawMagnitude; maximumMagnitude = rawMagnitude
        }
        if (ascent?.let { t - it.start > maximumCycleNs } == true) ascent = null
        return event
    }

    /** Keep only the gravity estimate acquired during the stationary preparation interval. */
    fun beginCounting() {
        lunge?.reset()
        velocity = 0.0; smoothed = 0.0; direction = 0; ascent = null; quietNs = null
        startNs = 0; area = 0.0; peak = 0.0; latestSignal = null
        lastCommittedEndNs = null
        repTurnSum = 0.0; repShakeSum = 0.0; repSamples = 0; ascents.clear(); ascentPeaks.clear(); repTurns.clear(); repShakes.clear()
        repEndPose.fill(0.0); calmSinceNs = 0L; longestCalmNs = 0L
    }

    private fun turnedOver(): Boolean = pose.indices.sumOf { pose[it] * repEndPose[it] } < 0.0

    private fun shortRise(up: Ascent): Boolean =
        ascents.size >= LEARNED_REPS && up.area < 0.5 * ascents.sorted()[ascents.size / 2]

    /**
     * A stack landing decelerates briskly and then decays in the 0.75 s leaky filter while the wrist sits still; its
     * tail can push [Ascent.area] slightly past half of a real press even though its peak stays weak. Only suppresses
     * set-end waiting; counting still accepts any real return.
     */
    private fun reboundRise(up: Ascent): Boolean = shortRise(up) ||
        ascents.size >= LEARNED_REPS &&
        up.area < 0.65 * ascents.sorted()[ascents.size / 2] &&
        up.peak < 0.55 * ascentPeaks.sorted()[ascentPeaks.size / 2]

    /**
     * A shoulder press comes back with the forearm upright. When it ends turned over instead, the dumbbells went down to the
     * thighs: no rep if they were not pressed up first, or were held at the top before. A full press lowered straight down
     * in one go still counts.
     */
    private fun putDown(up: Ascent): Boolean = watchPutDown && ascents.size >= LEARNED_REPS &&
        turnedOver() && (shortRise(up) || longestCalmNs >= HELD_BEFORE_PUT_DOWN_NS)

    private fun close(t: Long): ProfiledMotionRepEvent? {
        val brakingFloor = lunge?.brakingFloor(profile.minimumFeatureRate, t - (ascent?.start ?: startNs))
            ?: profile.minimumFeatureRate
        if (descending && direction == -1 && brakingImpulse < maxOf(brakingFloor, peak * .35)) {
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
            val shortPress = rejectShortPress && shortRise(up) || putDown(up)
            if (!shortPress && t - up.start in profile.minimumRepMs * 1_000_000L..maximumCycleNs && translationSpan >= .35 && separated &&
                !(rejectStillReturn && t - lastMovingNs >= STILL_BEFORE_CLOSE_NS) &&
                lunge?.accepts(up.area + area, t - up.start, brakingImpulse < profile.minimumFeatureRate) != false) {
                result = ProfiledMotionRepEvent(up.start, up.turn, t, (t - up.start) / 1_000_000,
                    max(up.peak, peak), up.area + area, 0.0, .65)
                if (rejectShortPress || cleanFinish) { ascents += up.area; ascentPeaks += up.peak }
                if (watchPutDown) { val size = sqrt(pose.sumOf { it * it }); for (i in 0..2) repEndPose[i] += pose[i] / size }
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

        const val CALM_FRACTION = .5
        const val HELD_BEFORE_PUT_DOWN_NS = 800_000_000L
    }

    private fun stillLevel(reps: List<Double>): Double =
        if (reps.size < LEARNED_REPS) STILL_LEVEL else max(STILL_LEVEL, STILL_FRACTION * reps.sorted()[reps.size / 2])

    private fun reset() {
        slowMagnitude = 0.0; turnActivity = 0.0; shakeActivity = 0.0; lastMovingNs = 0L
        pose.fill(0.0); gravity = null; bias = 9.80665; lastNs = null; beginCounting()
    }
}
