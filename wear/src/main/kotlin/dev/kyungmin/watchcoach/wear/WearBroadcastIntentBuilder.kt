package dev.kyungmin.watchcoach.wear

import android.content.Intent
import dev.kyungmin.watchcoach.core.CapturePurpose
import dev.kyungmin.watchcoach.core.ExerciseTrackingProfile
import dev.kyungmin.watchcoach.core.ManualSetStatus
import dev.kyungmin.watchcoach.core.StartPoseGateConfig
import dev.kyungmin.watchcoach.core.StartWristOrientationPolicy
import dev.kyungmin.watchcoach.core.TrackingMode
import dev.kyungmin.watchcoach.core.UnilateralProgress
import dev.kyungmin.watchcoach.core.UnilateralStage
import dev.kyungmin.watchcoach.core.WatchWorkoutAction
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec

internal data class WearWorkingPhaseInput(
    val calibrationStageName: String?,
    val trackingMode: TrackingMode,
    val startDirectionSnapshot: String,
    val startDirectionStatus: String,
    val measurementReady: Boolean,
    val measurementArmed: Boolean,
    val exerciseId: String,
)

internal data class WearPhaseInput(
    val captureRecoveryError: String?,
    val resting: Boolean,
    val paused: Boolean,
    val running: Boolean,
    val sessionId: String,
    val manualConflict: Boolean,
    val manualPending: Boolean,
    val unilateralProgress: UnilateralProgress?,
    val workingPhase: String,
)

internal data class WearBroadcastState(
    val paired: Boolean,
    val goesOnAlone: Boolean,
    val running: Boolean,
    val resting: Boolean,
    val paused: Boolean,
    val countingPaused: Boolean,
    val sessionId: String,
    val exerciseId: String,
    val exerciseName: String,
    val setIndex: Int,
    val setId: String,
    val attemptId: String,
    val unilateralProgress: UnilateralProgress?,
    val setEndCued: Boolean,
    val holdExercise: Boolean,
    val holdTargetSeconds: Int,
    val holdElapsedMs: Long,
    val setClockRemaining: Long,
    val setClockTotal: Long,
    val trackingProfile: ExerciseTrackingProfile,
    val sensorLost: Boolean,
    val editStatus: String,
    val targetReps: Int,
    val weightKg: Double?,
    val weightUnit: WeightUnit,
    val previousWeightUnit: WeightUnit,
    val restSeconds: Int,
    val phoneRev: Long,
    val mySeq: Long,
    val restEndAtMs: Long,
    val restMaySleep: Boolean,
    val restTotalMs: Long = 0L,
    val pausedRestRemainingMs: Long,
    val lastSetReps: Int,
    val doneReps: Int,
    val doneWeightKnown: Boolean,
    val doneWeightKg: Double?,
    val reps: Int,
    val announcedReps: Int,
    val repAdjustment: Int,
    val heartRate: Int,
    val captureSampleCount: Int,
    val maxCaptureSamples: Int,
    val phase: String,
    val completedSessionId: String,
    val showCompletion: Boolean,
    val patternShadowCommandId: String,
    val shadowCount: Int,
    val tempoHint: String,
    val tempoSettings: String,
    val tempoMuted: Boolean,
    val shadowLastEventIndex: Int,
    val shadowLastEmissionNs: Long,
    val measurementReady: Boolean,
    val preparationHoldMs: Long,
)

/**
 * Pure runtime state broadcast builder and phase/status label resolver for [WearWorkoutService].
 */
internal object WearBroadcastIntentBuilder {
    private val EDIT_CONTROL_ACTIONS = setOf(
        WatchWorkoutAction.REST_ADJUST,
        WatchWorkoutAction.REST_PAUSE,
        WatchWorkoutAction.REST_RESUME,
        WatchWorkoutAction.EDIT_SET,
    )

    fun resolveWorkingPhase(input: WearWorkingPhaseInput): String = when (input.calibrationStageName) {
        "BASELINE" -> "BASELINE"
        "CONTROLLED_REPS" -> "CONTROLLED_REPS"
        else -> when {
            input.trackingMode == TrackingMode.MANUAL_REQUIRED -> "MANUAL_REQUIRED"
            input.startDirectionSnapshot.isNotEmpty() && !input.measurementReady -> "START_DIRECTION_WAITING"
            input.startDirectionSnapshot.isNotEmpty() && input.startDirectionStatus == "CONFIRMED" -> "WORKING_START_CONFIRMED"
            input.startDirectionSnapshot.isNotEmpty() && input.startDirectionStatus == "BYPASSED" -> "WORKING_START_BYPASSED"
            !input.measurementReady && !input.measurementArmed -> "POSITIONING"
            !input.measurementReady -> "PREPARING"
            StartWristOrientationPolicy.uncheckedStartStatus(input.exerciseId) == "UNCONFIRMED" -> "WORKING_START_UNCHECKED"
            else -> "WORKING"
        }
    }

    fun resolvePhase(input: WearPhaseInput): String = when {
        input.captureRecoveryError != null -> "CAPTURE_RECOVERY_REQUIRED"
        !input.resting && input.manualConflict -> "MANUAL_CONFLICT"
        !input.resting && input.manualPending -> "MANUAL_PENDING"
        input.paused -> "PAUSED"
        input.resting -> "RESTING"
        input.unilateralProgress?.holdsRest == true -> input.unilateralProgress.stage.name
        input.running -> input.workingPhase
        input.sessionId.isNotBlank() -> "READY"
        else -> "IDLE"
    }

    fun resolveManualStatus(
        editStatus: String,
        sessionId: String,
        setId: String,
        attemptId: String,
        workoutControls: WatchWorkoutOutbox,
        manualOutbox: ManualSetOutbox,
    ): String = editStatus.ifEmpty {
        workoutControls.latest()?.takeIf {
            it.command.sessionId == sessionId &&
                it.command.setId == setId &&
                it.command.attemptId == attemptId &&
                it.command.action in EDIT_CONTROL_ACTIONS
        }?.let { it.ack?.status?.name ?: "PENDING" } ?: run {
            manualOutbox.latest(sessionId, setId, attemptId)?.let { it.ack?.status?.name ?: "PENDING" }.orEmpty()
        }
    }

    fun resolveDisplayedReps(
        running: Boolean,
        resting: Boolean,
        paused: Boolean,
        countingPaused: Boolean,
        pausedRestRemainingMs: Long,
        reps: Int,
        announcedReps: Int,
        repAdjustment: Int,
        hasManualEntry: Boolean,
    ): Int {
        val visibleReps = if (running && !resting && !paused && !countingPaused) announcedReps else reps
        // A count sent by hand already holds the phone's correction.
        val typedByHand = !running && repAdjustment != 0 && hasManualEntry
        return if (repAdjustment == 0 || typedByHand || resting || pausedRestRemainingMs > 0L) {
            visibleReps
        } else {
            (visibleReps + repAdjustment).coerceIn(0, 9_999)
        }
    }

    fun buildStateIntent(
        packageName: String,
        state: WearBroadcastState,
        recordState: WatchRecordState,
        calibrationCameraState: CalibrationWatchStateStore,
        workoutControls: WatchWorkoutOutbox,
        manualOutbox: ManualSetOutbox,
    ): Intent = Intent(WearWorkoutService.ACTION_STATE).setPackage(packageName).apply {
        recordState.addExtras(this)
        putExtra("paired", state.paired)
        putExtra("goesOnAlone", state.goesOnAlone)
        putExtra("running", state.running)
        putExtra("resting", state.resting)
        putExtra("paused", state.paused)
        putExtra("countingPaused", state.countingPaused)
        putExtra("session", state.sessionId)
        putExtra("exerciseId", state.exerciseId)
        putExtra("exerciseName", state.exerciseName)
        putExtra("setIndex", state.setIndex)
        putExtra("setId", state.setId)
        putExtra("attemptId", state.attemptId)
        putExtra("unilateralProgress", state.unilateralProgress?.encode().orEmpty())
        putExtra("setEndCued", state.setEndCued)
        putExtra("holdExercise", state.holdExercise)
        putExtra("holdTargetSeconds", state.holdTargetSeconds)
        putExtra("holdElapsedMs", state.holdElapsedMs)
        putExtra("setClockRemaining", state.setClockRemaining)
        putExtra("setClockTotal", state.setClockTotal)
        putExtra("unilateralStage", state.unilateralProgress?.stage?.name.orEmpty())
        putExtra("otherSideTargetReps", state.unilateralProgress?.watchReps ?: -1)
        putExtra(
            "manualRequired",
            state.unilateralProgress?.stage == UnilateralStage.OTHER_SIDE_WORKING ||
                state.trackingProfile.mode == TrackingMode.MANUAL_REQUIRED,
        )
        putExtra("sensorLost", state.sensorLost)
        putExtra(
            "manualStatus",
            resolveManualStatus(
                editStatus = state.editStatus,
                sessionId = state.sessionId,
                setId = state.setId,
                attemptId = state.attemptId,
                workoutControls = workoutControls,
                manualOutbox = manualOutbox,
            ),
        )
        putExtra("targetReps", state.targetReps)
        putExtra("weightKg", state.weightKg ?: Double.NaN)
        putExtra("weightUnit", state.weightUnit.label)
        putExtra("previousWeightUnit", state.previousWeightUnit.label)
        putExtra("restSeconds", state.restSeconds)
        putExtra("restRev", state.phoneRev)
        putExtra("watchRestSeq", state.mySeq)
        putExtra("restEndAtMs", state.restEndAtMs)
        putExtra("restMaySleep", state.restMaySleep)
        putExtra("restTotalMs", state.restTotalMs)
        // A rest paused from the phone keeps the rest screen, frozen at the time that was left.
        putExtra("restPaused", state.paused && state.pausedRestRemainingMs > 0L)
        putExtra("pausedRestRemainingMs", state.pausedRestRemainingMs)
        putExtra("lastSetReps", state.lastSetReps)
        putExtra("doneReps", state.doneReps)
        putExtra("doneWeightKnown", state.doneWeightKnown)
        putExtra("doneWeightKg", state.doneWeightKg ?: Double.NaN)
        val hasManualEntry = manualOutbox.latest(state.sessionId, state.setId, state.attemptId) != null
        putExtra(
            "reps",
            resolveDisplayedReps(
                running = state.running,
                resting = state.resting,
                paused = state.paused,
                countingPaused = state.countingPaused,
                pausedRestRemainingMs = state.pausedRestRemainingMs,
                reps = state.reps,
                announcedReps = state.announcedReps,
                repAdjustment = state.repAdjustment,
                hasManualEntry = hasManualEntry,
            ),
        )
        putExtra("heartRate", state.heartRate)
        putExtra("captureSampleCount", state.captureSampleCount.coerceAtMost(state.maxCaptureSamples))
        putExtra("phase", state.phase)
        putExtra("completedSessionId", state.completedSessionId)
        putExtra("showCompletion", state.showCompletion)
        putExtra("trackingProfileId", state.trackingProfile.id)
        putExtra("personalized", state.trackingProfile.calibrationProfileVersion != null)
        putExtra("patternShadowCommandId", state.patternShadowCommandId)
        putExtra("patternShadowCount", state.shadowCount)
        putExtra("tempoHint", state.tempoHint)
        putExtra(
            "tempoEnabled",
            state.tempoSettings.takeIf { it.isNotEmpty() }?.let {
                WorkoutTempoSettingsCodec.decode(it).enabled && !state.tempoMuted
            } == true,
        )
        putExtra("patternShadowEventIndex", state.shadowLastEventIndex)
        putExtra("patternShadowEmissionNs", state.shadowLastEmissionNs)
        if (!state.measurementReady && (state.running || CapturePurpose.forSession(state.sessionId) != CapturePurpose.WORKOUT)) {
            if (CapturePurpose.forSession(state.sessionId) != CapturePurpose.WORKOUT && state.running) {
                putExtra("phase", "BASELINE")
            }
            putExtra("preparationHoldMs", state.preparationHoldMs)
            putExtra(
                "preparationHoldTargetMs",
                if (state.sessionId.startsWith("calibration-paired-")) StartPoseGateConfig.PAIRED_CALIBRATION_HOLD_MS
                else StartPoseGateConfig.forProfile(state.trackingProfile).stableDurationMs,
            )
        }
        calibrationCameraState.applyTo(this, state.sessionId)
    }

    fun manualStatusFlags(manualOutbox: ManualSetOutbox, sessionId: String, setId: String, attemptId: String): Pair<Boolean, Boolean> {
        val latest = manualOutbox.latest(sessionId, setId, attemptId)
        val conflict = latest?.ack?.status == ManualSetStatus.CONFLICT
        val pending = latest?.let { it.ack == null } == true
        return conflict to pending
    }
}
