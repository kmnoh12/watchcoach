package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener2
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import dev.kyungmin.watchcoach.core.EmulatorBridgeClient
import dev.kyungmin.watchcoach.core.SensorCaptureFormat
import dev.kyungmin.watchcoach.core.SensorCaptureRecord
import dev.kyungmin.watchcoach.core.SensorSample
import dev.kyungmin.watchcoach.core.ExerciseTrackingProfiles
import dev.kyungmin.watchcoach.core.ForearmRotationRepDetector
import dev.kyungmin.watchcoach.core.ProfiledMotionRepDetector
import dev.kyungmin.watchcoach.core.StartPoseGateConfig
import dev.kyungmin.watchcoach.core.StartPoseStabilityGate
import dev.kyungmin.watchcoach.core.TrackingSignal
import dev.kyungmin.watchcoach.core.TrackingMode
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.WireCodec
import dev.kyungmin.watchcoach.core.WireMessages
import dev.kyungmin.watchcoach.core.WatchCoachEventMarker
import dev.kyungmin.watchcoach.core.WatchCoachEventTrace
import dev.kyungmin.watchcoach.core.PersonalCalibrationBuilder
import dev.kyungmin.watchcoach.core.PersonalCalibrationProfileCodec
import kotlin.math.sqrt
import java.io.File
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import android.util.Log
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID

/**
 * Owns the watch workout runtime. MainActivity only renders the state
 * broadcast by this service; sensors and timers must survive a round-display
 * transition or screen-off event.
 */
class WearWorkoutService : Service(), SensorEventListener2 {
    private enum class CalibrationStage {
        BASELINE,
        CONTROLLED_REPS,
    }

    private val handler = Handler(Looper.getMainLooper())
    private val emulatorBridge = EmulatorBridgeClient { _, _ -> }
    private lateinit var sensorManager: SensorManager
    private var accelerometer: Sensor? = null
    private var gyroscope: Sensor? = null
    private var heartRateSensor: Sensor? = null
    private var registeredHeartPeriod: Int? = null

    private data class MotionEvent(val type: Int, val timestampNs: Long, val accuracy: Int, val values: FloatArray)
    private var batchMotion = false
    private var motionRegistrationNs = 0L
    private val motionOrder = dev.kyungmin.watchcoach.core.MotionBatchOrder<MotionEvent>()
    private val motionRate = dev.kyungmin.watchcoach.core.MotionRateNormalizer()
    private val motionDrain = Runnable { drainMotion() }
    private var flushingMotion = false
    private val flushedMotionSensors = mutableSetOf<Int>()
    private val deferredWorkCommands = java.util.ArrayDeque<Triple<Intent, Int, Int>>()
    private val finishMotionFlush = Runnable { finishMotionFlush() }

    private val calibrationCameraState by lazy { CalibrationWatchStateStore(this) }
    private var paired = false
    private var running = false
    private var resting = false
    private var countingPaused = false
    private var countingResetAfterNs = 0L
    /** Set edits inside the current recording, so the phone's replay skips what the watch skipped. The open one ends with the recording. */
    private val countingExclusions = mutableListOf<dev.kyungmin.watchcoach.core.CountingExclusion>()
    private var countingExcludedAfterNs: Long? = null
    /** The editor interrupted a set that already had a rep; its quiet wait restarts when counting does. */
    private var setEndHeld = false
    private var editStatus = ""
    private var paused = false
    private var pausedRestRemainingMs = 0L
    private var lastPhoneHeartbeatAtMs = 0L
    private val recordState by lazy { WatchRecordState(this) }
    private var sessionId = ""
    private var exerciseId = ""
    private var exerciseName = ""
    private var setIndex = 0
    private var setId = ""
    private var attemptId = ""
    private val dataCleanupInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private val setEndGate = dev.kyungmin.watchcoach.core.SetEndGate()
    private val postTargetGuard = dev.kyungmin.watchcoach.core.PostTargetTempoGuard()
    private var learnedRepWaitNs = 3_000_000_000L
    /** Silence that ends a set: 7 s while reps are still owed (a heavy set pausing mid-way), the usual 3 s once the target is met. */
    private fun setEndWaitNs() = if (activeDetector == null && profiledMotionDetector?.rackSettled == true) 0L else dev.kyungmin.watchcoach.core.SetEndGate.waitNs(shownCount(), targetReps,
        if (activeDetector != null) learnedRepWaitNs else 3_000_000_000L)
    /** The count the wrist shows, with the phone's and the wrist's corrections: what the lifter compares with the target. */
    private fun shownCount(measured: Int = reps): Int = (measured + repAdjustment).coerceIn(0, 9_999).let {
        WristCount(this).get(sessionId, setId, attemptId, it) ?: it
    }
    private fun targetReached() = targetReps > 0 && shownCount() >= targetReps

    // After process loss only fresh sensor time can establish quiet, until the next accepted rep.
    private var recoveryQuiet: StartPoseStabilityGate? = null

    private fun observeRecoveryQuiet(sample: SensorSample): Boolean {
        val quiet = recoveryQuiet ?: return true
        if (!setEndGate.armed) setEndGate.resumeAt(sample.timestampNs)
        return quiet.observe(sample, lastAccelerometerNs, lastAccelerometerAccuracy).ready
    }

    // A sensor that goes quiet is not a still wrist. Times of delivery are uptime, so a sleeping CPU never counts as silence.
    private var motionListeningSinceMs = 0L
    private var accelerometerHeardMs = 0L
    private var gyroscopeHeardMs = 0L
    private var lastAccelerationSampleNs = 0L
    private var lastRotationSampleNs = 0L
    private var motionRetries = 0
    private var sensorLost = false

    private fun resetMotionWatch() {
        motionListeningSinceMs = 0L; accelerometerHeardMs = 0L; gyroscopeHeardMs = 0L
        lastAccelerationSampleNs = 0L; lastRotationSampleNs = 0L
        motionRetries = 0; sensorLost = false
    }

    /** Both sensors have been heard in this set and one of them is missing now. */
    private fun motionInterrupted() = minOf(accelerometerHeardMs, gyroscopeHeardMs).let {
        maxOf(accelerometerHeardMs, gyroscopeHeardMs) > 0L && android.os.SystemClock.uptimeMillis() - it > MOTION_GAP_MS
    }

    private fun noteMotion(acceleration: Boolean, timestampNs: Long) {
        val previousNs = if (acceleration) lastAccelerationSampleNs else lastRotationSampleNs
        // Samples that are only late keep their spacing; a hole means unseen time, which is not quiet time.
        if (previousNs > 0L && timestampNs - previousNs > MOTION_GAP_MS * 1_000_000L && setEndGate.armed)
            setEndGate.resumeAt(timestampNs)
        val now = android.os.SystemClock.uptimeMillis()
        if (acceleration) { lastAccelerationSampleNs = timestampNs; accelerometerHeardMs = now }
        else { lastRotationSampleNs = timestampNs; gyroscopeHeardMs = now }
        if (sensorLost && minOf(accelerometerHeardMs, gyroscopeHeardMs) >= motionListeningSinceMs) {
            sensorLost = false
            broadcastState(force = true)
        }
    }

    /** Runs on the phone watchdog's existing tick, so it adds no wake-up of its own. */
    private fun recoverSilentMotion() {
        if (isEmulator || motionListeningSinceMs == 0L || !running || paused || captureRecoveryError != null ||
            calibrationStage != null || trackingProfile.mode == TrackingMode.MANUAL_REQUIRED ||
            dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) != dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT) return
        val heard = maxOf(minOf(accelerometerHeardMs, gyroscopeHeardMs), motionListeningSinceMs)
        if (android.os.SystemClock.uptimeMillis() - heard < MOTION_SILENT_MS) return
        if (!sensorLost) {
            sensorLost = true
            LocalExitDiagnostics.event("motion-silent", sessionId, currentPhase(), lastCaptureTimestampNs)
            broadcastState(force = true)
        }
        if (motionRetries >= MAX_MOTION_RETRIES) return
        motionRetries += 1
        Log.w(TAG, "motion sensor silent, registering again attempt=$motionRetries session=$sessionId set=$setIndex reps=$reps")
        // Android ignores a second registration of a live listener, so let go of it first.
        unregisterMotionSensors()
        registerSensors()
    }

    private fun scheduleArmedEnd() {
        if (recoveryQuiet == null && setEndGate.armed && calibrationStage == null &&
            dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) == dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT &&
            !handler.hasCallbacks(setEndTicker)) handler.postDelayed(setEndTicker, 100L)
    }

    private val setEndTicker: Runnable = object : Runnable {
        override fun run() {
            if (recoveryQuiet != null || !setEndGate.armed || calibrationStage != null ||
                dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) != dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT) return
            if (running && measurementReady && !flushingMotion &&
                trackingProfile.mode != TrackingMode.MANUAL_REQUIRED && !paused && !countingPaused) {
                // A stillness deadline cannot race ahead of motion still inside the hardware FIFO.
                val nowNs = android.os.SystemClock.elapsedRealtimeNanos() - if (batchMotion) motionOrder.waitNs(MOTION_DELIVERY_NS) else 0L
                val candidate = forearmRotationDetector?.candidateStartNs ?: profiledMotionDetector?.setEndCandidateNs(nowNs, targetReached())
                val lastMotion = forearmRotationDetector?.lastMotionNs ?: profiledMotionDetector?.setEndMotionNs(targetReached())
                if (!motionInterrupted() && setEndGate.shouldEnd(nowNs, candidate,
                        profiledMotionDetector?.maximumCycleNs ?: (trackingProfile.maximumRepMs * 1_000_000L),
                        setEndWaitNs(), lastMotion)) {
                    try { completeSet() } catch (error: Exception) { runtimeFailure("set-timer", error) }
                }
            }
            if (!serviceDestroyed && running && !paused && trackingProfile.mode != TrackingMode.MANUAL_REQUIRED)
                handler.postDelayed(this, 100L)
        }
    }
    private var targetReps = 10
    private var trackingProfile = ExerciseTrackingProfiles.resolve("", "")
    private var forearmRotationDetector: ForearmRotationRepDetector? = null
    private var profiledMotionDetector: ProfiledMotionRepDetector? = null
    private var weightKg: Double? = null
    private var weightUnit = WeightUnit.KG
    private var previousWeightUnit = WeightUnit.KG
    private var restSeconds = 60
    private var phoneRev = 0L
    private var mySeq = 0L
    private var heldRest: Intent? = null   // the phone's state that an unanswered rest change on the wrist kept out
    private var restEndAtMs = 0L
    private var reps = 0
    /** When the latest rep of [lastRepSet] was counted: its completion happened then, not when the quiet ran out. */
    private var lastRepAtMs = 0L
    private var lastRepSet = ""
    /** Reps already counted in [reps] whose haptic/display announcement is still waiting on cueDelayMs. */
    private var heldBackReps = 0
    private fun announcedReps(): Int = (reps - heldBackReps).coerceAtLeast(0)
    private var repAdjustment = 0
    private var targetPassedUnannounced = false   // the target was among reps recognised late; the next cue says so
    private var lastSetReps = -1
    /** What is saved for the set just finished, for the rest screen's edits; -1 and false while the watch does not know. */
    private var doneReps = -1
    private var doneWeightKg: Double? = null
    private var doneWeightKnown = false
    private var doneSession = ""
    /** The set the rest after it leads to; a rest leading elsewhere follows another set. */
    private var doneNext = ""
    /** The finished set those saved values belong to, as the phone named it; empty with an older phone. */
    private var doneSetId = ""
    private var doneAttemptId = ""

    private fun noteDone(reps: Int, weightKnown: Boolean, weight: Double?) {
        doneReps = reps; doneWeightKnown = weightKnown; doneWeightKg = weight; doneSession = sessionId; doneNext = ""
        doneSetId = setId; doneAttemptId = attemptId
    }
    private fun forgetDone() { doneReps = -1; doneWeightKnown = false; doneWeightKg = null; doneNext = ""; doneSetId = ""; doneAttemptId = "" }

    /** An edit of this rest's screen that the phone has not answered yet: its older values must not undo it. */
    private fun unansweredEdit(which: String, reps: Boolean) = workoutControls.pending().any {
        it.action == dev.kyungmin.watchcoach.core.WatchWorkoutAction.EDIT_SET && it.sessionId == sessionId && it.setId == setId &&
            it.attemptId == attemptId && it.which == which && (if (reps) it.reps >= 0 else it.weightKg != null)
    }

    private fun unansweredTarget(reps: Boolean) = unansweredEdit("NEXT", reps) || unansweredEdit("CURRENT", reps)

    /** The phone's saved values of the finished set win over the watch's own. */
    private fun applySavedDone(intent: Intent) {
        val reps = intent.getIntExtra("lastSetReps", -1)
        if (reps < 0) return
        // Also another set's values: an older phone does not send the weight, which must not stay from before.
        if (doneSession != sessionId || doneNext.isNotEmpty() && doneNext != "$setId|$attemptId") forgetDone()
        doneSession = sessionId; doneNext = "$setId|$attemptId"
        doneSetId = intent.getStringExtra("lastSetId").orEmpty()
        doneAttemptId = intent.getStringExtra("lastSetAttemptId").orEmpty()
        if (!unansweredEdit("PREVIOUS", reps = true)) doneReps = reps
        val weight = intent.getStringExtra("lastSetWeight") ?: return
        if (!unansweredEdit("PREVIOUS", reps = false)) { doneWeightKg = weight.toDoubleOrNull(); doneWeightKnown = true }
    }
    private var heartRate = 0
    private var lastPeakAtMs = 0L
    private var lastStateAtMs = 0L
    private var lastUiBroadcastAtMs = 0L
    private var sensorEventCount = 0
    private var uiBroadcastCount = 0
    private var liveStateCount = 0
    private var maxObservedOutboundQueue = 0
    private var lastCaptureTimestampNs = 0L
    private val lastAccel = FloatArray(3)
    private var lastAccelerometerNs: Long? = null
    private var lastAccelerometerAccuracy: Int? = null
    private var lastHeartRateNs: Long? = null
    private var lastValidHeartRateNs: Long? = null
    private val heartGuard = dev.kyungmin.watchcoach.core.HeartRateGuard()
    private val setHeartDiag = HeartRateDiagnostics()
    private val sessionHeartDiag = HeartRateDiagnostics()
    private var lastHeartSentNs = 0L
    private var lastHeartSentPhase = ""
    private val captureRecords = ArrayList<SensorCaptureRecord>(CAPTURE_CHUNK_SAMPLES)
    private val captureChunkFiles = mutableListOf<File>()
    private var captureSegmentId = ""
    private var captureBootCount: Int? = null
    private var sensorClockNeedsCheck = false
    private var captureAttemptInterrupted = false
    private var captureRecoveryError: String? = null
    private var captureSampleCount = 0
    private var captureChunkIndex = 0
    private var finalizingCaptureId: String? = null
    private var captureLimitLogged = false
    private var restTicker: Runnable? = null
    private val restWake by lazy {
        RestDeadlineWake(getSystemService(android.app.AlarmManager::class.java),
            getSystemService(android.os.PowerManager::class.java), handler)
    }
    private var restMaySleep = false
    private var lastRestCueSecond = -1L
    private var phoneWatchdog: Runnable? = null
    private var calibrationStage: CalibrationStage? = null
    private var measurementReady = false
    private var measurementArmed = false
    private var startPoseGate: StartPoseStabilityGate? = null
    private val preparationPrimeSamples = ArrayDeque<SensorSample>()
    /** How long the wrist has been held still so far (calibration countdown on the watch screen). */
    private var preparationHoldMs = 0L
    private val capturePrefs by lazy { getSharedPreferences(CAPTURE_PREFS, MODE_PRIVATE) }
    private val captureSendInFlight = mutableSetOf<String>()
    private val outboundSequence = AtomicLong()
    private val outboundQueue = PriorityBlockingQueue<Runnable>()
    private val outboundExecutor = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        outboundQueue,
        { runnable -> Thread(runnable, "watchcoach-watch-outbound").apply { isDaemon = true } },
    )
    private val captureTransferExecutor = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(4),
        { runnable -> Thread(runnable, "watchcoach-capture-upload").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )
    private data class PendingChunkWrite(
        val file: File,
        val records: List<SensorCaptureRecord>,
        val journalStateJson: String,
    )
    private data class PersistenceRequest(
        val chunk: PendingChunkWrite?,
        val stateJson: String,
        val commandRevision: Long,
        val appliedCommand: String,
    )
    private val persistenceExecutor = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue(),
        { runnable -> Thread(runnable, "watchcoach-persistence").apply { isDaemon = true } },
    )
    private val persistenceLock = Any()
    private val pendingPersistenceTasks = java.util.concurrent.atomic.AtomicInteger(0)
    private val failedAsyncChunks = ArrayList<PendingChunkWrite>()
    private var asyncRuntimeDirty = false
    @Volatile private var serviceDestroyed = false
    private val runtimePrefs by lazy { getSharedPreferences("workout-runtime", MODE_PRIVATE) }
    // This lifter's return timing per exercise and counter version, so rep 1 of the next set buzzes on their beat.
    private val cueTimingPrefs by lazy { getSharedPreferences("cue-timing", MODE_PRIVATE) }
    private var savedCueTiming: String? = null
    private fun cueTimingKey() = "${trackingProfile.exerciseId}|${trackingProfile.id}"
    private fun cueSeed(): dev.kyungmin.watchcoach.core.CueTiming? = runCatching {
        dev.kyungmin.watchcoach.core.CueTiming.decode(cueTimingPrefs.getString(cueTimingKey(), null))
    }.getOrNull()
    private fun rememberCueTiming() {
        val text = runCatching { profiledMotionDetector?.cueTiming?.encode() }.getOrNull() ?: return
        val key = cueTimingKey()
        if (savedCueTiming == "$key=$text") return
        savedCueTiming = "$key=$text"
        cueTimingPrefs.edit().putString(key, text).apply()
    }
    private var pendingCompletion: String? = null
    private var lastAppliedCommand = ""
    private var lastCommandRevision = 0L
    private val completionBackoff = DeliveryBackoff()
    private val pendingDeliveryKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val completionRetry = Runnable { replayCompletion() }
    private var holdExercise = false
    private var holdTargetSeconds = 30
    private var holdClockValue = -1L
    private fun holdElapsed() = if (holdClockValue < 0) -1L else
        (if (setClockPaused) holdClockValue else System.currentTimeMillis() - holdClockValue).coerceAtLeast(0)
    private var setClockValue = -1L
    private var setClockTotal = 1L
    private var setClockPaused = false
    private var setClockKey = ""
    private var setClockWarned = false
    private var setClockFinished = false
    private fun setClockRemaining() = if (setClockValue < 0) -1L else
        (if (setClockPaused) setClockValue else setClockValue - System.currentTimeMillis()).coerceAtLeast(0)
    private val setClockTicker = Runnable {
        if (setClockActive() && !setClockFinished) {
            val left = setClockRemaining()
            if (holdExercise) {
                if (holdElapsed() >= holdTargetSeconds * 1_000L) {
                    setClockFinished = true
                    vibrateSetClock()
                    enqueueCheckpoint()
                }
            } else if (left == 0L || left in 1..5000 && !setClockWarned) {
                if (left == 0L) setClockFinished = true else setClockWarned = true
                vibrateSetClock()
                enqueueCheckpoint()
            }
            broadcastState(force = true)
            scheduleSetClockTicker()
            if (setClockFinished) expectPhone()
        }
    }

    private fun setClockActive() = !serviceDestroyed && !paused && !setClockPaused &&
        (running || unilateralProgress?.stage == dev.kyungmin.watchcoach.core.UnilateralStage.OTHER_SIDE_WORKING)

    private fun scheduleSetClockTicker() {
        handler.removeCallbacks(setClockTicker)
        if (!setClockActive() || setClockFinished) return
        val delay = when {
            holdExercise && holdClockValue >= 0L -> holdTargetSeconds * 1_000L - holdElapsed()
            !holdExercise && setClockValue >= 0L -> setClockRemaining() - if (setClockWarned) 0L else 5_000L
            else -> return
        }
        handler.postDelayed(setClockTicker, delay.coerceAtLeast(0L))
    }
    private fun vibrateSetClock() {
        val vibrator = getSystemService(android.os.Vibrator::class.java)
        vibrator?.vibrate(android.os.VibrationEffect.createOneShot(120, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
    }
    private fun applySetClock(intent: Intent, type: String) {
        if (type !in MUTATING_COMMANDS) return
        if (!holdExercise && type == "REST" && setClockValue >= 0 && !setClockFinished && !setClockPaused && setClockRemaining() == 0L) {
            setClockFinished = true; vibrateSetClock()
        }
        if (!intent.hasExtra("setClockValue") && type in setOf("PAUSE", "RESUME")) {
            if (holdExercise && holdClockValue >= 0) {
                if (type == "PAUSE" && !setClockPaused) { holdClockValue = holdElapsed(); setClockPaused = true }
                else if (type == "RESUME" && setClockPaused) { holdClockValue = System.currentTimeMillis() - holdClockValue; setClockPaused = false }
            }
            if (type == "PAUSE" && setClockValue >= 0 && !setClockPaused) {
                setClockValue = setClockRemaining(); setClockPaused = true
            } else if (type == "RESUME" && setClockValue >= 0 && setClockPaused) {
                setClockValue += System.currentTimeMillis(); setClockPaused = false
            }
            return
        }
        val key = listOf(intent.getStringExtra("session"), intent.getStringExtra("setId"), intent.getStringExtra("attemptId")).joinToString(":")
        if (key != setClockKey) { setClockKey = key; setClockWarned = false; setClockFinished = false }
        holdExercise = intent.getBooleanExtra("holdExercise", false)
        holdTargetSeconds = intent.getIntExtra("holdTargetSeconds", 30)
        holdClockValue = intent.getLongExtra("holdClockValue", -1L)
        setClockValue = intent.getLongExtra("setClockValue", -1L)
        setClockTotal = intent.getLongExtra("setClockTotal", 1L).coerceAtLeast(1)
        setClockPaused = intent.getBooleanExtra("setClockPaused", false)
    }

    private var unilateralProgress: dev.kyungmin.watchcoach.core.UnilateralProgress? = null
    /** The set whose end this service already announced with the long pattern; the screen must not buzz over it. */
    private var setEndCueKey = ""
    private val manualOutbox by lazy { ManualSetOutbox(this) }
    private val patternProfiles by lazy { PatternProfileStore(this) }
    private var patternShadowCommandId = ""
    private var frozenShadow: FrozenPatternProfile? = null
    private var shadowDetector: dev.kyungmin.watchcoach.core.ReviewedPatternDetector? = null
    private var shadowUseConfirmed = false
    private var shadowCount = 0
    private var shadowInterrupted = false
    private var shadowSampleCalls = 0L
    private val shadowProcessingHistogram = LongArray(64)
    private val shadowEvents = mutableListOf<dev.kyungmin.watchcoach.core.PatternTrialEvent>()
    private var patternBinding = ""
    private var patternWearing = ""
    /** Watch X sign toward the hand for this attempt; frozen with the attempt so the phone replays the same press direction. */
    private var forearmHandwardX = dev.kyungmin.watchcoach.core.ForearmAxis.DEFAULT_HANDWARD_X
    private var startWristContext = ""
    private var startWristDeviceId = ""
    private var startDirectionSnapshot = ""
    private var startDirectionStatus = "UNCONFIRMED"
    private var countingStartNs: Long? = null
    private var hangReference: dev.kyungmin.watchcoach.core.HangReference? = null
    private var firstSideActiveMs = 0L
    private var firstSideActiveSinceMs: Long? = null
    private fun freezeFirstSideClock() {
        firstSideActiveSinceMs?.let { firstSideActiveMs += (android.os.SystemClock.elapsedRealtime() - it).coerceAtLeast(0) }
        firstSideActiveSinceMs = null
    }
    private var tempoSettings = ""
    private var tempoMuted = false
    private var tempoHint = ""
    private var lastTempoAlertNs = 0L
    private var tempoPolicy = dev.kyungmin.watchcoach.core.TempoFeedbackPolicy()
    private var patternSelectionMode = ""
    private var frozenActive: FrozenPatternProfile? = null
    private var activeDetector: dev.kyungmin.watchcoach.core.ReviewedPatternDetector? = null
    private var disableUseConfirmed = false
    private var activeSampleCalls = 0
    private var activeUseConfirmed = false
    private var activeInterrupted = false
    private val manualRetry = Runnable { replayManualSets() }
    private val workoutControls by lazy { WatchWorkoutOutbox(this) }
    private val workoutControlRetry = Runnable { replayWorkoutControls() }
    private val captureBackoff = DeliveryBackoff()
    private val pendingCaptureRetry = Runnable { retryPendingCaptures() }

    private var startupFailed = false
    // Newest start request this instance has seen; stops are only valid against it.
    private var lastStartId = 0
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(WatchLanguage.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        try { createRuntime() } catch (error: RuntimeException) {
            startupFailed = true
            LocalExitDiagnostics.event("service-start-failed", sessionId, currentPhase(), lastCaptureTimestampNs, error)
            // Never claim a healthy owner after an FGS/permission/sensor startup failure. onCreate has no startId
            // and a bare stopSelf() here would drop the queued foreground start, so onStartCommand does the stop.
        }
    }
    private fun createRuntime() {
        serviceDestroyed = false
        createNotificationChannel()
        // Answer the foreground deadline before sensor discovery, recovery, storage or transport work.
        enterForeground()
        sensorManager = getSystemService(SensorManager::class.java)
        accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        heartRateSensor = sensorManager.getDefaultSensor(Sensor.TYPE_HEART_RATE)
        if (isEmulator) emulatorBridge.start()
        restoreRuntime()
        retryDataCleanup()
        writeStorageReport()
        startPhoneWatchdog()
        retryPendingCaptures()
        broadcastState(force = true)
        if (pendingCompletion != null || away.unanswered()) replayCompletion()
        replayManualSets()
        replayWorkoutControls()
        expectPhone()
    }

    private fun enterForeground() {
        // Physical workouts must not also opt into dataSync's background time budget.
        // The generic emulator has no health runtime permissions and uses its labeled dataSync lane.
        if (isEmulator || Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                if (isEmulator) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH,
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A foreground request can reach this same instance after an idle stop but before onDestroy, so onCreate
        // alone cannot answer it. Android kills the app when any such request goes unanswered.
        lastStartId = startId
        try { enterForeground() } catch (error: RuntimeException) {
            LocalExitDiagnostics.event("fgs-promote-refused", sessionId, currentPhase(), lastCaptureTimestampNs, error)
            // Leave durable state untouched and let the sender retry; an unpromoted owner must not run sensors
            // or acknowledge a command as applied. In particular, do not return START_STICKY and retry forever.
            stopRuntimeService(startId)
            return START_NOT_STICKY
        }
        if (startupFailed) {
            stopRuntimeService(startId)
            return START_NOT_STICKY
        }
        if (phoneWatchdog == null) startPhoneWatchdog()
        val type = intent?.getStringExtra(EXTRA_COMMAND)
        if (intent != null && running && batchMotion && type in MOTION_BOUNDARY_COMMANDS) {
            deferredWorkCommands.add(Triple(Intent(intent), flags, startId))
            if (!flushingMotion) {
                flushingMotion = true
                flushedMotionSensors.clear()
                if (runCatching { sensorManager.flush(this) }.getOrDefault(false))
                    handler.postDelayed(finishMotionFlush, MOTION_FLUSH_TIMEOUT_MS)
                else finishMotionFlush()
            }
            return restartMode()
        }
        return applyRuntimeCommand(intent, flags, startId)
    }

    private fun applyRuntimeCommand(intent: Intent?, flags: Int, startId: Int): Int =
        try { handleStartCommand(intent, flags, startId) }
        catch (error: Exception) {
            LocalExitDiagnostics.event("command-deferred", sessionId, currentPhase(), lastCaptureTimestampNs, error)
            Log.e(TAG, "Command deferred; no application acknowledgement", error)
            restartMode()
        }

    private fun handleStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = intent?.getStringExtra(EXTRA_COMMAND)
        if (away.active && intent != null && type in FOLLOWS_PHONE && intent.getStringExtra("session") == sessionId) {
            markPhoneAlive()
            if (!away.caughtUp(sessionId, countingAway())) {
                // The phone has everything and is at another set. One that waits here for a tap, or that nobody is doing
                // any more, would keep it out forever: it ends as counted.
                if (away.caughtUp(sessionId, false) && (!running ||
                    System.currentTimeMillis() - maxOf(away.steppedAtMs, lastRepAtMs) > ABANDONED_SET_MS)) endWaitingSet()
                // Sent before the phone knew what was done here: it would take the watch back.
                acknowledgeCommand(intent, "WAITING_COMPLETION")
                replayCompletion()
                return restartMode()
            }
            phoneRev = 0; heldRest = null
            if (intent.hasExtra("restRev")) mySeq = intent.getLongExtra("watchRestSeq", 0)
        }
        if (intent != null && type in setOf("REST", "SYNC") && (intent.hasExtra("restRev") || phoneRev > 0)) {
            val sameSession = intent.getStringExtra("session") == sessionId
            val rev = intent.getLongExtra("restRev", 0)
            if (sameSession && rev <= phoneRev) {
                // A display preference can change without a new rest deadline.
                if (rev == phoneRev && applyDisplayWithoutChangingRest(intent)) return restartMode()
                markPhoneAlive(); acknowledgeCommand(intent, "DUPLICATE"); return restartMode()
            }
            // The watch keeps its own newer rest adjustment only while it is actually resting. Mid-set the phone's
            // committed rest must be obeyed, or a finished set keeps counting on the wrist with no rest timer.
            val holdingOwnRest = resting || paused && pausedRestRemainingMs > 0L
            if (sameSession && holdingOwnRest && intent.getLongExtra("watchRestSeq", 0) < mySeq && !workoutControls.restRefused(sessionId, mySeq)) {
                phoneRev = rev; heldRest = Intent(intent)
                if (applyDisplayWithoutChangingRest(intent)) return restartMode()
                if (!checkpoint()) {
                    runtimeFailure("command-checkpoint", java.io.IOException("Rest revision checkpoint failed"))
                    return restartMode()
                }
                markPhoneAlive(); acknowledgeCommand(intent, "APPLIED"); return restartMode()
            }
            heldRest = null
        }
        if (type in MUTATING_COMMANDS && intent != null) {
            val rejected = commandStatus(intent)
            if (rejected != null) {
                if (rejected == "DUPLICATE") markPhoneAlive()
                acknowledgeCommand(intent, rejected)
                if (rejected == "WAITING_COMPLETION") { replayCompletion(); replayManualSets() }
                val mode = restartMode()
                if (mode == START_NOT_STICKY) stopRuntimeService(startId)
                return mode
            }
            if (captureRecoveryError != null && !recoverCaptureChunks(captureSampleCount.takeIf { it > 0 || captureChunkFiles.isEmpty() })) {
                val replacement = type in setOf("START", "SET", "REST", "SYNC") &&
                    (intent.getStringExtra("session") != sessionId || intent.getStringExtra("exerciseId") != exerciseId || !sameSet(intent))
                if (replacement || type in setOf("STOP", "END", "COMPLETE")) {
                    if (!quarantineIncompleteCapture()) { acknowledgeCommand(intent, "CAPTURE_RECOVERY_REQUIRED"); return restartMode() }
                } else {
                    acknowledgeCommand(intent, "CAPTURE_RECOVERY_REQUIRED")
                    if (pendingCompletion != null) replayCompletion()
                    broadcastState(force = true)
                    return restartMode()
                }
            }
            val incoming = intent.getStringExtra("session").orEmpty()
            if (sessionId.isNotBlank() && incoming != sessionId) {
                val saved = runCatching {
                    completeCountedSet()
                    closeAway()
                    check(checkpoint())
                    if (captureSampleCount > 0) {
                        val capture = saveCapture()
                        check(captureSampleCount == 0 || capture != null) { "Previous session capture could not be saved" }
                        capture?.let(::sendCaptureToPhone); resetCaptureBuffer(deleteChunks = true)
                    }
                    closeSessionId(sessionId)
                    replayCompletion() // The phone files a last undelivered count under the finished workout.
                    pendingCompletion = null // Explicit replacement closes the old session after preserving its raw capture.
                }
                if (saved.isFailure) { Log.e(TAG, "Session switch deferred; original capture retained", saved.exceptionOrNull()); return restartMode() }
            }
        }
        val applied = runCatching {
        if (intent != null) applySetClock(intent, type.orEmpty())
        if (type in MUTATING_COMMANDS && intent != null) {
            if (intent.getStringExtra("session") != sessionId) { phoneRev = 0; mySeq = 0; reopenSessionId(intent.getStringExtra("session").orEmpty()) }
            if (intent.hasExtra("restRev")) {
                phoneRev = maxOf(phoneRev, intent.getLongExtra("restRev", 0))
                mySeq = maxOf(mySeq, intent.getLongExtra("watchRestSeq", 0))
            }
        }
        if (intent != null && type in setOf("START", "SET", "REST", "SYNC")) applyWorkoutDisplay(intent)
        when (type) {
            "SET_RECORD" -> {
                recordState.receive(intent?.getStringExtra("payload").orEmpty())?.let {
                    broadcastState(force = true)
                }
            }
            "WORKOUT_CONTROL_SUBMIT" -> {
                val request = dev.kyungmin.watchcoach.core.WatchWorkoutControl.decode(requireNotNull(intent?.getStringExtra("payload")))
                check(checkpoint()) { "Preserve raw before requesting a workout transition" }
                check(workoutControls.enqueue(request)) { "A workout request is already waiting" }
                replayWorkoutControls()
                expectPhone()
                sendBroadcast(Intent(ACTION_WORKOUT_CONTROL).setPackage(packageName))
            }
            "AWAY_ACK" -> {
                val ack = dev.kyungmin.watchcoach.core.AwayAck.decode(requireNotNull(intent?.getStringExtra("payload")))
                markPhoneAlive()
                away.acknowledge(ack, sessionId)
                check(checkpoint())
                completionBackoff.reset()
                replayCompletion()
            }
            "WORKOUT_CONTROL_ACK" -> {
                val ack = dev.kyungmin.watchcoach.core.WatchWorkoutControlAck.decode(requireNotNull(intent?.getStringExtra("payload")))
                val refusedBefore = workoutControls.restRefused(sessionId, mySeq)
                val refusedEdit = ack.status != dev.kyungmin.watchcoach.core.WatchWorkoutControlStatus.APPLIED && workoutControls.pending().any {
                    it.commandId == ack.commandId && it.action == dev.kyungmin.watchcoach.core.WatchWorkoutAction.EDIT_SET
                }
                if (workoutControls.acknowledge(ack)) {
                    // The wrist already shows what it sent; the phone's state puts back what it kept instead.
                    if (refusedEdit) sendToPhone(WearSync.PATH_RECONNECT, WearSync.watchUiReady(sessionId, AwayWorkout.fingerprint(this)), coalescible = false)
                    // The phone had already moved on: its state, held back or asked for again, replaces the wrist's own rest.
                    if (!refusedBefore && workoutControls.restRefused(sessionId, mySeq)) {
                        phoneRev = 0
                        heldRest?.also { heldRest = null }?.let { handleStartCommand(it, 0, startId) }
                            ?: sendToPhone(WearSync.PATH_RECONNECT, WearSync.watchUiReady(sessionId, AwayWorkout.fingerprint(this)), coalescible = false)
                    }
                    replayWorkoutControls()
                    broadcastState(force = true)
                    sendBroadcast(Intent(ACTION_WORKOUT_CONTROL).setPackage(packageName).putExtra("status", ack.status.name))
                }
            }
            "PATTERN_FRAME_COMMIT" -> {
                val frozen = frozenShadow
                val index = intent?.getIntExtra("eventIndex", -1) ?: -1
                val at = intent?.getLongExtra("feedbackAtNs", -1L) ?: -1L
                if (frozen != null && intent?.getStringExtra("patternCommandId") == frozen.commandId &&
                    intent.getStringExtra("session") == sessionId && intent.getStringExtra("setId") == setId &&
                    intent.getStringExtra("attemptId") == attemptId && index in shadowEvents.indices) {
                    val event = shadowEvents[index]
                    if (at >= event.processedAtNs && at <= android.os.SystemClock.elapsedRealtimeNanos() &&
                        intent.getLongExtra("sourceEmissionNs", -1L) == event.sourceEmissionNs && event.feedbackAtNs == null) {
                        shadowEvents[index] = event.copy(feedbackAtNs = at)
                        enqueueCheckpoint()
                    }
                }
            }
            "COUNTING_PAUSE", "COUNTING_RESUME", "REST_ADJUST", "REST_PAUSE", "REST_RESUME", "EDIT_SET" -> handleEditorCommand(intent!!)
            "SYNC" -> applySync(intent!!)
            "SET_ACK" -> acknowledgeCompletion(intent?.getStringExtra("payload").orEmpty())
            "MANUAL_SUBMIT" -> submitManualSet(intent?.getStringExtra("payload").orEmpty())
            "MANUAL_ACK" -> {
                val ack = dev.kyungmin.watchcoach.core.ManualSetAck.decode(intent?.getStringExtra("payload").orEmpty())
                if (manualOutbox.acknowledge(ack)) {
                    markPhoneAlive()
                    replayManualSets()
                    broadcastState(force = true)
                    if (ack.status in setOf(dev.kyungmin.watchcoach.core.ManualSetStatus.APPLIED, dev.kyungmin.watchcoach.core.ManualSetStatus.DUPLICATE))
                        sendToPhone(WearSync.PATH_RECONNECT, WearSync.watchUiReady(sessionId, AwayWorkout.fingerprint(this)), coalescible = false)
                }
            }
            "CALIBRATION_CAMERA_STATE" -> {
                val state = dev.kyungmin.watchcoach.core.CalibrationCameraState.decode(intent!!.getStringExtra("payload").orEmpty())
                if ((sessionId.isBlank() || sessionId == state.sessionId) && calibrationCameraState.update(state)) broadcastState(force = true)
            }
            "QUERY" -> {
                broadcastState(force = true)
                sendLiveState(currentPhase(), running, force = true, restTelemetry = resting || pausedRestRemainingMs > 0L)
            }
            "HEARTBEAT" -> {
                markPhoneAlive()
                // Phone heartbeat messages can arrive after COMPLETE and would
                // otherwise recreate the foreground workout service forever.
                // Keep the service alive only while a session is still owned.
                if (sessionId.isBlank() && pendingCompletion == null && !away.hasEntries() && manualOutbox.pending().isEmpty() && workoutControls.pending().isEmpty() && capturePrefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().isEmpty()) {
                    stopRuntimeService(startId)
                }
            }
            "REST_LINK_READY" -> {
                retryDeliveryOnReconnect()
                sendRestStateOnReconnect()
            }
            "HELLO" -> markPhoneAlive()
            "START", "SET" -> startSession(intent)
            "REST" -> startRest(intent)
            "PAUSE" -> pauseSession()
            "RESUME" -> resumeSession()
            "START_DIRECTION_BYPASS" -> {
                require(intent.getStringExtra("session") == sessionId && intent.getStringExtra("setId") == setId &&
                    intent.getStringExtra("attemptId") == attemptId) { "Bypass belongs to a different attempt" }
                if (running && !measurementReady && startDirectionSnapshot.isNotEmpty()) {
                    startDirectionStatus = "BYPASSED"
                    // The next original sensor sample is the first counting sample, not a synthetic callback time.
                    beginMeasurementCounting()
                    check(checkpoint())
                    sendLiveState(currentWorkingPhase(), true, force = true); broadcastState(force = true)
                }
            }
            "TEMPO_MUTE" -> {
                require(intent.getStringExtra("session") == sessionId && intent.getStringExtra("setId") == setId &&
                    intent.getStringExtra("attemptId") == attemptId)
                tempoMuted = true; tempoHint = getString(R.string.watch_tempo_muted)
                tempoPolicy.configure(dev.kyungmin.watchcoach.core.TempoFeedbackPolicy.Config())
                check(checkpoint()); broadcastState(force = true)
            }
            "STOP", "END" -> { completeCountedSet(); closeAway(); finishSession("STOPPED", startId) }
            "COMPLETE" -> {
                completeCountedSet()
                closeAway()
                finishSession("COMPLETE", startId, intent.getBooleanExtra("mayGoOn", false), intent.getStringArrayExtra("doneAttempts")?.toSet())
            }
            "CAPTURE_ACK" -> acknowledgeCapture(intent.getStringExtra("captureId").orEmpty())
            "SET_COMPLETE" -> {
                completeSet(manual = true)
                // A local first-arm finish must wait for the phone's side decision, not start its own rest.
                if (unilateralProgress == null) startRest(intent)
            }
        }
        }
        if (applied.isFailure) {
            val error = requireNotNull(applied.exceptionOrNull())
            LocalExitDiagnostics.event("command-deferred", sessionId, currentPhase(), lastCaptureTimestampNs, error)
            Log.e(TAG, "Command deferred; durable state retained", error)
            if (captureRecoveryError == null && !checkpoint()) runtimeFailure("command-checkpoint", error)
            return restartMode()
        }
        if (type in MUTATING_COMMANDS && intent != null) {
            scheduleSetClockTicker()
            val previousRevision = lastCommandRevision
            val previousCommand = lastAppliedCommand
            lastCommandRevision = maxOf(lastCommandRevision, intent.getLongExtra("commandRevision", 0))
            lastAppliedCommand = commandFingerprint(intent)
            if (type in FOLLOWS_PHONE) away.end()
            if (checkpoint()) acknowledgeCommand(intent, "APPLIED") else {
                lastCommandRevision = previousRevision
                lastAppliedCommand = previousCommand
                runtimeFailure("command-checkpoint", java.io.IOException("Command checkpoint failed"))
            }
        }
        val mode = restartMode()
        if (mode == START_NOT_STICKY) stopRuntimeService(startId)
        return mode
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        LocalExitDiagnostics.event("fgs-timeout", "type=$fgsType", startId, sessionId)
        CrashReportRelay.relayAsyncIfDirty(applicationContext, force = true)
        stopRuntimeService(startId)
    }

    override fun onDestroy() {
        handler.removeCallbacks(setClockTicker)
        cancelRepCues()
        serviceDestroyed = true
        handler.removeCallbacks(setEndTicker)
        if (!startupFailed) checkpoint() // A failed startup has not restored the original owner yet.
        else drainPersistence()
        LocalExitDiagnostics.event("service-destroyed", sessionId, currentPhase(), lastCaptureTimestampNs)
        CrashReportRelay.relayAsyncIfDirty(applicationContext, force = true)
        stopRestTicker()
        phoneWatchdog?.let(handler::removeCallbacks)
        phoneWatchdog = null
        handler.removeCallbacks(pendingCaptureRetry)
        handler.removeCallbacks(completionRetry)
        handler.removeCallbacks(manualRetry)
        handler.removeCallbacks(workoutControlRetry)
        handler.removeCallbacks(awayCheck)
        clearMotionDelivery()
        handler.removeCallbacks(finishMotionFlush)
        deferredWorkCommands.clear()
        if (::sensorManager.isInitialized) runCatching { unregisterAllSensors() }
        emulatorBridge.stop()
        persistenceExecutor.shutdown()
        outboundExecutor.shutdown()
        captureTransferExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun commandStatus(intent: Intent): String? {
        val revision = intent.getLongExtra("commandRevision", 0)
        val newerRest = intent.hasExtra("restRev") && intent.getStringExtra(EXTRA_COMMAND) in setOf("REST", "SYNC") &&
            intent.getLongExtra("restRev", 0) > phoneRev
        if (!newerRest && revision > 0 && revision <= lastCommandRevision) {
            return if (revision == lastCommandRevision && lastAppliedCommand.isNotBlank() && lastAppliedCommand == commandFingerprint(intent)) "DUPLICATE" else "STALE"
        }
        val incoming = intent.getStringExtra("session").orEmpty()
        val type = intent.getStringExtra(EXTRA_COMMAND).orEmpty()
        if (incoming.isBlank()) return "INVALID"
        // Still owning a closed session means the process died while closing it: the phone's newest command decides.
        if (incoming != sessionId && runtimePrefs.getString("closedSessions", "").orEmpty().lines().contains(incoming)) {
            if (type in setOf("STOP", "END", "COMPLETE")) {
                if (!intent.getBooleanExtra("mayGoOn", false) && runtimePrefs.getString(KEY_MAY_GO_ON, null) == incoming)
                    check(runtimePrefs.edit().remove(KEY_MAY_GO_ON).commit()) { "Failed to close watch session" }
                return "CLOSED_SESSION"
            }
            if (runtimePrefs.getString(KEY_MAY_GO_ON, null) != incoming || revision <= lastCommandRevision) return "CLOSED_SESSION"
        }
        if (incoming != sessionId && type !in setOf("START", "SYNC") && !(sessionId.isBlank() && type == "SET")) return "WRONG_SESSION"
        if (incoming != sessionId && sessionId.isNotBlank() && revision == 0L && lastCommandRevision > 0) return "STALE"
        if (type == "SYNC" && intent.getStringExtra("syncPhase") !in setOf("WORKING", "RESTING", "PAUSED")) return "INVALID"
        val incomingUnilateral = runCatching { dev.kyungmin.watchcoach.core.UnilateralProgress.decode(intent.getStringExtra("unilateralProgress").orEmpty()) }
            .getOrElse { return "INVALID" }
        val sideHold = type in setOf("START", "SET", "SYNC") && incomingUnilateral?.holdsRest == true
        val requestedShadow = intent.getStringExtra("patternShadowCommandId").orEmpty()
        val workingRequest = type in setOf("START", "SET") || type == "SYNC" &&
            (intent.getStringExtra("syncPhase") == "WORKING" || intent.getStringExtra("syncPhase") == "PAUSED" &&
                intent.getLongExtra("pausedRestRemainingMs", 0L) == 0L)
        if (intent.getStringExtra("patternSelectionMode").orEmpty() !in setOf("", "VERIFIED_PATTERN")) return "INVALID"
        val requestedStart = intent.getStringExtra("startWristContext").orEmpty()
        if (requestedStart.isNotEmpty()) {
            val context = runCatching { dev.kyungmin.watchcoach.core.StartWristContextCodec.decode(requestedStart) }.getOrNull() ?: return "INVALID"
            val wearing = runCatching { dev.kyungmin.watchcoach.core.PatternWearingContext.decode(intent.getStringExtra("patternWearing").orEmpty()) }.getOrNull() ?: return "INVALID"
            if (context.exerciseId != dev.kyungmin.watchcoach.core.ExerciseMotionCatalog.normalizeExerciseId(intent.getStringExtra("exerciseId").orEmpty()) ||
                context.owner != wearing.owner || context.side != wearing.side || context.placement != wearing.placement) return "INVALID"
        }
        if ((running || paused && pausedRestRemainingMs == 0L) && incoming == sessionId && sameSet(intent) &&
            workingRequest && requestedStart != startWristContext) return "START_CONTEXT_CHANGED"
        val requestedDirection = intent.getStringExtra("startDirectionSnapshot").orEmpty()
        if (workingRequest && requestedDirection.isNotEmpty()) {
            val profile = runCatching {
                dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec.hash(requestedDirection)
                dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec.decode(requestedDirection)
            }.getOrNull() ?: return "INVALID"
            if (dev.kyungmin.watchcoach.core.CapturePurpose.forSession(incoming) != dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT ||
                profile.key.deviceId != WearClockEpoch.current(this).deviceId ||
                profile.key.context != runCatching { dev.kyungmin.watchcoach.core.StartWristContextCodec.decode(requestedStart) }.getOrNull()) return "INVALID"
        }
        if ((running || paused && pausedRestRemainingMs == 0L) && incoming == sessionId && sameSet(intent) &&
            workingRequest && requestedDirection != startDirectionSnapshot) return "START_PROFILE_CHANGED"
        val requestedTempo = intent.getStringExtra("tempoSettings").orEmpty()
        if (workingRequest && requestedTempo.isNotEmpty()) {
            val settings = runCatching {
                dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec.hash(requestedTempo)
                dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec.decode(requestedTempo)
            }.getOrNull() ?: return "INVALID"
            if (dev.kyungmin.watchcoach.core.CapturePurpose.forSession(incoming) != dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT ||
                settings.exerciseId != dev.kyungmin.watchcoach.core.ExerciseMotionCatalog.normalizeExerciseId(intent.getStringExtra("exerciseId").orEmpty())) return "INVALID"
        }
        if ((running || paused && pausedRestRemainingMs == 0L) && incoming == sessionId && sameSet(intent) &&
            workingRequest && requestedTempo != tempoSettings) return "TEMPO_SETTINGS_CHANGED"
        val binding = if (type in setOf("START", "SET", "SYNC")) runCatching { incomingPatternBinding(intent) }.getOrElse { return "INVALID" }
            else intent.getStringExtra("patternBinding").orEmpty()
        if (binding.isNotEmpty() && type in setOf("START", "SET", "SYNC")) {
            val key = runCatching { dev.kyungmin.watchcoach.core.PatternCompatibilityCodec.decode(binding) }.getOrNull() ?: return "INVALID"
            if (key.deviceId != WearClockEpoch.current(this).deviceId ||
                key.recipe != dev.kyungmin.watchcoach.core.ExerciseMeasurementContracts.resolve(intent.getStringExtra("exerciseId").orEmpty()).recipe)
                return "INVALID"
        }
        if (running && incoming == sessionId && sameSet(intent) && workingRequest && binding != patternBinding)
            return "PATTERN_BINDING_CHANGED"
        if (requestedShadow.isNotEmpty() && type in setOf("START", "SET", "SYNC")) {
            val profile = patternProfiles.requestedShadow(requestedShadow).getOrNull()?.runtime ?: return "PATTERN_NOT_READY"
            if (profile.compatibility.recipe != dev.kyungmin.watchcoach.core.ExerciseMeasurementContracts.resolve(intent.getStringExtra("exerciseId").orEmpty()).recipe)
                return "PATTERN_NOT_READY"
        }
        val pendingSession = pendingCompletion?.let(WearSync::parse)?.getOrNull(1).orEmpty()
        if (!sideHold && pendingCompletion != null && pendingSession == sessionId && incoming == sessionId && (type in setOf("START", "SET") || (type == "SYNC" && intent.getStringExtra("syncPhase") == "WORKING"))) return "WAITING_COMPLETION"
        if (!sideHold && manualOutbox.latest(sessionId, setId, attemptId)?.ack == null &&
            manualOutbox.latest(sessionId, setId, attemptId) != null && incoming == sessionId && sameSet(intent) &&
            (type in setOf("START", "SET", "RESUME") || (type == "SYNC" && intent.getStringExtra("syncPhase") == "WORKING"))) return "WAITING_COMPLETION"
        return null
    }

    private fun applyWorkoutDisplay(intent: Intent) {
        weightUnit = WeightUnit.fromLabel(intent.getStringExtra("weightUnit"))
        previousWeightUnit = WeightUnit.fromLabel(intent.getStringExtra("previousWeightUnit"))
        val adjustment = intent.getIntExtra("repAdjustment", 0)
        // A correction can move the count onto the target: the shorter wait starts now, not at the last rep.
        if (adjustment != repAdjustment && running && setEndGate.armed) setEndGate.resumeAt(android.os.SystemClock.elapsedRealtimeNanos())
        repAdjustment = adjustment
        lastSetReps = intent.getIntExtra("lastSetReps", -1)
    }

    private fun applyDisplayWithoutChangingRest(intent: Intent): Boolean {
        val revision = intent.getLongExtra("commandRevision", 0L)
        if (revision <= lastCommandRevision || !sameSet(intent) || intent.getStringExtra("exerciseId") != exerciseId ||
            !(intent.hasExtra("weightUnit") || intent.hasExtra("repAdjustment") || intent.hasExtra("lastSetReps"))) return false

        val oldUnit = weightUnit
        val oldPreviousUnit = previousWeightUnit
        val oldRepAdjustment = repAdjustment
        val oldLastSetReps = lastSetReps
        val oldRevision = lastCommandRevision
        val oldCommand = lastAppliedCommand
        applyWorkoutDisplay(intent)
        val oldDone = Triple(doneReps, doneWeightKg, doneWeightKnown)
        if (resting || pausedRestRemainingMs > 0L) applySavedDone(intent)
        // A changed target or weight of the same set comes without a new rest.
        val oldTarget = targetReps to weightKg
        if (intent.hasExtra("targetReps") && !unansweredTarget(reps = true)) targetReps = intent.getIntExtra("targetReps", targetReps).coerceAtLeast(0)
        if (intent.hasExtra("weightKg") && !unansweredTarget(reps = false)) weightKg = intent.getDoubleExtra("weightKg", Double.NaN).takeUnless { it.isNaN() }
        lastCommandRevision = revision
        lastAppliedCommand = commandFingerprint(intent)
        if (persistRuntime()) {
            markPhoneAlive()
            if (oldUnit != weightUnit || oldPreviousUnit != previousWeightUnit ||
                oldRepAdjustment != repAdjustment || oldLastSetReps != lastSetReps ||
                oldDone != Triple(doneReps, doneWeightKg, doneWeightKnown) || oldTarget != targetReps to weightKg) broadcastState(force = true)
            acknowledgeCommand(intent, "APPLIED")
        } else {
            weightUnit = oldUnit
            previousWeightUnit = oldPreviousUnit
            repAdjustment = oldRepAdjustment
            lastSetReps = oldLastSetReps
            doneReps = oldDone.first
            doneWeightKg = oldDone.second
            doneWeightKnown = oldDone.third
            targetReps = oldTarget.first
            weightKg = oldTarget.second
            lastCommandRevision = oldRevision
            lastAppliedCommand = oldCommand
            runtimeFailure("command-checkpoint", java.io.IOException("Workout display checkpoint failed"))
        }
        return true
    }

    private fun commandFingerprint(intent: Intent): String {
        val fields = listOf(
            intent.getStringExtra(EXTRA_COMMAND).orEmpty(), intent.getStringExtra("session").orEmpty(),
            intent.getStringExtra("exerciseId").orEmpty(), intent.getStringExtra("exerciseName").orEmpty(),
            intent.getStringExtra("setId").orEmpty(), intent.getStringExtra("attemptId").orEmpty(),
            intent.getIntExtra("setIndex", 0).toString(), intent.getIntExtra("targetReps", 10).toString(),
            intent.getDoubleExtra("weightKg", Double.NaN).toString(), intent.getIntExtra("restSeconds", 60).toString(),
            intent.getLongExtra("restEndAtMs", 0L).toString(), intent.getStringExtra("syncPhase").orEmpty(),
            intent.getLongExtra("pausedRestRemainingMs", 0L).toString(),
            intent.getStringExtra("patternShadowCommandId").orEmpty(),
            intent.getStringExtra("unilateralProgress").orEmpty(),
            intent.getLongExtra("setClockValue", -1L).toString(), intent.getLongExtra("setClockTotal", 1L).toString(),
            intent.getBooleanExtra("setClockPaused", false).toString(),
            intent.getBooleanExtra("holdExercise", false).toString(), intent.getIntExtra("holdTargetSeconds", 30).toString(), intent.getLongExtra("holdClockValue", -1L).toString(),
        )
        var boundFields = intent.getStringExtra("patternBinding")?.takeIf { it.isNotEmpty() }?.let { fields + it } ?: fields
        intent.getStringExtra("patternWearing")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        intent.getStringExtra("patternSelectionMode")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        intent.getStringExtra("startWristContext")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        intent.getStringExtra("startDirectionSnapshot")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        intent.getStringExtra("tempoSettings")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        if (intent.hasExtra("restRev")) boundFields = boundFields + intent.getLongExtra("restRev", 0).toString() +
            intent.getLongExtra("watchRestSeq", 0).toString()
        val targetUnit = WeightUnit.fromLabel(intent.getStringExtra("weightUnit"))
        val previousUnit = WeightUnit.fromLabel(intent.getStringExtra("previousWeightUnit"))
        if (targetUnit != WeightUnit.KG || previousUnit != WeightUnit.KG) boundFields = boundFields + listOf(targetUnit.label, previousUnit.label)
        if (intent.hasExtra("lastSetReps")) boundFields = boundFields + intent.getIntExtra("lastSetReps", -1).toString()
        if (intent.hasExtra("repAdjustment")) boundFields = boundFields + intent.getIntExtra("repAdjustment", 0).toString()
        if (intent.getBooleanExtra("restSkipped", false)) boundFields = boundFields + "restSkipped"
        return SensorCaptureFormat.sha256(JSONArray(boundFields).toString().toByteArray(Charsets.UTF_8))
    }

    private fun acknowledgeCommand(intent: Intent, status: String) {
        val revision = intent.getLongExtra("commandRevision", 0)
        if (revision <= 0) return
        val receipt = if (status in setOf("APPLIED", "DUPLICATE") &&
            intent.getStringExtra("startDirectionSnapshot").orEmpty().isNotEmpty() &&
            intent.getStringExtra("startDirectionSnapshot") == startDirectionSnapshot)
            dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec.hash(startDirectionSnapshot) else ""
        val tempoReceipt = if (status in setOf("APPLIED", "DUPLICATE") && intent.getStringExtra("tempoSettings").orEmpty().isNotEmpty() &&
            intent.getStringExtra("tempoSettings") == tempoSettings) dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec.hash(tempoSettings) else ""
        val payload = listOf("1", intent.getStringExtra("session").orEmpty(), revision, status, lastCommandRevision)
            .let { if (tempoReceipt.isNotEmpty()) it + receipt + tempoReceipt else if (receipt.isNotEmpty()) it + receipt else it }.joinToString("|")
        sendToPhone(WearSync.PATH_COMMAND_ACK, payload, coalescible = false)
    }

    private fun applySync(intent: Intent) {
        val sideProgress = dev.kyungmin.watchcoach.core.UnilateralProgress.decode(intent.getStringExtra("unilateralProgress").orEmpty())
        if (sideProgress?.holdsRest == true && intent.getStringExtra("syncPhase") in setOf("WORKING", "PAUSED")) {
            applyUnilateralHold(intent, sideProgress)
            return
        }
        val same = sessionId == intent.getStringExtra("session") && exerciseId == intent.getStringExtra("exerciseId") && sameSet(intent)
        if (same) setIndex = intent.getIntExtra("setIndex", setIndex)
        when (intent.getStringExtra("syncPhase")) {
            "RESTING" -> startRest(intent)
            "PAUSED" -> {
                val remaining = intent.getLongExtra("pausedRestRemainingMs", 0)
                if (remaining > 0) {
                    startRest(Intent(intent).putExtra("restEndAtMs", System.currentTimeMillis() + remaining), announce = false)
                    pauseSession()
                    restEndAtMs = intent.getLongExtra("restEndAtMs", 0)
                    pausedRestRemainingMs = remaining
                    broadcastState(force = true)
                } else {
                    // A zero-boundary rest pause may now refer to the phone's next working set.
                    // Reinitialize that set rather than retaining the previous set's count/rest flag.
                    if (!same || (!running && !paused) || resting || pausedRestRemainingMs > 0L) startSession(intent)
                    pauseSession()
                }
            }
            "WORKING" -> {
                if (same && paused && pausedRestRemainingMs == 0L) resumeSession() else startSession(intent)
            }
        }
    }

    /** No accelerometer, rep detector, target timeout or automatic rest runs for the unobserved arm. */
    private fun applyUnilateralHold(intent: Intent, progress: dev.kyungmin.watchcoach.core.UnilateralProgress) {
        markPhoneAlive()
        running = false
        cancelRepCues()
        stopRestTicker()
        handler.removeCallbacks(setEndTicker)
        cancelMeasurementPreparation()
        unregisterMotionSensors()
        if (captureSampleCount > 0) {
            val capture = saveCapture()
            check(capture != null) { "First-arm capture must be retained before changing sides" }
            sendCaptureToPhone(capture)
            resetCaptureBuffer(deleteChunks = true)
        }
        sessionId = intent.getStringExtra("session").orEmpty()
        exerciseId = intent.getStringExtra("exerciseId").orEmpty()
        exerciseName = intent.getStringExtra("exerciseName").orEmpty()
        setId = intent.getStringExtra("setId").orEmpty()
        attemptId = intent.getStringExtra("attemptId").orEmpty()
        setIndex = intent.getIntExtra("setIndex", 0)
        targetReps = intent.getIntExtra("targetReps", 10)
        weightKg = intent.getDoubleExtra("weightKg", Double.NaN).takeIf { it.isFinite() }
        restSeconds = intent.getIntExtra("restSeconds", 60)
        unilateralProgress = progress
        // A reconnect can land directly in a paused arm hold; its checkpoint must belong to this exercise.
        trackingProfile = ExerciseTrackingProfiles.resolve(exerciseId, exerciseName)
        calibrationStage = null
        patternBinding = incomingPatternBinding(intent)
        patternSelectionMode = intent.getStringExtra("patternSelectionMode").orEmpty()
        patternWearing = intent.getStringExtra("patternWearing").orEmpty()
        startWristContext = intent.getStringExtra("startWristContext").orEmpty()
        startWristDeviceId = if (startWristContext.isEmpty()) "" else WearClockEpoch.current(this).deviceId
        startDirectionSnapshot = intent.getStringExtra("startDirectionSnapshot").orEmpty()
        tempoSettings = intent.getStringExtra("tempoSettings").orEmpty()
        reps = requireNotNull(progress.watchReps)
        resting = false
        paused = intent.getStringExtra("syncPhase") == "PAUSED"
        restEndAtMs = 0; pausedRestRemainingMs = 0
        measurementReady = false; measurementArmed = false; countingPaused = false
        preparationPrimeSamples.clear()
        if (paused) unregisterAllSensors()
        else registerHeartSensor()
        check(checkpoint())
        sendLiveState(currentPhase(), false, force = true)
        broadcastState(force = true)
    }

    private fun replayCompletion() {
        handler.removeCallbacks(completionRetry)
        val report = away.report(sessionId, awayPosition())
        if (report != null) sendToPhone(WearSync.PATH_AWAY, report.encode(), coalescible = false, deliveryKey = "${report.sessionId}:${report.seq}")
        val payload = pendingCompletion.takeUnless { away.active } ?: if (report == null) return else null
        if (captureRecoveryError == null && payload != null) {
            // Completion is checkpointed before its first send. Retries reuse the same durable payload.
            sendToPhone(WearSync.PATH_LIVE, payload, coalescible = false, deliveryKey = payload)
        }
        if (!serviceDestroyed) handler.postDelayed(completionRetry, completionBackoff.next(paired))
    }

    private fun submitManualSet(payload: String) {
        val command = dev.kyungmin.watchcoach.core.ManualSetCommand.fromEnvelope(WireCodec.decode(payload))
        require(command.sessionId == sessionId && command.exerciseId == exerciseId && command.setIndex == setIndex &&
            command.setId == setId && command.attemptId == attemptId && calibrationStage == null && !resting && pausedRestRemainingMs == 0L)
        check(checkpoint()) { "Raw capture must be preserved before manual completion" }
        check(manualOutbox.enqueue(command)) { "Manual count is already pending or belongs to an older revision" }
        setClockValue = -1L; holdClockValue = -1L; handler.removeCallbacks(setClockTicker)
        countingPaused = false
        running = false
        cancelRepCues()
        noteDone(command.performedReps, true, weightKg)
        reps = command.performedReps
        noteSetEnded()
        unregisterMotionSensors()
        cancelMeasurementPreparation()
        check(checkpoint())
        replayManualSets()
        broadcastState(force = true)
        expectPhone()
    }

    /** Local UI requests have attempt guards, but never advance the phone command revision. */
    private fun handleEditorCommand(intent: Intent) {
        if (intent.getStringExtra("session") != sessionId || !sameSet(intent) || sessionId.isBlank()) {
            editStatus = "STALE"; broadcastState(force = true); return
        }
        when (intent.getStringExtra(EXTRA_COMMAND)) {
            "COUNTING_PAUSE", "COUNTING_RESUME" -> {
                if (!running || resting || paused) return
                val pause = intent.getStringExtra(EXTRA_COMMAND) == "COUNTING_PAUSE"
                if (countingPaused != pause) {
                    val flushedHeldBack = pause && heldBackReps > 0
                    if (pause) cancelRepCues()
                    freezeFirstSideClock()
                    if (pause) setEndHeld = setEndHeld || setEndGate.armed || recoveryQuiet != null
                    resetCountingWindow()
                    countingPaused = pause
                    if (!pause && measurementReady) firstSideActiveSinceMs = android.os.SystemClock.elapsedRealtime()
                    countingResetAfterNs = android.os.SystemClock.elapsedRealtimeNanos()
                    // Queued samples from before the tap are skipped too, so the edit starts at the last recorded one.
                    if (pause) countingExcludedAfterNs = lastCaptureTimestampNs else closeCountingExclusion(countingResetAfterNs)
                    if (!pause && measurementReady) resumeHeldSetEnd()
                    tempoPolicy.pause()
                    check(checkpoint())
                    if (flushedHeldBack) sendLiveState(currentWorkingPhase(), true, force = true, repAnnouncement = true)
                }
            }
            "REST_PAUSE", "REST_RESUME" -> {
                val pause = intent.getStringExtra(EXTRA_COMMAND) == "REST_PAUSE"
                val completedRest = !running && !resting && !paused && lastRestCueSecond == 0L
                if (pause && !resting && !completedRest || !pause && (!paused || pausedRestRemainingMs <= 0)) return
                val now = System.currentTimeMillis()
                // A paused rest must stay distinguishable from a paused working set at the deadline.
                val remaining = if (pause) (restEndAtMs - now).coerceAtLeast(1) else pausedRestRemainingMs
                val nextSeq = mySeq + 1
                val request = dev.kyungmin.watchcoach.core.WatchWorkoutControl(java.util.UUID.randomUUID().toString(),
                    if (pause) dev.kyungmin.watchcoach.core.WatchWorkoutAction.REST_PAUSE else dev.kyungmin.watchcoach.core.WatchWorkoutAction.REST_RESUME,
                    sessionId, setId, attemptId, deltaSeconds = 0, restSeconds = restSeconds,
                    restEndAtMs = if (pause) 0 else now + remaining, seq = nextSeq,
                    pausedRestRemainingMs = if (pause) remaining else null)
                check(workoutControls.enqueue(request))
                mySeq = nextSeq
                // Out of reach the wrist's own tap says nothing about the phone.
                ownStep = away.active || phoneLost
                try { if (pause) {
                    if (completedRest) { resting = true; restEndAtMs = now }
                    pauseSession(); pausedRestRemainingMs = remaining; restEndAtMs = 0
                }
                else resumeSession(request.restEndAtMs) } finally { ownStep = false }
                check(checkpoint()); replayWorkoutControls()
                scheduleSetClockTicker()
            }
            "REST_ADJUST", "EDIT_SET" -> {
                val adjusting = intent.getStringExtra(EXTRA_COMMAND) == "REST_ADJUST"
                val editingCurrent = !adjusting && intent.getStringExtra("which") == "CURRENT"
                if (editingCurrent) {
                    val weight = intent.getDoubleExtra("weightKg", Double.NaN)
                    if (!running || resting || paused || calibrationStage != null ||
                        intent.getIntExtra("reps", -1) != -1 || !weight.isFinite() || weight < 0) return
                } else if (!resting && !(adjusting && paused && pausedRestRemainingMs > 0)) return
                if (!adjusting && intent.getIntExtra("reps", -1) == -1 && intent.getDoubleExtra("weightKg", Double.NaN).isNaN()) return
                val delta = intent.getIntExtra("deltaSeconds", 0)
                val now = System.currentTimeMillis()
                val seconds = restSeconds // one-off change: the configured rest stays as is
                // Like the pause itself: with nothing left it would pass for a paused set, and the phone's next set would be refused.
                val remaining = (pausedRestRemainingMs + delta.toLong() * 1000L).coerceIn(1, 1_800_000L)
                val end = if (paused) 0 else (restEndAtMs + delta.toLong() * 1000L).coerceIn(now, now + 1_800_000L)
                val namedPrevious = !adjusting && intent.getStringExtra("which") == "PREVIOUS" && doneSession == sessionId &&
                    doneNext == "$setId|$attemptId" && doneSetId.isNotEmpty() && doneAttemptId.isNotEmpty()
                val request = dev.kyungmin.watchcoach.core.WatchWorkoutControl(
                    java.util.UUID.randomUUID().toString(),
                    if (adjusting) dev.kyungmin.watchcoach.core.WatchWorkoutAction.REST_ADJUST else dev.kyungmin.watchcoach.core.WatchWorkoutAction.EDIT_SET,
                    sessionId, setId, attemptId,
                    deltaSeconds = if (adjusting) delta else null, restSeconds = if (adjusting) seconds else null,
                    restEndAtMs = if (adjusting) end else null,
                    seq = if (adjusting) mySeq + 1 else workoutControls.nextEditSeq(sessionId),
                    pausedRestRemainingMs = if (adjusting && paused) remaining else null,
                    which = if (adjusting) null else intent.getStringExtra("which"),
                    reps = if (adjusting) -1 else intent.getIntExtra("reps", -1),
                    weightKg = if (adjusting) null else intent.getDoubleExtra("weightKg", Double.NaN).takeUnless { it.isNaN() },
                    editSetId = if (namedPrevious) doneSetId else null,
                    editAttemptId = if (namedPrevious) doneAttemptId else null)
                check(checkpoint())
                if (!workoutControls.enqueue(request)) {
                    editStatus = "BUSY"; broadcastState(force = true); return
                }
                editStatus = ""
                if (adjusting) { mySeq = request.seq; restEndAtMs = end; if (paused) pausedRestRemainingMs = remaining }
                if (editingCurrent) weightKg = request.weightKg
                if (request.which == "NEXT") {
                    if (request.reps >= 0) targetReps = request.reps
                    request.weightKg?.let { weightKg = it }
                }
                if (request.which == "PREVIOUS") {
                    if (request.reps >= 0) doneReps = request.reps
                    request.weightKg?.let { doneWeightKg = it }
                }
                check(checkpoint())
                replayWorkoutControls()
                if (adjusting) {
                    if (resting) {
                        restTicker?.let(handler::removeCallbacks)
                        armRestWake()
                        if (end <= now) {
                            // Publish the accepted deadline before the zero tick transitions to READY.
                            sendLiveState("RESTING", false, force = true, restTelemetry = true)
                            restTicker?.let(handler::post)
                        } else updateRestClock(immediate = true)
                    } else sendLiveState("PAUSED", false, force = true, restTelemetry = true)
                }
            }
        }
        if (away.active) expectPhone()
        broadcastState(force = true)
    }

    /** The time spent in the editor never counts as quiet: the full wait runs again from now. */
    private fun resumeHeldSetEnd() {
        if (setEndHeld && recoveryQuiet == null) {
            setEndGate.resumeAt(android.os.SystemClock.elapsedRealtimeNanos())
            scheduleArmedEnd()
        }
        recoveryQuiet?.reset()
        setEndHeld = false
    }

    private fun closeCountingExclusion(untilNs: Long) {
        val from = countingExcludedAfterNs ?: return
        countingExcludedAfterNs = null
        if (untilNs >= from) countingExclusions += dev.kyungmin.watchcoach.core.CountingExclusion(from, untilNs)
    }

    // Recreate only the unfinished detector windows; keep reps, frozen profiles and receipts.
    private fun resetCountingWindow() {
        setEndGate.reset(); postTargetGuard.reset()
        forearmRotationDetector = forearmRotationDetector?.let { ForearmRotationRepDetector(trackingProfile).also { it.beginCounting() } }
        profiledMotionDetector = profiledMotionDetector?.let { ProfiledMotionRepDetector(trackingProfile, forearmHandwardX, cueSeed()).also { it.beginCounting() } }
        frozenActive?.let { activeDetector = dev.kyungmin.watchcoach.core.ReviewedPatternDetector(exerciseId, it.runtime.compatibility, it.runtime) }
        frozenShadow?.let { shadowDetector = dev.kyungmin.watchcoach.core.ReviewedPatternDetector(exerciseId, it.runtime.compatibility, it.runtime) }
        startPoseGate?.reset()
        preparationPrimeSamples.clear()
    }

    private fun replayManualSets() {
        handler.removeCallbacks(manualRetry)
        val pending = manualOutbox.pending().filterNot { away.active && it.sessionId == sessionId }
        pending.forEach { command -> sendToPhone(WearSync.PATH_MANUAL_SET,
            WireCodec.encode(command.toEnvelope(android.os.SystemClock.elapsedRealtime(), System.currentTimeMillis())),
            coalescible = false, deliveryKey = command.commandId) }
        if (!serviceDestroyed && pending.isNotEmpty()) handler.postDelayed(manualRetry, 3_000L)
    }

    private fun replayWorkoutControls() {
        handler.removeCallbacks(workoutControlRetry)
        val pending = workoutControls.pending().filterNot { away.active && it.sessionId == sessionId }
        pending.forEach { sendToPhone(WearSync.PATH_WORKOUT_CONTROL, workoutControls.payload(it), coalescible = false, deliveryKey = it.commandId) }
        if (!serviceDestroyed && pending.isNotEmpty()) handler.postDelayed(workoutControlRetry, 3_000L)
    }

    private fun acknowledgeCompletion(payload: String) {
        val ack = WearSync.parse(payload)
        val pending = pendingCompletion?.let(WearSync::parse) ?: return
        if (ack.size !in setOf(5, 7) || ack[0] != "1" || pending.size < 17 ||
            ack[1] != pending[1] || ack[2] != pending[2] || ack[3] != pending[4] || ack[4] != pending[16]) return
        if (pending.getOrNull(17).orEmpty().isNotBlank() && (ack.getOrNull(5) != pending[17] || ack.getOrNull(6) != pending.getOrNull(18))) return
        pendingCompletion = null
        if (!persistRuntime()) {
            pendingCompletion = pending.joinToString("|")
            return
        }
        handler.removeCallbacks(completionRetry)
        completionBackoff.reset()
        sendToPhone(WearSync.PATH_RECONNECT, WearSync.watchUiReady(sessionId, AwayWorkout.fingerprint(this)), coalescible = false)
        if (restartMode() == START_NOT_STICKY) stopRuntimeService()
    }

    private fun closeSessionId(id: String, mayGoOn: Boolean = false) {
        if (id.isBlank()) return
        val closed = (runtimePrefs.getString("closedSessions", "").orEmpty().lines().filter { it.isNotBlank() } + id).distinct().takeLast(32)
        val edit = runtimePrefs.edit().putString("closedSessions", closed.joinToString("\n"))
        if (mayGoOn) edit.putString(KEY_MAY_GO_ON, id) else if (runtimePrefs.getString(KEY_MAY_GO_ON, null) == id) edit.remove(KEY_MAY_GO_ON)
        check(edit.commit()) { "Failed to close watch session" }
    }

    /** The phone had no open set left and now has one again. */
    private fun reopenSessionId(id: String) {
        if (runtimePrefs.getString(KEY_MAY_GO_ON, null) != id) return
        val closed = runtimePrefs.getString("closedSessions", "").orEmpty().lines().filter { it.isNotBlank() && it != id }
        check(runtimePrefs.edit().putString("closedSessions", closed.joinToString("\n")).remove(KEY_MAY_GO_ON).commit()) { "Failed to reopen watch session" }
    }

    // --- Going on without the phone -----------------------------------------------------------------------------------
    private val away by lazy { AwayWorkout(this) }
    /** Its signal stopped; false right after a start, when nothing is known yet. */
    private var phoneLost = false
    /** A step the watch takes itself must not pass for a sign of the phone. */
    private var ownStep = false
    private var setEndedAtMs = 0L
    private var setEndedKey = ""
    private val awayCheck: Runnable = Runnable {
        if (!serviceDestroyed) try { goOnAlone() } catch (error: Exception) { runtimeFailure("away", error) }
    }

    private fun noteSetEnded() {
        setEndedAtMs = System.currentTimeMillis(); setEndedKey = setCueKey()
        if (unilateralProgress == null) away.markDone(sessionId, setId, attemptId, done = true)
    }

    /** The next word is the phone's. When it is known to be away, or stays silent, the watch follows the plan it holds. */
    private fun expectPhone() {
        if (sessionId.isBlank() || calibrationStage != null || !away.active && away.plan(sessionId) == null) return
        handler.removeCallbacks(awayCheck)
        restWake.holdForSetStart()
        handler.postDelayed(awayCheck, if (away.active || phoneLost) 0L else PHONE_ANSWER_MS)
    }

    /** Reps already counted (or the first arm done) in the open set: it is finished before the phone may lead elsewhere. */
    private fun countingAway() = unilateralProgress?.holdsRest == true || (running || paused && pausedRestRemainingMs == 0L) && shownCount() > 0

    private fun phoneNow(atMs: Long = System.currentTimeMillis()) = PhoneClock(this).toPhone(atMs)

    /** When the open set's own clock began, on the phone's clock; 0 without one. */
    private fun setClockStart(): Long = when {
        unilateralProgress?.holdsRest == true -> 0L
        holdExercise && holdClockValue >= 0 -> phoneNow() - holdElapsed()
        !holdExercise && setClockValue >= 0 -> phoneNow() - (setClockTotal - setClockRemaining()).coerceAtLeast(0)
        else -> 0L
    }

    private fun awayPosition(): dev.kyungmin.watchcoach.core.AwayReport {
        val phase = when {
            resting || paused && pausedRestRemainingMs > 0L -> dev.kyungmin.watchcoach.core.AwayPhase.RESTING
            paused -> dev.kyungmin.watchcoach.core.AwayPhase.PAUSED
            running || unilateralProgress?.holdsRest == true -> dev.kyungmin.watchcoach.core.AwayPhase.WORKING
            else -> dev.kyungmin.watchcoach.core.AwayPhase.WAITING
        }
        val open = phase == dev.kyungmin.watchcoach.core.AwayPhase.WORKING || phase == dev.kyungmin.watchcoach.core.AwayPhase.PAUSED
        return dev.kyungmin.watchcoach.core.AwayReport(sessionId, 0, setId, attemptId, phase,
            restEndAtMs = if (resting) PhoneClock(this).toPhone(restEndAtMs) else 0, pausedRestRemainingMs = pausedRestRemainingMs,
            reps = if (open) shownCount() else 0, unilateral = unilateralProgress.takeIf { open },
            startedAtMs = if (open) setClockStart() else 0, watchRestSeq = mySeq)
    }

    /** The plan with this set open, as it is shown here; a set the plan no longer has stands by itself. */
    private fun standing(): dev.kyungmin.watchcoach.core.WorkoutSnapshot {
        val planned = away.at(sessionId, setId, attemptId) ?: dev.kyungmin.watchcoach.core.WorkoutSnapshot(sessionId = sessionId, routineId = "away",
            exerciseIndex = 0, setIndex = setIndex, plannedSets = listOf(dev.kyungmin.watchcoach.core.PlannedSetSnapshot(0, exerciseId, setIndex, targetReps,
                weightKg, false, exerciseName = exerciseName, restSeconds = restSeconds, setId = setId, attemptId = attemptId, identityRequired = true)),
            performedReps = emptyMap(), phase = dev.kyungmin.watchcoach.core.WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
        val started = setClockStart()
        return planned.copy(plannedSets = planned.plannedSets.map {
            if (it.setId != setId) it else it.copy(targetReps = targetReps, weightKg = weightKg, unilateral = unilateralProgress ?: it.unilateral, workingStartedAtMs = started)
        })
    }

    private fun goOnAlone() {
        handler.removeCallbacks(awayCheck)
        if (sessionId.isBlank() || flushingMotion || captureRecoveryError != null || calibrationStage != null) return
        val between = !running && !resting && !paused && unilateralProgress?.holdsRest != true
        val requests = workoutControls.unanswered(sessionId)
        // While the other arm works, a count still waiting for its answer is the first arm's, which the phone already has.
        val firstArmStored = unilateralProgress?.holdsRest == true
        val sent = pendingCompletion?.let(WearSync::parse)?.takeIf { it.getOrNull(1) == sessionId }
        val thisSet = sent?.takeIf { it.getOrNull(17) == setId && it.getOrNull(18) == attemptId }
        val finished = thisSet?.takeUnless { firstArmStored }
        val typedHere = manualOutbox.pending().firstOrNull { it.sessionId == sessionId && it.setId == setId && it.attemptId == attemptId }
        val typed = typedHere?.takeUnless { firstArmStored }
        val clockOut = setClockFinished && !holdExercise && setClockValue >= 0 && !between && !resting && !paused
        // Ended here and answered: only when the phone is really gone does nothing more come from it.
        val answered = between && finished == null && typed == null && setEndedKey.isNotEmpty() && setEndedKey == setCueKey()
        val waiting = between && setId.isNotBlank() && (!answered || away.active || phoneLost) || finished != null || typed != null || clockOut ||
            requests.any { away.active || it.first.action !in WRIST_EDITS }
        if (!waiting) return
        if (!away.active) {
            if (away.at(sessionId, setId, attemptId) == null) return // Nothing to follow: wait for the phone, as without a plan.
            Log.i(TAG, "phone silent, going on alone session=$sessionId set=$setIndex")
            away.begin()
        }
        if (sent != null && thisSet == null) { keepUndelivered(sent); pendingCompletion = null }
        if (firstArmStored) { pendingCompletion = null; typedHere?.let { check(manualOutbox.remove(it.commandId)) } }
        manualOutbox.pending().filter { it.sessionId == sessionId && (it.setId != setId || it.attemptId != attemptId) }.forEach { keepTyped(it) }
        requests.forEach { (request, ageMs) -> keepEdit(request, ageMs) }
        when {
            typed != null -> {
                val corrects = typed.operation == dev.kyungmin.watchcoach.core.ManualSetOperation.EDIT
                val typedAt = phoneNow(setEndedAt())
                if (corrects) keepCorrection(typed, typedAt)
                finishSetAlone(typed.commandId, typed.performedReps, dev.kyungmin.watchcoach.core.SetRepSource.MANUAL, typedAt)
                check(manualOutbox.remove(typed.commandId))
            }
            finished != null -> finishSetAlone(finished[16], finished[5].toInt(), dev.kyungmin.watchcoach.core.SetRepSource.WATCH,
                finished[11].toLong(), finished.getOrNull(19)?.toLongOrNull())
            clockOut -> {
                setEndedAtMs = System.currentTimeMillis()
                finishSetAlone(UUID.randomUUID().toString(), if (unilateralProgress != null) null else targetReps, dev.kyungmin.watchcoach.core.SetRepSource.ESTIMATED, phoneNow())
            }
            requests.any { it.first.action !in WRIST_EDITS && it.first.setId == setId && it.first.attemptId == attemptId } ->
                requests.filter { it.first.action !in WRIST_EDITS && it.first.setId == setId && it.first.attemptId == attemptId }.take(1)
                    .forEach { (request, ageMs) -> carryOut(request, ageMs ?: 0L) }
            answered -> finishSetAlone("ended-$attemptId", doneReps.takeIf { it >= 0 } ?: reps,
                dev.kyungmin.watchcoach.core.SetRepSource.WATCH, phoneNow(setEndedAt()), firstSideActiveMs.takeIf { it > 0 })
            between && setId.isNotBlank() -> startNextAlone(skip = false)
        }
        if (requests.isNotEmpty()) { away.step(); check(checkpoint()); check(workoutControls.remove(requests.map { it.first.commandId }.toSet())) }
        completionBackoff.reset()
        replayCompletion()
        broadcastState(force = true)
    }

    private fun setEndedAt() = System.currentTimeMillis().let { now -> setEndedAtMs.takeIf { it in 1..now && setEndedKey == setCueKey() } ?: now }

    /** Out of the ordinary order: a count of an earlier set the phone has not confirmed. */
    private fun keepUndelivered(sent: List<String>) {
        val reps = sent[5].toInt()
        val arm = dev.kyungmin.watchcoach.core.UnilateralExercises.initial(sent[2])?.recorded(reps, dev.kyungmin.watchcoach.core.SetRepSource.WATCH, null)
        if (sent.getOrNull(17).isNullOrBlank()) return
        away.keep(sent[1], dev.kyungmin.watchcoach.core.AwayEntry.Done(sent[16], sent[17], sent[18], sent[11].toLong(), sent[2], sent[4].toInt(), reps,
            dev.kyungmin.watchcoach.core.SetRepSource.WATCH, arm, null, null))
    }

    /** A count typed for an earlier set that the phone has not confirmed. */
    private fun keepTyped(typed: dev.kyungmin.watchcoach.core.ManualSetCommand) {
        val at = phoneNow()
        val manual = dev.kyungmin.watchcoach.core.SetRepSource.MANUAL
        if (typed.operation == dev.kyungmin.watchcoach.core.ManualSetOperation.EDIT) keepCorrection(typed, at)
        else away.keep(sessionId, dev.kyungmin.watchcoach.core.AwayEntry.Done(typed.commandId, typed.setId, typed.attemptId, at, typed.exerciseId, typed.setIndex,
            typed.performedReps, manual, dev.kyungmin.watchcoach.core.UnilateralExercises.initial(typed.exerciseId)?.recorded(typed.performedReps, manual, null), null, null))
        check(checkpoint()); check(manualOutbox.remove(typed.commandId))
    }

    /** The phone already has this set as finished: only its count changes. */
    private fun keepCorrection(typed: dev.kyungmin.watchcoach.core.ManualSetCommand, atMs: Long) = away.keep(sessionId,
        dev.kyungmin.watchcoach.core.AwayEntry.Edit("${typed.commandId}-edit", typed.setId, typed.attemptId, atMs, true, typed.performedReps, null))

    private fun keepEdit(request: dev.kyungmin.watchcoach.core.WatchWorkoutControl, ageMs: Long?) {
        if (request.action != dev.kyungmin.watchcoach.core.WatchWorkoutAction.EDIT_SET) return
        val previous = request.which == "PREVIOUS"
        val set = if (previous) request.editSetId ?: return else request.setId
        val attempt = if (previous) request.editAttemptId ?: return else request.attemptId
        away.keep(sessionId, dev.kyungmin.watchcoach.core.AwayEntry.Edit(request.commandId, set, attempt, phoneNow(System.currentTimeMillis() - (ageMs ?: 0L)),
            previous, request.reps.takeIf { it >= 0 }, request.weightKg))
    }

    /** A tap the phone would have carried out. */
    private fun carryOut(request: dev.kyungmin.watchcoach.core.WatchWorkoutControl, ageMs: Long) {
        val tappedAt = System.currentTimeMillis() - ageMs
        val pausedSet = paused && pausedRestRemainingMs == 0L
        fun own(step: () -> Unit) { ownStep = true; try { step() } finally { ownStep = false }; away.step() }
        when (request.action) {
            dev.kyungmin.watchcoach.core.WatchWorkoutAction.NEXT_SET -> if (resting || paused && !pausedSet) startNextAlone(skip = true)
            dev.kyungmin.watchcoach.core.WatchWorkoutAction.COMPLETE_MANUAL_SET -> if (running && trackingProfile.mode == TrackingMode.MANUAL_REQUIRED) {
                setEndedAtMs = tappedAt; setEndedKey = setCueKey()
                finishSetAlone(request.commandId, if (holdExercise) 0 else targetReps, if (holdExercise) dev.kyungmin.watchcoach.core.SetRepSource.MANUAL
                    else dev.kyungmin.watchcoach.core.SetRepSource.ESTIMATED, phoneNow(tappedAt))
            }
            dev.kyungmin.watchcoach.core.WatchWorkoutAction.START_OTHER_SIDE, dev.kyungmin.watchcoach.core.WatchWorkoutAction.FINISH_WATCH_SIDE_ONLY,
            dev.kyungmin.watchcoach.core.WatchWorkoutAction.COMPLETE_OTHER_SIDE -> if (unilateralProgress?.holdsRest == true && !paused) {
                setEndedAtMs = tappedAt; setEndedKey = setCueKey()
                val standing = standing()
                afterSetAlone(standing, dev.kyungmin.watchcoach.core.UnilateralSetReducer.apply(standing, sessionId, setId, attemptId,
                    dev.kyungmin.watchcoach.core.UnilateralAction.valueOf(request.action.name), phoneNow(tappedAt), request.reps.takeIf { it >= 0 }),
                    request.commandId, phoneNow(tappedAt))
            }
            dev.kyungmin.watchcoach.core.WatchWorkoutAction.WORKOUT_PAUSE -> if (running) own { pauseSession() }
            dev.kyungmin.watchcoach.core.WatchWorkoutAction.WORKOUT_RESUME -> if (pausedSet) own { resumeSession() }
            dev.kyungmin.watchcoach.core.WatchWorkoutAction.SET_ADJUST -> if (setClockValue >= 0) {
                val left = setClockRemaining()
                val applied = (left + (request.deltaSeconds ?: 0) * 1_000L).coerceIn(0, dev.kyungmin.watchcoach.core.SetClock.MAX_LIMIT_MS) - left
                setClockValue += applied; setClockTotal = (setClockTotal + applied).coerceAtLeast(1)
                setClockFinished = false; setClockWarned = false
                scheduleSetClockTicker()
            }
            else -> Unit
        }
    }

    /** Null [reps] on the other arm means the same count as the first. */
    private fun finishSetAlone(id: String, reps: Int?, source: dev.kyungmin.watchcoach.core.SetRepSource, countedAtMs: Long, firstSideMs: Long? = null) {
        val standing = standing()
        val set = requireNotNull(dev.kyungmin.watchcoach.core.WorkoutSessionReducer.nextPendingSet(standing))
        val endedAt = phoneNow(setEndedAt())
        val result = if (set.unilateral?.stage == dev.kyungmin.watchcoach.core.UnilateralStage.OTHER_SIDE_WORKING)
            dev.kyungmin.watchcoach.core.UnilateralSetReducer.apply(standing, sessionId, setId, attemptId,
                dev.kyungmin.watchcoach.core.UnilateralAction.COMPLETE_OTHER_SIDE, endedAt, reps)
        else dev.kyungmin.watchcoach.core.WorkoutSessionReducer.completeSet(standing, dev.kyungmin.watchcoach.core.SetCompletionEvent(sessionId, set.exerciseId,
            set.setIndex, requireNotNull(reps), endedAt + dev.kyungmin.watchcoach.core.Supersets.restSeconds(standing, set) * 1_000L, 0, source, setId, attemptId,
            firstSideDurationMs = firstSideMs, completedAtMs = endedAt), away.plan(sessionId)?.policy ?: dev.kyungmin.watchcoach.core.UnilateralFirstSidePolicy.BOTH_SIDES)
        afterSetAlone(standing, result, id, countedAtMs)
    }

    private fun afterSetAlone(before: dev.kyungmin.watchcoach.core.WorkoutSnapshot, result: dev.kyungmin.watchcoach.core.SetCompletionResult, id: String, countedAtMs: Long) {
        check(result is dev.kyungmin.watchcoach.core.SetCompletionResult.Applied) { "Set not finished alone: ${(result as? dev.kyungmin.watchcoach.core.SetCompletionResult.Rejected)?.reason}" }
        val set = result.snapshot.plannedSets.single { it.setId == setId }
        if (!set.completed) {
            pendingCompletion = null // Its count is now the first arm's, saved together with it below.
            takeOwnStep("SYNC", bound(WearSync.workoutCommand(result.snapshot, "SYNC", null, phoneNow(), autoFinish()), setId))
            return
        }
        val undelivered = pendingCompletion
        away.keep(sessionId, doneEntry(id, set, countedAtMs))
        pendingCompletion = null
        if (!checkpoint()) { pendingCompletion = undelivered; throw java.io.IOException("Finished set could not be kept") }
        away.markDone(sessionId, setId, attemptId, done = true)
        val rest = dev.kyungmin.watchcoach.core.Supersets.restSeconds(before, before.plannedSets.single { it.setId == setId })
        val command = WearSync.withLastSetIdentity(WearSync.workoutCommand(result.snapshot, "REST", rest, phoneNow()), set.setId, set.attemptId)
        val shown = set.performedReps?.let { (it + if (set.repSource == dev.kyungmin.watchcoach.core.SetRepSource.WATCH) repAdjustment else 0).coerceIn(0, 9_999) }
        val valued = if (shown == null) command else WearSync.withLastSetWeight(WearSync.withLastSetReps(command, shown), set.weightKg)
        takeOwnStep("REST", withUnits(valued, set.exerciseId))
    }

    private fun doneEntry(id: String, set: dev.kyungmin.watchcoach.core.PlannedSetSnapshot, countedAtMs: Long) = dev.kyungmin.watchcoach.core.AwayEntry.Done(
        id, set.setId, set.attemptId, countedAtMs, set.exerciseId, set.setIndex, set.performedReps, set.repSource, set.unilateral, set.durationSeconds, set.completedDurationMs)

    private fun startNextAlone(skip: Boolean) {
        if (away.at(sessionId, setId, attemptId) == null) return // Removed from the plan meanwhile; the phone says what is next.
        val ready = dev.kyungmin.watchcoach.core.SetClock.prepare(standing(), null, phoneNow(), autoFinish())
        val command = withUnits(bound(WearSync.workoutCommand(ready, "SET", null, phoneNow(), autoFinish()), setId), null)
        takeOwnStep("SET", if (skip) WearSync.withRestSkipped(command) else command)
    }

    private fun autoFinish() = away.plan(sessionId)?.manualAutoFinish ?: true

    private fun bound(command: String, setId: String): String {
        val binding = away.plan(sessionId)?.bindings?.get(setId)?.split('|')?.takeIf { it.size == 5 } ?: return command
        return WearSync.parse(command).toMutableList().also { fields -> binding.forEachIndexed { i, value -> fields[17 + i] = value } }.joinToString("|")
    }

    private fun withUnits(command: String, previousExercise: String?): String {
        val pounds = away.plan(sessionId)?.poundExercises.orEmpty()
        fun unit(exercise: String?) = if (exercise in pounds) WeightUnit.LB else WeightUnit.KG
        return WearSync.withWeightUnits(command, unit(WearSync.parse(command)[3]), unit(previousExercise))
    }

    /** The same command the phone would have sent, applied without its number or an answer. */
    private fun takeOwnStep(type: String, command: String) {
        val intent = WearCommandService.commandIntent(this, type, WearSync.parse(command))
        away.step()
        ownStep = true
        try {
            applySetClock(intent, type)
            applyWorkoutDisplay(intent)
            when (type) {
                "SET" -> startSession(intent)
                "REST" -> startRest(intent)
                else -> applyUnilateralHold(intent.putExtra("syncPhase", "WORKING"),
                    requireNotNull(dev.kyungmin.watchcoach.core.UnilateralProgress.decode(intent.getStringExtra("unilateralProgress").orEmpty())))
            }
        } finally { ownStep = false }
        scheduleSetClockTicker()
        check(checkpoint()) { "Own step could not be saved" }
    }

    private fun endWaitingSet() {
        if (unilateralProgress?.holdsRest != true) { completeCountedSet(); return }
        val standing = standing()
        val at = phoneNow()
        afterSetAlone(standing, dev.kyungmin.watchcoach.core.UnilateralSetReducer.apply(standing, sessionId, setId, attemptId,
            dev.kyungmin.watchcoach.core.UnilateralAction.FINISH_WATCH_SIDE_ONLY, at), UUID.randomUUID().toString(), at)
    }

    /** The phone ended or replaced this workout: what was done alone stays kept for it, also a first arm without the other. */
    private fun closeAway() {
        if (!away.active) return
        if (unilateralProgress?.holdsRest == true) {
            val standing = standing()
            val result = dev.kyungmin.watchcoach.core.UnilateralSetReducer.apply(standing, sessionId, setId, attemptId,
                dev.kyungmin.watchcoach.core.UnilateralAction.FINISH_WATCH_SIDE_ONLY, phoneNow())
            if (result is dev.kyungmin.watchcoach.core.SetCompletionResult.Applied) away.keep(sessionId, doneEntry(UUID.randomUUID().toString(),
                result.snapshot.plannedSets.single { it.setId == setId }, phoneNow(setEndedAt())))
        }
        pendingCompletion?.let(WearSync::parse)?.takeIf { it.getOrNull(1) == sessionId && !it.getOrNull(17).isNullOrBlank() }?.let {
            keepUndelivered(it); pendingCompletion = null
        }
        away.end()
    }

    private fun restartMode(): Int = if (sessionId.isNotBlank() || pendingCompletion != null || away.hasEntries() || manualOutbox.pending().isNotEmpty() || workoutControls.pending().isNotEmpty() || capturePrefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().isNotEmpty()) START_STICKY else START_NOT_STICKY

    private fun checkpoint(): Boolean = flushCaptureChunk(alwaysPersistRuntime = true)
    private val chunkJournal get() = File(filesDir, "capture-checkpoint.json")

    private fun runtimeState(): JSONObject = JSONObject().put("session", sessionId).put("exerciseId", exerciseId).put("exerciseName", exerciseName)
            .put("setIndex", setIndex).put("setId", setId).put("attemptId", attemptId).put("targetReps", targetReps).put("weightKg", weightKg ?: JSONObject.NULL)
            .put("weightUnit", weightUnit.label).put("previousWeightUnit", previousWeightUnit.label)
            .put("phoneRev", phoneRev).put("mySeq", mySeq)
            .put("unilateralProgress", unilateralProgress?.encode().orEmpty())
            .put("repAdjustment", repAdjustment).put("lastSetReps", lastSetReps)
            .put("doneReps", doneReps).put("doneWeightKg", doneWeightKg ?: JSONObject.NULL).put("doneWeightKnown", doneWeightKnown)
            .put("doneSession", doneSession).put("doneNext", doneNext)
            .put("doneSetId", doneSetId).put("doneAttemptId", doneAttemptId)
            .put("setClockValue", setClockValue).put("setClockTotal", setClockTotal).put("setClockPaused", setClockPaused)
            .put("holdExercise", holdExercise).put("holdTargetSeconds", holdTargetSeconds).put("holdClockValue", holdClockValue)
            .put("setClockKey", setClockKey).put("setClockWarned", setClockWarned).put("setClockFinished", setClockFinished)
            .put("restSeconds", restSeconds).put("restEndAtMs", restEndAtMs).put("pausedRestRemainingMs", pausedRestRemainingMs)
            .put("countingPaused", countingPaused).put("setEndHeld", setEndHeld).put("countingResetAfterNs", countingResetAfterNs).put("editStatus", editStatus)
            .put("countingExclusions", dev.kyungmin.watchcoach.core.CountingExclusion.encode(countingExclusions))
            .put("countingExcludedAfterNs", countingExcludedAfterNs ?: JSONObject.NULL)
            .put("running", running).put("resting", resting).put("paused", paused).put("reps", reps).put("heartRate", heartRate)
            .put(AwayWorkout.KEY_STATE, away.state()).put("setEndedAtMs", setEndedAtMs).put("setEndedKey", setEndedKey)
            .put("lastRepAtMs", lastRepAtMs).put("lastRepSet", lastRepSet)
            .put("trackingProfileSnapshot", dev.kyungmin.watchcoach.core.TrackingProfileSnapshot.encode(trackingProfile))
            .put("calibrationStage", calibrationStage?.name ?: JSONObject.NULL).put("pendingCompletion", pendingCompletion ?: JSONObject.NULL)
            .put("chunks", JSONArray(captureChunkFiles.map { it.name })).put("captureSampleCount", captureSampleCount)
            .put("finalizingCaptureId", finalizingCaptureId ?: JSONObject.NULL)
            .put("captureRecoveryError", captureRecoveryError ?: JSONObject.NULL).put("lastCaptureTimestampNs", lastCaptureTimestampNs)
            .put("captureAttemptInterrupted", captureAttemptInterrupted).put("captureSegmentId", captureSegmentId)
            .put("sensorClockNeedsCheck", sensorClockNeedsCheck)
            .put("bootCount", captureBootCount ?: currentBootCount() ?: JSONObject.NULL)
            .put("runtimeElapsedMs", android.os.SystemClock.elapsedRealtime())
            .put("patternShadowCommandId", patternShadowCommandId).put("shadowUseConfirmed", shadowUseConfirmed)
            .put("shadowCount", shadowCount).put("shadowInterrupted", shadowInterrupted)
            .put("patternShadowTrace", shadowTraceSnapshot().orEmpty())
            .put("patternBinding", patternBinding).put("activeUseConfirmed", activeUseConfirmed)
            .put("patternWearing", patternWearing)
            .put("forearmHandwardX", forearmHandwardX)
            .put("patternSelectionMode", patternSelectionMode)
            .put("startWristContext", startWristContext).put("startWristDeviceId", startWristDeviceId)
            .put("startDirectionSnapshot", startDirectionSnapshot).put("startDirectionStatus", startDirectionStatus)
            .put("firstSideActiveMs", firstSideActiveMs + (firstSideActiveSinceMs?.let { (android.os.SystemClock.elapsedRealtime() - it).coerceAtLeast(0) } ?: 0))
            .put("firstSideActiveSinceMs", firstSideActiveSinceMs ?: JSONObject.NULL)
            .put("countingStartNs", countingStartNs ?: JSONObject.NULL)
            .put(dev.kyungmin.watchcoach.core.HangReference.KEY, hangReference?.encode())
            .put("tempoSettings", tempoSettings).put("tempoMuted", tempoMuted).put("tempoHint", tempoHint)
            .put("lastTempoAlertNs", lastTempoAlertNs)
            .put("activeInterrupted", activeInterrupted)
            .put("activeSampleCalls", activeSampleCalls)

    private fun enqueueCheckpoint() {
        if (serviceDestroyed || persistenceExecutor.isShutdown) {
            checkpoint()
            return
        }
        val chunk = if (captureRecords.isNotEmpty()) {
            val records = captureRecords.toList()
            captureRecords.clear()
            buildChunkWrite(records)
        } else null
        val stateJson = chunk?.journalStateJson ?: runtimeState().toString()
        val request = PersistenceRequest(chunk, stateJson, lastCommandRevision, lastAppliedCommand)
        pendingPersistenceTasks.incrementAndGet()
        try {
            persistenceExecutor.execute {
                try {
                    runPersistenceRequest(request)
                } finally {
                    pendingPersistenceTasks.decrementAndGet()
                }
            }
        } catch (_: RejectedExecutionException) {
            try {
                runPersistenceRequest(request)
            } finally {
                pendingPersistenceTasks.decrementAndGet()
            }
        }
    }

    private fun buildChunkWrite(records: List<SensorCaptureRecord>): PendingChunkWrite {
        val safeSession = sessionId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        val identityKey = "$setId:$attemptId" + captureSegmentId.takeIf { it.isNotBlank() }?.let { ":$it" }.orEmpty()
        val identity = UUID.nameUUIDFromBytes(identityKey.toByteArray(Charsets.UTF_8))
        val chunk = File(filesDir, ".capture-$safeSession-$identity-${captureChunkIndex}.kcs.part")
        captureChunkFiles += chunk
        captureChunkIndex++
        return PendingChunkWrite(chunk, records, runtimeState().toString())
    }

    private fun writeChunkToDisk(chunk: PendingChunkWrite): Boolean = runCatching {
        val bytes = ByteArrayOutputStream().also { output ->
            SensorCaptureFormat.write(output, chunk.records, 50.0)
        }.toByteArray()
        // The journal pins the original session/set/attempt before the new chunk is committed.
        atomicWrite(chunkJournal, chunk.journalStateJson.toByteArray(Charsets.UTF_8))
        atomicWrite(chunk.file, bytes)
        true
    }.getOrElse {
        Log.e(TAG, "capture chunk flush failed", it)
        false
    }

    private fun retryFailedAsyncChunksLocked(): Boolean {
        if (failedAsyncChunks.isEmpty()) return true
        val remaining = ArrayList<PendingChunkWrite>()
        var ok = true
        for (chunk in failedAsyncChunks) {
            if (ok && writeChunkToDisk(chunk)) continue
            ok = false
            remaining += chunk
        }
        failedAsyncChunks.clear()
        failedAsyncChunks.addAll(remaining)
        return ok
    }

    private fun runPersistenceRequest(request: PersistenceRequest): Boolean = synchronized(persistenceLock) {
        if (!retryFailedAsyncChunksLocked()) {
            request.chunk?.let { failedAsyncChunks += it }
            asyncRuntimeDirty = true
            return false
        }
        if (request.chunk != null && !writeChunkToDisk(request.chunk)) {
            failedAsyncChunks += request.chunk
            asyncRuntimeDirty = true
            return false
        }
        val persisted = commitRuntimeState(request.stateJson, request.commandRevision, request.appliedCommand)
        asyncRuntimeDirty = !persisted
        persisted
    }

    internal fun drainPersistence(): Boolean {
        if (pendingPersistenceTasks.get() > 0 && !persistenceExecutor.isShutdown) {
            val barrier = java.util.concurrent.CountDownLatch(1)
            try {
                persistenceExecutor.execute { barrier.countDown() }
                barrier.await()
            } catch (_: RejectedExecutionException) {
                // Executor shut down concurrently; verify retained chunks below.
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return synchronized(persistenceLock) { retryFailedAsyncChunksLocked() }
    }

    private fun commitRuntimeState(stateJson: String, commandRevision: Long, appliedCommand: String): Boolean = runCatching {
        val saved = runtimePrefs.edit()
            .putString("state", stateJson)
            .putLong("commandRevision", commandRevision)
            .putString("lastAppliedCommand", appliedCommand)
            .commit()
        if (saved && chunkJournal.exists()) check(chunkJournal.delete()) { "Chunk checkpoint journal could not be retired" }
        saved
    }.onFailure { Log.e(TAG, "watch runtime persistence failed", it) }.getOrDefault(false)

    private fun persistRuntimeLocked(): Boolean {
        val saved = commitRuntimeState(runtimeState().toString(), lastCommandRevision, lastAppliedCommand)
        asyncRuntimeDirty = !saved
        return saved
    }

    private fun persistRuntime(): Boolean {
        if (!drainPersistence()) return false
        return synchronized(persistenceLock) { persistRuntimeLocked() }
    }

    private fun restoreRuntime() {
        lastCommandRevision = runtimePrefs.getLong("commandRevision", 0)
        lastAppliedCommand = runtimePrefs.getString("lastAppliedCommand", "").orEmpty()
        val encoded = runCatching {
            if (chunkJournal.isFile) chunkJournal.readText() else runtimePrefs.getString("state", null)
        }.getOrElse {
            captureRecoveryError = "Chunk checkpoint cannot be read"
            paused = true
            LocalExitDiagnostics.event("recovery-failed", sessionId, currentPhase(), lastCaptureTimestampNs, it)
            return
        } ?: return
        runCatching {
            val state = JSONObject(encoded)
            away.restore(state.optJSONObject(AwayWorkout.KEY_STATE))
            setEndedAtMs = state.optLong("setEndedAtMs"); setEndedKey = state.optString("setEndedKey")
            sessionId = state.getString("session"); exerciseId = state.getString("exerciseId"); exerciseName = state.getString("exerciseName")
            setIndex = state.getInt("setIndex"); setId = state.optString("setId"); attemptId = state.optString("attemptId"); targetReps = state.getInt("targetReps")
            weightKg = if (state.isNull("weightKg")) null else state.getDouble("weightKg")
            weightUnit = WeightUnit.fromLabel(state.optString("weightUnit"))
            previousWeightUnit = WeightUnit.fromLabel(state.optString("previousWeightUnit"))
            phoneRev = state.optLong("phoneRev", 0); mySeq = state.optLong("mySeq", 0)
            restSeconds = state.getInt("restSeconds"); restEndAtMs = state.getLong("restEndAtMs")
            pausedRestRemainingMs = state.getLong("pausedRestRemainingMs")
            running = state.getBoolean("running"); resting = state.getBoolean("resting"); paused = state.getBoolean("paused")
            unilateralProgress = dev.kyungmin.watchcoach.core.UnilateralProgress.decode(state.optString("unilateralProgress"))
            holdExercise = state.optBoolean("holdExercise"); holdTargetSeconds = state.optInt("holdTargetSeconds", 30)
            holdClockValue = state.optLong("holdClockValue", -1L)
            setClockValue = state.optLong("setClockValue", -1L); setClockTotal = state.optLong("setClockTotal", 1L)
            repAdjustment = state.optInt("repAdjustment")
            lastSetReps = state.optInt("lastSetReps", -1)
            doneReps = state.optInt("doneReps", -1); doneWeightKnown = state.optBoolean("doneWeightKnown")
            doneWeightKg = if (state.isNull("doneWeightKg")) null else state.getDouble("doneWeightKg")
            doneSession = state.optString("doneSession"); doneNext = state.optString("doneNext")
            doneSetId = state.optString("doneSetId"); doneAttemptId = state.optString("doneAttemptId")
            setClockPaused = state.optBoolean("setClockPaused"); setClockKey = state.optString("setClockKey")
            setClockWarned = state.optBoolean("setClockWarned"); setClockFinished = state.optBoolean("setClockFinished")
            firstSideActiveMs = state.optLong("firstSideActiveMs", 0L)
            firstSideActiveSinceMs = null
            countingPaused = state.optBoolean("countingPaused") && running && !resting
            countingResetAfterNs = state.optLong("countingResetAfterNs")
            countingExclusions.clear()
            countingExclusions += dev.kyungmin.watchcoach.core.CountingExclusion.decode(state.optString("countingExclusions"))
            countingExcludedAfterNs = if (state.isNull("countingExcludedAfterNs")) null else state.getLong("countingExcludedAfterNs")
            setEndHeld = state.optBoolean("setEndHeld") && !resting && (running || (paused && pausedRestRemainingMs == 0L))
            editStatus = state.optString("editStatus")
            reps = state.getInt("reps"); heartRate = 0 // A persisted reading is not a new sensor measurement.
            calibrationStage = state.optString("calibrationStage").let { name -> CalibrationStage.entries.firstOrNull { it.name == name } }
            pendingCompletion = if (state.isNull("pendingCompletion")) null else state.getString("pendingCompletion")
            lastRepAtMs = state.optLong("lastRepAtMs"); lastRepSet = state.optString("lastRepSet")
            finalizingCaptureId = state.optString("finalizingCaptureId").takeIf { it.isNotBlank() && it != "null" }
            lastCaptureTimestampNs = state.optLong("lastCaptureTimestampNs")
            LocalExitDiagnostics.event("recovery-attempt", sessionId, "RECOVERING", lastCaptureTimestampNs)
            captureAttemptInterrupted = state.optBoolean("captureAttemptInterrupted", false)
            captureSegmentId = state.optString("captureSegmentId", "")
            captureBootCount = if (state.has("bootCount") && !state.isNull("bootCount")) state.getInt("bootCount") else null
            val currentBoot = currentBootCount()
            val bootChanged = if (captureBootCount != null && currentBoot != null) captureBootCount != currentBoot
                else state.has("runtimeElapsedMs") && android.os.SystemClock.elapsedRealtime() < state.getLong("runtimeElapsedMs")
            sensorClockNeedsCheck = state.optBoolean("sensorClockNeedsCheck", false) || (!bootChanged && (captureBootCount == null || currentBoot == null) && lastCaptureTimestampNs > 0L)
            captureChunkFiles.clear()
            val chunks = state.getJSONArray("chunks")
            for (i in 0 until chunks.length()) {
                val name = chunks.getString(i)
                require(name == File(name).name && name.startsWith(".capture-"))
                captureChunkFiles.add(File(filesDir, name))
            }
            val expectedCount = if (state.has("captureSampleCount")) state.getInt("captureSampleCount") else null
            if (bootChanged) {
                recoverCaptureChunks(expectedCount) // A bad old chunk still belongs to the previous clock domain.
                if (!separateSensorBoot(currentBoot)) return@runCatching
            } else if (!recoverCaptureChunks(expectedCount)) return@runCatching
            captureChunkIndex = (captureChunkFiles.mapNotNull { it.name.removeSuffix(".kcs.part").substringAfterLast('-').toIntOrNull() }.maxOrNull() ?: -1) + 1
            paired = false; lastPhoneHeartbeatAtMs = 0
            val ownsWorkingSet = running || (paused && pausedRestRemainingMs == 0L)
            patternSelectionMode = state.optString("patternSelectionMode")
            patternBinding = state.optString("patternBinding")
            patternWearing = state.optString("patternWearing")
            startWristContext = state.optString("startWristContext")
            startWristDeviceId = state.optString("startWristDeviceId")
            if (startWristContext.isNotEmpty()) {
                val start = dev.kyungmin.watchcoach.core.StartWristContextCodec.decode(startWristContext)
                val wearing = dev.kyungmin.watchcoach.core.PatternWearingContext.decode(patternWearing)
                require(start.owner == wearing.owner && start.side == wearing.side && start.placement == wearing.placement)
                require(startWristDeviceId == WearClockEpoch.current(this).deviceId)
            }
            startDirectionSnapshot = state.optString("startDirectionSnapshot")
            if (startDirectionSnapshot.isNotEmpty()) {
                val profile = dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec.decode(startDirectionSnapshot)
                require(profile.key.deviceId == startWristDeviceId &&
                    profile.key.context == dev.kyungmin.watchcoach.core.StartWristContextCodec.decode(startWristContext))
            }
            configureTracking(state.optString("trackingProfileSnapshot").takeIf { it.isNotBlank() && ownsWorkingSet },
                state.optString("forearmHandwardX").takeIf { it.isNotBlank() && ownsWorkingSet }?.let(dev.kyungmin.watchcoach.core.ForearmAxis::decode))
            if (!bootChanged && startDirectionSnapshot.isNotEmpty()) {
                val previousStatus = state.optString("startDirectionStatus")
                countingStartNs = if (state.has("countingStartNs") && !state.isNull("countingStartNs")) state.getLong("countingStartNs").also { require(it > 0) } else null
                require(previousStatus in setOf("WAITING", "CONFIRMED", "BYPASSED"))
                startDirectionStatus = previousStatus
                if (previousStatus in setOf("CONFIRMED", "BYPASSED")) {
                    measurementReady = true; measurementArmed = true
                    forearmRotationDetector?.beginCounting(); profiledMotionDetector?.beginCounting()
                }
            }
            if (!bootChanged && ownsWorkingSet && ProfiledMotionRepDetector.usesSwingReturn(trackingProfile)) {
                hangReference = dev.kyungmin.watchcoach.core.HangReference.decode(
                    state.optString(dev.kyungmin.watchcoach.core.HangReference.KEY))
                hangReference?.let { reference ->
                    measurementReady = true
                    measurementArmed = true
                    profiledMotionDetector?.beginCounting()
                    if (countingResetAfterNs == 0L) profiledMotionDetector?.primeHang(reference)
                    // Rebuild the partial cycle without replaying haptics or changing the saved count.
                    if (!countingPaused && captureSampleCount > 0) {
                        readCaptureChunks(captureSampleCount).forEach { chunk ->
                            for (record in chunk.records) {
                                if (record.sample.timestampNs > countingResetAfterNs &&
                                    (countingStartNs == null || record.sample.timestampNs >= countingStartNs!!)) {
                                    profiledMotionDetector?.add(dev.kyungmin.watchcoach.core.SensorRecordQuality.forCounting(record))
                                }
                            }
                        }
                    }
                }
            }
            tempoSettings = state.optString("tempoSettings")
            val tempo = tempoSettings.takeIf { it.isNotEmpty() }?.let(dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec::decode)
            require(!ownsWorkingSet || tempo == null || tempo.exerciseId == dev.kyungmin.watchcoach.core.ExerciseMotionCatalog.normalizeExerciseId(exerciseId))
            tempoMuted = state.optBoolean("tempoMuted"); tempoHint = state.optString("tempoHint")
            lastTempoAlertNs = if (bootChanged) 0 else state.optLong("lastTempoAlertNs")
            tempoPolicy.configure(if (tempoMuted || tempo == null) dev.kyungmin.watchcoach.core.TempoFeedbackPolicy.Config() else tempo.policyConfig())
            configureActive()
            activeUseConfirmed = state.optBoolean("activeUseConfirmed")
            activeInterrupted = state.optBoolean("activeInterrupted")
            activeSampleCalls = state.optInt("activeSampleCalls")
            if (activeDetector != null && captureSampleCount > 0)
                readCaptureChunks(captureSampleCount).forEach { chunk -> chunk.records.filter {
                    !countingPaused && it.sample.timestampNs > countingResetAfterNs &&
                        (startDirectionSnapshot.isEmpty() || countingStartNs?.let { start -> it.sample.timestampNs >= start } == true)
                }.forEach { record -> activeDetector!!.add(if (dev.kyungmin.watchcoach.core.SensorRecordQuality.hasAccelerationFault(record))
                    record.sample.copy(sensorAccuracy = 0) else record.sample) } }
            patternShadowCommandId = state.optString("patternShadowCommandId")
            shadowCount = state.optInt("shadowCount")
            shadowInterrupted = state.optBoolean("shadowInterrupted") || patternShadowCommandId.isNotEmpty()
            configureShadow()
            state.optString("patternShadowTrace").takeIf { it.isNotEmpty() }?.let { encoded ->
                val trace = dev.kyungmin.watchcoach.core.PatternTrialTraceCodec.decode(encoded)
                require(trace.runtime == frozenShadow?.runtime && trace.sessionId == sessionId && trace.setId == setId && trace.attemptId == attemptId)
                shadowSampleCalls = trace.sampleCalls
                trace.processingHistogram.forEachIndexed { index, count -> shadowProcessingHistogram[index] = count }
                shadowEvents.addAll(trace.events)
            }
            shadowUseConfirmed = state.optBoolean("shadowUseConfirmed")
            if (shadowDetector != null && captureSampleCount > 0)
                readCaptureChunks(captureSampleCount).forEach { chunk -> chunk.records.filter { !countingPaused && it.sample.timestampNs > countingResetAfterNs }.forEach { record ->
                    shadowDetector!!.add(if (dev.kyungmin.watchcoach.core.SensorRecordQuality.hasAccelerationFault(record))
                        record.sample.copy(sensorAccuracy = 0) else record.sample)
                } }
            if (pendingCompletion != null && captureSampleCount > 0) {
                saveCapture()?.let { sendCaptureToPhone(it); resetCaptureBuffer(deleteChunks = true); persistRuntime() }
            }
            val manual = manualOutbox.latest(sessionId, setId, attemptId)
            if (manual != null && !resting) {
                running = false
                reps = manual.command.performedReps
            }
            if (unilateralProgress?.holdsRest == true) {
                running = false
                handler.removeCallbacks(setEndTicker)
                cancelMeasurementPreparation()
            }
            // An explicit edit/pause already owns a saved deadline that restarts on resume.
            if (running && !countingPaused && !setEndHeld && reps > 0 && !resting && !bootChanged &&
                calibrationStage == null && automaticWorkout()) {
                recoveryQuiet = StartPoseStabilityGate(StartPoseGateConfig.forProfile(trackingProfile).copy(
                    requireSetupMotion = false, maxSampleGapMs = MOTION_DELIVERY_NS / 1_000_000L,
                    stableDurationMs = dev.kyungmin.watchcoach.core.SetEndGate.PAUSE_BEFORE_TARGET_NS / 1_000_000L))
            }
            if (running && !countingPaused && reps >= targetReps && trackingProfile.mode != TrackingMode.MANUAL_REQUIRED &&
                dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId).stopAtTarget) completeSet() else if (running) registerSensors()
            if (resting) {
                registerHeartSensor()
                startRestClock()
            }
            scheduleSetClockTicker()
            LocalExitDiagnostics.event("recovery-restored", sessionId, currentPhase(), lastCaptureTimestampNs)
            // Recovery is an interruption. No samples are invented for the process downtime.
            // The phone resynchronizes an unfinished rest when the heartbeat reconnects.
        }.onFailure {
            running = false; resting = false; paused = true
            captureRecoveryError = it.message ?: "Invalid saved capture runtime"
            LocalExitDiagnostics.event("recovery-failed", sessionId, currentPhase(), lastCaptureTimestampNs, it)
            Log.e(TAG, "watch runtime recovery failed; stored state retained", it)
        }
    }

    private fun currentBootCount(): Int? = runCatching {
        android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }
    }.getOrNull()

    /** Sensor timestamps are boot-relative: retain the old stream rather than joining two clocks. */
    private fun separateSensorBoot(currentBoot: Int?): Boolean {
        val interrupted = captureAttemptInterrupted || captureSampleCount > 0 || reps > 0 || captureChunkFiles.isNotEmpty() || captureRecords.isNotEmpty()
        if (captureSampleCount > 0 || captureChunkFiles.isNotEmpty() || captureRecords.isNotEmpty()) {
            captureRecoveryError = "Sensor time base changed across boot" + captureRecoveryError?.let { ": $it" }.orEmpty()
            if (!quarantineIncompleteCapture()) {
                running = false; resting = false; paused = true
                persistRuntime()
                return false
            }
        } else resetCaptureBuffer(deleteChunks = false)
        captureAttemptInterrupted = interrupted
        captureBootCount = currentBoot
        countingResetAfterNs = 0L
        sensorClockNeedsCheck = false
        if (hangReference != null) {
            hangReference = null
            configureTracking(dev.kyungmin.watchcoach.core.TrackingProfileSnapshot.encode(trackingProfile), forearmHandwardX)
        }
        if (startDirectionSnapshot.isNotEmpty()) {
            startDirectionStatus = "WAITING"; countingStartNs = null
            measurementReady = false; measurementArmed = true
            startPoseGate = StartPoseStabilityGate(dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec.decode(startDirectionSnapshot).gateConfig)
            preparationPrimeSamples.clear()
        }
        persistRuntime()
        return true
    }

    /** Every referenced chunk must exist and validate before the set can be treated as complete. */
    private fun readCaptureChunks(expectedCount: Int? = null): List<dev.kyungmin.watchcoach.core.SensorCaptureDocument> {
        check(drainPersistence()) { "Pending capture chunk could not be persisted" }
        val documents = captureChunkFiles.map { file ->
            require(file.canonicalFile.parentFile == filesDir.canonicalFile && file.name.startsWith(".capture-")) { "Invalid capture chunk path" }
            require(file.isFile) { "Missing capture chunk: ${file.name}" }
            require(file.length() in 20L..(20L + MAX_CAPTURE_SAMPLES.toLong() * SensorCaptureFormat.recordBytes())) { "Invalid capture chunk size: ${file.name}" }
            java.io.DataInputStream(file.inputStream()).use { header ->
                header.skipBytes(4)
                val version = header.readInt()
                val count = header.readInt()
                require(count in 0..MAX_CAPTURE_SAMPLES && file.length() == 20L + count.toLong() * SensorCaptureFormat.recordBytes(version)) { "Invalid capture chunk header: ${file.name}" }
            }
            SensorCaptureFormat.read(file.inputStream())
        }
        val count = documents.sumOf { it.sampleCount }
        require(count <= MAX_CAPTURE_SAMPLES && (expectedCount == null || count == expectedCount)) { "Saved capture sample count mismatch" }
        documents.zipWithNext().forEach { (a, b) ->
            require(a.endMonotonicNs == null || b.startMonotonicNs == null || a.endMonotonicNs!! < b.startMonotonicNs!!) { "Capture chunks overlap" }
        }
        return documents
    }

    private fun recoverCaptureChunks(expectedCount: Int?): Boolean {
        if (captureRecords.isNotEmpty() && !flushCaptureChunk()) return false
        val recovered = runCatching { readCaptureChunks(expectedCount) }
        if (recovered.isSuccess) {
            captureSampleCount = recovered.getOrThrow().sumOf { it.sampleCount }
            if (captureAttemptInterrupted) {
                captureRecoveryError = "Sensor attempt was interrupted; original retained"
                return false
            }
            captureRecoveryError = null
            captureChunkIndex = (captureChunkFiles.mapNotNull { it.name.removeSuffix(".kcs.part").substringAfterLast('-').toIntOrNull() }.maxOrNull() ?: -1) + 1
            return true
        }
        // A crash after finalization can leave an old runtime pointing at chunks already replaced by
        // a durable complete outbox capture. Verify that exact record before declaring anything lost.
        if (recoverFinalizedCapture(expectedCount)) {
            resetCaptureBuffer(deleteChunks = false)
            running = false; resting = false; paused = true
            persistRuntime()
            return true
        }
        captureSampleCount = expectedCount?.coerceIn(0, MAX_CAPTURE_SAMPLES) ?: captureSampleCount
        captureRecoveryError = recovered.exceptionOrNull()?.message ?: "Capture recovery failed"
        running = false; resting = false; paused = true
        stopRestTicker()
        unregisterAllSensors()
        persistRuntime()
        Log.e(TAG, "capture recovery blocked; every original reference retained", recovered.exceptionOrNull())
        return false
    }

    private fun recoverFinalizedCapture(expectedCount: Int?): Boolean =
        capturePrefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().any { id ->
            runCatching {
                require(id.matches(Regex("[A-Za-z0-9._-]{1,160}")))
                val raw = File(filesDir, "$id.kcs")
                require(raw.isFile && raw.length() <= dev.kyungmin.watchcoach.core.CaptureValidator.MAX_CAPTURE_BYTES)
                val manifest = WireCodec.decode(File(filesDir, "$id.manifest").readText())
                require(manifest.payload[dev.kyungmin.watchcoach.core.WirePayloadKeys.CAPTURE_ID] == id && manifest.sessionId == sessionId)
                require(manifest.payload[dev.kyungmin.watchcoach.core.WirePayloadKeys.EXERCISE_ID] == exerciseId)
                if (setId.isNotBlank()) require(manifest.setId == setId && manifest.payload[dev.kyungmin.watchcoach.core.WirePayloadKeys.ATTEMPT_ID] == attemptId)
                else require(manifest.payload[dev.kyungmin.watchcoach.core.WirePayloadKeys.ATTEMPT_ID].isNullOrBlank() && manifest.payload[dev.kyungmin.watchcoach.core.WirePayloadKeys.SET_INDEX]?.toIntOrNull() == setIndex)
                val validated = dev.kyungmin.watchcoach.core.CaptureValidator.validate(manifest, raw.readBytes())
                require(expectedCount == null || validated.document.sampleCount == expectedCount)
                require(lastCaptureTimestampNs == 0L || validated.document.endMonotonicNs == lastCaptureTimestampNs)
                true
            }.getOrDefault(false)
        }

    /** Retain the incomplete original and its binding before accepting an explicit replacement/end. */
    private fun quarantineIncompleteCapture(): Boolean = runCatching {
        check(flushCaptureChunk()) { "Incomplete original could not be flushed" }
        val record = JSONObject().put("state", "INCOMPLETE").put("session", sessionId).put("exerciseId", exerciseId)
            .put("setId", setId).put("attemptId", attemptId).put("setIndex", setIndex).put("expectedSamples", captureSampleCount)
            .put("reason", captureRecoveryError).put("chunks", JSONArray(captureChunkFiles.map { it.name }))
            .put("runtime", runtimePrefs.getString("state", null)).put("savedAtMs", System.currentTimeMillis())
        atomicWrite(File(filesDir, "capture-incomplete-${UUID.randomUUID()}.json"), record.toString().toByteArray(Charsets.UTF_8))
        resetCaptureBuffer(deleteChunks = false)
        writeStorageReport()
        true
    }.onFailure { Log.e(TAG, "incomplete capture quarantine failed; runtime retained", it) }.getOrDefault(false)

    private fun markPhoneAlive() {
        if (ownStep) return
        phoneLost = false
        val reconnected = !paired
        lastPhoneHeartbeatAtMs = System.currentTimeMillis()
        if (!paired) paired = true
        broadcastState(force = true)
        if (reconnected) {
            // A crash report that found no phone at launch goes out as soon as one is reachable.
            Thread({ runCatching { CrashReportRelay.relayIfUndelivered(applicationContext) } }, "crash-report-retry").start()
            retryDeliveryOnReconnect()
            replayManualSets()
            sendToPhone(WearSync.PATH_RECONNECT, WearSync.watchUiReady(sessionId, AwayWorkout.fingerprint(this)), coalescible = false)
            sendRestStateOnReconnect()
        } else {
            CrashReportRelay.relayAsyncIfDirty(applicationContext)
        }
    }

    private fun retryDeliveryOnReconnect() {
        completionBackoff.reset()
        captureBackoff.reset()
        handler.removeCallbacks(pendingCaptureRetry)
        retryDataCleanup()
        replayCompletion()
        retryPendingCaptures()
    }

    private fun sendRestStateOnReconnect() {
        if (resting || pausedRestRemainingMs > 0L) sendLiveState(currentPhase(), false, force = true, restTelemetry = true)
    }

    private var lastPhoneAskMs = 0L

    /** A paused, waiting, unilateral or hand-counted workout sends nothing by itself, so the phone could never say that it ended it. */
    private fun askForLostPhone() {
        if (paired || sessionId.isBlank()) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPhoneAskMs < PHONE_ASK_INTERVAL_MS) return
        lastPhoneAskMs = now
        sendToPhone(WearSync.PATH_RECONNECT, WearSync.watchUiReady(sessionId, AwayWorkout.fingerprint(this)), coalescible = false)
    }

    private fun startPhoneWatchdog() {
        phoneWatchdog?.let(handler::removeCallbacks)
        val tick = object : Runnable {
            override fun run() {
                val last = lastPhoneHeartbeatAtMs
                if (last > 0L && System.currentTimeMillis() - last > PHONE_HEARTBEAT_TIMEOUT_MS) {
                    try { resetForPhoneDisconnect() }
                    catch (error: Exception) { runtimeFailure("phone-watchdog", error) }
                }
                if (away.active || phoneLost) awayCheck.run()
                releaseHeartWhilePhoneAway()
                askForLostPhone()
                try { recoverSilentMotion() }
                catch (error: Exception) { runtimeFailure("sensor-silent", error) }
                handler.postDelayed(this, PHONE_WATCHDOG_INTERVAL_MS)
            }
        }
        phoneWatchdog = tick
        handler.post(tick)
    }

    /**
     * Between sets the heart reading is only shown, and only the phone's next REST/SET/SYNC moves the watch on. If the
     * phone is gone, the optical sensor would otherwise stay on for as long as the workout owner lives. A running set
     * and a rest keep measuring offline; the phone's next command re-registers the sensor.
     */
    private fun releaseHeartWhilePhoneAway() {
        if (paired || running || resting || registeredHeartPeriod == null) return
        val sensor = heartRateSensor ?: return
        runCatching { sensorManager.unregisterListener(this, sensor) }
        registeredHeartPeriod = null
        heartRate = 0; lastHeartRateNs = null; lastValidHeartRateNs = null; heartGuard.reset(); lastHeartSentNs = 0L
        broadcastState(force = true)
    }

    private fun resetForPhoneDisconnect() {
        if (!paired && !running && !resting && !paused) return
        paired = false
        phoneLost = true
        lastPhoneHeartbeatAtMs = 0L
        expectPhone()
        check(checkpoint()) { "Disconnect checkpoint failed" }
        broadcastState(force = true)
    }

    private fun sameSet(intent: Intent): Boolean {
        val incomingId = intent.getStringExtra("setId").orEmpty()
        val incomingAttempt = intent.getStringExtra("attemptId").orEmpty()
        return if (incomingId.isNotBlank() || incomingAttempt.isNotBlank()) incomingId == setId && incomingAttempt == attemptId
        else setId.isBlank() && attemptId.isBlank() && intent.getIntExtra("setIndex", 0) == setIndex
    }

    private fun startSession(intent: Intent) {
        val progress = dev.kyungmin.watchcoach.core.UnilateralProgress.decode(intent.getStringExtra("unilateralProgress").orEmpty())
        if (progress?.holdsRest == true) {
            applyUnilateralHold(intent, progress)
            return
        }
        markPhoneAlive()
        val incomingSessionId = intent.getStringExtra("session").orEmpty().ifBlank { sessionId }
        val incomingExerciseId = intent.getStringExtra("exerciseId").orEmpty()
        val incomingSetIndex = intent.getIntExtra("setIndex", 0)
        val resuming = intent.getStringExtra(EXTRA_COMMAND) == "SET" && paused && pausedRestRemainingMs == 0L
        if (
            (running || resuming) && incomingSessionId == sessionId && incomingExerciseId == exerciseId &&
            sameSet(intent)
        ) {
            setIndex = incomingSetIndex
            if (!unansweredTarget(reps = true)) targetReps = intent.getIntExtra("targetReps", targetReps).coerceAtLeast(0)
            if (!unansweredTarget(reps = false)) weightKg = intent.getDoubleExtra("weightKg", Double.NaN).takeUnless { it.isNaN() }
            restSeconds = intent.getIntExtra("restSeconds", restSeconds).coerceAtLeast(0)
            if (resuming) {
                resumeSession()
                return
            }
            Log.i(TAG, "ignored duplicate active-set command session=$sessionId exercise=$exerciseId set=$setIndex")
            sendLiveState(currentWorkingPhase(), true, force = true)
            broadcastState(force = true)
            return
        }
        if (captureSampleCount > 0 && (incomingSessionId != sessionId || incomingExerciseId != exerciseId || !sameSet(intent))) {
            val oldCapture = saveCapture()
            check(captureSampleCount == 0 || oldCapture != null) { "Previous capture could not be saved" }
            oldCapture?.let(::sendCaptureToPhone)
            resetCaptureBuffer(deleteChunks = true)
        }
        val followsRest = resting || lastRestCueSecond == 0L && incomingSessionId == sessionId
        val missedRestEndCue = !intent.getBooleanExtra("restSkipped", false) &&
            resting && incomingSessionId == sessionId &&
            lastRestCueSecond in 1L..3L && restEndAtMs > 0L &&
            restEndAtMs - System.currentTimeMillis() <= REST_END_ARRIVAL_TOLERANCE_MS
        cancelRepCues()
        stopRestTicker(keepHandoff = followsRest)
        if (followsRest) restWake.holdForSetStart()
        if (missedRestEndCue) vibrateRestEnd()
        lastRestCueSecond = -1L
        cancelMeasurementPreparation()
        resting = false
        restEndAtMs = 0L
        paused = false
        pausedRestRemainingMs = 0L
        if (incomingSessionId != sessionId) {
            heartRate = 0; lastHeartRateNs = null; lastValidHeartRateNs = null; heartGuard.reset(); lastHeartSentNs = 0L
            sessionHeartDiag.reset()
        }
        setHeartDiag.reset()
        if (sessionId != incomingSessionId) { tempoPolicy = dev.kyungmin.watchcoach.core.TempoFeedbackPolicy(); lastTempoAlertNs = 0L }
        WatchHomeStore(this).leaveCompletion()
        val preservingTarget = incomingSessionId == sessionId && sameSet(intent)
        sessionId = incomingSessionId
        setEndedKey = ""
        away.markDone(sessionId, intent.getStringExtra("setId").orEmpty(), intent.getStringExtra("attemptId").orEmpty(), done = false)
        unilateralProgress = dev.kyungmin.watchcoach.core.UnilateralProgress.decode(intent.getStringExtra("unilateralProgress").orEmpty())
        exerciseId = incomingExerciseId
        exerciseName = intent.getStringExtra("exerciseName").orEmpty().ifBlank { exerciseId.replace('_', ' ') }
        setIndex = incomingSetIndex
        setId = intent.getStringExtra("setId").orEmpty()
        attemptId = intent.getStringExtra("attemptId").orEmpty()
        if (!preservingTarget || !unansweredTarget(reps = true)) targetReps = intent.getIntExtra("targetReps", 10).coerceAtLeast(0)
        if (!preservingTarget || !unansweredTarget(reps = false)) weightKg = intent.getDoubleExtra("weightKg", Double.NaN).takeUnless { it.isNaN() }
        restSeconds = intent.getIntExtra("restSeconds", 60).coerceAtLeast(0)
        running = true
        reps = 0
        forgetDone()
        lastAccel.fill(0f)
        lastAccelerometerNs = null; lastAccelerometerAccuracy = null; lastHeartRateNs = null
        calibrationStage = if (dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) == dev.kyungmin.watchcoach.core.CapturePurpose.LEGACY_CALIBRATION) CalibrationStage.BASELINE else null
        calibrationCameraState.begin(sessionId, setId, attemptId, exerciseId, exerciseName)
        preparationHoldMs = 0L
        patternSelectionMode = intent.getStringExtra("patternSelectionMode").orEmpty()
        // Any unresolved previous chunks stay on disk instead of being erased
        // when a replacement set starts.
        firstSideActiveMs = 0; firstSideActiveSinceMs = null
        countingPaused = false; countingResetAfterNs = 0L; setEndHeld = false; editStatus = ""
        resetCaptureBuffer(deleteChunks = false)
        patternWearing = intent.getStringExtra("patternWearing").orEmpty()
        startWristContext = intent.getStringExtra("startWristContext").orEmpty()
        startWristDeviceId = if (startWristContext.isEmpty()) "" else WearClockEpoch.current(this).deviceId
        startDirectionSnapshot = intent.getStringExtra("startDirectionSnapshot").orEmpty()
        countingStartNs = null
        tempoSettings = intent.getStringExtra("tempoSettings").orEmpty()
        tempoMuted = false; tempoHint = ""
        tempoPolicy.configure(tempoSettings.takeIf { it.isNotEmpty() }?.let {
            dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec.decode(it).policyConfig()
        } ?: dev.kyungmin.watchcoach.core.TempoFeedbackPolicy.Config())
        configureTracking()
        patternBinding = incomingPatternBinding(intent)
        configureActive()
        patternShadowCommandId = intent.getStringExtra("patternShadowCommandId").orEmpty()
        shadowCount = 0; shadowInterrupted = false
        shadowSampleCalls = 0L; shadowProcessingHistogram.fill(0); shadowEvents.clear()
        configureShadow()
        sensorEventCount = 0
        uiBroadcastCount = 0
        liveStateCount = 0
        maxObservedOutboundQueue = 0
        if (sessionId.isBlank()) sessionId = "watch-${System.currentTimeMillis()}"
        registerSensors()
        sendLiveState(currentWorkingPhase(), true, force = true)
        if (calibrationStage == CalibrationStage.BASELINE) {
            Log.i(CALIBRATION_TAG, "stage=BASELINE session=$sessionId exerciseId=$exerciseId")
        } else if (!measurementReady) {
            sendLiveState(currentWorkingPhase(), true, force = true)
        }
        broadcastState(force = true)
    }

    private fun configureShadow() {
        frozenShadow = null; shadowDetector = null; shadowUseConfirmed = false
        if (patternShadowCommandId.isBlank()) return
        val selected = patternProfiles.beginRequestedShadow(patternShadowCommandId, sessionId, setId, attemptId,
            WearClockEpoch.current(this).id).getOrThrow()
        require(selected.runtime.compatibility.recipe == dev.kyungmin.watchcoach.core.ExerciseMeasurementContracts.resolve(exerciseId).recipe)
        shadowDetector = dev.kyungmin.watchcoach.core.ReviewedPatternDetector(exerciseId, selected.runtime.compatibility, selected.runtime)
        frozenShadow = selected
    }

    private fun incomingPatternBinding(intent: Intent): String {
        val explicit = intent.getStringExtra("patternBinding").orEmpty()
        val context = intent.getStringExtra("patternWearing").orEmpty()
        if (context.isEmpty()) return explicit
        val wearing = dev.kyungmin.watchcoach.core.PatternWearingContext.decode(context)
        val recipe = dev.kyungmin.watchcoach.core.ExerciseMeasurementContracts.resolve(intent.getStringExtra("exerciseId").orEmpty()).recipe
        if (recipe in setOf(dev.kyungmin.watchcoach.core.MeasurementRecipe.MANUAL, dev.kyungmin.watchcoach.core.MeasurementRecipe.SQUAT)) {
            require(explicit.isEmpty())
            return ""
        }
        val actual = dev.kyungmin.watchcoach.core.PatternCompatibilityCodec.encode(wearing.compatibility(recipe, WearClockEpoch.current(this).deviceId))
        require(explicit.isEmpty() || explicit == actual) { "Explicit binding disagrees with actual device and wearing" }
        return actual
    }

    private fun configureActive() {
        disableUseConfirmed = false
        activeSampleCalls = 0
        frozenActive = null; activeDetector = null; activeUseConfirmed = false; activeInterrupted = false
        if (patternBinding.isBlank() || calibrationStage != null || trackingProfile.mode == TrackingMode.MANUAL_REQUIRED ||
            (!running && !(paused && pausedRestRemainingMs == 0L))) return
        val key = dev.kyungmin.watchcoach.core.PatternCompatibilityCodec.decode(patternBinding)
        require(key.recipe == dev.kyungmin.watchcoach.core.ExerciseMeasurementContracts.resolve(exerciseId).recipe)
        val selected = patternProfiles.beginSet(key, sessionId, setId, attemptId, WearClockEpoch.current(this).id, active = true)
            .getOrThrow() ?: return
        activeDetector = dev.kyungmin.watchcoach.core.ReviewedPatternDetector(exerciseId, key, selected.runtime)
        frozenActive = selected
        // No partial-cycle evidence is available in this detector. Preserve any cycle
        // accepted by the frozen profile, plus its 100ms search/120ms emission delay.
        learnedRepWaitNs = maxOf(3_000_000_000L, selected.runtime.maximumDurationNs + 300_000_000L)
        // A complete learned return supplies its own start/turn/end evidence. Do not run the legacy counter in parallel as primary.
        forearmRotationDetector = null; profiledMotionDetector = null
        // Repetition-pattern selection and wrist preparation are independent. Keep the frozen
        // direction gate (or its restored ready state) when switching the primary counter.
        if (startDirectionSnapshot.isEmpty() && !requiresStillStart()) {
            startPoseGate = null; measurementReady = true; measurementArmed = true
        }
    }

    private fun observeActive(sample: SensorSample): dev.kyungmin.watchcoach.core.ReviewedPatternDetection? {
        val detector = activeDetector ?: return null
        return runCatching {
            if (activeSampleCalls < 30_000) activeSampleCalls++ else activeInterrupted = true
            val detection = detector.add(sample)
            if (dev.kyungmin.watchcoach.core.SignalAxis.entries.any { !it.value(sample).isFinite() } || sample.sensorAccuracy == 0) {
                activeInterrupted = true
                return@runCatching null
            }
            if (!activeUseConfirmed) {
                val ack = patternProfiles.confirmUsed(requireNotNull(frozenActive), sample.timestampNs,
                    android.os.SystemClock.elapsedRealtimeNanos()).getOrThrow()
                activeUseConfirmed = true
                sendToPhone(WearSync.PATH_PATTERN_PROFILE_ACK, ack.encode(), coalescible = false)
                enqueueCheckpoint()
            }
            detection
        }.onFailure { activeInterrupted = true; Log.w(TAG, "Active profile processing failed; snapshot retained", it) }.getOrNull()
    }

    private fun observeShadow(sample: SensorSample) {
        val detector = shadowDetector ?: return
        if (dev.kyungmin.watchcoach.core.SignalAxis.entries.any { !it.value(sample).isFinite() } || sample.sensorAccuracy == 0) {
            detector.add(sample) // Reset its unfinished window; do not bridge a known invalid interval.
            shadowInterrupted = true; return
        }
        runCatching {
            val startNs = android.os.SystemClock.elapsedRealtimeNanos()
            val detection = detector.add(sample)
            val processedNs = android.os.SystemClock.elapsedRealtimeNanos()
            require(processedNs >= sample.timestampNs && processedNs >= startNs)
            if (shadowSampleCalls < 30_000) {
                shadowSampleCalls++
                val duration = processedNs - startNs
                val bucket = if (duration == 0L) 0 else 64 - java.lang.Long.numberOfLeadingZeros(duration)
                shadowProcessingHistogram[bucket.coerceAtMost(63)]++
            } else shadowInterrupted = true
            if (detection != null) {
                shadowCount++
                if (shadowEvents.size < 600) shadowEvents += dev.kyungmin.watchcoach.core.PatternTrialEvent(
                    detection.cycle, detection.emittedAtNs, processedNs, detection.distance)
                else shadowInterrupted = true
            }
            if (!shadowUseConfirmed) {
                val ack = patternProfiles.confirmUsed(requireNotNull(frozenShadow), sample.timestampNs,
                    android.os.SystemClock.elapsedRealtimeNanos()).getOrThrow()
                shadowUseConfirmed = true
                sendToPhone(WearSync.PATH_PATTERN_PROFILE_ACK, ack.encode(), coalescible = false)
                enqueueCheckpoint()
            }
        }.onFailure { shadowInterrupted = true; Log.w(TAG, "Comparison profile use retained without confirmation", it) }
    }

    private fun shadowTraceSnapshot(): String? {
        val frozen = frozenShadow ?: return null
        val epoch = WearClockEpoch.current(this)
        return dev.kyungmin.watchcoach.core.PatternTrialTraceCodec.encode(dev.kyungmin.watchcoach.core.PatternTrialTrace(
            frozen.runtime, frozen.sessionId, frozen.setId, frozen.attemptId, frozen.watchClockId,
            epoch.verified && epoch.id == frozen.watchClockId,
            if (isEmulator || Build.FINGERPRINT.contains("robolectric", true)) dev.kyungmin.watchcoach.core.PatternTrialSource.EMULATED
            else dev.kyungmin.watchcoach.core.PatternTrialSource.WATCH_SENSOR_EVENT,
            shadowSampleCalls, shadowProcessingHistogram.toList(), shadowEvents.toList(), shadowInterrupted))
    }

    /** Side comes from the confirmed wearing; a display turned upside down means the crown sits the other way. */
    private fun currentForearmHandwardX(): Int {
        val side = runCatching { dev.kyungmin.watchcoach.core.PatternWearingContext.decode(patternWearing).side }.getOrNull()
        val rotated = runCatching {
            (getSystemService(DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
                .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation == android.view.Surface.ROTATION_180
        }.getOrDefault(false)
        return dev.kyungmin.watchcoach.core.ForearmAxis.handwardX(side, rotated)
    }

    /**
     * Without an accelerometer or gyroscope no sample ever reaches a counter and the set would wait for its start
     * forever, so it is recorded by hand like any exercise the wrist cannot see. An empty sensor list says nothing.
     */
    private fun motionSensorMissing() = !isEmulator && (accelerometer == null || gyroscope == null) &&
        sensorManager.getSensorList(Sensor.TYPE_ALL).isNotEmpty()

    private fun configureTracking(savedSnapshot: String? = null, savedHandwardX: Int? = null) {
        hangReference = null
        forearmHandwardX = savedHandwardX ?: currentForearmHandwardX()
        setEndGate.reset(); postTargetGuard.reset()
        recoveryQuiet = null
        resetMotionWatch()
        learnedRepWaitNs = 3_000_000_000L
        handler.removeCallbacks(setEndTicker)
        handler.post(setEndTicker)
        val genericProfile = ExerciseTrackingProfiles.resolve(exerciseId, exerciseName).let {
            if (holdExercise || motionSensorMissing()) it.copy(mode = TrackingMode.MANUAL_REQUIRED, signal = TrackingSignal.UNOBSERVABLE_FROM_WRIST, countMode = dev.kyungmin.watchcoach.core.CountMode.MANUAL_REQUIRED) else it
        }
        // Legacy self-labeled threshold profiles have no reviewed non-regression evidence.
        // A restored in-progress attempt keeps its snapshot; a new attempt starts generic.
        trackingProfile = if (savedSnapshot != null) {
            dev.kyungmin.watchcoach.core.TrackingProfileSnapshot.decode(savedSnapshot).also {
                require(it.exerciseId == genericProfile.exerciseId) { "recorded profile belongs to another exercise" }
            }
        } else PhoneDetectorSupport.profile(this, genericProfile)
        if (holdExercise || motionSensorMissing()) trackingProfile = genericProfile
        forearmRotationDetector = if (trackingProfile.signal == TrackingSignal.FOREARM_ROTATION) {
            ForearmRotationRepDetector(trackingProfile)
        } else {
            null
        }
        profiledMotionDetector = if (
            trackingProfile.mode != TrackingMode.MANUAL_REQUIRED &&
            trackingProfile.signal != TrackingSignal.FOREARM_ROTATION
        ) {
            ProfiledMotionRepDetector(trackingProfile, forearmHandwardX, cueSeed())
        } else {
            null
        }
        // No exercise name alone has a hardware-reviewed wrist target, so this is not a posture verdict:
        // a workout set only waits for the wrist to hold still for a few seconds after START or the end
        // of a rest, then buzzes and starts counting. The legacy calibration baseline is a separate task.
        val needsCalibrationBaseline = (calibrationStage == CalibrationStage.BASELINE || sessionId.startsWith("calibration-paired-")) &&
            trackingProfile.mode != TrackingMode.MANUAL_REQUIRED
        val direction = startDirectionSnapshot.takeIf { it.isNotEmpty() }?.let(dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec::decode)
        startDirectionStatus = if (direction != null) "WAITING" else dev.kyungmin.watchcoach.core.StartWristOrientationPolicy.uncheckedStartStatus(exerciseId)
        val needsStillStart = direction == null && requiresStillStart()
        measurementReady = !needsCalibrationBaseline && direction == null && !needsStillStart
        measurementArmed = measurementReady || needsStillStart
        startPoseGate = if (measurementReady) null else
            StartPoseStabilityGate(direction?.gateConfig ?: StartPoseGateConfig.forProfile(trackingProfile).copy(requireSetupMotion = false,
                stableDurationMs = if (sessionId.startsWith("calibration-paired-")) StartPoseGateConfig.PAIRED_CALIBRATION_HOLD_MS
                    else if (needsStillStart) StartPoseGateConfig.workoutHoldMs(trackingProfile) else 2_000L))
        preparationPrimeSamples.clear()
        if (measurementReady && trackingProfile.mode != TrackingMode.MANUAL_REQUIRED) {
            forearmRotationDetector?.beginCounting()
            profiledMotionDetector?.beginCounting()
        }
    }

    private fun requiresStillStart() = automaticWorkout()

    private fun automaticWorkout() = dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) == dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT &&
        trackingProfile.mode != TrackingMode.MANUAL_REQUIRED

    private fun startRest(intent: Intent, announce: Boolean = true) {
        val wasResting = resting && intent.getStringExtra("session") == sessionId && sameSet(intent)
        unilateralProgress = null
        countingPaused = false
        if (captureSampleCount > 0 && (!sameSet(intent) || intent.getStringExtra("exerciseId").orEmpty().let { it.isNotBlank() && it != exerciseId })) {
            val oldCapture = saveCapture()
            check(captureSampleCount == 0 || oldCapture != null) { "Completed capture must be saved before rest changes its identity" }
            oldCapture?.let(::sendCaptureToPhone); resetCaptureBuffer(deleteChunks = true)
        }
        markPhoneAlive()
        intent.getStringExtra("session")?.takeIf { it.isNotBlank() }?.let {
            if (it != sessionId) {
                heartRate = 0; lastHeartRateNs = null; lastValidHeartRateNs = null; heartGuard.reset(); lastHeartSentNs = 0L
                sessionHeartDiag.reset()
            }
            sessionId = it
        }
        running = false
        cancelRepCues()
        resting = true
        paused = false
        pausedRestRemainingMs = 0L
        unregisterMotionSensors()
        cancelMeasurementPreparation()
        restSeconds = intent.getIntExtra("restSeconds", 60).coerceAtLeast(0)
        restEndAtMs = intent.getLongExtra("restEndAtMs", 0L)
            .takeIf { it > 0L } ?: (System.currentTimeMillis() + restSeconds * 1_000L)
        val incomingExerciseId = intent.getStringExtra("exerciseId").orEmpty()
        if (incomingExerciseId.isNotBlank()) exerciseId = incomingExerciseId
        intent.getStringExtra("exerciseName")?.takeIf {
            it.isNotBlank() && (incomingExerciseId.isNotBlank() || it != "휴식")
        }?.let { exerciseName = it }
        setIndex = intent.getIntExtra("setIndex", setIndex).coerceAtLeast(0)
        setId = intent.getStringExtra("setId").orEmpty()
        attemptId = intent.getStringExtra("attemptId").orEmpty()
        if (!unansweredTarget(reps = true)) targetReps = intent.getIntExtra("targetReps", targetReps).coerceAtLeast(0)
        if (!unansweredTarget(reps = false)) weightKg = intent.getDoubleExtra("weightKg", Double.NaN).takeUnless { it.isNaN() }
        val incomingLastSetId = intent.getStringExtra("lastSetId").orEmpty()
        val incomingLastAttemptId = intent.getStringExtra("lastSetAttemptId").orEmpty()
        val differentLast = incomingLastSetId.isNotEmpty() &&
            (doneSetId.isEmpty() || incomingLastSetId != doneSetId || incomingLastAttemptId != doneAttemptId)
        if (intent.getIntExtra("lastSetReps", -1) >= 0) applySavedDone(intent)
        else if (doneSession != sessionId || differentLast || doneNext.isNotEmpty() && doneNext != "$setId|$attemptId") forgetDone()
        else doneNext = "$setId|$attemptId"
        registerHeartSensor()
        stopRestTicker()
        if (!wasResting) lastRestCueSecond = -1L
        if (announce) startRestClock()
    }

    private fun startRestClock() {
        restTicker = Runnable { updateRestClock(immediate = false) }
        armRestWake()
        updateRestClock(immediate = true)
    }

    private fun armRestWake() {
        restMaySleep = restWake.arm(restEndAtMs) {
            restTicker?.let(handler::removeCallbacks)
            updateRestClock(immediate = false)
        }
    }

    private fun updateRestClock(immediate: Boolean) {
        if (!resting) return
        try {
            val remaining = restEndAtMs - System.currentTimeMillis()
            val left = ((remaining + 999L) / 1_000L).coerceAtLeast(0L)
            val secondChanged = left != lastRestCueSecond
            if (secondChanged) {
                lastRestCueSecond = left
                if (left == 0L) vibrateRestEnd() else if (left <= 3L) vibrateRestCountdown()
            }
            if (left == 0L) {
                resting = false
                restEndAtMs = 0L
                restWake.cancel(keepHandoff = true)
                restMaySleep = false
                check(persistRuntime()) { "Rest completion checkpoint failed" }
                sendLiveState("REST_COMPLETE", false, force = true, restTelemetry = true)
                broadcastState(force = true)
                expectPhone()
            } else {
                if (immediate || secondChanged) {
                    sendLiveState("RESTING", false, force = true, restTelemetry = true, periodicRest = !immediate)
                    broadcastState(force = immediate)
                }
                val untilBoundary = (remaining % 1_000L).takeIf { it > 0L } ?: 1_000L
                restTicker?.let { handler.postDelayed(it, untilBoundary + REST_TICK_SLACK_MS) }
            }
        } catch (error: Exception) { runtimeFailure("rest-timer", error) }
    }

    private fun pauseSession() {
        cancelRepCues()
        freezeFirstSideClock()
        // The last rep still stands after a pause; its quiet wait starts over when the set resumes.
        // A restored set has not armed its end yet; its counted reps are held like any other.
        setEndHeld = (running && (setEndHeld || setEndGate.armed || recoveryQuiet != null)) || (paused && setEndHeld)
        countingPaused = false
        closeCountingExclusion(android.os.SystemClock.elapsedRealtimeNanos())
        setEndGate.reset(); postTargetGuard.reset()
        tempoPolicy.pause()
        markPhoneAlive()
        if (!running && !resting && unilateralProgress?.holdsRest != true) return
        val wasResting = resting
        if (wasResting) pausedRestRemainingMs = (restEndAtMs - System.currentTimeMillis()).coerceAtLeast(1L)
        handler.removeCallbacks(setEndTicker)
        handler.removeCallbacks(setClockTicker)
        running = false
        resting = false
        paused = true
        stopRestTicker()
        cancelMeasurementPreparation()
        clearMotionDelivery()
        unregisterAllSensors()
        heartRate = 0; lastHeartRateNs = null; lastValidHeartRateNs = null; heartGuard.reset(); lastHeartSentNs = 0L
        sendLiveState("PAUSED", false, force = true, restTelemetry = wasResting)
        broadcastState(force = true)
    }

    private fun resumeSession(restDeadline: Long? = null) {
        markPhoneAlive()
        if (!paused) return
        if (unilateralProgress?.holdsRest == true) {
            paused = false
            registerHeartSensor()
            sendLiveState(currentPhase(), false, force = true)
            broadcastState(force = true)
            return
        }
        paused = false
        if (pausedRestRemainingMs > 0L) {
            restEndAtMs = restDeadline ?: (System.currentTimeMillis() + pausedRestRemainingMs)
            pausedRestRemainingMs = 0L
            val synthetic = Intent(this, WearWorkoutService::class.java).putExtra(EXTRA_COMMAND, "REST")
                .putExtra("session", sessionId).putExtra("exerciseId", exerciseId).putExtra("exerciseName", exerciseName)
                .putExtra("setIndex", setIndex).putExtra("setId", setId).putExtra("attemptId", attemptId)
                .putExtra("targetReps", targetReps).putExtra("weightKg", weightKg ?: Double.NaN)
                .putExtra("restSeconds", restSeconds)
                .putExtra("restEndAtMs", restEndAtMs)
            startRest(synthetic)
        } else {
            running = true
            registerSensors()
            if (measurementReady || trackingProfile.mode == TrackingMode.MANUAL_REQUIRED) {
                if (trackingProfile.mode != TrackingMode.MANUAL_REQUIRED) {
                    resumeHeldSetEnd()
                    handler.removeCallbacks(setEndTicker)
                    handler.post(setEndTicker)
                }
                sendLiveState(currentWorkingPhase(), true, force = true)
            } else {
                startPoseGate = StartPoseStabilityGate(startDirectionSnapshot.takeIf { it.isNotEmpty() }
                    ?.let(dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec::decode)?.gateConfig
                    ?: StartPoseGateConfig.forProfile(trackingProfile).copy(requireSetupMotion = false,
                        stableDurationMs = if (sessionId.startsWith("calibration-paired-")) StartPoseGateConfig.PAIRED_CALIBRATION_HOLD_MS
                            else if (requiresStillStart()) StartPoseGateConfig.workoutHoldMs(trackingProfile) else StartPoseGateConfig().stableDurationMs))
                preparationPrimeSamples.clear()
                measurementArmed = true
                sendLiveState(currentWorkingPhase(), true, force = true)
            }
            broadcastState(force = true)
        }
    }

    private fun finishSession(phase: String, startId: Int = 0, mayGoOn: Boolean = false, doneAttempts: Set<String>? = null) {
        setClockValue = -1L; holdClockValue = -1L; handler.removeCallbacks(setClockTicker)
        unilateralProgress = null
        markPhoneAlive()
        if (sessionId.isBlank()) {
            resetForPhoneDisconnect()
            return
        }
        Log.i(TAG, "finishSession begin phase=$phase session=$sessionId set=$setIndex samples=$captureSampleCount cacheDir=${filesDir.absolutePath}")
        val wasResting = resting || pausedRestRemainingMs > 0
        if (measurementReady) flushForearmRotation()
        countingPaused = false
        running = false
        cancelRepCues()
        resting = false
        paused = false
        stopRestTicker()
        cancelMeasurementPreparation()
        clearMotionDelivery()
        unregisterAllSensors()
        val savedCapture = saveCapture()
        check(captureSampleCount == 0 || savedCapture != null) { "Session end deferred; original capture retained" }
        savedCapture?.let(::sendCaptureToPhone)
        calibrationCameraState.finish(sessionId, reps)
        sendLiveState(phase, false, force = true, restTelemetry = wasResting)
        sendToPhone(
            WearSync.PATH_COMPLETE,
            WearSync.completion(sessionId, exerciseId, setIndex, reps, heartRate, phase, captureSampleCount),
        )
        if (phase == "COMPLETE" && !sessionId.startsWith("calibration-")) WatchHomeStore(this).complete(sessionId, mayGoOn = mayGoOn, doneAttempts = doneAttempts)
        else WatchHomeStore(this).leaveCompletion()
        restEndAtMs = 0L
        if (sessionHeartDiag.total > 0) {
            val summary = sessionHeartDiag.format()
            Log.i(TAG, "heart-rate-session session=$sessionId $summary")
            LocalExitDiagnostics.runtimeNote("heart-rate-session", summary, sessionId, phase, lastCaptureTimestampNs)
        }
        closeSessionId(sessionId, mayGoOn)
        resetSessionFields()
        check(persistRuntime()) { "Session closure checkpoint failed" }
        broadcastState(force = true)
        CrashReportRelay.relayAsyncIfDirty(applicationContext, force = true)
        if (restartMode() == START_NOT_STICKY) stopRuntimeService(startId)
        Log.i(TAG, "finishSession end phase=$phase")
    }

    private fun restartHeartSensor() {
        val sensor = heartRateSensor ?: return
        if (!hasBodySensorPermission() || paused) return
        Log.i(TAG, "heart-rate sensor restart: implausibly low readings persisted")
        runCatching { sensorManager.unregisterListener(this, sensor) }
        registeredHeartPeriod = null
        registerHeartSensor()
    }

    private fun registerHeartSensor() {
        val sensor = heartRateSensor ?: return
        // Keep one continuous registration across set/rest transitions: unregistering on rest->set
        // cold-restarts the optical PPG pipeline during grip/motion and causes 10-35 s HR dropouts.
        if (!hasBodySensorPermission() || registeredHeartPeriod != null) return
        if (registerSensor(sensor, SensorManager.SENSOR_DELAY_NORMAL)) {
            registeredHeartPeriod = ACTIVE_HEART_PERIOD_US
        }
    }

    private fun unregisterAllSensors() {
        registeredHeartPeriod = null
        sensorManager.unregisterListener(this)
    }

    private fun registerSensors() {
        if (hasBodySensorPermission()) {
            val auto = trackingProfile.mode != TrackingMode.MANUAL_REQUIRED && calibrationStage == null &&
                dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) == dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT
            val acceleration = accelerometer
            val rotation = gyroscope
            if (batchMotion) unregisterMotionSensors() else clearMotionDelivery()
            motionRegistrationNs = android.os.SystemClock.elapsedRealtimeNanos()
            batchMotion = auto && acceleration != null && rotation != null &&
                (acceleration.fifoMaxEventCount > 0 || rotation.fifoMaxEventCount > 0)
            val latency = if (auto) MOTION_LATENCY_US else 0
            acceleration?.let { registerSensor(it, SensorManager.SENSOR_DELAY_GAME, latency) }
            rotation?.let { registerSensor(it, SensorManager.SENSOR_DELAY_GAME, latency) }
            motionListeningSinceMs = if (acceleration != null && rotation != null) android.os.SystemClock.uptimeMillis() else 0L
            registerHeartSensor()
        }
    }

    private fun registerSensor(sensor: Sensor, delay: Int, latencyUs: Int = 0): Boolean =
        try { sensorManager.registerListener(this, sensor, delay, latencyUs) }
        catch (error: RuntimeException) { runtimeFailure("sensor-register", error); throw error }

    private fun clearMotionDelivery() {
        batchMotion = false
        motionOrder.clear()
        motionRate.clear()
        handler.removeCallbacks(motionDrain)
    }

    private fun unregisterMotionSensors() {
        clearMotionDelivery()
        accelerometer?.let { sensorManager.unregisterListener(this, it) }
        gyroscope?.let { sensorManager.unregisterListener(this, it) }
    }

    override fun onSensorChanged(event: SensorEvent) {
        try {
            val type = event.sensor.type
            if (batchMotion && (type == Sensor.TYPE_ACCELEROMETER || type == Sensor.TYPE_GYROSCOPE)) {
                if (event.timestamp < motionRegistrationNs) return
                motionOrder.arrived(android.os.SystemClock.elapsedRealtimeNanos() - event.timestamp)
                val added = motionOrder.add(event.timestamp, type == Sensor.TYPE_ACCELEROMETER,
                    MotionEvent(type, event.timestamp, event.accuracy, event.values.copyOf()))
                if (added) drainMotion()
                else Log.w(TAG, "out-of-order motion after FIFO deadline type=$type")
            } else deliverMotion(type, event.timestamp, event.accuracy, event.values)
        } catch (error: Exception) { runtimeFailure("sensor", error) }
    }

    /** Counting, capture and the start gate all see the same motion, at 50 Hz also on a watch that delivers faster. */
    private fun deliverMotion(type: Int, timestampNs: Long, accuracy: Int, values: FloatArray) {
        if (type != Sensor.TYPE_ACCELEROMETER && type != Sensor.TYPE_GYROSCOPE)
            return processSensorEvent(type, timestampNs, accuracy, values)
        motionRate.add(type == Sensor.TYPE_ACCELEROMETER, timestampNs, accuracy, values) { accelerometer, t, quality, v ->
            processSensorEvent(if (accelerometer) Sensor.TYPE_ACCELEROMETER else Sensor.TYPE_GYROSCOPE, t, quality, v)
        }
    }

    private fun drainMotion(flush: Boolean = false) {
        handler.removeCallbacks(motionDrain)
        val now = android.os.SystemClock.elapsedRealtimeNanos()
        val wait = motionOrder.waitNs(MOTION_DELIVERY_NS)
        val through = if (flush) Long.MAX_VALUE else now - wait
        try {
            motionOrder.drain(through) { deliverMotion(it.type, it.timestampNs, it.accuracy, it.values) }
            motionOrder.firstPendingNs()?.let { next ->
                val delay = ((next + wait - now + 999_999L) / 1_000_000L).coerceAtLeast(1L)
                handler.postDelayed(motionDrain, delay)
            }
        } catch (error: Exception) { runtimeFailure("sensor-batch", error) }
    }

    override fun onFlushCompleted(sensor: Sensor) {
        if (!flushingMotion || sensor.type != Sensor.TYPE_ACCELEROMETER && sensor.type != Sensor.TYPE_GYROSCOPE) return
        flushedMotionSensors.add(sensor.type)
        if (flushedMotionSensors.size == 2) finishMotionFlush()
    }

    private fun finishMotionFlush() {
        handler.removeCallbacks(finishMotionFlush)
        drainMotion(flush = true)
        flushingMotion = false
        while (deferredWorkCommands.isNotEmpty()) {
            val (intent, flags, startId) = deferredWorkCommands.removeFirst()
            applyRuntimeCommand(intent, flags, startId)
        }
    }

    private fun runtimeFailure(boundary: String, error: Throwable) {
        if (running && captureSampleCount > 0) captureAttemptInterrupted = true
        running = false; resting = false; paused = true
        cancelRepCues()
        captureRecoveryError = "Runtime interrupted at $boundary"
        handler.removeCallbacks(setEndTicker)
        handler.removeCallbacks(setClockTicker)
        stopRestTicker()
        cancelMeasurementPreparation()
        clearMotionDelivery()
        runCatching { unregisterAllSensors() }
        // Keep the original clocks and identifiers; do not emit a completion or an applied ACK.
        runCatching { checkpoint() }
        LocalExitDiagnostics.event("runtime-interrupted-$boundary", sessionId, currentPhase(), lastCaptureTimestampNs, error)
        broadcastState(force = true)
    }

    private fun processSensorEvent(type: Int, timestampNs: Long, accuracy: Int, values: FloatArray) {
        if (captureRecoveryError != null) return
        sensorEventCount += 1
        when (type) {
            Sensor.TYPE_ACCELEROMETER -> {
                noteMotion(acceleration = true, timestampNs)
                values.copyInto(lastAccel, endIndex = 3)
                lastAccelerometerNs = timestampNs
                lastAccelerometerAccuracy = accuracy.takeIf { it >= 0 }
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (sensorClockNeedsCheck && running) {
                    if (timestampNs < lastCaptureTimestampNs && !separateSensorBoot(currentBootCount())) return
                    sensorClockNeedsCheck = false
                }
                noteMotion(acceleration = false, timestampNs)
                val accelerationFault = dev.kyungmin.watchcoach.core.SensorRecordQuality.hasAccelerationFault(
                    lastAccelerometerAccuracy, lastAccelerometerNs, timestampNs)
                // Snapshot scalars once. The FIFO still owns a copy of each queued event's values.
                val sensorSample = SensorSample(timestampNs, lastAccel[0], lastAccel[1], lastAccel[2],
                    values[0], values[1], values[2], sensorAccuracy = accuracy)
                val countingSample = if (accelerationFault) sensorSample.copy(sensorAccuracy = 0) else sensorSample
                val skipCounting = countingPaused || timestampNs <= countingResetAfterNs
                if (running && !skipCounting) observeShadow(countingSample)
                if (running && (skipCounting || dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId).preservePreparation ||
                        startDirectionSnapshot.isNotEmpty())) {
                    captureSensorSample(sensorSample)
                }
                if (running && skipCounting) {
                    broadcastState()
                    return
                }
                if (running && trackingProfile.mode != TrackingMode.MANUAL_REQUIRED) {
                    if (!measurementReady) {
                        val gate = startPoseGate?.observe(sensorSample, lastAccelerometerNs, lastAccelerometerAccuracy)
                        measurementArmed = gate?.armed == true
                        preparationHoldMs = gate?.stableDurationMs ?: 0L
                        if (gate?.stable == true) {
                            preparationPrimeSamples.addLast(sensorSample)
                            while (preparationPrimeSamples.size > MAX_PREPARATION_PRIME_SAMPLES ||
                                (preparationPrimeSamples.size > 1 &&
                                    sensorSample.timestampNs - preparationPrimeSamples.first().timestampNs > PREPARATION_PRIME_WINDOW_NS)
                            ) {
                                preparationPrimeSamples.removeFirst()
                            }
                        } else {
                            preparationPrimeSamples.clear()
                        }
                        if (gate?.ready == true) {
                            if (startDirectionSnapshot.isNotEmpty()) {
                                startDirectionStatus = "CONFIRMED"
                            }
                            if (calibrationStage == CalibrationStage.BASELINE) {
                                calibrationStage = CalibrationStage.CONTROLLED_REPS
                                Log.i(CALIBRATION_TAG, "stage=CONTROLLED_REPS session=$sessionId exerciseId=$exerciseId")
                            }
                            beginMeasurementCounting()
                            if (startDirectionSnapshot.isNotEmpty()) enqueueCheckpoint()
                            sendLiveState(currentWorkingPhase(), true, force = true)
                            broadcastState(force = true)
                        }
                    } else {
                        if (firstSideActiveSinceMs == null) firstSideActiveSinceMs = android.os.SystemClock.elapsedRealtime()
                        if (startDirectionSnapshot.isNotEmpty() && countingStartNs == null) {
                            require(startDirectionStatus in setOf("CONFIRMED", "BYPASSED"))
                            countingStartNs = sensorSample.timestampNs
                            enqueueCheckpoint()
                        }
                        // Persist the same sample used by the live detector before it can
                        // complete the set. Callback delivery time must not discard a batch.
                        captureSensorSample(sensorSample)
                        val targetReached = targetReached()
                        val candidate = forearmRotationDetector?.candidateStartNs ?: profiledMotionDetector?.setEndCandidateNs(sensorSample.timestampNs, targetReached)
                        val lastMotion = forearmRotationDetector?.lastMotionNs ?: profiledMotionDetector?.setEndMotionNs(targetReached)
                        if (calibrationStage == null && dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) == dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT &&
                            observeRecoveryQuiet(countingSample) &&
                            setEndGate.shouldEnd(sensorSample.timestampNs, candidate,
                                profiledMotionDetector?.maximumCycleNs ?: (trackingProfile.maximumRepMs * 1_000_000L),
                                setEndWaitNs(), lastMotion)) {
                            completeSet()
                            return
                        }
                        val marker = if (activeDetector != null) observeActive(countingSample)
                            else forearmRotationDetector?.add(countingSample) ?: profiledMotionDetector?.add(countingSample)
                        if (activeDetector == null && patternBinding.isNotBlank() && !disableUseConfirmed &&
                            (forearmRotationDetector != null || profiledMotionDetector != null) && countingSample.sensorAccuracy != 0 &&
                            dev.kyungmin.watchcoach.core.SignalAxis.entries.all { it.value(sensorSample).isFinite() }) {
                            patternProfiles.confirmDisabled(dev.kyungmin.watchcoach.core.PatternCompatibilityCodec.decode(patternBinding),
                                sessionId, setId, attemptId, WearClockEpoch.current(this).id, sensorSample.timestampNs,
                                android.os.SystemClock.elapsedRealtimeNanos()).onSuccess { ack ->
                                if (ack != null) {
                                    disableUseConfirmed = true
                                    sendToPhone(WearSync.PATH_PATTERN_PROFILE_ACK, ack.encode(), coalescible = false)
                                }
                            }.onFailure { Log.w(TAG, "Basic detector receipt failed", it) }
                        }
                        if (marker is dev.kyungmin.watchcoach.core.ProfiledMotionRepEvent &&
                            trackingProfile.family == dev.kyungmin.watchcoach.core.MotionFamily.VERTICAL_PRESS_RETURN &&
                            !dev.kyungmin.watchcoach.core.VerticalRepAmplitude.accepts(marker)) {
                            Log.i(TAG, "small vertical rep refused: displacement=${"%.2f".format(java.util.Locale.US, marker.motionDisplacement)} " +
                                "floor=${dev.kyungmin.watchcoach.core.VerticalRepAmplitude.MIN_TOTAL_DISPLACEMENT} profile=${trackingProfile.id}")
                        } else if (marker != null) {
                            val repEndNs = when (marker) {
                                is dev.kyungmin.watchcoach.core.ReviewedPatternDetection -> marker.cycle.endNs
                                is dev.kyungmin.watchcoach.core.ForearmRotationRepEvent -> marker.endTimestampNs
                                is dev.kyungmin.watchcoach.core.ProfiledMotionRepEvent -> marker.endTimestampNs
                                else -> sensorSample.timestampNs
                            }
                            val motionEvent = marker as? dev.kyungmin.watchcoach.core.ProfiledMotionRepEvent
                            val earlier = if (activeDetector == null && motionEvent != null) profiledMotionDetector?.recoveredPushUps.orEmpty() else emptyList()
                            recordEarlierReps(earlier)
                            recordDetectedRepAt(repEndNs, motionEvent?.turnaroundTimestampNs, motionEvent?.cueDelayMs ?: 0L)
                            if (motionEvent != null && activeDetector == null && forearmRotationDetector == null) rememberCueTiming()
                            if (activeDetector != null && marker is dev.kyungmin.watchcoach.core.ReviewedPatternDetection)
                                observeTempo(marker, countingSample)
                            if (!running) return
                        }
                    }
                }
                // Manual sets and the first ready sample may not have been captured above.
                if (running && measurementReady && timestampNs > lastCaptureTimestampNs) {
                    captureSensorSample(if (accuracy >= 0) sensorSample else sensorSample.copy(sensorAccuracy = null))
                }
            }
            Sensor.TYPE_HEART_RATE -> {
                val reading = values.firstOrNull()
                val raw = reading?.takeIf { it.isFinite() && it in 20f..240f }?.toInt() ?: 0
                val ageMs = (android.os.SystemClock.elapsedRealtimeNanos() - timestampNs) / 1_000_000L
                val staleEvent = timestampNs > 0L && (ageMs > HEART_MAX_EVENT_AGE_MS || ageMs < -1_000L)
                val reliableAccuracy = accuracy in 1..3
                var accepted = false
                when {
                    raw == 0 -> {
                        val noContact = accuracy == SensorManager.SENSOR_STATUS_NO_CONTACT
                        setHeartDiag.noteZero(noContact)
                        sessionHeartDiag.noteZero(noContact)
                        heartRate = 0; lastHeartRateNs = null; lastValidHeartRateNs = null
                    }
                    staleEvent -> {
                        setHeartDiag.noteStale(raw)
                        sessionHeartDiag.noteStale(raw)
                    }
                    !reliableAccuracy -> {
                        val noContact = accuracy == SensorManager.SENSOR_STATUS_NO_CONTACT
                        setHeartDiag.noteUnreliable(raw, noContact)
                        sessionHeartDiag.noteUnreliable(raw, noContact)
                        val lastGood = lastValidHeartRateNs
                        val expired = noContact || lastGood == null ||
                            (timestampNs > 0L && timestampNs - lastGood >= HEART_STALE_CLEAR_NS)
                        if (expired) {
                            heartRate = 0; lastHeartRateNs = null; lastValidHeartRateNs = null
                        }
                    }
                    else -> {
                        // The optical sensor sometimes locks onto half the real rate; hold the last good value and, if it persists,
                        // restart the sensor (what pause/resume does).
                        val guarded = heartGuard.offer(timestampNs, raw)
                        heartRate = guarded.stableBpm
                        when (guarded.verdict) {
                            dev.kyungmin.watchcoach.core.HeartRateGuard.Verdict.ACCEPTED -> {
                                setHeartDiag.noteAccepted(raw)
                                sessionHeartDiag.noteAccepted(raw)
                                lastHeartRateNs = timestampNs; lastValidHeartRateNs = timestampNs; accepted = true
                            }
                            dev.kyungmin.watchcoach.core.HeartRateGuard.Verdict.SUSPECT -> {
                                setHeartDiag.noteSuspect(raw)
                                sessionHeartDiag.noteSuspect(raw)
                            }
                            dev.kyungmin.watchcoach.core.HeartRateGuard.Verdict.RESTART_SENSOR -> {
                                setHeartDiag.noteRestart(raw)
                                sessionHeartDiag.noteRestart(raw)
                                LocalExitDiagnostics.runtimeNote("heart-rate-restart", "raw=$raw stable=$heartRate",
                                    sessionId, currentPhase(), lastCaptureTimestampNs)
                                restartHeartSensor()
                            }
                        }
                    }
                }
                val phaseLabel = if (paused) "PAUSED" else if (resting) "RESTING" else "WORKING"
                // One sample every few seconds is plenty for the phone's summary (it tolerates gaps up to 15 s) and saves the radio.
                val due = timestampNs - lastHeartSentNs >= HEART_SAMPLE_SEND_INTERVAL_NS || phaseLabel != lastHeartSentPhase
                if (accepted && heartRate > 0 && reliableAccuracy && ageMs in 0..HEART_MAX_EVENT_AGE_MS && sessionId.isNotBlank() && due) {
                    lastHeartSentNs = timestampNs; lastHeartSentPhase = phaseLabel
                    sendToPhone(WearSync.PATH_HEART_RATE_SAMPLE, listOf("1", sessionId, timestampNs, heartRate, ageMs, accuracy,
                        phaseLabel).joinToString("|"))
                }
            }
        }
        if (running) sendLiveState(currentWorkingPhase(), true)
        broadcastState()
    }

    private fun captureSensorSample(sample: SensorSample) {
        if (sample.timestampNs <= lastCaptureTimestampNs) return
        lastCaptureTimestampNs = sample.timestampNs
        appendCaptureRecord(SensorCaptureRecord(sample, heartRate.takeIf { it in 20..240 && lastHeartRateNs != null },
            lastAccelerometerNs, sample.timestampNs, android.os.SystemClock.elapsedRealtimeNanos(), lastAccelerometerAccuracy,
            lastHeartRateNs))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun stopRestTicker(keepHandoff: Boolean = false) {
        restWake.cancel(keepHandoff)
        restMaySleep = false
        restTicker?.let(handler::removeCallbacks)
        restTicker = null
        synchronized(outboundQueue) {
            outboundQueue.removeIf { it is OutboundTask && it.path == PERIODIC_REST_TASK }
        }
    }

    /** A count typed on the wrist during this set, with the reps done after it, goes out as the user's own count. */
    private fun enqueueTypedCount(): Int? {
        if (setId.isBlank() || attemptId.isBlank() || manualOutbox.latest(sessionId, setId, attemptId) != null) return null
        val count = WristCount(this).get(sessionId, setId, attemptId, reps + repAdjustment) ?: return null
        return count.takeIf { manualOutbox.enqueue(dev.kyungmin.watchcoach.core.ManualSetCommand(UUID.randomUUID().toString(), sessionId, exerciseId,
            setIndex, setId, attemptId, it, 0L, dev.kyungmin.watchcoach.core.ManualSetOperation.COMPLETE)) }
    }

    /**
     * The phone ended this workout, or started another, on a set still open here: what was counted or typed goes as
     * that set's own completion. Without a buzz, and nothing for a set without a count.
     */
    private fun completeCountedSet() {
        val open = running || paused && !resting && pausedRestRemainingMs == 0L
        if (!open || calibrationStage != null || sessionId.startsWith("calibration-") || setId.isNotBlank() && setEndCueKey == setCueKey()) return
        if (unilateralProgress?.holdsRest == true) return // These are the first arm's reps, which already ended.
        if (reps == 0 && WristCount(this).get(sessionId, setId, attemptId, reps + repAdjustment) == null) return
        endingSet = true
        try { completeSet() } finally { endingSet = false }
    }

    private var endingSet = false

    private fun completeSet(manual: Boolean = false) {
        if (!running && !endingSet) return
        handler.removeCallbacks(setEndTicker)
        handler.removeCallbacks(setClockTicker)
        if (countingPaused) resetCountingWindow()
        countingPaused = false
        Log.i(TAG, "completeSet begin manual=$manual session=$sessionId set=$setIndex reps=$reps samples=$captureSampleCount hr=[${setHeartDiag.format()}]")
        if (manual && calibrationStage == null && measurementReady) flushForearmRotation()
        val rotationDiagnostics = forearmRotationDetector?.diagnostics()
        val wasCalibration = calibrationStage != null || sessionId.startsWith("calibration-")
        if (!wasCalibration && setHeartDiag.hasAnomaly) {
            LocalExitDiagnostics.runtimeNote("heart-rate-set", setHeartDiag.format(), sessionId, "SET_COMPLETE", lastCaptureTimestampNs)
        }
        running = false
        cancelRepCues()
        unregisterMotionSensors()
        cancelMeasurementPreparation()
        val hadFirstSideClock = firstSideActiveSinceMs != null || firstSideActiveMs > 0
        freezeFirstSideClock()
        val typed = if (wasCalibration) null else enqueueTypedCount()
        if (!wasCalibration) noteDone(typed ?: (reps + repAdjustment).coerceIn(0, 9_999), true, weightKg)
        if (!wasCalibration) noteSetEnded()
        if (typed != null) check(checkpoint()) { "Raw capture must be preserved before manual completion" }
        else if (!wasCalibration) {
            pendingCompletion = PhoneClock(this).liveToPhone(WearSync.liveState(sessionId, exerciseId, exerciseName, setIndex, reps, targetReps,
                weightKg, heartRate, "SET_COMPLETE", false, restEndAtMs, captureSampleCount, trackingProfile.id,
                trackingProfile.calibrationProfileVersion != null, UUID.randomUUID().toString(), setId, attemptId,
                firstSideDurationMs = if (hadFirstSideClock && setId.isNotBlank()) firstSideActiveMs else null)
                .let { if (lastRepAtMs > 0 && lastRepSet == setCueKey()) sentAt(it, lastRepAtMs) else it })
            if (!checkpoint()) {
                pendingCompletion = null
                throw java.io.IOException("Completion checkpoint failed; raw capture retained")
            }
        }
        val savedCapture = saveCapture()
        // A failed save must not throw out of the set-end timer (that kills the app mid-workout). The raw chunks and
        // pendingCompletion stay on disk and retryPendingCaptures delivers them later.
        if (captureSampleCount != 0 && savedCapture == null) Log.e(TAG, "completion capture save failed; raw chunks retained for retry session=$sessionId set=$setIndex")
        savedCapture?.let(::sendCaptureToPhone)
        if (typed != null) reps = typed // The capture above keeps what was measured.
        if (wasCalibration) {
            Log.i(CALIBRATION_TAG, "stage=CALIBRATION_RESULT session=$sessionId exerciseId=$exerciseId reps=$reps")
        }
        if (wasCalibration) sendLiveState("CALIBRATION_RESULT", false, force = true) else if (typed != null) replayManualSets() else replayCompletion()
        if (wasCalibration) vibrateCompleted() else { if (!endingSet) vibrateSetComplete(); setEndCueKey = setCueKey() }
        calibrationStage = null
        measurementReady = false
        measurementArmed = false
        startPoseGate = null
        broadcastState(force = true)
        if (savedCapture != null || captureSampleCount == 0) resetCaptureBuffer(deleteChunks = true)
        persistRuntime()
        if (!wasCalibration) expectPhone()
        Log.i(
            TAG,
            "runtime load sensorEvents=$sensorEventCount uiBroadcasts=$uiBroadcastCount " +
                "liveStates=$liveStateCount maxOutboundQueue=$maxObservedOutboundQueue",
        )
        if (rotationDiagnostics != null) {
            Log.i(TAG, "forearm rotation diagnostics=$rotationDiagnostics")
        }
        Log.i(TAG, "completeSet end manual=$manual session=$sessionId set=$setIndex reps=$reps")
    }

    private fun beginMeasurementCounting() {
        setEndGate.reset(); postTargetGuard.reset()
        resumeHeldSetEnd()
        // configureActive already chose the frozen profile's wait; preparation must retain it.
        handler.removeCallbacks(setEndTicker)
        handler.post(setEndTicker)
        forearmRotationDetector?.beginCounting()
        profiledMotionDetector?.let { detector ->
            detector.beginCounting()
            if (preparationPrimeSamples.isNotEmpty()) {
                if (ProfiledMotionRepDetector.usesSwingReturn(trackingProfile)) {
                    hangReference = dev.kyungmin.watchcoach.core.HangReference.from(preparationPrimeSamples)
                    hangReference?.let(detector::primeHang)
                } else {
                    detector.prime(preparationPrimeSamples.toList())
                }
            }
        }
        preparationPrimeSamples.clear()
        if (firstSideActiveSinceMs == null) firstSideActiveSinceMs = android.os.SystemClock.elapsedRealtime()
        measurementReady = true
        measurementArmed = true
        vibrateReady()
        if (hangReference != null) enqueueCheckpoint()
    }

    private fun cancelMeasurementPreparation() {
        startPoseGate?.reset()
        preparationPrimeSamples.clear()
    }

    private fun recordDetectedRep() = recordDetectedRepAt(android.os.SystemClock.elapsedRealtimeNanos())

    /** Strokes recognised late. The current return announces them all, so they must not vibrate one by one. */
    private fun recordEarlierReps(earlier: List<dev.kyungmin.watchcoach.core.ProfiledMotionRepEvent>) {
        val before = reps
        // Reps typed on the phone while nothing was counted are these same strokes.
        for (prior in earlier.drop(if (before == 0) repAdjustment.coerceAtLeast(0) else 0)) {
            if (postTargetGuard.accept(prior.endTimestampNs, shownCount(), targetReps) && setEndGate.rep(prior.endTimestampNs)) reps++
        }
        targetPassedUnannounced = shownCount(before) < targetReps && shownCount() >= targetReps
    }

    private fun recordDetectedRepAt(endNs: Long, turnaroundNs: Long? = null, eventCueDelayMs: Long = 0L) {
        if (!running || countingPaused || trackingProfile.mode == TrackingMode.MANUAL_REQUIRED) return
        if (!postTargetGuard.accept(endNs, shownCount(), targetReps)) {
            Log.i(TAG, "post-target rep refused: off-tempo event after rep=${shownCount()} target=$targetReps profile=${trackingProfile.id}")
            return
        }
        if (!setEndGate.rep(endNs)) return
        recoveryQuiet = null
        scheduleArmedEnd()
        val callbackNs = android.os.SystemClock.elapsedRealtimeNanos()
        reps += 1
        lastRepAtMs = System.currentTimeMillis(); lastRepSet = setCueKey()
        // Haptic before the synchronous checkpoint writes below. Vertical presses and return-counted rows hold the cue back
        // so it lands near the bottom/full extension. Exactly the target rep gets the double pulse; reps past the target go back to the short tick.
        val cueDelayMs = when {
            eventCueDelayMs > 0L -> eventCueDelayMs
            trackingProfile.family == dev.kyungmin.watchcoach.core.MotionFamily.VERTICAL_PRESS_RETURN && turnaroundNs != null ->
                dev.kyungmin.watchcoach.core.RepCueDelay.delayMs(turnaroundNs, endNs)
            else -> 0L
        }
        // Crossing, not equality: a correction that already jumped past the target never buzzes late.
        val atTarget = targetReps > 0 && shownCount(reps - 1) < targetReps && shownCount() >= targetReps || targetPassedUnannounced
        targetPassedUnannounced = false
        // A held-back cue belongs to this working set only: cancelRepCues drops it when the set ends or pauses, so it
        // can never replace the set-complete pattern (a newer vibrate() call cuts the one still playing).
        // Watch display, haptic and phone live-state advance together at the cue instant while real `reps` stays authoritative.
        val vibratedNs: Long
        if (cueDelayMs > 0L) {
            heldBackReps += 1
            val repSessionId = sessionId
            val repSetId = setId
            val repAttemptId = attemptId
            handler.postDelayed({
                if (heldBackReps > 0) heldBackReps -= 1
                if (!running || countingPaused || sessionId != repSessionId || setId != repSetId || attemptId != repAttemptId) return@postDelayed
                if (atTarget) vibrateTargetReached(force = true) else vibrateShort(force = true)
                sendLiveState(currentWorkingPhase(), true, force = true, repAnnouncement = true)
                broadcastState(force = true)
            }, REP_CUE_TOKEN, cueDelayMs)
            vibratedNs = android.os.SystemClock.elapsedRealtimeNanos()
        } else {
            cancelRepCues()
            if (atTarget) vibrateTargetReached() else vibrateShort()
            vibratedNs = android.os.SystemClock.elapsedRealtimeNanos()
            // The phone's rep number follows the buzz: a new rep skips the 1 s live-state throttle (one message per rep).
            sendLiveState(currentWorkingPhase(), true, force = true, repAnnouncement = true)
            broadcastState(force = true)
        }
        val completesNow = reps >= targetReps && dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId).stopAtTarget
        if (!completesNow) enqueueCheckpoint()
        Log.i(TAG, "rep=$reps profile=${trackingProfile.id} eventNs=$endNs detectLagMs=${(callbackNs - endNs) / 1_000_000} " +
            "cueDelayMs=$cueDelayMs vibrateCallMs=${(vibratedNs - callbackNs) / 1_000_000} checkpointMs=${(android.os.SystemClock.elapsedRealtimeNanos() - vibratedNs) / 1_000_000}")
        if (completesNow) completeSet()
    }

    private fun sentAt(live: String, atMs: Long): String =
        WearSync.parse(live).toMutableList().also { it[11] = atMs.toString() }.joinToString("|")

    private fun cancelRepCues() {
        handler.removeCallbacksAndMessages(REP_CUE_TOKEN)
        heldBackReps = 0
    }
    private fun setCueKey() = if (setId.isBlank()) "" else "$sessionId|$setId|$attemptId"

    private fun observeTempo(detection:dev.kyungmin.watchcoach.core.ReviewedPatternDetection, sample: SensorSample) {
        if (tempoSettings.isEmpty() || tempoMuted) return
        val settings = dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec.decode(tempoSettings)
        val cycle = detection.cycle
        val feedback = tempoPolicy.observe(dev.kyungmin.watchcoach.core.TempoFeedbackPolicy.Observation(setId, attemptId, reps, cycle.endNs,
            cycle.durationMs, cycle.concentricMs, cycle.eccentricMs,
            phasesValidated = activeUseConfirmed && cycle.departurePhase != dev.kyungmin.watchcoach.core.MusclePhase.UNKNOWN,
            qualitySufficient = activeUseConfirmed && !activeInterrupted && sample.sensorAccuracy in 1..3 && lastAccelerometerAccuracy in 1..3)) ?: return
        if (lastTempoAlertNs > 0 && (feedback.endNs - lastTempoAlertNs) / 1_000_000 < settings.minimumAlertIntervalMs) return
        tempoHint = feedback.deviations.joinToString(" · ") { deviation ->
            val label = getString(
                when (deviation.metric) {
                    dev.kyungmin.watchcoach.core.TempoFeedbackPolicy.Metric.REPETITION -> R.string.watch_tempo_rep
                    dev.kyungmin.watchcoach.core.TempoFeedbackPolicy.Metric.CONCENTRIC -> R.string.watch_tempo_concentric
                    dev.kyungmin.watchcoach.core.TempoFeedbackPolicy.Metric.ECCENTRIC -> R.string.watch_tempo_eccentric
                },
            )
            val dir = getString(
                if (deviation.direction == dev.kyungmin.watchcoach.core.TempoFeedbackPolicy.Direction.LONGER) R.string.watch_tempo_slower
                else R.string.watch_tempo_faster,
            )
            getString(R.string.watch_tempo_alert, label, "%.1f".format(resources.configuration.locales[0], deviation.observedMs / 1000.0), dir)
        }
        lastTempoAlertNs = feedback.endNs
        vibrateReady(); broadcastState(force = true); enqueueCheckpoint()
    }

    private fun currentWorkingPhase(): String = when (calibrationStage) {
        CalibrationStage.BASELINE -> "BASELINE"
        CalibrationStage.CONTROLLED_REPS -> "CONTROLLED_REPS"
        null -> when {
            trackingProfile.mode == TrackingMode.MANUAL_REQUIRED -> "MANUAL_REQUIRED"
            startDirectionSnapshot.isNotEmpty() && !measurementReady -> "START_DIRECTION_WAITING"
            startDirectionSnapshot.isNotEmpty() && startDirectionStatus == "CONFIRMED" -> "WORKING_START_CONFIRMED"
            startDirectionSnapshot.isNotEmpty() && startDirectionStatus == "BYPASSED" -> "WORKING_START_BYPASSED"
            !measurementReady && !measurementArmed -> "POSITIONING"
            !measurementReady -> "PREPARING"
            dev.kyungmin.watchcoach.core.StartWristOrientationPolicy.uncheckedStartStatus(exerciseId) == "UNCONFIRMED" -> "WORKING_START_UNCHECKED"
            else -> "WORKING"
        }
    }

    private fun sendLiveState(
        phase: String,
        recording: Boolean,
        force: Boolean = false,
        restTelemetry: Boolean = false,
        periodicRest: Boolean = false,
        repAnnouncement: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        if (!force && now - lastStateAtMs < LIVE_STATE_MIN_INTERVAL_MS) return
        lastStateAtMs = now
        val critical = phase == "SET_COMPLETE" || phase == "CALIBRATION_RESULT" || phase == "REST_COMPLETE" ||
            restTelemetry && phase in setOf("STOPPED", "COMPLETE")
        val reportedReps = if (recording && !countingPaused) announcedReps() else reps
        val live = WearSync.liveState(
            sessionId,
            exerciseId,
            exerciseName,
            setIndex,
            reportedReps,
            targetReps,
            weightKg,
            heartRate,
            phase,
            recording,
            restEndAtMs,
            captureSampleCount,
            trackingProfile.id,
            trackingProfile.calibrationProfileVersion != null,
            setId = setId, attemptId = attemptId,
            measuredReps = reps.takeIf { it != reportedReps },
        ).let(PhoneClock(this)::liveToPhone)
        val state = WearSync.state(sessionId, exerciseId, setIndex, reportedReps, heartRate, recording)
        if (restTelemetry) sendRestTelemetry(live, state, periodicRest, critical)
        else if (repAnnouncement) {
            sendToPhone(WearSync.PATH_LIVE, live, coalescible = !critical, repAnnouncement = true)
        } else if (!force) sendSetTelemetry(live, state, critical)
        else {
            sendToPhone(WearSync.PATH_LIVE, live, coalescible = !critical)
            sendToPhone(WearSync.PATH_STATE, state)
        }
        liveStateCount += 1
    }

    private fun sendSetTelemetry(live: String, state: String, critical: Boolean) {
        enqueueOutbound(SET_TELEMETRY_TASK, PRIORITY_LIVE, !critical) {
            fun paths(peer: String) = RestTelemetry.peers.setPaths(peer, android.os.SystemClock.elapsedRealtime())
            fun payload(path: String) = if (path == WearSync.PATH_LIVE) live else state
            runCatching {
                val nodes = Tasks.await(Wearable.getNodeClient(this).connectedNodes, 2, TimeUnit.SECONDS)
                nodes.forEach { node ->
                    paths(node.id).forEach { path ->
                        runCatching {
                            Tasks.await(Wearable.getMessageClient(this).sendMessage(node.id, path, payload(path).toByteArray()), 2, TimeUnit.SECONDS)
                        }
                    }
                }
            }
            if (isEmulator) paths(RestTelemetry.EMULATOR_PEER).forEach { path -> emulatorBridge.send(path, payload(path)) }
        }
    }

    private fun sendRestTelemetry(live: String, state: String, periodic: Boolean, critical: Boolean) {
        val key = when {
            periodic -> PERIODIC_REST_TASK
            critical -> TERMINAL_REST_TASK
            else -> IMMEDIATE_REST_TASK
        }
        enqueueOutbound(key, if (periodic) PRIORITY_LIVE else PRIORITY_CONTROL, !critical) {
            fun paths(peer: String) = RestTelemetry.peers.paths(peer, android.os.SystemClock.elapsedRealtime(), immediate = !periodic)
            fun payload(path: String) = if (path == WearSync.PATH_LIVE) live else state
            runCatching {
                val nodes = Tasks.await(Wearable.getNodeClient(this).connectedNodes, 2, TimeUnit.SECONDS)
                nodes.forEach { node ->
                    paths(node.id).forEach { path ->
                        runCatching {
                            Tasks.await(Wearable.getMessageClient(this).sendMessage(node.id, path, payload(path).toByteArray()), 2, TimeUnit.SECONDS)
                        }
                    }
                }
            }
            if (isEmulator) paths(RestTelemetry.EMULATOR_PEER).forEach { path -> emulatorBridge.send(path, payload(path)) }
        }
    }

    private fun outboundPriority(path: String, coalescible: Boolean, repAnnouncement: Boolean = false): Int = when {
        !coalescible -> PRIORITY_CONTROL
        repAnnouncement && path == WearSync.PATH_LIVE -> PRIORITY_REP_LIVE
        path == WearSync.PATH_CAPTURE_MANIFEST_V3 -> PRIORITY_CAPTURE
        path == WearSync.PATH_LIVE || path == WearSync.PATH_STATE || path == WearSync.PATH_SAMPLE ||
            path == WearSync.PATH_HEART_RATE_SAMPLE -> PRIORITY_LIVE
        else -> PRIORITY_CONTROL
    }

    private fun sendToPhone(
        path: String,
        payload: String,
        coalescible: Boolean = true,
        deliveryKey: String? = null,
        repAnnouncement: Boolean = false,
    ) {
        val key = deliveryKey?.let { "$path:$it" }
        if (key != null && !pendingDeliveryKeys.add(key)) return
        val priority = outboundPriority(path, coalescible, repAnnouncement)
        val queued = enqueueOutbound(path, priority, coalescible) {
            try {
                runCatching {
                    Tasks.await(Wearable.getNodeClient(this).connectedNodes, 2, TimeUnit.SECONDS).forEach { node ->
                        Tasks.await(Wearable.getMessageClient(this).sendMessage(node.id, path, payload.toByteArray()), 2, TimeUnit.SECONDS)
                    }
                }
                if (isEmulator) emulatorBridge.send(path, payload)
            } finally {
                if (key != null) pendingDeliveryKeys.remove(key)
            }
        }
        if (!queued && key != null) pendingDeliveryKeys.remove(key)
    }

    private fun enqueueOutbound(path: String, priority: Int, coalescible: Boolean, action: () -> Unit): Boolean {
        val task = OutboundTask(path, priority, outboundSequence.incrementAndGet(), action)
        synchronized(outboundQueue) {
            if (path == IMMEDIATE_REST_TASK || path == TERMINAL_REST_TASK) {
                outboundQueue.removeIf { it is OutboundTask && (it.path == PERIODIC_REST_TASK || it.path == IMMEDIATE_REST_TASK) }
            }
            if ((priority == PRIORITY_LIVE || priority == PRIORITY_REP_LIVE) && coalescible) {
                // The per-second set reading and a counted rep carry the same LIVE message: the newer one replaces the older.
                val replaced = if (path == SET_TELEMETRY_TASK || path == WearSync.PATH_LIVE) setOf(SET_TELEMETRY_TASK, WearSync.PATH_LIVE) else setOf(path)
                outboundQueue.removeIf { queued -> queued is OutboundTask && queued.path in replaced }
            }
            if (outboundQueue.size >= MAX_OUTBOUND_QUEUE) {
                if (priority == PRIORITY_LIVE) return false
                val disposable = outboundQueue
                    .filterIsInstance<OutboundTask>()
                    .filter { it.priority > priority }
                    .maxByOrNull { it.sequence }
                if (disposable != null) outboundQueue.remove(disposable) else {
                    Log.w(TAG, "outbound queue full path=$path")
                    return false
                }
            }
            try {
                outboundExecutor.execute(task)
            } catch (_: RejectedExecutionException) {
                return false
            }
            maxObservedOutboundQueue = maxOf(maxObservedOutboundQueue, outboundQueue.size)
            return true
        }
    }

    private class OutboundTask(
        val path: String,
        val priority: Int,
        val sequence: Long,
        private val action: () -> Unit,
    ) : Runnable, Comparable<OutboundTask> {
        override fun run() = action()

        override fun compareTo(other: OutboundTask): Int {
            val priorityOrder = priority.compareTo(other.priority)
            return if (priorityOrder != 0) priorityOrder else sequence.compareTo(other.sequence)
        }
    }

    private data class SavedCapture(
        val captureId: String,
        val fileName: String,
        val bytes: ByteArray,
        val manifest: String,
    )

    private fun saveCapture(): SavedCapture? {
        if (captureSampleCount == 0 || sessionId.isBlank() || captureRecoveryError != null) return null
        if (captureAttemptInterrupted) {
            captureRecoveryError = "Sensor attempt was interrupted"
            quarantineIncompleteCapture()
            return null // Both boot streams stay recoverable; neither is a complete set analysis.
        }
        return runCatching {
            check(flushCaptureChunk()) { "failed to flush capture chunk" }
            val allRecords = readCaptureChunks(captureSampleCount).flatMap { it.records }
            check(allRecords.size == captureSampleCount) { "capture chunk sample count mismatch" }
            val captureId = finalizingCaptureId ?: "capture-${UUID.randomUUID()}".also { finalizingCaptureId = it }
            check(persistRuntime()) { "Capture identity checkpoint failed" }
            require(captureId.matches(Regex("[A-Za-z0-9._-]{1,160}")))
            val fileName = "$captureId.kcs"
            val bytes = ByteArrayOutputStream().use { output ->
                SensorCaptureFormat.write(output, allRecords, 50.0)
                output.toByteArray()
            }
            atomicWrite(File(filesDir, fileName), bytes)
            val document = SensorCaptureFormat.read(ByteArrayInputStream(bytes))
            val startNs = document.startMonotonicNs ?: 0L
            val endNs = document.endMonotonicNs ?: startNs
            val durationSeconds = ((endNs - startNs).coerceAtLeast(0L)) / 1_000_000_000.0
            val observedRate = if (document.sampleCount > 1 && durationSeconds > 0.0) {
                (document.sampleCount - 1) / durationSeconds
            } else {
                0.0
            }
            val manifest = WireMessages.captureManifest(
                sessionId = sessionId,
                exerciseSessionId = exerciseId,
                setId = setId.ifBlank { "$sessionId-set-$setIndex" },
                captureId = captureId,
                formatVersion = SensorCaptureFormat.FORMAT_VERSION,
                compression = "NONE",
                sampleCount = document.sampleCount,
                sampleRateRequestedHz = document.sampleRateRequestedHz,
                sampleRateObservedHz = observedRate,
                startMonotonicNs = startNs,
                endMonotonicNs = endNs,
                sha256 = SensorCaptureFormat.sha256(bytes),
                assetSizeBytes = bytes.size.toLong(),
                watchDetectedReps = reps,
                exerciseId = exerciseId,
                exerciseName = exerciseName,
                setIndex = setIndex,
                attemptId = attemptId,
            ).let { manifest ->
                val epoch = WearClockEpoch.current(this)
                manifest.copy(payload = manifest.payload + mapOf(
                    "capturePurpose" to dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId).name,
                    "watchClockId" to epoch.id,
                    "watchDeviceId" to epoch.deviceId,
                    "watchEpochVerified" to epoch.verified.toString(),
                    // Watch wall clock minus the phone's, and the round trip it came from; blank when unmeasured.
                    "wallClockOffsetMs" to PhoneClock(this).current()?.offsetMs?.toString().orEmpty(),
                    "wallClockRttMs" to PhoneClock(this).current()?.roundTripMs?.toString().orEmpty(),
                    "patternShadowCommandId" to patternShadowCommandId,
                    "patternShadowSnapshot" to frozenShadow?.runtime?.let { Base64.getEncoder().encodeToString(dev.kyungmin.watchcoach.core.PatternRuntimeCodec.encode(it)) }.orEmpty(),
                    "patternShadowUsed" to shadowUseConfirmed.toString(),
                    "patternShadowCount" to shadowCount.toString(),
                    "patternShadowInterrupted" to shadowInterrupted.toString(),
                    "patternShadowTrace" to shadowTraceSnapshot().orEmpty(),
                    "patternBinding" to patternBinding,
                    "patternWearing" to patternWearing,
                    dev.kyungmin.watchcoach.core.ForearmAxis.PAYLOAD_KEY to forearmHandwardX.toString(),
                    "patternSelectionMode" to patternSelectionMode,
                    "startDirectionStatus" to startDirectionStatus,
                    "startDirectionSnapshot" to startDirectionSnapshot,
                    "countingStartNs" to countingStartNs?.toString().orEmpty(),
                    dev.kyungmin.watchcoach.core.HangReference.KEY to hangReference?.encode().orEmpty(),
                    dev.kyungmin.watchcoach.core.CountingExclusion.PAYLOAD_KEY to dev.kyungmin.watchcoach.core.CountingExclusion.encode(
                        countingExclusions + listOfNotNull(countingExcludedAfterNs?.takeIf { it <= endNs }
                            ?.let { dev.kyungmin.watchcoach.core.CountingExclusion(it, endNs) })),
                    "tempoSettings" to tempoSettings, "tempoMuted" to tempoMuted.toString(), "lastTempoHint" to tempoHint,
                    "startDirectionCandidate" to dev.kyungmin.watchcoach.core.StartWristOrientationPolicy.candidate(exerciseId).name,
                    "startWristContext" to startWristContext,
                    "startWristDeviceId" to startWristDeviceId,
                    "patternActiveCommandId" to frozenActive?.commandId.orEmpty(),
                    "patternBaselineCount" to reps.toString(),
                    "patternBaselineSampleCalls" to activeSampleCalls.toString(),
                    "patternActiveCandidateHash" to frozenActive?.runtime?.candidateHash.orEmpty(),
                    "patternActiveSnapshot" to frozenActive?.runtime?.let { Base64.getEncoder().encodeToString(dev.kyungmin.watchcoach.core.PatternRuntimeCodec.encode(it)) }.orEmpty(),
                    "patternActiveUsed" to activeUseConfirmed.toString(),
                    "patternActiveInterrupted" to activeInterrupted.toString(),
                    dev.kyungmin.watchcoach.core.WirePayloadKeys.TRACKING_PROFILE_ID to trackingProfile.id,
                    dev.kyungmin.watchcoach.core.WirePayloadKeys.TRACKING_PROFILE_SNAPSHOT to
                        dev.kyungmin.watchcoach.core.TrackingProfileSnapshot.encode(trackingProfile),
                ))
            }.let(WireCodec::encode)
            atomicWrite(File(filesDir, "$captureId.manifest"), manifest.toByteArray(Charsets.UTF_8))
            rememberPendingCapture(captureId)
            writeStorageReport()
            Log.i(TAG, "capture saved id=$captureId samples=${document.sampleCount} bytes=${bytes.size}")
            val finalizedChunks = captureChunkFiles.toList()
            captureChunkFiles.clear()
            if (!persistRuntime()) {
                captureChunkFiles.addAll(finalizedChunks)
                throw java.io.IOException("Finalized capture checkpoint failed")
            }
            finalizedChunks.forEach(File::delete)
            sendToPhone(WearSync.PATH_CAPTURE_MANIFEST_V3, manifest)
            SavedCapture(captureId, fileName, bytes, manifest)
        }.onFailure {
            captureRecoveryError = it.message ?: "Capture finalization failed"
            running = false; resting = false; paused = true
            persistRuntime()
            Log.e(TAG, "capture save failed session=$sessionId set=$setIndex samples=$captureSampleCount", it)
        }.getOrNull()
    }

    private fun atomicWrite(destination: File, bytes: ByteArray) {
        val temp = File(destination.parentFile, "${destination.name}.incoming")
        FileOutputStream(temp).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        check(temp.renameTo(destination)) { "failed to commit ${destination.name}" }
    }

    private fun appendCaptureRecord(record: SensorCaptureRecord) {
        if (captureSampleCount >= MAX_CAPTURE_SAMPLES) {
            if (!captureLimitLogged) {
                Log.w(TAG, "capture sample limit reached session=$sessionId set=$setIndex")
                captureLimitLogged = true
            }
            return
        }
        captureRecords += record
        captureSampleCount += 1
        if (captureRecords.size >= CAPTURE_CHUNK_SAMPLES) enqueueCheckpoint()
    }

    private fun flushCaptureChunk(): Boolean = flushCaptureChunk(alwaysPersistRuntime = false)

    private fun flushCaptureChunk(alwaysPersistRuntime: Boolean): Boolean {
        if (!drainPersistence()) return false
        if (captureRecords.isEmpty()) {
            val needsPersist = alwaysPersistRuntime || chunkJournal.isFile || synchronized(persistenceLock) { asyncRuntimeDirty }
            return !needsPersist || synchronized(persistenceLock) { persistRuntimeLocked() }
        }
        return synchronized(persistenceLock) {
            runCatching {
                val safeSession = sessionId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
                val identityKey = "$setId:$attemptId" + captureSegmentId.takeIf { it.isNotBlank() }?.let { ":$it" }.orEmpty()
                val identity = UUID.nameUUIDFromBytes(identityKey.toByteArray(Charsets.UTF_8))
                val chunk = File(filesDir, ".capture-$safeSession-$identity-${captureChunkIndex}.kcs.part")
                val bytes = ByteArrayOutputStream().also { output ->
                    SensorCaptureFormat.write(output, captureRecords.toList(), 50.0)
                }.toByteArray()
                captureChunkFiles += chunk
                try {
                    // The journal pins the original session/set/attempt before the new chunk is committed.
                    atomicWrite(chunkJournal, runtimeState().toString().toByteArray(Charsets.UTF_8))
                    atomicWrite(chunk, bytes)
                } catch (error: Exception) {
                    captureChunkFiles.remove(chunk) // The original records remain in memory for a retry.
                    throw error
                }
                captureChunkIndex++
                captureRecords.clear()
                persistRuntimeLocked()
            }.getOrElse {
                Log.e(TAG, "capture chunk flush failed", it)
                false
            }
        }
    }

    private fun resetCaptureBuffer(deleteChunks: Boolean) {
        drainPersistence()
        synchronized(persistenceLock) {
            failedAsyncChunks.clear()
            asyncRuntimeDirty = false
        }
        captureSegmentId = UUID.randomUUID().toString()
        captureBootCount = currentBootCount()
        sensorClockNeedsCheck = false
        captureAttemptInterrupted = false
        captureRecoveryError = null
        captureRecords.clear()
        if (deleteChunks) captureChunkFiles.forEach(File::delete)
        captureChunkFiles.clear()
        captureSampleCount = 0
        captureChunkIndex = 0
        finalizingCaptureId = null
        captureLimitLogged = false
        lastCaptureTimestampNs = 0L
        countingExclusions.clear()
        countingExcludedAfterNs = if (countingPaused) 0L else null
    }

    private fun sendCaptureToPhone(capture: SavedCapture) = queueCaptureTransfer(capture.captureId) { capture }

    /** Reserve on the owner thread; load and encode at most once on the bounded transfer worker. */
    private fun queueCaptureTransfer(captureId: String, load: () -> SavedCapture) {
        if (serviceDestroyed || !captureSendInFlight.add(captureId)) return
        submitCaptureTransfer(captureId) {
            if (serviceDestroyed) return@submitCaptureTransfer
            val emulator = isEmulator
            var missingOriginal = false
            runCatching {
                val capture = load()
                check(captureId in capturePrefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty()) {
                    "Capture already acknowledged"
                }
                if (emulator) {
                    // Base64 is only the emulator relay format. Physical watches send the original Asset bytes.
                    val payload = listOf(captureId,
                        Base64.getEncoder().encodeToString(capture.manifest.toByteArray(Charsets.UTF_8)),
                        Base64.getEncoder().encodeToString(capture.bytes)).joinToString("|")
                    val relayWrite = emulatorBridge.send(WearSync.PATH_CAPTURE_ASSET_EMULATOR, payload)
                    Log.i(TAG, "capture send id=$captureId emulator=true relayWrite=$relayWrite bytes=${capture.bytes.size}")
                } else {
                    val request = PutDataMapRequest.create(WearSync.captureAssetPath(captureId))
                    request.dataMap.putString("wireManifest", capture.manifest)
                    request.dataMap.putAsset("captureAsset", Asset.createFromBytes(capture.bytes))
                    request.dataMap.putLong("updatedAt", System.currentTimeMillis())
                    Tasks.await(Wearable.getDataClient(this).putDataItem(request.asPutDataRequest().setUrgent()),
                        CAPTURE_TRANSFER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                }
            }.onFailure {
                missingOriginal = it is java.io.FileNotFoundException
                Log.w(TAG, "capture transfer deferred id=$captureId", it)
            }
            handler.post {
                if (serviceDestroyed) return@post
                val settle = Runnable {
                    captureSendInFlight.remove(captureId)
                    if (serviceDestroyed) return@Runnable
                    // Neither a relay write nor a DataItem write is a durable phone ACK.
                    val pending = capturePrefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().contains(captureId)
                    if (pending && !missingOriginal) schedulePendingCaptureRetry()
                    else if (!pending && !emulator && capturePrefs.getString(KEY_ACKED_CAPTURE_IDS, "").orEmpty().lines().contains(captureId)) {
                        val cleanup = capturePrefs.getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty().toMutableSet()
                        cleanup.add(captureId)
                        if (capturePrefs.edit().putStringSet(KEY_PENDING_DATA_CLEANUP, cleanup).commit()) retryDataCleanup()
                    }
                }
                settle.run()
            }
        }
    }

    private fun submitCaptureTransfer(captureId: String, action: () -> Unit) {
        try {
            captureTransferExecutor.execute(Runnable { action() })
        } catch (error: RejectedExecutionException) {
            captureSendInFlight.remove(captureId)
            Log.w(TAG, "capture upload queue full id=$captureId", error)
            schedulePendingCaptureRetry()
        }
    }

    private fun schedulePendingCaptureRetry() {
        if (serviceDestroyed || handler.hasCallbacks(pendingCaptureRetry)) return
        handler.postDelayed(pendingCaptureRetry, captureBackoff.next(paired))
    }

    private fun acknowledgeCapture(captureId: String) {
        if (!captureId.matches(Regex("[A-Za-z0-9._-]{1,160}"))) return
        val pending = capturePrefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().toMutableSet()
        if (!pending.remove(captureId)) return
        val cleanup = capturePrefs.getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty().toMutableSet()
        if (!isEmulator) cleanup.add(captureId)
        val acked = (capturePrefs.getString(KEY_ACKED_CAPTURE_IDS, "").orEmpty().lines().filter { it.isNotBlank() } + captureId).distinct().takeLast(256)
        check(capturePrefs.edit().putStringSet(KEY_PENDING_CAPTURE_IDS, pending).putStringSet(KEY_PENDING_DATA_CLEANUP, cleanup)
            .putString(KEY_ACKED_CAPTURE_IDS, acked.joinToString("\n")).commit()) { "Failed to persist capture acknowledgement" }
        deleteFile("$captureId.kcs"); deleteFile("$captureId.manifest")
        captureSendInFlight.remove(captureId)
        retryDataCleanup(); writeStorageReport()
        if (pending.isEmpty()) {
            handler.removeCallbacks(pendingCaptureRetry)
            captureBackoff.reset()
        }
        if (restartMode() == START_NOT_STICKY) stopRuntimeService()
    }

    /** Only transport copies with a durable phone ACK may be removed. Failed removals stay queued. */
    private fun retryDataCleanup() {
        if (serviceDestroyed || !dataCleanupInFlight.compareAndSet(false, true)) return
        val id = capturePrefs.getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty().firstOrNull()
        if (id == null) { dataCleanupInFlight.set(false); return }
        val settled = java.util.concurrent.atomic.AtomicBoolean(false)
        val timeout = Runnable {
            if (settled.compareAndSet(false, true)) {
                dataCleanupInFlight.set(false)
                Log.w(TAG, "DataItem cleanup timed out; retained id=$id")
            }
        }
        handler.postDelayed(timeout, CAPTURE_TRANSFER_TIMEOUT_MS)
        runCatching {
            val uri = android.net.Uri.parse("wear://*${WearSync.captureAssetPath(id)}")
            com.google.android.gms.wearable.Wearable.getDataClient(this)
                .deleteDataItems(uri, com.google.android.gms.wearable.DataClient.FILTER_LITERAL)
                .addOnCompleteListener { task ->
                    if (!settled.compareAndSet(false, true)) return@addOnCompleteListener
                    handler.removeCallbacks(timeout)
                    dataCleanupInFlight.set(false)
                    if (task.isSuccessful) {
                        val raw = File(filesDir, "$id.kcs"); val manifest = File(filesDir, "$id.manifest")
                        if ((raw.isFile && !raw.delete()) || (manifest.isFile && !manifest.delete())) return@addOnCompleteListener
                        val latest = capturePrefs.getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty().toMutableSet()
                        latest.remove(id)
                        if (capturePrefs.edit().putStringSet(KEY_PENDING_DATA_CLEANUP, latest).commit()) {
                            writeStorageReport(); retryDataCleanup()
                        }
                    } else Log.w(TAG, "Acknowledged DataItem cleanup deferred id=$id", task.exception)
                }
        }.onFailure {
            if (settled.compareAndSet(false, true)) { handler.removeCallbacks(timeout); dataCleanupInFlight.set(false) }
            Log.w(TAG, "DataItem cleanup retained id=$id", it)
        }
    }

    private fun writeStorageReport() {
        runCatching {
            drainPersistence()
            val pending = capturePrefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty()
            val cleanup = capturePrefs.getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty()
            val files = filesDir.listFiles().orEmpty().filter { it.isFile && (it.name.endsWith(".kcs") || it.name.endsWith(".manifest") || it.name.endsWith(".kcs.part")) }
            val referenced = captureChunkFiles.map { it.name }.toSet() + (pending + cleanup).flatMap { listOf("$it.kcs", "$it.manifest") }
            val incomplete = filesDir.listFiles().orEmpty().filter { it.name.startsWith("capture-incomplete-") && it.name.endsWith(".json") }
            val report = JSONObject().put("generatedAtMs", System.currentTimeMillis()).put("queuedCaptures", pending.size)
                .put("incompleteCaptures", incomplete.size).put("captureRecoveryRequired", captureRecoveryError != null)
                .put("missingRuntimeChunks", captureChunkFiles.count { !it.isFile })
                .put("missingQueuedFiles", pending.count { !File(filesDir, "$it.kcs").isFile || !File(filesDir, "$it.manifest").isFile })
                .put("pendingDataCleanup", cleanup.size).put("storedBytes", files.sumOf { it.length() })
                .put("retainedUnknownBytes", files.filter { it.name !in referenced }.sumOf { it.length() })
            atomicWrite(File(filesDir, "capture-storage.json"), report.toString().toByteArray(Charsets.UTF_8))
        }.onFailure { Log.w(TAG, "Watch storage report unavailable", it) }
    }

    private fun rememberPendingCapture(captureId: String) {
        val pending = capturePrefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().toMutableSet()
        if (pending.add(captureId)) check(capturePrefs.edit().putStringSet(KEY_PENDING_CAPTURE_IDS, pending).commit()) { "Failed to save pending capture" }
    }

    private fun retryPendingCaptures() {
        capturePrefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().forEach { captureId ->
            queueCaptureTransfer(captureId) {
                val captureFile = File(filesDir, "$captureId.kcs")
                val manifestFile = File(filesDir, "$captureId.manifest")
                if (!captureFile.isFile || !manifestFile.isFile)
                    throw java.io.FileNotFoundException("Pending capture has missing files; delivery is not acknowledged")
                SavedCapture(captureId, captureFile.name, captureFile.readBytes(), manifestFile.readText())
            }
        }
    }

    private fun resetSessionFields() {
        unilateralProgress = null
        firstSideActiveMs = 0; firstSideActiveSinceMs = null
        countingPaused = false; countingResetAfterNs = 0L; setEndHeld = false; editStatus = ""
        shadowSampleCalls = 0L; shadowProcessingHistogram.fill(0); shadowEvents.clear()
        patternShadowCommandId = ""; frozenShadow = null; shadowDetector = null; shadowUseConfirmed = false; shadowCount = 0; shadowInterrupted = false
        patternBinding = ""; patternWearing = ""; patternSelectionMode = ""; frozenActive = null; activeDetector = null; activeUseConfirmed = false; activeInterrupted = false
        startWristContext = ""; startWristDeviceId = ""
        hangReference = null
        startDirectionSnapshot = ""; countingStartNs = null; startDirectionStatus = "UNCONFIRMED"
        tempoSettings = ""; tempoMuted = false; tempoHint = ""; lastTempoAlertNs = 0L
        tempoPolicy = dev.kyungmin.watchcoach.core.TempoFeedbackPolicy()
        sessionId = ""
        weightUnit = WeightUnit.KG; previousWeightUnit = WeightUnit.KG
        setId = ""; attemptId = ""
        exerciseId = ""
        exerciseName = ""
        setIndex = 0
        cancelRepCues()
        reps = 0
        repAdjustment = 0
        lastSetReps = -1
        forgetDone()
        heartRate = 0; lastHeartRateNs = null; lastValidHeartRateNs = null; heartGuard.reset(); lastHeartSentNs = 0L
        setHeartDiag.reset(); sessionHeartDiag.reset()
        // A failed finalization must not erase the only durable raw chunks.
        resetCaptureBuffer(deleteChunks = false)
        forearmRotationDetector = null
        profiledMotionDetector = null
        trackingProfile = ExerciseTrackingProfiles.resolve("", "")
        calibrationStage = null
        measurementReady = false
        measurementArmed = false
        cancelMeasurementPreparation()
    }

    /** Sensors and foreground notification are removed once the session is over. */
    private fun stopRuntimeService(startId: Int = lastStartId) {
        // Stop first: if Android already queued a newer start, this is refused and foreground must stay up for it.
        if (startId <= 0 || startId != lastStartId || !stopSelfResult(startId)) return
        handler.removeCallbacks(setEndTicker)
        handler.removeCallbacks(setClockTicker)
        stopRestTicker()
        phoneWatchdog?.let(handler::removeCallbacks)
        phoneWatchdog = null
        if (::sensorManager.isInitialized) unregisterAllSensors()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun broadcastState(force: Boolean = false) {
        val now = System.currentTimeMillis()
        recordState.observe(sessionId, setId, attemptId, running || paused && !resting && pausedRestRemainingMs == 0L)
        WatchSessionTally.get(this).observe(sessionId, setId, attemptId, running, resting, paused, reps, weightKg, heartRate, now)
        recordState.currentRecord()?.let { WatchSessionTally.get(this).noteSetRecord(it.sessionId, it.setId) }
        if (!force && now - lastUiBroadcastAtMs < UI_BROADCAST_INTERVAL_MS) return
        LocalExitDiagnostics.workoutPhase(currentPhase(), sessionId, lastCaptureTimestampNs)
        lastUiBroadcastAtMs = now
        uiBroadcastCount += 1
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName).apply {
            recordState.addExtras(this)
            putExtra("paired", paired)
            putExtra("goesOnAlone", away.active || phoneLost && away.plan(sessionId) != null)
            putExtra("running", running)
            putExtra("resting", resting)
            putExtra("paused", paused)
            putExtra("countingPaused", countingPaused)
            putExtra("session", sessionId)
            putExtra("exerciseId", exerciseId)
            putExtra("exerciseName", exerciseName)
            putExtra("setIndex", setIndex)
            putExtra("setId", setId)
            putExtra("attemptId", attemptId)
            putExtra("unilateralProgress", unilateralProgress?.encode().orEmpty())
            putExtra("setEndCued", setEndCueKey.isNotEmpty() && setEndCueKey == setCueKey())
            putExtra("holdExercise", holdExercise)
            putExtra("holdTargetSeconds", holdTargetSeconds)
            putExtra("holdElapsedMs", holdElapsed())
            putExtra("setClockRemaining", setClockRemaining())
            putExtra("setClockTotal", setClockTotal)
            putExtra("unilateralStage", unilateralProgress?.stage?.name.orEmpty())
            putExtra("otherSideTargetReps", unilateralProgress?.watchReps ?: -1)
            putExtra("manualRequired", unilateralProgress?.stage == dev.kyungmin.watchcoach.core.UnilateralStage.OTHER_SIDE_WORKING || trackingProfile.mode == TrackingMode.MANUAL_REQUIRED)
            putExtra("sensorLost", sensorLost && running && !paused)
            putExtra("manualStatus", editStatus.ifEmpty { workoutControls.latest()?.takeIf {
                it.command.sessionId == sessionId && it.command.setId == setId && it.command.attemptId == attemptId &&
                    it.command.action in setOf(dev.kyungmin.watchcoach.core.WatchWorkoutAction.REST_ADJUST, dev.kyungmin.watchcoach.core.WatchWorkoutAction.REST_PAUSE, dev.kyungmin.watchcoach.core.WatchWorkoutAction.REST_RESUME, dev.kyungmin.watchcoach.core.WatchWorkoutAction.EDIT_SET)
            }?.let { it.ack?.status?.name ?: "PENDING" } ?: run {
                manualOutbox.latest(sessionId, setId, attemptId)?.let { it.ack?.status?.name ?: "PENDING" }.orEmpty()
            } })
            putExtra("targetReps", targetReps)
            putExtra("weightKg", weightKg ?: Double.NaN)
            putExtra("weightUnit", weightUnit.label)
            putExtra("previousWeightUnit", previousWeightUnit.label)
            putExtra("restSeconds", restSeconds)
            putExtra("restRev", phoneRev)
            putExtra("watchRestSeq", mySeq)
            putExtra("restEndAtMs", restEndAtMs)
            putExtra("restMaySleep", restMaySleep)
            // A rest paused from the phone keeps the rest screen, frozen at the time that was left.
            putExtra("restPaused", paused && pausedRestRemainingMs > 0L)
            putExtra("pausedRestRemainingMs", pausedRestRemainingMs)
            putExtra("lastSetReps", lastSetReps)
            putExtra("doneReps", doneReps)
            putExtra("doneWeightKnown", doneWeightKnown)
            putExtra("doneWeightKg", doneWeightKg ?: Double.NaN)
            val visibleReps = if (running && !resting && !paused && !countingPaused) announcedReps() else reps
            // A count sent by hand already holds the phone's correction.
            val typedByHand = !running && repAdjustment != 0 && manualOutbox.latest(sessionId, setId, attemptId) != null
            putExtra("reps", if (repAdjustment == 0 || typedByHand || resting || pausedRestRemainingMs > 0L) visibleReps else (visibleReps + repAdjustment).coerceIn(0, 9_999))
            putExtra("heartRate", heartRate)
            putExtra("captureSampleCount", captureSampleCount.coerceAtMost(MAX_CAPTURE_SAMPLES))
            putExtra("phase", currentPhase())
            putExtra("completedSessionId", WatchHomeStore(this@WearWorkoutService).completion()?.sessionId.orEmpty())
            putExtra("showCompletion", WatchHomeStore(this@WearWorkoutService).showsCompletion())
            putExtra("trackingProfileId", trackingProfile.id)
            putExtra("personalized", trackingProfile.calibrationProfileVersion != null)
            putExtra("patternShadowCommandId", patternShadowCommandId)
            putExtra("patternShadowCount", shadowCount)
            putExtra("tempoHint", tempoHint)
            putExtra("tempoEnabled", tempoSettings.takeIf { it.isNotEmpty() }?.let {
                dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec.decode(it).enabled && !tempoMuted
            } == true)
            putExtra("patternShadowEventIndex", shadowEvents.lastIndex)
            putExtra("patternShadowEmissionNs", shadowEvents.lastOrNull()?.sourceEmissionNs ?: -1L)
            if (dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) != dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT && !measurementReady) {
                if (running) putExtra("phase", "BASELINE")
                putExtra("preparationHoldMs", preparationHoldMs)
                putExtra("preparationHoldTargetMs", if (sessionId.startsWith("calibration-paired-")) StartPoseGateConfig.PAIRED_CALIBRATION_HOLD_MS else StartPoseGateConfig.forProfile(trackingProfile).stableDurationMs)
            }
            calibrationCameraState.applyTo(this, sessionId)
        })
    }

    private fun currentPhase(): String = when {
        captureRecoveryError != null -> "CAPTURE_RECOVERY_REQUIRED"
        !resting && manualOutbox.latest(sessionId, setId, attemptId)?.ack?.status == dev.kyungmin.watchcoach.core.ManualSetStatus.CONFLICT -> "MANUAL_CONFLICT"
        !resting && manualOutbox.latest(sessionId, setId, attemptId)?.let { it.ack == null } == true -> "MANUAL_PENDING"
        paused -> "PAUSED"
        resting -> "RESTING"
        unilateralProgress?.holdsRest == true -> requireNotNull(unilateralProgress).stage.name
        running -> currentWorkingPhase()
        sessionId.isNotBlank() -> "READY"
        else -> "IDLE"
    }

    private fun hasBodySensorPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) == PackageManager.PERMISSION_GRANTED

    private fun flushForearmRotation() {
        if (countingPaused) return
        val rotationMarker = forearmRotationDetector?.finish()
        val profiledMarker = profiledMotionDetector?.finish()
        if (rotationMarker != null || profiledMarker != null) {
            reps += 1
            Log.i(
                TAG,
                "rep flushed external=${rotationMarker != null} profiled=${profiledMarker != null}",
            )
        }
    }

    private fun vibrateRestCountdown() {
        val vibrator = getSystemService(android.os.Vibrator::class.java) ?: return
        val amplitude = if (vibrator.hasAmplitudeControl()) 255 else VibrationEffect.DEFAULT_AMPLITUDE
        vibrator.vibrate(VibrationEffect.createOneShot(70L, amplitude))
    }

    /** Three short pulses then one long pulse: stronger and longer than a rep tick. */
    private fun vibrateRestEnd() {
        val vibrator = getSystemService(android.os.Vibrator::class.java) ?: return
        val timings = longArrayOf(0L, 100L, 70L, 100L, 70L, 200L)
        val amplitudes = intArrayOf(0, 255, 0, 255, 0, 255)
        vibrator.vibrate(
            if (vibrator.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, amplitudes, -1)
            else VibrationEffect.createWaveform(timings, -1),
        )
    }

    private fun vibrateShort(force: Boolean = false) {
        if (!running && !force) return
        val vibrator = getSystemService(android.os.Vibrator::class.java) ?: return
        // Full strength and 100 ms: a 55 ms pulse barely spins the watch motor up, so it was hard to feel mid-set.
        // The target pulse stays distinct as two long pulses.
        val amplitude = if (vibrator.hasAmplitudeControl()) REP_TICK_AMPLITUDE else VibrationEffect.DEFAULT_AMPLITUDE
        vibrator.vibrate(VibrationEffect.createOneShot(REP_TICK_MS, amplitude))
    }

    private fun vibrateTargetReached(force: Boolean = false) {
        if (!running && !force) return
        val vibrator = getSystemService(android.os.Vibrator::class.java) ?: return
        // Two long full-strength pulses: the target is reached but the set can still go on.
        val timings = longArrayOf(0L, 300L, 100L, 300L)
        vibrator.vibrate(
            if (vibrator.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, intArrayOf(0, 255, 0, 255), -1)
            else VibrationEffect.createWaveform(timings, -1),
        )
    }

    private fun vibrateSetComplete() {
        val vibrator = getSystemService(android.os.Vibrator::class.java) ?: return
        // Three long full-strength pulses (about 1.1 s), like an incoming call: the set is over.
        val timings = longArrayOf(0L, 300L, 100L, 300L, 100L, 300L)
        vibrator.vibrate(
            if (vibrator.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, intArrayOf(0, 255, 0, 255, 0, 255), -1)
            else VibrationEffect.createWaveform(timings, -1),
        )
    }

    private fun vibrateReady() {
        if (!running) return
        val vibrator = getSystemService(android.os.Vibrator::class.java) ?: return
        val timings = longArrayOf(0L, 100L, 70L, 180L)
        val amplitudes = intArrayOf(0, 255, 0, 255)
        vibrator.vibrate(
            if (vibrator.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, amplitudes, -1)
            else VibrationEffect.createWaveform(timings, -1),
        )
    }

    private fun vibrateCompleted() {
        getSystemService(android.os.Vibrator::class.java)?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0L, 150L, 70L, 220L), -1),
        )
    }

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.watch_notif_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    /**
     * WEAR-001: when the watch falls back to the watch face, a plain service notification leaves no way back to the
     * running workout. As an Ongoing Activity it shows on the watch face / recents and one tap reopens the workout.
     */
    private val foregroundNotification: Notification by lazy {
        val open = android.app.PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.watch_notif_working))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setContentIntent(open)
        runCatching {
            androidx.wear.ongoing.OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, builder)
                .setStaticIcon(android.R.drawable.ic_media_play)
                .setTouchIntent(open)
                .setStatus(androidx.wear.ongoing.Status.Builder().addTemplate(getString(R.string.watch_ongoing_status)).build())
                .build()
                .apply(applicationContext)
        }.onFailure { Log.w(TAG, "Ongoing activity unavailable; plain foreground notification kept", it) }
        builder.build()
    }

    private fun buildNotification(): Notification = foregroundNotification

    private val isEmulator: Boolean
        get() = Build.FINGERPRINT.contains("generic", ignoreCase = true) || Build.MODEL.contains("sdk_gwear", ignoreCase = true)

    private class HeartRateDiagnostics {
        var accepted = 0; private set
        var unreliable = 0; private set
        var noContact = 0; private set
        var zeroOrInvalid = 0; private set
        var stale = 0; private set
        var suspect = 0; private set
        var restarts = 0; private set
        var rawMin = Int.MAX_VALUE; private set
        var rawMax = 0; private set

        fun reset() {
            accepted = 0; unreliable = 0; noContact = 0; zeroOrInvalid = 0
            stale = 0; suspect = 0; restarts = 0; rawMin = Int.MAX_VALUE; rawMax = 0
        }

        private fun noteRaw(raw: Int) {
            if (raw in 20..240) {
                if (raw < rawMin) rawMin = raw
                if (raw > rawMax) rawMax = raw
            }
        }

        fun noteAccepted(raw: Int) { accepted += 1; noteRaw(raw) }
        fun noteUnreliable(raw: Int, isNoContact: Boolean) {
            unreliable += 1; if (isNoContact) noContact += 1; noteRaw(raw)
        }
        fun noteZero(isNoContact: Boolean) { zeroOrInvalid += 1; if (isNoContact) noContact += 1 }
        fun noteStale(raw: Int) { stale += 1; noteRaw(raw) }
        fun noteSuspect(raw: Int) { suspect += 1; noteRaw(raw) }
        fun noteRestart(raw: Int) { restarts += 1; noteRaw(raw) }

        val total: Int get() = accepted + unreliable + zeroOrInvalid + stale + suspect + restarts
        val hasAnomaly: Boolean get() =
            unreliable > 0 || noContact > 0 || zeroOrInvalid > 0 || stale > 0 || suspect > 0 || restarts > 0 || accepted == 0

        fun format(): String {
            val range = if (rawMax > 0) "$rawMin..$rawMax" else "none"
            return "acc=$accepted raw=$range un=$unreliable nc=$noContact z=$zeroOrInvalid st=$stale sus=$suspect rst=$restarts"
        }
    }

    companion object {
        private val FOLLOWS_PHONE = setOf("START", "SET", "REST", "SYNC", "PAUSE", "RESUME")
        /** A phone in reach answers within a second and sends again after three. */
        private const val PHONE_ANSWER_MS = 5_000L
        /** Far longer than the quiet that ends a set by itself. */
        private const val ABANDONED_SET_MS = 30_000L
        /** Changes the wrist shows at once; they never keep it waiting. */
        private val WRIST_EDITS = setOf(dev.kyungmin.watchcoach.core.WatchWorkoutAction.EDIT_SET, dev.kyungmin.watchcoach.core.WatchWorkoutAction.REST_ADJUST,
            dev.kyungmin.watchcoach.core.WatchWorkoutAction.REST_PAUSE, dev.kyungmin.watchcoach.core.WatchWorkoutAction.REST_RESUME)
        private val MUTATING_COMMANDS = setOf("START", "SET", "SYNC", "REST", "PAUSE", "RESUME", "STOP", "END", "COMPLETE", "SET_COMPLETE")
        private const val KEY_MAY_GO_ON = "sessionMayGoOn"
        private const val TAG = "WatchCoachCapture"
        private const val EVENT_TAG = "WatchCoachEvent"
        private const val CALIBRATION_TAG = "WatchCoachCalibration"
        const val ACTION_STATE = "dev.kyungmin.watchcoach.wear.RUNTIME_STATE"
        const val ACTION_WORKOUT_CONTROL = "dev.kyungmin.watchcoach.wear.WORKOUT_CONTROL"
        const val EXTRA_COMMAND = "command"
        private const val CHANNEL_ID = "watchcoach_wear_workout"
        private const val NOTIFICATION_ID = 4102
        private const val REP_TICK_AMPLITUDE = 255
        private const val REP_TICK_MS = 100L
        private val REP_CUE_TOKEN = Any()
        /** Lands the rest tick just past a whole second so the countdown has already changed. */
        private const val REST_TICK_SLACK_MS = 5L
        /** If the phone's SET arrives this close to the watch's deadline, still play the 0 s rest-end buzz. */
        private const val REST_END_ARRIVAL_TOLERANCE_MS = 750L
        private const val ACTIVE_HEART_PERIOD_US = 200_000
        private const val HEART_MAX_EVENT_AGE_MS = 10_000L
        private const val HEART_STALE_CLEAR_NS = 15_000_000_000L
        private const val MOTION_LATENCY_US = 100_000
        private const val MOTION_DELIVERY_NS = 125_000_000L
        /** Longer than any batch is late: the set may not end by stillness across such a hole. */
        private const val MOTION_GAP_MS = 3_000L
        private const val MOTION_SILENT_MS = 10_000L
        private const val MAX_MOTION_RETRIES = 3
        private const val MOTION_FLUSH_TIMEOUT_MS = 200L
        private val MOTION_BOUNDARY_COMMANDS = setOf("START", "SET", "REST", "PAUSE", "SYNC", "STOP", "END",
            "COMPLETE", "SET_COMPLETE", "MANUAL_SUBMIT", "COUNTING_PAUSE", "COUNTING_RESUME", "START_DIRECTION_BYPASS")
        private const val PHONE_HEARTBEAT_TIMEOUT_MS = 12_000L
        private const val PHONE_WATCHDOG_INTERVAL_MS = 3_000L
        private const val PHONE_ASK_INTERVAL_MS = 30_000L
        private const val CAPTURE_PREFS = "capture-outbox"
        private const val KEY_PENDING_CAPTURE_IDS = "pendingCaptureIds"
        private const val KEY_PENDING_DATA_CLEANUP = "pendingDataCleanup"
        private const val KEY_ACKED_CAPTURE_IDS = "ackedCaptureIds"
        private const val CAPTURE_TRANSFER_TIMEOUT_MS = 12_000L
        private const val CAPTURE_CHUNK_SAMPLES = 1000
        private const val MAX_CAPTURE_SAMPLES = 60_000
        private const val UI_BROADCAST_INTERVAL_MS = 125L
        private const val MAX_OUTBOUND_QUEUE = 32
        private const val HEART_SAMPLE_SEND_INTERVAL_NS = 5_000_000_000L
        private const val LIVE_STATE_MIN_INTERVAL_MS = 1_000L
        private const val PERIODIC_REST_TASK = "periodic-rest"
        private const val IMMEDIATE_REST_TASK = "immediate-rest"
        private const val TERMINAL_REST_TASK = "terminal-rest"
        private const val SET_TELEMETRY_TASK = "set-telemetry"
        private const val PRIORITY_CONTROL = 0
        private const val PRIORITY_REP_LIVE = 1
        private const val PRIORITY_CAPTURE = 2
        private const val PRIORITY_LIVE = 3
        private const val CALIBRATION_BASELINE_MS = 2_000L
        private const val MEASUREMENT_PREPARATION_MS = 2_000L
        private const val PREPARATION_PRIME_WINDOW_NS = 1_200_000_000L
        private const val MAX_PREPARATION_PRIME_SAMPLES = 150
    }
}
