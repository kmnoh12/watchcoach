package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.exp

/**
 * Machine bench presses: the lifter lies on the bench and the handles start at the chest, so a set opens with a
 * press and every rep ends with a lowering. Free, smith and dumbbell benches can start at the top and keep the shared
 * translation-press path in [ProfiledMotionRepDetector]; machine benches take every behaviour that depends on that
 * start from here, one saved algorithm id at a time.
 *
 * Translation-press history of the flat machine bench: v1 plain adaptive press; v2 rejects a rack placement cut into
 * a press-return; v3/v4 take gravity from a quiet start; v5 also takes it from the watch's wobbling start window,
 * counts only press-then-lowering and skips a press answered by part of a return; v6 holds the cue back 280 ms.
 *
 * machine-bench-press-v1 (follows translation-press v6 for these exercises; free benches keep the shared id):
 * - Gravity and the first travel axis come from the counted samples, carried by the gyro: the direction averaged over
 *   the first 0.2 s while the hand stays quiet, the size known (9.81). One sample's size error lay along the axis and
 *   made the count depend on which sample counting began on. The watch's
 *   preparation window is not used at all: it is not in any capture, v5/v6 needed it to be at least 0.8 s of
 *   0-1 rad/s wobble and fell back to the v4 phase otherwise, so the count depended on how the user held still.
 * - The set's first pair needs only the usual 0.13 balance once gravity shows it is a press followed by a lowering:
 *   a press from rest is attenuated by the detector's high-pass (10/28 122731 lost its first rep at 0.17 < 0.18).
 * - A jolt just after a release is the stack reaching its stops at the bottom of that lowering, not a rack placement:
 *   it no longer vetoes the next rep (10/28 121425 and 121656 each lost a mid-set rep 0.34/0.48 s after a release).
 * - After two reps a lowering shorter than half of the set's typical half-stroke is not a rep (hand leaving the
 *   handles: 11/05 122356 counted one after the set).
 * - The cue is held back a share of the set's own tempo ([RepTempoCue]).
 * - Conservative where the start is unseen: a set that starts at the top counts from its first press (the opening
 *   lowering is not a rep; all 31 recorded sets start at the chest), and counting begun mid-press drops that cut rep
 *   rather than counting every later rep in the next press.
 * v2 requires evidence of vertical travel in both halves of the opening pair. It also rejects large
 * wrist turns that can distort that evidence while the lifter is getting set up.
 * v3 (flat only) can recheck the opening vertical travel using the validated fast filter boundaries.
 * v4 keeps those pairs and waits for the lowering to slow to a stop before announcing them.
 * v5 supplements missed slow pairs before the same stop check.
 */
internal class MachineBenchPressPath private constructor(private val algorithmId: String, private val exerciseId: String) {
    companion object {
        private const val FLAT = "flat_machine_bench_press"
        val EXERCISES = setOf(FLAT, "incline_machine_bench_press_plate", "decline_machine_bench_press_plate")
        const val LEGACY_ID = "machine-bench-press-v1"
        const val V2_ID = "machine-bench-press-v2"
        const val V3_ID = "machine-bench-press-v3"
        const val V4_ID = "machine-bench-press-v4"
        const val ID = "machine-bench-press-v5"

        /** Current detector id of a machine bench; other exercises keep their family's shared id. */
        fun currentAlgorithmId(exerciseId: String, family: MotionFamily): String? =
            if (family == MotionFamily.TRANSLATION_PRESS_RETURN && exerciseId in EXERCISES) {
                if (exerciseId == FLAT) ID else V2_ID
            } else null

        /** Flat also used this path for its older saved ids. Incline and decline only join at v2. */
        fun forProfile(profile: ExerciseTrackingProfile, algorithmId: String): MachineBenchPressPath? =
            if (profile.family == MotionFamily.TRANSLATION_PRESS_RETURN &&
                (profile.exerciseId == FLAT || algorithmId == V2_ID && profile.exerciseId in EXERCISES))
                MachineBenchPressPath(algorithmId, profile.exerciseId) else null

        /** 26 recorded machine bench sets (wobbling watch prime): the lowering stopped a median 281 ms after release. */
        private const val V6_RETURN_STOP_HOLD_MS = 280L
        private const val V1 = "translation-press-return-family-v1"
        private val QUIET_START = setOf("translation-press-return-family-v3", "translation-press-return-family-v4",
            "translation-press-return-family-v5", "translation-press-return-family-v6")
        private val WATCH_PRIME = setOf("translation-press-return-family-v5", "translation-press-return-family-v6")
        private const val V6 = "translation-press-return-family-v6"
    }

    private val usesStreamGravity = algorithmId in setOf(LEGACY_ID, V2_ID, V3_ID, V4_ID, ID)

    fun pressDetector(): AdaptivePressDetector = AdaptivePressDetector(
        bench = true,
        rejectMidStrokePlacement = algorithmId != V1,
        gravityMode = if (algorithmId in QUIET_START) AdaptivePressDetector.GravityMode.QUIET_START
            else AdaptivePressDetector.GravityMode.NONE,
        // Handles start at the chest, so a set opens with a press and ends after a lowering.
        watchPrime = algorithmId in WATCH_PRIME,
        streamGravity = usesStreamGravity,
        checkBenchOpeningReturn = algorithmId in setOf(V2_ID, V3_ID, V4_ID, ID),
        recoverBenchOpeningBoundary = algorithmId in setOf(V3_ID, V4_ID, ID),
        waitForBenchReturn = algorithmId == V4_ID || algorithmId == ID,
        recoverSlowReturn = algorithmId == ID,
    )

    /**
     * v6: reps were released 0.2-0.5 s before the bar stopped at the chest (note #43), so the cue is held back.
     * Without gravity a set can still take its phase from the press (cue already late): that cue is left alone.
     */
    fun stopCue(): PressReturnStopCue? = if (algorithmId == V6) PressReturnStopCue(benchHoldMs = V6_RETURN_STOP_HOLD_MS) else null

    /** Whether the stop cue applies to this release. */
    fun cueAtStop(press: AdaptivePressDetector): Boolean = press.knowsUp

    /**
     * The cue waits a share of this set's own rep period (see [RepTempoCue]). The flat bench was retuned on
     * 2026-12-13 (buzz still felt ahead of the bar): 205 reps of 24 recorded sets went from a median 170 ms before
     * the stop to 90 ms. Incline and decline have no recordings and keep the v1 values.
     * The first rep has no period yet: its 300 ms was 0.2 s less than the 0.19 share gives these sets (2.0-2.7 s a rep),
     * so rep 1 alone still buzzed early on 34 of 36 sets (2026-12-23). It now waits what a 2.4 s rep would.
     */
    fun tempoCue(): RepTempoCue? = when {
        !usesStreamGravity || algorithmId == V4_ID || algorithmId == ID -> null
        algorithmId in setOf(V2_ID, V3_ID) && exerciseId == FLAT -> RepTempoCue(0.19, firstDelayMs = 450L, maxDelayMs = 500L)
        else -> RepTempoCue(0.16)
    }
}

/**
 * Cue timing for machine-bench v1. A rep is released in its lowering; the bar reaches the chest a set-dependent time
 * later. On 31 recorded flat machine bench sets that time was 0.38-0.76 s per set (zero-phase vertical velocity; the
 * bottom-contact jolt, where present, fell 0.04 s from it) and followed the set's tempo: 0.22 (p10 0.17, p90 0.28) of
 * the release-to-release period. The next press is under way only ~0.14 s after the stop, and the stop of one rep
 * predicts the next only to about +-0.1 s, so the cue cannot sit on the stop without sometimes landing in the next
 * press. The cue is therefore held back [periodShare] of the median of the set's last three release intervals. The
 * v1 share, 0.16, was the largest share with no cue inside a next press and none >150 ms late on the 10-24/10-28/10-30 sessions (chosen there
 * only; on the held-out 11-05/11-10/11-18/12-02 sets the cue came a median 200 ms before the stop and never inside the
 * next press). Until two reps give a period the cue waits [firstDelayMs].
 *
 * Seated chest presses use it too (2026-12-13). Their release is in the return as well, and the braking-acceleration
 * estimate of press v8 ([PressReturnStopCue]) ended early: on 185 recorded reps the buzz came a median 320 ms before
 * the handles stopped (machine chest press 360 ms, chest press 180 ms). A 0.15 share with a 300 ms first rep puts it
 * a median 70 ms before, with no more cues inside the next press than before (8 of 185).
 */
internal class RepTempoCue(
    private val periodShare: Double,
    private val firstDelayMs: Long = 0L,
    /** v1 default: the same ceiling as the press v8 stop cue. */
    private val maxDelayMs: Long = 400L,
) {
    private companion object {
        const val MIN_PERIOD_NS = 650_000_000L
        /** A longer gap is a pause, not the tempo. */
        const val MAX_PERIOD_NS = 4_000_000_000L
        const val RECENT = 3
    }

    private var lastReleaseNs = -1L
    private val periods = ArrayDeque<Long>()

    fun reset() { lastReleaseNs = -1L; periods.clear() }

    fun onRelease(releaseNs: Long): Long {
        if (lastReleaseNs >= 0L && releaseNs - lastReleaseNs in MIN_PERIOD_NS..MAX_PERIOD_NS) {
            periods.addLast(releaseNs - lastReleaseNs)
            while (periods.size > RECENT) periods.removeFirst()
        }
        lastReleaseNs = releaseNs
        if (periods.isEmpty()) return firstDelayMs
        val sorted = periods.sorted()
        val mid = sorted.size / 2
        val median = if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        return (periodShare * median / 1_000_000L).toLong().coerceIn(0L, maxDelayMs)
    }
}

/** A flat bench pair is already counted by the press detector. Follow the current return, including the
 * first one, instead of estimating its remaining time from the period of earlier presses. */
internal class MachineBenchReturn {
    private var bias = 0.0
    private var velocity = 0.0
    private var filtered = 0.0
    private var braking = 0.0
    private var brakingSeconds = 0.0
    private var quietSeconds = 0.0
    private var pending: ProfiledMotionRepEvent? = null

    fun reset() {
        bias = 0.0
        velocity = 0.0
        filtered = 0.0
        braking = 0.0
        brakingSeconds = 0.0
        quietSeconds = 0.0
        pending = null
    }

    fun observe(verticalAcceleration: Double, dt: Double) {
        // Remove slow offset and leak old velocity so drift from the setup cannot accumulate across a set.
        bias += (1 - exp(-dt / 3.0)) * (verticalAcceleration - bias)
        velocity = exp(-dt / 4.0) * velocity + (verticalAcceleration - bias) * dt
        filtered += (1 - exp(-dt / 0.04)) * (velocity - filtered)
        // At the last return the hand can stay on the handles. Drift can leave a small
        // negative velocity even after braking has ended and acceleration has settled.
        braking += (1 - exp(-dt / 0.06)) * (verticalAcceleration - bias - braking)
        brakingSeconds = if (braking > 0.25) brakingSeconds + dt else 0.0
        quietSeconds = if (abs(braking) < 0.45) quietSeconds + dt else 0.0
    }

    fun release(now: Long, event: ProfiledMotionRepEvent?): ProfiledMotionRepEvent? {
        val previous = pending
        if (event != null) pending = event
        // A second pair must never overwrite an unannounced rep. Bound the wait if the wrist
        // keeps moving in the same direction or the velocity estimate never crosses zero.
        if (previous != null && event != null) return previous
        val rep = pending ?: return null
        val elapsed = now - rep.endTimestampNs
        val settled = quietSeconds >= 0.08 && filtered > -0.06 && elapsed >= 400_000_000L
        // A sustained slowdown followed by quiet can leave a larger residual velocity.
        // In that case the braking history already supplies evidence of the return.
        val slowed = brakingSeconds >= 0.50 && quietSeconds >= 0.08 && elapsed >= 500_000_000L
        val drifted = filtered > -0.20 && (slowed || quietSeconds >= 0.25 && elapsed >= 600_000_000L)
        if (filtered < 0 && !settled && !drifted && elapsed < 1_100_000_000L) return null
        return finish()
    }

    fun finish(): ProfiledMotionRepEvent? = pending.also { pending = null }
}
