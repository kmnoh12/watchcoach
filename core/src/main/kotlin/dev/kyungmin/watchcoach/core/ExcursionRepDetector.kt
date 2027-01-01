package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Streaming excursion counter for pull, fly/multi-axis, and horizontal press families.
 *
 * Instead of locking onto a single sensor axis from the first sample that crosses a velocity
 * threshold, this detector integrates bias-rejected wrist excursion over a bounded recent window,
 * finds the principal axis of the window, estimates the repetition period via autocorrelation,
 * and emits a repetition when an outward excursion returns past the hysteresis threshold.
 *
 * Multi-axis families track rotational excursion; pull and horizontal press track dynamic
 * linear acceleration excursion (falling back to rotational excursion when linear span is absent,
 * e.g. synthetic rotation-only fixtures).
 */
internal class ExcursionRepDetector(
    private val profile: ExerciseTrackingProfile,
    /** Sign of the watch X axis that points from the elbow toward the hand (+1 or -1); see [ForearmAxis]. */
    private val handwardX: Int = ForearmAxis.DEFAULT_HANDWARD_X,
    /** Pull-return v5: [finishOpenReturn] may count a pulldown whose return was cut off by the end of the set. */
    private val countSetEndReturn: Boolean = false,
    private val stabilizeReverseFlyStart: Boolean = false,
    private val requireActiveSetEndReturn: Boolean = false,
    /**
     * Pull-return v7: a pulldown rep ends with the arm back up in the wrist pose of the set's other returns. A return
     * that ends somewhere else (hands already off the bar or on the lap) is held back and only counts when another rep
     * follows it in the set's rhythm; a motion after the last rep is never followed by one, so it never counts.
     */
    private val requireReturnPose: Boolean = false,
    /**
     * Pull-return v8/v9: settling into the seat or the first jerk on the handle can close a tiny cycle before the first
     * return. An opening cycle in which the wrist barely turned waits, and counts only if the next one is as small.
     */
    private val rejectOpeningTwitch: Boolean = false,
    /**
     * Pull-return v13: the wrist can dip the wrong way just before the first pull. The opening
     * vote on that dip stayed for the first reps, so rep 1 was missed and rep 2 counted at its bottom (2027-01-01: 12
     * done, 11 counted; reproduced on 2026-12-25 set 2). Until the first rep counts, the set starts with the arms up:
     * the pull is the way the wrist turns farthest from that pose ([pullTurn]), or the largest move when it hardly turns.
     */
    private val revoteOpening: Boolean = false,
    /** Lat pulldown v10: a hand dropping after the bar is racked can slow down enough to look like a return. */
    private val requireFullPull: Boolean = false,
    /** Follow wrist rotation during a fast release without changing the acceleration signal used to count. */
    private val trackReturnTilt: Boolean = false,
    /**
     * Multi-axis v6 (machine fly): a pace that picks up mid-set can make the period estimate span two reps, and its spacing
     * then dropped a real rep. A separate full-size out-and-back needs only the fixed spacing floor.
     */
    private val countDistinctCycles: Boolean = false,
    /**
     * Slow reps between normal ones make the period estimate span two reps too, and its spacing dropped the normal ones
     * (2027-01-01, pulldown and dip with a changing tempo). Counts separate full cycles by the fixed spacing floor.
     */
    private val unevenTempo: Boolean = false,
    private val openingMotion: OpeningMotion? = null,
) {
    /** [turned] is the wrist's total rotation (rad) since the detector started. */
    private class Pose(val up: DoubleArray, val tilt: DoubleArray?)
    private class Point(val t: Long, val g: DoubleArray, val a: DoubleArray, val pose: Pose, val turned: Double)

    private val isPress = profile.family == MotionFamily.PRESS_RETURN
    private val isSeatedChestPress = profile.isSeatedChestPress
    private val isPull = profile.family == MotionFamily.PULL_RETURN
    private val isPressOrPull = isPress || isPull
    /** Pulldowns: the handle returns upward, so a rep ends when the hand is back up (not upright rows, which pull up). */
    private val isVerticalPull = isPull &&
        ExerciseMeasurementContracts.resolve(profile.exerciseId).recipe == MeasurementRecipe.VERTICAL_PULL
    /** The wide machine's handles swing the wrist far on every rep; straight bars can turn it less than [OPENING_DIP_TURN]. */
    private val openingTurn = if (revoteOpening && profile.exerciseId == "wide_pulldown_machine") OPENING_DIP_TURN else OPENING_TWITCH_TURN
    private val points = ArrayDeque<Point>()
    private val gBias = DoubleArray(3)
    private val gPos = DoubleArray(3)
    private val gSmooth = DoubleArray(3)
    private var gravInit = false
    private val grav = DoubleArray(3)
    private val tilt = DoubleArray(3)
    private val aBias = DoubleArray(3)
    private val aPos = DoubleArray(3)
    private val aSmooth = DoubleArray(3)
    private var hasSample = false
    private var lastNs = 0L
    private var analyzedNs = Long.MIN_VALUE
    private var deliveredNs = Long.MIN_VALUE
    private var gAxis: DoubleArray? = null
    private var aAxis: DoubleArray? = null
    private var maxGyroRate = 0.0
    private var turned = 0.0
    private var period = 2.5
    private var primeEndNs = Long.MIN_VALUE
    private var flipGuardNs = Long.MIN_VALUE
    private var lastRepIntervalNs = 0L
    private var lastActiveMotionNs = Long.MIN_VALUE
    private val pending = ArrayDeque<ProfiledMotionRepEvent>()
    /** The pulldown still on its way back up at the last analysis, when it already came back at least halfway. */
    private var openReturn: ProfiledMotionRepEvent? = null
    private var openReturnPose: Pose? = null
    /** The set's own top-of-rep wrist pose (unit gravity direction) and peak-to-trough excursion. */
    private class Return(val pose: Pose, val excursion: Double)
    private val recentReturns = ArrayDeque<Return>()
    /** An off-pose return waiting for a following rep; never released means it was not a rep. */
    private var heldReturn: ProfiledMotionRepEvent? = null
    private var heldPose: Pose? = null
    private var heldWaitNs = 0L

    val candidateStartNs: Long? get() = null

    fun reset() {
        points.clear()
        gBias.fill(0.0); gPos.fill(0.0); gSmooth.fill(0.0)
        gravInit = false; grav.fill(0.0); aBias.fill(0.0); aPos.fill(0.0); aSmooth.fill(0.0)
        hasSample = false; lastNs = 0L; analyzedNs = Long.MIN_VALUE; deliveredNs = Long.MIN_VALUE
        gAxis = null; aAxis = null; maxGyroRate = 0.0; period = 2.5; primeEndNs = Long.MIN_VALUE; flipGuardNs = Long.MIN_VALUE; lastRepIntervalNs = 0L; lastActiveMotionNs = Long.MIN_VALUE; pending.clear(); openReturn = null
        openingMotion?.reset()
        clearReturnPose()
    }

    private fun clearReturnPose() {
        openReturnPose = null; recentReturns.clear(); heldReturn = null; heldPose = null; heldWaitNs = 0L
    }

    /**
     * Keep the gravity, biases, and buffered history learned during still-hold priming,
     * while dropping any pending/delivered detections and axis/period locks.
     */
    fun beginCounting() {
        analyzedNs = Long.MIN_VALUE
        deliveredNs = Long.MIN_VALUE
        gAxis = null
        aAxis = null
        maxGyroRate = 0.0
        period = 2.5
        primeEndNs = Long.MIN_VALUE
        flipGuardNs = Long.MIN_VALUE
        lastRepIntervalNs = 0L
        lastActiveMotionNs = Long.MIN_VALUE
        pending.clear()
        openReturn = null
        openingMotion?.reset()
        clearReturnPose()
    }

    fun prime(samples: Iterable<SensorSample>) {
        if (!samples.iterator().hasNext()) return
        for (sample in samples) add(sample)
        val primedThroughNs = if (hasSample) lastNs else Long.MIN_VALUE
        beginCounting()
        primeEndNs = primedThroughNs
    }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        val t = sample.timestampNs
        val g = doubleArrayOf(
            sample.gyroscopeX.toDouble(),
            sample.gyroscopeY.toDouble(),
            sample.gyroscopeZ.toDouble(),
        )
        val a = doubleArrayOf(
            sample.accelerationX.toDouble(),
            sample.accelerationY.toDouble(),
            sample.accelerationZ.toDouble(),
        )
        if (sample.sensorAccuracy == 0 || t < 0L || g.any { !it.isFinite() } || a.any { !it.isFinite() }) {
            reset()
            return null
        }
        if (hasSample && t <= lastNs) return null
        if (hasSample && t - lastNs > 450_000_000L) reset()
        openingMotion?.observe(sample)
        val dt = if (!hasSample) 0.02 else (t - lastNs) / 1e9
        hasSample = true
        lastNs = t
        val gyroMag = maxOf(abs(g[0]), abs(g[1]), abs(g[2]))
        if (gyroMag > maxGyroRate) maxGyroRate = gyroMag
        turned += sqrt(g.sumOf { it * it }) * dt
        if (requireActiveSetEndReturn &&
            (gyroMag >= 0.25 || abs(sqrt(a.sumOf { it * it }) - 9.80665) >= 0.50)
        ) lastActiveMotionNs = t

        if (!gravInit) {
            a.copyInto(grav)
            if (trackReturnTilt) a.copyInto(tilt)
            gravInit = true
        } else {
            val gAlpha = 1.0 - exp(-dt / 0.8)
            for (c in 0..2) grav[c] += (a[c] - grav[c]) * gAlpha
            if (trackReturnTilt) {
                // Gravity rotates opposite the wrist in sensor coordinates. Correct drift
                // slowly with acceleration, as for the original gravity estimate.
                val x = tilt[0]; val y = tilt[1]; val z = tilt[2]
                tilt[0] += (g[2] * y - g[1] * z) * dt
                tilt[1] += (g[0] * z - g[2] * x) * dt
                tilt[2] += (g[1] * x - g[0] * y) * dt
                for (c in 0..2) tilt[c] += (a[c] - tilt[c]) * gAlpha
            }
        }

        val biasAlpha = 1.0 - exp(-dt / 1.5)
        val gDecay = exp(-dt / 6.0)
        val aDecay = exp(-dt / 4.0)
        val smoothAlpha = 1.0 - exp(-dt / 0.3)
        for (c in 0..2) {
            gBias[c] += (g[c] - gBias[c]) * biasAlpha
            gPos[c] = gPos[c] * gDecay + (g[c] - gBias[c]) * dt
            gSmooth[c] += (gPos[c] - gSmooth[c]) * smoothAlpha

            val dyn = a[c] - grav[c]
            aBias[c] += (dyn - aBias[c]) * biasAlpha
            aPos[c] = aPos[c] * aDecay + (dyn - aBias[c]) * dt
            aSmooth[c] += (aPos[c] - aSmooth[c]) * smoothAlpha
        }

        val pose = Pose(direction(grav), if (trackReturnTilt) direction(tilt) else null)
        points.addLast(Point(t, gSmooth.copyOf(), aSmooth.copyOf(), pose, turned))
        while (points.size > 1200 || points.first().t < t - 16_000_000_000L) points.removeFirst()
        if ((analyzedNs == Long.MIN_VALUE || t - analyzedNs >= 100_000_000L) &&
            t - points.first().t >= 1_000_000_000L
        ) {
            analyzedNs = t
            analyze()
        }
        return pending.removeFirstOrNull()
    }

    /**
     * Set end (pulldowns from pull-return v5): the last pull is done and the handle is on its way back up when the
     * set ends, so the return that would close it never comes (mag-grip lat pulldown 2026-11-21 set 2, note #39).
     * It counts when the hand already came back at least half of its pull. Called once, on a set the lifter ends.
     */
    fun finishOpenReturn(): ProfiledMotionRepEvent? {
        val open = openReturn?.takeIf { countSetEndReturn && pending.isEmpty() } ?: return null
        openReturn = null
        // Nothing follows a set-end return to confirm an off-pose or undersized motion.
        if (offPose(openReturnPose) || tooSmall(open)) return null
        deliveredNs = open.endTimestampNs
        return open
    }

    private fun direction(vector: DoubleArray): DoubleArray {
        val norm = sqrt(vector.sumOf { it * it }).coerceAtLeast(1e-9)
        return DoubleArray(3) { vector[it] / norm }
    }

    /** True when [pose] is clearly away from the set's recent return poses (needs a few counted returns first). */
    private fun offPose(pose: Pose?): Boolean {
        if (!requireReturnPose || pose == null || recentReturns.size < RETURN_POSE_MIN_REPS) return false
        fun similarity(current: DoubleArray, estimate: (Pose) -> DoubleArray): Double {
            val mean = DoubleArray(3) { c -> recentReturns.sumOf { estimate(it.pose)[c] } }
            val norm = sqrt(mean.sumOf { it * it }).coerceAtLeast(1e-9)
            return (0..2).sumOf { current[it] * mean[it] } / norm
        }
        val outside = similarity(pose.up) { it.up } < RETURN_POSE_MIN_COS
        val rotated = pose.tilt ?: return outside
        val tiltCos = similarity(rotated) { requireNotNull(it.tilt) }
        // A small disagreement can be acceleration at the top or gyro drift.
        // A clear turn during release is visible before the smoothed gravity catches up.
        return tiltCos < RETURN_POSE_MIN_COS && (outside || tiltCos < CLEAR_TURN_COS)
    }

    private fun rememberReturn(event: ProfiledMotionRepEvent, pose: Pose) {
        recentReturns.addLast(Return(pose, event.motionDisplacement))
        while (recentReturns.size > RETURN_POSE_WINDOW) recentReturns.removeFirst()
    }

    /** A small reversal at the end of a hand drop can clear the local hysteresis without a full pull. */
    private fun tooSmall(event: ProfiledMotionRepEvent): Boolean {
        if (!requireFullPull || recentReturns.size < RETURN_POSE_MIN_REPS) return false
        val typical = recentReturns.map { it.excursion }.sorted()[recentReturns.size / 2]
        return event.motionDisplacement < ACCEL_RETURN_FRACTION * typical
    }

    /**
     * Counts a detected return. With [requireReturnPose], an off-pose return is held instead; it is counted (before this
     * one) only when the next return comes within [HELD_RETURN_PERIODS] rep intervals of it.
     */
    private fun deliver(event: ProfiledMotionRepEvent, pose: Pose) {
        val held = heldReturn
        if (held != null) {
            heldReturn = null
            if (event.endTimestampNs - held.endTimestampNs <= heldWaitNs) {
                pending.addLast(held)
                heldPose?.let { rememberReturn(held, it) }
                pending.addLast(event)
                rememberReturn(event, pose)
                return
            }
        }
        if (offPose(pose)) {
            val interval = if (lastRepIntervalNs > 0L) lastRepIntervalNs else (period * 1e9).toLong()
            heldReturn = event; heldPose = pose
            heldWaitNs = (HELD_RETURN_PERIODS * interval).toLong()
            return
        }
        pending.addLast(event)
        if (requireReturnPose) rememberReturn(event, pose)
    }

    private fun analyze() {
        openReturn = null
        openReturnPose = null
        val history = points.toList()
        val n = history.size
        if (n < 10 || maxGyroRate < profile.minimumFeatureRate) return

        val useAccel = isPressOrPull && run {
            var minX = Double.POSITIVE_INFINITY; var maxX = Double.NEGATIVE_INFINITY
            for (p in history) {
                for (c in 0..2) {
                    if (p.a[c] < minX) minX = p.a[c]
                    if (p.a[c] > maxX) maxX = p.a[c]
                }
            }
            maxX - minX >= 0.08
        }

        val series = Array(n) { i -> if (useAccel) history[i].a else history[i].g }
        val mean = DoubleArray(3) { c -> series.sumOf { it[c] } / n }
        val cov = Array(3) { DoubleArray(3) }
        for (x in series) {
            for (a in 0..2) for (b in 0..2) cov[a][b] += (x[a] - mean[a]) * (x[b] - mean[b])
        }
        val prevAxis = if (useAccel) aAxis else gAxis
        var v = prevAxis?.copyOf() ?: doubleArrayOf(1.0, 0.7, 0.3)
        repeat(24) {
            val w = DoubleArray(3) { a -> (0..2).sumOf { b -> cov[a][b] * v[b] } }
            val norm = sqrt(w.sumOf { it * it }).coerceAtLeast(1e-12)
            v = DoubleArray(3) { w[it] / norm }
        }
        if (prevAxis != null && (useAccel || stabilizeReverseFlyStart && primeEndNs != Long.MIN_VALUE)) {
            val dot = (0..2).sumOf { v[it] * prevAxis[it] }
            if (dot < 0.0) for (c in 0..2) v[c] = -v[c]
        }
        // The accel excursion is velocity-like, so the scan counts when motion along +v stops. A press drives the
        // hand along the forearm toward the hand; pointing +v toward the elbow makes the count land when the
        // handles are back at the chest (one full push-and-return), independent of how the set happened to start.
        val forearmOriented = useAccel && isPress && abs(v[0]) >= FOREARM_AXIS_MIN_X
        if (forearmOriented && v[0] * handwardX > 0.0) for (c in 0..2) v[c] = -v[c]
        // Pulldowns used to keep the sign voted by the opening second (whichever way it moved most), so about half of
        // real lat pulldown sets (2026-10/11 captures) counted at the bottom of the pull instead of the return. Once the
        // window holds a few seconds of reps and its axis is clearly vertical, point +v up (the accelerometer reads +g
        // upward at rest) so the scan counts when the upward return stops. Earlier windows mix in the set-up motion and
        // keep the vote: oriented from the first window, synthetic pulldowns counted their first reps at the bottom.
        // The wait was 3 s, so on 9 of 26 real lat pulldown sets rep 1 still counted at the vote's end of the stroke, off
        // the beat of reps 2+ (2026-12-06 note: rep 1 "a little slow"). 1.75 s moves 5 of them onto the return with every
        // saved pull set's count unchanged; 1.25 s and below started changing counts.
        val motionStartNs = if (primeEndNs == Long.MIN_VALUE) history.first().t else max(primeEndNs, history.first().t)
        val primeAnchor = if (primeEndNs == Long.MIN_VALUE) 0 else {
            val idx = history.indexOfLast { it.t <= primeEndNs }
            if (idx < 0) 0 else idx
        }
        val pull = if (revoteOpening && useAccel && deliveredNs == Long.MIN_VALUE) pullTurn(history, primeAnchor) else null
        if (pull != null && (0..2).sumOf { v[it] * pull[it] } < 0.0) for (c in 0..2) v[c] = -v[c]
        val gravityOriented = pull == null && useAccel && isVerticalPull && history.last().t - motionStartNs >= GRAVITY_ORIENT_AFTER_NS && run {
            val gNorm = sqrt(grav.sumOf { it * it })
            gNorm > 1e-6 && abs((0..2).sumOf { v[it] * grav[it] }) / gNorm >= VERTICAL_AXIS_MIN_DOT
        }
        if (gravityOriented && (0..2).sumOf { v[it] * grav[it] } < 0.0) {
            for (c in 0..2) v[c] = -v[c]
            // Turning the sign over mid-set moves the count from one end of the stroke to the other, so the next
            // return-end lands only half a cycle after the last count; without this guard that half cycle was
            // counted as an extra rep (plate-loaded pulldown 2026-11-25 set 1: 13 counted for 12).
            if (prevAxis != null && deliveredNs != Long.MIN_VALUE) flipGuardNs = deliveredNs + (FLIP_GUARD_PERIODS * max(period * 1e9, lastRepIntervalNs.toDouble())).toLong()
        }
        val raw = DoubleArray(n) { i -> (0..2).sumOf { c -> series[i][c] * v[c] } }
        if ((prevAxis == null || revoteOpening && deliveredNs == Long.MIN_VALUE) && pull == null && !forearmOriented && !gravityOriented) {
            val base = raw[primeAnchor]
            var maxVal = base
            var minVal = base
            for (i in primeAnchor until n) {
                if (raw[i] > maxVal) maxVal = raw[i]
                if (raw[i] < minVal) minVal = raw[i]
            }
            val hi = maxVal - base
            val lo = base - minVal
            if (lo > hi) {
                for (c in 0..2) v[c] = -v[c]
                for (i in raw.indices) raw[i] = -raw[i]
            }
        }

        val sorted = raw.sorted()
        val span = sorted[(0.95 * (n - 1)).toInt()] - sorted[(0.05 * (n - 1)).toInt()]
        val activeSpan = if (primeAnchor == 0) {
            span
        } else {
            var aMin = Double.POSITIVE_INFINITY
            var aMax = Double.NEGATIVE_INFINITY
            for (i in primeAnchor until n) {
                if (raw[i] < aMin) aMin = raw[i]
                if (raw[i] > aMax) aMax = raw[i]
            }
            aMax - aMin
        }
        val spanFrac = if (useAccel) 0.42 else 0.45
        val retFrac = if (useAccel) ACCEL_RETURN_FRACTION else 0.70
        val sepFrac = if (useAccel) 0.74 else 0.60
        val minSepS = if (useAccel) 1.30 else 0.90
        val absThr = if (useAccel) 0.04 else 0.025
        val minSpan = if (useAccel) 0.08 else 0.05

        val threshold = max(absThr, span * spanFrac)
        // Do not lock the initial sign on a small pre-opening settle after the ready buzz.
        val lockSpan = if (stabilizeReverseFlyStart && !useAccel && prevAxis == null && primeEndNs != Long.MIN_VALUE) 0.25 else minSpan
        if (span < minSpan || activeSpan < lockSpan) return
        if (useAccel) aAxis = v else gAxis = v

        val dt = (history.last().t - history.first().t) / 1e9 / (n - 1)
        if (n * dt >= 6.0) {
            val center = raw.average()
            val centered = DoubleArray(n) { raw[it] - center }
            val ac = DoubleArray(minOf((6.0 / dt).toInt(), n / 2))
            val minLag = maxOf(1, (0.9 / dt).toInt())
            for (lag in minLag until ac.size) {
                var xy = 0.0; var xx = 0.0; var yy = 0.0
                for (i in lag until n) {
                    val a = centered[i]; val b = centered[i - lag]
                    xy += a * b; xx += a * a; yy += b * b
                }
                ac[lag] = xy / sqrt(xx * yy).coerceAtLeast(1e-12)
            }
            val minAc = if (useAccel) 0.25 else 0.30
            val peaks = (minLag until ac.size - 1).filter {
                ac[it] > minAc && ac[it] >= ac[it - 1] && ac[it] >= ac[it + 1]
            }
            val best = peaks.maxOfOrNull { ac[it] }
            val first = if (best == null) null else peaks.firstOrNull { ac[it] >= 0.85 * best }
            if (first != null) {
                // Alternating deep/shallow returns can produce a stronger peak every *two* reps.
                // Prefer a single cycle only if the running estimate agrees and the signal has its own peak there.
                val halfway = first / 2
                val half = if (isSeatedChestPress && forearmOriented && abs(first * dt * 0.5 - period) <= PERIOD_TOLERANCE * period) {
                    peaks.filter { abs(it - halfway) <= halfway * PERIOD_TOLERANCE }.maxByOrNull { ac[it] }
                } else null
                period = (half ?: first) * dt
            }
        }

        val scanStart = if (primeEndNs == Long.MIN_VALUE || history.first().t > primeEndNs) 0 else primeAnchor + 1
        if (scanStart >= n) return
        var low = raw[scanStart]; var high = low; var lowIndex = scanStart; var highIndex = scanStart; var returning = false
        var trough = low; var troughIndex = scanStart
        // Every analysis rescans the window, so an opening twitch lives only within one pass.
        var twitch: ProfiledMotionRepEvent? = null
        var twitchTurned = 0.0
        var twitchPose: Pose? = null
        fun commit(event: ProfiledMotionRepEvent, from: Int, to: Int) {
            if (openingMotion?.confirmed == false) return
            if (rejectOpeningTwitch && deliveredNs == Long.MIN_VALUE) {
                val turnedInRep = history[to].turned - history[from].turned
                val first = twitch
                val alike = first != null && turnedInRep <= OPENING_TWITCH_RATIO * twitchTurned
                if (!alike && turnedInRep < openingTurn) {
                    twitch = event; twitchTurned = turnedInRep; twitchPose = history[to].pose
                    return
                }
                if (alike && first != null) {
                    deliver(first, requireNotNull(twitchPose))
                    lastRepIntervalNs = minOf(event.endTimestampNs - first.endTimestampNs, MAX_GUARD_INTERVAL_NS)
                }
            }
            if (gravityOriented && tooSmall(event)) return
            deliver(event, history[to].pose)
            if (deliveredNs != Long.MIN_VALUE) lastRepIntervalNs = minOf(event.endTimestampNs - deliveredNs, MAX_GUARD_INTERVAL_NS)
            deliveredNs = event.endTimestampNs
        }
        for (i in scanStart + 1 until n) {
            val value = raw[i]
            if (!returning) {
                if (value < low) { low = value; lowIndex = i; high = value; highIndex = i }
                if (value > high) { high = value; highIndex = i }
                if (high - low >= threshold && high - value >= 0.2 * (high - low)) { returning = true; trough = value; troughIndex = i }
            } else if (value < trough) {
                trough = value; troughIndex = i
            } else if (value - trough >= threshold && high - value < max(threshold, retFrac * (high - low))) {
                // A return that stopped short and then a full new pull: restart from that bottom. Kept on the old low, an
                // unusually deep set-up motion or a few shallower reps merged every following rep into one over-long
                // cycle that was then dropped (mag-grip lat pulldown, 2026-11-21 sets 2 and 3).
                // Pull family only: the next pull proves the short one ended, so it is a rep when it came at least
                // halfway back. Replayed on recorded sets (2026-11-23) it fixed two lat pulldown sets and broke none;
                // on presses it added a false count, so they keep dropping cut-short returns.
                val start = history[lowIndex].t
                val rawTurn = history[highIndex].t
                val end = history[troughIndex].t
                val minSepNs = (max(minSepS, period * sepFrac) * 1e9).toLong()
                if (isPull && high - trough >= SHORT_RETURN_FRACTION * (high - low) &&
                    start < rawTurn && rawTurn < end && end > primeEndNs &&
                    end - start >= profile.minimumRepMs * 1_000_000L &&
                    end - start <= profile.maximumRepMs * 1_000_000L &&
                    (deliveredNs == Long.MIN_VALUE || end - deliveredNs >= minSepNs) && end >= flipGuardNs
                ) {
                    val turn = (rawTurn - 220_000_000L).coerceIn(start + 1_000_000L, (start + end) / 2L - 1_000_000L)
                    val durMs = (end - start) / 1_000_000L
                    val disp = 2.0 * (high - low)
                    commit(
                        ProfiledMotionRepEvent(
                            startTimestampNs = start,
                            turnaroundTimestampNs = turn,
                            endTimestampNs = end,
                            durationMs = durMs,
                            peakMotionRate = disp / (durMs / 1000.0).coerceAtLeast(0.2),
                            motionDisplacement = disp,
                            trajectorySpread = profile.minimumTrajectorySpread.coerceAtLeast(0.05),
                            confidence = 0.90,
                        ),
                        lowIndex, troughIndex,
                    )
                }
                low = trough; lowIndex = troughIndex; high = value; highIndex = i; returning = false
                continue
            }
            if (returning && high - value >= max(threshold, retFrac * (high - low))) {
                var start = history[lowIndex].t
                if (countDistinctCycles && history[i].t - start > profile.maximumRepMs * 1_000_000L &&
                    history[n - 1].t - history[i].t <= FRESH_RETURN_NS
                ) {
                    // A breather at the handles belongs to no rep: begin where the hand left the rest. Only for a return
                    // that just ended: a later rescan must not bring back handling from before the set.
                    val departure = departureIndex(raw, history, lowIndex, highIndex, REST_RISE_FRACTION * (high - low))
                    if (high - raw[departure] >= threshold) start = history[departure].t
                }
                val rawTurn = history[highIndex].t
                val end = history[i].t
                val minSepNs = (max(minSepS, period * sepFrac) * 1e9).toLong()
                // A first machine press starts by pushing the handle away. A sideways settle can
                // otherwise look like a full return before the first push, especially without priming.
                val openingPush = !isSeatedChestPress || !forearmOriented || deliveredNs != Long.MIN_VALUE ||
                    (handwardX * history[highIndex].a[0] < 0 &&
                        (lowIndex..highIndex).any { handwardX * history[it].a[0] >= threshold * FIRST_PUSH_FRACTION })
                // Pauses and a change of pace can make the period estimate span two cable fly reps.
                // Only bypass its adaptive spacing for a new, non-overlapping full-size excursion;
                // the fixed spacing floor and the normal return and duration checks still apply.
                val distinctCycle = (countDistinctCycles || unevenTempo || profile.exerciseId == "crossover_reverse_fly") &&
                    deliveredNs != Long.MIN_VALUE && start > deliveredNs && high - low >= (if (countDistinctCycles) DISTINCT_CYCLE_SPAN else retFrac) * span &&
                    end - deliveredNs >= (minSepS * 1e9).toLong()
                if (openingPush && start < rawTurn && rawTurn < end &&
                    end > primeEndNs &&
                    end - start >= profile.minimumRepMs * 1_000_000L &&
                    end - start <= profile.maximumRepMs * 1_000_000L &&
                    (deliveredNs == Long.MIN_VALUE || end - deliveredNs >= minSepNs || distinctCycle) && end >= flipGuardNs
                ) {
                    val turn = (rawTurn - 220_000_000L).coerceIn(start + 1_000_000L, (start + end) / 2L - 1_000_000L)
                    val durMs = (end - start) / 1_000_000L
                    val disp = 2.0 * (high - low)
                    val rate = disp / (durMs / 1000.0).coerceAtLeast(0.2)
                    commit(
                        ProfiledMotionRepEvent(
                            startTimestampNs = start,
                            turnaroundTimestampNs = turn,
                            endTimestampNs = end,
                            durationMs = durMs,
                            peakMotionRate = rate,
                            motionDisplacement = disp,
                            trajectorySpread = profile.minimumTrajectorySpread.coerceAtLeast(0.05),
                            confidence = 0.90,
                        ),
                        lowIndex, i,
                    )
                }
                low = value; high = value; lowIndex = i; highIndex = i; returning = false
            }
        }
        // Only an upward-oriented pulldown axis says which half is the return (+v up).
        if (countSetEndReturn && gravityOriented && high - low >= threshold && lowIndex < highIndex) {
            // The excursion is velocity-like: its negative lobe is the pull, the positive lobe after it the return.
            var pullStart = lowIndex
            while (pullStart > scanStart && raw[pullStart - 1] < 0.0) pullStart--
            var pulled = 0.0
            var returned = 0.0
            var crossed = false
            for (i in pullStart until n) {
                if (!crossed && raw[i] >= 0.0 && i > lowIndex) crossed = true
                if (!crossed) pulled -= minOf(raw[i], 0.0) else returned += max(raw[i], 0.0)
            }
            val start = history[lowIndex].t
            val rawTurn = history[highIndex].t
            val end = history[n - 1].t
            val minSepNs = (max(minSepS, period * sepFrac) * 1e9).toLong()
            // A cut-off rep is never longer than one full rep cycle of this set. A slow pull after the last rep
            // (lowering the stack to re-rack, lat pulldown 2026-11-04 set 4: 3.0 s against a 2.6 s cycle) is not a rep.
            if (crossed && pulled > 0.0 && returned >= SET_END_RETURN_FRACTION * pulled &&
                (!requireActiveSetEndReturn || lastActiveMotionNs != Long.MIN_VALUE && end - lastActiveMotionNs <= 500_000_000L) &&
                lastRepIntervalNs > 0L && end - start <= lastRepIntervalNs &&
                start < rawTurn && rawTurn < end && end > primeEndNs &&
                end - start >= profile.minimumRepMs * 1_000_000L &&
                end - start <= profile.maximumRepMs * 1_000_000L &&
                (deliveredNs == Long.MIN_VALUE || start > deliveredNs && end - deliveredNs >= minSepNs) && end >= flipGuardNs
            ) {
                val durMs = (end - start) / 1_000_000L
                val disp = 2.0 * (high - low)
                openReturn = ProfiledMotionRepEvent(
                    startTimestampNs = start,
                    turnaroundTimestampNs = (rawTurn - 220_000_000L).coerceIn(start + 1_000_000L, (start + end) / 2L - 1_000_000L),
                    endTimestampNs = end,
                    durationMs = durMs,
                    peakMotionRate = disp / (durMs / 1000.0).coerceAtLeast(0.2),
                    motionDisplacement = disp,
                    trajectorySpread = profile.minimumTrajectorySpread.coerceAtLeast(0.05),
                    confidence = 0.90,
                )
                openReturnPose = history[n - 1].pose
            }
        }
    }

    /** Change of the measured gravity from the arms-up start to the farthest wrist pose since, once that is a clear turn. */
    private fun pullTurn(history: List<Point>, start: Int): DoubleArray? {
        val top = history[start].pose.up
        fun turn(point: Point) = DoubleArray(3) { point.pose.up[it] - top[it] }
        return (start until history.size).map { turn(history[it]) }.maxByOrNull { d -> d.sumOf { it * it } }
            ?.takeIf { d -> sqrt(d.sumOf { it * it }) >= PULL_TURN_MIN }
    }

    /** Walks back from the peak while the hand was still clearly moving out; a rest before that is not part of the stroke. */
    private fun departureIndex(raw: DoubleArray, history: List<Point>, low: Int, high: Int, minimumRise: Double): Int {
        var at = high
        while (at > low) {
            var before = at
            while (before > low && history[at].t - history[before].t < REST_STEP_NS) before--
            // The turnaround itself is slow too: never stop there.
            if (raw[at] - raw[before] < minimumRise && raw[high] - raw[at] >= DEPARTED_FRACTION * (raw[high] - raw[low])) return at
            at = before
        }
        return low
    }

    private companion object {
        /** Multi-axis v6: over [REST_STEP_NS] a moving stroke rises by at least this share of its height; a resting hand does not. */
        const val REST_RISE_FRACTION = 0.05
        const val REST_STEP_NS = 300_000_000L
        const val DEPARTED_FRACTION = 0.4
        const val FRESH_RETURN_NS = 500_000_000L

        /** Multi-axis v6: a separate cycle this large (share of the recent span) is a rep even when reps get faster and shorter. */
        const val DISTINCT_CYCLE_SPAN = 0.5

        const val PERIOD_TOLERANCE = 0.15

        /**
         * Wrist rotation (rad) an opening pulldown cycle needs to count at once. recorded lat and plate pulldowns (2026-10-19..12-21):
         * openings that closed before the first return turned 0.14-0.50, first reps counted at their return 0.94 or more.
         */
        const val OPENING_TWITCH_TURN = 0.6

        /** A dip and the start of the pull together turned up to 0.9 in simulation; real wide-machine first reps 1.8 or more. */
        const val OPENING_DIP_TURN = 1.0

        /** Filtered gravity has to move this far (about 14 deg) from the arms-up pose before it names the pull direction. */
        const val PULL_TURN_MIN = 0.25

        /** The next cycle turns little more than the opening one (a wrist that hardly turns): both are reps. Twitches: 2.5-8. */
        const val OPENING_TWITCH_RATIO = 2.4
        const val FIRST_PUSH_FRACTION = 0.20

        /** The principal motion axis must lie mostly along the forearm before its direction is trusted. */
        const val FOREARM_AXIS_MIN_X = 0.5

        /** A pulldown axis must be at least this aligned with gravity before up/down decides its sign. */
        const val VERTICAL_AXIS_MIN_DOT = 0.5

        /** Seconds of post-preparation history a pulldown window needs before gravity, not the opening vote, sets the sign. */
        const val GRAVITY_ORIENT_AFTER_NS = 1_750_000_000L

        /** After a mid-set sign flip, the next count must come at least this many periods after the last one. */
        const val FLIP_GUARD_PERIODS = 0.9

        /** Longest rep interval trusted for the flip guard (a rest pause must not swallow the next rep). */
        const val MAX_GUARD_INTERVAL_NS = 5_000_000_000L

        /** A cut-short return still counts when it covered this share of its pull before the next pull began. */
        const val SHORT_RETURN_FRACTION = 0.5

        /** A pulldown return cut off by the end of the set counts once it covered this share of its pull. */
        const val SET_END_RETURN_FRACTION = 0.5

        /**
         * Return pose (pull v7). Replaying 33 real lat / one-arm / plate-loaded pulldown sets (2026-10-19..11-25), every
         * return from a set's 4th count on ended within 5.9 deg of the set's last 5 counted returns; the four motions
         * after the last rep that v6 counted as an extra rep ended 11.7, 11.7, 39 and 93 deg away. 8.5 deg is between.
         */
        private const val RETURN_POSE_DEGREES = 8.5
        val RETURN_POSE_MIN_COS = kotlin.math.cos(Math.toRadians(RETURN_POSE_DEGREES))
        val CLEAR_TURN_COS = kotlin.math.cos(Math.toRadians(2 * RETURN_POSE_DEGREES))
        const val ACCEL_RETURN_FRACTION = 0.60
        const val RETURN_POSE_MIN_REPS = 3
        const val RETURN_POSE_WINDOW = 5

        /** An off-pose return still counts when the next return follows within this many rep intervals. */
        const val HELD_RETURN_PERIODS = 1.6
    }
}

/**
 * Which way the watch X axis (toward the 3 o'clock edge of the device) points along the forearm.
 *
 * The wearer always reads the display upright. On the left wrist the display's right edge faces the hand,
 * on the right wrist it faces the elbow (true on either side of the wrist). A display rotated by 180°
 * (crown worn the other way) flips the device axis relative to the display. Unknown side keeps the left-wrist
 * default.
 */
object ForearmAxis {
    const val DEFAULT_HANDWARD_X = 1
    const val PAYLOAD_KEY = "forearmHandwardX"

    fun handwardX(side: String?, displayRotatedHalfTurn: Boolean): Int {
        val bySide = if (side == "RIGHT") -1 else 1
        return if (displayRotatedHalfTurn) -bySide else bySide
    }

    /**
     * Watch Y axis relative to the upright display: -1 when the watch is worn half a turn around. Recovered from the two
     * values every set already carries, so a restored set and the phone's replay see the same mounting as the live count.
     */
    fun displayUpY(patternWearing: String?, handwardX: Int): Int {
        val side = runCatching { PatternWearingContext.decode(patternWearing.orEmpty()).side }.getOrNull()
        return if (handwardX == handwardX(side, displayRotatedHalfTurn = false)) 1 else -1
    }

    fun decode(value: String?): Int = when (value?.trim()) {
        "-1" -> -1
        else -> DEFAULT_HANDWARD_X
    }
}
