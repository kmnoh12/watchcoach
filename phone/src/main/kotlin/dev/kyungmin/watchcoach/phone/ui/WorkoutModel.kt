package dev.kyungmin.watchcoach.phone.ui

/** Read-only snapshot of the active workout that the Compose screen renders. */
data class WorkoutUiModel(
    val routineName: String,
    val isPreview: Boolean,
    val paused: Boolean,
    val startedAtMs: Long,
    val totalPausedMs: Long,
    val pausedSinceMs: Long,
    val exerciseIndex: Int,
    val exercises: List<ExerciseUi>,
    val restStartAtMs: Long,
    val restEndAtMs: Long,
    val pausedRestRemainingMs: Long,
    val nextSetText: String?,
    /** The just-completed set whose rest is running (the execution cursor may already point ahead). */
    val restingSet: Pair<Int, Int>? = null,
    /** During a rest: the set that comes after it, highlighted in the table and named in the rest bar. */
    val nextSet: Pair<Int, Int>? = null,
    val nextSetShort: String? = null,
    /** A record the just-finished set broke; the screen shows it briefly. */
    val recordBanner: RecordBannerUi? = null,
    val setClockEndAtMs: Long? = null,
    val pausedSetClockMs: Long? = null,
    val holdElapsedMs: Long? = null,
    val holdReadAtMs: Long = 0,
    /** Length of the rest running now, or of the one after the current set, when that set is in a superset. */
    val supersetRestSeconds: Int? = null,
    /** The rest running now is only the move to the next exercise of the superset, whose page is already open. */
    val supersetMove: Boolean = false,
    /** The timer running now is the countdown before the first set, not a rest. */
    val preparing: Boolean = false,
    /** What a full rest ring stands for once added time went past the planned rest; 0 when it has not. */
    val restTotalMs: Long = 0L,
)

data class ExerciseUi(
    val id: String,
    val name: String,
    val muscles: String,
    val weighted: Boolean,
    val restSeconds: Int,
    val targetReps: Int,
    val performedReps: Int,
    val completedWorkSets: Int,
    val workSetCount: Int,
    val currentSetIndex: Int,
    val sets: List<SetUi>,
    /** Done and planned volume in the displayed unit; 0 target means bodyweight only. */
    val volumeDone: Int,
    val volumeTarget: Int,
    val history: HistoryUi?,
    val hold: Boolean = false,
    /** This exercise shows and takes weights in pounds; storage stays in kilograms. */
    val usePounds: Boolean = false,
    val viewerLoadKg: Double? = null,
    val superset: Boolean = false,
    /** The watch cannot count this exercise, so its sets are recorded by hand. */
    val manual: Boolean = false,
    val cardio: dev.kyungmin.watchcoach.core.CardioSettings? = null,
    /** The attempt at the current set: live cardio values belong to it alone. */
    val attemptId: String = "",
)

/** What last time looked like and what to try next, for one exercise. */
data class HistoryUi(
    val lastLine: String,
    val lastVolume: Int,
    val suggestion: String?,
    val reason: dev.kyungmin.watchcoach.core.CoachReason?,
    val applicable: Boolean,
)

data class SetUi(
    val uid: Int,
    val label: String,
    val weightText: String,
    val reps: Int?,
    val completed: Boolean,
    val warmup: Boolean,
    val grip: String,
    val restSeconds: Int,
    val customRest: Boolean,
    /** Wrist-sensor remark once the watch analysis for this set has arrived. */
    val insight: String? = null,
    /** The same set last time, e.g. "5×25"; shown small under the set number. */
    val previous: String? = null,
    /** One-arm set: the watch arm is done and the other arm is pending, shown as a half-opacity check. */
    val halfDone: Boolean = false,
    val otherSideWorking: Boolean = false,
    val estimated: Boolean = false,
    val hold: Boolean = false,
)

enum class SetField {
    WEIGHT, REPS,
    /** Speed or level, and grade or watts, of a cardio machine. */
    CARDIO_MAIN, CARDIO_SECOND;

    val cardio get() = this == CARDIO_MAIN || this == CARDIO_SECOND
}

interface WorkoutActions {
    fun onBack()
    fun onMenu()
    fun onExerciseInfo(exerciseIndex: Int)
    fun onPageSettled(exerciseIndex: Int)
    fun onEditValue(exerciseIndex: Int, setIndex: Int, field: SetField, value: String)
    fun onCardioChange(exerciseIndex: Int, settings: dev.kyungmin.watchcoach.core.CardioSettings) {}
    /** In-memory value currently visible on an open cardio keypad; never persisted until closed or watch-completed. */
    fun onCardioDraft(exerciseIndex: Int, settings: dev.kyungmin.watchcoach.core.CardioSettings?) {}
    fun onEditStarted() {}
    fun onEditFinished(): Boolean
    fun onToggleSet(exerciseIndex: Int, setIndex: Int)
    fun onFinishWatchSideOnly(exerciseIndex: Int, setIndex: Int) {}
    fun onSetMenu(exerciseIndex: Int, setIndex: Int)
    fun onAddSet(exerciseIndex: Int)
    fun onRemoveSet(exerciseIndex: Int, setIndex: Int)
    fun onUndoRemoveSet()
    fun onSetRest(exerciseIndex: Int, setIndex: Int)
    fun onAllSetsDone(exerciseIndex: Int)
    fun onAdjustSetClock(deltaSeconds: Int) {}
    fun onAdjustRest(deltaSeconds: Int)
    fun onRestPreset(seconds: Int)
    fun onSkipRest()
    fun onTogglePause()
    fun onStop()
    fun onToggleUnit(exerciseIndex: Int)
    fun onApplySuggestion(exerciseIndex: Int)
}
