package dev.kyungmin.watchcoach.core

/**
 * Machine bench presses: the lifter lies on the bench and the handles start at the chest, so a set opens with a
 * press and every rep ends with a lowering. Free, smith and dumbbell benches can start at the top and keep the shared
 * translation-press path in [ProfiledMotionRepDetector]; machine benches take every behaviour that depends on that
 * start from here, one saved algorithm id at a time.
 *
 * Translation-press history of the flat machine bench: v1 plain adaptive press; v2 rejects a rack placement cut into
 * a press-return; v3/v4 take gravity from a quiet start; v5 also takes it from the watch's wobbling start window,
 * counts only press-then-lowering and skips a press answered by part of a return; v6 holds the cue back 280 ms.
 */
internal class MachineBenchPressPath private constructor(private val algorithmId: String) {
    companion object {
        val EXERCISES = setOf("flat_machine_bench_press")

        /** The machine-bench path for this profile, or null when it keeps the shared press path. */
        fun forProfile(profile: ExerciseTrackingProfile, algorithmId: String): MachineBenchPressPath? =
            if (profile.family == MotionFamily.TRANSLATION_PRESS_RETURN && profile.exerciseId in EXERCISES)
                MachineBenchPressPath(algorithmId) else null

        /** 26 recorded machine bench sets (wobbling watch prime): the lowering stopped a median 281 ms after release. */
        private const val V6_RETURN_STOP_HOLD_MS = 280L
        private const val V1 = "translation-press-return-family-v1"
        private val QUIET_START = setOf("translation-press-return-family-v3", "translation-press-return-family-v4",
            "translation-press-return-family-v5", "translation-press-return-family-v6")
        private val WATCH_PRIME = setOf("translation-press-return-family-v5", "translation-press-return-family-v6")
        private const val V6 = "translation-press-return-family-v6"
    }

    fun pressDetector(): AdaptivePressDetector = AdaptivePressDetector(
        bench = true,
        rejectMidStrokePlacement = algorithmId != V1,
        gravityMode = if (algorithmId in QUIET_START) AdaptivePressDetector.GravityMode.QUIET_START
            else AdaptivePressDetector.GravityMode.NONE,
        // Handles start at the chest, so a set opens with a press and ends after a lowering.
        watchPrime = algorithmId in WATCH_PRIME,
    )

    /**
     * v6: reps were released 0.2-0.5 s before the bar stopped at the chest (note #43), so the cue is held back.
     * Without gravity a set can still take its phase from the press (cue already late): that cue is left alone.
     */
    fun stopCue(): PressReturnStopCue? = if (algorithmId == V6) PressReturnStopCue(benchHoldMs = V6_RETURN_STOP_HOLD_MS) else null

    /** Whether the stop cue applies to this release. */
    fun cueAtStop(press: AdaptivePressDetector): Boolean = press.knowsUp
}
