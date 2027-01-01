package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener2
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import dev.kyungmin.watchcoach.core.DetectorCompatibility
import dev.kyungmin.watchcoach.core.EmulatorBridgeClient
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
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import android.util.Log
import org.json.JSONObject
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
    private val cardio by lazy { CardioSensors(this, sensorManager) }
    private var cardioSettings: dev.kyungmin.watchcoach.core.CardioSettings? = null

    private var batchMotion = false
    private var motionRegistrationNs = 0L
    private val motionPipeline = WearMotionBatchPipeline()
    private val motionDrain = Runnable { drainMotion() }
    private var flushingMotion = false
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
    private val setEndGate = dev.kyungmin.watchcoach.core.SetEndGate()
    private val postTargetGuard = dev.kyungmin.watchcoach.core.PostTargetTempoGuard()
    private var learnedRepWaitNs = 3_000_000_000L
    /** Once a rep is counted, the pause allowed before ending depends on progress toward the target. */
    private fun setEndWaitNs(): Long {
        val basicDetector = !patterns.hasActiveDetector
        if (basicDetector && profiledMotionDetector?.rackSettled == true) return 0L
        return dev.kyungmin.watchcoach.core.SetEndGate.waitNs(shownCount(), targetReps,
            if (basicDetector) 3_000_000_000L else learnedRepWaitNs, trackingProfile.exerciseId,
            allowLongMidSetPause = basicDetector && profiledMotionDetector?.allowsLongMidSetPause == true)
    }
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

    private fun noteMotion(acceleration: Boolean, timestampNs: Long) {
        if (motionPipeline.noteMotion(acceleration, timestampNs, setEndGate.armed, setEndGate::resumeAt)) {
            broadcastState(force = true)
        }
    }

    /** Runs on the phone watchdog's existing tick, so it adds no wake-up of its own. */
    private fun recoverSilentMotion() {
        if (isEmulator || !running || paused || captureRecoveryError != null ||
            calibrationStage != null || trackingProfile.mode == TrackingMode.MANUAL_REQUIRED ||
            dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) != dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT) return
        val outcome = motionPipeline.checkSilentMotion()
        if (outcome.newlyLost) {
            LocalExitDiagnostics.event("motion-silent", sessionId, currentPhase(), lastCaptureTimestampNs)
            broadcastState(force = true)
        }
        val attempt = outcome.retryAttempt ?: return
        Log.w(TAG, "motion sensor silent, registering again attempt=$attempt session=$sessionId set=$setIndex reps=$reps")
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
                val nowNs = motionPipeline.stillnessNowNs(android.os.SystemClock.elapsedRealtimeNanos(), batchMotion)
                val candidate = forearmRotationDetector?.candidateStartNs ?: profiledMotionDetector?.setEndCandidateNs(nowNs, targetReached())
                val lastMotion = forearmRotationDetector?.lastMotionNs ?: profiledMotionDetector?.setEndMotionNs(targetReached())
                if (!motionPipeline.isMotionInterrupted() && setEndGate.shouldEnd(nowNs, candidate,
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
    private var restOffset = 0L
    private val restRingBase = dev.kyungmin.watchcoach.core.RestRingBase()
    private var restEndAtMs = 0L
        get() {
            if (field <= 0L) return field
            val offset = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
            val shift = offset - restOffset
            if (kotlin.math.abs(shift) >= 2_000L) {
                field += shift
                restOffset = offset
            }
            return field
        }
        set(value) {
            field = value
            restOffset = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
        }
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
    private var lastUiBroadcastElapsedMs = 0L
    private var lastRestSnapshot: android.os.Bundle? = null
    private var sensorEventCount = 0
    private var uiBroadcastCount = 0
    private var liveStateCount = 0
    private var lastCaptureTimestampNs = 0L
    private val lastAccel = FloatArray(3)
    private var lastAccelerometerNs: Long? = null
    private var lastAccelerometerAccuracy: Int? = null
    private val haptics = WearHaptics(this)
    private val foregroundNotifier = WearForegroundNotifier(this)
    private val heartRateTracker = WearHeartRateTracker()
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
    private val restClock by lazy { PhoneClock(this) }
    private var pendingRestAlignment = false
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
    private val capturePrefs by lazy { getSharedPreferences(WearCaptureTransferCoordinator.CAPTURE_PREFS, MODE_PRIVATE) }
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
    private val persistenceExecutor = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue(),
        { runnable -> Thread(runnable, "watchcoach-persistence").apply { isDaemon = true } },
    )
    @Volatile private var serviceDestroyed = false
    private val runtimePrefs by lazy { getSharedPreferences("workout-runtime", MODE_PRIVATE) }
    private val persistence: WearPersistenceCoordinator = WearPersistenceCoordinator(
        filesDirProvider = { filesDir },
        runtimePrefsProvider = { runtimePrefs },
        executorProvider = { persistenceExecutor },
        captureRecords = captureRecords,
        captureChunkFiles = captureChunkFiles,
        isServiceDestroyed = { serviceDestroyed },
        buildStateJson = {
            setClock.followClock()
            runtimeState().toString()
        },
        commandRevisionProvider = { lastCommandRevision },
        appliedCommandProvider = { lastAppliedCommand },
        nextChunkFileProvider = { WearCaptureStorage.chunkFile(filesDir, sessionId, setId, attemptId, captureSegmentId, captureChunkIndex) },
        onChunkIndexIncremented = { captureChunkIndex++ },
    )
    // This lifter's return timing per exercise and counter version, so rep 1 of the next set buzzes on their beat.
    private val cueTimingPrefs by lazy { getSharedPreferences("cue-timing", MODE_PRIVATE) }
    private var savedCueTiming: String? = null
    // Rest handling leaves the underlying return timing model intact.
    private fun cueTimingKey() = "${trackingProfile.exerciseId}|${DetectorCompatibility.withoutRestMarkers(trackingProfile.id)}"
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
    private val outbound: WearOutboundDispatcher = WearOutboundDispatcher(
        context = this,
        outboundQueue = outboundQueue,
        executorProvider = { outboundExecutor },
        pendingDeliveryKeys = pendingDeliveryKeys,
        emulatorBridge = emulatorBridge,
        isEmulator = { isEmulator },
    )
    private val completionRetry = Runnable { replayCompletion() }
    private var holdClockValue = -1L
    private var setClockValue = -1L
    private var setClockWarned = false
    private var setClockFinished = false
    private val setClockTicker: Runnable = Runnable { setClock.onTick() }
    private val setClock: WearSetClockController = WearSetClockController(
        handler = handler,
        host = object : WearSetClockHost {
            override var holdClockValue get() = this@WearWorkoutService.holdClockValue; set(v) { this@WearWorkoutService.holdClockValue = v }
            override var setClockValue get() = this@WearWorkoutService.setClockValue; set(v) { this@WearWorkoutService.setClockValue = v }
            override var setClockWarned get() = this@WearWorkoutService.setClockWarned; set(v) { this@WearWorkoutService.setClockWarned = v }
            override var setClockFinished get() = this@WearWorkoutService.setClockFinished; set(v) { this@WearWorkoutService.setClockFinished = v }
            override val setClockTicker get() = this@WearWorkoutService.setClockTicker
            override fun isSetClockActive() = !serviceDestroyed && !paused &&
                (running || unilateralProgress?.stage == dev.kyungmin.watchcoach.core.UnilateralStage.OTHER_SIDE_WORKING)
            override fun onSetClockCue() = haptics.setClock()
            override fun onSetClockCheckpoint() = enqueueCheckpoint()
            override fun onSetClockBroadcast() = broadcastState(force = true)
            override fun onSetClockFinished() = awayCoordinator.expectPhone()
        },
    )

    private var unilateralProgress: dev.kyungmin.watchcoach.core.UnilateralProgress? = null
    /** The set whose end this service already announced with the long pattern; the screen must not buzz over it. */
    private var setEndCueKey = ""
    private val manualOutbox by lazy { ManualSetOutbox(this) }
    private val patterns = WearPatternSessionController(this)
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
    private val manualRetry = Runnable { replayManualSets() }
    private val workoutControls by lazy { WatchWorkoutOutbox(this) }
    private val workoutControlRetry = Runnable { replayWorkoutControls() }
    private val pendingCaptureRetry: Runnable = Runnable { retryPendingCaptures() }
    private val captureTransfer: WearCaptureTransferCoordinator = WearCaptureTransferCoordinator(
        context = this,
        handler = handler,
        pendingCaptureRetry = pendingCaptureRetry,
        capturePrefsProvider = { capturePrefs },
        executorProvider = { captureTransferExecutor },
        emulatorBridge = emulatorBridge,
        isEmulator = { isEmulator },
        isServiceDestroyed = { serviceDestroyed },
        isPaired = { paired },
        drainPersistence = ::drainPersistence,
        chunkFilesProvider = { captureChunkFiles },
        captureRecoveryErrorProvider = { captureRecoveryError },
        onPendingDrained = { if (restartMode() == START_NOT_STICKY) stopRuntimeService() },
    )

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
        foregroundNotifier.createChannel()
        // Answer the foreground deadline before sensor discovery, recovery, storage or transport work.
        foregroundNotifier.enterForeground(isEmulator)
        sensorManager = getSystemService(SensorManager::class.java)
        accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        heartRateSensor = sensorManager.getDefaultSensor(Sensor.TYPE_HEART_RATE)
        if (isEmulator) emulatorBridge.start()
        restoreRuntime()
        captureTransfer.retryDataCleanup()
        captureTransfer.writeStorageReport()
        startPhoneWatchdog()
        retryPendingCaptures()
        broadcastState(force = true)
        if (pendingCompletion != null || away.unanswered()) replayCompletion()
        replayManualSets()
        replayWorkoutControls()
        awayCoordinator.expectPhone()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A foreground request can reach this same instance after an idle stop but before onDestroy, so onCreate
        // alone cannot answer it. Android kills the app when any such request goes unanswered.
        lastStartId = startId
        try { foregroundNotifier.enterForeground(isEmulator) } catch (error: RuntimeException) {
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
        if (intent != null && running && batchMotion && type in WearMotionBatchPipeline.MOTION_BOUNDARY_COMMANDS) {
            motionPipeline.deferCommand(Intent(intent), flags, startId)
            if (!flushingMotion) {
                flushingMotion = true
                motionPipeline.resetFlushedSensors()
                if (runCatching { sensorManager.flush(this) }.getOrDefault(false))
                    handler.postDelayed(finishMotionFlush, WearMotionBatchPipeline.MOTION_FLUSH_TIMEOUT_MS)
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
        if (awayCoordinator.handleIncomingFollowsPhone(intent, type)) return restartMode()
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
                    awayCoordinator.closeAway()
                    check(checkpoint())
                    if (captureSampleCount > 0) {
                        val capture = saveCapture()
                        check(captureSampleCount == 0 || capture != null) { "Previous session capture could not be saved" }
                        capture?.let(captureTransfer::sendCaptureToPhone); resetCaptureBuffer(deleteChunks = true)
                    }
                    closeSessionId(sessionId)
                    replayCompletion() // The phone files a last undelivered count under the finished workout.
                    pendingCompletion = null // Explicit replacement closes the old session after preserving its raw capture.
                }
                if (saved.isFailure) { Log.e(TAG, "Session switch deferred; original capture retained", saved.exceptionOrNull()); return restartMode() }
            }
        }
        val applied = runCatching {
        if (intent != null && type in MUTATING_COMMANDS) {
            val next = intent.getStringExtra("cardioSettings")?.let(dev.kyungmin.watchcoach.core.CardioSettings::decode)
            val differentSession = intent.getStringExtra("session") != sessionId
            val done = intent.getStringArrayExtra("doneAttempts")?.toSet()
            val ending = type in setOf("COMPLETE", "END", "STOP")
            val enteringRest = type == "REST" || type == "SYNC" && (intent.getStringExtra("syncPhase") == "RESTING" ||
                intent.getLongExtra("pausedRestRemainingMs", 0L) > 0)
            if (next != null && done != null && running && !differentSession && sameSet(intent) &&
                type in setOf("SET", "SYNC") && !intent.getBooleanExtra("setClockPaused", false) &&
                holdClockValue > 0 && intent.getLongExtra("restRev", 0L) - phoneRev >= 2 &&
                intent.getLongExtra("holdClockValue", -1L) - holdClockValue >= 1_000L) {
                val elapsed = (System.currentTimeMillis() - intent.getLongExtra("holdClockValue", -1L)).coerceAtLeast(0L)
                cardio.resumeAfterMissedSwitch(next, sessionId, setId, attemptId, elapsed)
            }
            if (ending || enteringRest || type in setOf("START", "SET", "SYNC") && (differentSession || !sameSet(intent))) {
                // Older phones do not send the completed-attempt list on a switch; keep their existing delivery behavior.
                if (!ending && !differentSession && done != null && attemptId !in done) cardio.suspend(sessionId, setId, attemptId)
                else cardio.finish(sessionId, setId, attemptId, type != "STOP" && type != "END" &&
                    (differentSession || done == null || attemptId in done))
            }
            if (sessionId.isNotEmpty() && (done != null || ending || differentSession)) {
                // Finish the live samples first, so a checkpoint from an earlier segment cannot replace them.
                cardio.finishSuspensions(sessionId, if (differentSession) emptySet() else done.orEmpty(), ending || differentSession)
            }
            if (type in setOf("STOP", "END", "COMPLETE")) cardioSettings = null
            if (type in setOf("START", "SET", "SYNC", "REST")) {
                cardioSettings = next
                if (next != null) cardio.update(next)
            }
        }
        if (intent != null) setClock.applyCommand(intent, type.orEmpty(), MUTATING_COMMANDS)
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
                awayCoordinator.expectPhone()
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
                if (patterns.recordFrameCommit(intent, sessionId, setId, attemptId)) enqueueCheckpoint()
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
            // Allowed on the wrist in the middle of a workout: one long cardio set would otherwise end without either.
            "PERMISSIONS" -> if (sessionId.isNotBlank() && !paused && (running || resting)) {
                registerHeartSensor()
                if (running) cardio.startSteps()
            }
            "HEARTBEAT" -> {
                markPhoneAlive(heartbeatOnly = true)
                // Phone heartbeat messages can arrive after COMPLETE and would
                // otherwise recreate the foreground workout service forever.
                // Keep the service alive only while a session is still owned.
                if (sessionId.isBlank() && pendingCompletion == null && !away.hasEntries() && manualOutbox.pending().isEmpty() && workoutControls.pending().isEmpty() && !captureTransfer.hasPendingCaptures()) {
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
                patterns.muteTempo(getString(R.string.watch_tempo_muted))
                check(checkpoint()); broadcastState(force = true)
            }
            "STOP", "END" -> { completeCountedSet(); awayCoordinator.closeAway(); finishSession("STOPPED", startId) }
            "COMPLETE" -> {
                completeCountedSet()
                awayCoordinator.closeAway()
                finishSession("COMPLETE", startId, intent.getBooleanExtra("mayGoOn", false), intent.getStringArrayExtra("doneAttempts")?.toSet())
            }
            "CAPTURE_ACK" -> captureTransfer.acknowledgeCapture(intent.getStringExtra("captureId").orEmpty())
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
            setClock.schedule()
            val previousRevision = lastCommandRevision
            val previousCommand = lastAppliedCommand
            lastCommandRevision = maxOf(lastCommandRevision, intent.getLongExtra("commandRevision", 0))
            lastAppliedCommand = commandFingerprint(intent)
            if (type in WearAwayCoordinator.FOLLOWS_PHONE) away.end()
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
        setClock.cancel()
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
        awayCoordinator.cancelChecks()
        clearMotionDelivery()
        handler.removeCallbacks(finishMotionFlush)
        motionPipeline.clearDeferredCommands()
        if (::sensorManager.isInitialized) runCatching { unregisterAllSensors() }
        emulatorBridge.stop()
        persistenceExecutor.shutdown()
        outboundExecutor.shutdown()
        captureTransferExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun commandStatus(intent: Intent): String? = WearCommandContract.validateCommand(
        intent = intent,
        state = CommandValidationState(
            sessionId = sessionId,
            running = running,
            paused = paused,
            pausedRestRemainingMs = pausedRestRemainingMs,
            phoneRev = phoneRev,
            lastCommandRevision = lastCommandRevision,
            lastAppliedCommand = lastAppliedCommand,
            startWristContext = startWristContext,
            startDirectionSnapshot = startDirectionSnapshot,
            tempoSettings = patterns.tempoSettings,
            patternBinding = patterns.patternBinding,
            pendingCompletion = pendingCompletion,
        ),
        runtimePrefs = runtimePrefs,
        keyMayGoOn = KEY_MAY_GO_ON,
        sameSet = ::sameSet,
        deviceId = { WearClockEpoch.current(this).deviceId },
        patternProfiles = { patterns.store },
        hasPendingManualSet = { manualOutbox.latest(sessionId, setId, attemptId)?.let { it.ack == null } == true },
    )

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

    private fun commandFingerprint(intent: Intent): String = WearCommandContract.commandFingerprint(intent)

    private fun acknowledgeCommand(intent: Intent, status: String) {
        WearCommandContract.buildAckPayload(intent, status, lastCommandRevision, startDirectionSnapshot, patterns.tempoSettings)
            ?.let { sendToPhone(WearSync.PATH_COMMAND_ACK, it, coalescible = false) }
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
            captureTransfer.sendCaptureToPhone(capture)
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
        patterns.applyUnilateralHold(
            binding = incomingPatternBinding(intent),
            selectionMode = intent.getStringExtra("patternSelectionMode").orEmpty(),
            wearing = intent.getStringExtra("patternWearing").orEmpty(),
            tempo = intent.getStringExtra("tempoSettings").orEmpty(),
        )
        startWristContext = intent.getStringExtra("startWristContext").orEmpty()
        startWristDeviceId = if (startWristContext.isEmpty()) "" else WearClockEpoch.current(this).deviceId
        startDirectionSnapshot = intent.getStringExtra("startDirectionSnapshot").orEmpty()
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
        val report = away.report(sessionId, awayCoordinator.awayPosition())
        if (report != null) sendToPhone(WearSync.PATH_AWAY, report.encode(), coalescible = false, deliveryKey = "${report.sessionId}:${report.seq}")
        val payload = pendingCompletion.takeUnless { away.active } ?: if (report == null) return else null
        if (captureRecoveryError == null && payload != null) {
            // Completion is checkpointed before its first send. Retries reuse the same durable payload.
            sendToPhone(WearSync.PATH_LIVE, PhoneClock(this).completionForDelivery(payload), coalescible = false, deliveryKey = payload)
        }
        if (!serviceDestroyed) handler.postDelayed(completionRetry, completionBackoff.next(paired))
    }

    private fun submitManualSet(payload: String) {
        val command = dev.kyungmin.watchcoach.core.ManualSetCommand.fromEnvelope(WireCodec.decode(payload))
        require(command.sessionId == sessionId && command.exerciseId == exerciseId && command.setIndex == setIndex &&
            command.setId == setId && command.attemptId == attemptId && calibrationStage == null && !resting && pausedRestRemainingMs == 0L)
        check(checkpoint()) { "Raw capture must be preserved before manual completion" }
        check(manualOutbox.enqueue(command)) { "Manual count is already pending or belongs to an older revision" }
        setClock.clear()
        countingPaused = false
        running = false
        cancelRepCues()
        noteDone(command.performedReps, true, weightKg)
        reps = command.performedReps
        awayCoordinator.noteSetEnded()
        unregisterMotionSensors()
        cancelMeasurementPreparation()
        check(checkpoint())
        replayManualSets()
        broadcastState(force = true)
        awayCoordinator.expectPhone()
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
                    if (pause) {
                        cancelRepCues()
                        handler.removeCallbacks(setEndTicker)
                    }
                    freezeFirstSideClock()
                    if (pause) setEndHeld = setEndHeld || setEndGate.armed || recoveryQuiet != null
                    resetCountingWindow()
                    countingPaused = pause
                    if (!pause && measurementReady) firstSideActiveSinceMs = android.os.SystemClock.elapsedRealtime()
                    countingResetAfterNs = android.os.SystemClock.elapsedRealtimeNanos()
                    // Queued samples from before the tap are skipped too, so the edit starts at the last recorded one.
                    if (pause) countingExcludedAfterNs = lastCaptureTimestampNs else closeCountingExclusion(countingResetAfterNs)
                    if (!pause && measurementReady) resumeHeldSetEnd()
                    patterns.pauseTempo()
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
                awayCoordinator.runOwnStep(away.active || awayCoordinator.phoneLost) {
                    if (pause) {
                        if (completedRest) { resting = true; restEndAtMs = now }
                        pauseSession(); pausedRestRemainingMs = remaining; restEndAtMs = 0
                    } else resumeSession(request.restEndAtMs)
                }
                check(checkpoint()); replayWorkoutControls()
                setClock.schedule()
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
        if (away.active) awayCoordinator.expectPhone()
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

    private fun newMotionDetector() = ProfiledMotionRepDetector(trackingProfile, forearmHandwardX, cueSeed(),
        dev.kyungmin.watchcoach.core.ForearmAxis.displayUpY(patterns.patternWearing, forearmHandwardX),
        forearmSideKnown = patterns.patternWearing.isNotBlank())

    // Recreate only the unfinished detector windows; keep reps, frozen profiles and receipts.
    private fun resetCountingWindow() {
        setEndGate.reset(); postTargetGuard.reset()
        forearmRotationDetector = forearmRotationDetector?.let { ForearmRotationRepDetector(trackingProfile).also { it.beginCounting() } }
        profiledMotionDetector = profiledMotionDetector?.let { newMotionDetector().also { it.beginCounting() } }
        patterns.resetDetectorsForCountingWindow(exerciseId)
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
    private val awayCoordinator: WearAwayCoordinator = WearAwayCoordinator(
        context = this,
        handler = handler,
        host = object : WearAwayHost {
            override val away get() = this@WearWorkoutService.away
            override val manualOutbox get() = this@WearWorkoutService.manualOutbox
            override val workoutControls get() = this@WearWorkoutService.workoutControls
            override var pendingCompletion get() = this@WearWorkoutService.pendingCompletion; set(v) { this@WearWorkoutService.pendingCompletion = v }
            override fun snapshot() = WearAwayState(
                sessionId = sessionId, exerciseId = exerciseId, exerciseName = exerciseName,
                setIndex = setIndex, setId = setId, attemptId = attemptId, targetReps = targetReps,
                weightKg = weightKg, restSeconds = restSeconds, running = running, resting = resting,
                paused = paused, pausedRestRemainingMs = pausedRestRemainingMs, restEndAtMs = restEndAtMs,
                mySeq = mySeq, reps = reps, repAdjustment = repAdjustment, doneReps = doneReps,
                lastRepAtMs = lastRepAtMs, firstSideActiveMs = firstSideActiveMs,
                unilateralProgress = unilateralProgress, trackingMode = trackingProfile.mode,
                calibrationActive = calibrationStage != null, flushingMotion = flushingMotion,
                hasCaptureRecoveryError = captureRecoveryError != null, serviceDestroyed = serviceDestroyed,
                holdExercise = setClock.holdExercise,
                setClockTimedOut = setClock.isTimedOut(
                    between = !running && !resting && !paused && unilateralProgress?.holdsRest != true,
                    resting = resting,
                    paused = paused,
                ),
                setCueKey = setCueKey(),
                shownCount = shownCount(),
                setClockStartMs = setClock.startedAtPhoneMs(unilateralProgress?.holdsRest == true, PhoneClock(this@WearWorkoutService).toPhone(System.currentTimeMillis())),
            )
            override fun onAwayCaughtUp(intent: Intent) {
                phoneRev = 0; heldRest = null
                if (intent.hasExtra("restRev")) mySeq = intent.getLongExtra("watchRestSeq", 0)
            }
            override fun markPhoneAlive() = this@WearWorkoutService.markPhoneAlive()
            override fun acknowledgeCommand(intent: Intent, status: String) = this@WearWorkoutService.acknowledgeCommand(intent, status)
            override fun replayCompletion() = this@WearWorkoutService.replayCompletion()
            override fun resetCompletionBackoff() = completionBackoff.reset()
            override fun checkpoint() = this@WearWorkoutService.checkpoint()
            override fun broadcastStateForce() = broadcastState(force = true)
            override fun holdRestWakeForSetStart() = restWake.holdForSetStart()
            override fun runtimeFailure(boundary: String, error: Throwable) = this@WearWorkoutService.runtimeFailure(boundary, error)
            override fun pauseSession() = this@WearWorkoutService.pauseSession()
            override fun resumeSession() = this@WearWorkoutService.resumeSession()
            override fun adjustSetClock(deltaSeconds: Int) = setClock.adjust(deltaSeconds)
            override fun applyOwnStep(type: String, intent: Intent) {
                if (type == "REST" || type == "SET") {
                    cardio.finish(sessionId, setId, attemptId, true)
                    cardioSettings = intent.getStringExtra("cardioSettings")?.let(dev.kyungmin.watchcoach.core.CardioSettings::decode)
                }
                setClock.applyCommand(intent, type, MUTATING_COMMANDS)
                applyWorkoutDisplay(intent)
                when (type) {
                    "SET" -> startSession(intent)
                    "REST" -> startRest(intent)
                    else -> applyUnilateralHold(
                        intent.putExtra("syncPhase", "WORKING"),
                        requireNotNull(dev.kyungmin.watchcoach.core.UnilateralProgress.decode(intent.getStringExtra("unilateralProgress").orEmpty())),
                    )
                }
                setClock.schedule()
            }
            override fun completeCountedSet() = this@WearWorkoutService.completeCountedSet()
        },
    )

    private fun restartMode(): Int = if (sessionId.isNotBlank() || pendingCompletion != null || away.hasEntries() || manualOutbox.pending().isNotEmpty() || workoutControls.pending().isNotEmpty() || captureTransfer.hasPendingCaptures()) START_STICKY else START_NOT_STICKY

    private fun checkpoint(): Boolean = flushCaptureChunk(alwaysPersistRuntime = true)

    private fun runtimeState(): JSONObject = WearRuntimeStateCodec.encode(
        WearRuntimeSnapshot(
            sessionId = sessionId,
            exerciseId = exerciseId,
            exerciseName = exerciseName,
            setIndex = setIndex,
            setId = setId,
            attemptId = attemptId,
            targetReps = targetReps,
            weightKg = weightKg,
            weightUnit = weightUnit,
            previousWeightUnit = previousWeightUnit,
            phoneRev = phoneRev,
            mySeq = mySeq,
            unilateralProgress = unilateralProgress,
            repAdjustment = repAdjustment,
            lastSetReps = lastSetReps,
            doneReps = doneReps,
            doneWeightKg = doneWeightKg,
            doneWeightKnown = doneWeightKnown,
            doneSession = doneSession,
            doneNext = doneNext,
            doneSetId = doneSetId,
            doneAttemptId = doneAttemptId,
            setClockValue = setClockValue,
            setClockTotal = setClock.setClockTotal,
            setClockPaused = setClock.setClockPaused,
            holdExercise = setClock.holdExercise,
            holdTargetSeconds = setClock.holdTargetSeconds,
            holdClockValue = holdClockValue,
            setClockKey = setClock.setClockKey,
            setClockWarned = setClockWarned,
            setClockFinished = setClockFinished,
            restSeconds = restSeconds,
            restEndAtMs = restEndAtMs,
            pausedRestRemainingMs = pausedRestRemainingMs,
            restRingLongestMs = restRingLongestMs(),
            countingPaused = countingPaused,
            setEndHeld = setEndHeld,
            countingResetAfterNs = countingResetAfterNs,
            editStatus = editStatus,
            countingExclusions = countingExclusions,
            countingExcludedAfterNs = countingExcludedAfterNs,
            running = running,
            resting = resting,
            paused = paused,
            reps = reps,
            heartRate = heartRate,
            awayState = away.state(),
            setEndedAtMs = awayCoordinator.setEndedAtMs,
            setEndedKey = awayCoordinator.setEndedKey,
            lastRepAtMs = lastRepAtMs,
            lastRepSet = lastRepSet,
            trackingProfile = trackingProfile,
            calibrationStageName = calibrationStage?.name,
            pendingCompletion = pendingCompletion,
            chunkFileNames = captureChunkFiles.map { it.name },
            captureSampleCount = captureSampleCount,
            finalizingCaptureId = finalizingCaptureId,
            captureRecoveryError = captureRecoveryError,
            lastCaptureTimestampNs = lastCaptureTimestampNs,
            captureAttemptInterrupted = captureAttemptInterrupted,
            captureSegmentId = captureSegmentId,
            sensorClockNeedsCheck = sensorClockNeedsCheck,
            bootCount = captureBootCount ?: currentBootCount(),
            runtimeElapsedMs = android.os.SystemClock.elapsedRealtime(),
            patternShadowCommandId = patterns.patternShadowCommandId,
            shadowUseConfirmed = patterns.shadowUseConfirmed,
            shadowCount = patterns.shadowCount,
            shadowInterrupted = patterns.shadowInterrupted,
            patternShadowTrace = patterns.shadowTraceSnapshot(isEmulator).orEmpty(),
            patternBinding = patterns.patternBinding,
            activeUseConfirmed = patterns.activeUseConfirmed,
            patternWearing = patterns.patternWearing,
            forearmHandwardX = forearmHandwardX,
            patternSelectionMode = patterns.patternSelectionMode,
            startWristContext = startWristContext,
            startWristDeviceId = startWristDeviceId,
            startDirectionSnapshot = startDirectionSnapshot,
            startDirectionStatus = startDirectionStatus,
            firstSideActiveMs = firstSideActiveMs + (firstSideActiveSinceMs?.let { (android.os.SystemClock.elapsedRealtime() - it).coerceAtLeast(0) } ?: 0),
            firstSideActiveSinceMs = firstSideActiveSinceMs,
            countingStartNs = countingStartNs,
            hangReferenceEncoded = hangReference?.encode(),
            tempoSettings = patterns.tempoSettings,
            tempoMuted = patterns.tempoMuted,
            tempoHint = patterns.tempoHint,
            lastTempoAlertNs = patterns.lastTempoAlertNs,
            activeInterrupted = patterns.activeInterrupted,
            activeSampleCalls = patterns.activeSampleCalls,
        ),
    ).apply {
        put("lastRestCueSecond", lastRestCueSecond)
        cardioSettings?.let {
            put("cardioSettings", it.encode())
            if (it.treadmill && weightUnit == WeightUnit.LB) put("cardioMiles", true)
        }
        cardio.saved()?.let { put("cardioSamples", it) }
    }

    internal fun checkpointCardio() = enqueueCheckpoint()

    private fun enqueueCheckpoint(): Unit = persistence.enqueueCheckpoint()

    internal fun drainPersistence(): Boolean = persistence.drain()

    private fun persistRuntime(): Boolean = persistence.persistRuntime()

    private fun restoreRuntime() {
        lastCommandRevision = runtimePrefs.getLong("commandRevision", 0)
        lastAppliedCommand = runtimePrefs.getString("lastAppliedCommand", "").orEmpty()
        val encoded = runCatching {
            if (persistence.chunkJournal.isFile) persistence.chunkJournal.readText() else runtimePrefs.getString("state", null)
        }.getOrElse {
            captureRecoveryError = "Chunk checkpoint cannot be read"
            paused = true
            LocalExitDiagnostics.event("recovery-failed", sessionId, currentPhase(), lastCaptureTimestampNs, it)
            return
        } ?: return
        runCatching {
            val decoded = WearRuntimeStateCodec.decode(encoded)
            away.restore(decoded.awayState)
            awayCoordinator.setEndedAtMs = decoded.setEndedAtMs; awayCoordinator.setEndedKey = decoded.setEndedKey
            sessionId = decoded.sessionId; exerciseId = decoded.exerciseId; exerciseName = decoded.exerciseName
            setIndex = decoded.setIndex; setId = decoded.setId; attemptId = decoded.attemptId; targetReps = decoded.targetReps
            weightKg = decoded.weightKg
            weightUnit = decoded.weightUnit; previousWeightUnit = decoded.previousWeightUnit
            phoneRev = decoded.phoneRev; mySeq = decoded.mySeq
            restSeconds = decoded.restSeconds; restEndAtMs = decoded.restEndAtMs
            pausedRestRemainingMs = decoded.pausedRestRemainingMs
            running = decoded.running; resting = decoded.resting; paused = decoded.paused
            pendingRestAlignment = resting && restClock.needsRestAlignment(restEndAtMs)
            restRingBase.totalMs(restRingKey(), 0L, decoded.restRingLongestMs)
            unilateralProgress = decoded.unilateralProgress
            setClock.restore(decoded)
            val state = JSONObject(encoded)
            lastRestCueSecond = state.optLong("lastRestCueSecond", -1L)
            cardioSettings = state.optString("cardioSettings").takeIf { it.isNotEmpty() }?.let(dev.kyungmin.watchcoach.core.CardioSettings::decode)
            if (cardioSettings?.treadmill == true && !state.optBoolean("cardioMiles")) weightUnit = WeightUnit.KG
            state.optString("cardioSamples").takeIf { it.isNotEmpty() }?.let { cardio.restore(it, decoded.runtimeElapsedMs) }
            repAdjustment = decoded.repAdjustment; lastSetReps = decoded.lastSetReps
            doneReps = decoded.doneReps; doneWeightKnown = decoded.doneWeightKnown; doneWeightKg = decoded.doneWeightKg
            doneSession = decoded.doneSession; doneNext = decoded.doneNext
            doneSetId = decoded.doneSetId; doneAttemptId = decoded.doneAttemptId
            firstSideActiveMs = decoded.firstSideActiveMs; firstSideActiveSinceMs = null
            countingPaused = decoded.countingPaused; countingResetAfterNs = decoded.countingResetAfterNs
            countingExclusions.clear(); countingExclusions += decoded.countingExclusions
            countingExcludedAfterNs = decoded.countingExcludedAfterNs
            setEndHeld = decoded.setEndHeld; editStatus = decoded.editStatus
            reps = decoded.reps; heartRate = 0 // A persisted reading is not a new sensor measurement.
            calibrationStage = CalibrationStage.entries.firstOrNull { it.name == decoded.calibrationStageName }
            pendingCompletion = decoded.pendingCompletion
            lastRepAtMs = decoded.lastRepAtMs; lastRepSet = decoded.lastRepSet
            finalizingCaptureId = decoded.finalizingCaptureId
            lastCaptureTimestampNs = decoded.lastCaptureTimestampNs
            LocalExitDiagnostics.event("recovery-attempt", sessionId, "RECOVERING", lastCaptureTimestampNs)
            captureAttemptInterrupted = decoded.captureAttemptInterrupted
            captureSegmentId = decoded.captureSegmentId
            captureBootCount = decoded.captureBootCount
            val currentBoot = currentBootCount()
            val bootChanged = if (captureBootCount != null && currentBoot != null) captureBootCount != currentBoot
                else decoded.runtimeElapsedMs != null && android.os.SystemClock.elapsedRealtime() < decoded.runtimeElapsedMs
            sensorClockNeedsCheck = decoded.sensorClockNeedsCheckFlag || (!bootChanged && (captureBootCount == null || currentBoot == null) && lastCaptureTimestampNs > 0L)
            captureChunkFiles.clear()
            decoded.chunkFileNames.forEach { captureChunkFiles.add(File(filesDir, it)) }
            val expectedCount = decoded.expectedCaptureSampleCount
            if (bootChanged) {
                recoverCaptureChunks(expectedCount) // A bad old chunk still belongs to the previous clock domain.
                if (!separateSensorBoot(currentBoot)) return@runCatching
            } else if (!recoverCaptureChunks(expectedCount)) return@runCatching
            captureChunkIndex = WearCaptureStorage.nextChunkIndex(captureChunkFiles)
            paired = false; lastPhoneHeartbeatAtMs = 0
            val ownsWorkingSet = running || (paused && pausedRestRemainingMs == 0L)
            patterns.patternSelectionMode = decoded.patternSelectionMode
            patterns.patternBinding = decoded.patternBinding
            patterns.patternWearing = decoded.patternWearing
            startWristContext = decoded.startWristContext
            startWristDeviceId = decoded.startWristDeviceId
            if (startWristContext.isNotEmpty()) {
                val start = dev.kyungmin.watchcoach.core.StartWristContextCodec.decode(startWristContext)
                val wearing = dev.kyungmin.watchcoach.core.PatternWearingContext.decode(patterns.patternWearing)
                require(start.owner == wearing.owner && start.side == wearing.side && start.placement == wearing.placement)
                require(startWristDeviceId == WearClockEpoch.current(this).deviceId)
            }
            startDirectionSnapshot = decoded.startDirectionSnapshot
            if (startDirectionSnapshot.isNotEmpty()) {
                val profile = dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec.decode(startDirectionSnapshot)
                require(profile.key.deviceId == startWristDeviceId &&
                    profile.key.context == dev.kyungmin.watchcoach.core.StartWristContextCodec.decode(startWristContext))
            }
            configureTracking(decoded.trackingProfileSnapshot.takeIf { it.isNotBlank() && ownsWorkingSet },
                decoded.forearmHandwardXEncoded.takeIf { it.isNotBlank() && ownsWorkingSet }?.let(dev.kyungmin.watchcoach.core.ForearmAxis::decode))
            if (!bootChanged && startDirectionSnapshot.isNotEmpty()) {
                countingStartNs = decoded.countingStartNs?.also { require(it > 0) }
                require(decoded.startDirectionStatus in setOf("WAITING", "CONFIRMED", "BYPASSED"))
                startDirectionStatus = decoded.startDirectionStatus
                if (decoded.startDirectionStatus in setOf("CONFIRMED", "BYPASSED")) {
                    measurementReady = true; measurementArmed = true
                    forearmRotationDetector?.beginCounting(); profiledMotionDetector?.beginCounting()
                }
            }
            if (!bootChanged && ownsWorkingSet && ProfiledMotionRepDetector.usesSwingReturn(trackingProfile)) {
                hangReference = dev.kyungmin.watchcoach.core.HangReference.decode(decoded.hangReferenceEncoded)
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
            patterns.restoreTempo(decoded.tempoSettings, decoded.tempoMuted, decoded.tempoHint,
                decoded.lastTempoAlertNs, bootChanged, ownsWorkingSet, exerciseId)
            configureActive()
            val activeChunks = if (patterns.hasActiveDetector && captureSampleCount > 0) readCaptureChunks(captureSampleCount) else null
            patterns.restoreActiveState(decoded.activeUseConfirmed, decoded.activeInterrupted, decoded.activeSampleCalls,
                activeChunks, countingPaused, countingResetAfterNs, startDirectionSnapshot, countingStartNs)
            val shadowChunks = if (decoded.patternShadowCommandId.isNotBlank() && captureSampleCount > 0) readCaptureChunks(captureSampleCount) else null
            patterns.restoreShadowState(decoded.patternShadowCommandId, decoded.shadowCount, decoded.shadowInterruptedFlag,
                decoded.patternShadowTraceEncoded, decoded.shadowUseConfirmed, sessionId, setId, attemptId, exerciseId,
                shadowChunks, countingPaused, countingResetAfterNs)
            if (pendingCompletion != null && captureSampleCount > 0) {
                saveCapture()?.let { captureTransfer.sendCaptureToPhone(it); resetCaptureBuffer(deleteChunks = true); persistRuntime() }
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
            if (running && !countingPaused && !setEndHeld && !resting && !bootChanged &&
                calibrationStage == null && automaticWorkout()) {
                // A counted rep or a normal workout's capture proves the start gate was passed.
                // Direction checks and hang references have their own restore paths above.
                if (!measurementReady && startDirectionSnapshot.isEmpty() &&
                    !ProfiledMotionRepDetector.usesSwingReturn(trackingProfile) && (reps > 0 || captureSampleCount > 0)) {
                    startPoseGate = null
                    measurementReady = true
                    measurementArmed = true
                    forearmRotationDetector?.beginCounting()
                    profiledMotionDetector?.beginCounting()
                }
                if (reps > 0 || shownCount() > 0) {
                    recoveryQuiet = StartPoseStabilityGate(StartPoseGateConfig.forProfile(trackingProfile).copy(
                        requireSetupMotion = false, maxSampleGapMs = WearMotionBatchPipeline.MOTION_DELIVERY_NS / 1_000_000L,
                        stableDurationMs = dev.kyungmin.watchcoach.core.SetEndGate.pauseBeforeTargetNs(trackingProfile.exerciseId) / 1_000_000L))
                }
            }
            if (running && !countingPaused && reps >= targetReps && trackingProfile.mode != TrackingMode.MANUAL_REQUIRED &&
                dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId).stopAtTarget) completeSet() else if (running) registerSensors()
            if (resting) {
                registerHeartSensor()
                startRestClock()
            }
            setClock.schedule()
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
        return WearCaptureStorage.readCaptureChunks(filesDir, captureChunkFiles, MAX_CAPTURE_SAMPLES, expectedCount)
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
            captureChunkIndex = WearCaptureStorage.nextChunkIndex(captureChunkFiles)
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
        WearCaptureStorage.recoverFinalizedCapture(
            filesDir = filesDir,
            pendingIds = captureTransfer.pendingIds(),
            sessionId = sessionId,
            exerciseId = exerciseId,
            setId = setId,
            attemptId = attemptId,
            setIndex = setIndex,
            expectedCount = expectedCount,
            lastCaptureTimestampNs = lastCaptureTimestampNs,
        )

    /** Retain the incomplete original and its binding before accepting an explicit replacement/end. */
    private fun quarantineIncompleteCapture(): Boolean = runCatching {
        check(flushCaptureChunk()) { "Incomplete original could not be flushed" }
        WearCaptureStorage.writeIncompleteQuarantine(
            filesDir = filesDir,
            sessionId = sessionId,
            exerciseId = exerciseId,
            setId = setId,
            attemptId = attemptId,
            setIndex = setIndex,
            expectedSamples = captureSampleCount,
            reason = captureRecoveryError,
            chunkFiles = captureChunkFiles,
            runtimeStateJson = runtimePrefs.getString("state", null),
        )
        resetCaptureBuffer(deleteChunks = false)
        captureTransfer.writeStorageReport()
        true
    }.onFailure { Log.e(TAG, "incomplete capture quarantine failed; runtime retained", it) }.getOrDefault(false)

    private fun markPhoneAlive(heartbeatOnly: Boolean = false) {
        if (awayCoordinator.ownStep) return
        awayCoordinator.phoneLost = false
        val reconnected = !paired
        lastPhoneHeartbeatAtMs = System.currentTimeMillis()
        if (!paired) paired = true
        // A steady heartbeat only extends the watchdog deadline. The next sensor or clock tick owns the UI.
        if (!heartbeatOnly || reconnected) broadcastState(force = true)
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
        replayCompletion()
        captureTransfer.resetBackoffAndRetry()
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
                awayCoordinator.tickFromWatchdog()
                releaseHeartWhilePhoneAway()
                if (expireSilentHeart()) broadcastState(force = true)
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
        markHeart(HeartRateLog.Mark.SENSOR_OFF)
        heartRate = 0; heartRateTracker.resetReading()
        broadcastState(force = true)
    }

    private fun resetForPhoneDisconnect() {
        if (!paired && !running && !resting && !paused) return
        paired = false
        awayCoordinator.phoneLost = true
        lastPhoneHeartbeatAtMs = 0L
        awayCoordinator.expectPhone()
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
            if (cardioSettings != null) setClock.holdElapsed().takeIf { it >= 0L }?.let(cardio::syncElapsed)
            Log.i(TAG, "ignored duplicate active-set command session=$sessionId exercise=$exerciseId set=$setIndex")
            sendLiveState(currentWorkingPhase(), true, force = true)
            broadcastState(force = true)
            return
        }
        if (captureSampleCount > 0 && (incomingSessionId != sessionId || incomingExerciseId != exerciseId || !sameSet(intent))) {
            val oldCapture = saveCapture()
            check(captureSampleCount == 0 || oldCapture != null) { "Previous capture could not be saved" }
            oldCapture?.let(captureTransfer::sendCaptureToPhone)
            resetCaptureBuffer(deleteChunks = true)
        }
        val followsRest = resting || lastRestCueSecond == 0L && incomingSessionId == sessionId
        val restTimeLeft = restEndAtMs - System.currentTimeMillis()
        val missedRestEndCue = !intent.getBooleanExtra("restSkipped", false) &&
            resting && incomingSessionId == sessionId && lastRestCueSecond != 0L &&
            restEndAtMs > 0L && restTimeLeft in -REST_END_CUE_MAX_DELAY_MS..REST_END_ARRIVAL_TOLERANCE_MS
        cancelRepCues()
        stopRestTicker(keepHandoff = followsRest)
        if (followsRest) restWake.holdForSetStart()
        if (missedRestEndCue) haptics.restEnd()
        lastRestCueSecond = -1L
        cancelMeasurementPreparation()
        resting = false
        restEndAtMs = 0L
        paused = false
        pausedRestRemainingMs = 0L
        if (incomingSessionId != sessionId) {
            heartRate = 0; heartRateTracker.resetSession()
        }
        heartRateTracker.beginSet(android.os.SystemClock.elapsedRealtimeNanos())
        if (sessionId != incomingSessionId) patterns.resetTempoSession()
        WatchHomeStore(this).leaveCompletion()
        val preservingTarget = incomingSessionId == sessionId && sameSet(intent)
        sessionId = incomingSessionId
        awayCoordinator.setEndedKey = ""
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
        lastAccelerometerNs = null; lastAccelerometerAccuracy = null; heartRateTracker.clearLastSampleTimestamp()
        calibrationStage = if (dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) == dev.kyungmin.watchcoach.core.CapturePurpose.LEGACY_CALIBRATION) CalibrationStage.BASELINE else null
        calibrationCameraState.begin(sessionId, setId, attemptId, exerciseId, exerciseName)
        preparationHoldMs = 0L
        patterns.patternSelectionMode = intent.getStringExtra("patternSelectionMode").orEmpty()
        // Any unresolved previous chunks stay on disk instead of being erased
        // when a replacement set starts.
        firstSideActiveMs = 0; firstSideActiveSinceMs = null
        countingPaused = false; countingResetAfterNs = 0L; setEndHeld = false; editStatus = ""
        resetCaptureBuffer(deleteChunks = false)
        patterns.patternWearing = intent.getStringExtra("patternWearing").orEmpty()
        startWristContext = intent.getStringExtra("startWristContext").orEmpty()
        startWristDeviceId = if (startWristContext.isEmpty()) "" else WearClockEpoch.current(this).deviceId
        startDirectionSnapshot = intent.getStringExtra("startDirectionSnapshot").orEmpty()
        countingStartNs = null
        patterns.configureTempoForSet(intent.getStringExtra("tempoSettings").orEmpty())
        configureTracking()
        patterns.patternBinding = incomingPatternBinding(intent)
        configureActive()
        patterns.beginShadowForSet(intent.getStringExtra("patternShadowCommandId").orEmpty(), sessionId, setId, attemptId, exerciseId)
        sensorEventCount = 0
        uiBroadcastCount = 0
        liveStateCount = 0
        outbound.maxObservedQueue = 0
        if (sessionId.isBlank()) sessionId = "watch-${System.currentTimeMillis()}"
        registerSensors()
        sendLiveState(currentWorkingPhase(), true, force = true)
        if (calibrationStage == CalibrationStage.BASELINE) {
            Log.i(CALIBRATION_TAG, "stage=BASELINE session=$sessionId exerciseId=$exerciseId")
        }
        broadcastState(force = true)
    }

    private fun incomingPatternBinding(intent: Intent): String =
        WearCommandContract.incomingPatternBinding(intent) { WearClockEpoch.current(this).deviceId }

    private fun configureActive() {
        if (cardioSettings != null) return
        val waitNs = patterns.configureActive(
            sessionId = sessionId,
            setId = setId,
            attemptId = attemptId,
            exerciseId = exerciseId,
            trackingMode = trackingProfile.mode,
            calibrationActive = calibrationStage != null,
            ownsWorkingSet = running || (paused && pausedRestRemainingMs == 0L),
        ) ?: return
        learnedRepWaitNs = waitNs
        // A complete learned return supplies its own start/turn/end evidence. Do not run the legacy counter in parallel as primary.
        forearmRotationDetector = null; profiledMotionDetector = null
        // Repetition-pattern selection and wrist preparation are independent. Keep the frozen
        // direction gate (or its restored ready state) when switching the primary counter.
        if (startDirectionSnapshot.isEmpty() && !requiresStillStart()) {
            startPoseGate = null; measurementReady = true; measurementArmed = true
        }
    }

    /** Side comes from the confirmed wearing; a display turned upside down means the crown sits the other way. */
    private fun currentForearmHandwardX(): Int {
        val side = runCatching { dev.kyungmin.watchcoach.core.PatternWearingContext.decode(patterns.patternWearing).side }.getOrNull()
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
        motionPipeline.resetWatch()
        learnedRepWaitNs = 3_000_000_000L
        handler.removeCallbacks(setEndTicker)
        handler.post(setEndTicker)
        val genericProfile = ExerciseTrackingProfiles.resolve(exerciseId, exerciseName).let {
            if (setClock.holdExercise || motionSensorMissing()) it.copy(mode = TrackingMode.MANUAL_REQUIRED, signal = TrackingSignal.UNOBSERVABLE_FROM_WRIST, countMode = dev.kyungmin.watchcoach.core.CountMode.MANUAL_REQUIRED) else it
        }
        // Keep the set's detector version unless it includes a disabled personal calibration.
        val restored = savedSnapshot?.let(dev.kyungmin.watchcoach.core.TrackingProfileSnapshot::decode)
            ?.also {
                require(it.exerciseId == genericProfile.exerciseId) { "recorded profile belongs to another exercise" }
            }
        trackingProfile = restored?.takeIf {
            ExerciseTrackingProfiles.USE_PERSONAL_WORKOUT_COUNTER || it.calibrationProfileVersion == null
        } ?: PhoneDetectorSupport.profile(this, genericProfile)
        if (setClock.holdExercise || motionSensorMissing()) trackingProfile = genericProfile
        forearmRotationDetector = if (trackingProfile.signal == TrackingSignal.FOREARM_ROTATION) {
            ForearmRotationRepDetector(trackingProfile)
        } else {
            null
        }
        profiledMotionDetector = if (
            trackingProfile.mode != TrackingMode.MANUAL_REQUIRED &&
            trackingProfile.signal != TrackingSignal.FOREARM_ROTATION
        ) {
            newMotionDetector()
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
        val sameRest = (resting || pausedRestRemainingMs > 0L) && intent.getStringExtra("session") == sessionId && sameSet(intent)
        val wasResting = resting && sameRest
        unilateralProgress = null
        countingPaused = false
        if (captureSampleCount > 0 && (!sameSet(intent) || intent.getStringExtra("exerciseId").orEmpty().let { it.isNotBlank() && it != exerciseId })) {
            val oldCapture = saveCapture()
            check(captureSampleCount == 0 || oldCapture != null) { "Completed capture must be saved before rest changes its identity" }
            oldCapture?.let(captureTransfer::sendCaptureToPhone); resetCaptureBuffer(deleteChunks = true)
        }
        markPhoneAlive()
        intent.getStringExtra("session")?.takeIf { it.isNotBlank() }?.let {
            if (it != sessionId) {
                heartRate = 0; heartRateTracker.resetSession()
            }
            sessionId = it
        }
        running = false
        cancelRepCues()
        if (!wasResting) markHeart(HeartRateLog.Mark.REST_START)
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
        if (!sameRest) lastRestCueSecond = -1L
        if (announce) startRestClock()
    }

    private fun restRingKey(): String? =
        "$sessionId|$setId|$attemptId".takeIf { resting || pausedRestRemainingMs > 0L }

    private fun restRingLongestMs(): Long {
        val left = if (resting) restEndAtMs - System.currentTimeMillis() else pausedRestRemainingMs
        // Until the phone's clock is known the deadline may still move, so it must not set the size of the ring.
        return restRingBase.totalMs(restRingKey(), 0L, if (resting && pendingRestAlignment) 0L else left)
    }

    private fun restTotalMs(): Long = maxOf(restSeconds * 1_000L, restRingLongestMs())

    private fun startRestClock() {
        pendingRestAlignment = restClock.needsRestAlignment(restEndAtMs)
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
            val now = System.currentTimeMillis()
            if (pendingRestAlignment) {
                restClock.alignRest(restEndAtMs, now)?.let { aligned ->
                    pendingRestAlignment = false
                    if (aligned != restEndAtMs) {
                        restEndAtMs = aligned
                        armRestWake()
                        check(checkpoint())
                        broadcastState(force = true)
                    }
                }
            }
            val remaining = restEndAtMs - now
            val left = ((remaining + 999L) / 1_000L).coerceAtLeast(0L)
            val secondChanged = left != lastRestCueSecond
            if (secondChanged) {
                lastRestCueSecond = left
                if (left == 0L) haptics.restEnd() else if (left <= 3L) {
                    haptics.restCountdown()
                    // The next service instance must continue from the last cue, even without onDestroy.
                    check(persistRuntime()) { "Rest countdown checkpoint failed" }
                }
            }
            if (left == 0L) {
                resting = false
                restEndAtMs = 0L
                restWake.cancel(keepHandoff = true)
                restMaySleep = false
                check(persistRuntime()) { "Rest completion checkpoint failed" }
                sendLiveState("REST_COMPLETE", false, force = true, restTelemetry = true)
                broadcastState(force = true)
                awayCoordinator.expectPhone()
            } else {
                if (immediate || secondChanged) {
                    sendLiveState("RESTING", false, force = true, restTelemetry = true, periodicRest = !immediate)
                    broadcastState(force = immediate || left <= 3L)
                }
                restTicker?.let { handler.postDelayed(it, restBoundaryDelayMs(remaining)) }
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
        patterns.pauseTempo()
        markPhoneAlive()
        if (!running && !resting && unilateralProgress?.holdsRest != true) return
        val wasResting = resting
        if (wasResting) pausedRestRemainingMs = (restEndAtMs - System.currentTimeMillis()).coerceAtLeast(1L)
        handler.removeCallbacks(setEndTicker)
        setClock.cancel()
        running = false
        resting = false
        paused = true
        stopRestTicker()
        cancelMeasurementPreparation()
        clearMotionDelivery()
        markHeart(HeartRateLog.Mark.PAUSE)
        unregisterAllSensors()
        heartRate = 0; heartRateTracker.resetReading()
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
        setClock.clear()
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
        savedCapture?.let(captureTransfer::sendCaptureToPhone)
        sendHeartTail()
        calibrationCameraState.finish(sessionId, reps)
        sendLiveState(phase, false, force = true, restTelemetry = wasResting)
        sendToPhone(
            WearSync.PATH_COMPLETE,
            WearSync.completion(sessionId, exerciseId, setIndex, reps, heartRate, phase, captureSampleCount),
        )
        if (phase == "COMPLETE" && !sessionId.startsWith("calibration-")) WatchHomeStore(this).complete(sessionId, mayGoOn = mayGoOn, doneAttempts = doneAttempts)
        else WatchHomeStore(this).leaveCompletion()
        restEndAtMs = 0L
        if (heartRateTracker.sessionDiag.total > 0) {
            val summary = heartRateTracker.sessionDiag.format()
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
        markHeart(HeartRateLog.Mark.SENSOR_RESTART)
        registerHeartSensor()
    }

    private fun markHeart(mark: HeartRateLog.Mark) = heartRateTracker.log.mark(mark, android.os.SystemClock.elapsedRealtimeNanos())

    private fun encodeHeartLog(): ByteArray? = heartRateTracker.log
        .takeIf { !it.isEmpty && dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) == dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT }
        ?.let { log ->
            runCatching {
                log.encode("app=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) sdk=${android.os.Build.VERSION.SDK_INT} " +
                    "sensor=${heartRateSensor?.let { "${it.name} v${it.version}" } ?: "none"}")
            }.onFailure { Log.w(TAG, "heart log not encoded", it) }.getOrNull()
        }

    /** The rest after the last set has no later capture to travel with, so it goes out once when the workout ends. */
    private fun sendHeartTail() {
        val log = heartRateTracker.log
        if (log.lastCaptureId.isBlank() || !log.hasReadings) return
        val bytes = encodeHeartLog()?.takeIf { it.size <= WearSync.MAX_HEART_LOG_BYTES } ?: return
        sendToPhone(WearSync.PATH_HEART_LOG_TAIL, listOf("1", log.lastCaptureId, java.util.Base64.getEncoder().encodeToString(bytes)).joinToString("|"))
    }

    private fun registerHeartSensor() {
        val sensor = heartRateSensor ?: return
        // Keep one continuous registration across set/rest transitions: unregistering on rest->set
        // cold-restarts the optical PPG pipeline during grip/motion and causes 10-35 s HR dropouts.
        if (!hasBodySensorPermission() || registeredHeartPeriod != null) return
        if (registerSensor(sensor, SensorManager.SENSOR_DELAY_NORMAL)) {
            registeredHeartPeriod = ACTIVE_HEART_PERIOD_US
            markHeart(HeartRateLog.Mark.SENSOR_ON)
        }
    }

    private fun unregisterAllSensors() {
        cardio.pause()
        if (registeredHeartPeriod != null) markHeart(HeartRateLog.Mark.SENSOR_OFF)
        registeredHeartPeriod = null
        sensorManager.unregisterListener(this)
    }

    private fun registerSensors() {
        cardioSettings?.let { settings ->
            registerHeartSensor()
            cardio.start(settings, sessionId, setId, attemptId, setClock.holdElapsed().coerceAtLeast(0L))
            return
        }
        // Motion needs no permission: a refused heart rate must not stop the counting.
        val auto = trackingProfile.mode != TrackingMode.MANUAL_REQUIRED && calibrationStage == null &&
            dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) == dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT
        val acceleration = accelerometer
        val rotation = gyroscope
        if (batchMotion) unregisterMotionSensors() else clearMotionDelivery()
        motionRegistrationNs = android.os.SystemClock.elapsedRealtimeNanos()
        batchMotion = WearMotionBatchPipeline.shouldBatch(auto, acceleration, rotation)
        val latency = if (auto) WearMotionBatchPipeline.MOTION_LATENCY_US else 0
        acceleration?.let { registerSensor(it, SensorManager.SENSOR_DELAY_GAME, latency) }
        rotation?.let { registerSensor(it, SensorManager.SENSOR_DELAY_GAME, latency) }
        motionPipeline.noteListeningStarted(hasBothSensors = acceleration != null && rotation != null)
        registerHeartSensor()
    }

    private fun registerSensor(sensor: Sensor, delay: Int, latencyUs: Int = 0): Boolean =
        try { sensorManager.registerListener(this, sensor, delay, latencyUs) }
        catch (error: RuntimeException) { runtimeFailure("sensor-register", error); throw error }

    private fun clearMotionDelivery() {
        batchMotion = false
        motionPipeline.clearDelivery()
        handler.removeCallbacks(motionDrain)
    }

    private fun unregisterMotionSensors() {
        cardio.pause()
        clearMotionDelivery()
        accelerometer?.let { sensorManager.unregisterListener(this, it) }
        gyroscope?.let { sensorManager.unregisterListener(this, it) }
    }

    override fun onSensorChanged(event: SensorEvent) {
        try {
            val type = event.sensor.type
            if (cardioSettings != null && type != Sensor.TYPE_HEART_RATE) {
                if (running) cardio.sample(event)
                return
            }
            if (batchMotion && (type == Sensor.TYPE_ACCELEROMETER || type == Sensor.TYPE_GYROSCOPE)) {
                when (motionPipeline.ingestBatchEvent(type, event.timestamp, event.accuracy, event.values, motionRegistrationNs)) {
                    BatchIngestOutcome.DROPPED_PRE_REGISTRATION -> return
                    BatchIngestOutcome.ADDED -> drainMotion()
                    BatchIngestOutcome.OUT_OF_ORDER -> Log.w(TAG, "out-of-order motion after FIFO deadline type=$type")
                }
            } else deliverMotion(type, event.timestamp, event.accuracy, event.values)
        } catch (error: Exception) { runtimeFailure("sensor", error) }
    }

    /** Counting, capture and the start gate all see the same motion, at 50 Hz also on a watch that delivers faster. */
    private fun deliverMotion(type: Int, timestampNs: Long, accuracy: Int, values: FloatArray) {
        motionPipeline.deliverNormalized(type, timestampNs, accuracy, values, ::processSensorEvent)
    }

    private fun drainMotion(flush: Boolean = false) {
        handler.removeCallbacks(motionDrain)
        try {
            val nextDelayMs = motionPipeline.drain(flush) { deliverMotion(it.type, it.timestampNs, it.accuracy, it.values) }
            if (nextDelayMs != null) handler.postDelayed(motionDrain, nextDelayMs)
        } catch (error: Exception) { runtimeFailure("sensor-batch", error) }
    }

    override fun onFlushCompleted(sensor: Sensor) {
        if (flushingMotion && motionPipeline.onFlushCompleted(sensor.type)) finishMotionFlush()
    }

    private fun finishMotionFlush() {
        handler.removeCallbacks(finishMotionFlush)
        drainMotion(flush = true)
        flushingMotion = false
        motionPipeline.drainDeferredCommands(::applyRuntimeCommand)
    }

    private fun runtimeFailure(boundary: String, error: Throwable) {
        if (running && captureSampleCount > 0) captureAttemptInterrupted = true
        running = false; resting = false; paused = true
        cancelRepCues()
        captureRecoveryError = "Runtime interrupted at $boundary"
        handler.removeCallbacks(setEndTicker)
        setClock.cancel()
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
                if (running && !skipCounting) {
                    patterns.observeShadow(
                        sample = countingSample,
                        onAck = { sendToPhone(WearSync.PATH_PATTERN_PROFILE_ACK, it, coalescible = false) },
                        onCheckpoint = ::enqueueCheckpoint,
                    )
                }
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
                        val marker = if (patterns.hasActiveDetector) {
                            patterns.observeActive(
                                sample = countingSample,
                                onAck = { sendToPhone(WearSync.PATH_PATTERN_PROFILE_ACK, it, coalescible = false) },
                                onCheckpoint = ::enqueueCheckpoint,
                            )
                        } else forearmRotationDetector?.add(countingSample) ?: profiledMotionDetector?.add(countingSample)
                        patterns.confirmDisabledIfNeeded(
                            sensorSample = sensorSample,
                            countingSample = countingSample,
                            hasBasicDetector = forearmRotationDetector != null || profiledMotionDetector != null,
                            sessionId = sessionId,
                            setId = setId,
                            attemptId = attemptId,
                            onAck = { sendToPhone(WearSync.PATH_PATTERN_PROFILE_ACK, it, coalescible = false) },
                        )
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
                            val earlier = if (!patterns.hasActiveDetector && motionEvent != null) profiledMotionDetector?.recoveredPushUps.orEmpty() else emptyList()
                            recordEarlierReps(earlier)
                            recordDetectedRepAt(repEndNs, motionEvent?.turnaroundTimestampNs, motionEvent?.cueDelayMs ?: 0L)
                            if (motionEvent != null && !patterns.hasActiveDetector && forearmRotationDetector == null) rememberCueTiming()
                            if (patterns.hasActiveDetector && marker is dev.kyungmin.watchcoach.core.ReviewedPatternDetection)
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
                val phaseLabel = if (paused) "PAUSED" else if (resting) "RESTING" else "WORKING"
                val outcome = heartRateTracker.processSample(
                    currentBpm = heartRate,
                    reading = HeartReading.android(values.firstOrNull(), accuracy, timestampNs, android.os.SystemClock.elapsedRealtimeNanos()),
                    sessionId = sessionId,
                    phaseLabel = phaseLabel,
                )
                heartRate = outcome.heartRate
                outcome.restartRaw?.let { raw ->
                    LocalExitDiagnostics.runtimeNote("heart-rate-restart", "raw=$raw stable=$heartRate",
                        sessionId, currentPhase(), lastCaptureTimestampNs)
                    restartHeartSensor()
                }
                outcome.phonePayload?.let {
                    if (running && cardioSettings != null) cardio.heart(timestampNs, heartRate)
                    sendToPhone(WearSync.PATH_HEART_RATE_SAMPLE, it)
                }
            }
        }
        if (running) sendLiveState(currentWorkingPhase(), true)
        broadcastState()
    }

    private fun expireSilentHeart(nowNs: Long = android.os.SystemClock.elapsedRealtimeNanos()): Boolean {
        if (!heartRateTracker.expireIfSilent(nowNs)) return false
        heartRate = 0
        return true
    }

    private fun captureSensorSample(sample: SensorSample) {
        if (sample.timestampNs <= lastCaptureTimestampNs) return
        lastCaptureTimestampNs = sample.timestampNs
        val receivedNs = android.os.SystemClock.elapsedRealtimeNanos()
        expireSilentHeart(receivedNs)
        val lastHeartNs = heartRateTracker.lastHeartRateNs
        appendCaptureRecord(SensorCaptureRecord(sample, heartRate.takeIf { it in 20..240 && lastHeartNs != null },
            lastAccelerometerNs, sample.timestampNs, receivedNs, lastAccelerometerAccuracy,
            lastHeartNs))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun stopRestTicker(keepHandoff: Boolean = false) {
        restWake.cancel(keepHandoff)
        restMaySleep = false
        restTicker?.let(handler::removeCallbacks)
        restTicker = null
        outbound.removePeriodicRestTasks()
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
        setClock.cancel()
        if (countingPaused) resetCountingWindow()
        countingPaused = false
        Log.i(TAG, "completeSet begin manual=$manual session=$sessionId set=$setIndex reps=$reps samples=$captureSampleCount hr=[${heartRateTracker.setDiag.format()}]")
        if (manual && calibrationStage == null && measurementReady) flushForearmRotation()
        val rotationDiagnostics = forearmRotationDetector?.diagnostics()
        val wasCalibration = calibrationStage != null || sessionId.startsWith("calibration-")
        expireSilentHeart()
        markHeart(HeartRateLog.Mark.SET_END)
        if (!wasCalibration) {
            heartRateTracker.lowSetDetail(setIndex)?.let {
                LocalExitDiagnostics.runtimeNote("heart-rate-low", it, sessionId, "SET_COMPLETE", lastCaptureTimestampNs)
            }
        }
        if (!wasCalibration && heartRateTracker.setDiag.hasAnomaly) {
            LocalExitDiagnostics.runtimeNote("heart-rate-set", heartRateTracker.setDiag.format(), sessionId, "SET_COMPLETE", lastCaptureTimestampNs)
        }
        running = false
        cancelRepCues()
        unregisterMotionSensors()
        cancelMeasurementPreparation()
        val hadFirstSideClock = firstSideActiveSinceMs != null || firstSideActiveMs > 0
        freezeFirstSideClock()
        val typed = if (wasCalibration) null else enqueueTypedCount()
        if (!wasCalibration) noteDone(typed ?: (reps + repAdjustment).coerceIn(0, 9_999), true, weightKg)
        if (!wasCalibration) awayCoordinator.noteSetEnded()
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
        savedCapture?.let(captureTransfer::sendCaptureToPhone)
        if (typed != null) reps = typed // The capture above keeps what was measured.
        if (wasCalibration) {
            Log.i(CALIBRATION_TAG, "stage=CALIBRATION_RESULT session=$sessionId exerciseId=$exerciseId reps=$reps")
        }
        if (wasCalibration) sendLiveState("CALIBRATION_RESULT", false, force = true) else if (typed != null) replayManualSets() else replayCompletion()
        if (wasCalibration) haptics.completed() else { if (!endingSet) haptics.setComplete(); setEndCueKey = setCueKey() }
        calibrationStage = null
        measurementReady = false
        measurementArmed = false
        startPoseGate = null
        broadcastState(force = true)
        if (savedCapture != null || captureSampleCount == 0) resetCaptureBuffer(deleteChunks = true)
        persistRuntime()
        if (!wasCalibration) awayCoordinator.expectPhone()
        Log.i(
            TAG,
            "runtime load sensorEvents=$sensorEventCount uiBroadcasts=$uiBroadcastCount " +
                "liveStates=$liveStateCount maxOutboundQueue=${outbound.maxObservedQueue}",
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
        haptics.ready(running)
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
                if (atTarget) haptics.targetReached(running, force = true) else haptics.repShort(running, force = true)
                sendLiveState(currentWorkingPhase(), true, force = true, repAnnouncement = true)
                broadcastState(force = true)
            }, REP_CUE_TOKEN, cueDelayMs)
            vibratedNs = android.os.SystemClock.elapsedRealtimeNanos()
        } else {
            cancelRepCues()
            if (atTarget) haptics.targetReached(running) else haptics.repShort(running)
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

    private fun observeTempo(detection: dev.kyungmin.watchcoach.core.ReviewedPatternDetection, sample: SensorSample) {
        if (patterns.observeTempo(detection, sample, lastAccelerometerAccuracy, setId, attemptId, reps)) {
            haptics.ready(running); broadcastState(force = true); enqueueCheckpoint()
        }
    }

    private fun currentWorkingPhase(): String = WearBroadcastIntentBuilder.resolveWorkingPhase(
        WearWorkingPhaseInput(
            calibrationStageName = calibrationStage?.name,
            trackingMode = trackingProfile.mode,
            startDirectionSnapshot = startDirectionSnapshot,
            startDirectionStatus = startDirectionStatus,
            measurementReady = measurementReady,
            measurementArmed = measurementArmed,
            exerciseId = exerciseId,
        ),
    )

    private fun sendLiveState(
        phase: String,
        recording: Boolean,
        force: Boolean = false,
        restTelemetry: Boolean = false,
        periodicRest: Boolean = false,
        repAnnouncement: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        if (!force && now - lastStateAtMs < WearOutboundDispatcher.LIVE_STATE_MIN_INTERVAL_MS) return
        expireSilentHeart()
        lastStateAtMs = now
        val reportedReps = if (recording && !countingPaused) announcedReps() else reps
        outbound.dispatchLiveState(
            sessionId = sessionId, exerciseId = exerciseId, exerciseName = exerciseName,
            setIndex = setIndex, reportedReps = reportedReps, measuredReps = reps, targetReps = targetReps,
            weightKg = weightKg, heartRate = heartRate, phase = phase, recording = recording,
            restEndAtMs = restEndAtMs, captureSampleCount = captureSampleCount,
            trackingProfileId = trackingProfile.id,
            calibrated = trackingProfile.calibrationProfileVersion != null,
            setId = setId, attemptId = attemptId,
            force = force, restTelemetry = restTelemetry, periodicRest = periodicRest, repAnnouncement = repAnnouncement,
        )
        liveStateCount += 1
        if (force) cardio.sendStairs()
    }

    internal fun sendStairs(stairs: dev.kyungmin.watchcoach.core.LiveStairs) =
        sendToPhone(dev.kyungmin.watchcoach.core.LiveStairs.PATH, stairs.encode())

    internal fun sendPace(pace: dev.kyungmin.watchcoach.core.LiveCardioPace) =
        sendToPhone(dev.kyungmin.watchcoach.core.LiveCardioPace.PATH, pace.encode())

    private fun outboundPriority(path: String, coalescible: Boolean, repAnnouncement: Boolean = false): Int =
        outbound.outboundPriority(path, coalescible, repAnnouncement)

    private fun sendToPhone(
        path: String,
        payload: String,
        coalescible: Boolean = true,
        deliveryKey: String? = null,
        repAnnouncement: Boolean = false,
    ) = outbound.sendToPhone(path, payload, coalescible, deliveryKey, repAnnouncement)

    private fun enqueueOutbound(path: String, priority: Int, coalescible: Boolean, action: () -> Unit): Boolean =
        outbound.enqueueOutbound(path, priority, coalescible, action)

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
            val phoneClock = PhoneClock(this).current()
            val (saved, sampleCount) = WearCaptureStorage.finalizeCapture(
                filesDir = filesDir,
                allRecords = allRecords,
                input = CaptureManifestInput(
                    captureId = captureId,
                    sessionId = sessionId,
                    exerciseId = exerciseId,
                    exerciseName = exerciseName,
                    setId = setId,
                    setIndex = setIndex,
                    attemptId = attemptId,
                    reps = reps,
                    clockEpoch = WearClockEpoch.current(this),
                    wallClockOffsetMs = phoneClock?.offsetMs,
                    wallClockRttMs = phoneClock?.roundTripMs,
                    patternShadowCommandId = patterns.patternShadowCommandId,
                    frozenShadow = patterns.frozenShadow,
                    shadowUseConfirmed = patterns.shadowUseConfirmed,
                    shadowCount = patterns.shadowCount,
                    shadowInterrupted = patterns.shadowInterrupted,
                    shadowTraceSnapshot = patterns.shadowTraceSnapshot(isEmulator),
                    patternBinding = patterns.patternBinding,
                    patternWearing = patterns.patternWearing,
                    forearmHandwardX = forearmHandwardX,
                    patternSelectionMode = patterns.patternSelectionMode,
                    startDirectionStatus = startDirectionStatus,
                    startDirectionSnapshot = startDirectionSnapshot,
                    countingStartNs = countingStartNs,
                    hangReference = hangReference,
                    countingExclusions = countingExclusions,
                    countingExcludedAfterNs = countingExcludedAfterNs,
                    tempoSettings = patterns.tempoSettings,
                    tempoMuted = patterns.tempoMuted,
                    tempoHint = patterns.tempoHint,
                    startWristContext = startWristContext,
                    startWristDeviceId = startWristDeviceId,
                    frozenActive = patterns.frozenActive,
                    activeSampleCalls = patterns.activeSampleCalls,
                    activeUseConfirmed = patterns.activeUseConfirmed,
                    activeInterrupted = patterns.activeInterrupted,
                    trackingProfile = trackingProfile,
                ),
                heartLog = encodeHeartLog(),
            )
            captureTransfer.rememberPendingCapture(captureId)
            captureTransfer.writeStorageReport()
            Log.i(TAG, "capture saved id=$captureId samples=$sampleCount bytes=${saved.bytes.size}")
            val finalizedChunks = captureChunkFiles.toList()
            captureChunkFiles.clear()
            if (!persistRuntime()) {
                captureChunkFiles.addAll(finalizedChunks)
                throw java.io.IOException("Finalized capture checkpoint failed")
            }
            finalizedChunks.forEach(File::delete)
            heartRateTracker.log.savedWith(captureId)
            sendToPhone(WearSync.PATH_CAPTURE_MANIFEST_V3, saved.manifest)
            saved
        }.onFailure {
            captureRecoveryError = it.message ?: "Capture finalization failed"
            running = false; resting = false; paused = true
            persistRuntime()
            Log.e(TAG, "capture save failed session=$sessionId set=$setIndex samples=$captureSampleCount", it)
        }.getOrNull()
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

    private fun flushCaptureChunk(alwaysPersistRuntime: Boolean): Boolean =
        persistence.flushCaptureChunk(alwaysPersistRuntime)

    private fun resetCaptureBuffer(deleteChunks: Boolean) {
        persistence.clearAsyncState()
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

    private fun writeStorageReport(): Unit = captureTransfer.writeStorageReport()

    private fun retryPendingCaptures(): Unit = captureTransfer.retryPendingCaptures()

    private fun resetSessionFields() {
        unilateralProgress = null
        firstSideActiveMs = 0; firstSideActiveSinceMs = null
        countingPaused = false; countingResetAfterNs = 0L; setEndHeld = false; editStatus = ""
        patterns.resetSession()
        startWristContext = ""; startWristDeviceId = ""
        hangReference = null
        startDirectionSnapshot = ""; countingStartNs = null; startDirectionStatus = "UNCONFIRMED"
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
        heartRate = 0; heartRateTracker.resetAll()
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
        setClock.cancel()
        stopRestTicker()
        phoneWatchdog?.let(handler::removeCallbacks)
        phoneWatchdog = null
        if (::sensorManager.isInitialized) unregisterAllSensors()
        foregroundNotifier.stopForeground()
    }

    private fun broadcastState(force: Boolean = false) {
        val elapsed = android.os.SystemClock.elapsedRealtime()
        // Count changes and phase transitions force an immediate update. Between them only the
        // sample count changes on every motion event. Keep fast updates for preparation and calibration.
        val interval = if (running && measurementReady && calibrationStage == null &&
            patterns.patternShadowCommandId.isBlank()) WearOutboundDispatcher.LIVE_STATE_MIN_INTERVAL_MS
        else UI_BROADCAST_INTERVAL_MS
        if (!force && elapsed - lastUiBroadcastElapsedMs < interval) return
        expireSilentHeart()
        lastUiBroadcastElapsedMs = elapsed
        val now = System.currentTimeMillis()
        recordState.observe(sessionId, setId, attemptId, running || paused && !resting && pausedRestRemainingMs == 0L)
        WatchSessionTally.get(this).observe(
            sessionId, setId, attemptId, running, resting, paused, reps, weightKg, heartRate, now,
            assisted = dev.kyungmin.watchcoach.core.AssistedExercise.matches(exerciseId, exerciseName),
            pounds = weightUnit == WeightUnit.LB,
        )
        recordState.currentRecord()?.let { WatchSessionTally.get(this).noteSetRecord(it.sessionId, it.setId) }
        val phase = currentPhase()
        LocalExitDiagnostics.workoutPhase(phase, sessionId, lastCaptureTimestampNs)
        val homeStore = WatchHomeStore(this)
        val intent =
            WearBroadcastIntentBuilder.buildStateIntent(
                packageName = packageName,
                state = WearBroadcastState(
                    paired = paired,
                    goesOnAlone = awayCoordinator.goesOnAlone(sessionId),
                    running = running,
                    resting = resting,
                    paused = paused,
                    countingPaused = countingPaused,
                    sessionId = sessionId,
                    exerciseId = exerciseId,
                    exerciseName = exerciseName,
                    setIndex = setIndex,
                    setId = setId,
                    attemptId = attemptId,
                    unilateralProgress = unilateralProgress,
                    setEndCued = setEndCueKey.isNotEmpty() && setEndCueKey == setCueKey(),
                    holdExercise = setClock.holdExercise,
                    holdTargetSeconds = setClock.holdTargetSeconds,
                    holdElapsedMs = setClock.holdElapsed(),
                    setClockRemaining = setClock.remaining(),
                    setClockTotal = setClock.setClockTotal,
                    trackingProfile = trackingProfile,
                    sensorLost = motionPipeline.sensorLost && running && !paused,
                    editStatus = editStatus,
                    targetReps = targetReps,
                    weightKg = weightKg,
                    weightUnit = weightUnit,
                    previousWeightUnit = previousWeightUnit,
                    restSeconds = restSeconds,
                    phoneRev = phoneRev,
                    mySeq = mySeq,
                    restEndAtMs = restEndAtMs,
                    restMaySleep = restMaySleep,
                    restTotalMs = restTotalMs(),
                    pausedRestRemainingMs = pausedRestRemainingMs,
                    lastSetReps = lastSetReps,
                    doneReps = doneReps,
                    doneWeightKnown = doneWeightKnown,
                    doneWeightKg = doneWeightKg,
                    reps = reps,
                    announcedReps = announcedReps(),
                    repAdjustment = repAdjustment,
                    heartRate = heartRate,
                    captureSampleCount = captureSampleCount,
                    maxCaptureSamples = MAX_CAPTURE_SAMPLES,
                    phase = phase,
                    completedSessionId = homeStore.completion()?.sessionId.orEmpty(),
                    showCompletion = homeStore.showsCompletion(),
                    patternShadowCommandId = patterns.patternShadowCommandId,
                    shadowCount = patterns.shadowCount,
                    tempoHint = patterns.tempoHint,
                    tempoSettings = patterns.tempoSettings,
                    tempoMuted = patterns.tempoMuted,
                    shadowLastEventIndex = patterns.lastShadowEventIndex,
                    shadowLastEmissionNs = patterns.lastShadowEmissionNs,
                    measurementReady = measurementReady,
                    preparationHoldMs = preparationHoldMs,
                ),
                recordState = recordState,
                calibrationCameraState = calibrationCameraState,
                workoutControls = workoutControls,
                manualOutbox = manualOutbox,
            ).apply {
                cardioSettings?.let { putExtra("cardioSettings", it.encode()) }
                cardio.live()?.let { putExtra("cardioRecord", it.encode()) }
            }
        // The visible activity already advances the rest clock from the absolute deadline.
        // Keep tally and diagnostics above, and always deliver changes, requests and cue ticks.
        if (resting && cardioSettings == null) {
            val snapshot = intent.extras
            val previous = lastRestSnapshot
            @Suppress("DEPRECATION")
            if (!force && snapshot != null && previous != null && snapshot.keySet() == previous.keySet() &&
                snapshot.keySet().all { snapshot.get(it) == previous.get(it) }) return
            lastRestSnapshot = snapshot
        } else {
            lastRestSnapshot = null
        }
        uiBroadcastCount += 1
        sendBroadcast(intent)
    }

    private fun currentPhase(): String {
        val (manualConflict, manualPending) = WearBroadcastIntentBuilder.manualStatusFlags(manualOutbox, sessionId, setId, attemptId)
        return WearBroadcastIntentBuilder.resolvePhase(
            WearPhaseInput(
                captureRecoveryError = captureRecoveryError,
                resting = resting,
                paused = paused,
                running = running,
                sessionId = sessionId,
                manualConflict = manualConflict,
                manualPending = manualPending,
                unilateralProgress = unilateralProgress,
                workingPhase = currentWorkingPhase(),
            ),
        )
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

    private val isEmulator: Boolean
        get() = Build.FINGERPRINT.contains("generic", ignoreCase = true) || Build.MODEL.contains("sdk_gwear", ignoreCase = true)

    companion object {
        private val MUTATING_COMMANDS = setOf("START", "SET", "SYNC", "REST", "PAUSE", "RESUME", "STOP", "END", "COMPLETE", "SET_COMPLETE")
        private const val KEY_MAY_GO_ON = "sessionMayGoOn"
        private const val TAG = "WatchCoachCapture"
        private const val CALIBRATION_TAG = "WatchCoachCalibration"
        const val ACTION_STATE = "dev.kyungmin.watchcoach.wear.RUNTIME_STATE"
        const val ACTION_WORKOUT_CONTROL = "dev.kyungmin.watchcoach.wear.WORKOUT_CONTROL"
        const val EXTRA_COMMAND = "command"
        private val REP_CUE_TOKEN = Any()
        /** Lands the rest tick just past a whole second so the countdown has already changed. */
        private const val REST_TICK_SLACK_MS = 5L
        internal fun restBoundaryDelayMs(leftMs: Long): Long {
            val untilBoundary = (leftMs % 1_000L).takeIf { it > 0L } ?: 1_000L
            return untilBoundary + REST_TICK_SLACK_MS
        }
        /** If the phone's SET arrives this close to the watch's deadline, still play the 0 s rest-end buzz. */
        private const val REST_END_ARRIVAL_TOLERANCE_MS = 750L
        private const val REST_END_CUE_MAX_DELAY_MS = 5_000L
        private const val ACTIVE_HEART_PERIOD_US = 200_000
        private const val PHONE_HEARTBEAT_TIMEOUT_MS = 12_000L
        private const val PHONE_WATCHDOG_INTERVAL_MS = 3_000L
        private const val PHONE_ASK_INTERVAL_MS = 30_000L
        private const val CAPTURE_CHUNK_SAMPLES = 1000
        private const val MAX_CAPTURE_SAMPLES = 60_000
        private const val UI_BROADCAST_INTERVAL_MS = 125L
        private const val PREPARATION_PRIME_WINDOW_NS = 1_200_000_000L
        private const val MAX_PREPARATION_PRIME_SAMPLES = 150
    }
}
