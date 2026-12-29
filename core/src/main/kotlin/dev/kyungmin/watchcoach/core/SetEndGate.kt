package dev.kyungmin.watchcoach.core

/** User-requested inactivity policy, not a validated exercise classifier. Times are monotonic. */
class SetEndGate(private val silenceNs: Long = 3_000_000_000L) {
    private var lastRepNs: Long? = null
    private var closed = false
    /** A rep was counted, so quiet can end the set. */
    val armed: Boolean get() = lastRepNs != null
    fun reset() { lastRepNs = null; closed = false }
    /** Counting resumes after a held interruption: the last rep still stands, but its quiet wait starts over at [nowNs]. */
    fun resumeAt(nowNs: Long) { lastRepNs = nowNs; closed = false }
    fun rep(nowNs: Long): Boolean {
        if (closed) return false
        lastRepNs = nowNs
        return true
    }
    /**
     * A qualified departure begun before the deadline gets one bounded chance to return.
     * [lastMotionNs] is the latest sample that still looked like working motion even when the
     * detector rejected the repetition. A slow grind that the counter misses therefore keeps
     * the set open; complete stillness still ends it after the same wait.
     */
    fun shouldEnd(nowNs: Long, candidateStartNs: Long?, maximumRepNs: Long,
        minimumWaitNs: Long = silenceNs, lastMotionNs: Long? = null): Boolean {
        if (closed) return true
        val last = lastRepNs ?: return false
        val anchor = maxOf(last, lastMotionNs ?: 0L)
        val deadline = anchor + minimumWaitNs
        if (nowNs < deadline) return false
        // Working motion advances the silence deadline and can belong to this very candidate.
        // Use the last committed rep to distinguish a new departure from a stale candidate.
        if (minimumWaitNs > 0L && candidateStartNs != null && candidateStartNs > last && candidateStartNs < deadline &&
            nowNs - candidateStartNs < maximumRepNs) return false
        closed = true
        return true
    }

    companion object {
        /** Before the target is reached a pause is usually a hard set catching its breath, so the set stays open this long. */
        const val PAUSE_BEFORE_TARGET_NS = 7_000_000_000L
        /** Allow an eight-second hold and time for the returning motion to register. */
        private const val LONG_MID_SET_PAUSE_NS = 9_000_000_000L

        /** Lateral raises are often broken up: the lifter sets the weight down, regrips and goes on. */
        const val LATERAL_PAUSE_BEFORE_TARGET_NS = 10_000_000_000L

        private val LATERAL_RAISES = setOf("dumbbell_lateral_raise", "single_arm_dumbbell_lateral_raise",
            "one_arm_cable_lateral", "machine_lateral_raise", "single_arm_machine_lateral_raise")

        fun pauseBeforeTargetNs(exerciseId: String?): Long =
            if (exerciseId in LATERAL_RAISES) LATERAL_PAUSE_BEFORE_TARGET_NS else PAUSE_BEFORE_TARGET_NS

        /** Landing exactly on the planned reps: the lifter is done, so a short stillness closes the set. */
        const val TARGET_HIT_WAIT_NS = 1_000_000_000L

        /**
         * How long without a rep ends the set: the longer mid-set pause until [targetReps] is reached,
         * a short one on exactly the target, and [baseWaitNs] once the lifter keeps going past it.
         */
        fun waitNs(reps: Int, targetReps: Int, baseWaitNs: Long, exerciseId: String? = null,
            allowLongMidSetPause: Boolean = false): Long = when {
            targetReps <= 0 -> baseWaitNs
            reps < targetReps -> maxOf(baseWaitNs, pauseBeforeTargetNs(exerciseId),
                if (allowLongMidSetPause) LONG_MID_SET_PAUSE_NS else 0L)
            reps == targetReps -> TARGET_HIT_WAIT_NS
            else -> baseWaitNs
        }
    }
}
