package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.CaptureState
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetIdentity
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WireCodec
import dev.kyungmin.watchcoach.core.WirePayloadKeys
import dev.kyungmin.watchcoach.phone.ui.CalibrationButtonUi
import dev.kyungmin.watchcoach.phone.ui.LiveLine
import dev.kyungmin.watchcoach.phone.ui.LivePanelText

/**
 * Handles watch broadcast routing, live telemetry clock-jump filtering, and watch connection status
 * updates for [MainActivity]. [MainActivity] retains its `wearReceiver` field and `handleLivePayload`
 * entry point for test reflection compatibility and delegates directly to this handler.
 */
internal class MainWearEventHandler(
    private val activity: ComponentActivity,
    private val host: Host,
) {
    internal interface Host {
        val wearLiveStatus: LiveLine?
        val activeLiveStatus: LiveLine?
        val restHeartStatus: TextView?
        val activeWorkout: MainActivity.ActiveWorkout?
        val lastWorkoutResult: MainActivity.WorkoutResultUi?
        val isOnActiveScreen: Boolean
        val calibrationSessionId: String?
        val activeCalibrationExerciseId: String?
        val calibrationButtonEnabled: Boolean
        val visibleWorkoutResultSessionId: String?

        fun onRecordsRecovered()
        fun invalidateHistoryCache()
        fun refreshActiveSession()
        fun persistActiveWorkout(workout: MainActivity.ActiveWorkout)
        fun persistLastWorkoutResult(result: MainActivity.WorkoutResultUi)
        fun resyncActiveWorkoutToWatch(workout: MainActivity.ActiveWorkout)
        fun onWatchUiReady()
        fun workoutSnapshot(workout: MainActivity.ActiveWorkout): dev.kyungmin.watchcoach.core.WorkoutSnapshot
        fun nextWorkoutTarget(workout: MainActivity.ActiveWorkout): PlannedSetSnapshot?
        fun onPreparationConnectionChanged(status: String)
        fun updateCalibrationButton(override: CalibrationButtonUi)
        fun cancelCalibrationSaveTimeout()
        fun onCalibrationFinished()
        fun onCalibrationCaptureError()
        fun refreshVisibleWorkoutResult()
    }

    private val mutedColor = Color.rgb(143, 139, 130)
    private val amberColor = Color.rgb(99, 214, 222)
    private val greenColor = Color.rgb(99, 214, 222)

    private var lastWearLiveSessionId = ""
    private var lastWearLive: LivePanelText? = null
    private var telemetrySessionId = ""
    private var telemetrySequence = 0L

    fun buildIntentFilter(): IntentFilter = IntentFilter().apply {
        addAction(PhoneWearListenerService.ACTION_PAIR)
        addAction(PhoneWearListenerService.ACTION_COMMAND_REJECTED)
        addAction(PhoneWorkoutService.ACTION_SESSION_CHANGED)
        addAction(PhoneWearListenerService.ACTION_WATCH_UI_READY)
        addAction(PhoneWearListenerService.ACTION_STATE)
        addAction(PhoneWearListenerService.ACTION_LIVE)
        addAction(PhoneWearListenerService.ACTION_COMPLETE)
        addAction(PhoneWearListenerService.ACTION_CAPTURE_MANIFEST)
        addAction(PhoneWearListenerService.ACTION_CAPTURE_STATE)
        addAction(PhoneWearListenerService.ACTION_CALIBRATION_RAW_SAVED)
        addAction(PhoneWearListenerService.ACTION_CALIBRATION_RESULT)
        addAction(PhoneWearListenerService.ACTION_CAPTURE)
        addAction(PhoneWearListenerService.ACTION_CAPTURE_ERROR)
    }

    fun buildLivePanel(sessionId: String): Pair<LiveLine, LiveLine> {
        val cached = lastWearLive.takeIf { lastWearLiveSessionId == sessionId }
        val tag = if (cached != null) WATCH_PANEL_TELEMETRY else WATCH_PANEL_CONNECTION
        val title = LiveLine(activity.getString(R.string.workout_watch8_checking), tag)
        cached?.let(title::show)
        val telemetry = LiveLine(cached?.detail ?: activity.getString(R.string.workout_watch_waiting), tag)
        if (cached == null) telemetry.setTextColor(mutedColor)
        return title to telemetry
    }

    fun onReceive(intent: Intent) {
        try {
            val payload = intent.getStringExtra("payload").orEmpty()
            when (intent.action) {
                PhoneWorkoutService.ACTION_SESSION_CHANGED -> {
                    if (intent.getBooleanExtra("recordsRecovered", false)) {
                        host.onRecordsRecovered()
                    }
                    host.refreshActiveSession()
                }
                PhoneWearListenerService.ACTION_COMMAND_REJECTED -> {
                    val reason = intent.getStringExtra("reason")
                    Log.w(EVENT_TAG, "watch command rejected: $reason")
                    // Diagnostics must not replace the live count/heart rate over the viewer.
                    val message = if (reason == "CLOSED_SESSION") {
                        activity.getString(R.string.workout_closed_session)
                    } else {
                        activity.getString(R.string.workout_check_watch)
                    }
                    Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
                }
                PhoneWearListenerService.ACTION_PAIR -> {
                    updateConnectionStatus()
                    host.wearLiveStatus?.apply {
                        if (tag != WATCH_PANEL_TELEMETRY) {
                            text = activity.getString(R.string.workout_watch8_connected)
                            setTextColor(greenColor)
                        }
                    }
                }
                PhoneWearListenerService.ACTION_WATCH_UI_READY -> {
                    host.onWatchUiReady()
                    updateConnectionStatus()
                    host.wearLiveStatus?.apply {
                        if (tag != WATCH_PANEL_TELEMETRY) {
                            text = activity.getString(R.string.workout_watch8_ready)
                            setTextColor(greenColor)
                        }
                    }
                    // The set checked off to start the workout is over by now, so send where the workout stands.
                    host.activeWorkout?.let(host::resyncActiveWorkoutToWatch)
                }
                PhoneWearListenerService.ACTION_LIVE -> {
                    val fields = WearSync.parse(payload)
                    if (fields.getOrNull(1) == host.calibrationSessionId) {
                        val phase = fields.getOrNull(9).orEmpty()
                        val reps = fields.getOrNull(5)?.toIntOrNull() ?: 0
                        ActiveWorkoutUiPresenter.formatCalibrationLivePhase(phase, reps)?.let { liveText ->
                            host.updateCalibrationButton(CalibrationButtonUi(liveText, host.calibrationButtonEnabled))
                        }
                    } else {
                        handleLivePayload(payload)
                    }
                }
                PhoneWearListenerService.ACTION_STATE -> {
                    val fields = WearSync.parse(payload)
                    if (
                        fields.size >= 7 &&
                        !host.isOnActiveScreen &&
                        host.wearLiveStatus?.tag != WATCH_PANEL_TELEMETRY
                    ) {
                        host.wearLiveStatus?.text = ActiveWorkoutUiPresenter.formatWatchStateText(activity, fields)
                        host.wearLiveStatus?.setTextColor(greenColor)
                    }
                }
                PhoneWearListenerService.ACTION_COMPLETE -> {
                    val fields = WearSync.parse(payload)
                    val phase = fields.getOrNull(6).orEmpty()
                    host.wearLiveStatus?.takeIf { it.tag != WATCH_PANEL_TELEMETRY }?.apply {
                        text = if (phase == "COMPLETE") {
                            activity.getString(R.string.workout_watch8_finished_data)
                        } else {
                            activity.getString(R.string.workout_watch8_finished)
                        }
                        setTextColor(greenColor)
                    }
                }
                PhoneWearListenerService.ACTION_CAPTURE_MANIFEST -> {
                    runCatching { WireCodec.decode(payload) }.getOrNull()?.let { manifest ->
                        val captureId = manifest.payload[WirePayloadKeys.CAPTURE_ID].orEmpty()
                        host.activeWorkout?.takeIf { it.sessionId == manifest.sessionId }?.let { workout ->
                            if (captureId.isNotBlank()) workout.captureStates[captureId] = CaptureState.PENDING_UPLOAD
                            host.persistActiveWorkout(workout)
                        }
                    }
                }
                PhoneWearListenerService.ACTION_CAPTURE_STATE -> {
                    val captureId = intent.getStringExtra("captureId").orEmpty()
                    val sessionId = intent.getStringExtra("sessionId").orEmpty()
                    val state = intent.getStringExtra("captureState")
                        ?.let { name -> CaptureState.entries.firstOrNull { it.name == name } }
                        ?: return
                    host.activeWorkout?.takeIf { it.sessionId == sessionId }?.let { workout ->
                        if (captureId.isNotBlank()) workout.captureStates[captureId] = state
                        host.persistActiveWorkout(workout)
                    }
                    if (state == CaptureState.ANALYZING) {
                        host.activeLiveStatus
                            ?.takeIf { it.tag != WATCH_PANEL_TELEMETRY }
                            ?.text = lab("센서 원본 저장 완료 · 분석 중", "Raw sensor data saved · analyzing")
                    }
                }
                PhoneWearListenerService.ACTION_CALIBRATION_RAW_SAVED -> {
                    if (intent.getStringExtra("sessionId").orEmpty() == host.calibrationSessionId) {
                        host.updateCalibrationButton(
                            CalibrationButtonUi(lab("원본 저장 완료 · 보정 설정 만드는 중…", "Raw data saved · building calibration…"), false),
                        )
                    }
                }
                PhoneWearListenerService.ACTION_CALIBRATION_RESULT -> {
                    val sessionId = intent.getStringExtra("sessionId").orEmpty()
                    if (sessionId != host.calibrationSessionId) return
                    host.cancelCalibrationSaveTimeout()
                    val succeeded = intent.getBooleanExtra("succeeded", false)
                    val validReps = intent.getIntExtra("validReps", 0)
                    if (succeeded) {
                        Toast.makeText(
                            activity,
                            lab("보정 설정 저장 완료 · 감지 ${validReps}회", "Calibration saved · ${validReps} detected"),
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        Toast.makeText(
                            activity,
                            lab("유효 반복 ${validReps}회로 프로필 미생성 · 다시 보정해 주세요", "No profile from ${validReps} valid reps · calibrate again"),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    host.onCalibrationFinished()
                }
                PhoneWearListenerService.ACTION_CAPTURE -> {
                    host.invalidateHistoryCache()
                    host.refreshActiveSession()
                    val captureId = intent.getStringExtra("captureId").orEmpty()
                    val sessionId = intent.getStringExtra("sessionId").orEmpty()
                    val exerciseName = intent.getStringExtra("exerciseName").orEmpty().ifBlank { lab("운동", "Exercise") }
                    if (host.calibrationSessionId == sessionId) {
                        val calibratedName = WorkoutData.catalog
                            .firstOrNull { it.id == host.activeCalibrationExerciseId }
                            ?.name ?: exerciseName
                        Toast.makeText(
                            activity,
                            lab("$calibratedName 보정 기록 저장 완료", "Calibration record for $calibratedName saved"),
                            Toast.LENGTH_LONG,
                        ).show()
                        host.onCalibrationFinished()
                        return
                    }
                    val analysis = SetAnalysisStore(activity).loadForSession(sessionId).values
                        .firstOrNull { it.captureId == captureId } ?: return
                    host.activeWorkout?.takeIf { it.sessionId == sessionId }?.let { workout ->
                        workout.analyses[analysis.key] = analysis
                        if (
                            captureId.isNotBlank() &&
                            workout.captureStates[captureId] != CaptureState.ACKED
                        ) {
                            workout.captureStates[captureId] = CaptureState.RECEIVED
                        }
                        host.persistActiveWorkout(workout)
                    }
                    host.lastWorkoutResult?.takeIf { it.sessionId == sessionId }?.let { result ->
                        result.analyses[analysis.key] = analysis
                        host.persistLastWorkoutResult(result)
                    }
                    host.wearLiveStatus?.takeIf { it.tag != WATCH_PANEL_TELEMETRY }?.apply {
                        text = activity.getString(
                            R.string.workout_set_analysis_done,
                            (analysis.confirmedReps ?: analysis.watchReps)?.let { activity.countText(R.plurals.count_reps, it) }
                                ?: activity.getString(R.string.workout_reps_unmeasured),
                        )
                        setTextColor(greenColor)
                    }
                    if (host.visibleWorkoutResultSessionId == sessionId) host.refreshVisibleWorkoutResult()
                }
                PhoneWearListenerService.ACTION_CAPTURE_ERROR -> {
                    val captureId = intent.getStringExtra("captureId").orEmpty()
                    val stage = intent.getStringExtra("stage").orEmpty()
                    if (intent.getStringExtra("sessionId").orEmpty() == host.calibrationSessionId) {
                        host.onCalibrationCaptureError()
                    }
                    host.activeWorkout?.let { workout ->
                        if (captureId.isNotBlank()) workout.captureStates[captureId] = CaptureState.ANALYSIS_FAILED
                        host.persistActiveWorkout(workout)
                    }
                    host.wearLiveStatus?.takeIf { it.tag != WATCH_PANEL_TELEMETRY }?.apply {
                        text = if (stage == "analysis") {
                            lab("센서 원본 저장 완료 · 분석만 실패", "Raw sensor data saved · analysis failed")
                        } else {
                            lab("센서 원본 검증 실패 · 재전송 대기", "Raw data check failed · waiting to resend")
                        }
                        setTextColor(amberColor)
                    }
                }
            }
        } catch (error: Throwable) {
            Log.e(EVENT_TAG, "wear UI event failed action=${intent.action}", error)
            activity.getSharedPreferences("wear-sync", Context.MODE_PRIVATE).edit()
                .putString("lastUiError", "${intent.action}:${error.message}")
                .putLong("lastUiErrorAt", System.currentTimeMillis())
                .apply()
            if (!activity.isFinishing && !activity.isDestroyed) {
                Toast.makeText(activity, activity.getString(R.string.workout_watch_data_display_error), Toast.LENGTH_LONG).show()
            }
        }
    }

    fun handleLivePayload(payload: String) {
        val fields = WearSync.parse(payload)
        if (fields.size < 12 || fields[0] != "2") return
        val sessionId = fields[1]
        val setIndex = fields[4].toIntOrNull() ?: return
        val reps = fields[5].toIntOrNull() ?: 0
        val targetReps = fields[6].toIntOrNull() ?: 0
        val heartRate = fields[8].toIntOrNull() ?: 0
        val phase = fields[9]
        val sequence = fields[11].toLongOrNull() ?: 0L
        val workout = host.activeWorkout ?: return
        if (workout.sessionId != sessionId) return
        val observed = SetIdentity.resolve(
            host.workoutSnapshot(workout),
            fields[2],
            setIndex,
            fields.getOrNull(17).orEmpty(),
            fields.getOrNull(18).orEmpty(),
        ) ?: return
        // The watch's telemetry clock must never be compared with a phone-side completion timestamp.
        if (sessionId != telemetrySessionId) {
            telemetrySessionId = sessionId
            telemetrySequence = 0L
        }
        if (phase != "SET_COMPLETE") {
            val target = host.nextWorkoutTarget(workout) ?: return
            if (fields[2] != target.exerciseId || observed.setId != target.setId || observed.attemptId != target.attemptId) return
            // The order key is the watch's wall clock. A small step back is a late message; a big one is the
            // watch clock being set back, and waiting for it to catch up would freeze the live count.
            if (sequence > 0L && sequence < telemetrySequence && telemetrySequence - sequence < TELEMETRY_CLOCK_JUMP_MS) return
            telemetrySequence = sequence
        }

        val live = LivePanelText.of(activity, phase, reps, targetReps, heartRate)
            .copy(set = observed.exerciseIndex to observed.setIndex)
            .let { if (phase == "RESTING" && workout.lastCompletedSetKey == null) it.copy(title = activity.getString(R.string.rest_start_prep)) else it }
        lastWearLiveSessionId = sessionId
        lastWearLive = live
        host.activeLiveStatus?.apply {
            text = live.detail
            tag = WATCH_PANEL_TELEMETRY
            setTextColor(greenColor)
        }
        host.restHeartStatus?.text = if (heartRate in 20..240) {
            activity.getString(R.string.workout_hr_value, heartRate)
        } else {
            activity.getString(R.string.workout_hr_waiting)
        }
        host.wearLiveStatus?.apply {
            show(live)
            tag = WATCH_PANEL_TELEMETRY
            setTextColor(greenColor)
        }

        // Completion and rest progression are committed by the background service.
        // This screen only reads the durable result, including when the notification arrived first.
        if (phase == "SET_COMPLETE") host.refreshActiveSession()
    }

    fun updateConnectionStatus() {
        Wearable.getNodeClient(activity).connectedNodes
            .addOnSuccessListener { nodes ->
                host.onPreparationConnectionChanged(
                    if (nodes.isNotEmpty()) {
                        activity.getString(R.string.workout_watch_connected)
                    } else {
                        activity.getString(R.string.workout_watch_disconnected_auto)
                    },
                )
                host.wearLiveStatus?.takeIf { it.tag == WATCH_PANEL_CONNECTION }?.apply {
                    text = if (nodes.isNotEmpty()) {
                        activity.getString(R.string.workout_watch8_ready)
                    } else {
                        activity.getString(R.string.workout_watch8_disconnected)
                    }
                    setTextColor(if (nodes.isNotEmpty()) greenColor else mutedColor)
                }
            }
            .addOnFailureListener {
                host.onPreparationConnectionChanged(activity.getString(R.string.workout_watch_check_failed))
                host.wearLiveStatus?.takeIf { it.tag == WATCH_PANEL_CONNECTION }?.apply {
                    text = activity.getString(R.string.workout_watch8_disconnected)
                    setTextColor(mutedColor)
                }
            }
    }

    companion object {
        private const val EVENT_TAG = "WatchCoachEvent"
        private const val TELEMETRY_CLOCK_JUMP_MS = 60_000L
        const val WATCH_PANEL_CONNECTION = "watch-panel-connection"
        const val WATCH_PANEL_TELEMETRY = "watch-panel-telemetry"
    }
}
