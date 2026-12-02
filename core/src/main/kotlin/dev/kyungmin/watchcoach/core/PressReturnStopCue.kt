package dev.kyungmin.watchcoach.core

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Cue timing for machine chest presses counted by [AdaptivePressDetector] (press v8).
 *
 * The detector releases a rep once its return is evident, which on recorded machine chest press sets is
 * while the handles are still braking on their way back (note #43). This only moves
 * the cue: after each release it follows the braking acceleration of that return (gravity carried by the gyro) and
 * records when the braking ends, i.e. the handles have stopped. The next cues are held back by the median of the
 * last three such intervals. Counting, event times and set-end decisions are unchanged. Integrating to a velocity
 * is avoided on purpose: its drift and filter lag moved the measured stop by hundreds of milliseconds.
 *
 * [benchHoldMs] (translation press v6, flat machine bench): the bar is lowered straight into the next press, so the
 * braking of a lowering runs on into the press and never ends on its own (measured 56-1,061 ms after release on 26
 * real sets, which put cues inside the next press). Only the hold-back is used there: on 26 recorded machine bench
 * sets the lowering stopped a median 281 ms (p10 160, p90 420) after the release, so every cue waits that long.
 */
internal class PressReturnStopCue(private val benchHoldMs: Long? = null) {
    private companion object {
        const val GRAVITY_TAU_S = 4.0
        const val SMOOTH_TAU_S = 0.06
        /** The braking is over once it falls below this share of its strongest value after the release. */
        const val STOP_FRACTION = 0.15
        /** Below this the hand is not braking at all at the release (m/s^2): nothing to measure. */
        const val MIN_BRAKE = 0.15
        const val MAX_WATCH_NS = 1_200_000_000L
        const val MAX_GAP_NS = 150_000_000L
        /** Fewer than three stops measured in this set: on the 2026-12-02 chest press sets reps stopped 20-160 ms after release. */
        const val FIRST_REP_DELAY_MS = 120L
        const val MAX_DELAY_MS = 400L
        const val RECENT = 3
    }

    private val gravity = DoubleArray(3)
    private val lin = DoubleArray(3)
    private var lastNs = -1L
    private var hasGravity = false

    private var watchFromNs = -1L
    private val brake = DoubleArray(3)
    private var peak = 0.0
    private val measured = ArrayDeque<Long>()

    fun reset() {
        lastNs = -1L; hasGravity = false; lin.fill(0.0); watchFromNs = -1L; measured.clear()
    }

    fun observe(s: SensorSample) {
        val t = s.timestampNs
        val a = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
        if (s.sensorAccuracy == 0 || a.any { !it.isFinite() } || !s.gyroscopeX.isFinite() ||
            !s.gyroscopeY.isFinite() || !s.gyroscopeZ.isFinite()) { reset(); return }
        if (lastNs >= 0 && t <= lastNs) return
        if (lastNs < 0 || t - lastNs > MAX_GAP_NS) {
            a.copyInto(gravity); hasGravity = true; lin.fill(0.0); watchFromNs = -1L; lastNs = t; return
        }
        val dt = (t - lastNs) / 1e9
        lastNs = t
        // Carry gravity with the wrist rotation, then let it settle slowly toward the measured acceleration.
        val x = s.gyroscopeX.toDouble(); val y = s.gyroscopeY.toDouble(); val z = s.gyroscopeZ.toDouble()
        val rate = sqrt(x * x + y * y + z * z)
        if (rate > 1e-8) {
            val angle = rate * dt; val c = cos(angle); val k = sin(angle) / rate
            val bx = gravity[0]; val by = gravity[1]; val bz = gravity[2]
            val d = (1 - c) * (x * bx + y * by + z * bz) / (rate * rate)
            gravity[0] = c * bx - k * (y * bz - z * by) + d * x
            gravity[1] = c * by - k * (z * bx - x * bz) + d * y
            gravity[2] = c * bz - k * (x * by - y * bx) + d * z
        }
        val g = 1 - exp(-dt / GRAVITY_TAU_S)
        val f = 1 - exp(-dt / SMOOTH_TAU_S)
        for (i in 0..2) {
            gravity[i] += (a[i] - gravity[i]) * g
            lin[i] += (a[i] - gravity[i] - lin[i]) * f
        }
        if (watchFromNs < 0) return
        val along = lin[0] * brake[0] + lin[1] * brake[1] + lin[2] * brake[2]
        if (along > peak) peak = along
        when {
            along <= STOP_FRACTION * peak -> { remember(t - watchFromNs); watchFromNs = -1L }
            t - watchFromNs > MAX_WATCH_NS -> watchFromNs = -1L // never settled: no evidence from this rep
        }
    }

    /** Called with the sample that released a rep; returns how long to hold its cue back. */
    fun onRelease(emittedNs: Long): Long {
        benchHoldMs?.let { return it }
        // Until three stops are measured the first, often slower or set-up reps would set the cue alone
        // (2026-12-02 set 1: the first two stops read 600 ms, the rest 20-160 ms), so keep the fixed hold-back.
        val delay = if (measured.size < RECENT) FIRST_REP_DELAY_MS else {
            val sorted = measured.sorted()
            val mid = sorted.size / 2
            val ns = if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
            (ns / 1_000_000L).coerceIn(0L, MAX_DELAY_MS)
        }
        val size = sqrt(lin.sumOf { it * it })
        if (hasGravity && size >= MIN_BRAKE) {
            for (i in 0..2) brake[i] = lin[i] / size
            peak = size
            watchFromNs = emittedNs
        } else watchFromNs = -1L
        return delay
    }

    private fun remember(ns: Long) {
        measured.addLast(ns)
        while (measured.size > RECENT) measured.removeFirst()
    }
}
