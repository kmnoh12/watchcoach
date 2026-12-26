package dev.kyungmin.watchcoach.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import dev.kyungmin.watchcoach.core.CameraBodyweightConfig
import dev.kyungmin.watchcoach.core.CameraBodyweightMode
import dev.kyungmin.watchcoach.core.CameraBodyweightNotice
import dev.kyungmin.watchcoach.core.CameraBodyweightPhase
import dev.kyungmin.watchcoach.core.CameraBodyweightRepCounter
import dev.kyungmin.watchcoach.core.CameraBodyweightSnapshot
import dev.kyungmin.watchcoach.core.CameraBodyweightVariant
import dev.kyungmin.watchcoach.core.CameraLandmark
import dev.kyungmin.watchcoach.core.CameraSetEndReason
import dev.kyungmin.watchcoach.core.ManualSetAck
import dev.kyungmin.watchcoach.core.ManualSetCommand
import dev.kyungmin.watchcoach.core.ManualSetOperation
import dev.kyungmin.watchcoach.core.ManualSetStatus
import dev.kyungmin.watchcoach.core.RepEvent
import dev.kyungmin.watchcoach.core.SetEndGate
import dev.kyungmin.watchcoach.core.SetRepSource
import java.util.UUID

/** How a watch-free phone-camera bodyweight set ended. */
enum class CameraBodyweightEndMode {
    AUTO_POSTURE_EXIT,
    AUTO_OUT_OF_FRAME,
    AUTO_INACTIVITY,
    MANUAL_COMPLETE,
}

/** Input contract passed to [CameraBodyweightActivity]. */
data class CameraBodyweightLaunchRequest(
    val exerciseId: String,
    val exerciseName: String,
    val targetReps: Int = 0,
    val sessionId: String? = null,
    val exerciseIndex: Int = -1,
    val setIndex: Int = -1,
    val setId: String? = null,
    val attemptId: String? = null,
    val preferFrontCamera: Boolean = true,
) {
    fun writeToIntent(intent: Intent): Intent = intent
        .putExtra(CameraBodyweightContract.EXTRA_EXERCISE_ID, exerciseId)
        .putExtra(CameraBodyweightContract.EXTRA_EXERCISE_NAME, exerciseName)
        .putExtra(CameraBodyweightContract.EXTRA_TARGET_REPS, targetReps.coerceAtLeast(0))
        .putExtra(CameraBodyweightContract.EXTRA_EXERCISE_INDEX, exerciseIndex)
        .putExtra(CameraBodyweightContract.EXTRA_SET_INDEX, setIndex)
        .putExtra(CameraBodyweightContract.EXTRA_PREFER_FRONT_CAMERA, preferFrontCamera)
        .apply {
            sessionId?.let { putExtra(CameraBodyweightContract.EXTRA_SESSION_ID, it) }
            setId?.let { putExtra(CameraBodyweightContract.EXTRA_SET_ID, it) }
            attemptId?.let { putExtra(CameraBodyweightContract.EXTRA_ATTEMPT_ID, it) }
        }

    companion object {
        fun fromIntent(intent: Intent?): CameraBodyweightLaunchRequest = CameraBodyweightLaunchRequest(
            exerciseId = intent?.getStringExtra(CameraBodyweightContract.EXTRA_EXERCISE_ID).orEmpty(),
            exerciseName = intent?.getStringExtra(CameraBodyweightContract.EXTRA_EXERCISE_NAME).orEmpty(),
            targetReps = intent?.getIntExtra(CameraBodyweightContract.EXTRA_TARGET_REPS, 0)?.coerceAtLeast(0) ?: 0,
            sessionId = intent?.getStringExtra(CameraBodyweightContract.EXTRA_SESSION_ID),
            exerciseIndex = intent?.getIntExtra(CameraBodyweightContract.EXTRA_EXERCISE_INDEX, -1) ?: -1,
            setIndex = intent?.getIntExtra(CameraBodyweightContract.EXTRA_SET_INDEX, -1) ?: -1,
            setId = intent?.getStringExtra(CameraBodyweightContract.EXTRA_SET_ID),
            attemptId = intent?.getStringExtra(CameraBodyweightContract.EXTRA_ATTEMPT_ID),
            preferFrontCamera = intent?.getBooleanExtra(CameraBodyweightContract.EXTRA_PREFER_FRONT_CAMERA, true) ?: true,
        )
    }
}

/** Output contract returned by [CameraBodyweightActivity] on auto-end or manual completion. */
data class CameraBodyweightResult(
    val exerciseId: String,
    val reps: Int,
    val endMode: CameraBodyweightEndMode,
    val sessionId: String? = null,
    val exerciseIndex: Int = -1,
    val setIndex: Int = -1,
    val setId: String? = null,
    val attemptId: String? = null,
    val repSource: SetRepSource = SetRepSource.PHONE_ANALYSIS,
) {
    fun toIntent(): Intent = Intent()
        .putExtra(CameraBodyweightContract.EXTRA_EXERCISE_ID, exerciseId)
        .putExtra(CameraBodyweightContract.EXTRA_RESULT_REPS, reps.coerceAtLeast(0))
        .putExtra(CameraBodyweightContract.EXTRA_RESULT_END_MODE, endMode.name)
        .putExtra(CameraBodyweightContract.EXTRA_EXERCISE_INDEX, exerciseIndex)
        .putExtra(CameraBodyweightContract.EXTRA_SET_INDEX, setIndex)
        .putExtra(CameraBodyweightContract.EXTRA_RESULT_REP_SOURCE, repSource.name)
        .apply {
            sessionId?.let { putExtra(CameraBodyweightContract.EXTRA_SESSION_ID, it) }
            setId?.let { putExtra(CameraBodyweightContract.EXTRA_SET_ID, it) }
            attemptId?.let { putExtra(CameraBodyweightContract.EXTRA_ATTEMPT_ID, it) }
        }

    companion object {
        fun fromIntent(intent: Intent?): CameraBodyweightResult? {
            if (intent == null) return null
            val exerciseId = intent.getStringExtra(CameraBodyweightContract.EXTRA_EXERCISE_ID)?.takeIf { it.isNotBlank() } ?: return null
            val reps = intent.getIntExtra(CameraBodyweightContract.EXTRA_RESULT_REPS, -1)
            if (reps < 0) return null
            val endMode = intent.getStringExtra(CameraBodyweightContract.EXTRA_RESULT_END_MODE)
                ?.let { raw -> CameraBodyweightEndMode.entries.firstOrNull { it.name == raw } }
                ?: CameraBodyweightEndMode.MANUAL_COMPLETE
            val repSource = intent.getStringExtra(CameraBodyweightContract.EXTRA_RESULT_REP_SOURCE)
                ?.let { raw -> SetRepSource.entries.firstOrNull { it.name == raw } }
                ?: SetRepSource.PHONE_ANALYSIS
            return CameraBodyweightResult(
                exerciseId = exerciseId,
                reps = reps,
                endMode = endMode,
                sessionId = intent.getStringExtra(CameraBodyweightContract.EXTRA_SESSION_ID),
                exerciseIndex = intent.getIntExtra(CameraBodyweightContract.EXTRA_EXERCISE_INDEX, -1),
                setIndex = intent.getIntExtra(CameraBodyweightContract.EXTRA_SET_INDEX, -1),
                setId = intent.getStringExtra(CameraBodyweightContract.EXTRA_SET_ID),
                attemptId = intent.getStringExtra(CameraBodyweightContract.EXTRA_ATTEMPT_ID),
                repSource = repSource,
            )
        }
    }
}

/** ActivityResult contract between the active workout screen and [CameraBodyweightActivity]. */
class CameraBodyweightContract : ActivityResultContract<CameraBodyweightLaunchRequest, CameraBodyweightResult?>() {
    override fun createIntent(context: Context, input: CameraBodyweightLaunchRequest): Intent =
        input.writeToIntent(Intent(context, CameraBodyweightActivity::class.java))

    override fun parseResult(resultCode: Int, intent: Intent?): CameraBodyweightResult? =
        if (resultCode == Activity.RESULT_OK) CameraBodyweightResult.fromIntent(intent) else null

    companion object {
        const val EXTRA_EXERCISE_ID = "camera_bw_exercise_id"
        const val EXTRA_EXERCISE_NAME = "camera_bw_exercise_name"
        const val EXTRA_TARGET_REPS = "camera_bw_target_reps"
        const val EXTRA_SESSION_ID = "camera_bw_session_id"
        const val EXTRA_EXERCISE_INDEX = "camera_bw_exercise_index"
        const val EXTRA_SET_INDEX = "camera_bw_set_index"
        const val EXTRA_SET_ID = "camera_bw_set_id"
        const val EXTRA_ATTEMPT_ID = "camera_bw_attempt_id"
        const val EXTRA_PREFER_FRONT_CAMERA = "camera_bw_prefer_front_camera"
        const val EXTRA_RESULT_REPS = "camera_bw_result_reps"
        const val EXTRA_RESULT_END_MODE = "camera_bw_result_end_mode"
        const val EXTRA_RESULT_REP_SOURCE = "camera_bw_result_rep_source"
    }
}

/** Per-frame outcome produced by [CameraBodyweightSession]. */
data class CameraBodyweightFrameOutcome(
    val repEvent: RepEvent?,
    val snapshot: CameraBodyweightSnapshot?,
    val completedResult: CameraBodyweightResult?,
)

/**
 * Coordinates [CameraBodyweightRepCounter] and [SetEndGate] for one watch-free camera bodyweight set.
 * Pure Kotlin so frame-by-frame counting, auto-end, camera switching, and manual completion are
 * unit-tested without CameraX or MediaPipe native dependencies.
 */
class CameraBodyweightSession(
    val request: CameraBodyweightLaunchRequest,
    config: CameraBodyweightConfig = CameraBodyweightConfig(),
    private val silenceWaitNs: Long = CameraBodyweightRepCounter.DEFAULT_SILENCE_WAIT_NS,
) {
    val variant: CameraBodyweightVariant? = CameraBodyweightRepCounter.variantFor(request.exerciseId)
    val mode: CameraBodyweightMode? get() = variant?.mode
    val supported: Boolean get() = variant != null

    private val counter: CameraBodyweightRepCounter? = variant?.let { CameraBodyweightRepCounter(it, config) }
    private val gate = SetEndGate(silenceWaitNs)

    var latestSnapshot: CameraBodyweightSnapshot? = null
        private set
    var finishedResult: CameraBodyweightResult? = null
        private set

    val reps: Int get() = latestSnapshot?.reps ?: counter?.reps ?: 0

    fun onFrame(
        timestampNs: Long,
        imageLandmarks: List<CameraLandmark>?,
        worldLandmarks: List<CameraLandmark>?,
        peopleCount: Int = if (imageLandmarks == null) 0 else 1,
    ): CameraBodyweightFrameOutcome {
        val activeCounter = counter ?: return CameraBodyweightFrameOutcome(null, null, null)
        val alreadyDone = finishedResult
        if (alreadyDone != null) {
            return CameraBodyweightFrameOutcome(null, latestSnapshot, alreadyDone)
        }

        val step = activeCounter.observe(
            timestampNs = timestampNs,
            imageLandmarks = imageLandmarks,
            worldLandmarks = worldLandmarks,
            peopleCount = peopleCount,
        )
        latestSnapshot = step.snapshot
        step.repEvent?.let { gate.rep(it.endTimestampNs) }

        val decision = activeCounter.evaluateSetEnd(
            gate = gate,
            nowNs = timestampNs,
            targetReps = request.targetReps,
            baseWaitNs = silenceWaitNs,
        )
        if (decision.shouldEnd && step.snapshot.reps > 0) {
            val endMode = when (decision.reason) {
                CameraSetEndReason.POSTURE_EXIT -> CameraBodyweightEndMode.AUTO_POSTURE_EXIT
                CameraSetEndReason.OUT_OF_FRAME -> CameraBodyweightEndMode.AUTO_OUT_OF_FRAME
                CameraSetEndReason.INACTIVITY_GATE, null -> CameraBodyweightEndMode.AUTO_INACTIVITY
            }
            val result = buildResult(step.snapshot.reps, endMode)
            finishedResult = result
            return CameraBodyweightFrameOutcome(step.repEvent, step.snapshot, result)
        }
        return CameraBodyweightFrameOutcome(step.repEvent, step.snapshot, null)
    }

    /**
     * Called when toggling between front and rear cameras.
     * Before any rep is counted, reset stabilization so the baseline adapts cleanly to the new lens;
     * once reps have been counted, keep the count intact and let the counter recover smoothly.
     */
    fun onCameraSwitched() {
        if (finishedResult != null) return
        val activeCounter = counter ?: return
        if (activeCounter.reps == 0) {
            activeCounter.reset()
            gate.reset()
            latestSnapshot = activeCounter.snapshot()
        }
    }

    /** Finishes immediately with the current measured count. */
    fun completeManually(): CameraBodyweightResult? {
        if (!supported) return null
        finishedResult?.let { return it }
        val result = buildResult(reps.coerceAtLeast(0), CameraBodyweightEndMode.MANUAL_COMPLETE)
        finishedResult = result
        return result
    }

    private fun buildResult(count: Int, endMode: CameraBodyweightEndMode): CameraBodyweightResult =
        CameraBodyweightResult(
            exerciseId = request.exerciseId,
            reps = count,
            endMode = endMode,
            sessionId = request.sessionId,
            exerciseIndex = request.exerciseIndex,
            setIndex = request.setIndex,
            setId = request.setId,
            attemptId = request.attemptId,
            repSource = SetRepSource.PHONE_ANALYSIS,
        )
}

/**
 * Safely joins a [CameraBodyweightResult] into the phone's active workout set completion pipeline
 * via [SessionStore.applyManualSet], preserving optimistic revision checks and [SetRepSource.PHONE_ANALYSIS].
 */
object CameraBodyweightSetCompletion {
    fun apply(
        sessionStore: SessionStore,
        result: CameraBodyweightResult,
        nowMs: Long,
        commandId: String = UUID.randomUUID().toString(),
    ): Result<ManualSetApplication> {
        val sessionId = result.sessionId?.takeIf { it.isNotBlank() }
        val setId = result.setId?.takeIf { it.isNotBlank() }
        val attemptId = result.attemptId?.takeIf { it.isNotBlank() }
        if (sessionId == null || setId == null || attemptId == null || result.setIndex < 0 || result.reps < 0) {
            return Result.failure(IllegalArgumentException("Camera bodyweight result is missing active set identity"))
        }
        val revision = sessionStore.manualSetRevision(sessionId, setId, attemptId).getOrNull()
        if (revision == null) {
            val active = sessionStore.loadActive().getOrNull()
            val status = if (active == null || active.sessionId != sessionId) ManualSetStatus.NO_SESSION else ManualSetStatus.STALE
            return Result.success(
                ManualSetApplication(
                    ack = ManualSetAck(commandId, sessionId, setId, attemptId, status, 0L, null),
                    snapshot = active,
                    restStarted = false,
                ),
            )
        }
        val command = ManualSetCommand(
            commandId = commandId,
            sessionId = sessionId,
            exerciseId = result.exerciseId,
            setIndex = result.setIndex,
            setId = setId,
            attemptId = attemptId,
            performedReps = result.reps,
            expectedRevision = revision,
            operation = ManualSetOperation.COMPLETE,
        )
        return sessionStore.applyManualSet(command, nowMs, source = result.repSource)
    }
}

/** Localized user-facing guidance strings for the watch-free camera bodyweight beta screen. */
internal object CameraBodyweightGuidance {
    fun statusFor(context: Context, snapshot: CameraBodyweightSnapshot?, mode: CameraBodyweightMode?): String {
        if (snapshot == null) {
            return context.getString(R.string.camera_beta_starting)
        }
        return when (snapshot.notice) {
            CameraBodyweightNotice.MULTIPLE_PEOPLE ->
                context.getString(R.string.camera_beta_multiple_people)
            CameraBodyweightNotice.NO_PERSON ->
                context.getString(R.string.camera_beta_no_person)
            CameraBodyweightNotice.LOW_VISIBILITY ->
                when (mode) {
                    CameraBodyweightMode.PUSH_UP ->
                        context.getString(R.string.camera_beta_show_arms)
                    CameraBodyweightMode.SQUAT,
                    CameraBodyweightMode.LUNGE ->
                        context.getString(R.string.camera_beta_show_ankles)
                    CameraBodyweightMode.CRUNCH ->
                        context.getString(R.string.camera_beta_show_side)
                    null ->
                        context.getString(R.string.camera_beta_show_body)
                }
            CameraBodyweightNotice.POSTURE_NOT_READY ->
                when (mode) {
                    CameraBodyweightMode.PUSH_UP ->
                        context.getString(R.string.camera_beta_start_pushup)
                    CameraBodyweightMode.SQUAT ->
                        context.getString(R.string.camera_beta_start_squat)
                    CameraBodyweightMode.LUNGE ->
                        context.getString(R.string.camera_beta_start_lunge)
                    CameraBodyweightMode.CRUNCH ->
                        context.getString(R.string.camera_beta_start_crunch)
                    null ->
                        context.getString(R.string.camera_beta_start_pose)
                }
            CameraBodyweightNotice.HOLD_STILL_TO_START ->
                context.getString(R.string.camera_beta_hold_still)
            CameraBodyweightNotice.POSTURE_EXITED ->
                context.getString(R.string.camera_beta_detect_finish)
            CameraBodyweightNotice.OUT_OF_FRAME_ENDED ->
                context.getString(R.string.camera_beta_left_frame)
            CameraBodyweightNotice.NON_MONOTONIC_TIMESTAMP ->
                context.getString(R.string.camera_beta_syncing)
            CameraBodyweightNotice.OK -> when (snapshot.phase) {
                CameraBodyweightPhase.READY ->
                    if (snapshot.reps == 0) context.getString(R.string.camera_beta_start_reps)
                    else context.getString(R.string.camera_beta_counting)
                CameraBodyweightPhase.DESCENDING -> context.getString(R.string.camera_beta_descending)
                CameraBodyweightPhase.BOTTOM -> context.getString(R.string.camera_beta_bottom)
                CameraBodyweightPhase.ASCENDING -> context.getString(R.string.camera_beta_ascending)
                CameraBodyweightPhase.AUTO_ENDED -> context.getString(R.string.camera_beta_complete)
                CameraBodyweightPhase.STABILIZING -> context.getString(R.string.camera_beta_hold_still)
                CameraBodyweightPhase.WAITING_FOR_POSE -> context.getString(R.string.camera_beta_start_pose)
            }
        }
    }

    fun angleTipFor(context: Context, mode: CameraBodyweightMode?): String = when (mode) {
        CameraBodyweightMode.PUSH_UP ->
            context.getString(R.string.camera_beta_angle_pushup)
        CameraBodyweightMode.SQUAT,
        CameraBodyweightMode.LUNGE ->
            context.getString(R.string.camera_beta_angle_body)
        CameraBodyweightMode.CRUNCH ->
            context.getString(R.string.camera_beta_angle_mat)
        null ->
            context.getString(R.string.camera_beta_unsupported_tip)
    }

    fun phaseLabel(context: Context, phase: CameraBodyweightPhase): String = when (phase) {
        CameraBodyweightPhase.WAITING_FOR_POSE -> context.getString(R.string.camera_beta_waiting)
        CameraBodyweightPhase.STABILIZING -> context.getString(R.string.camera_beta_stabilizing)
        CameraBodyweightPhase.READY -> context.getString(R.string.camera_beta_phase_ready)
        CameraBodyweightPhase.DESCENDING -> context.getString(R.string.camera_beta_down)
        CameraBodyweightPhase.BOTTOM -> context.getString(R.string.camera_beta_low)
        CameraBodyweightPhase.ASCENDING -> context.getString(R.string.camera_beta_up)
        CameraBodyweightPhase.AUTO_ENDED -> context.getString(R.string.camera_beta_done)
    }

    fun autoEndMessage(context: Context, endMode: CameraBodyweightEndMode, reps: Int): String = when (endMode) {
        CameraBodyweightEndMode.AUTO_POSTURE_EXIT ->
            context.countText(R.plurals.camera_beta_end_pose, reps)
        CameraBodyweightEndMode.AUTO_OUT_OF_FRAME ->
            context.countText(R.plurals.camera_beta_end_frame, reps)
        CameraBodyweightEndMode.AUTO_INACTIVITY ->
            context.countText(R.plurals.camera_beta_end_set, reps)
        CameraBodyweightEndMode.MANUAL_COMPLETE ->
            context.countText(R.plurals.camera_beta_end_manual, reps)
    }
}
