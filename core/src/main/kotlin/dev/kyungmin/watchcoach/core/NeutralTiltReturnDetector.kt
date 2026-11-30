package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.exp

/** A quiet-gyro neutral grip can describe a *loop* of acceleration directions on the lift alone.
 * Accept two curved excursions only if the second winds the other way and retraces the first.
 * Specific force is not a measurement of body height, nor proof that the wrist actually rotated. */
internal class NeutralTiltReturnDetector(private val profile: ExerciseTrackingProfile, private val recoverPhase: Boolean) {
    private companion object {
        const val HANG_RADIUS = .1221 // unit-vector chord for 7 degrees from the observed hang
        const val MIN_EXCURSION = .23
        const val POINT_SPACING = .025 // do not integrate the noise of a held pose as arc length
        const val MIN_BEND = .08 // swept area / squared excursion; straight out-and-back has zero
        const val MATCH_ERROR = .14 // same arc-relative tolerance as the gyro path matcher
        const val SMOOTH_SECONDS = .060
    }

    private data class Point(val direction: Vec3, val arc: Double, val t: Long)
    private data class Leg(val start: Long, val end: Long, val points: List<Point>, val extent: Double,
                           val winding: Double, val peakRate: Double) {
        val length get() = points.last().arc
        fun at(fraction: Double): Point {
            val arc = length * fraction
            val index = points.binarySearchBy(arc) { it.arc }
            if (index >= 0) return points[index]
            val b = points[-index - 1]; val a = points[-index - 2]
            val f = (arc - a.arc) / (b.arc - a.arc)
            return Point(a.direction + (b.direction - a.direction) * f, arc, a.t + ((b.t - a.t) * f).toLong())
        }
    }

    private var reference: Vec3? = null
    private var smooth: Vec3? = null
    private var previous: Vec3? = null
    private var start = 0L
    private val points = mutableListOf<Point>()
    private var extent = 0.0
    private var winding = 0.0
    private var peakRate = 0.0
    private var outward: Leg? = null
    private var recovering = false
    private var nearSince = 0L
    // A direction at a fixed radius, never a pre-gap leg, time, or displacement. Hang and top
    // can coincide, but closed lifts and descents can leave that neighbourhood on different paths.
    private var lastLiftExit: Vec3? = null
    private var phaseWitness: Vec3? = null
    val candidateStartNs: Long? get() = outward?.start ?: start.takeIf { extent >= MIN_EXCURSION }
    val inProgressOrLost get() = recovering || phaseWitness != null || outward != null || points.isNotEmpty()

    private fun clearLeg() { points.clear(); extent = 0.0; winding = 0.0; peakRate = 0.0 }
    fun reset() { clearLeg(); reference = null; previous = null; smooth = null; outward = null; recovering = false; nearSince = 0L; lastLiftExit = null; phaseWitness = null }
    fun lose(sensorGap: Boolean = false) {
        val witness = if (sensorGap && recoverPhase) phaseWitness ?: reference?.let { h ->
            exitAtRadius(outward?.points ?: points, h) ?: lastLiftExit
        } else null
        reset(); recovering = true; phaseWitness = witness
    }

    private fun exitAtRadius(path: List<Point>, h: Vec3): Vec3? {
        for (i in 1 until path.size) {
            val b = path[i].direction; val rb = (b - h).length()
            if (rb < MIN_EXCURSION) continue
            val a = path[i-1].direction; val ra = (a - h).length()
            if (ra >= MIN_EXCURSION) return null // No observed departure from inside this radius.
            return a + (b - a) * ((MIN_EXCURSION - ra) / (rb - ra))
        }
        return null
    }

    fun add(s: SensorSample, gap: Long, hang: DoubleArray): ProfiledMotionRepEvent? {
        val t = s.timestampNs
        val a = Vec3(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
        if (a.length() !in 6.0..14.0) { lose(); return null }
        val h = reference ?: Vec3(hang[0], hang[1], hang[2]).let { it * (1 / it.length()) }.also { reference = it }
        val base = smooth ?: a
        val filtered = base + (a - base) * (1 - exp(-gap / 1e9 / SMOOTH_SECONDS)); smooth = filtered
        val norm = filtered.length()
        if (norm < 1.0) { lose(); return null }
        val p = filtered * (1 / norm); val old = previous ?: h; previous = p
        val radius = (p - h).length(); val near = radius <= HANG_RADIUS
        if (recovering) {
            if (phaseWitness != null && near) recovering = false // Observe from here; not proof this is the bottom.
            else if (!near) nearSince = 0L else if (nearSince == 0L) nearSince = t
            else if (t - nearSince >= StartPoseGateConfig.WORKOUT_HOLD_MS * 1_000_000L) recovering = false
            return null
        }
        val first = outward
        val strokeStart = first?.start ?: if (points.isEmpty()) t else start
        if (t - strokeStart > profile.maximumRepMs * 1_000_000L) { lose(); return null }
        if (points.isEmpty()) {
            if (near) return null
            start = t - gap; points += Point(old, 0.0, start)
        }
        peakRate = maxOf(peakRate, (p - old).length() * 1e9 / gap)
        extent = maxOf(extent, radius)
        val last = points.last(); val step = (p - last.direction).length()
        if (step >= POINT_SPACING || near && step > 0.0) {
            val u = last.direction - h; val v = p - h
            winding += signedArea(h, u, v)
            points += Point(p, last.arc + step, t)
        }
        if (!near) return null
        if (extent < MIN_EXCURSION) { clearLeg(); return null }
        val leg = Leg(start, t, points.toList(), extent, winding, peakRate); clearLeg()
        val exit = if (recoverPhase && first == null) exitAtRadius(leg.points, h) else null
        val witness = phaseWitness
        val hasWinding = abs(leg.winding) >= 2 * MIN_BEND * leg.extent * leg.extent
        if (first == null && witness != null) {
            val forwardError = ((exit ?: return null) - witness).length()
            if (forwardError > HANG_RADIUS) return null
            if (hasWinding) {
                val reverse = exitAtRadius(leg.points.asReversed(), h) ?: return null
                // Do not arm on a descent, or on a loop whose two exits look the same.
                if (forwardError + POINT_SPACING >= (reverse - witness).length()) return null
            }
        }
        if (!hasWinding) {
            // When the top is away from hang, a single excursion contains both legs. A curved
            // outbound and its reverse have near-zero total area; so does a straight translation.
            // Require a real bend on BOTH halves as well as reverse path agreement.
            if (first == null) openArcReturn(leg, h)?.let { lastLiftExit = exit; phaseWitness = null; return it }
            lose(); return null
        }
        if (first == null) { lastLiftExit = exit; outward = leg; return null }
        val duration = (t - first.start) / 1_000_000L
        val error = (0..8).maxOf { i -> (first.at(i / 8.0).direction - leg.at((8 - i) / 8.0).direction).length() } / minOf(first.length, leg.length)
        if (duration !in profile.minimumRepMs..profile.maximumRepMs || first.winding * leg.winding >= 0 || error > MATCH_ERROR) {
            lose(); return null
        }
        outward = null; phaseWitness = null
        return ProfiledMotionRepEvent(first.start, first.end, t, duration, maxOf(first.peakRate, leg.peakRate),
            first.length + leg.length, 0.0, 1.0 - error)
    }

    private fun signedArea(h: Vec3, u: Vec3, v: Vec3) =
        h.x * (u.y*v.z - u.z*v.y) + h.y * (u.z*v.x - u.x*v.z) + h.z * (u.x*v.y - u.y*v.x)

    private fun openArcReturn(leg: Leg, h: Vec3): ProfiledMotionRepEvent? {
        val ms = (leg.end - leg.start) / 1_000_000L
        if (ms !in profile.minimumRepMs..profile.maximumRepMs) return null
        val p = (0..16).map { leg.at(it / 16.0) }
        fun area(from: Int) = (from until from + 8).sumOf { signedArea(h, p[it].direction - h, p[it+1].direction - h) }
        val a = area(0); val b = area(8)
        if (a*b >= 0 || minOf(abs(a), abs(b)) < 2 * MIN_BEND * leg.extent * leg.extent) return null
        val error = (0..8).maxOf { (p[it].direction - p[16-it].direction).length() } / (leg.length / 2)
        if (error > MATCH_ERROR) return null
        return ProfiledMotionRepEvent(leg.start, p[8].t, leg.end, ms, leg.peakRate, leg.length, 0.0, 1.0-error)
    }
}
