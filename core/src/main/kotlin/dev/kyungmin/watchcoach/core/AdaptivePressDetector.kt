package dev.kyungmin.watchcoach.core

import kotlin.math.*

/** Learns one unsigned line of travel from recent acceleration excursions. No fixed device or world axis. */
internal class AdaptivePressDetector(
    private val bench: Boolean,
    private val transitionBlend: Double = 0.0,
    private val recoverRapid: Boolean = true,
    private val helper: Boolean = false,
    private val rejectMidStrokePlacement: Boolean = false,
    private val gravityMode: GravityMode = GravityMode.NONE,
    // translation-press v5, flat machine bench (handles start at the chest): accept the watch's own
    // start-gate window (up to 0.9 rad/s) as the gravity reference, count a rep only as a press
    // against gravity followed by its lowering, and not a press answered by only part of a return.
    private val watchPrime: Boolean = false,
    // machine bench v1: gravity and the travel axis come from the counted samples, never from the prime window.
    private val streamGravity: Boolean = false,
    private val checkBenchOpeningReturn: Boolean = false,
    private val recoverBenchOpeningBoundary: Boolean = false,
    private val allowSoftLowering: Boolean = false,
    // Incline v9: check gravity-relative travel before recovering a weak or misdirected first descent.
    private val verifyFirstDescent: Boolean = false,
    private val openingDirection: OpeningDirection = if (watchPrime || streamGravity) OpeningDirection.UP else OpeningDirection.ANY,
    /**
     * Press v10, seated chest presses: the handles start at the chest and the push drives the forearm toward the hand, so the
     * sign of the watch X axis that points to the hand ([ForearmAxis]) tells the push from the return. 0 = not used.
     * Without it the first pair after a set-up move could be return-then-push: 7 of 38 recorded sets (2026-10-19..12-14)
     * then counted every rep half a cycle early, while still pushing.
     */
    private val openingPushX: Int = 0,
    waitForBenchReturn: Boolean = false,
    private val heldDescent: Boolean = false,
    /**
     * v11: a rest in the middle of a set neither turns the learned travel axis around, nor splits a return into two
     * halves that are both too small, nor counts as rep time in the cadence check.
     */
    private val bridgeRests: Boolean = false,
    private val recoverSlowReturn: Boolean = false,
    private val baselineTau: Double = BASE_TAU,
) {
    enum class GravityMode { NONE, QUIET_START, PREPARED }
    enum class OpeningDirection { ANY, UP, DOWN }

    companion object {
        const val ID = "adaptive-press-return-v1"
        private const val BASE_TAU = 0.52
        private const val SLOW_BASE_TAU = 1.5
        private const val SLOW_MIN_CYCLE_NS = 3_300_000_000L
        private const val SLOW_MIN_HALF_NS = 1_150_000_000L
        private const val SLOW_CONFIRM_NS = 250_000_000L
        private const val SLOW_OVERLAP_NS = 300_000_000L
        private const val DECAY_TAU = 0.70
        private const val CENTER_TAU = 0.65
        private const val SMOOTHING_TAU = 0.12
        private const val CROSSING = 0.036
        private const val STOP = 0.016
        private const val INITIAL_BALANCE = 0.18
        private const val RELATIVE_LOBE = 0.16
        private const val MAX_FIRST_LOBE_LAG_NS = 1_500_000_000L
        /** Just under what [RestCompressor] leaves of a rest. */
        private const val REST_NS = 1_000_000_000L
        private const val REST_GAP_MS = 150L
        private const val RETURN_ACCEL_CAP = 0.10
        private const val RETURN_ACCEL_FRACTION = 0.25
        private const val WATCH_PRIME_MIN_NS = 800_000_000L
        private const val WATCH_PRIME_MIN_SAMPLES = 20
        private const val WATCH_PRIME_MAX_GYRO = 1.0
        private const val WATCH_PRIME_MAX_SPREAD = 1.5
        private const val STALL_RETURN_FRACTION = 0.5
        private const val UPWARD_PRESS = 0.3
        private const val BENCH_OPENING_TRAVEL = 0.10
        // Allow wrist roll on a moving handle. Large setup turns can also create apparent vertical travel.
        private const val BENCH_OPENING_MAX_GYRO_RMS = 1.6
        // The adaptive travel axis is smoothed, so its boundaries follow the raw vertical motion.
        private const val BENCH_OPENING_FILTER_LAG_NS = 300_000_000L
        private const val GRAVITY = 9.80665
        /** The travel must run mostly along the forearm before its direction is trusted. */
        private const val FOREARM_PUSH = 0.5
        /** As a mere sign that something moved toward the hand before a return, a less aligned push will do. */
        private const val FAINT_PUSH = 0.3
        /** Recorded reps and copies with 0.6 of the travel: 0.42 and up. A still hand's drift counted on 2026-11-21: 0.17. */
        private const val SMALL_RETURN = 0.30
        /** First pushes from rest that the high-pass had cut to 0.010-0.022, 0.07-0.10 of their return (2026-10-20, 12-08, 12-14). */
        private const val SOFT_PUSH_AREA = 0.008
        private const val SOFT_PUSH_BALANCE = 0.05
        private const val SOFT_PUSH_GAP_NS = 400_000_000L
        /** Longest breather plus a slow rep. Later motion is the end of the set. */
        private const val KEEP_SIGN_NS = 15_000_000_000L
        /** Machine bench v1: gravity's direction is averaged over the first quiet 0.2 s of counting. */
        private const val SETTLE_NS = 200_000_000L
        private const val SETTLE_MAX_GYRO = 0.5
    }

    private val quick = if (helper || !recoverRapid) null else AdaptivePressDetector(
        bench = bench,
        transitionBlend = 5.0,
        recoverRapid = false,
        helper = true,
        rejectMidStrokePlacement = rejectMidStrokePlacement,
        gravityMode = gravityMode,
        watchPrime = watchPrime,
        streamGravity = streamGravity,
        checkBenchOpeningReturn = checkBenchOpeningReturn,
        openingDirection = openingDirection,
        openingPushX = openingPushX,
        heldDescent = heldDescent,
        bridgeRests = bridgeRests,
    )
    // The regular baseline absorbs some of the acceleration of a long press. A slower
    // baseline retains it, but changing the primary filter also shifts normal-tempo cues.
    private val slow = if (!recoverSlowReturn) null else AdaptivePressDetector(
        bench = bench,
        recoverRapid = false,
        rejectMidStrokePlacement = rejectMidStrokePlacement,
        gravityMode = gravityMode,
        streamGravity = streamGravity,
        checkBenchOpeningReturn = checkBenchOpeningReturn,
        openingDirection = openingDirection,
        // The regular held-descent test also fires on the weak acceleration of a
        // moving bar. Let the independent slow path validate its complete return.
        bridgeRests = bridgeRests,
        baselineTau = SLOW_BASE_TAU,
    )
    private var pendingSlowReturn: ProfiledMotionRepEvent? = null
    private var lastReturnEnd = -1L
    private var lastSlowReturnEnd = -1L

    // Only a quiet start can establish gravity and gyro bias. A recording opened mid-stroke
    // keeps the original travel estimate rather than treating its first acceleration as gravity.
    private val rest = if (gravityMode != GravityMode.NONE) StartPoseStabilityGate(StartPoseGateConfig(
        stableDurationMs = StartPoseGateConfig.WORKOUT_HOLD_MS, maxGyroMagnitude = 0.16,
        maxGravityMagnitudeError = 0.65, maxSampleGapMs = REST_GAP_MS, requireSetupMotion = false,
    )) else null
    private val restMean = DoubleArray(3)
    private val gyroBias = DoubleArray(3)
    private val rawBase = DoubleArray(3)
    private var rawRadiusSq = 0.0
    private var restSamples = 0
    private var hasGravity = false
    /** Gravity is known, so a bench set's first rep is the upward press and each release is in a lowering. */
    val knowsUp: Boolean get() = hasGravity
    private var opening = gravityMode == GravityMode.QUIET_START
    private fun observeRest(s: SensorSample): Boolean {
        val obs = rest?.observe(s) ?: return false
        if (!obs.stable) { restSamples = 0; return false }
        // The gate starts a new interval on a timestamp gap, even if this sample is quiet.
        if (obs.stableDurationMs == 0L) restSamples = 0
        val n = ++restSamples
        fun mean(v: DoubleArray, i: Int, value: Float) { v[i] += (value - v[i]) / n }
        mean(restMean, 0, s.accelerationX); mean(restMean, 1, s.accelerationY); mean(restMean, 2, s.accelerationZ)
        mean(gyroBias, 0, s.gyroscopeX); mean(gyroBias, 1, s.gyroscopeY); mean(gyroBias, 2, s.gyroscopeZ)
        return obs.ready
    }

    // Predict the slow gravity baseline in the new device frame before its usual correction.
    // A tilt is not lateral translation. Leave the raw contact and quiet signals untouched.
    private fun advanceBaseline(s: SensorSample, dt: Double) {
        val x = s.gyroscopeX - gyroBias[0]; val y = s.gyroscopeY - gyroBias[1]; val z = s.gyroscopeZ - gyroBias[2]
        val rate = sqrt(x*x + y*y + z*z)
        if (rate < 1e-8) return
        val angle = rate * dt; val c = cos(angle); val k = sin(angle) / rate
        val bx = base[0]; val by = base[1]; val bz = base[2]
        val d = (1 - c) * (x*bx + y*by + z*bz) / (rate*rate)
        base[0] = c*bx - k*(y*bz - z*by) + d*x
        base[1] = c*by - k*(z*bx - x*bz) + d*y
        base[2] = c*bz - k*(x*by - y*bx) + d*z
    }

    private fun useRestGravity() {
        restMean.copyInto(base)
        restMean.copyInto(rawBase)
        rawRadiusSq = 0.0
        hasGravity = true
    }

    // Apply the detector's independent return-evidence rule before a gyro correction can
    // train the travel axis. Use smoothed, unrotated acceleration so sensor noise is not travel.
    // Above the existing evidence floor the accelerometer need not match the size of the
    // correction: real linear acceleration can oppose the changing gravity projection.
    private fun constrainToMeasuredTravel(a: DoubleArray, blend: Double, fastBlend: Double) {
        var excursionSq = 0.0
        var correctionSq = 0.0
        for (i in 0..2) {
            val excursion = fast[i] + fastBlend * (a[i] - fast[i]) - rawBase[i]; excursionSq += excursion * excursion
            val correction = base[i] - rawBase[i]; correctionSq += correction * correction
        }
        val radiusSq = max(rawRadiusSq, excursionSq)
        if (radiusSq < RETURN_ACCEL_CAP * RETURN_ACCEL_CAP &&
            radiusSq < RETURN_ACCEL_FRACTION * RETURN_ACCEL_FRACTION * correctionSq) {
            val scale = sqrt(radiusSq / correctionSq) / RETURN_ACCEL_FRACTION
            for (i in 0..2) base[i] = rawBase[i] + scale * (base[i] - rawBase[i])
        }
        for (i in 0..2) rawBase[i] += blend * (a[i] - rawBase[i])
        rawRadiusSq = radiusSq * (1 - blend) * (1 - blend)
    }
    private var latestQuick: ProfiledMotionRepEvent? = null
    private var latestReported: Long = -1L
    private var latestNormalExtent = 0.0
    private val quickVelocity = DoubleArray(3)
    private var readyAt = -1L
    private var settleUntil = -1L
    private val settleSum = DoubleArray(3)
    private var highRatio = 0.0
    private var openingVerticalBias = 0.0
    private var openingVerticalVelocity = 0.0
    private val base = DoubleArray(3)
    private val fast = DoubleArray(3)
    private val vel = DoubleArray(3)
    private val mean = DoubleArray(3)
    private val filter = DoubleArray(3)
    private var peakOn = false
    private var firstImpact = -1L
    private var doubleContact = false
    private var shockNs = -1L
    private var quietSince = -1L
    private var holdStart = -1L
    private var holdEnd = -1L
    /** Still stretches of at least [REST_NS] since the last counted rep, and when the latest one ended. */
    private var restNs = 0L
    private var restEnd = -1L
    private var stillFrom = -1L
    /** Where the travel axis pointed against gravity at the last counted rep. */
    private var countedUp = 0.0
    /** The part of a return made before a rest cut it off. */
    private var cutReturn: Lobe? = null
    private var noReturnMotion = false
    private var typicalJerk = 1.0
    private var repCount = 0
    private val coherent = DoubleArray(3)
    private val smooth = DoubleArray(3)
    private val cov = DoubleArray(9)
    private val axis = DoubleArray(3)
    private var tLast = -1L
    var lastMotionNs = 0L; private set
    var rackSettled = false; private set
    private var lastRep = -1L
    private var typical = 0.0
    private data class Lobe(val sign: Int, val start: Long, val end: Long, val area: Double, val peak: Double)
    private var first: Lobe? = null
    private var softDescent: Lobe? = null
    private var softPush: Lobe? = null
    private var pushBefore: Lobe? = null
    /** Along the forearm: where the travel axis pointed at the last counted rep. */
    private var countedPushX = 0.0
    private var sign = 0
    private var start = 0L
    private var area = 0.0
    private var peak = 0.0
    private var direction = 0
    private var burst = -1L
    private var pulseEnd = -1L
    private var recoilBlocked = false
    private val rackAxis = DoubleArray(3)
    private data class Stroke(val dt: Double, val a: Double)
    private val stroke = ArrayList<Stroke>()
    private var pulseTail = -1L

    // A quiet acceleration sample need not mean the handle stopped. If the rack window
    // cuts into an existing press and the opposite half is under way, its suffix cannot
    // establish a stationary endpoint. Keep the recoil veto until fresh motion is observed.
    private fun overlapsPressReturn(): Boolean {
        if (!rejectMidStrokePlacement) return false
        val out = first ?: return false
        return out.start in lastRep until burst && sign == -out.sign && start - out.end < MAX_FIRST_LOBE_LAG_NS
    }

    // Capture the entire post-lockout stroke, bridging the quiet instant between push and braking.
    // Zero endpoint velocity removes constant gravity and bias. Signed net travel distinguishes a descent from an upstroke.
    private fun watchPlacement(t: Long, dt: Double, a: DoubleArray, moving: Boolean) {
        if (!bench || lastRep < 0L) return
        if (moving) {
            if (burst < 0 && t - max(lastRep, lastMotionNs) >= 180_000_000L) {
                burst = t
                stroke.clear()
                axis.copyInto(rackAxis)
            }
            pulseEnd = -1
            recoilBlocked = false
            rackSettled = false
        }
        if (burst >= 0) {
            if (t - burst > 1_650_000_000L) {
                burst = -1
                stroke.clear()
                return
            }
            stroke.add(Stroke(dt, (0..2).sumOf { rackAxis[it] * a[it] }))
            if (moving) pulseTail = t
            if (!moving && t - pulseTail >= 150_000_000L) {
                val total = stroke.sumOf { it.dt }
                val bias = stroke.sumOf { it.dt * it.a } / total
                var v = 0.0
                var net = 0.0
                var path = 0.0
                for (s in stroke) {
                    val next = v + s.dt * (s.a - bias)
                    val dx = 0.5 * (next + v) * s.dt
                    net += dx
                    path += abs(dx)
                    v = next
                }
                val outgoing = net * direction
                if (outgoing > 0.006 && outgoing > 0.72 * path) {
                    recoilBlocked = true
                    if (pulseTail - burst in 60_000_000L..590_000_000L && outgoing < min(0.075, typical * 0.32) &&
                        !overlapsPressReturn()
                    ) {
                        // This was a short one-way approach, not a complete return. At its
                        // stationary endpoint forget the integrator tail, not the exercise cadence.
                        pulseEnd = pulseTail
                        first = null
                        sign = 0
                        area = 0.0
                        peak = 0.0
                        a.copyInto(base)
                        a.copyInto(fast)
                        for (field in listOf(vel, mean, filter, smooth, quickVelocity)) field.fill(0.0)
                        history.clear()
                    }
                }
                burst = -1
                stroke.clear()
            }
        }
    }

    // The two halves of a completed candidate are compared at the same phase, not the same tempo.
    // Per-channel normalization removes intensity; vectors stay in 3D so a global rotation cancels in the dot product.
    private data class Frame(val t: Long, val v: DoubleArray, val gyro: DoubleArray, val acc: DoubleArray,
        val smoothAcc: DoubleArray?, val openingVerticalVelocity: Double)
    private val history = ArrayDeque<Frame>()
    private var template: DoubleArray? = null
    private val intervals = ArrayDeque<Long>()
    private var locked = false
    private val poses = ArrayDeque<DoubleArray>()
    private val energy = ArrayDeque<Double>()
    private val scatter = ArrayDeque<Double>()

    private fun consistent(out: Lobe, back: Lobe): Boolean {
        val bins = 8
        val shape = DoubleArray(bins * 6)
        noReturnMotion = false
        val frames = history.toList()
        if (frames.isEmpty()) return false
        val arc = frames.filter { it.t >= out.start }
        if (arc.isEmpty()) return false
        // A filter can oscillate after the hand is already still. Require independent raw
        // acceleration change in the return half; do not count a predicted reversal.
        val tail = arc.filter { it.t >= back.start }
        if (tail.size < 2) return false
        val avg = DoubleArray(3) { c -> tail.sumOf { it.acc[c] } / tail.size }

        val pose = DoubleArray(3) { c -> arc.sumOf { it.acc[c] } / arc.size }
        val rms = sqrt(arc.sumOf { f -> (0..2).sumOf { (f.acc[it] - pose[it]).pow(2) } } / arc.size)
        val returnFloor = min(RETURN_ACCEL_CAP, RETURN_ACCEL_FRACTION * rms).pow(2)
        if (tail.sumOf { f -> (0..2).sumOf { (f.acc[it] - avg[it]).pow(2) } } / tail.size < returnFloor) {
            noReturnMotion = true
            return false
        }
        // Once tilt is compensated the velocity may ring after the last return. Random raw noise
        // is not an independent return: the same motion floor must survive short acceleration averaging.
        if (hasGravity) {
            val measured = tail.mapNotNull { it.smoothAcc }
            if (measured.size < 2) return false
            val center = DoubleArray(3) { c -> measured.sumOf { it[c] } / measured.size }
            if (measured.sumOf { a -> (0..2).sumOf { (a[it] - center[it]).pow(2) } } / measured.size < returnFloor) {
                noReturnMotion = true
                return false
            }
        }
        fun median(xs: Collection<Double>) = xs.sorted()[xs.size / 2]
        val dist = if (poses.isEmpty()) 0.0 else sqrt((0..2).sumOf { c -> (pose[c] - poses.map { it[c] }.average()).pow(2) })
        val localDist = poses.lastOrNull()?.let { prev -> sqrt((0..2).sumOf { (pose[it] - prev[it]).pow(2) }) } ?: dist
        val unusual = localDist > max(1.8, 2.5 * median(scatter.ifEmpty { listOf(0.0) })) && poses.size >= 3 && dist > max(1.8, 3.5 * median(scatter))
        if (unusual && (rms > 1.25 * median(energy) || back.end - out.start > 1.45 * (intervals.sorted().getOrNull(intervals.size / 2) ?: Long.MAX_VALUE))) return false
        fun remember() {
            poses.addLast(pose)
            energy.addLast(rms)
            scatter.addLast(dist)
            if (poses.size > 4) {
                poses.removeFirst()
                energy.removeFirst()
                scatter.removeFirst()
            }
        }
        var i = 0
        for (b in 0 until bins) {
            val h = if (b < 4) out else back
            val at = h.start + (h.end - h.start) * (2 * (b % 4) + 1) / 8
            while (i + 1 < frames.size && frames[i].t < at) i++
            for (c in 0..2) {
                shape[3 * b + c] = frames[i].v[c]
                shape[3 * b + c + 24] = frames[i].gyro[c]
            }
        }
        for (offset in listOf(0, 24)) {
            for (c in 0..2) {
                val m = (0 until bins).sumOf { shape[offset + 3 * it + c] } / bins
                for (b in 0 until bins) shape[offset + 3 * b + c] -= m
            }
            val norm = sqrt((offset until offset + 24).sumOf { shape[it] * shape[it] })
            for (k in offset until offset + 24) shape[k] = if (norm > 1e-6) shape[k] / norm else 0.0
        }
        val ref = template
        if (ref == null) {
            template = shape
            remember()
            return true
        }
        fun cosine(a: Int): Double {
            val norm = sqrt((a until a + 24).sumOf { ref[it] * ref[it] })
            return if (norm > 1e-6) (a until a + 24).sumOf { ref[it] * shape[it] } / norm else 0.0
        }
        // Translation dominates; the gyro is independent evidence only when both sets have wrist rotation.
        val sim = if ((24..47).sumOf { ref[it] * ref[it] } > 0.01 && (24..47).sumOf { shape[it] * shape[it] } > 0.01) {
            0.72 * cosine(0) + 0.28 * cosine(24)
        } else {
            cosine(0)
        }

        if (!locked && sim < 0.0 && dist > max(3.0, median(energy))) return false
        if (!locked) {
            if (sim < 0.55) {
                template = shape
                remember()
                return true
            }
            locked = true
        }
        val interval = back.end - lastRep - restNs
        val usual = if (intervals.size >= 2) intervals.sorted()[intervals.size / 2].toDouble() else 0.0
        // A tired but on-cadence rep may differ in shape. Cadence alone never creates an event.
        // On an atypical return, elapsed time alone cannot vindicate a ringing filter after a stop.
        fun stillAtReturn(): Boolean {
            val end = tail.filter { back.end - it.t <= 450_000_000L }
            if (end.size < 2) return false
            val center = DoubleArray(3) { c -> end.sumOf { it.acc[c] } / end.size }
            val lin = end.sumOf { f -> (0..2).sumOf { (f.acc[it] - center[it]).pow(2) } } / end.size
            val twist = end.sumOf { f -> f.gyro.sumOf { it * it } } / end.size
            return lin < (0.22 * median(energy)).pow(2) && twist < 0.22 * 0.22
        }
        if (sim < 0.52 && !((!unusual || !stillAtReturn()) && usual > 0 && interval / usual in 0.65..1.5 && sim >= 0.28)) return false
        remember()
        for (k in shape.indices) ref[k] += 0.22 * (shape[k] - ref[k])
        return true
    }

    // Only learn from an already accepted compressed return. A following normal rep must
    // independently arm this lookup; a clock, a target count or a repeating template alone cannot arm it.
    private data class RapidShape(val ga: DoubleArray, val gg: DoubleArray, val ampA: Double, val ampG: Double)
    private var learn: ProfiledMotionRepEvent? = null
    private var learned: Pair<ProfiledMotionRepEvent, RapidShape>? = null
    private var armed = false
    private var peakMatch = 0.0
    private var matched: ProfiledMotionRepEvent? = null
    private val filteredA = DoubleArray(3)
    private val filteredG = DoubleArray(3)
    private data class ShapeSample(val at: Long, val a: DoubleArray, val g: DoubleArray)
    private val shapeBuffer = ArrayDeque<ShapeSample>()

    private fun resetShapes() {
        learn = null
        learned = null
        armed = false
        peakMatch = 0.0
        matched = null
        shapeBuffer.clear()
    }

    private fun shape(start: Long, end: Long): RapidShape? {
        val n = 14
        if (shapeBuffer.isEmpty() || start < shapeBuffer.first().at || end > shapeBuffer.last().at) return null
        val a = DoubleArray(3 * n)
        val g = DoubleArray(3 * n)
        var i = 0
        for (b in 0 until n) {
            val at = start + (end - start) * b / (n - 1)
            while (i + 1 < shapeBuffer.size && shapeBuffer[i + 1].at <= at) i++
            val cur = shapeBuffer[i]
            val after = shapeBuffer.getOrNull(i + 1) ?: cur
            val u = (at - cur.at).toDouble() / max(1L, after.at - cur.at)
            for (k in 0..2) {
                a[3 * b + k] = cur.a[k] + u * (after.a[k] - cur.a[k])
                g[3 * b + k] = cur.g[k] + u * (after.g[k] - cur.g[k])
            }
        }
        fun center(x: DoubleArray): Double {
            for (k in 0..2) {
                val m = (0 until n).sumOf { x[3 * it + k] } / n
                for (b in 0 until n) x[3 * b + k] -= m
            }
            return sqrt(x.sumOf { it * it })
        }
        val aa = center(a)
        val ag = center(g)
        if (aa < 0.01 || ag < 0.01) return null
        fun gram(x: DoubleArray, y: DoubleArray): DoubleArray {
            val v = DoubleArray(n * n) { j -> (0..2).sumOf { x[3 * (j / n) + it] * y[3 * (j % n) + it] } }
            val scale = max(1e-9, sqrt(v.sumOf { it * it }))
            for (j in v.indices) v[j] /= scale
            return v
        }
        return RapidShape(gram(a, a), gram(g, g), aa, ag)
    }

    private fun observeShapeFrame(s: SensorSample, t: Long) {
        if (quick == null) return
        val dt = shapeBuffer.lastOrNull()?.let { (t - it.at) / 1e9 } ?: 1.0
        val blend = 1 - exp(-dt / 0.055)
        val a = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
        val g = doubleArrayOf(s.gyroscopeX.toDouble(), s.gyroscopeY.toDouble(), s.gyroscopeZ.toDouble())
        for (j in 0..2) {
            filteredA[j] += blend * (a[j] - filteredA[j])
            filteredG[j] += blend * (g[j] - filteredG[j])
        }
        shapeBuffer.addLast(ShapeSample(t, filteredA.copyOf(), filteredG.copyOf()))
        while (t - shapeBuffer.first().at > 3_000_000_000L) shapeBuffer.removeFirst()
        learn?.let { e ->
            val tail = (e.endTimestampNs - e.startTimestampNs) / 4
            if (t >= e.endTimestampNs + tail) {
                learned = shape(e.startTimestampNs, e.endTimestampNs + tail)?.let { e to it }
                learn = null
            }
        }
    }

    private fun recurring(t: Long): ProfiledMotionRepEvent? {
        val (ref, r) = learned ?: return null
        if (!armed || rackSettled) return null
        val span = ref.endTimestampNs - ref.startTimestampNs
        val since = t - latestReported
        if (since !in (span * 2 / 3)..(span * 2)) {
            if (since > span * 2) armed = false
            return null
        }
        fun dot(a: DoubleArray, b: DoubleArray) = a.indices.sumOf { a[it] * b[it] }
        for (scale in listOf(0.80, 0.90, 1.0, 1.10, 1.20, 1.30)) {
            val d = (span * scale).toLong()
            val run = t - d / 4
            val start = run - d
            if (start < latestReported - span / 2 || run - latestReported < 650_000_000L) continue
            val p = shape(start, t) ?: continue
            if (p.ampA / r.ampA !in 0.55..1.85 || p.ampG / r.ampG !in 0.55..1.85) continue
            val accel = dot(r.ga, p.ga)
            val gyro = dot(r.gg, p.gg)
            val score = min(accel, gyro)
            if (score > max(0.88, peakMatch)) {
                peakMatch = score
                val turn = start + ((ref.turnaroundTimestampNs - ref.startTimestampNs) * scale).toLong()
                matched = ref.copy(
                    startTimestampNs = start,
                    turnaroundTimestampNs = turn,
                    endTimestampNs = run,
                    durationMs = d / 1_000_000,
                    confidence = score,
                )
            }
        }
        val candidate = matched ?: return null
        if (t - candidate.endTimestampNs < span * 3 / 8) return null
        // Timestamp the confirmation, not an extrapolated template endpoint. Report measured
        // motion for this window rather than recycling the earlier rep's amplitude.
        val frames = history.filter { it.t in candidate.startTimestampNs..t }
        if (frames.size < 3) return null
        var area = 0.0
        var speed = 0.0
        for (i in 1 until frames.size) {
            val dt = (frames[i].t - frames[i - 1].t) / 1e9
            val v = sqrt(frames[i].v.sumOf { it * it })
            area += dt * v
            speed = max(speed, v)
        }
        armed = false
        matched = null
        peakMatch = 0.0
        latestReported = t
        return candidate.copy(
            endTimestampNs = t,
            durationMs = (t - candidate.startTimestampNs) / 1_000_000L,
            peakMotionRate = speed,
            motionDisplacement = area,
        )
    }

    private val benchReturn = if (waitForBenchReturn) MachineBenchReturn() else null

    fun finish(): ProfiledMotionRepEvent? = benchReturn?.finish()

    fun reset() {
        benchReturn?.reset()
        resetSignal()
    }

    private fun resetSignal() {
        rest?.reset(); restSamples = 0; hasGravity = false; opening = gravityMode == GravityMode.QUIET_START
        resetShapes()
        slow?.reset()
        pendingSlowReturn = null
        lastReturnEnd = -1L
        lastSlowReturnEnd = -1L
        latestQuick = null
        latestReported = -1L
        latestNormalExtent = 0.0
        quick?.reset()
        peakOn = false
        firstImpact = -1
        doubleContact = false
        shockNs = -1
        quietSince = -1
        holdStart = -1L
        holdEnd = -1L
        restNs = 0L
        restEnd = -1L
        stillFrom = -1L
        countedUp = 0.0
        cutReturn = null
        typicalJerk = 1.0
        repCount = 0
        poses.clear()
        scatter.clear()
        energy.clear()
        coherent.fill(0.0)
        filter.fill(0.0)
        history.clear()
        intervals.clear()
        template = null
        locked = false
        listOf(base, fast, vel, mean, smooth, cov, axis).forEach { it.fill(0.0) }
        quickVelocity.fill(0.0)
        readyAt = -1
        settleUntil = -1L
        settleSum.fill(0.0)
        highRatio = 0.0
        openingVerticalBias = 0.0
        openingVerticalVelocity = 0.0
        tLast = -1
        lastMotionNs = 0
        lastRep = -1
        typical = 0.0
        first = null
        softDescent = null
        softPush = null
        pushBefore = null
        countedPushX = 0.0
        sign = 0
        direction = 0
        recoilBlocked = false
        stroke.clear()
        burst = -1
        pulseTail = -1
        pulseEnd = -1
        rackSettled = false
    }

    fun prime(samples: Iterable<SensorSample>) {
        if (streamGravity) return
        slow?.prime(samples)
        quick?.prime(samples)
        val s = samples.lastOrNull() ?: return
        if (gravityMode == GravityMode.PREPARED && !usable(s)) return
        seed(s)
        if (rest == null) return
        var readyNs = -1L
        var stepFromRest = 0L
        var count = 0
        for (sample in samples) {
            count++
            stepFromRest = if (readyNs >= 0) sample.timestampNs - readyNs else 0L
            hasGravity = observeRest(sample)
            readyNs = if (hasGravity) sample.timestampNs else -1L
        }
        if (hasGravity) useRestGravity()
        if (gravityMode == GravityMode.PREPARED) {
            // An age-bounded watch buffer can end one sample short. Only the same uninterrupted
            // explicit hold may finish live; a later quiet period is not a preparation pose.
            opening = !hasGravity && restSamples == count
            if (!hasGravity && stepFromRest in 1..REST_GAP_MS * 1_000_000L) {
                // The final preparation sample can already be the start trigger. Transport the
                // immediately preceding confirmed rest; never seed gravity from its acceleration.
                useRestGravity()
                advanceBaseline(s, stepFromRest / 1e9)
            }
        }
        if (watchPrime && !hasGravity && primeFromWatchWindow(samples)) opening = false
    }

    // The watch's start gate passes a hand that still wobbles. Rotate every accelerometer reading of
    // the last uninterrupted window into the final sample's frame with the gyro and average: wrist
    // rotation then cancels, and only gravity plus small linear jitter remains. Bias is left at zero.
    private fun primeFromWatchWindow(samples: Iterable<SensorSample>): Boolean {
        val run = ArrayList<SensorSample>()
        for (x in samples) {
            if (!usable(x) || sqrt(x.gyroscopeX.toDouble().pow(2) + x.gyroscopeY.toDouble().pow(2) +
                    x.gyroscopeZ.toDouble().pow(2)) > WATCH_PRIME_MAX_GYRO) { run.clear(); continue }
            if (run.isNotEmpty() && x.timestampNs - run.last().timestampNs !in 1..REST_GAP_MS * 1_000_000L) run.clear()
            run.add(x)
        }
        if (run.size < WATCH_PRIME_MIN_SAMPLES || run.last().timestampNs - run.first().timestampNs < WATCH_PRIME_MIN_NS) return false
        val held = ArrayList<DoubleArray>()
        var prev = run.first().timestampNs
        for (x in run) {
            val dt = (x.timestampNs - prev) / 1e9
            prev = x.timestampNs
            val wx = x.gyroscopeX.toDouble(); val wy = x.gyroscopeY.toDouble(); val wz = x.gyroscopeZ.toDouble()
            val rate = sqrt(wx * wx + wy * wy + wz * wz)
            if (rate > 1e-8 && dt > 0) {
                val angle = rate * dt; val c = cos(angle); val k = sin(angle) / rate
                for (v in held) {
                    val bx = v[0]; val by = v[1]; val bz = v[2]
                    val d = (1 - c) * (wx * bx + wy * by + wz * bz) / (rate * rate)
                    v[0] = c * bx - k * (wy * bz - wz * by) + d * wx
                    v[1] = c * by - k * (wz * bx - wx * bz) + d * wy
                    v[2] = c * bz - k * (wx * by - wy * bx) + d * wz
                }
            }
            held.add(doubleArrayOf(x.accelerationX.toDouble(), x.accelerationY.toDouble(), x.accelerationZ.toDouble()))
        }
        val m = DoubleArray(3) { c -> held.sumOf { it[c] } / held.size }
        val spread = sqrt(held.sumOf { v -> (0..2).sumOf { (v[it] - m[it]).pow(2) } } / held.size)
        if (abs(sqrt(m.sumOf { it * it }) - 9.80665) > 0.65 || spread > WATCH_PRIME_MAX_SPREAD) return false
        m.copyInto(restMean)
        gyroBias.fill(0.0)
        useRestGravity()
        return true
    }

    /** Component of the learned travel axis along measured up (a resting accelerometer reads up). */
    private fun upness(): Double {
        val n = sqrt(base.sumOf { it * it })
        return if (n > 1e-6) (0..2).sumOf { axis[it] * base[it] } / n else 0.0
    }

    // Look for a true rise and fall in gravity coordinates. The adaptive axis is estimated in the
    // changing watch frame, so its angle at release can underestimate travel on a shallow rail.
    private fun hasBenchOpeningReturn(outStart: Long, backStart: Long): Boolean {
        val start = outStart - BENCH_OPENING_FILTER_LAG_NS
        val turn = backStart - BENCH_OPENING_FILTER_LAG_NS
        var last = history.firstOrNull()?.t ?: return false
        var duration = 0.0
        var outwardTravel = 0.0
        var returnTravel = 0.0
        var rotationEnergy = 0.0
        for (frame in history) {
            val dt = (frame.t - max(start, last)) / 1e9
            last = frame.t
            if (dt <= 0.0) continue
            val outward = if (verifyFirstDescent) -frame.openingVerticalVelocity else frame.openingVerticalVelocity
            if (frame.t <= backStart) outwardTravel += max(0.0, outward) * dt
            if (frame.t >= turn) returnTravel += max(0.0, -outward) * dt
            rotationEnergy += frame.gyro.sumOf { it * it } * dt
            duration += dt
        }
        return outwardTravel >= BENCH_OPENING_TRAVEL && returnTravel >= BENCH_OPENING_TRAVEL &&
            rotationEnergy <= BENCH_OPENING_MAX_GYRO_RMS.pow(2) * duration
    }

    private fun usable(s: SensorSample) = s.timestampNs > 0 && s.sensorAccuracy != 0 &&
        s.accelerationX.isFinite() && s.accelerationY.isFinite() && s.accelerationZ.isFinite() &&
        s.gyroscopeX.isFinite() && s.gyroscopeY.isFinite() && s.gyroscopeZ.isFinite()

    private fun seed(s: SensorSample) {
        base[0] = s.accelerationX.toDouble()
        base[1] = s.accelerationY.toDouble()
        base[2] = s.accelerationZ.toDouble()
        base.copyInto(fast)
        tLast = s.timestampNs
        readyAt = tLast
    }

    fun add(s: SensorSample): ProfiledMotionRepEvent? {
        val event = detect(s)
        if (benchReturn == null) return event
        // A gap or invalid sample clears the velocity estimate, but the pair was already detected.
        if (tLast < 0 || !hasGravity || tLast == readyAt) {
            val pending = benchReturn.finish()
            benchReturn.reset()
            return pending
        }
        return benchReturn.release(s.timestampNs, event)
    }

    private fun detect(s: SensorSample): ProfiledMotionRepEvent? {
        val regular = detectRegular(s)
        val secondary = slow ?: return regular
        val candidate = secondary.observe(s)
        if (regular != null && (lastSlowReturnEnd < 0 ||
                regular.turnaroundTimestampNs > lastSlowReturnEnd + SLOW_OVERLAP_NS)) {
            lastReturnEnd = regular.endTimestampNs
            pendingSlowReturn = null
            return regular
        }
        if (rackSettled) {
            pendingSlowReturn = null
            return null
        }
        if (candidate != null && candidate.endTimestampNs - candidate.startTimestampNs >= SLOW_MIN_CYCLE_NS &&
            candidate.turnaroundTimestampNs - candidate.startTimestampNs >= SLOW_MIN_HALF_NS &&
            candidate.endTimestampNs - candidate.turnaroundTimestampNs >= SLOW_MIN_HALF_NS &&
            lastReturnEnd < candidate.startTimestampNs + SLOW_OVERLAP_NS
        ) pendingSlowReturn = candidate

        val pending = pendingSlowReturn ?: return null
        // Give the primary filter time to confirm the same return with its original cue.
        if (s.timestampNs - pending.endTimestampNs < SLOW_CONFIRM_NS) return null
        pendingSlowReturn = null
        lastSlowReturnEnd = pending.endTimestampNs
        lastReturnEnd = pending.endTimestampNs
        return pending
    }

    private fun detectRegular(s: SensorSample): ProfiledMotionRepEvent? {
        val previousQuick = latestQuick
        val rapid = quick?.add(s)
        if (rapid != null) latestQuick = rapid
        val normal = observe(s)
        if (normal != null) {
            if (latestReported >= 0 && normal.startTimestampNs < latestReported &&
                normal.endTimestampNs - latestReported < 650_000_000L
            ) return null
            latestReported = normal.endTimestampNs
            armed = learned != null
            matched = null
            peakMatch = 0.0
            latestNormalExtent = normal.motionDisplacement
            return normal
        }
        recurring(s.timestampNs)?.let { return it }
        if (rapid == null || previousQuick == null || latestReported < 0 || rackSettled) return null
        val sincePrevious = rapid.endTimestampNs - previousQuick.endTimestampNs
        // Recover a compressed cycle only if the fast filter agrees on the previous
        // rep, then independently closes a separate shorter out-and-back stroke.
        if (abs(latestReported - previousQuick.endTimestampNs) > 350_000_000L ||
            sincePrevious !in 720_000_000L..1_180_000_000L ||
            rapid.startTimestampNs < previousQuick.endTimestampNs ||
            rapid.endTimestampNs - latestReported < 650_000_000L ||
            rapid.motionDisplacement < 0.30 * latestNormalExtent
        ) return null
        latestReported = rapid.endTimestampNs
        armed = false
        learn = rapid
        matched = null
        peakMatch = 0.0
        return rapid
    }

    private fun observe(s: SensorSample): ProfiledMotionRepEvent? {
        val t = s.timestampNs
        val a = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
        val g = sqrt(
            s.gyroscopeX.toDouble() * s.gyroscopeX +
                s.gyroscopeY.toDouble() * s.gyroscopeY +
                s.gyroscopeZ.toDouble() * s.gyroscopeZ,
        )
        if (t < 0 || !g.isFinite() || s.sensorAccuracy == 0 || a.any { !it.isFinite() }) {
            resetSignal()
            return null
        }
        if (gravityMode == GravityMode.PREPARED && t - tLast !in 1..REST_GAP_MS * 1_000_000L) opening = false
        if (t <= tLast) return null
        if (tLast < 0 || t - tLast > 450_000_000L) {
            resetSignal()
            seed(s)
            // Machine bench: the first counted sample is the hand on the handles at the chest. Carry it with the gyro
            // as gravity and start the travel axis along it, so the first press reads as up whatever the prime held.
            val n = sqrt(a.sumOf { it * it })
            if (streamGravity && n > 1e-6) {
                // Gravity's size is known; one sample's is not (±0.4 m/s^2 on the 10/24-11/10 sets), and that error lies
                // along the seeded axis: starting 20-500 ms later changed the count on 16 of 196 shifted starts of the
                // 28 real machine bench sets (0 with the size fixed and the direction averaged below).
                for (i in 0..2) { restMean[i] = a[i] * GRAVITY / n; axis[i] = a[i] / n; settleSum[i] = a[i] / n }
                gyroBias.fill(0.0)
                useRestGravity()
                settleUntil = t + SETTLE_NS
            }
            return null
        }
        // While the hand stays quiet over the first 0.2 s, gravity's direction is the mean of the samples' directions.
        if (settleUntil >= 0) {
            if (t <= settleUntil && g < SETTLE_MAX_GYRO) {
                val n = sqrt(a.sumOf { it * it })
                for (i in 0..2) settleSum[i] += a[i] / n
                val m = sqrt(settleSum.sumOf { it * it })
                for (i in 0..2) { restMean[i] = settleSum[i] * GRAVITY / m; axis[i] = settleSum[i] / m }
                useRestGravity()
            } else settleUntil = -1L
        }
        val dt = (t - tLast) / 1e9
        tLast = t
        fun alpha(tau: Double) = 1 - exp(-dt / tau)
        var hi2 = 0.0
        val b = alpha(baselineTau)
        val f = alpha(0.13)
        val decay = exp(-dt / DECAY_TAU)
        val m = alpha(CENTER_TAU)
        val lp = alpha(SMOOTHING_TAU)
        if (!hasGravity && opening) {
            if (observeRest(s)) useRestGravity()
            else if (restSamples == 0 || sign != 0) opening = false
        }
        // Seated chest press: carry the baseline with the gyro even when no quiet start measured gravity. A wrist that
        // turns on the handle moves gravity across the watch axes, which read as a large stroke and swallowed a rep
        // (2026-12-26: 12 counted as 11 and 10 as 9).
        if (hasGravity || openingPushX != 0) advanceBaseline(s, dt)
        if (hasGravity && benchReturn != null) {
            // Project before the baseline absorbs this sample's linear acceleration.
            val size = sqrt(base.sumOf { it * it })
            if (size > 1e-6) benchReturn.observe(a.indices.sumOf { a[it] * base[it] } / size - GRAVITY, dt)
        }
        if (hasGravity && gravityMode == GravityMode.PREPARED) constrainToMeasuredTravel(a, b, f)
        for (i in 0..2) {
            val hi = a[i] - fast[i]
            hi2 += hi * hi
            fast[i] += f * hi
            base[i] += b * (a[i] - base[i])
            vel[i] = decay * vel[i] + (a[i] - base[i]) * dt
            mean[i] += m * (vel[i] - mean[i])
            filter[i] += lp * (vel[i] - mean[i] - filter[i])
            smooth[i] += lp * (filter[i] - smooth[i])
            quickVelocity[i] += alpha(0.055) * (vel[i] - mean[i] - quickVelocity[i])
        }
        if ((checkBenchOpeningReturn || verifyFirstDescent) && direction == 0 && hasGravity) {
            // Project acceleration into the gyro-carried vertical before integrating. Leaks keep sensor
            // offset and old setup motion from accumulating into a long apparent stroke.
            val gravitySize = sqrt(base.sumOf { it * it })
            if (gravitySize > 1e-6) {
                val verticalAcceleration = a.indices.sumOf { a[it] * base[it] } / gravitySize - GRAVITY
                openingVerticalBias += alpha(1.5) * (verticalAcceleration - openingVerticalBias)
                openingVerticalVelocity = exp(-dt / 2.0) * openingVerticalVelocity +
                    (verticalAcceleration - openingVerticalBias) * dt
            }
        }
        observeShapeFrame(s, t)
        history.addLast(
            Frame(
                t,
                smooth.copyOf(),
                doubleArrayOf(s.gyroscopeX.toDouble(), s.gyroscopeY.toDouble(), s.gyroscopeZ.toDouble()),
                a,
                if (hasGravity) fast.copyOf() else null,
                openingVerticalVelocity,
            ),
        )
        while (history.size > 1000 || t - history.first().t > 8_100_000_000L) history.removeFirst()
        val strength = sqrt(smooth.sumOf { it * it })
        val mem = alpha(2.5)
        val weight = mem / max(0.22, strength).pow(2)
        for (i in 0..2) for (j in 0..2) cov[i * 3 + j] = cov[i * 3 + j] * (1 - mem) + smooth[i] * smooth[j] * weight
        if (axis.all { it == 0.0 } && strength > 0.035) smooth.copyInto(axis)
        val w = DoubleArray(3) { i -> (0..2).sumOf { j -> cov[i * 3 + j] * axis[j] } }
        val wn = sqrt(w.sumOf { it * it })
        if (wn > 1e-12) for (i in 0..2) axis[i] = w[i] / wn
        // Press v10: after a pause with a tilted wrist the learned travel axis could come back pointing the other way. The push
        // then read as the return, no pair matched the set's direction and up to five reps were lost.
        if (openingPushX != 0 && repCount > 0 && sign == 0 && t - lastRep < KEEP_SIGN_NS && axis[0] * countedPushX < 0 &&
            abs(axis[0]) > FOREARM_PUSH && abs(countedPushX) > FOREARM_PUSH
        ) for (i in 0..2) axis[i] = -axis[i]
        // The axis is relearned from filter ringing while the bar stands still. If it comes back pointing the other way,
        // every later rep is compared with the learned shape upside down and the rest of the set is lost.
        if (bridgeRests && hasGravity && sign == 0 && restEnd >= 0 && t - restEnd < KEEP_SIGN_NS && t - lastRep < KEEP_SIGN_NS &&
            abs(countedUp) > UPWARD_PRESS
        ) {
            val up = upness()
            if (up * countedUp < 0 && abs(up) > UPWARD_PRESS) for (i in 0..2) axis[i] = -axis[i]
        }
        val normalVelocity = (0..2).sumOf { smooth[it] * axis[it] }
        val rapidVelocity = (0..2).sumOf { quickVelocity[it] * axis[it] }
        val residualVelocity = abs(rapidVelocity - normalVelocity)
        val ratio = residualVelocity / max(0.10, abs(rapidVelocity) + abs(normalVelocity))
        highRatio += alpha(0.18) * (ratio - highRatio)
        val v = normalVelocity + transitionBlend * (highRatio - 0.16).coerceIn(0.0, 0.5) * (rapidVelocity - normalVelocity)
        val residual = sqrt(hi2)
        val moving = residual > 0.32 || g > 0.24
        if (bridgeRests && repCount > 0) {
            if (g < RestCompressor.STILL_GYRO && residual < RestCompressor.STILL_ACCEL) {
                if (stillFrom < 0) stillFrom = t
                if (t - stillFrom >= REST_NS) {
                    restNs += t - max(restEnd, stillFrom)
                    restEnd = t
                }
            } else stillFrom = -1L
        }
        // During a supported hold the translation estimate must settle at zero.
        // Keep the learned direction and the last measured descent, and keep
        // observing every sample on the watch clock.
        if (heldDescent && repCount > 0) {
            if (g < 0.15 && residual < 0.25) {
                if (holdStart < 0) holdStart = t
                if (t - holdStart >= MAX_FIRST_LOBE_LAG_NS) {
                    holdEnd = t
                    a.copyInto(base)
                    vel.fill(0.0)
                    mean.fill(0.0)
                    filter.fill(0.0)
                    smooth.fill(0.0)
                    quickVelocity.fill(0.0)
                }
            } else holdStart = -1L
        }
        // A weight contacting a stop produces a brief large residual. Isolated spikes, pauses,
        // and motion at the bottom cannot end a set on their own.
        if (repCount >= 2 && residual > max(8.0, typicalJerk * 6.0)) {
            if (!peakOn) {
                doubleContact = firstImpact >= 0 && t - firstImpact in 90_000_000L..600_000_000L
                firstImpact = t
                peakOn = true
            }
            shockNs = t
            quietSince = -1
        } else if (residual < 3.0) {
            peakOn = false
        }
        typicalJerk += alpha(1.8) * (min(residual, max(2.0, typicalJerk * 2.5)) - typicalJerk)
        if (residual < 0.9 && g < 0.55) {
            if (quietSince < 0) quietSince = t
        } else {
            quietSince = -1
        }
        watchPlacement(t, dt, a, moving)
        for (i in 0..2) coherent[i] += alpha(0.16) * (a[i] - fast[i] - coherent[i])
        if (g >= 0.25 || sqrt(coherent.sumOf { it * it }) >= 0.25) lastMotionNs = t
        if (bench && doubleContact && shockNs >= 0 && lastRep >= 0 &&
            shockNs - lastRep in -850_000_000L..650_000_000L &&
            t - shockNs in 180_000_000L..1_800_000_000L &&
            quietSince >= shockNs && t - quietSince >= 320_000_000L
        ) {
            rackSettled = true
        }
        val next = when {
            v > CROSSING -> 1
            v < -CROSSING -> -1
            else -> 0
        }
        var ev: ProfiledMotionRepEvent? = null
        if (sign != 0 && (next == -sign || next == 0 && abs(v) < STOP)) {
            var l = Lobe(sign, start, t, area, peak)
            sign = 0
            // From rest the high-pass filter can attenuate a slow first descent. Keep a
            // gravity-confirmed one separately so a small dip cannot erase a full stroke.
            val validDuration = l.end - l.start in 160_000_000L..4_500_000_000L
            val descentFloor = if (verifyFirstDescent) 0.008 else 0.016
            if (allowSoftLowering && repCount == 0 && hasGravity && validDuration &&
                l.area in descentFloor..<0.032 && l.sign * upness() < -UPWARD_PRESS
            ) softDescent = l
            // Seated chest press: the same loss on the first push. The large return right after it shows the hand had gone out.
            if (openingPushX != 0 && !helper && repCount == 0 && validDuration &&
                l.area in SOFT_PUSH_AREA..<0.032 && l.sign * axis[0] * openingPushX > FOREARM_PUSH
            ) softPush = l
            val push = openingPushX != 0 && repCount == 0 && validDuration && l.area >= SOFT_PUSH_AREA &&
                l.sign * axis[0] * openingPushX > FAINT_PUSH
            if (validDuration && l.area >= max(0.032, RELATIVE_LOBE * typical)) {
                val before = cutReturn?.takeIf {
                    first != null && it.sign == l.sign && restEnd > it.start && restEnd <= l.start && l.start - restEnd < MAX_FIRST_LOBE_LAG_NS
                }
                cutReturn = null
                if (before != null) l = l.copy(start = before.start, area = before.area + l.area, peak = max(before.peak, l.peak))
                val descent = softDescent?.takeIf {
                    it.sign != l.sign && it.sign * upness() < -UPWARD_PRESS && it.area + l.area >= 0.13
                }
                val recoveredDescent = verifyFirstDescent && descent != null && descent.area < 0.13 * l.area &&
                    hasBenchOpeningReturn(descent.start, l.start)
                val p = descent?.takeIf { it.area >= 0.13 * l.area || recoveredDescent } ?: softPush?.takeIf {
                    it.sign != l.sign && l.start - it.end < SOFT_PUSH_GAP_NS && it.area >= SOFT_PUSH_BALANCE * l.area
                } ?: first
                val softOpening = p != null && p === softPush
                softDescent = null
                softPush = null
                // A press answered by only a fraction of a return is a sticking point mid-press, or the hand
                // leaving the handles after the set. The resumed press pairs with its own lowering instead.
                // A barbell bench ends the same way: lowering into the hooks swings back by less than half a press.
                // Machine bench v1 also measures the return against the set's typical half-stroke.
                val machineOpening = openingDirection == OpeningDirection.UP
                val topStartOpening = openingDirection == OpeningDirection.DOWN
                val partialReturn = p != null && (watchPrime || streamGravity) && (machineOpening || topStartOpening) && bench && hasGravity && repCount >= 2 &&
                    direction == p.sign && l.sign != p.sign &&
                    l.area < STALL_RETURN_FRACTION * (if (streamGravity) max(p.area, typical) else p.area)
                if (direction == 0 || l.sign == direction) first = l
                // Once gravity confirms the expected opening direction (press for machine bench, lowering for barbell
                // bench), the first pair needs only the usual balance because the first half from rest is attenuated
                // by the high-pass filter.
                val pushing = if (p == null) 0.0 else p.sign * axis[0] * openingPushX
                val confirmedOpening = pushing > FOREARM_PUSH || streamGravity && hasGravity && (
                    machineOpening && p != null && p.sign * upness() > UPWARD_PRESS ||
                    topStartOpening && p != null && p.sign * upness() < -UPWARD_PRESS
                )
                // Handles start at the chest, so a real return follows a push, however faint. A "return" straight from rest
                // means the watch is on the other wrist than set: then the pair stands, as it did before v10.
                val pushedBefore = p != null && pushBefore?.let { it.start < p.start && p.start - it.end < SOFT_PUSH_GAP_NS } == true
                val wrongOpeningDirection = direction == 0 && pushing < -FOREARM_PUSH && pushedBefore || bench && direction == 0 && hasGravity && p != null && (
                    (watchPrime || streamGravity) && machineOpening && p.sign * upness() < -UPWARD_PRESS ||
                    topStartOpening && p.sign * upness() > UPWARD_PRESS
                )
                // Seated chest press after two reps: arms sinking onto the lap after the last rep give a far smaller return.
                // The push may be small: the high-pass attenuates the first one after a breather.
                val tooSmall = openingPushX != 0 && repCount >= 2 && l.sign != direction && l.area < SMALL_RETURN * typical
                // A slow lowering can be attenuated by the high-pass filter, or the learned axis can
                // turn while the bar descends. Require independent down-and-up travel for either case.
                val verifiedDescent = recoveredDescent || verifyFirstDescent && wrongOpeningDirection && p != null &&
                    hasBenchOpeningReturn(p.start, l.start)
                val balance = when {
                    softOpening -> SOFT_PUSH_BALANCE
                    repCount == 0 && !confirmedOpening -> INITIAL_BALANCE
                    else -> 0.13
                }
                if (bridgeRests && partialReturn) cutReturn = l
                val pause = if (p != null && restEnd > p.end) restNs else 0L
                val held = pause > 0 && before == null && l.start - restEnd < MAX_FIRST_LOBE_LAG_NS || heldDescent && p != null && holdEnd > p.end && holdEnd <= l.start &&
                    l.start - holdEnd < MAX_FIRST_LOBE_LAG_NS && p.area >= typical * 0.5 && l.area >= typical * 0.5
                if (p != null && !partialReturn && !tooSmall && p.sign != l.sign && (held || l.start - p.end < MAX_FIRST_LOBE_LAG_NS) &&
                    l.end - p.start in 650_000_000L..8_000_000_000L + pause &&
                    (verifiedDescent || min(l.area, p.area) >= balance * max(l.area, p.area)) &&
                    l.area + p.area >= 0.13 && (direction == 0 || direction == p.sign) &&
                    (!wrongOpeningDirection || verifiedDescent)
                ) {
                    first = null
                    // Machine bench v1: a jolt right after a release is the stack reaching its stops at the bottom of
                    // that lowering, not a placement, so it does not veto the next rep.
                    // A tilt or a fast grip change can create a plausible pair on the learned axis.
                    // Check independent vertical travel before a pair can establish the phase.
                    val invalidOpening = checkBenchOpeningReturn && direction == 0 && hasGravity &&
                        !hasBenchOpeningReturn(p.start, l.start)
                    // An early setup lobe can make the slow filter put its turnaround before the actual press.
                    // Recheck the same vertical travel using the independently validated fast filter's first pair,
                    // only when its return closes within the slow filter's own return.
                    val correctedOpening = if (invalidOpening &&
                        recoverBenchOpeningBoundary && quick?.repCount == 1
                    ) latestQuick?.takeIf { fast ->
                        fast.startTimestampNs >= p.start && fast.turnaroundTimestampNs >= l.start &&
                            fast.endTimestampNs in (l.end - 350_000_000L)..l.end &&
                            hasBenchOpeningReturn(fast.startTimestampNs, fast.turnaroundTimestampNs)
                    } else null
                    val setupMotion = invalidOpening && correctedOpening == null
                    // The stack reaching its stops at the end of a return is no rack placement when an ordinary rep follows on time.
                    val usual = if (intervals.size >= 2) intervals.sorted()[intervals.size / 2].toDouble() else 0.0
                    val ordinaryRep = openingPushX != 0 && usual > 0 && (t - lastRep) / usual in 0.75..1.25 &&
                        p.area / typical in 0.8..1.4 && l.area / typical in 0.8..1.4
                    if (setupMotion ||
                        (!(streamGravity && machineOpening) && !ordinaryRep && shockNs >= 0 && p.start < shockNs && shockNs < l.start && lastRep < shockNs && shockNs - lastRep < 650_000_000L) ||
                        recoilBlocked || !consistent(p, l)
                    ) {
                        // The "return" was the filter settling after the bar stopped: the real one is still to come.
                        if (noReturnMotion && restEnd > l.start && direction == p.sign) {
                            first = p
                            cutReturn = l
                        }
                        return null
                    }
                    direction = p.sign
                    val extent = l.area + p.area
                    val half = extent * 0.5
                    typical = if (typical <= 0) half else typical + 0.22 * (half.coerceIn(0.5 * typical, 2 * typical) - typical)
                    if (lastRep >= 0 && t - lastRep in 650_000_000L..8_000_000_000L) {
                        intervals.addLast(t - lastRep)
                        if (intervals.size > 5) intervals.removeFirst()
                    }
                    repCount++
                    countedPushX = axis[0]
                    countedUp = upness()
                    restNs = 0L
                    cutReturn = null
                    lastRep = t
                    burst = -1
                    pulseEnd = -1
                    rackSettled = false
                    val repStart = correctedOpening?.startTimestampNs ?: p.start
                    val repTurn = correctedOpening?.turnaroundTimestampNs ?: l.start
                    ev = ProfiledMotionRepEvent(repStart, repTurn, t, (t - repStart) / 1_000_000L, max(p.peak, l.peak), extent, 0.0, 0.88)
                }
            }
            if (push) pushBefore = l
        }
        if (sign == 0 && next != 0) {
            sign = next
            start = t
            area = 0.0
            peak = 0.0
        }
        if (sign != 0) {
            area += abs(v) * dt
            peak = max(peak, abs(v))
        }
        return ev
    }
}
