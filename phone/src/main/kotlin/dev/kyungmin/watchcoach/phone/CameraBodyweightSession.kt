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
    fun statusFor(snapshot: CameraBodyweightSnapshot?, mode: CameraBodyweightMode?): String {
        if (snapshot == null) {
            return lab("카메라를 준비하는 중…", "Starting camera…")
        }
        return when (snapshot.notice) {
            CameraBodyweightNotice.MULTIPLE_PEOPLE ->
                lab("한 사람만 화면에 들어오게 해 주세요", "Only one person in frame, please")
            CameraBodyweightNotice.NO_PERSON ->
                lab("전신이 화면 안에 보이게 서 주세요", "Step into frame so your full body is visible")
            CameraBodyweightNotice.LOW_VISIBILITY ->
                when (mode) {
                    CameraBodyweightMode.PUSH_UP ->
                        lab("어깨·팔꿈치·손목·골반이 잘 보이게 맞춰 주세요", "Keep shoulders, elbows, wrists and hips visible")
                    CameraBodyweightMode.SQUAT,
                    CameraBodyweightMode.LUNGE ->
                        lab("머리부터 발목까지 전신이 잘 보이게 맞춰 주세요", "Keep your full body from head to ankles visible")
                    CameraBodyweightMode.CRUNCH ->
                        lab("어깨·골반·무릎이 옆에서 잘 보이게 맞춰 주세요", "Keep shoulders, hips and knees visible from the side")
                    null ->
                        lab("전신이 잘 보이게 맞춰 주세요", "Keep your full body visible")
                }
            CameraBodyweightNotice.POSTURE_NOT_READY ->
                when (mode) {
                    CameraBodyweightMode.PUSH_UP ->
                        lab("팔을 편 푸시업 시작 자세를 잡아 주세요", "Take the push-up top start position")
                    CameraBodyweightMode.SQUAT ->
                        lab("바르게 선 스쿼트 시작 자세를 잡아 주세요", "Stand tall in the squat start position")
                    CameraBodyweightMode.LUNGE ->
                        lab("바르게 선 런지 시작 자세를 잡아 주세요", "Stand tall in the lunge start position")
                    CameraBodyweightMode.CRUNCH ->
                        lab("무릎을 세우고 누운 시작 자세를 잡아 주세요", "Lie down with knees bent to start")
                    null ->
                        lab("시작 자세를 잡아 주세요", "Take the start position")
                }
            CameraBodyweightNotice.HOLD_STILL_TO_START ->
                lab("시작 자세를 잠깐 유지해 주세요", "Hold the start position briefly")
            CameraBodyweightNotice.POSTURE_EXITED ->
                lab("자세 종료 감지 중…", "Detecting set finish…")
            CameraBodyweightNotice.OUT_OF_FRAME_ENDED ->
                lab("화면 이탈 감지 · 세트를 종료합니다", "Left frame · finishing set")
            CameraBodyweightNotice.NON_MONOTONIC_TIMESTAMP ->
                lab("카메라 프레임 동기화 중…", "Syncing camera frames…")
            CameraBodyweightNotice.OK -> when (snapshot.phase) {
                CameraBodyweightPhase.READY ->
                    if (snapshot.reps == 0) lab("준비 완료 · 동작을 시작하세요", "Ready · start your reps")
                    else lab("측정 중 · 끝나면 자세를 풀거나 잠시 멈추세요", "Counting · relax posture or pause when done")
                CameraBodyweightPhase.DESCENDING -> lab("내려가는 중", "Going down")
                CameraBodyweightPhase.BOTTOM -> lab("최저점 확인", "Bottom reached")
                CameraBodyweightPhase.ASCENDING -> lab("올라오는 중", "Coming up")
                CameraBodyweightPhase.AUTO_ENDED -> lab("자동 측정 완료", "Auto count complete")
                CameraBodyweightPhase.STABILIZING -> lab("시작 자세를 잠깐 유지해 주세요", "Hold the start position briefly")
                CameraBodyweightPhase.WAITING_FOR_POSE -> lab("시작 자세를 잡아 주세요", "Take the start position")
            }
        }
    }

    fun angleTipFor(mode: CameraBodyweightMode?): String = when (mode) {
        CameraBodyweightMode.PUSH_UP ->
            lab("옆모습(90°) 또는 45° 각도로 바닥에 세워 두면 가장 정확합니다", "Side (90°) or 45° angle works best for push-ups")
        CameraBodyweightMode.SQUAT,
        CameraBodyweightMode.LUNGE ->
            lab("옆모습(90°) 또는 45° 각도로 전신이 보이게 세워 두세요", "Place phone at a side (90°) or 45° angle showing full body")
        CameraBodyweightMode.CRUNCH ->
            lab("옆모습(90°) 또는 45° 각도로 매트 전체가 보이게 세워 두세요", "Place phone at a side (90°) or 45° angle showing the mat")
        null ->
            lab("이 운동은 아직 카메라 자동 측정(베타)을 지원하지 않습니다", "Camera auto count (beta) is not supported for this exercise yet")
    }

    fun phaseLabel(phase: CameraBodyweightPhase): String = when (phase) {
        CameraBodyweightPhase.WAITING_FOR_POSE -> lab("자세 대기", "Waiting")
        CameraBodyweightPhase.STABILIZING -> lab("안정화 중", "Stabilizing")
        CameraBodyweightPhase.READY -> lab("측정 준비", "Ready")
        CameraBodyweightPhase.DESCENDING -> lab("하강", "Down")
        CameraBodyweightPhase.BOTTOM -> lab("최저점", "Bottom")
        CameraBodyweightPhase.ASCENDING -> lab("상승", "Up")
        CameraBodyweightPhase.AUTO_ENDED -> lab("자동 완료", "Completed")
    }

    fun autoEndMessage(endMode: CameraBodyweightEndMode, reps: Int): String = when (endMode) {
        CameraBodyweightEndMode.AUTO_POSTURE_EXIT ->
            lab("자세 종료 감지 · ${reps}회 저장합니다", "Posture exit · saving $reps reps")
        CameraBodyweightEndMode.AUTO_OUT_OF_FRAME ->
            lab("화면 이탈 감지 · ${reps}회 저장합니다", "Out of frame · saving $reps reps")
        CameraBodyweightEndMode.AUTO_INACTIVITY ->
            lab("동작 종료 감지 · ${reps}회 저장합니다", "Set finished · saving $reps reps")
        CameraBodyweightEndMode.MANUAL_COMPLETE ->
            lab("${reps}회 완료합니다", "Finishing with $reps reps")
    }
}
