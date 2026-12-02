package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** Kettlebell held at the chest: look for a descent and a matching rise, not an acceleration peak.
 * Specific-force magnitude minus its standing value approximates vertical acceleration for this
 * largely vertical movement. It is not a world-space position or a squat-form measurement.
 *
 * [settleOnSpin]: once the return angle has stayed the lowest for 85 ms and the wrist stopped
 * rotating, the angular return is finished even while sensor noise keeps the force from reading
 * quiet. Slow-rotation squats pass under the spin threshold mid-set, so spin alone is not enough.
 * The distance check is unchanged.
 * [chainRejectedReturn]: a stroke whose distances disagree is still not counted, but the observed
 * wrist reversal that ended it starts the next stroke, as after a counted rep. Without it a single
 * rejected stroke in continuous reps disarmed counting until 400 ms of quiet. */
internal class GobletSquatReturnDetector(
    profile: ExerciseTrackingProfile,
    private val settleOnSpin: Boolean = false,
    private val chainRejectedReturn: Boolean = false,
    private val recoverObservedBoundaries: Boolean = false,
) {
    private companion object {
        const val GAP_NS = 450_000_000L
        const val HISTORY_NS = 3_000_000_000L
        const val FILTER_S = .045
        const val ANGLE_HALF_WINDOW_NS = 40_000_000L
        const val FORCE_ONSET = .16       // m/s²; starts an observation, never a count
        const val MIN_DEPTH = .16         // metres, in each direction
        const val MIN_LAUNCH_SPEED = .15  // m/s
        const val MIN_AXIS_ANGLE = .035  // rad, an observable rotation in each direction
        const val STILL_FORCE = .12
        const val STILL_SPIN = .16
        fun magnitude(x: Double, y: Double, z: Double) = sqrt(x*x + y*y + z*z)
    }

    val maximumCycleNs = profile.maximumRepMs * 1_000_000L
    private val minimumCycleNs = profile.minimumRepMs * 1_000_000L
    private val setup = StartPoseStabilityGate(StartPoseGateConfig(requireSetupMotion = false,
        stableDurationMs = StartPoseGateConfig.WORKOUT_HOLD_MS, maxGyroMagnitude = .16, maxSampleGapMs = 150))
    private var calibrated = false
    private var restForce = 0.0
    private var restMin = 0.0; private var restMax = 0.0
    private var biasX = 0.0; private var biasY = 0.0; private var biasZ = 0.0
    private var setupSamples = 0
    private var lastNs = -1L
    private var filtered = 0.0
    private var gx = 0.0; private var gy = 0.0; private var gz = 0.0
    private var quietNs = 0L
    private var spinQuietNs = 0L

    private data class Reading(val from: Long, val t: Long, val force: Double, val x: Double, val y: Double, val z: Double)
    private val past = ArrayDeque<Reading>()
    private val pending = ArrayDeque<Reading>()

    private data class Tick(val from: Long, val t: Long, val a: Double, val raw: Double,
                            val x: Double, val y: Double, val z: Double,
                            val wx: Double, val wy: Double, val wz: Double, val quiet: Long, val spinQuiet: Long = 0L) {
        val dt = (t-from) / 1e9
    }
    private data class Mark(val t: Long, val v: Double, val h: Double) {
        // Both endpoints are reversals (zero true speed). Subtracting the trapezoid of
        // endpoint velocities removes a constant acceleration bias on this half-stroke.
        fun travelTo(b: Mark) = b.h - h - .5 * (b.t-t)/1e9 * (v+b.v)
        fun plausibleAt(b: Mark) = b.t > t && abs(b.v-v) < .35 * (b.t-t)/1e9
    }
    private data class Axis(val x: Double, val y: Double, val z: Double) {
        fun project(gx: Double, gy: Double, gz: Double) = x*gx + y*gy + z*gz
    }
    private data class Launch(val axis: Axis?)
    private class Stroke(val start: Long, val settleOnSpin: Boolean = false, private val standingShortfall: Double = 0.0) {
        var v = 0.0; var h = 0.0; var low = 0.0; var lowNs = start
        var fall = 0.0; var rise = 0.0; var rising = false; var braking = false
        var launch: Launch? = null
        private var rx = 0.0; private var ry = 0.0; private var rz = 0.0
        private var rawV = 0.0; private var rawH = 0.0
        private var peak = 0.0; private var minAfterPeak = 0.0
        private var bottom: Mark? = null; private var standing: Mark? = null
        private var lowestNs = start // when the return angle last went lower, not merely equal
        var rejected = false
        /** The observed wrist reversal at which a rejected stroke handed over to the next descent. */
        var reversalNs: Long? = null; private set
        var shortfall = 0.0; private set

        fun step(s: Tick, observedQuiet: Long = s.quiet): ProfiledMotionRepEvent? {
            val prevV = v; v += s.a*s.dt; h += .5*(prevV+v)*s.dt
            // The filtered signals confirm phases, but their delay mixes neighbouring strokes.
            // Measure travel on the original sample clock at the observed angular extrema.
            rawH += (rawV + .5*s.raw*s.dt)*s.dt; rawV += s.raw*s.dt
            rx += s.wx*s.dt; ry += s.wy*s.dt; rz += s.wz*s.dt
            if (h < low) { low = h; lowNs = s.t }
            fall = maxOf(fall, -v)
            val depth = -low; val duration = (s.t-start)/1e9
            if (launch == null && s.a > FORCE_ONSET && fall > MIN_LAUNCH_SPEED) {
                val angle = magnitude(rx, ry, rz)
                launch = Launch(if (angle > MIN_AXIS_ANGLE) Axis(rx/angle, ry/angle, rz/angle) else null)
            }
            if (depth > MIN_DEPTH && v > .11) rising = true
            if (rising) {
                rise = maxOf(rise, v)
                if (rise > .14 && s.a < -.18) braking = true
            }
            val axis = launch?.axis
            if (axis != null) {
                val angle = axis.project(rx, ry, rz)
                val rate = axis.project(s.x, s.y, s.z)
                if (angle >= peak) {
                    peak = angle; minAfterPeak = angle; bottom = Mark(s.t, rawV, rawH); standing = null
                } else if (peak-angle > .04 && angle <= minAfterPeak) {
                    if (angle < minAfterPeak || standing == null) lowestNs = s.t
                    minAfterPeak = angle; standing = Mark(s.t, rawV, rawH)
                }
                val turn = bottom; val back = standing
                // The return angle has held as the minimum while the wrist stopped rotating.
                val settled = settleOnSpin && back != null && s.t-lowestNs >= 85_000_000L && s.spinQuiet >= 85_000_000L
                if (braking && turn != null && back != null && minAfterPeak < .22*peak && (rate > .012 || observedQuiet >= 85_000_000L || settled)) {
                    val end = if (observedQuiet >= 85_000_000L) Mark(s.t, rawV, rawH) else back
                    val top = Mark(start, 0.0, 0.0)
                    val down = -top.travelTo(turn); val up = turn.travelTo(end)
                    if (s.t-end.t <= GAP_NS && top.plausibleAt(turn) && turn.plausibleAt(end) && minOf(down, up) > MIN_DEPTH) {
                        // A short rise can leave the next departure below the last standing height.
                        val standingDistance = down + standingShortfall
                        if (up in .80*down..1.25*down ||
                            standingShortfall > 0.0 && up > 1.25*down && up in .80*standingDistance..1.25*standingDistance
                        ) return event(turn.t, end.t, minOf(down, up))
                        if (up < .80*down) shortfall = down-up
                    }
                    if (s.quiet >= 130_000_000L || rate > .075) rejected = true
                    if (rate > .075) reversalNs = back.t
                }
            } else {
                // No reliable rotating landmark. Require observed fall, rise, braking and
                // closure of the displacement as well as a slow return to standing.
                if (braking && duration > .75) {
                    val nearRest = abs(v) < maxOf(.20, .33*rise)
                    if (h >= -maxOf(.035, .20*depth) && nearRest &&
                        (h-.5*duration*v >= -maxOf(.015, .035*depth) || s.quiet >= 120_000_000L && abs(h) < .20*depth))
                        return event(lowNs, s.t, minOf(depth, depth+h))
                    if (v < -maxOf(.20, .33*rise) || s.quiet >= 120_000_000L && abs(v) < .10) rejected = true
                }
                if (s.quiet >= 120_000_000L && abs(v) < maxOf(.09, .22*maxOf(fall, rise))) v = 0.0
            }
            if (s.quiet >= 150_000_000L && fall < .10 || duration > 2 && maxOf(depth, abs(h)) < .07) rejected = true
            return null
        }
        private fun event(turn: Long, end: Long, travel: Double) = ProfiledMotionRepEvent(start, turn, end,
            (end-start)/1_000_000L, maxOf(fall, rise), travel, 0.0, .7)
    }

    private var stroke: Stroke? = null
    val candidateStartNs: Long? get() = stroke?.takeIf { it.launch != null && -it.low > MIN_DEPTH }?.start
    private var armed = true
    private var initialRise = 0.0
    private var lastLaunch: Launch? = null
    private var standingBeforeGap = false
    private var resumeLaunch: Launch? = null
    private var sawPositive = false
    private var negativeFrom = -1L
    private val recent = ArrayDeque<Tick>()
    // Only a departure observed from quiet can register a force-only restart. Never learn
    // a new reference from an inferred boundary or carry one across a new setup.
    private var fromQuiet = true
    private var opening: List<Tick> = emptyList()

    fun reset() {
        setup.reset(); calibrated = false; setupSamples = 0; lastNs = -1L
        restForce = 0.0; biasX = 0.0; biasY = 0.0; biasZ = 0.0
        breakStream(null); armed = true; fromQuiet = true; opening = emptyList()
    }
    private fun breakStream(reference: Launch?) {
        stroke = null; recent.clear(); armed = false; lastLaunch = null; resumeLaunch = reference
        past.clear(); pending.clear()
        standingBeforeGap = false
        sawPositive = false; negativeFrom = -1L; fromQuiet = false
        filtered = 0.0; gx = 0.0; gy = 0.0; gz = 0.0; quietNs = 0L; spinQuietNs = 0L; initialRise = 0.0
    }
    private fun force(s: SensorSample) = magnitude(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
    private fun stableSetup(s: SensorSample, f: Double) {
        lastNs = s.timestampNs
        val hold = setup.observe(s)
        if (!hold.stable || abs(f-9.80665) > .65 || setupSamples > 0 && abs(f-restForce) > .45) {
            setup.reset(); setupSamples = 0; calibrated = false; return
        }
        if (hold.stableDurationMs == 0L) { setupSamples = 0; calibrated = false }
        if (!calibrated) {
            if (setupSamples == 0) { restMin = f; restMax = f }
            restMin = minOf(f, restMin); restMax = maxOf(f, restMax)
            setupSamples++
            restForce += (f-restForce)/setupSamples
            biasX += (s.gyroscopeX-biasX)/setupSamples; biasY += (s.gyroscopeY-biasY)/setupSamples; biasZ += (s.gyroscopeZ-biasZ)/setupSamples
            calibrated = hold.ready
        }
    }
    fun prime(samples: Iterable<SensorSample>) {
        reset()
        val it = samples.iterator()
        while (it.hasNext()) {
            val s = it.next(); val f = force(s)
            // The last preparation timestamp is shared with the start of movement. One
            // downward edge after a complete stable hold is not a new gravity baseline.
            // Do not start a stroke in preparation or excuse a fault/gap at that boundary.
            if (!it.hasNext() && calibrated && s.timestampNs-lastNs in 1..150_000_000L && s.sensorAccuracy != 0 &&
                f in restForce-3.5..restForce && magnitude(s.gyroscopeX.toDouble(), s.gyroscopeY.toDouble(), s.gyroscopeZ.toDouble()) < .16) {
                lastNs = s.timestampNs
            } else stableSetup(s, f)
        }
    }
    fun add(s: SensorSample): ProfiledMotionRepEvent? {
        val t = s.timestampNs
        if (t <= lastNs || t < 0L) return null
        val f = force(s)
        if (s.sensorAccuracy == 0 || !f.isFinite() || !s.gyroscopeX.isFinite() || !s.gyroscopeY.isFinite() || !s.gyroscopeZ.isFinite()) {
            reset(); lastNs = t; return null
        }
        if (!calibrated) { stableSetup(s, f); return null }
        val from = lastNs; lastNs = t
        if (t-from > GAP_NS) {
            if (t-from > maximumCycleNs) { reset(); stableSetup(s, f) }
            else {
                // A verified standing stop on both sides lets us rearm without integrating across the gap.
                val stoppedAtReturn = recoverObservedBoundaries && lastLaunch != null && stroke == null &&
                    quietNs >= 85_000_000L && pending.all { isQuiet(it.force, it.x, it.y, it.z) }
                breakStream(stroke?.launch ?: lastLaunch)
                standingBeforeGap = stoppedAtReturn &&
                    isQuiet(f-restForce, s.gyroscopeX-biasX, s.gyroscopeY-biasY, s.gyroscopeZ-biasZ)
            }
            return null
        }
        pending.addLast(Reading(from, t, f-restForce, s.gyroscopeX-biasX, s.gyroscopeY-biasY, s.gyroscopeZ-biasZ))
        var event: ProfiledMotionRepEvent? = null
        // Wait for the far side of a short angular window. Its centre, not the callback
        // that completes it, is the force sample at which the displacement is measured.
        while (t-pending.first().t >= ANGLE_HALF_WINDOW_NS || pending.size > 64) {
            val mid = pending.removeFirst()
            while (past.isNotEmpty() && mid.t-past.first().t > ANGLE_HALF_WINDOW_NS) past.removeFirst()
            var x = mid.x; var y = mid.y; var z = mid.z; var n = 1
            for (p in past) { x += p.x; y += p.y; z += p.z; n++ }
            for (p in pending) {
                if (p.t-mid.t > ANGLE_HALF_WINDOW_NS) break
                x += p.x; y += p.y; z += p.z; n++
            }
            event = observe(mid, x/n, y/n, z/n) ?: event
            past.addLast(mid); if (past.size > 64) past.removeFirst()
        }
        return event
    }

    private fun observe(mid: Reading, wx: Double, wy: Double, wz: Double): ProfiledMotionRepEvent? {
        val t = mid.t; val from = mid.from
        val alpha = 1-exp(-(t-from)/1e9/FILTER_S)
        filtered += alpha*(mid.force-filtered)
        gx += alpha*(mid.x-gx); gy += alpha*(mid.y-gy); gz += alpha*(mid.z-gz)
        quietNs = if (abs(filtered) < STILL_FORCE && magnitude(gx, gy, gz) < STILL_SPIN) quietNs + (t-from) else 0L
        spinQuietNs = if (magnitude(gx, gy, gz) < STILL_SPIN) spinQuietNs + (t-from) else 0L
        val tick = Tick(from, t, filtered, mid.force, gx, gy, gz, wx, wy, wz, quietNs, spinQuietNs)
        val retainNs = if (resumeLaunch != null || fromQuiet) HISTORY_NS else GAP_NS
        while (recent.isNotEmpty() && (t-recent.first().from > retainNs || recent.size >= 384)) recent.removeFirst()
        recent.addLast(tick)
        if (!armed) {
            if (standingBeforeGap && !isQuiet(mid.force, mid.x, mid.y, mid.z)) standingBeforeGap = false
            if ((standingBeforeGap && quietNs >= 85_000_000L) || quietNs >= 400_000_000L) {
                armed = true; fromQuiet = true; resumeLaunch = null; standingBeforeGap = false
                return null
            }
            stroke = resumeLaunch?.let { recoverDeparture(tick, it) } ?: return null
            armed = true; resumeLaunch = null; return null // prefix already replayed, no inferred count
        }
        val current = stroke ?: run {
            if (standingBeforeGap && !isQuiet(mid.force, mid.x, mid.y, mid.z)) standingBeforeGap = false
            if (standingBeforeGap && quietNs >= 85_000_000L || quietNs >= 400_000_000L) fromQuiet = true
            // A standalone *rise* (e.g. standing up after an expired bottom hold) brakes
            // with negative force too. Its braking is not the next descent from rest.
            initialRise = if (quietNs >= 120_000_000L) 0.0 else maxOf(0.0, initialRise + filtered*tick.dt)
            if (initialRise > MIN_LAUNCH_SPEED) { armed = false; fromQuiet = false; initialRise = 0.0; return null }
            if (filtered >= -FORCE_ONSET) return null
            initialRise = 0.0
            Stroke(from, settleOnSpin).also { stroke = it }
        }
        val event = if (t-current.start <= maximumCycleNs) {
            val quiet = if (current.braking && current.launch?.axis != null && quietNs > 0L) quietThroughWindow(t) else quietNs
            current.step(tick, quiet)
        } else null
        if (fromQuiet && current.launch != null) {
            fromQuiet = false
            // Keep the observed force trace up to the first braking acceleration. Its timing
            // and shape must agree, not just its area. It is not a target depth or cadence.
            opening = if (current.launch?.axis == null && recent.first().from <= current.start)
                recent.filter { it.from >= current.start }.let { ticks ->
                    val end = ticks.indexOfFirst { it.raw > FORCE_ONSET }
                    if (end >= 3 && ticks[end].t-current.start >= 180_000_000L) ticks.take(end+1) else emptyList()
                } else emptyList()
        }
        if (t-current.start > maximumCycleNs || current.rejected) {
            stroke = null; lastLaunch = null; fromQuiet = false; armed = quietNs >= 150_000_000L
            val reversal = current.reversalNs
            if (chainRejectedReturn && current.rejected && reversal != null && recent.first().from <= reversal) {
                // Not a count. The next descent began at this observed reversal; integrate it from there.
                armed = true; lastLaunch = current.launch
                if (recoverObservedBoundaries) return replayRejectedBoundary(reversal, current.shortfall)
                replayFrom(reversal)
            }
            return null
        }
        if (event == null) return null
        if (event.endTimestampNs-current.start < minimumCycleNs) { stroke = null; armed = false; return null }
        lastLaunch = current.launch; stroke = null
        // The standing boundary can precede its confirmation. Do NOT delay the next
        // integration until this callback, and do NOT emit an event from the buffered tail.
        if (event.endTimestampNs < t) replayFrom(event.endTimestampNs)
        return event
    }

    private fun replayFrom(boundary: Long) {
        for (sample in recent) {
            if (sample.from < boundary) continue
            if (stroke == null && sample.a < -FORCE_ONSET) stroke = Stroke(sample.from, settleOnSpin)
            stroke?.step(sample)
        }
    }

    private fun replayRejectedBoundary(boundary: Long, shortfall: Double): ProfiledMotionRepEvent? {
        // The wrist located the reversal, so the next descent starts there even if the
        // filtered force has not crossed onset. Start the force filter at that boundary.
        filtered = 0.0
        val next = Stroke(boundary, settleOnSpin, shortfall)
        for (sample in recent) {
            if (sample.from < boundary) continue
            filtered += (1-exp(-sample.dt/FILTER_S))*(sample.raw-filtered)
            val event = next.step(sample.copy(a = filtered))
            if (event != null && event.endTimestampNs-boundary >= minimumCycleNs) {
                lastLaunch = next.launch
                replayFrom(event.endTimestampNs)
                return event
            }
            if (next.rejected) { armed = false; return null }
        }
        stroke = next
        return null
    }

    private fun isQuiet(force: Double, x: Double, y: Double, z: Double): Boolean =
        abs(force) < STILL_FORCE && magnitude(x, y, z) < STILL_SPIN

    // The samples used to centre the angular estimate have already arrived. If the
    // filtered signal is quiet and all these raw inputs are quiet, their weighted mean
    // stays quiet too. Use that observed hold once; do not wait for the same samples twice.
    private fun quietThroughWindow(t: Long): Long {
        var through = t
        for (p in pending) {
            if (p.t-t > ANGLE_HALF_WINDOW_NS || abs(p.force) >= STILL_FORCE || magnitude(p.x, p.y, p.z) >= STILL_SPIN) break
            through = p.t
        }
        return quietNs + (through-t)
    }

    /** The negative lobe contains both the previous ascent's braking and the new fall. Start
     * only at an observed wrist reversal or a uniquely registered known departure. An opening
     * impulse alone cannot locate this split. No state is integrated through the gap. */
    private fun recoverDeparture(s: Tick, ref: Launch): Stroke? {
        if (s.a < -FORCE_ONSET && sawPositive && negativeFrom < 0) negativeFrom = s.from
        if (s.a <= FORCE_ONSET) return null
        sawPositive = true
        val from = negativeFrom; negativeFrom = -1L
        if (from < 0 || recent.first().from > from) return null
        resumeLaunch = null // an ambiguous first split waits for quiet, not another guessed origin
        val lobe = recent.dropWhile { it.from < from }
        val axis = ref.axis
        val first = if (axis == null) uniqueOpening(lobe) else {
            var angle = 0.0; var low = 0.0; var afterLow = -1
            for ((i, p) in lobe.withIndex()) {
                angle += axis.project(p.wx, p.wy, p.wz)*p.dt
                if (angle < low) { low = angle; afterLow = i+1 }
            }
            afterLow.takeIf { -low > MIN_AXIS_ANGLE && angle-low > MIN_AXIS_ANGLE }
        } ?: return null
        if (first !in 1 until lobe.lastIndex) return null
        val next = Stroke(lobe[first].from, settleOnSpin)
        var fresh = 0.0
        for (i in first..lobe.lastIndex) {
            val p = lobe[i]
            // The matched opening started at rest. Re-filter just its observed samples from
            // zero; including the previous ascent's braking here invents initial velocity.
            val sample = if (axis != null) p else {
                fresh += (1-exp(-p.dt/FILTER_S))*(p.raw-fresh); p.copy(a = fresh)
            }
            if (next.step(sample) != null || next.rejected) return null
        }
        if (axis == null) filtered = fresh
        return next
    }

    private fun uniqueOpening(lobe: List<Tick>): Int? {
        if (opening.isEmpty()) return null
        val tolerance = maxOf(.01, restMax-restMin) // measured quiet spread, with a 1 mg floor
        if (tolerance >= FORCE_ONSET) return null
        val origin = opening.first().from
        var match: Int? = null
        for (i in 1 until lobe.lastIndex) {
            val start = lobe[i].from
            if (start + (opening.last().t-origin) > lobe.last().t) break
            var j = i
            val fits = opening.all { point ->
                val t = start + (point.t-origin)
                while (j < lobe.lastIndex && lobe[j].t < t) j++
                val b = lobe[j]; val a = lobe[maxOf(i,j-1)]
                val raw = if (a === b) b.raw else a.raw + (b.raw-a.raw)*(t-a.t)/(b.t-a.t)
                abs(point.raw-raw) <= tolerance
            }
            if (fits) { if (match != null) return null; match = i }
        }
        return match
    }
}
