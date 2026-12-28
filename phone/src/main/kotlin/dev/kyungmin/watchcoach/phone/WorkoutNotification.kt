package dev.kyungmin.watchcoach.phone

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.kyungmin.watchcoach.core.ExerciseKind
import dev.kyungmin.watchcoach.core.HoldExercise
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetClock
import dev.kyungmin.watchcoach.core.SetIdentity
import dev.kyungmin.watchcoach.core.StartCountdown
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSessionReducer
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import kotlin.math.roundToInt

internal const val WORKOUT_AQUA = 0xFF63D6DE.toInt()
private const val SET_PROGRESS = 100

internal enum class WorkoutNotificationAction(private val labelRes: Int) {
    REST_LESS(R.string.notif_action_rest_less),
    REST_MORE(R.string.notif_action_rest_more),
    START(R.string.notif_action_start_now),
    REP_LESS(R.string.notif_action_rep_less),
    REP_MORE(R.string.notif_action_rep_more),
    PAUSE(R.string.notif_action_pause),
    RESUME(R.string.notif_action_resume);

    fun label(context: Context): String = AppLanguage.wrap(context).getString(labelRes)
}

internal data class WorkoutNotificationContent(
    val title: String,
    val text: String,
    val deadline: Long?,
    val segments: List<Int>,
    val progress: Int,
    val actions: List<WorkoutNotificationAction>,
    val key: String,
)

internal data class WorkoutControlState(
    val workout: WorkoutSnapshot,
    val current: PlannedSetSnapshot?,
    val previous: PlannedSetSnapshot?,
    val pounds: Set<String>,
    val liveCount: Int?,
) {
    val resting = workout.phase == WorkoutPhase.RESTING || workout.pausedRestRemainingMs > 0
    val exercise = if (resting) previous ?: current else current
    val key = listOf(workout.sessionId, workout.phase, resting, previous?.takeIf { resting }?.setId,
        previous?.takeIf { resting }?.attemptId, current?.exerciseId, current?.setId, current?.attemptId,
        current?.workingStartedAtMs).joinToString("|")

    /** The finished set of a rest can have been deleted; only the time before the first set is preparation. */
    private fun breakLabel(ctx: Context) = ctx.getString(
        if (StartCountdown.isRunning(workout)) R.string.notif_break_prep else R.string.notif_break_rest,
    )

    private fun unit(set: PlannedSetSnapshot) = if (set.exerciseId in pounds) WeightUnit.LB else WeightUnit.KG

    private fun weight(ctx: Context, set: PlannedSetSnapshot): String? = set.weightKg?.let {
        LocaleFormat.localizeDecimalString(unit(set).text(it), LocaleFormat.activeLocale(ctx)) + unit(set).label
    }

    private fun countText(ctx: Context, set: PlannedSetSnapshot, completed: Boolean): String =
        if (set.cardioSettings != null) set.cardioSettings!!.metrics(ctx, true).joinToString(" · ") { it.second }
            .ifEmpty { if (completed) cardioTime((set.durationSeconds ?: 0) * 1000L) else "" }
        else if (set.exerciseKind == ExerciseKind.HOLD) {
            HoldExercise.time(if (completed) set.durationSeconds ?: 0 else set.targetDurationSeconds ?: 30)
        } else if (completed) set.performedReps?.let { ctx.countText(R.plurals.count_reps, it) } ?: ctx.getString(R.string.notif_reps_unentered)
        else ctx.countText(R.plurals.count_reps, set.targetReps)

    private fun nextDescription(ctx: Context, set: PlannedSetSnapshot): String {
        val target = if (SetClock.isHold(set)) countText(ctx, set, false) else set.targetReps.toString()
        return listOfNotNull(weight(ctx, set), target).joinToString(" × ")
    }

    fun notification(context: Context): WorkoutNotificationContent? {
        val ctx = AppLanguage.wrap(context)
        val set = exercise ?: return null
        val sets = workout.plannedSets.filter { it.exerciseIndex == set.exerciseIndex }
        val name = DisplayLabels.exerciseName(ctx, set.exerciseId, set.exerciseName.ifBlank { set.exerciseId })
        val number = ctx.getString(R.string.notif_set_fraction, set.setIndex + 1, sets.size)
        val count = liveCount ?: 0
        val fraction = if (resting || set.targetReps == 0 || SetClock.isHold(set)) 0
            else (count.toDouble() / set.targetReps * SET_PROGRESS).roundToInt().coerceIn(0, SET_PROGRESS)
        val progress = sets.count { it.completed } * SET_PROGRESS + fraction
        val countdown = workout.restEndAtMs.takeIf { resting && !workout.paused && it > 0 }
        // Paused before the first rep: still getting ready, not "0/10".
        val repChip = if (workout.paused && !resting && count == 0 && !SetClock.isHold(set)) ctx.getString(R.string.notif_break_prep)
        else if (SetClock.isHold(set)) countText(ctx, set, false) else ctx.countText(R.plurals.notif_title_set_reps, set.targetReps, count, set.targetReps)
        val setTitle = if (set.cardioSettings != null) listOf(name, repChip).filter { it.isNotEmpty() }.joinToString(" · ") else ctx.getString(R.string.notif_title_set, name, number, repChip)
        val breakText = breakLabel(ctx)
        val restTitle = previous?.let { ctx.getString(R.string.notif_title_rest_done, name, number, countText(ctx, it, true)) }
            ?: ctx.getString(R.string.notif_title_rest_break, name, number, breakText)
        val restText = current?.let {
            val nextExercise = if (it.exerciseIndex == set.exerciseIndex) "" else DisplayLabels.exerciseName(ctx, it.exerciseId, it.exerciseName.ifBlank { it.exerciseId }) + " "
            ctx.getString(R.string.notif_next_set, nextExercise, it.setIndex + 1, nextDescription(ctx, it)).trimEnd()
        } ?: ctx.getString(R.string.notif_rest_end_finishes)
        val workText = when {
            workout.paused -> ctx.getString(R.string.notif_state_paused)
            SetClock.isHold(set) -> ctx.getString(R.string.notif_state_hold)
            SetClock.isManual(set) || set.unilateral?.holdsRest == true -> ctx.getString(R.string.notif_state_manual)
            else -> ctx.getString(R.string.notif_state_watch_counting)
        }
        val text = if (resting) {
            if (workout.paused) ctx.getString(R.string.notif_paused_rest_line, breakText, restText) else restText
        } else listOfNotNull(weight(ctx, set), workText).joinToString(" · ")
        val actions = when {
            // No finished set whose count could be changed.
            set.cardioSettings != null && !resting -> listOf(if (workout.paused) WorkoutNotificationAction.RESUME else WorkoutNotificationAction.PAUSE)
            workout.paused && resting && previous == null -> listOf(WorkoutNotificationAction.RESUME)
            workout.paused -> listOf(WorkoutNotificationAction.RESUME, WorkoutNotificationAction.REP_MORE, WorkoutNotificationAction.REP_LESS)
            resting -> listOf(WorkoutNotificationAction.REST_LESS, WorkoutNotificationAction.REST_MORE, WorkoutNotificationAction.START)
            else -> listOf(WorkoutNotificationAction.REP_LESS, WorkoutNotificationAction.REP_MORE, WorkoutNotificationAction.PAUSE)
        }
        return WorkoutNotificationContent(
            if (resting) restTitle else setTitle, text,
            countdown, List(sets.size) { SET_PROGRESS }, progress, actions, key,
        )
    }

    companion object {
        fun from(workout: WorkoutSnapshot, pounds: Set<String>, liveCount: Int?): WorkoutControlState =
            WorkoutControlState(workout, WorkoutSessionReducer.nextPendingSet(workout), workout.plannedSets.firstOrNull {
                it.completed && SetIdentity.completionKey(workout.sessionId, it) == workout.lastCompletedSetKey
            }, pounds, liveCount)
    }
}

internal fun NotificationCompat.Builder.applyWorkoutContent(context: Context, data: WorkoutNotificationContent) = apply {
    setContentTitle(data.title)
    setContentText(data.text)
    setColor(WORKOUT_AQUA)
    setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
    val style = NotificationCompat.ProgressStyle()
        .setProgressSegments(data.segments.map { NotificationCompat.ProgressStyle.Segment(it).setColor(WORKOUT_AQUA) })
        .setProgress(data.progress)
    setProgress(data.segments.sum(), data.progress, false) // Progress bar on versions without segments.
    setStyle(style)
    data.deadline?.let {
        setWhen(it)
        setShowWhen(true)
        setUsesChronometer(true)
        setChronometerCountDown(true)
    }
    data.actions.forEach { action ->
        val intent = Intent(context, WorkoutNotificationReceiver::class.java)
            .setAction(action.name).setIdentifier(data.key)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        addAction(0, action.label(context), pending)
    }
}
