package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Watch-free phone-camera bodyweight beta movement family. */
enum class CameraBodyweightMode {
    PUSH_UP,
    SQUAT,
    LUNGE,
    CRUNCH,
}

/** Supported beta exercise IDs mapped to their camera counting mode. */
enum class CameraBodyweightVariant(
    val exerciseId: String,
    val mode: CameraBodyweightMode,
) {
    PUSH_UP("push_up", CameraBodyweightMode.PUSH_UP),
    INCLINE_PUSH_UP("incline_push_up", CameraBodyweightMode.PUSH_UP),
    DECLINE_PUSH_UP("decline_push_up", CameraBodyweightMode.PUSH_UP),
    DIAMOND_PUSH_UP("diamond_push_up", CameraBodyweightMode.PUSH_UP),
    SQUAT("squat", CameraBodyweightMode.SQUAT),
    BODYWEIGHT_SQUAT("bodyweight_squat", CameraBodyweightMode.SQUAT),
    LUNGE("lunge", CameraBodyweightMode.LUNGE),
    BODYWEIGHT_LUNGE("bodyweight_lunge", CameraBodyweightMode.LUNGE),
    REVERSE_LUNGE("reverse_lunge", CameraBodyweightMode.LUNGE),
    BULGARIAN_SPLIT_SQUAT("bulgarian_split_squat", CameraBodyweightMode.LUNGE),
    CURTSY_LUNGE("curtsy_lunge", CameraBodyweightMode.LUNGE),
    LATERAL_LUNGE("lateral_lunge", CameraBodyweightMode.LUNGE),
    CRUNCH("crunch", CameraBodyweightMode.CRUNCH),
    SIT_UP("sit_up", CameraBodyweightMode.CRUNCH),
    DECLINE_SIT_UP("decline_sit_up", CameraBodyweightMode.CRUNCH);

    companion object {
        private val byId = entries.associateBy { it.exerciseId }

        fun fromExerciseId(exerciseId: String): CameraBodyweightVariant? {
            val normalized = ExerciseMotionCatalog.normalizeExerciseId(exerciseId)
            return byId[normalized]
        }
    }
}

enum class CameraBodySide {
    LEFT,
    RIGHT,
}

enum class CameraBodyweightPhase {
    WAITING_FOR_POSE,
    STABILIZING,
    READY,
    DESCENDING,
    BOTTOM,
    ASCENDING,
    AUTO_ENDED,
}

enum class CameraBodyweightNotice {
    OK,
    NO_PERSON,
    MULTIPLE_PEOPLE,
    LOW_VISIBILITY,
    POSTURE_NOT_READY,
    HOLD_STILL_TO_START,
    NON_MONOTONIC_TIMESTAMP,
    POSTURE_EXITED,
    OUT_OF_FRAME_ENDED,
}

enum class CameraAutoEndReason {
    POSTURE_EXIT,
    OUT_OF_FRAME,
}

enum class CameraSetEndReason {
    POSTURE_EXIT,
    OUT_OF_FRAME,
    INACTIVITY_GATE,
}

data class CameraSetEndDecision(
    val shouldEnd: Boolean,
    val reason: CameraSetEndReason? = null,
)

/**
 * Tuning parameters for watch-free camera bodyweight rep counting.
 * Angles are in degrees (3D MediaPipe world landmarks); height ratios are normalized to each user's
 * stabilized start-pose vertical span in image coordinates (aspect-ratio and distance invariant).
 */
data class CameraBodyweightConfig(
    val minJointConfidence: Double = 0.55,
    val sideSwitchMargin: Double = 0.08,
    val readyHoldMs: Long = 650L,
    val readyMaxAngleSpreadDeg: Double = 14.0,
    val readyMaxAnchorDrift: Double = 0.055,
    val minImageVerticalSpan: Double = 0.05,
    val visibilityGraceMs: Long = 500L,
    val maxFrameGapMs: Long = 600L,
    val minRepDurationMs: Long = 450L,
    val maxRepDurationMs: Long = 12_000L,
    val minPhaseDurationMs: Long = 100L,
    val minRepIntervalMs: Long = 400L,
    val postureExitHoldMs: Long = 1_200L,
    val outOfFrameEndMs: Long = 2_500L,
    val squatStanceExitDrift: Double = 0.14,
    val workingMotionAngleDeltaDeg: Double = 6.0,
    val workingMotionHeightDelta: Double = 0.08,
    // Push-up angle & shoulder-to-wrist height ratio gates
    val pushUpTopElbowMinDeg: Double = 145.0,
    val pushUpDescentStartElbowDeg: Double = 132.0,
    val pushUpBottomElbowMaxDeg: Double = 105.0,
    val pushUpMinExcursionDeg: Double = 35.0,
    val pushUpBottomHeightRatioMax: Double = 0.76,
    val pushUpTopHeightRatioMin: Double = 0.84,
    val pushUpMinBodyLineHipDeg: Double = 125.0,
    // Squat angle & hip-to-knee height ratio gates
    val squatTopKneeMinDeg: Double = 150.0,
    val squatTopHipMinDeg: Double = 145.0,
    val squatDescentStartKneeDeg: Double = 138.0,
    val squatBottomKneeMaxDeg: Double = 118.0,
    val squatBottomHipMaxDeg: Double = 140.0,
    val squatMinKneeExcursionDeg: Double = 28.0,
    val squatMinHipExcursionDeg: Double = 18.0,
    val squatBottomHeightRatioMax: Double = 0.65,
    val squatTopHeightRatioMin: Double = 0.80,
    val squatMaxStandingTorsoTiltDeg: Double = 38.0,
    // Lunge angle & hip-to-floor height ratio gates
    val lungeTopKneeMinDeg: Double = 150.0,
    val lungeTopHipMinDeg: Double = 145.0,
    val lungeDescentStartKneeDeg: Double = 140.0,
    val lungeBottomKneeMaxDeg: Double = 120.0,
    val lungeMinKneeExcursionDeg: Double = 28.0,
    val lungeBottomHeightRatioMax: Double = 0.78,
    val lungeTopHeightRatioMin: Double = 0.84,
    val lungeMaxStandingTorsoTiltDeg: Double = 35.0,
    val lungeStanceExitDrift: Double = 0.18,
    // Crunch / sit-up supine angle & shoulder-to-knee rise ratio gates
    val crunchMinHipExcursionDeg: Double = 20.0,
    val crunchMinTorsoRiseDeg: Double = 18.0,
    val crunchBottomHeightRatioMax: Double = 0.78,
    val sitUpMinHipExcursionDeg: Double = 32.0,
    val sitUpMinTorsoRiseDeg: Double = 30.0,
    val sitUpBottomHeightRatioMax: Double = 0.65,
    val crunchTopHeightRatioMin: Double = 0.86,
    val crunchTopReturnToleranceDeg: Double = 10.0,
    val crunchMaxStartKneeDeg: Double = 148.0,
    val crunchMatExitDrift: Double = 0.22,
) {
    init {
        require(minJointConfidence in 0.0..1.0)
        require(readyHoldMs >= 0L && visibilityGraceMs >= 0L && maxFrameGapMs > 0L)
        require(minRepDurationMs > 0L && maxRepDurationMs > minRepDurationMs)
        require(postureExitHoldMs >= 0L && outOfFrameEndMs > visibilityGraceMs)
        require(pushUpBottomElbowMaxDeg < pushUpDescentStartElbowDeg && pushUpDescentStartElbowDeg < pushUpTopElbowMinDeg)
        require(pushUpBottomHeightRatioMax < pushUpTopHeightRatioMin)
        require(squatBottomKneeMaxDeg < squatDescentStartKneeDeg && squatDescentStartKneeDeg < squatTopKneeMinDeg)
        require(squatBottomHeightRatioMax < squatTopHeightRatioMin)
        require(lungeBottomKneeMaxDeg < lungeDescentStartKneeDeg && lungeDescentStartKneeDeg < lungeTopKneeMinDeg)
        require(lungeBottomHeightRatioMax < lungeTopHeightRatioMin)
        require(crunchBottomHeightRatioMax < crunchTopHeightRatioMin && sitUpBottomHeightRatioMax < crunchTopHeightRatioMin)
        require(crunchMinHipExcursionDeg > crunchTopReturnToleranceDeg && sitUpMinHipExcursionDeg > crunchTopReturnToleranceDeg)
    }
}

/** Observable state snapshot exposed every frame for phone UI rendering and [SetEndGate] coordination. */
data class CameraBodyweightSnapshot(
    val variant: CameraBodyweightVariant,
    val reps: Int,
    val phase: CameraBodyweightPhase,
    val activeSide: CameraBodySide?,
    val ready: Boolean,
    val stabilizationProgress: Double,
    val primaryAngleDegrees: Double?,
    val secondaryAngleDegrees: Double?,
    val relativeHeightRatio: Double?,
    val torsoTiltDegrees: Double?,
    val sideConfidence: Double?,
    val notice: CameraBodyweightNotice,
    val autoEndReason: CameraAutoEndReason?,
    val autoEndTimestampNs: Long?,
    val candidateStartNs: Long?,
    val lastMotionNs: Long?,
    val lastRepEndNs: Long?,
    val maximumCycleNs: Long,
)

/** Per-frame counter output containing any newly completed [RepEvent] and the latest [CameraBodyweightSnapshot]. */
data class CameraBodyweightStep(
    val repEvent: RepEvent?,
    val snapshot: CameraBodyweightSnapshot,
)

/**
 * Watch-free phone-camera bodyweight repetition counter
 * (beta: push-up variants, bodyweight squat, lunge/split-squat variants, and supine crunch/sit-up variants).
 *
 * Completely independent from the watch IMU engine ([ProfiledMotionRepDetector]) and reuses the
 * MediaPipe Pose Landmarker 33-joint data model ([CameraLandmark], [CameraPoseFrame]) already used
 * by the calibration camera pipeline.
 *
 * Key properties:
 * - Works in both side (90°) and oblique (45°) camera angles using 3D world-landmark joint angles
 *   plus normalized vertical relative-height ratios (shoulder-to-wrist for push-ups; hip-to-knee
 *   for squats; hip-to-floor-ankle for lunges; shoulder-to-knee rise for crunches/sit-ups).
 * - Automatically picks the side (left/right) with higher joint visibility, with hysteresis against
 *   mid-rep side flip-flopping, and uses bilateral knee/hip aggregation for alternating lunges.
 * - Requires a steady start-pose hold before arming so walking into frame or adjusting the phone
 *   does not generate false counts.
 * - Applies median-of-3 smoothing and wide top/bottom hysteresis to block jitter and partial-bounce
 *   double counts.
 * - Detects post-set posture exit (e.g. standing up after push-ups or crunches, walking off stance
 *   after squats/lunges) and out-of-frame departure, and exposes state compatible with [SetEndGate].
 */
class CameraBodyweightRepCounter(
    val variant: CameraBodyweightVariant,
    private val config: CameraBodyweightConfig = CameraBodyweightConfig(),
) {
    val mode: CameraBodyweightMode get() = variant.mode
    val maximumCycleNs: Long get() = config.maxRepDurationMs * NS_PER_MS

    var reps: Int = 0
        private set
    var phase: CameraBodyweightPhase = CameraBodyweightPhase.WAITING_FOR_POSE
        private set
    var activeSide: CameraBodySide? = null
        private set
    var autoEndReason: CameraAutoEndReason? = null
        private set
    var autoEndTimestampNs: Long? = null
        private set
    var candidateStartNs: Long? = null
        private set
    var lastMotionNs: Long? = null
        private set
    var lastRepEndNs: Long? = null
        private set

    private var readyArmed = false
    private var awaitingTopReturn = false
    private var lastTimestampNs = -1L
    private var lastUsableTimestampNs = -1L
    private var missingSinceNs: Long? = null
    private var postureExitSinceNs: Long? = null

    // Start-pose stabilization tracking
    private var stabilizeSinceNs: Long? = null
    private var stabilizeAnchorX = 0.0
    private var stabilizeAnchorY = 0.0
    private var stabilizeMinAngle = Double.POSITIVE_INFINITY
    private var stabilizeMaxAngle = Double.NEGATIVE_INFINITY
    private var stabilizeLeftSpans = ArrayDeque<Double>()
    private var stabilizeRightSpans = ArrayDeque<Double>()
    private var stabilizePrimaryAngles = ArrayDeque<Double>()
    private var stabilizeSecondaryAngles = ArrayDeque<Double>()

    // Baselines anchored at stabilized start pose (and gently refreshed at clean rest)
    private var leftBaselineSpan: Double? = null
    private var rightBaselineSpan: Double? = null
    private var topPrimaryAngleBaseline: Double = defaultTopPrimaryAngle()
    private var topSecondaryAngleBaseline: Double = defaultTopSecondaryAngle()
    private var stanceAnchorX: Double? = null
    private var stanceAnchorY: Double? = null

    // Short median-of-3 smoothing buffers (cleared on long gaps / side resets)
    private val primaryAngleWindow = ArrayDeque<Double>()
    private val secondaryAngleWindow = ArrayDeque<Double>()
    private val heightRatioWindow = ArrayDeque<Double>()
    private val torsoTiltWindow = ArrayDeque<Double>()

    // Active rep tracking
    private var lastTopTimestampNs: Long? = null
    private var repStartNs: Long? = null
    private var repTurnaroundNs: Long? = null
    private var repBottomEnteredNs: Long? = null
    private var repMinPrimaryAngle: Double = 180.0
    private var repMinSecondaryAngle: Double = 180.0
    private var repMinHeightRatio: Double = 1.0
    private var repPeakAngularVelocity: Double = 0.0
    private var repConfidenceSum: Double = 0.0
    private var repConfidenceSamples: Int = 0
    private var prevSmoothedPrimaryAngle: Double? = null
    private var prevSmoothedTimestampNs: Long? = null

    // Working-motion anchor for SetEndGate.lastMotionNs (ignores static landmark noise)
    private var motionAnchorAngle: Double? = null
    private var motionAnchorHeight: Double? = null

    // Latest telemetry for snapshot reporting
    private var lastPrimaryAngle: Double? = null
    private var lastSecondaryAngle: Double? = null
    private var lastHeightRatio: Double? = null
    private var lastTorsoTilt: Double? = null
    private var lastSideConfidence: Double? = null
    private var lastNotice: CameraBodyweightNotice = CameraBodyweightNotice.NO_PERSON

    fun reset() {
        reps = 0
        phase = CameraBodyweightPhase.WAITING_FOR_POSE
        activeSide = null
        autoEndReason = null
        autoEndTimestampNs = null
        candidateStartNs = null
        lastMotionNs = null
        lastRepEndNs = null
        readyArmed = false
        awaitingTopReturn = false
        lastTimestampNs = -1L
        lastUsableTimestampNs = -1L
        missingSinceNs = null
        postureExitSinceNs = null
        resetStabilization()
        leftBaselineSpan = null
        rightBaselineSpan = null
        topPrimaryAngleBaseline = defaultTopPrimaryAngle()
        topSecondaryAngleBaseline = defaultTopSecondaryAngle()
        stanceAnchorX = null
        stanceAnchorY = null
        clearSmoothing()
        clearActiveRep()
        lastTopTimestampNs = null
        motionAnchorAngle = null
        motionAnchorHeight = null
        lastPrimaryAngle = null
        lastSecondaryAngle = null
        lastHeightRatio = null
        lastTorsoTilt = null
        lastSideConfidence = null
        lastNotice = CameraBodyweightNotice.NO_PERSON
    }

    /** Convenience overload that accepts the existing calibration camera [CameraPoseFrame] directly. */
    fun observe(frame: CameraPoseFrame): CameraBodyweightStep {
        val peopleCount = if (frame.error != null) 0 else frame.imageLandmarks.size
        val image = if (frame.error == null && frame.imageLandmarks.size == 1) frame.imageLandmarks.single() else null
        val world = if (frame.error == null && frame.worldLandmarks.size == 1) frame.worldLandmarks.single() else null
        return observe(
            timestampNs = frame.cameraTimestampNs,
            imageLandmarks = image,
            worldLandmarks = world,
            peopleCount = peopleCount,
        )
    }

    /**
     * Feeds one MediaPipe pose observation in monotonic camera nanoseconds.
     * Both [imageLandmarks] and [worldLandmarks] must contain 33 landmarks when a single person is detected.
     */
    fun observe(
        timestampNs: Long,
        imageLandmarks: List<CameraLandmark>?,
        worldLandmarks: List<CameraLandmark>?,
        peopleCount: Int = if (imageLandmarks == null) 0 else 1,
    ): CameraBodyweightStep {
        if (timestampNs < 0L || (lastTimestampNs >= 0L && timestampNs <= lastTimestampNs)) {
            lastNotice = CameraBodyweightNotice.NON_MONOTONIC_TIMESTAMP
            return CameraBodyweightStep(null, snapshot(timestampNs))
        }
        if (phase == CameraBodyweightPhase.AUTO_ENDED) {
            lastTimestampNs = timestampNs
            return CameraBodyweightStep(null, snapshot(timestampNs))
        }
        val frameGapNs = if (lastTimestampNs >= 0L) timestampNs - lastTimestampNs else 0L
        lastTimestampNs = timestampNs

        if (frameGapNs > config.maxFrameGapMs * NS_PER_MS) {
            val wasInRep = repStartNs != null
            clearSmoothing()
            clearActiveRep()
            prevSmoothedPrimaryAngle = null
            prevSmoothedTimestampNs = null
            postureExitSinceNs = null
            if (!readyArmed) {
                resetStabilization()
                phase = CameraBodyweightPhase.WAITING_FOR_POSE
            } else {
                if (wasInRep) awaitingTopReturn = true
                phase = CameraBodyweightPhase.READY
            }
        }

        if (peopleCount > 1) {
            return handleMissingObservation(timestampNs, CameraBodyweightNotice.MULTIPLE_PEOPLE)
        }
        if (peopleCount == 0 || imageLandmarks == null || worldLandmarks == null ||
            imageLandmarks.size != LANDMARK_COUNT || worldLandmarks.size != LANDMARK_COUNT
        ) {
            return handleMissingObservation(timestampNs, CameraBodyweightNotice.NO_PERSON)
        }

        val leftObs = extractSideObservation(CameraBodySide.LEFT, imageLandmarks, worldLandmarks)
        val rightObs = extractSideObservation(CameraBodySide.RIGHT, imageLandmarks, worldLandmarks)
        val chosen = chooseSide(leftObs, rightObs)
            ?: return handleMissingObservation(timestampNs, CameraBodyweightNotice.LOW_VISIBILITY)

        // Valid single-person observation received.
        val prevUsableNs = lastUsableTimestampNs
        val recoveryAfterDropout = prevUsableNs >= 0L &&
            timestampNs - prevUsableNs > config.visibilityGraceMs * NS_PER_MS
        lastUsableTimestampNs = timestampNs
        missingSinceNs = null

        val sideChanged = activeSide != null && activeSide != chosen.side
        activeSide = chosen.side
        lastSideConfidence = chosen.averageConfidence

        val bilateralLunge = mode == CameraBodyweightMode.LUNGE && leftObs != null && rightObs != null
        val effectiveObs = resolveEffectiveObservation(chosen, leftObs, rightObs)

        if (recoveryAfterDropout || (sideChanged && !bilateralLunge)) {
            clearSmoothing()
            prevSmoothedPrimaryAngle = null
            prevSmoothedTimestampNs = null
            if (recoveryAfterDropout) {
                if (repStartNs != null) awaitingTopReturn = true
                clearActiveRep()
                if (readyArmed) phase = CameraBodyweightPhase.READY
            }
        }

        val baselineSpan = resolveBaselineSpan(effectiveObs, leftObs, rightObs)
        val rawHeightRatio = if (baselineSpan != null && baselineSpan > 1e-6) {
            effectiveObs.verticalSpan / baselineSpan
        } else {
            1.0
        }

        val primaryAngle = pushMedian(primaryAngleWindow, effectiveObs.primaryAngleDeg)
        val secondaryAngle = effectiveObs.secondaryAngleDeg?.let { pushMedian(secondaryAngleWindow, it) }
        val heightRatio = pushMedian(heightRatioWindow, rawHeightRatio)
        val torsoTilt = pushMedian(torsoTiltWindow, effectiveObs.torsoTiltDeg)

        lastPrimaryAngle = primaryAngle
        lastSecondaryAngle = secondaryAngle
        lastHeightRatio = heightRatio
        lastTorsoTilt = torsoTilt

        if (!readyArmed) {
            return processStabilization(timestampNs, effectiveObs, leftObs, rightObs, primaryAngle, secondaryAngle, torsoTilt)
        }

        // Already armed: check whether the user has exited the exercise posture after completing at least 1 rep.
        if (reps > 0 && isPostureExited(effectiveObs, primaryAngle, secondaryAngle, torsoTilt)) {
            val since = postureExitSinceNs ?: timestampNs.also { postureExitSinceNs = it }
            val exitHeldMs = (timestampNs - since) / NS_PER_MS
            if (exitHeldMs >= POSTURE_EXIT_CANCEL_REP_MS) {
                if (repStartNs != null) awaitingTopReturn = true
                clearActiveRep()
            }
            lastNotice = CameraBodyweightNotice.POSTURE_EXITED
            if (exitHeldMs >= config.postureExitHoldMs) {
                triggerAutoEnd(CameraAutoEndReason.POSTURE_EXIT, since, CameraBodyweightNotice.POSTURE_EXITED)
            }
            return CameraBodyweightStep(null, snapshot(timestampNs))
        } else {
            postureExitSinceNs = null
        }

        // Guard against completely invalid posture while armed (e.g., before rep 1 or brief awkward pose).
        if (!isWorkingPosturePlausible(effectiveObs, secondaryAngle, torsoTilt)) {
            if (repStartNs != null) awaitingTopReturn = true
            clearActiveRep()
            phase = CameraBodyweightPhase.READY
            lastNotice = CameraBodyweightNotice.POSTURE_NOT_READY
            return CameraBodyweightStep(null, snapshot(timestampNs))
        }

        // Update working-motion timestamp only when real movement exceeds static jitter floor.
        updateWorkingMotion(timestampNs, primaryAngle, heightRatio)

        // Track angular speed for RepEvent telemetry.
        val angularSpeed = prevSmoothedPrimaryAngle?.let { prevAngle ->
            val prevT = prevSmoothedTimestampNs ?: return@let 0.0
            val dtSec = (timestampNs - prevT) / 1_000_000_000.0
            if (dtSec >= 0.005) abs(primaryAngle - prevAngle) / dtSec else 0.0
        } ?: 0.0
        prevSmoothedPrimaryAngle = primaryAngle
        prevSmoothedTimestampNs = timestampNs

        lastNotice = CameraBodyweightNotice.OK
        val repEvent = advanceRepStateMachine(
            timestampNs = timestampNs,
            primaryAngle = primaryAngle,
            secondaryAngle = secondaryAngle,
            heightRatio = heightRatio,
            angularSpeedDegPerSec = angularSpeed,
            confidence = effectiveObs.averageConfidence,
            effectiveObs = effectiveObs,
            leftObs = leftObs,
            rightObs = rightObs,
        )
        return CameraBodyweightStep(repEvent, snapshot(timestampNs))
    }

    /**
     * Evaluates whether the set should end by combining this counter's posture/frame exit signals
     * with the shared [SetEndGate] inactivity timer.
     *
     * Callers should feed each newly emitted [RepEvent] to `gate.rep(event.endTimestampNs)` before
     * calling this method on the same frame.
     */
    fun evaluateSetEnd(
        gate: SetEndGate,
        nowNs: Long,
        targetReps: Int = 0,
        baseWaitNs: Long = DEFAULT_SILENCE_WAIT_NS,
    ): CameraSetEndDecision {
        if (reps <= 0) return CameraSetEndDecision(false, null)
        val auto = autoEndReason
        if (auto != null) {
            gate.shouldEnd(
                nowNs = nowNs,
                candidateStartNs = null,
                maximumRepNs = maximumCycleNs,
                minimumWaitNs = 0L,
                lastMotionNs = lastRepEndNs,
            )
            val mapped = when (auto) {
                CameraAutoEndReason.POSTURE_EXIT -> CameraSetEndReason.POSTURE_EXIT
                CameraAutoEndReason.OUT_OF_FRAME -> CameraSetEndReason.OUT_OF_FRAME
            }
            return CameraSetEndDecision(true, mapped)
        }
        val waitNs = SetEndGate.waitNs(reps = reps, targetReps = targetReps, baseWaitNs = baseWaitNs)
        val endedByGate = gate.shouldEnd(
            nowNs = nowNs,
            candidateStartNs = candidateStartNs,
            maximumRepNs = maximumCycleNs,
            minimumWaitNs = waitNs,
            lastMotionNs = lastMotionNs,
        )
        return if (endedByGate) {
            CameraSetEndDecision(true, CameraSetEndReason.INACTIVITY_GATE)
        } else {
            CameraSetEndDecision(false, null)
        }
    }

    fun snapshot(nowNs: Long = lastTimestampNs): CameraBodyweightSnapshot {
        val progress = when {
            readyArmed -> 1.0
            stabilizeSinceNs == null || config.readyHoldMs <= 0L -> 0.0
            else -> ((nowNs - stabilizeSinceNs!!).coerceAtLeast(0L).toDouble() / (config.readyHoldMs * NS_PER_MS))
                .coerceIn(0.0, 1.0)
        }
        return CameraBodyweightSnapshot(
            variant = variant,
            reps = reps,
            phase = phase,
            activeSide = activeSide,
            ready = readyArmed && phase != CameraBodyweightPhase.AUTO_ENDED,
            stabilizationProgress = progress,
            primaryAngleDegrees = lastPrimaryAngle,
            secondaryAngleDegrees = lastSecondaryAngle,
            relativeHeightRatio = lastHeightRatio,
            torsoTiltDegrees = lastTorsoTilt,
            sideConfidence = lastSideConfidence,
            notice = lastNotice,
            autoEndReason = autoEndReason,
            autoEndTimestampNs = autoEndTimestampNs,
            candidateStartNs = candidateStartNs,
            lastMotionNs = lastMotionNs,
            lastRepEndNs = lastRepEndNs,
            maximumCycleNs = maximumCycleNs,
        )
    }

    private fun handleMissingObservation(
        timestampNs: Long,
        notice: CameraBodyweightNotice,
    ): CameraBodyweightStep {
        val since = missingSinceNs ?: timestampNs.also { missingSinceNs = it }
        val elapsedMs = (timestampNs - since) / NS_PER_MS
        lastNotice = notice
        postureExitSinceNs = null

        if (elapsedMs > config.visibilityGraceMs) {
            val wasInRep = repStartNs != null
            clearSmoothing()
            clearActiveRep()
            prevSmoothedPrimaryAngle = null
            prevSmoothedTimestampNs = null
            if (!readyArmed) {
                resetStabilization()
                phase = CameraBodyweightPhase.WAITING_FOR_POSE
            } else {
                if (wasInRep) awaitingTopReturn = true
                phase = CameraBodyweightPhase.READY
            }
        }

        if (reps > 0 && elapsedMs >= config.outOfFrameEndMs) {
            triggerAutoEnd(CameraAutoEndReason.OUT_OF_FRAME, since, CameraBodyweightNotice.OUT_OF_FRAME_ENDED)
        }
        return CameraBodyweightStep(null, snapshot(timestampNs))
    }

    private fun processStabilization(
        timestampNs: Long,
        chosen: SideObservation,
        leftObs: SideObservation?,
        rightObs: SideObservation?,
        primaryAngle: Double,
        secondaryAngle: Double?,
        torsoTilt: Double,
    ): CameraBodyweightStep {
        if (!isStartPoseValid(chosen, primaryAngle, secondaryAngle, torsoTilt)) {
            resetStabilization()
            phase = CameraBodyweightPhase.WAITING_FOR_POSE
            lastNotice = CameraBodyweightNotice.POSTURE_NOT_READY
            return CameraBodyweightStep(null, snapshot(timestampNs))
        }

        val since = stabilizeSinceNs
        if (since == null) {
            stabilizeSinceNs = timestampNs
            stabilizeAnchorX = chosen.anchorX
            stabilizeAnchorY = chosen.anchorY
            stabilizeMinAngle = primaryAngle
            stabilizeMaxAngle = primaryAngle
            stabilizeLeftSpans.clear()
            stabilizeRightSpans.clear()
            stabilizePrimaryAngles.clear()
            stabilizeSecondaryAngles.clear()
        } else {
            val drift = hypot(chosen.anchorX - stabilizeAnchorX, chosen.anchorY - stabilizeAnchorY)
            val minA = min(stabilizeMinAngle, primaryAngle)
            val maxA = max(stabilizeMaxAngle, primaryAngle)
            if (drift > config.readyMaxAnchorDrift || maxA - minA > config.readyMaxAngleSpreadDeg) {
                // User is still walking, adjusting the phone, or settling into position: restart hold window.
                stabilizeSinceNs = timestampNs
                stabilizeAnchorX = chosen.anchorX
                stabilizeAnchorY = chosen.anchorY
                stabilizeMinAngle = primaryAngle
                stabilizeMaxAngle = primaryAngle
                stabilizeLeftSpans.clear()
                stabilizeRightSpans.clear()
                stabilizePrimaryAngles.clear()
                stabilizeSecondaryAngles.clear()
            } else {
                stabilizeMinAngle = minA
                stabilizeMaxAngle = maxA
            }
        }

        if (mode == CameraBodyweightMode.LUNGE && leftObs != null && rightObs != null) {
            if (chosen.verticalSpan >= config.minImageVerticalSpan) {
                stabilizeLeftSpans.addLast(chosen.verticalSpan)
                stabilizeRightSpans.addLast(chosen.verticalSpan)
            }
        } else {
            leftObs?.takeIf { it.verticalSpan >= config.minImageVerticalSpan }?.let { stabilizeLeftSpans.addLast(it.verticalSpan) }
            rightObs?.takeIf { it.verticalSpan >= config.minImageVerticalSpan }?.let { stabilizeRightSpans.addLast(it.verticalSpan) }
        }
        stabilizePrimaryAngles.addLast(primaryAngle)
        secondaryAngle?.let { stabilizeSecondaryAngles.addLast(it) }

        phase = CameraBodyweightPhase.STABILIZING
        val heldMs = (timestampNs - stabilizeSinceNs!!) / NS_PER_MS
        if (heldMs >= config.readyHoldMs) {
            readyArmed = true
            phase = CameraBodyweightPhase.READY
            leftBaselineSpan = medianOf(stabilizeLeftSpans)
            rightBaselineSpan = medianOf(stabilizeRightSpans)
            topPrimaryAngleBaseline = medianOf(stabilizePrimaryAngles) ?: primaryAngle
            topSecondaryAngleBaseline = medianOf(stabilizeSecondaryAngles) ?: (secondaryAngle ?: topSecondaryAngleBaseline)
            stanceAnchorX = chosen.stanceX
            stanceAnchorY = chosen.stanceY
            lastTopTimestampNs = timestampNs
            motionAnchorAngle = primaryAngle
            motionAnchorHeight = 1.0
            lastHeightRatio = 1.0
            lastNotice = CameraBodyweightNotice.OK
        } else {
            lastNotice = CameraBodyweightNotice.HOLD_STILL_TO_START
        }
        return CameraBodyweightStep(null, snapshot(timestampNs))
    }

    private fun advanceRepStateMachine(
        timestampNs: Long,
        primaryAngle: Double,
        secondaryAngle: Double?,
        heightRatio: Double,
        angularSpeedDegPerSec: Double,
        confidence: Double,
        effectiveObs: SideObservation,
        leftObs: SideObservation?,
        rightObs: SideObservation?,
    ): RepEvent? {
        val atTop = isAtTop(primaryAngle, secondaryAngle, heightRatio)
        val departedTop = hasDepartedTop(primaryAngle, heightRatio)
        val atBottom = isAtBottom(primaryAngle, secondaryAngle, heightRatio)

        // Timeout an abandoned partial/paused rep so it cannot later merge into an unrelated movement.
        val activeStart = repStartNs
        if (activeStart != null && timestampNs - activeStart > maximumCycleNs) {
            clearActiveRep()
            awaitingTopReturn = true
            phase = CameraBodyweightPhase.READY
        }

        when (phase) {
            CameraBodyweightPhase.READY, CameraBodyweightPhase.WAITING_FOR_POSE, CameraBodyweightPhase.STABILIZING -> {
                if (atTop) {
                    awaitingTopReturn = false
                    phase = CameraBodyweightPhase.READY
                    lastTopTimestampNs = timestampNs
                    gentlyRefreshTopBaseline(primaryAngle, secondaryAngle, heightRatio, effectiveObs, leftObs, rightObs)
                } else if (!awaitingTopReturn && departedTop) {
                    val startNs = lastTopTimestampNs?.takeIf { timestampNs - it <= config.maxFrameGapMs * NS_PER_MS }
                        ?: timestampNs
                    repStartNs = startNs
                    candidateStartNs = startNs
                    repTurnaroundNs = timestampNs
                    repBottomEnteredNs = null
                    repMinPrimaryAngle = primaryAngle
                    repMinSecondaryAngle = secondaryAngle ?: 180.0
                    repMinHeightRatio = heightRatio
                    repPeakAngularVelocity = angularSpeedDegPerSec
                    repConfidenceSum = confidence
                    repConfidenceSamples = 1
                    phase = if (atBottom && timestampNs - startNs >= config.minPhaseDurationMs * NS_PER_MS) {
                        repBottomEnteredNs = timestampNs
                        CameraBodyweightPhase.BOTTOM
                    } else {
                        CameraBodyweightPhase.DESCENDING
                    }
                }
                return null
            }

            CameraBodyweightPhase.DESCENDING -> {
                recordRepFrame(timestampNs, primaryAngle, secondaryAngle, heightRatio, angularSpeedDegPerSec, confidence)
                if (atBottom) {
                    val elapsedDescentMs = (timestampNs - (repStartNs ?: timestampNs)) / NS_PER_MS
                    if (elapsedDescentMs >= config.minPhaseDurationMs) {
                        repBottomEnteredNs = timestampNs
                        phase = CameraBodyweightPhase.BOTTOM
                    }
                } else if (atTop) {
                    // Returned to top without reaching bottom depth -> partial/twitch, ignore.
                    clearActiveRep()
                    phase = CameraBodyweightPhase.READY
                    lastTopTimestampNs = timestampNs
                }
                return null
            }

            CameraBodyweightPhase.BOTTOM, CameraBodyweightPhase.ASCENDING -> {
                recordRepFrame(timestampNs, primaryAngle, secondaryAngle, heightRatio, angularSpeedDegPerSec, confidence)
                if (atTop) {
                    val startNs = repStartNs ?: timestampNs
                    val turnNs = repTurnaroundNs ?: repBottomEnteredNs ?: ((startNs + timestampNs) / 2L)
                    val durationMs = (timestampNs - startNs) / NS_PER_MS
                    val ascentMs = (timestampNs - turnNs) / NS_PER_MS
                    val descentMs = (turnNs - startNs) / NS_PER_MS
                    val sinceLastRepMs = lastRepEndNs?.let { (timestampNs - it) / NS_PER_MS } ?: Long.MAX_VALUE
                    val enoughExcursion = hasSufficientExcursion(repMinPrimaryAngle, repMinSecondaryAngle)
                    val validTiming = durationMs in config.minRepDurationMs..config.maxRepDurationMs &&
                        descentMs >= config.minPhaseDurationMs &&
                        ascentMs >= config.minPhaseDurationMs &&
                        sinceLastRepMs >= config.minRepIntervalMs &&
                        turnNs > startNs && timestampNs > turnNs

                    val event = if (validTiming && enoughExcursion) {
                        reps++
                        lastRepEndNs = timestampNs
                        lastMotionNs = timestampNs
                        motionAnchorAngle = primaryAngle
                        motionAnchorHeight = heightRatio
                        val avgConf = if (repConfidenceSamples > 0) {
                            (repConfidenceSum / repConfidenceSamples).coerceIn(0.0, 1.0)
                        } else {
                            confidence.coerceIn(0.0, 1.0)
                        }
                        RepEvent(
                            repIndex = reps,
                            startTimestampNs = startNs,
                            turnaroundTimestampNs = turnNs,
                            endTimestampNs = timestampNs,
                            durationMs = durationMs,
                            concentricMs = if (mode == CameraBodyweightMode.CRUNCH) descentMs else ascentMs,
                            eccentricMs = if (mode == CameraBodyweightMode.CRUNCH) ascentMs else descentMs,
                            amplitude = (topPrimaryAngleBaseline - repMinPrimaryAngle).coerceAtLeast(0.0),
                            peakAngularVelocity = repPeakAngularVelocity,
                            confidence = avgConf,
                        )
                    } else {
                        null
                    }
                    clearActiveRep()
                    phase = CameraBodyweightPhase.READY
                    lastTopTimestampNs = timestampNs
                    return event
                } else if (phase == CameraBodyweightPhase.BOTTOM && primaryAngle > repMinPrimaryAngle + ASCENDING_HYSTERESIS_DEG) {
                    phase = CameraBodyweightPhase.ASCENDING
                }
                return null
            }

            CameraBodyweightPhase.AUTO_ENDED -> return null
        }
    }

    private fun recordRepFrame(
        timestampNs: Long,
        primaryAngle: Double,
        secondaryAngle: Double?,
        heightRatio: Double,
        angularSpeedDegPerSec: Double,
        confidence: Double,
    ) {
        if (primaryAngle <= repMinPrimaryAngle) {
            repMinPrimaryAngle = primaryAngle
            repTurnaroundNs = timestampNs
        }
        if (secondaryAngle != null && secondaryAngle < repMinSecondaryAngle) {
            repMinSecondaryAngle = secondaryAngle
        }
        if (heightRatio < repMinHeightRatio) {
            repMinHeightRatio = heightRatio
        }
        if (angularSpeedDegPerSec > repPeakAngularVelocity) {
            repPeakAngularVelocity = angularSpeedDegPerSec
        }
        repConfidenceSum += confidence
        repConfidenceSamples++
    }

    private fun defaultTopPrimaryAngle(): Double = when (mode) {
        CameraBodyweightMode.PUSH_UP -> 165.0
        CameraBodyweightMode.SQUAT, CameraBodyweightMode.LUNGE -> 170.0
        CameraBodyweightMode.CRUNCH -> if (variant == CameraBodyweightVariant.DECLINE_SIT_UP) 155.0 else 135.0
    }

    private fun defaultTopSecondaryAngle(): Double = when (mode) {
        CameraBodyweightMode.CRUNCH -> if (variant == CameraBodyweightVariant.DECLINE_SIT_UP) 105.0 else 85.0
        else -> 170.0
    }

    private fun isAtTop(primaryAngle: Double, secondaryAngle: Double?, heightRatio: Double): Boolean = when (mode) {
        CameraBodyweightMode.PUSH_UP ->
            primaryAngle >= config.pushUpTopElbowMinDeg && heightRatio >= config.pushUpTopHeightRatioMin
        CameraBodyweightMode.SQUAT ->
            primaryAngle >= config.squatTopKneeMinDeg &&
                (secondaryAngle == null || secondaryAngle >= config.squatTopHipMinDeg) &&
                heightRatio >= config.squatTopHeightRatioMin
        CameraBodyweightMode.LUNGE ->
            primaryAngle >= config.lungeTopKneeMinDeg &&
                heightRatio >= config.lungeTopHeightRatioMin
        CameraBodyweightMode.CRUNCH -> {
            val restHipDelta = topPrimaryAngleBaseline - primaryAngle
            val restTorsoDelta = secondaryAngle?.let { topSecondaryAngleBaseline - it } ?: Double.POSITIVE_INFINITY
            restHipDelta <= config.crunchTopReturnToleranceDeg &&
                secondaryAngle != null &&
                secondaryAngle >= crunchStartTiltRange().start &&
                restTorsoDelta <= config.crunchTopReturnToleranceDeg + 2.0 &&
                heightRatio >= config.crunchTopHeightRatioMin
        }
    }

    private fun hasDepartedTop(primaryAngle: Double, heightRatio: Double): Boolean = when (mode) {
        CameraBodyweightMode.PUSH_UP ->
            primaryAngle <= config.pushUpDescentStartElbowDeg || heightRatio <= config.pushUpTopHeightRatioMin - 0.06
        CameraBodyweightMode.SQUAT ->
            primaryAngle <= config.squatDescentStartKneeDeg || heightRatio <= config.squatTopHeightRatioMin - 0.08
        CameraBodyweightMode.LUNGE ->
            primaryAngle <= config.lungeDescentStartKneeDeg || heightRatio <= config.lungeTopHeightRatioMin - 0.06
        CameraBodyweightMode.CRUNCH ->
            (topPrimaryAngleBaseline - primaryAngle) >= config.crunchTopReturnToleranceDeg + 2.0 ||
                heightRatio <= config.crunchTopHeightRatioMin - 0.08
    }

    private fun isAtBottom(primaryAngle: Double, secondaryAngle: Double?, heightRatio: Double): Boolean = when (mode) {
        CameraBodyweightMode.PUSH_UP ->
            primaryAngle <= config.pushUpBottomElbowMaxDeg &&
                heightRatio <= config.pushUpBottomHeightRatioMax
        CameraBodyweightMode.SQUAT ->
            primaryAngle <= config.squatBottomKneeMaxDeg &&
                (secondaryAngle != null && secondaryAngle <= config.squatBottomHipMaxDeg) &&
                heightRatio <= config.squatBottomHeightRatioMax
        CameraBodyweightMode.LUNGE ->
            primaryAngle <= config.lungeBottomKneeMaxDeg &&
                heightRatio <= config.lungeBottomHeightRatioMax
        CameraBodyweightMode.CRUNCH -> {
            val hipDrop = topPrimaryAngleBaseline - primaryAngle
            val torsoRise = secondaryAngle?.let { topSecondaryAngleBaseline - it } ?: 0.0
            hipDrop >= crunchMinHipExcursion() &&
                torsoRise >= crunchMinTorsoRise() &&
                heightRatio <= crunchBottomHeightRatioMax()
        }
    }

    private fun hasSufficientExcursion(minPrimary: Double, minSecondary: Double): Boolean = when (mode) {
        CameraBodyweightMode.PUSH_UP ->
            (topPrimaryAngleBaseline - minPrimary) >= config.pushUpMinExcursionDeg
        CameraBodyweightMode.SQUAT ->
            (topPrimaryAngleBaseline - minPrimary) >= config.squatMinKneeExcursionDeg &&
                (topSecondaryAngleBaseline - minSecondary) >= config.squatMinHipExcursionDeg
        CameraBodyweightMode.LUNGE ->
            (topPrimaryAngleBaseline - minPrimary) >= config.lungeMinKneeExcursionDeg
        CameraBodyweightMode.CRUNCH ->
            (topPrimaryAngleBaseline - minPrimary) >= crunchMinHipExcursion() &&
                (topSecondaryAngleBaseline - minSecondary) >= crunchMinTorsoRise()
    }

    private fun isStartPoseValid(
        obs: SideObservation,
        primaryAngle: Double,
        secondaryAngle: Double?,
        torsoTilt: Double,
    ): Boolean = when (mode) {
        CameraBodyweightMode.PUSH_UP -> {
            val tiltRange = pushUpWorkingTiltRange()
            obs.verticalSpan >= config.minImageVerticalSpan &&
                torsoTilt in tiltRange &&
                primaryAngle >= config.pushUpTopElbowMinDeg &&
                (secondaryAngle == null || secondaryAngle >= config.pushUpMinBodyLineHipDeg)
        }
        CameraBodyweightMode.SQUAT -> {
            obs.uprightVerticalOrder &&
                obs.verticalSpan >= config.minImageVerticalSpan &&
                torsoTilt <= config.squatMaxStandingTorsoTiltDeg &&
                primaryAngle >= config.squatTopKneeMinDeg &&
                (secondaryAngle != null && secondaryAngle >= config.squatTopHipMinDeg)
        }
        CameraBodyweightMode.LUNGE -> {
            obs.uprightVerticalOrder &&
                obs.verticalSpan >= config.minImageVerticalSpan &&
                torsoTilt <= config.lungeMaxStandingTorsoTiltDeg &&
                primaryAngle >= config.lungeTopKneeMinDeg &&
                (secondaryAngle == null || secondaryAngle >= config.lungeTopHipMinDeg)
        }
        CameraBodyweightMode.CRUNCH -> {
            obs.supineStartOrder &&
                obs.verticalSpan >= config.minImageVerticalSpan &&
                torsoTilt in crunchStartTiltRange() &&
                primaryAngle in crunchStartHipRange()
        }
    }

    private fun isWorkingPosturePlausible(
        obs: SideObservation,
        secondaryAngle: Double?,
        torsoTilt: Double,
    ): Boolean = when (mode) {
        CameraBodyweightMode.PUSH_UP -> {
            val tiltRange = pushUpWorkingTiltRange()
            obs.verticalSpan >= -0.02 &&
                torsoTilt in tiltRange &&
                (secondaryAngle == null || secondaryAngle >= config.pushUpMinBodyLineHipDeg - 10.0)
        }
        CameraBodyweightMode.SQUAT -> {
            obs.squatWorkingOrder && torsoTilt <= 65.0
        }
        CameraBodyweightMode.LUNGE -> {
            obs.lungeWorkingOrder && torsoTilt <= 60.0
        }
        CameraBodyweightMode.CRUNCH -> {
            obs.crunchWorkingOrder && torsoTilt in 12.0..142.0
        }
    }

    private fun isPostureExited(
        obs: SideObservation,
        primaryAngle: Double,
        secondaryAngle: Double?,
        torsoTilt: Double,
    ): Boolean = when (mode) {
        CameraBodyweightMode.PUSH_UP -> {
            val stoodUp = torsoTilt < pushUpExitTiltThreshold()
            val handsLiftedAboveShoulders = obs.verticalSpan < -0.02
            val kneltBackToRest = secondaryAngle != null &&
                secondaryAngle < config.pushUpMinBodyLineHipDeg - 10.0 &&
                primaryAngle >= config.pushUpDescentStartElbowDeg
            stoodUp || handsLiftedAboveShoulders || kneltBackToRest
        }
        CameraBodyweightMode.SQUAT -> {
            val notUprightOrLying = !obs.squatWorkingOrder || torsoTilt > 65.0
            val walkedOffStance = stanceAnchorX != null && stanceAnchorY != null &&
                phase == CameraBodyweightPhase.READY &&
                primaryAngle >= config.squatTopKneeMinDeg - 5.0 &&
                hypot(obs.stanceX - stanceAnchorX!!, obs.stanceY - stanceAnchorY!!) > config.squatStanceExitDrift
            notUprightOrLying || walkedOffStance
        }
        CameraBodyweightMode.LUNGE -> {
            val notUprightOrLying = !obs.lungeWorkingOrder || torsoTilt > 60.0
            val walkedOffStance = stanceAnchorX != null && stanceAnchorY != null &&
                phase == CameraBodyweightPhase.READY &&
                primaryAngle >= config.lungeTopKneeMinDeg - 5.0 &&
                hypot(obs.stanceX - stanceAnchorX!!, obs.stanceY - stanceAnchorY!!) > config.lungeStanceExitDrift
            notUprightOrLying || walkedOffStance
        }
        CameraBodyweightMode.CRUNCH -> {
            val stoodUp = obs.uprightVerticalOrder ||
                obs.hipAboveKnee ||
                (torsoTilt < 38.0 && obs.kneeAngleDeg > 150.0)
            val rolledProne = obs.kneeAngleDeg > 152.0 && !obs.kneeAboveHip && torsoTilt >= 45.0
            val shiftedOffMat = stanceAnchorX != null && stanceAnchorY != null &&
                phase == CameraBodyweightPhase.READY &&
                hypot(obs.stanceX - stanceAnchorX!!, obs.stanceY - stanceAnchorY!!) > config.crunchMatExitDrift
            stoodUp || rolledProne || shiftedOffMat
        }
    }

    private fun pushUpWorkingTiltRange(): ClosedFloatingPointRange<Double> = when (variant) {
        CameraBodyweightVariant.INCLINE_PUSH_UP -> 25.0..115.0
        CameraBodyweightVariant.DECLINE_PUSH_UP -> 55.0..145.0
        else -> 45.0..125.0
    }

    private fun pushUpExitTiltThreshold(): Double = when (variant) {
        CameraBodyweightVariant.INCLINE_PUSH_UP -> 18.0
        CameraBodyweightVariant.DECLINE_PUSH_UP -> 40.0
        else -> 35.0
    }

    private fun crunchStartTiltRange(): ClosedFloatingPointRange<Double> = when (variant) {
        CameraBodyweightVariant.DECLINE_SIT_UP -> 70.0..138.0
        else -> 60.0..112.0
    }

    private fun crunchStartHipRange(): ClosedFloatingPointRange<Double> = when (variant) {
        CameraBodyweightVariant.DECLINE_SIT_UP -> 95.0..178.0
        else -> 95.0..162.0
    }

    private fun crunchMinHipExcursion(): Double = when (variant) {
        CameraBodyweightVariant.CRUNCH -> config.crunchMinHipExcursionDeg
        else -> config.sitUpMinHipExcursionDeg
    }

    private fun crunchMinTorsoRise(): Double = when (variant) {
        CameraBodyweightVariant.CRUNCH -> config.crunchMinTorsoRiseDeg
        else -> config.sitUpMinTorsoRiseDeg
    }

    private fun crunchBottomHeightRatioMax(): Double = when (variant) {
        CameraBodyweightVariant.CRUNCH -> config.crunchBottomHeightRatioMax
        else -> config.sitUpBottomHeightRatioMax
    }

    private fun updateWorkingMotion(timestampNs: Long, primaryAngle: Double, heightRatio: Double) {
        val anchorA = motionAnchorAngle
        val anchorH = motionAnchorHeight
        if (anchorA == null || anchorH == null) {
            motionAnchorAngle = primaryAngle
            motionAnchorHeight = heightRatio
            return
        }
        if (abs(primaryAngle - anchorA) >= config.workingMotionAngleDeltaDeg ||
            abs(heightRatio - anchorH) >= config.workingMotionHeightDelta
        ) {
            lastMotionNs = timestampNs
            motionAnchorAngle = primaryAngle
            motionAnchorHeight = heightRatio
        }
    }

    private fun gentlyRefreshTopBaseline(
        primaryAngle: Double,
        secondaryAngle: Double?,
        heightRatio: Double,
        effectiveObs: SideObservation,
        leftObs: SideObservation?,
        rightObs: SideObservation?,
    ) {
        if (heightRatio !in 0.92..1.12) return
        topPrimaryAngleBaseline = topPrimaryAngleBaseline * 0.92 + primaryAngle * 0.08
        if (secondaryAngle != null) {
            topSecondaryAngleBaseline = topSecondaryAngleBaseline * 0.92 + secondaryAngle * 0.08
        }
        if (mode == CameraBodyweightMode.LUNGE && leftObs != null && rightObs != null) {
            if (effectiveObs.verticalSpan >= config.minImageVerticalSpan) {
                leftBaselineSpan = leftBaselineSpan?.let { it * 0.92 + effectiveObs.verticalSpan * 0.08 } ?: effectiveObs.verticalSpan
                rightBaselineSpan = rightBaselineSpan?.let { it * 0.92 + effectiveObs.verticalSpan * 0.08 } ?: effectiveObs.verticalSpan
            }
            return
        }
        leftObs?.takeIf { it.verticalSpan >= config.minImageVerticalSpan }?.let { obs ->
            leftBaselineSpan = leftBaselineSpan?.let { it * 0.92 + obs.verticalSpan * 0.08 } ?: obs.verticalSpan
        }
        rightObs?.takeIf { it.verticalSpan >= config.minImageVerticalSpan }?.let { obs ->
            rightBaselineSpan = rightBaselineSpan?.let { it * 0.92 + obs.verticalSpan * 0.08 } ?: obs.verticalSpan
        }
    }

    private fun resolveBaselineSpan(
        effectiveObs: SideObservation,
        leftObs: SideObservation?,
        rightObs: SideObservation?,
    ): Double? {
        val own = if (effectiveObs.side == CameraBodySide.LEFT) leftBaselineSpan else rightBaselineSpan
        if (own != null) return own
        val other = if (effectiveObs.side == CameraBodySide.LEFT) rightBaselineSpan else leftBaselineSpan
        if (other != null) return other
        if (mode == CameraBodyweightMode.LUNGE && leftObs != null && rightObs != null) {
            return effectiveObs.verticalSpan.takeIf { it >= config.minImageVerticalSpan }
        }
        return (if (effectiveObs.side == CameraBodySide.LEFT) leftObs else rightObs)?.verticalSpan
            ?.takeIf { it >= config.minImageVerticalSpan }
    }

    /**
     * For alternating and split-stance lunges, combines both visible legs into a side-symmetric
     * observation so Left->Right alternation produces a continuous knee flexion and hip-drop signal
     * without losing tracking when the working leg switches.
     */
    private fun resolveEffectiveObservation(
        chosen: SideObservation,
        leftObs: SideObservation?,
        rightObs: SideObservation?,
    ): SideObservation {
        if (mode != CameraBodyweightMode.LUNGE || leftObs == null || rightObs == null) {
            return chosen
        }
        val rearFootElevated = variant == CameraBodyweightVariant.BULGARIAN_SPLIT_SQUAT &&
            abs(leftObs.stanceY - rightObs.stanceY) >= 0.04
        val grounded = if (leftObs.stanceY >= rightObs.stanceY) leftObs else rightObs
        val primaryKnee = if (rearFootElevated) {
            grounded.primaryAngleDeg
        } else {
            min(leftObs.primaryAngleDeg, rightObs.primaryAngleDeg)
        }
        val secondaryHip = if (rearFootElevated) {
            grounded.secondaryAngleDeg
        } else {
            when {
                leftObs.secondaryAngleDeg != null && rightObs.secondaryAngleDeg != null ->
                    min(leftObs.secondaryAngleDeg, rightObs.secondaryAngleDeg)
                else -> leftObs.secondaryAngleDeg ?: rightObs.secondaryAngleDeg
            }
        }
        val midHipX = (leftObs.anchorX + rightObs.anchorX) / 2.0
        val midHipY = (leftObs.anchorY + rightObs.anchorY) / 2.0
        val floorAnkleY = max(leftObs.stanceY, rightObs.stanceY)
        val stanceX = if (rearFootElevated) grounded.stanceX else (leftObs.stanceX + rightObs.stanceX) / 2.0
        val uprightOrder = if (rearFootElevated) {
            grounded.uprightVerticalOrder
        } else {
            leftObs.uprightVerticalOrder && rightObs.uprightVerticalOrder
        }
        return chosen.copy(
            primaryAngleDeg = primaryKnee,
            secondaryAngleDeg = secondaryHip,
            verticalSpan = floorAnkleY - midHipY,
            torsoTiltDeg = (leftObs.torsoTiltDeg + rightObs.torsoTiltDeg) / 2.0,
            anchorX = midHipX,
            anchorY = midHipY,
            stanceX = stanceX,
            stanceY = floorAnkleY,
            uprightVerticalOrder = uprightOrder,
            lungeWorkingOrder = leftObs.lungeWorkingOrder || rightObs.lungeWorkingOrder,
            minConfidence = min(leftObs.minConfidence, rightObs.minConfidence),
            averageConfidence = (leftObs.averageConfidence + rightObs.averageConfidence) / 2.0,
        )
    }

    private fun chooseSide(
        left: SideObservation?,
        right: SideObservation?,
    ): SideObservation? {
        if (left == null && right == null) return null
        if (left != null && right == null) return left
        if (right != null && left == null) return right
        val l = left!!
        val r = right!!
        val current = activeSide ?: return if (l.averageConfidence > r.averageConfidence ||
            (l.averageConfidence == r.averageConfidence && l.minConfidence >= r.minConfidence)
        ) l else r

        val currentObs = if (current == CameraBodySide.LEFT) l else r
        val otherObs = if (current == CameraBodySide.LEFT) r else l

        // Never flip sides mid-rep while the current side remains usable.
        if (phase == CameraBodyweightPhase.DESCENDING || phase == CameraBodyweightPhase.BOTTOM ||
            phase == CameraBodyweightPhase.ASCENDING
        ) {
            return currentObs
        }
        return if (otherObs.averageConfidence > currentObs.averageConfidence + config.sideSwitchMargin) {
            otherObs
        } else {
            currentObs
        }
    }

    private fun extractSideObservation(
        side: CameraBodySide,
        image: List<CameraLandmark>,
        world: List<CameraLandmark>,
    ): SideObservation? {
        val shoulder = if (side == CameraBodySide.LEFT) 11 else 12
        val elbow = if (side == CameraBodySide.LEFT) 13 else 14
        val wrist = if (side == CameraBodySide.LEFT) 15 else 16
        val hip = if (side == CameraBodySide.LEFT) 23 else 24
        val knee = if (side == CameraBodySide.LEFT) 25 else 26
        val ankle = if (side == CameraBodySide.LEFT) 27 else 28

        val required = when (mode) {
            CameraBodyweightMode.PUSH_UP -> intArrayOf(shoulder, elbow, wrist, hip)
            CameraBodyweightMode.SQUAT,
            CameraBodyweightMode.LUNGE,
            CameraBodyweightMode.CRUNCH,
            -> intArrayOf(shoulder, hip, knee, ankle)
        }
        val confidences = DoubleArray(required.size)
        for (idx in required.indices) {
            val conf = jointConfidence(image, world, required[idx])
            if (conf < config.minJointConfidence) return null
            confidences[idx] = conf
        }

        val worldPoints = world.map { PosePoint(it.x, it.y, it.z, 1.0) }
        val torsoTilt = computeTorsoTiltFromVertical(world[shoulder], world[hip]) ?: return null

        return when (mode) {
            CameraBodyweightMode.PUSH_UP -> {
                val elbowAngle = UpperBodyPoseGeometry.angle(worldPoints, shoulder, elbow, wrist) ?: return null
                val kneeVisible = jointConfidence(image, world, knee) >= config.minJointConfidence
                val bodyLineHipAngle = if (kneeVisible) {
                    UpperBodyPoseGeometry.angle(worldPoints, shoulder, hip, knee)
                } else {
                    null
                }
                val verticalSpan = image[wrist].y - image[shoulder].y
                SideObservation(
                    side = side,
                    primaryAngleDeg = elbowAngle,
                    secondaryAngleDeg = bodyLineHipAngle,
                    verticalSpan = verticalSpan,
                    torsoTiltDeg = torsoTilt,
                    anchorX = image[wrist].x,
                    anchorY = image[wrist].y,
                    stanceX = image[wrist].x,
                    stanceY = image[wrist].y,
                    uprightVerticalOrder = false,
                    squatWorkingOrder = false,
                    minConfidence = confidences.min(),
                    averageConfidence = confidences.average(),
                )
            }

            CameraBodyweightMode.SQUAT -> {
                val kneeAngle = UpperBodyPoseGeometry.angle(worldPoints, hip, knee, ankle) ?: return null
                val hipAngle = UpperBodyPoseGeometry.angle(worldPoints, shoulder, hip, knee) ?: return null
                val verticalSpan = image[knee].y - image[hip].y
                val uprightOrder = image[shoulder].y < image[hip].y &&
                    image[hip].y < image[knee].y &&
                    image[knee].y < image[ankle].y
                val workingOrder = image[shoulder].y < image[hip].y &&
                    image[shoulder].y < image[ankle].y &&
                    image[knee].y < image[ankle].y
                SideObservation(
                    side = side,
                    primaryAngleDeg = kneeAngle,
                    secondaryAngleDeg = hipAngle,
                    verticalSpan = verticalSpan,
                    torsoTiltDeg = torsoTilt,
                    anchorX = image[hip].x,
                    anchorY = image[hip].y,
                    stanceX = image[ankle].x,
                    stanceY = image[ankle].y,
                    uprightVerticalOrder = uprightOrder,
                    squatWorkingOrder = workingOrder,
                    minConfidence = confidences.min(),
                    averageConfidence = confidences.average(),
                )
            }

            CameraBodyweightMode.LUNGE -> {
                val kneeAngle = UpperBodyPoseGeometry.angle(worldPoints, hip, knee, ankle) ?: return null
                val hipAngle = UpperBodyPoseGeometry.angle(worldPoints, shoulder, hip, knee) ?: return null
                val verticalSpan = image[ankle].y - image[hip].y
                val uprightOrder = image[shoulder].y < image[hip].y &&
                    image[hip].y < image[knee].y &&
                    image[knee].y < image[ankle].y
                val lungeWorkingOrder = image[shoulder].y < image[hip].y &&
                    image[shoulder].y < image[ankle].y &&
                    image[hip].y < image[ankle].y
                SideObservation(
                    side = side,
                    primaryAngleDeg = kneeAngle,
                    secondaryAngleDeg = hipAngle,
                    verticalSpan = verticalSpan,
                    torsoTiltDeg = torsoTilt,
                    anchorX = image[hip].x,
                    anchorY = image[hip].y,
                    stanceX = image[ankle].x,
                    stanceY = image[ankle].y,
                    uprightVerticalOrder = uprightOrder,
                    squatWorkingOrder = false,
                    lungeWorkingOrder = lungeWorkingOrder,
                    kneeAngleDeg = kneeAngle,
                    minConfidence = confidences.min(),
                    averageConfidence = confidences.average(),
                )
            }

            CameraBodyweightMode.CRUNCH -> {
                val kneeAngle = UpperBodyPoseGeometry.angle(worldPoints, hip, knee, ankle) ?: return null
                val hipAngle = UpperBodyPoseGeometry.angle(worldPoints, shoulder, hip, knee) ?: return null
                val verticalSpan = image[shoulder].y - image[knee].y
                val uprightOrder = image[shoulder].y < image[hip].y &&
                    image[hip].y < image[knee].y &&
                    image[knee].y < image[ankle].y
                val kneeAboveHip = world[knee].y < world[hip].y - 0.03 &&
                    image[knee].y <= image[hip].y + 0.02
                val hipAboveKnee = world[hip].y < world[knee].y - 0.03 &&
                    image[hip].y < image[knee].y - 0.02
                val supineStartOrder = kneeAngle <= config.crunchMaxStartKneeDeg &&
                    kneeAboveHip &&
                    image[knee].y < image[ankle].y
                val crunchWorkingOrder = kneeAngle <= config.crunchMaxStartKneeDeg + 7.0 &&
                    world[knee].y < world[hip].y - 0.02 &&
                    image[knee].y <= image[hip].y + 0.04
                SideObservation(
                    side = side,
                    primaryAngleDeg = hipAngle,
                    secondaryAngleDeg = torsoTilt,
                    verticalSpan = verticalSpan,
                    torsoTiltDeg = torsoTilt,
                    anchorX = image[hip].x,
                    anchorY = image[hip].y,
                    stanceX = image[hip].x,
                    stanceY = image[hip].y,
                    uprightVerticalOrder = uprightOrder,
                    squatWorkingOrder = false,
                    lungeWorkingOrder = false,
                    kneeAngleDeg = kneeAngle,
                    kneeAboveHip = kneeAboveHip,
                    hipAboveKnee = hipAboveKnee,
                    supineStartOrder = supineStartOrder,
                    crunchWorkingOrder = crunchWorkingOrder,
                    minConfidence = confidences.min(),
                    averageConfidence = confidences.average(),
                )
            }
        }
    }

    private fun jointConfidence(
        image: List<CameraLandmark>,
        world: List<CameraLandmark>,
        index: Int,
    ): Double {
        val img = image.getOrNull(index) ?: return 0.0
        val wrd = world.getOrNull(index) ?: return 0.0
        if (img.x !in FRAME_MIN..FRAME_MAX || img.y !in FRAME_MIN..FRAME_MAX) return 0.0
        val imgConf = when {
            img.visibility != null && img.presence != null -> min(img.visibility, img.presence)
            img.visibility != null -> img.visibility
            img.presence != null -> img.presence
            else -> 0.0
        }
        val wrdConf = min(wrd.visibility ?: 1.0, wrd.presence ?: 1.0)
        return min(imgConf, wrdConf)
    }

    private fun computeTorsoTiltFromVertical(
        shoulder: CameraLandmark,
        hip: CameraLandmark,
    ): Double? {
        val dx = shoulder.x - hip.x
        val dz = shoulder.z - hip.z
        // MediaPipe world y increases downward, so dy > 0 means shoulder is above hip.
        val dy = hip.y - shoulder.y
        val horizontal = hypot(dx, dz)
        if (hypot(horizontal, dy) < 1e-4) return null
        return Math.toDegrees(atan2(horizontal, dy))
    }

    private fun triggerAutoEnd(
        reason: CameraAutoEndReason,
        timestampNs: Long,
        notice: CameraBodyweightNotice,
    ) {
        clearActiveRep()
        phase = CameraBodyweightPhase.AUTO_ENDED
        autoEndReason = reason
        autoEndTimestampNs = timestampNs
        lastNotice = notice
    }

    private fun resetStabilization() {
        stabilizeSinceNs = null
        stabilizeMinAngle = Double.POSITIVE_INFINITY
        stabilizeMaxAngle = Double.NEGATIVE_INFINITY
        stabilizeLeftSpans.clear()
        stabilizeRightSpans.clear()
        stabilizePrimaryAngles.clear()
        stabilizeSecondaryAngles.clear()
    }

    private fun clearSmoothing() {
        primaryAngleWindow.clear()
        secondaryAngleWindow.clear()
        heightRatioWindow.clear()
        torsoTiltWindow.clear()
    }

    private fun clearActiveRep() {
        repStartNs = null
        candidateStartNs = null
        repTurnaroundNs = null
        repBottomEnteredNs = null
        repMinPrimaryAngle = 180.0
        repMinSecondaryAngle = 180.0
        repMinHeightRatio = 1.0
        repPeakAngularVelocity = 0.0
        repConfidenceSum = 0.0
        repConfidenceSamples = 0
    }

    private fun pushMedian(window: ArrayDeque<Double>, value: Double): Double {
        window.addLast(value)
        if (window.size > MEDIAN_WINDOW) window.removeFirst()
        return medianOf(window) ?: value
    }

    private fun medianOf(values: Collection<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private data class SideObservation(
        val side: CameraBodySide,
        val primaryAngleDeg: Double,
        val secondaryAngleDeg: Double?,
        val verticalSpan: Double,
        val torsoTiltDeg: Double,
        val anchorX: Double,
        val anchorY: Double,
        val stanceX: Double,
        val stanceY: Double,
        val uprightVerticalOrder: Boolean,
        val squatWorkingOrder: Boolean,
        val lungeWorkingOrder: Boolean = false,
        val kneeAngleDeg: Double = 180.0,
        val kneeAboveHip: Boolean = false,
        val hipAboveKnee: Boolean = false,
        val supineStartOrder: Boolean = false,
        val crunchWorkingOrder: Boolean = false,
        val minConfidence: Double,
        val averageConfidence: Double,
    )

    companion object {
        private const val LANDMARK_COUNT = 33
        private const val NS_PER_MS = 1_000_000L
        private const val MEDIAN_WINDOW = 3
        private const val FRAME_MIN = 0.01
        private const val FRAME_MAX = 0.99
        private const val ASCENDING_HYSTERESIS_DEG = 10.0
        private const val POSTURE_EXIT_CANCEL_REP_MS = 300L

        /** Default inactivity wait when cooperating with [SetEndGate]. */
        const val DEFAULT_SILENCE_WAIT_NS = 3_000_000_000L

        val supportedExerciseIds: Set<String> = CameraBodyweightVariant.entries.map { it.exerciseId }.toSet()

        fun variantFor(exerciseId: String): CameraBodyweightVariant? =
            CameraBodyweightVariant.fromExerciseId(exerciseId)

        fun isSupported(exerciseId: String): Boolean = variantFor(exerciseId) != null

        fun forExercise(
            exerciseId: String,
            config: CameraBodyweightConfig = CameraBodyweightConfig(),
        ): CameraBodyweightRepCounter? = variantFor(exerciseId)?.let { CameraBodyweightRepCounter(it, config) }
    }
}
