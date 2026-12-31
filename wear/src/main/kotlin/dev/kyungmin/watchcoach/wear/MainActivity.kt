package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.EditText
import android.text.InputType
import android.text.InputFilter
import android.text.Editable
import android.text.TextWatcher
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.EmulatorBridgeClient
import dev.kyungmin.watchcoach.core.RestCountdownCalculator
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.ManualSetCommand
import dev.kyungmin.watchcoach.core.ManualSetOperation
import dev.kyungmin.watchcoach.core.ManualSetStatus
import dev.kyungmin.watchcoach.core.WireCodec

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    // UI-ready is send-only. The emulator listener already owns the relay reader.
    private val emulatorBridge = if (isEmulator) EmulatorBridgeClient { _, _ -> } else null
    private lateinit var otaCoordinator: dev.kyungmin.watchcoach.updates.OtaCoordinator
    private var unsubscribeUpdates: (() -> Unit)? = null
    private var updateStateText: TextView? = null
    private val isEmulator: Boolean
        get() = Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
            Build.MODEL.contains("sdk_gwear", ignoreCase = true)

    private var paired = false
    private var goesOnAlone = false
    private var running = false
    private var resting = false
    /** A rest the phone paused: the rest screen stays, with its time frozen at [pausedRestRemainingMs]. */
    private var restPaused = false
    /** A touch or bezel turn lights the whole rest screen until then; otherwise only the time stays bright. */
    private var restWakeUntilMs = 0L
    private var otherSideShown = false
    private var pausedRestRemainingMs = 0L
    private var paused = false
    private var screenDimmed = false
    private var sessionId = ""
    private var exerciseId = ""
    private var setId = ""
    private var attemptId = ""
    private var manualRequired = false
    /** The motion sensor stopped delivering: the set is finished or corrected by hand. */
    private var sensorLost = false
    private var manualStatus = ""
    private var unilateralStage = ""
    /** The exercise of the last set seen on this screen; a rest leading elsewhere names the next one. */
    private var workedExerciseId = ""
    private var exerciseName = ""
    private var setIndex = 0
    private var targetReps = 10
    private var weightKg: Double? = null
    private var weightUnit = WeightUnit.KG
    private var previousWeightUnit = WeightUnit.KG
    private var restSeconds = 60
    private var restEndAtMs = 0L
    private var restTotalMs = 0L
    private var reps = 0
    private var heartRate = 0
    private val heartGate = dev.kyungmin.watchcoach.core.HeartDisplayGate()
    private var shownHeart = 0
    private var runtimePhase = "IDLE"
    private var holdExercise = false
    private var cardioSettings: dev.kyungmin.watchcoach.core.CardioSettings? = null
    private var cardioRecord: dev.kyungmin.watchcoach.core.CardioRecord? = null
    private var holdTargetSeconds = 30
    private var holdElapsedMs = -1L
    private fun holdTime(now: Long) = (holdElapsedMs + if (paused) 0 else (now - setClockReceivedAt).coerceAtLeast(0)).coerceAtLeast(0)
    private var setClockRemaining = -1L
    private var setClockTotal = 1L
    private var setClockReceivedAt = 0L
    private fun clockLeft(now: Long) = if (setClockRemaining < 0) -1L else
        (setClockRemaining - if (paused) 0 else (now - setClockReceivedAt).coerceAtLeast(0)).coerceAtLeast(0)
    private var personalizedTracking = false
    private var shadowCommandId = ""
    private var shadowCount = 0
    private var shadowEventIndex = -1
    private var shadowEmissionNs = -1L
    private var frameCommitPending = ""
    private lateinit var face: WatchWorkoutFace
    private lateinit var pager: WatchPager
    private lateinit var editPage: EditPageView
    private lateinit var auxPage: AuxPageView
    /** 0 = the set just finished, 1 = the next set; a rest opens on the next set, the one still to be done. */
    private var restEditSegment = 1
    // The finished set's saved values come from the service; this screen may not have existed when the set ran.
    private var lastWorkingReps = -1
    private var lastWorkingWeight: Double? = null
    private var lastWorkingWeightKnown = false
    private var wasResting = false
    /** 0 while the rest runs, 1 when it is paused; animated over 340 ms when the pause state changes (design 4-1). */
    private var restMorphTarget = 0f
    private var restMorphAnimator: android.animation.ValueAnimator? = null
    private var countingPausedForEdit = false
    private var serviceCountingPaused = false
    private var rotaryRemainder = 0f
    private val homeStore by lazy { WatchHomeStore(this) }
    private var phoneResultStatus = ""
    private var phoneResultPending = false
    private var resultGeneration = 0
    private var displayedCompletionSession = ""
    internal var resultOpener: (Intent, (Boolean) -> Unit) -> Unit = { request, done -> WatchPhoneResult.open(this, request, done) }
    private val clockTicker = object : Runnable {
        override fun run() {
            if (::face.isInitialized) {
                val text = java.time.LocalTime.now().format(clockFormatter)
                listOf(face.clock, setDone.clock, calibrationView.clock, resultView.clock).forEach { it.text = text }
            }
            handler.postDelayed(this, 30_000)
        }
    }
    private lateinit var failureNotice: TextView
    private lateinit var shadowText: TextView

    private val runtimeStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            uiBoundary("runtime receiver") {
                if (intent.action == WatchLanguage.ACTION_LANGUAGE_CHANGED) { recreate(); return@uiBoundary }
                if (intent.action == WearWorkoutService.ACTION_STATE) applyRuntimeState(intent)
                else if (intent.action == WatchHomeStore.ACTION_OVERVIEW) updateUi()
                else if (intent.action == WearWorkoutService.ACTION_WORKOUT_CONTROL) {
                    updateUi()
                    val message = when (intent.getStringExtra("status")) {
                        "STALE", "NO_PLAN" -> getString(R.string.watch_reselect_routine)
                        "BUSY" -> getString(R.string.watch_check_active_on_phone)
                        "REJECTED" -> getString(R.string.watch_requested_set_changed)
                        else -> null
                    }
                    if (message != null) Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private lateinit var restRing: RestProgressRing
    private val manualOutbox by lazy { ManualSetOutbox(this) }
    private val workoutControls by lazy { WatchWorkoutOutbox(this) }
    private var tempoEnabled = false
    private var tempoHint = ""
    private var uiVisible = true
    private val restUiTicker = Runnable { updateUi() }

    private fun scheduleClockUi() {
        handler.removeCallbacks(restUiTicker)
        if (!uiVisible || paused) return
        val now = System.currentTimeMillis()
        val left = clockLeft(now)
        val timingSet = running || runtimePhase == "OTHER_SIDE_WORKING"
        val delay = when {
            resting && restEndAtMs > now -> WearWorkoutService.restBoundaryDelayMs(restEndAtMs - now)
            timingSet && holdExercise && holdElapsedMs >= 0 -> 1_000L - holdTime(now) % 1_000L
            timingSet && left > 0 -> countdownBoundary(left)
            else -> return
        }
        handler.postDelayed(restUiTicker, delay)
    }

    private fun countdownBoundary(leftMs: Long) = (leftMs % 1_000L).takeIf { it > 0L } ?: 1_000L

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(WatchLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        otaCoordinator = dev.kyungmin.watchcoach.updates.OtaCoordinator.get(this)
        setContentView(buildUi())
        startServiceSafely(Intent(this, WearCommandService::class.java))
        registerReceiver(runtimeStateReceiver, IntentFilter(WearWorkoutService.ACTION_STATE).apply {
            addAction(WearWorkoutService.ACTION_WORKOUT_CONTROL)
            addAction(WatchHomeStore.ACTION_OVERVIEW)
            addAction(WatchLanguage.ACTION_LANGUAGE_CHANGED)
        }, android.content.Context.RECEIVER_NOT_EXPORTED)
        if (!isEmulator) requestPermissionsIfNeeded()
        updateUi()
        startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "QUERY"))
        applyCommandIntent(intent)
        sendWatchUiReady()
    }

    private fun sendWatchUiReady() {
        val payload = WearSync.watchUiReady(sessionId)
        Thread {
            runCatching {
                Tasks.await(Wearable.getNodeClient(this).connectedNodes).forEach { node ->
                    Tasks.await(Wearable.getMessageClient(this).sendMessage(node.id, WearSync.PATH_WATCH_UI_READY, payload.toByteArray()))
                }
            }
            emulatorBridge?.send(WearSync.PATH_WATCH_UI_READY, payload)
        }.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyCommandIntent(intent)
    }

    private fun applyCommandIntent(intent: Intent) = uiBoundary("command intent") {
        val command = intent.getStringExtra("command") ?: return@uiBoundary
        startServiceSafely(Intent(this, WearWorkoutService::class.java).apply {
            putExtra(WearWorkoutService.EXTRA_COMMAND, command)
            putExtra("session", intent.getStringExtra("session").orEmpty())
            putExtra("exerciseId", intent.getStringExtra("exerciseId").orEmpty())
            putExtra("exerciseName", intent.getStringExtra("exerciseName").orEmpty())
            putExtra("setIndex", intent.getIntExtra("setIndex", 0))
            putExtra("targetReps", intent.getIntExtra("targetReps", 10))
            putExtra("weightKg", intent.getDoubleExtra("weightKg", Double.NaN))
            putExtra("restSeconds", intent.getIntExtra("restSeconds", 60))
            putExtra("restEndAtMs", intent.getLongExtra("restEndAtMs", 0L))
        })
    }

    private fun applyRuntimeState(intent: Intent) {
        paired = intent.getBooleanExtra("paired", paired)
        goesOnAlone = intent.getBooleanExtra("goesOnAlone", false)
        running = intent.getBooleanExtra("running", running)
        restPaused = intent.getBooleanExtra("restPaused", false)
        pausedRestRemainingMs = intent.getLongExtra("pausedRestRemainingMs", 0L)
        resting = intent.getBooleanExtra("resting", resting) || restPaused
        paused = intent.getBooleanExtra("paused", paused)
        sessionId = intent.getStringExtra("session").orEmpty()
        exerciseId = intent.getStringExtra("exerciseId").orEmpty()
        setId = intent.getStringExtra("setId").orEmpty()
        attemptId = intent.getStringExtra("attemptId").orEmpty()
        manualRequired = intent.getBooleanExtra("manualRequired", false)
        sensorLost = intent.getBooleanExtra("sensorLost", false)
        holdExercise = intent.getBooleanExtra("holdExercise", false)
        cardioSettings = intent.getStringExtra("cardioSettings")?.let(dev.kyungmin.watchcoach.core.CardioSettings::decode)
        cardioRecord = intent.getStringExtra("cardioRecord")?.let(dev.kyungmin.watchcoach.core.CardioRecord::decode)
        holdTargetSeconds = intent.getIntExtra("holdTargetSeconds", 30)
        holdElapsedMs = intent.getLongExtra("holdElapsedMs", -1L)
        setClockRemaining = intent.getLongExtra("setClockRemaining", -1L)
        setClockTotal = intent.getLongExtra("setClockTotal", 1L).coerceAtLeast(1)
        setClockReceivedAt = System.currentTimeMillis()
        manualStatus = intent.getStringExtra("manualStatus").orEmpty()
        unilateralStage = intent.getStringExtra("unilateralStage").orEmpty()
        tempoEnabled = intent.getBooleanExtra("tempoEnabled", false)
        tempoHint = intent.getStringExtra("tempoHint").orEmpty()
        exerciseName = watchExerciseName(this, exerciseId, intent.getStringExtra("exerciseName").orEmpty())
            .ifBlank { getString(R.string.watch_idle) }
        setIndex = intent.getIntExtra("setIndex", setIndex)
        targetReps = intent.getIntExtra("targetReps", targetReps).coerceAtLeast(1)
        weightKg = intent.getDoubleExtra("weightKg", Double.NaN).takeUnless { it.isNaN() }
        weightUnit = WeightUnit.fromLabel(intent.getStringExtra("weightUnit"))
        previousWeightUnit = WeightUnit.fromLabel(intent.getStringExtra("previousWeightUnit"))
        lastWorkingReps = intent.getIntExtra("doneReps", -1)
        lastWorkingWeightKnown = intent.getBooleanExtra("doneWeightKnown", false)
        lastWorkingWeight = intent.getDoubleExtra("doneWeightKg", Double.NaN).takeUnless { it.isNaN() }
        restSeconds = intent.getIntExtra("restSeconds", restSeconds).coerceAtLeast(0)
        restEndAtMs = intent.getLongExtra("restEndAtMs", restEndAtMs)
        restTotalMs = intent.getLongExtra("restTotalMs", 0L)
        reps = intent.getIntExtra("reps", reps)
        heartRate = intent.getIntExtra("heartRate", heartRate)
        runtimePhase = intent.getStringExtra("phase").orEmpty().ifBlank { runtimePhase }
        personalizedTracking = intent.getBooleanExtra("personalized", personalizedTracking)
        shadowCommandId = intent.getStringExtra("patternShadowCommandId").orEmpty()
        shadowCount = intent.getIntExtra("patternShadowCount", 0)
        shadowEventIndex = intent.getIntExtra("patternShadowEventIndex", -1)
        shadowEmissionNs = intent.getLongExtra("patternShadowEmissionNs", -1L)
        preparationHoldMs = intent.getLongExtra("preparationHoldMs", -1L)
        preparationHoldTargetMs = intent.getLongExtra("preparationHoldTargetMs", -1L)
        phoneCameraRecording = intent.getBooleanExtra("phoneCameraRecording", false)
        calibrationConfirmedReps = intent.getIntExtra("calibrationConfirmedReps", -1).takeIf { it >= 0 }
        trackSetEnd(intent)
        serviceCountingPaused = intent.getBooleanExtra("countingPaused", false)
        releaseOrphanedCountingPause(serviceCountingPaused)
        if (running || resting || paused || sessionId.isNotBlank()) {
            homeStore.leaveCompletion()
            resultGeneration += 1; phoneResultPending = false; phoneResultStatus = ""
        }
        updateScreenPolicy()
        if (updateUi() && ::failureNotice.isInitialized) failureNotice.visibility = View.GONE
    }

    override fun onResume() {
        super.onResume()
        CardioStore(this).retry()
        // Creation already queried the owner. Only a return from pause needs another snapshot.
        val returning = !uiVisible
        uiVisible = true
        stayAwakeWhileWaiting()
        unsubscribeUpdates = otaCoordinator.observe { state ->
            if (uiVisible) {
                updateStateText?.text = state.message
                updateStateText?.visibility = if (otaCoordinator.store.local()?.phase == dev.kyungmin.watchcoach.updates.OtaPhase.USER_ACTION_REQUIRED) View.VISIBLE else View.GONE
            }
        }
        if (returning) startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "QUERY"))
        updateScreenPolicy()
        otaCoordinator.attach(this)
        handler.removeCallbacks(clockTicker)
        handler.post(clockTicker)
        updateUi()
    }

    override fun onPause() {
        uiVisible = false
        handler.removeCallbacks(idleAwakeEnd)
        handler.removeCallbacks(clockTicker)
        handler.removeCallbacks(restUiTicker)
        handler.removeCallbacks(preparationFlashEnd)
        handler.removeCallbacks(calibrationDoneEnd)
        unsubscribeUpdates?.invoke()
        unsubscribeUpdates = null
        otaCoordinator.detach(this)
        hideSetDone(immediate = true)
        setDone.check.finish()
        setDone.seekEntrance(1f)
        calibrationView.stopUiAnimations()
        restMorphAnimator?.end()
        face.clearSetRestMorph()
        face.heart.show(0)
        face.value.animate().cancel()
        face.value.translationY = 0f
        face.valueGhost.animate().cancel()
        face.valueGhost.alpha = 0f
        lastCountShown = ""
        restRing.stopUiAnimations()
        // Leaving the editor page (e.g. the side button) sends the same resume closing it does, and the app comes back on the counter.
        pager.show(0)
        face.stepDown.stopUiAnimation()
        face.stepUp.stopUiAnimation()
        face.restPause.stopUiAnimation()
        face.restSkip.stopUiAnimation()
        editPage.stopUiAnimations()
        auxPage.stopUiAnimations()
        super.onPause()
    }

    override fun onDestroy() {
        resultGeneration += 1
        handler.removeCallbacks(clockTicker)
        unsubscribeUpdates?.invoke()
        handler.removeCallbacks(restUiTicker)
        runCatching { unregisterReceiver(runtimeStateReceiver) }
        super.onDestroy()
    }

    private fun buildUi(): View {
        face = WatchWorkoutFace(this)
        face.action.setOnClickListener { openFinishedWorkout() }
        face.restSkip.onClick = { if (face.setTiming && !timedSetControls()) Unit else if (runtimePhase in setOf(SIDE_PHASE, "OTHER_SIDE_WORKING")) sendSideDecision(dev.kyungmin.watchcoach.core.WatchWorkoutAction.FINISH_WATCH_SIDE_ONLY) else requestWorkoutControl() }
        face.restPause.onClick = { if (face.setTiming) completeTimedSet() else if (face.board == WatchBoard.MANUAL) finishCurrentSet() else toggleRestPause() }
        listOf(face.stepDown to -1, face.stepUp to 1).forEach { (button, sign) ->
            button.onClick = {
                button.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                if (face.board == WatchBoard.MANUAL) editValue(EditPageView.Field.REPS, sign) else adjustRest(sign * 10)
            }
        }
        // The set and weight line of a manual set opens the same editor a swipe down does.
        face.subtitle.setOnClickListener { if (face.board == WatchBoard.MANUAL) pager.show(-1, animate = true) }
        face.subtitle.isClickable = false
        face.hint.setOnClickListener { if (runtimePhase == "START_DIRECTION_WAITING") bypassStartDirection() else if (face.noticeAction != null) face.noticeAction?.invoke() }
        editPage = EditPageView(this).apply {
            onDelta = { field, delta -> editValue(field, delta) }
            onKeypad = { field -> keypadFor(field) }
            onFinish = { if (cardioSettings != null) completeTimedSet() else finishCurrentSet() }
            onSegment = { restEditSegment = it; updateUi() }
        }
        auxPage = AuxPageView(this)
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); addView(face, FrameLayout.LayoutParams(-1, -1)) }
        restRing = RestProgressRing().apply { visibility = View.GONE; isClickable = false }
        frame.addView(restRing, FrameLayout.LayoutParams(-1, -1))
        shadowText = label("", 11f, WatchWorkoutFace.MUTED).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        frame.addView(shadowText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = dp(30) })
        pager = WatchPager(this, frame, editPage, auxPage).apply {
            onPage = { page -> onPageChanged(page) }
        }
        // Full screens that take over the pages: calibration, the workout result, and on top of everything the
        // few seconds after a set ends.
        calibrationView = CalibrationView(this).apply { visibility = View.GONE; isClickable = true }
        resultView = WorkoutResultView(this).apply { visibility = View.GONE; isClickable = true; onOpen = { openFinishedWorkout() } }
        setDone = SetDoneView(this).apply { background = null }
        setDoneLayer = FrameLayout(this).apply {
            background = android.graphics.drawable.ColorDrawable(Color.BLACK)
            visibility = View.GONE; isClickable = true
            setOnClickListener { hideSetDone() }
            addView(setDone, FrameLayout.LayoutParams(-1, -1))
        }
        return FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(pager, FrameLayout.LayoutParams(-1, -1))
            addView(calibrationView, FrameLayout.LayoutParams(-1, -1))
            addView(resultView, FrameLayout.LayoutParams(-1, -1))
            addView(setDoneLayer, FrameLayout.LayoutParams(-1, -1))
            // Korean wraps between any two letters; the joiner keeps each word whole on a small screen.
            val unavailable = getString(R.string.watch_state_unavailable).replace(Regex("(?<=[가-힣])(?=[가-힣])"), "\u2060")
            failureNotice = label(unavailable, 15f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(24), dp(24), dp(24))
                setBackgroundColor(Color.BLACK)
                visibility = View.GONE
                setOnClickListener {
                    startServiceSafely(Intent(this@MainActivity, WearWorkoutService::class.java)
                        .putExtra(WearWorkoutService.EXTRA_COMMAND, "QUERY"))
                }
            }
            addView(failureNotice, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private lateinit var calibrationView: CalibrationView
    private lateinit var resultView: WorkoutResultView
    private lateinit var setDone: SetDoneView
    private lateinit var setDoneLayer: FrameLayout
    private val tally by lazy { WatchSessionTally.get(this) }
    /** The set being measured right now, kept so its end can be announced with the numbers it ended on. */
    private var workingSet: SetMoment? = null
    /** The finished set on screen (screens 3, 7, 8), or null. */
    private var shownSet: SetMoment? = null
    private var setDoneUntilMs = 0L
    private val setDoneEnd = Runnable { hideSetDone() }
    private val preparationFlash = PreparationFlashGuard()
    private val preparationFlashEnd = Runnable { updateUi() }
    private var preparationHoldMs = -1L
    private var preparationHoldTargetMs = -1L
    private var phoneCameraRecording = false
    private var calibrationConfirmedReps: Int? = null
    /** Screen 11 stays at least 3.5 s even when the phone closes the calibration session right away. */
    private var calibrationDone: Pair<Int, Int?>? = null
    private var calibrationDoneSession = ""
    private var calibrationDoneUntilMs = 0L
    private val calibrationDoneEnd = Runnable { updateUi() }
    private var phoneResultColor = WatchWorkoutFace.MUTED
    /** The number of the set the watch last saw end, for the rest editor's "방금 1세트"; 0 when unknown. */
    private var lastFinishedSetNumber = 0

    /**
     * Notices the moment a measured set ends (the watch counted to the end, the user submitted a count, or the
     * phone moved to rest) and shows screen 3, or 7/8 when the phone reports a record for that set.
     */
    private fun trackSetEnd(intent: Intent) {
        // A side decision takes priority over the ordinary completion announcement.
        if (runtimePhase == SIDE_PHASE || runtimePhase == "OTHER_SIDE_WORKING") {
            workingSet = null
            hideSetDone(immediate = true)
            return
        }
        if (::face.isInitialized && face.setTiming && !paused && (resting || !running)) {
            lastFinishedSetNumber = workingSet?.setNumber ?: setIndex + 1
            workingSet = null
            hideSetDone(immediate = true)
            return
        }
        val calibration = sessionId.startsWith("calibration-")
        val previous = workingSet
        if (running && !resting && !paused && !calibration && setId.isNotBlank()) {
            workingSet = SetMoment(sessionId, setId, exerciseId, exerciseName, setIndex + 1, displayedCount() ?: reps, weightKg, weightUnit = weightUnit)
            // The next set has started: the moment of the previous one is over.
            shownSet?.let { if (it.setId != setId || it.sessionId != sessionId) hideSetDone(immediate = true) }
            return
        }
        shownSet?.let { shown ->
            val record = SetRecord.from(intent, shown.setId)
            if (record != null && shown.record == null) {
                tally.noteRecord(shown.sessionId, shown.exerciseId)
                showSetDone(shown.copy(record = record), switching = true)
            }
        }
        if (paused) return
        workingSet = null
        if (previous == null || previous.sessionId != sessionId) return
        val finished = when {
            setId == previous.setId && !running && !resting -> previous.copy(reps = displayedCount() ?: reps, weightKg = weightKg, weightUnit = weightUnit)
            resting -> previous
            else -> return
        }
        lastFinishedSetNumber = finished.setNumber
        if ((finished.reps ?: 0) <= 0 || !uiVisible) return
        val record = SetRecord.from(intent, finished.setId)
        if (record != null) tally.noteRecord(finished.sessionId, finished.exerciseId)
        // The service already played its long set-complete pattern for a set it ended; a new buzz would cut it short.
        showSetDone(finished.copy(record = record), switching = false, buzz = !intent.getBooleanExtra("setEndCued", false))
    }

    private fun showSetDone(moment: SetMoment, switching: Boolean, buzz: Boolean = true) {
        val quiet = Moment.reducedMotion(this)
        // The window runs on the monotonic clock the handler uses, so a wall-clock change cannot stretch it.
        val now = android.os.SystemClock.uptimeMillis()
        shownSet = moment
        val clockText = java.time.LocalTime.now().format(clockFormatter)
        setDoneLayer.animate().cancel(); setDone.animate().cancel()
        if (switching) {
            // A record reported a moment later replaces the plain check, with enough time left to read it.
            setDoneUntilMs = maxOf(setDoneUntilMs, now + 2_500L)
            if (quiet) setDone.bind(moment, clockText)
            else setDone.animate().alpha(0f).setDuration(100).withEndAction {
                setDone.bind(moment, clockText); setDone.playEntrance(); setDone.animate().alpha(1f).setDuration(150).start()
            }.start()
        } else {
            setDoneUntilMs = now + Moment.SET_DONE_MS
            setDone.bind(moment, clockText)
            pager.show(0)
            setDoneLayer.visibility = View.VISIBLE
            setDoneLayer.background.alpha = 255
            if (quiet) { setDoneLayer.alpha = 1f; setDone.alpha = 1f }
            else {
                // Dip to black, then the content: the counter underneath never shows through the new screen.
                setDoneLayer.alpha = 0f; setDone.alpha = 0f
                setDoneLayer.animate().alpha(1f).setDuration(120).withEndAction { setDone.animate().alpha(1f).setDuration(150).start() }.start()
            }
            if (setDone.look == SetDoneView.Look.DONE) setDone.check.play()
            else setDone.playEntrance()
            if (buzz) buzzOnce()
        }
        handler.removeCallbacks(setDoneEnd)
        handler.postDelayed(setDoneEnd, (setDoneUntilMs - now).coerceAtLeast(0L))
        coverPages()
    }

    private fun hideSetDone(immediate: Boolean = false) {
        handler.removeCallbacks(setDoneEnd)
        if (shownSet == null && setDoneLayer.visibility != View.VISIBLE) return
        shownSet = null
        setDoneLayer.animate().cancel(); setDone.animate().cancel()
        if (immediate || Moment.reducedMotion(this)) { setDoneLayer.visibility = View.GONE; coverPages(); return }
        // The content fades to black first, then the black lifts off the rest screen.
        setDone.animate().alpha(0f).setDuration(140).withEndAction {
            setDoneLayer.animate().alpha(0f).setDuration(160).withEndAction {
                if (shownSet == null) setDoneLayer.visibility = View.GONE
                coverPages()
            }.start()
        }.start()
    }

    /** Pages hidden under a full screen are hidden from accessibility too. */
    private fun coverPages() {
        val covered = setDoneLayer.visibility == View.VISIBLE || calibrationView.visibility == View.VISIBLE || resultView.visibility == View.VISIBLE
        pager.importantForAccessibility = if (covered) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        calibrationView.importantForAccessibility = if (setDoneLayer.visibility == View.VISIBLE) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        resultView.importantForAccessibility = calibrationView.importantForAccessibility
    }

    /** One short buzz when a set ends; no sound. */
    private fun buzzOnce() {
        val vibrator = getSystemService(android.os.Vibrator::class.java) ?: return
        if (!vibrator.hasVibrator()) return
        vibrator.vibrate(android.os.VibrationEffect.createOneShot(60L, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /** Screens 9, 10 and 11 replace the counter while a calibration session runs and right after it ([now] is uptime). */
    private fun updateCalibration(now: Long, clockText: String) {
        val calibration = sessionId.startsWith("calibration-")
        if (calibration && running && !paused) {
            calibrationDone = null
            if (runtimePhase == "BASELINE") {
                val steps = holdSteps(preparationHoldTargetMs.takeIf { it > 0 } ?: 0L)
                val left = if (preparationHoldTargetMs > 0 && preparationHoldMs >= 0)
                    kotlin.math.ceil((preparationHoldTargetMs - preparationHoldMs).coerceAtLeast(0L) / 1000.0).toInt().coerceIn(1, steps) else null
                calibrationView.bindPrepare(clockText, left, steps, phoneCameraRecording)
            } else calibrationView.bindCount(clockText, displayedCount() ?: reps, targetReps, phoneCameraRecording)
            calibrationView.visibility = View.VISIBLE
        } else if (calibration && !running && !resting && !paused && (reps > 0 || runtimePhase == "CALIBRATION_RESULT")) {
            val data = reps to calibrationConfirmedReps
            val first = calibrationDone == null || calibrationDoneSession != sessionId
            if (first) { calibrationDoneSession = sessionId; calibrationDoneUntilMs = now + Moment.SET_DONE_MS }
            if (first || data != calibrationDone) calibrationView.bindDone(clockText, data.first, data.second, playCheck = first)
            calibrationDone = data
            calibrationView.visibility = View.VISIBLE
        } else if (calibrationDone != null && now < calibrationDoneUntilMs && !running && !resting && !paused) {
            // The session already closed; the result stays until it has been on screen for 3.5 s.
            calibrationView.clock.showPlainText(clockText)
            calibrationView.visibility = View.VISIBLE
            handler.removeCallbacks(calibrationDoneEnd)
            handler.postDelayed(calibrationDoneEnd, calibrationDoneUntilMs - now + 20)
        } else {
            calibrationDone = null
            calibrationView.visibility = View.GONE
        }
    }

    /** Entering the editor stops counting so lifting the wrist to look at the watch is not counted as a rep. */
    private fun onPageChanged(page: Int) = uiBoundary("page change") {
        val editing = page == -1 && running && !resting && !paused && cardioSettings == null
        if (editing != countingPausedForEdit) {
            if (sendWorkoutCommand(if (editing) "COUNTING_PAUSE" else "COUNTING_RESUME")) countingPausedForEdit = editing
        }
        updateUi()
    }

    /**
     * Only the open editor page may hold counting paused. The service keeps that pause across a process restart, but a
     * recreated screen starts on the main page and never saw it, so without this the set would stop counting and never
     * end on its own until the phone moved on.
     */
    private fun releaseOrphanedCountingPause(serviceCountingPaused: Boolean) {
        if (!::pager.isInitialized || pager.page == -1) return
        countingPausedForEdit = false
        if (serviceCountingPaused && running && !resting && !paused) sendWorkoutCommand("COUNTING_RESUME")
    }

    private fun sendWorkoutCommand(command: String, configure: Intent.() -> Unit = {}): Boolean {
        if (sessionId.isBlank()) return false
        return startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, command)
            .putExtra("session", sessionId).putExtra("setId", setId).putExtra("attemptId", attemptId).apply(configure))
    }

    private fun bypassStartDirection() {
        startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "START_DIRECTION_BYPASS")
            .putExtra("session", sessionId).putExtra("setId", setId).putExtra("attemptId", attemptId))
    }

    /** Rest time in ten second steps, from the bar, its ends, or the bezel. */
    private fun adjustRest(delta: Int) {
        if (holdExercise && !resting) return
        if (!resting && setClockRemaining >= 0 && !paused) {
            if (!timedSetControls()) return
            val request = dev.kyungmin.watchcoach.core.WatchWorkoutControl(java.util.UUID.randomUUID().toString(),
                dev.kyungmin.watchcoach.core.WatchWorkoutAction.SET_ADJUST, sessionId, setId, attemptId, deltaSeconds = delta)
            startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "WORKOUT_CONTROL_SUBMIT")
                .putExtra("payload", request.encode()))
            return
        }
        // A paused rest takes ten-second steps too: it changes the remaining time the rest resumes with.
        if (!resting && !restPaused || paused && !restPaused) return
        val now = System.currentTimeMillis()
        val applied = delta
        if (applied == 0) return
        sendWorkoutCommand("REST_ADJUST") { putExtra("deltaSeconds", applied) }
        updateUi()
    }

    private fun setRestDim(dim: Boolean, lead: List<View> = listOf(face.value, face.valueGhost)) {
        face.dimLead = lead
        face.restDim = dim
        restRing.alpha = if (dim) WatchWorkoutFace.REST_DIM_ALPHA else 1f
    }

    private fun wakeRestScreen() {
        restWakeUntilMs = System.currentTimeMillis() + REST_WAKE_MS
        setRestDim(false)
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        // Any touch lights the whole rest (or opposite-arm) screen and still does what it touched (pause, resume, skip work first time).
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN && (resting || otherSideShown)) wakeRestScreen()
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            longPressFired = false
            stayAwakeWhileWaiting(); updateScreenPolicy()
        }
        workoutPauseGesture.onTouchEvent(event)
        if (longPressFired) {
            // The long-press owns the rest of this touch: children see one cancel instead of a click.
            if (!longPressCancelled) {
                longPressCancelled = true
                super.dispatchTouchEvent(android.view.MotionEvent.obtain(event).apply { action = android.view.MotionEvent.ACTION_CANCEL })
            }
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    private var longPressFired = false
    private var longPressCancelled = false
    private val workoutPauseGesture by lazy {
        android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: android.view.MotionEvent) {
                val action = workoutPauseAction() ?: return
                longPressFired = true; longPressCancelled = false
                face.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                val request = dev.kyungmin.watchcoach.core.WatchWorkoutControl(java.util.UUID.randomUUID().toString(), action, sessionId, setId, attemptId)
                startServiceSafely(Intent(this@MainActivity, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "WORKOUT_CONTROL_SUBMIT")
                    .putExtra("payload", request.encode()))
            }
        })
    }

    /**
     * Long-press anywhere on the set screen: pauses a set that has not counted a rep yet, and resumes a
     * paused set (never a rest, which has its own buttons, nor the timed-set and opposite-arm screens).
     */
    private fun workoutPauseAction(): dev.kyungmin.watchcoach.core.WatchWorkoutAction? {
        if (pager.page != 0 || resting || restPaused || face.setTiming && cardioSettings == null || otherSideShown || runtimePhase == SIDE_PHASE) return null
        if (!paired && !goesOnAlone || sessionId.isBlank() || setId.isBlank() || attemptId.isBlank() ||
            !workoutControls.supportsControls() || workoutControls.pending().isNotEmpty()) return null
        return when {
            paused -> dev.kyungmin.watchcoach.core.WatchWorkoutAction.WORKOUT_RESUME
            (displayedCount() ?: if (notStarted()) reps else 0) == 0 -> dev.kyungmin.watchcoach.core.WatchWorkoutAction.WORKOUT_PAUSE
            else -> null
        }
    }

    override fun onGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        if (event.action == android.view.MotionEvent.ACTION_SCROLL && event.isFromSource(android.view.InputDevice.SOURCE_ROTARY_ENCODER)) {
            if (resting || otherSideShown) wakeRestScreen()
            // Clockwise reports a negative scroll. Keep fractional detents until they make a full step.
            rotaryRemainder += -event.getAxisValue(android.view.MotionEvent.AXIS_SCROLL)
            val steps = rotaryRemainder.toInt()
            if (steps != 0) {
                rotaryRemainder -= steps
                if (pager.page == -1 && weightUnit == WeightUnit.LB && cardioSettings?.treadmill == true) {
                    uiBoundary("bezel treadmill adjustment") { editPage.stepSelected(steps) }
                } else if ((resting || setClockRemaining >= 0) && pager.page == 0) {
                    window.decorView.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34) 18 /* ROTARY_SCROLL_TICK */ else android.view.HapticFeedbackConstants.CLOCK_TICK)
                    uiBoundary("bezel rest adjustment") { adjustRest(steps * 10) }
                }
            }
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun editValue(field: EditPageView.Field, delta: Int) {
        val settings = cardioSettings
        if (settings != null) {
            if (!running || paused || resting || !paired || !workoutControls.supportsControls()) return
            val updated = settings.adjust(field == EditPageView.Field.WEIGHT, delta, weightUnit == WeightUnit.LB)
            if (updated == settings) return
            val command = dev.kyungmin.watchcoach.core.WatchWorkoutControl(
                java.util.UUID.randomUUID().toString(), dev.kyungmin.watchcoach.core.WatchWorkoutAction.EDIT_SET,
                sessionId, setId, attemptId, which = "CURRENT", seq = System.currentTimeMillis(), cardioSettings = updated)
            if (sendWorkoutCommand("WORKOUT_CONTROL_SUBMIT") { putExtra("payload", command.encode()) }) {
                cardioSettings = updated
                updateUi()
            }
            return
        }
        if (resting) {
            val which = if (restEditSegment == 0) "PREVIOUS" else "NEXT"
            if (restEditSegment == 0 && unknownPrevious(field)) return
            if (field == EditPageView.Field.REPS) {
                val current = if (restEditSegment == 0) lastWorkingReps else targetReps
                val next = (current + delta).coerceIn(0, 9_999)
                if (restEditSegment == 0) { lastWorkingReps = next; tally.editLast(reps = next) } else targetReps = next
                sendWorkoutCommand("EDIT_SET") { putExtra("which", which); putExtra("reps", next); putExtra("weightKg", Double.NaN) }
            } else {
                val current = (if (restEditSegment == 0) lastWorkingWeight else weightKg) ?: 0.0
                val next = stepWatchWeight(current, delta, if (restEditSegment == 0) previousWeightUnit else weightUnit)
                if (restEditSegment == 0) { lastWorkingWeight = next; tally.editLast(weightKg = next) } else weightKg = next
                sendWorkoutCommand("EDIT_SET") { putExtra("which", which); putExtra("reps", -1); putExtra("weightKg", next) }
            }
        } else if (field == EditPageView.Field.REPS) {
            val next = ((manualCount() ?: if (notStarted()) 0 else reps) + delta).coerceIn(0, 9_999)
            WristCount(this).set(sessionId, setId, attemptId, next, if (notStarted()) 0 else reps)
        } else {
            val next = stepWatchWeight(weightKg ?: 0.0, delta, weightUnit)
            weightKg = next
            sendWorkoutCommand("EDIT_SET") { putExtra("which", "CURRENT"); putExtra("reps", -1); putExtra("weightKg", next) }
        }
        updateUi()
    }

    private fun unknownPrevious(field: EditPageView.Field) =
        if (field == EditPageView.Field.REPS) lastWorkingReps < 0 else !lastWorkingWeightKnown

    /** Tapping a value opens the watch's own number keypad for anyone the plus and minus steps do not suit. */
    private fun keypadFor(field: EditPageView.Field) {
        if (field == EditPageView.Field.REPS && !resting) { showManualCount(editOnly = true); return }
        val reps = field == EditPageView.Field.REPS
        val previous = resting && restEditSegment == 0
        if (previous && unknownPrevious(field)) return
        val unit = if (previous) previousWeightUnit else weightUnit
        val storedKg = if (previous) lastWorkingWeight else weightKg
        val shownSessionId = sessionId
        val shownSetId = setId
        val shownAttemptId = attemptId
        val shownResting = resting
        val initial = when {
            reps && resting -> (if (restEditSegment == 0) lastWorkingReps else targetReps).toString()
            reps -> (manualCount() ?: if (notStarted()) 0 else this.reps).toString()
            else -> storedKg?.let { watchWeightInputText(it, unit) }.orEmpty()
        }
        val input = EditText(this).apply {
            inputType = if (reps) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            val limit = if (reps) 5 else maxOf(if (unit == WeightUnit.LB) 6 else 5, initial.length)
            filters = arrayOf(InputFilter.LengthFilter(limit)); setText(initial); setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(if (reps) getString(R.string.watch_reps) else getString(R.string.watch_weight_with_unit, unit.label))
            .setView(input).setNegativeButton(getString(R.string.watch_cancel), null)
            .setPositiveButton(getString(R.string.watch_apply)) { _, _ ->
                if (sessionId != shownSessionId || setId != shownSetId || attemptId != shownAttemptId ||
                    resting != shownResting || (resting && restEditSegment == 0) != previous) return@setPositiveButton
                val text = input.text.toString()
                if (reps) {
                    val value = text.toDoubleOrNull() ?: return@setPositiveButton
                    editValue(field, value.toInt() - (initial.toIntOrNull() ?: 0))
                } else {
                    val value = watchWeightToSave(text, initial, storedKg, unit) ?: return@setPositiveButton
                    if (text == initial) return@setPositiveButton
                    val which = if (previous) "PREVIOUS" else if (resting) "NEXT" else "CURRENT"
                    if (previous) { lastWorkingWeight = value; tally.editLast(weightKg = value) } else weightKg = value
                    sendWorkoutCommand("EDIT_SET") { putExtra("which", which); putExtra("reps", -1); putExtra("weightKg", value) }
                    updateUi()
                }
            }.show().fitSmallScreen()
    }

    /** On a small face or with large type the buttons would stack and push "cancel" and the number off the screen. */
    private fun AlertDialog.fitSmallScreen() {
        val configuration = this@MainActivity.resources.configuration
        if (configuration.screenWidthDp / configuration.fontScale >= 216f) return
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE).mapNotNull { getButton(it) }.forEach {
            it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f)
            it.minWidth = 0; it.minimumWidth = 0
            it.setPadding(dp(3), 0, dp(3), 0)
        }
        findViewById<android.widget.TextView>(context.resources.getIdentifier("alertTitle", "id", "android"))
            ?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 16f)
    }

    private fun editWeightText(weightKg: Double, unit: WeightUnit): String {
        val text = if (unit == WeightUnit.LB) unit.text(weightKg)
        else if (weightKg % 1.0 == 0.0) weightKg.toInt().toString() else "%.1f".format(weightKg)
        return if (watchDecimalComma) text.replace('.', ',') else text
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    /** When the rest ends; a paused rest never gets closer, so its end keeps the same distance from now. */
    private fun restEnd(now: Long) = if (restPaused) now + pausedRestRemainingMs else restEndAtMs

    private fun requestPermissionsIfNeeded() {
        val permissions = listOf(Manifest.permission.BODY_SENSORS, Manifest.permission.ACTIVITY_RECOGNITION) +
            if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        val missing = permissions
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 42)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // The first workout is often already running behind the prompt.
        if (PackageManager.PERMISSION_GRANTED in grantResults)
            startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "PERMISSIONS"))
    }

    /** The waiting screen stays lit for a while after opening or touching it, then follows the watch's own timeout. */
    private var idleAwakeUntilMs = 0L
    private val idleAwakeEnd = Runnable { updateScreenPolicy() }

    private fun stayAwakeWhileWaiting() {
        idleAwakeUntilMs = SystemClock.elapsedRealtime() + IDLE_AWAKE_MS
        handler.removeCallbacks(idleAwakeEnd)
        handler.postDelayed(idleAwakeEnd, IDLE_AWAKE_MS)
    }

    private fun updateScreenPolicy() {
        // The whole routine stays awake (set, rest, pause): those screens are already dimmed to the key number, so the
        // watch's own sleep adds nothing but a screen to wake (Kyungmin, 2026-12-04). Home and finished time out later.
        val keepOn = resting || restPaused || running || sessionId.isNotBlank() && setId.isNotBlank() ||
            SystemClock.elapsedRealtime() < idleAwakeUntilMs
        if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Dim only while a set is actively being measured; rest, pause and idle use the normal brightness.
        val dim = running && !resting && !paused
        if (dim != screenDimmed) {
            screenDimmed = dim
            window.attributes = window.attributes.also {
                it.screenBrightness = if (dim) WORKING_BRIGHTNESS else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }

    // A normal redraw must not hide a failed command; only a fresh runtime snapshot clears the notice.
    private fun showUiFailure(operation: String, error: Throwable) {
        Log.e("WatchMainActivity", "$operation failed; waiting for runtime state", error)
        if (::failureNotice.isInitialized) failureNotice.visibility = View.VISIBLE
    }

    private inline fun uiBoundary(operation: String, action: () -> Unit): Boolean = try {
        action()
        true
    } catch (error: Exception) {
        showUiFailure(operation, error)
        false
    }

    private fun startServiceSafely(request: Intent): Boolean = uiBoundary("start ${request.component?.shortClassName} ${request.getStringExtra(WearWorkoutService.EXTRA_COMMAND)}") {
        checkNotNull(startService(request)) { "Service was not found" }
    }

    private fun updateUi(): Boolean {
        if (!uiVisible) return true
        return uiBoundary("render") {
            renderUi()
            scheduleClockUi()
        }
    }

    private val clockFormatter = java.time.format.DateTimeFormatter.ofPattern("HH:mm")

    private fun android.widget.TextView.showPlainText(value: String) {
        if (!android.text.TextUtils.equals(text, value)) text = value
    }

    private fun renderUi() {
        if (!::face.isInitialized) return
        updateScreenPolicy()
        val preparing = !resting && !paused && !sessionId.startsWith("calibration-") && runtimePhase in PreparationFlashGuard.PHASES
        val holdMs = preparationFlash.holdMs(preparing, resting || running && !preparing, android.os.SystemClock.uptimeMillis())
        handler.removeCallbacks(preparationFlashEnd)
        if (holdMs > 0L) { handler.postDelayed(preparationFlashEnd, holdMs); return }
        val now = System.currentTimeMillis()
        val clockText = java.time.LocalTime.now().format(clockFormatter)
        face.clock.showPlainText(clockText)
        val active = running || resting || paused || sessionId.isNotBlank() && setId.isNotBlank()
        val complete = !active && homeStore.showsCompletion()
        if (complete && displayedCompletionSession != homeStore.completion()?.sessionId) {
            displayedCompletionSession = homeStore.completion()?.sessionId.orEmpty()
            resultGeneration += 1; phoneResultPending = false; phoneResultStatus = ""
        }
        val count = displayedCount()
        val measuring = active && !resting
        if (resting && !wasResting) restEditSegment = 1
        wasResting = resting
        val leavingSetClock = face.setTiming && resting && !otherSideShown // the other side already has the rest's layout
        if (leavingSetClock) face.prepareSetRestMorph()
        else if (!resting) face.clearSetRestMorph()
        val setTiming = active && !resting && (running || paused || runtimePhase == "OTHER_SIDE_WORKING") &&
            (setClockRemaining >= 0 || holdExercise && holdElapsedMs >= 0)
        face.setTiming = setTiming
        // An old AWAITING snapshot looks the same: the phone moves it on by the one-arm setting, nothing is asked.
        val otherSideWorking = active && !resting && !paused && runtimePhase in setOf(SIDE_PHASE, "OTHER_SIDE_WORKING")
        // A pause hides the phase, so the saved stage says it was the other side that got paused.
        val pausedSide = active && !resting && paused && unilateralStage in setOf(SIDE_PHASE, "OTHER_SIDE_WORKING")
        val otherStage = otherSideWorking || pausedSide
        val manualSet = active && !resting && !setTiming && !otherStage && (manualRequired || sensorLost) &&
            setId.isNotBlank() && attemptId.isNotBlank() && !sessionId.startsWith("calibration-") &&
            runtimePhase != "READY" && runtimePhase != "CAPTURE_RECOVERY_REQUIRED" && !(running && runtimePhase in GET_READY_PHASES)
        // The other side looks like the rest: the watch is not measuring then.
        val board = when {
            resting || otherStage -> WatchBoard.REST
            setTiming -> WatchBoard.TIMED
            manualSet -> WatchBoard.MANUAL
            else -> WatchBoard.NONE
        }
        face.board = board
        face.keepSubtitle = false
        // A paused other side turns white like a paused rest does.
        face.boardColor = if (pausedSide) WatchWorkoutFace.WHITE else if (board == WatchBoard.REST && !otherStage) WatchWorkoutFace.YELLOW else WatchWorkoutFace.SAGE
        face.primary(if (board != WatchBoard.NONE) 2 else if (active) 0 else 1)
        if (running && !resting) workedExerciseId = exerciseId
        face.homeLayout(!active && !complete)
        face.value.maxLines = if (complete) 2 else 1
        face.showDivider = measuring && board == WatchBoard.NONE
        face.invalidate()
        listOf(face.target, face.heartRate, face.bpm).forEach { it.visibility = if (measuring) View.VISIBLE else View.GONE }
        face.title.visibility = if (board == WatchBoard.REST) View.GONE else View.VISIBLE
        face.down.visibility = View.GONE
        // The finished workout has its own screen with its own button (screen 12).
        face.action.visibility = View.GONE
        resultView.visibility = if (complete) View.VISIBLE else View.GONE
        if (complete) resultView.bind(clockText, homeStore.completion()?.summary, phoneResultStatus, phoneResultColor, phoneResultPending)
        updateCalibration(android.os.SystemClock.uptimeMillis(), clockText)
        setDone.clock.showPlainText(clockText)
        coverPages()
        face.hint.text = ""; face.hint.setTextColor(WatchWorkoutFace.MUTED); face.noticeAction = null
        face.size(face.value, if (active) 88f else 24f)
        face.value.setTextColor(WatchWorkoutFace.SAGE)
        listOf(face.stepDown, face.stepUp, face.restPause, face.restSkip, face.goal).forEach { it.visibility = View.GONE }
        face.value.visibility = View.VISIBLE
        face.hint.visibility = View.VISIBLE; face.subtitle.visibility = View.VISIBLE
        listOf(face.restPause, face.restSkip).forEach { it.caption = null; it.shown = null; it.completionStyle = false; it.isEnabled = true; it.alpha = 1f }
        /** −10/+10 (rest and countdown) or −/+ (manual reps). */
        fun showSteps(seconds: Boolean, enabled: Boolean) = listOf(face.stepDown to "−", face.stepUp to "+").forEach { (button, sign) ->
            button.textUnits = if (seconds) 34f else 48f
            button.caption = if (seconds) "${sign}10" else sign
            button.contentDescription = when {
                !seconds -> getString(R.string.watch_edit_reps_prefix, sign)
                resting -> "${getString(R.string.watch_jog_rest_10s_desc)} ${sign}10"
                else -> "${sign}10"
            }
            button.visibility = View.VISIBLE; button.isEnabled = enabled; button.alpha = if (enabled) 1f else .4f
        }
        /** This set's (on a rest: the next set's) weight and reps or hold time; no weight for body weight. */
        fun setValues() = cardioSettings?.let { settings ->
            val (first, second) = labels(settings, weightUnit == WeightUnit.LB)
            listOfNotNull(first.ifEmpty { null }, second).joinToString(" · ")
        } ?: (weightKg?.takeIf { it > 0 }?.let { "${watchWeightText(it, weightUnit)}${weightUnit.label} × " } ?: "") +
            if (holdExercise) dev.kyungmin.watchcoach.core.HoldExercise.time(holdTargetSeconds)
            else countText(R.plurals.count_reps, targetReps)
        // The rest buttons need the phone to apply them, also while the rest is paused.
        val restControls = resting && workoutControls.supportsControls() && setId.isNotBlank() && attemptId.isNotBlank()
        if (!resting) { restMorphTarget = 0f; restMorphAnimator?.cancel(); restRing.fade = 0f; setRestDim(false) }
        if (active) {
            face.title.showPlainText(exerciseName.ifBlank { getString(R.string.watch_idle) })
            if (paused) face.setSubtitle(getString(R.string.watch_paused), WatchWorkoutFace.MUTED)
            else face.setStatusLine(
                getString(R.string.watch_set_number, setIndex + 1),
                weightKg?.let { "${watchWeightText(it, weightUnit)}${weightUnit.label}" },
                getString(if (manualRequired || sensorLost) R.string.watch_manual_entry else R.string.watch_auto_count),
                dot = if (sensorLost) WatchWorkoutFace.RED else if (!manualRequired && running) WatchWorkoutFace.SAGE else null,
            )
            face.target.showPlainText(countText(R.plurals.watch_target_reps_slash, targetReps))
            face.value.text = count?.toString() ?: "—"
            face.value.setTextColor(if (count != null && count > targetReps) WatchWorkoutFace.ORANGE else WatchWorkoutFace.SAGE)
            // The face needs a new rate only every 10 s during a set (5 s otherwise); a set also dims everything but the count.
            val workingSet = running && !resting && !paused
            shownHeart = heartGate.offer(System.currentTimeMillis(), heartRate, workingSet)
            face.heart.show(if (resting) 0 else shownHeart, animate = !workingSet)
            face.heartRate.text = shownHeart.takeIf { it > 0 }?.toString() ?: "—"
            val dimAlpha = if (workingSet) .4f else 1f
            listOf(face.clock, face.title, face.target, face.heartRate, face.bpm, face.hint, face.down).forEach { it.alpha = dimAlpha }
            // Past the target the line under the name says so in the over-target colour (the design's screen 2).
            if (running && !paused && count != null && count > targetReps) face.setSubtitle(getString(R.string.watch_over_target), WatchWorkoutFace.ORANGE, medium = true)
            if (manualSet) face.value.text = manualCount()?.toString() ?: "—"
            if (sensorLost || manualRequired && count == null) face.hint.text = getString(R.string.watch_swipe_up_reps)
            if (sensorLost) face.hint.alpha = 1f
            if (running && !sensorLost && runtimePhase in GET_READY_PHASES) {
                face.value.text = getString(R.string.watch_ready); face.size(face.value, 40f)
                face.value.setTextColor(WatchWorkoutFace.SAGE)
                face.hint.text = getString(if (runtimePhase == "START_DIRECTION_WAITING") R.string.watch_check_wrist_tap_start else R.string.watch_hold_wrist_still)
                face.hint.alpha = 1f // an instruction to act on now, unlike the dimmed set details
            } else if (paused && board == WatchBoard.NONE && (count ?: 0) == 0) {
                // Paused before the first rep (usually during get-ready): still "ready", not "0 / 10".
                face.value.text = getString(R.string.watch_ready); face.size(face.value, 40f)
                face.value.setTextColor(WatchWorkoutFace.SAGE)
            } else if (!resting && runtimePhase == "READY") {
                // Between rest completion and the next SET the previous set's count is still in memory.
                // Never paint it as the next set's live count.
                face.value.text = getString(R.string.watch_ready); face.size(face.value, 40f)
                face.value.setTextColor(WatchWorkoutFace.SAGE)
                face.hint.text = getString(R.string.watch_prepare_next_set)
            }
            if (resting) {
                val left = RestCountdownCalculator.calculate(now, restEnd(now), restSeconds).remainingSeconds
                face.value.text = String.format("%d:%02d", left / 60, left % 60)
                face.target.visibility = View.GONE
                showSteps(seconds = true, enabled = true)
                listOf(face.restPause, face.restSkip).forEach {
                    it.visibility = View.VISIBLE; it.isEnabled = restControls; it.alpha = if (restControls) 1f else .4f
                }
                morphRest(restPaused)
                face.applyRestMorph()
                // Full light again for the last seconds so 3·2·1 and the next set are readable at a glance.
                setRestDim(!restPaused && pager.page == 0 && left > REST_BRIGHT_LAST_SECONDS && now >= restWakeUntilMs)
            }
            val legs = dev.kyungmin.watchcoach.core.UnilateralExercises.isLegExercise(exerciseId)
            val otherSide = getString(if (legs) R.string.watch_other_leg else R.string.watch_other_hand)
            if (otherStage) {
                face.target.visibility = View.GONE
                face.heart.show(0); face.heartRate.visibility = View.GONE; face.bpm.visibility = View.GONE
                // Without a timer the side's name stands where the time would; the watch never makes one up.
                face.value.text = otherSide
            }
            if (otherSideWorking) {
                face.setSubtitle("", WatchWorkoutFace.MUTED)
                face.hint.text = getString(R.string.watch_enter_reps_on_phone)
                face.restSkip.caption = getString(R.string.watch_skip_other_side, otherSide)
                face.restSkip.shown = getString(R.string.watch_skip)
                face.restSkip.visibility = View.VISIBLE
                face.restSkip.isEnabled = workoutControls.supportsControls() && setId.isNotBlank() && attemptId.isNotBlank()
                face.restSkip.alpha = if (face.restSkip.isEnabled) 1f else .4f
                // No inactivity completion: an unobserved side must be explicitly recorded or skipped.
            }
            if (setTiming) {
                val left = if (holdExercise) holdTime(now) / 1000 else (clockLeft(now) + 999) / 1000
                face.value.text = "%d:%02d".format(left / 60, left % 60)
                face.goal.text = setValues(); face.goal.visibility = View.VISIBLE
                face.goal.setTextColor(if (pausedSide) WatchWorkoutFace.WHITE else if (otherStage) WatchWorkoutFace.YELLOW else WatchWorkoutFace.WHITE)
                face.target.visibility = View.GONE
                if (otherStage) face.setSubtitle(otherSide, WatchWorkoutFace.MUTED, medium = true)
                else face.setSubtitle(getString(R.string.watch_set_number, setIndex + 1), WatchWorkoutFace.MUTED, medium = true)
                val controls = timedSetControls()
                // A stopwatch has nothing to take ten seconds from.
                if (!holdExercise) showSteps(seconds = true, enabled = controls)
                face.restPause.completionStyle = true
                face.restPause.caption = getString(R.string.watch_done)
                face.restPause.visibility = View.VISIBLE; face.restPause.isEnabled = controls; face.restPause.alpha = if (controls) 1f else .4f
                if (runtimePhase == "OTHER_SIDE_WORKING") {
                    face.restSkip.caption = getString(R.string.watch_skip); face.restSkip.visibility = View.VISIBLE
                    face.restSkip.isEnabled = controls; face.restSkip.alpha = if (controls) 1f else .4f
                }
                face.hint.text = ""
                if (cardioSettings != null) {
                    face.target.showPlainText(cardioRecord?.let(::measured).orEmpty())
                    face.target.visibility = View.VISIBLE
                } else {
                    face.heart.show(0); face.heartRate.visibility = View.GONE; face.bpm.visibility = View.GONE
                }
            }
            if (manualSet) {
                val pending = manualStatus in setOf("PENDING", "STALE", "NO_SESSION", "REJECTED")
                showSteps(seconds = false, enabled = !pending && !paused)
                face.restPause.completionStyle = true
                face.restPause.caption = when (manualStatus) {
                    "PENDING" -> getString(R.string.watch_sending_to_phone)
                    "CONFLICT" -> getString(R.string.watch_check_reps)
                    "STALE", "NO_SESSION", "REJECTED" -> getString(R.string.watch_check_set_on_phone)
                    "APPLIED", "DUPLICATE" -> getString(R.string.watch_edit_record)
                    else -> getString(R.string.watch_done)
                }
                face.restPause.visibility = View.VISIBLE; face.restPause.isEnabled = !pending && !paused
                face.restPause.alpha = if (face.restPause.isEnabled) 1f else .4f
                // The buttons under the number replace "swipe up to enter reps".
                face.hint.text = ""
                if (!paused && (count == null || count <= targetReps)) face.setStatusLine(
                    getString(R.string.watch_set_number, setIndex + 1),
                    weightKg?.takeIf { it > 0 }?.let { "${watchWeightText(it, weightUnit)}${weightUnit.label}" },
                    getString(if (dev.kyungmin.watchcoach.core.UnilateralExercises.initial(exerciseId) != null) R.string.watch_side_first
                        else R.string.watch_manual_entry),
                    dot = if (sensorLost) WatchWorkoutFace.RED else null,
                )
            }
            if (paused && !restPaused) face.hint.text = getString(if (workoutPauseAction() != null) R.string.watch_long_press_resume else R.string.watch_resume_on_phone)
            // Opposite arm: only its set line stays at 60 %, the rest at 20 %, like the rest screen; a touch lights it all.
            otherSideShown = otherStage && !paused
            if (otherSideShown) setRestDim(pager.page == 0 && now >= restWakeUntilMs)
            else if (!resting) setRestDim(false)
            if (board == WatchBoard.NONE) face.layoutCount()
        } else if (complete) {
            face.title.showPlainText(getString(R.string.watch_workout_complete)); face.setSubtitle(getString(R.string.watch_well_done), WatchWorkoutFace.MUTED)
            face.value.text = if (phoneResultStatus.isBlank()) getString(R.string.watch_check_records) else phoneResultStatus
            face.size(face.value, 14f); face.value.setTextColor(WatchWorkoutFace.WHITE)
            face.heart.show(0)
        } else {
            face.title.showPlainText(getString(R.string.watch_this_week)); face.setSubtitle("", WatchWorkoutFace.MUTED)
            face.value.setTextColor(WatchWorkoutFace.BONE)
            face.value.text = homeStore.weekCount()?.let { countText(R.plurals.home_week_count, it) } ?: "—"
            face.size(face.value, 40f)
            val recent = homeStore.overview()?.optJSONObject("recent")
            face.hint.text = recent?.let {
                val date = java.time.Instant.ofEpochMilli(it.getLong("endedAtMs")).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                val locale = resources.configuration.locales[0]
                val dateStr = when (locale.language) {
                    "ko" -> "${date.monthValue}월 ${date.dayOfMonth}일"
                    "ja", "zh" -> "${date.monthValue}月${date.dayOfMonth}日"
                    else -> {
                        val pattern = if (locale.language == "en") "MMM d"
                        else android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd")
                        date.format(java.time.format.DateTimeFormatter.ofPattern(pattern, locale))
                    }
                }
                // The phone sends the quick workout and an untitled one under their Korean stored names.
                val routineName = when (val stored = it.getString("routineName")) {
                    "자유운동" -> getString(R.string.watch_free_workout)
                    "운동" -> getString(R.string.watch_workout_fallback)
                    "어깨전문" -> getString(R.string.watch_routine_shoulders)
                    "등·이두" -> getString(R.string.watch_routine_back_biceps)
                    "가슴·삼두" -> getString(R.string.watch_routine_chest_triceps)
                    "팔·하체" -> getString(R.string.watch_routine_arms_legs)
                    else -> stored
                }
                getString(R.string.watch_recent_workout, routineName, dateStr)
            } ?: getString(R.string.watch_no_recent)
            // A missing overview is unknown, not an empty workout history.
            if (homeStore.overview() == null) face.hint.text = getString(R.string.watch_check_on_phone)
            face.heart.show(0)
        }
        // One status line under the numbers, most urgent first; every message here used to be its own control.
        val phaseMessage = when (runtimePhase) {
            "CAPTURE_RECOVERY_REQUIRED" -> getString(R.string.watch_capture_recovery)
            "MANUAL_PENDING" -> getString(R.string.watch_sending_to_phone)
            "MANUAL_CONFLICT" -> getString(R.string.watch_check_phone_watch_reps)
            else -> ""
        }
        face.disconnectedMark = active && !paired
        if (active && !resting && phaseMessage.isNotEmpty()) { face.hint.text = phaseMessage; face.hint.alpha = 1f; face.hint.setTextColor(WatchWorkoutFace.ORANGE) }
        else if (active && !paired) { face.hint.text = getString(R.string.watch_disconnected_saved); face.hint.alpha = 1f; face.hint.setTextColor(WatchWorkoutFace.ORANGE) }
        else if (updateWaiting()) { face.hint.text = getString(R.string.watch_continue_update); face.hint.setTextColor(WatchWorkoutFace.SAGE); face.noticeAction = { otaCoordinator.confirmInstall(this) } }
        if ((board == WatchBoard.TIMED || board == WatchBoard.MANUAL) && active) {
            face.title.visibility = View.VISIBLE
            if (board == WatchBoard.TIMED) {
                face.setSubtitle(listOfNotNull(getString(R.string.watch_set_number, setIndex + 1), setValues().ifEmpty { null }).joinToString(" · "),
                    WatchWorkoutFace.BOARD_WHITE, dot = WatchWorkoutFace.SAGE, medium = true)
                face.goal.text = if (paused) getString(R.string.watch_paused) else ""
                face.goal.visibility = View.VISIBLE
            }
            listOf(face.restPause, face.restSkip).forEach { it.tint = WatchWorkoutFace.SAGE }
        }
        if (board == WatchBoard.REST && active) {
            val side = dev.kyungmin.watchcoach.core.UnilateralExercises.isLegExercise(exerciseId)
            val otherName = getString(if (side) R.string.watch_other_leg else R.string.watch_other_hand)
            val oneArm = dev.kyungmin.watchcoach.core.UnilateralExercises.initial(exerciseId) != null
            face.title.visibility = View.VISIBLE
            face.setSubtitle(listOfNotNull(getString(R.string.watch_set_number, setIndex + 1), setValues().ifEmpty { null }).joinToString(" · "),
                WatchWorkoutFace.BOARD_WHITE, dot = if (pausedSide) WatchWorkoutFace.BOARD_WHITE else face.boardColor, medium = true)
            face.goal.text = when {
                pausedSide -> "$otherName · ${getString(R.string.watch_paused)}"
                otherStage -> if (face.value.text.toString() == otherName) "" else otherName
                restPaused -> getString(R.string.watch_rest_paused)
                oneArm && workedExerciseId == exerciseId -> "${getString(R.string.watch_rest)} · ${getString(R.string.watch_side_first)}"
                else -> getString(R.string.watch_rest)
            }
            face.goal.visibility = View.VISIBLE
            listOf(face.restPause, face.restSkip).forEach { it.tint = if (otherStage) WatchWorkoutFace.SAGE else WatchWorkoutFace.YELLOW }
        }
        if (board != WatchBoard.NONE) face.layoutBoard() // after the notices: they take a board line
        else if (active) face.layoutMetrics() // after the notices: the heart row makes room for them
        face.requestLayout() // a shrinking line keeps the size of its previous text until it is measured again
        face.hint.isClickable = face.noticeAction != null || runtimePhase == "START_DIRECTION_WAITING"
        shadowText.visibility = if (running && shadowCommandId.isNotBlank()) View.VISIBLE else View.GONE
        shadowText.text = countText(R.plurals.watch_calib_compare, shadowCount); recordShadowFrameCommit()

        // Pages: the editor above and the heart-rate page below, while measuring and during a rest that is not paused.
        val editable = active && (!holdExercise || cardioSettings?.adjustable == true && running && paired) && !paused && !sessionId.startsWith("calibration-") && setId.isNotBlank() && attemptId.isNotBlank() && runtimePhase != "CAPTURE_RECOVERY_REQUIRED"
        pager.topEnabled = editable
        pager.bottomEnabled = active && !paused && !sessionId.startsWith("calibration-")
        face.chevronUp.visibility = if (pager.topEnabled) View.VISIBLE else View.GONE
        // During a rest the arrow stays in the layout and the pause morph fades it out, so it can fade rather than vanish.
        face.chevronDown.visibility = if (pager.bottomEnabled || resting) View.VISIBLE else View.GONE
        if (pager.page == -1 && !pager.topEnabled || pager.page == 1 && !pager.bottomEnabled) pager.show(0)
        if (active) {
            val pending = manualStatus in setOf("PENDING", "STALE", "NO_SESSION", "REJECTED")
            val settings = cardioSettings
            if (settings != null && !resting) {
                editPage.applyMode(EditPageView.Mode.MEASURE)
                val miles = weightUnit == WeightUnit.LB
                val (first, second) = labels(settings, miles)
                editPage.bindCardio(exerciseName, setIndex + 1, first, second, cardioPrimary(settings, miles), cardioSecondary(settings),
                    getString(R.string.watch_done), timedSetControls())
            } else if (resting) {
                editPage.applyMode(EditPageView.Mode.REST)
                val previous = restEditSegment == 0
                val repsShown = if (previous) lastWorkingReps else targetReps
                val weightShown = if (previous) lastWorkingWeight else weightKg
                val unit = if (previous) previousWeightUnit else weightUnit
                val left = RestCountdownCalculator.calculate(now, restEnd(now), restSeconds).remainingSeconds
                editPage.bindRest(
                    getString(R.string.watch_rest_time, "${left / 60}:${"%02d".format(left % 60)}"),
                    clockText,
                    if (lastFinishedSetNumber > 0) getString(R.string.watch_just_finished_set, lastFinishedSetNumber)
                    else getString(R.string.watch_just_finished_set_generic),
                    getString(R.string.watch_next_set, setIndex + 1),
                    restEditSegment,
                    if (previous && lastWorkingReps < 0) "—" else repsShown.toString(),
                    weightShown?.let { editWeightText(it, unit) } ?: "—",
                    unit.label,
                )
            } else {
                editPage.applyMode(EditPageView.Mode.MEASURE)
                val finishText = when (manualStatus) {
                    "PENDING" -> getString(R.string.watch_sending_to_phone)
                    "CONFLICT" -> getString(R.string.watch_check_reps)
                    "STALE", "NO_SESSION", "REJECTED" -> getString(R.string.watch_check_set_on_phone)
                    "APPLIED", "DUPLICATE" -> getString(R.string.watch_edit_record)
                    else -> manualCount()?.let { countText(R.plurals.watch_finish_set_with_reps, it) } ?: getString(R.string.watch_enter_reps)
                }
                editPage.bindMeasure(exerciseName, setIndex + 1, manualCount()?.toString() ?: if (notStarted()) "—" else reps.toString(),
                    weightKg?.let { editWeightText(it, weightUnit) } ?: "—", finishText, !pending && !paused, weightUnit.label,
                    countingPaused = (countingPausedForEdit || serviceCountingPaused) && running && !manualRequired && !sensorLost)
            }
            val started = sessionStartedAt()
            val elapsed = ((now - started) / 1_000L).coerceAtLeast(0L)
            auxPage.bind(shownHeart, if (elapsed >= 3600) "%d:%02d:%02d".format(elapsed / 3600, elapsed % 3600 / 60, elapsed % 60) else "%d:%02d".format(elapsed / 60, elapsed % 60), setIndex, clockText)
        }
        if (!active) face.heart.show(0)
        restRing.timerColor = if (setTiming || otherStage) WatchWorkoutFace.SAGE else WatchWorkoutFace.YELLOW
        if (setTiming && holdExercise) {
            restRing.setTimedProgress((holdTime(now) / 1_000L).toFloat() / holdTargetSeconds.coerceAtLeast(1))
            restRing.visibility = View.VISIBLE
        } else if (setTiming) {
            restRing.setCountdown(clockLeft(now), setClockTotal)
            restRing.visibility = View.VISIBLE
        } else if (otherStage) {
            restRing.setTimedProgress(1f) // the other side has no timer: the whole ring, in rest yellow
            restRing.visibility = View.VISIBLE
        } else if (resting && restEnd(now) > now) {
            restRing.setCountdown(restEnd(now) - now, maxOf(restTotalMs, restSeconds.coerceAtLeast(1) * 1_000L))
            restRing.visibility = View.VISIBLE
        } else if (active && !resting && !paused && sensorLost) {
            restRing.setSensorError()
            restRing.visibility = View.VISIBLE
        } else if (active && !resting && !paused && running && runtimePhase in GET_READY_PHASES) {
            val fraction = if (preparationHoldTargetMs > 0L && preparationHoldMs > 0L)
                (preparationHoldMs.toFloat() / preparationHoldTargetMs).coerceIn(0f, 1f) else 0f
            restRing.setPreparationProgress(fraction)
            restRing.visibility = View.VISIBLE
        } else if (active && !resting && !paused && (count != null || notStarted()) && targetReps > 0) {
            // Until the set is being counted the count in memory is the previous set's: the rim stays empty.
            if (runtimePhase == "READY") restRing.clearProgress()
            else restRing.setProgress(requireNotNull(count).toFloat() / targetReps)
            restRing.visibility = View.VISIBLE
        } else {
            restRing.clearProgress()
            restRing.visibility = View.GONE
        }
        rollCountIfChanged(measuring && !setTiming)
        val presentation = if (active) "active" else if (complete) "complete" else "home"
        if (lastPresentation != presentation) {
            lastPresentation = presentation
            pager.show(0)
        }
    }

    private fun updateWaiting() = otaCoordinator.store.local()?.phase == dev.kyungmin.watchcoach.updates.OtaPhase.USER_ACTION_REQUIRED

    /** When this session was first seen on the watch, kept across restarts so the workout clock does not reset. */
    private fun sessionStartedAt(): Long {
        val prefs = getSharedPreferences("session-clock", MODE_PRIVATE)
        val key = "start:$sessionId"
        val saved = prefs.getLong(key, 0L)
        if (saved > 0L) return saved
        val now = System.currentTimeMillis()
        prefs.edit().clear().putLong(key, now).apply()
        return now
    }

    private var lastPresentation = ""
    private var lastCountShown = ""

    /** The old number slides up and out while the new one rises in from below, quickly and without any bounce. */
    private fun rollCountIfChanged(measuring: Boolean) {
        val shown = face.value.text.toString()
        if (!measuring || shown.firstOrNull()?.isDigit() != true) { lastCountShown = ""; return }
        val old = lastCountShown
        lastCountShown = shown
        if (old.isEmpty() || old == shown || old.firstOrNull()?.isDigit() != true) return
        val travel = dp(60).toFloat()
        val interpolator = android.view.animation.PathInterpolator(.4f, 0f, .2f, 1f)
        face.valueGhost.apply {
            text = old; setTextColor(face.value.currentTextColor); setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, face.value.textSize)
            animate().cancel(); translationY = 0f; alpha = 1f
            animate().translationY(-travel).alpha(0f).setDuration(180).setInterpolator(interpolator).start()
        }
        face.value.apply {
            animate().cancel(); translationY = travel; alpha = 0f
            animate().translationY(0f).alpha(1f).setDuration(180).setInterpolator(interpolator).start()
        }
    }
    private fun draftKey() = "$sessionId:$setId:$attemptId"
    /** The rest is over but the phone has not started the next set: what was counted belongs to the set before. */
    private fun notStarted() = !resting && !paused && !running && runtimePhase == "READY" && manualStatus.isBlank()
    private fun displayedCount(): Int? = WristCount(this).get(sessionId, setId, attemptId, if (notStarted()) 0 else reps) ?: getSharedPreferences("manual-count-drafts", MODE_PRIVATE).getString(draftKey(), null)?.toIntOrNull()
        ?: if (notStarted() || (manualRequired || sensorLost && reps == 0) && manualStatus.isBlank()) null else reps

    /** What a set typed by hand starts from: the target, so that usually only "완료" or a few − / + taps are left. */
    private fun manualCount(): Int? = displayedCount()
        ?: targetReps.takeIf { (manualRequired || sensorLost) && !notStarted() && it > 0 }

    private fun timedSetControls() = (paired || goesOnAlone) && !paused && !resting && sessionId.isNotBlank() &&
        setId.isNotBlank() && attemptId.isNotBlank() && workoutControls.supportsControls() &&
        !workoutControls.pendingBlocksCompletion() && manualStatus !in setOf("PENDING", "CONFLICT", "STALE", "NO_SESSION", "REJECTED")

    private fun completeTimedSet() {
        if (!face.setTiming || !timedSetControls()) return
        val action = if (runtimePhase == "OTHER_SIDE_WORKING") dev.kyungmin.watchcoach.core.WatchWorkoutAction.COMPLETE_OTHER_SIDE
            else dev.kyungmin.watchcoach.core.WatchWorkoutAction.COMPLETE_MANUAL_SET
        val request = dev.kyungmin.watchcoach.core.WatchWorkoutControl(java.util.UUID.randomUUID().toString(), action, sessionId, setId, attemptId)
        startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "WORKOUT_CONTROL_SUBMIT")
            .putExtra("payload", request.encode()))
    }

    private fun finishCurrentSet() {
        if (paused || resting || setId.isBlank() || attemptId.isBlank() || manualStatus in setOf("PENDING", "STALE", "NO_SESSION", "REJECTED")) return
        if (manualStatus == "CONFLICT" || manualCount() == null) { showManualCount(); return }
        val count = requireNotNull(manualCount())
        val existing = manualOutbox.latest(sessionId, setId, attemptId)
        val command = ManualSetCommand(java.util.UUID.randomUUID().toString(), sessionId, exerciseId, setIndex, setId, attemptId,
            count, existing?.ack?.currentRevision ?: 0L, if (existing?.ack != null) ManualSetOperation.EDIT else ManualSetOperation.COMPLETE)
        if (!startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "MANUAL_SUBMIT")
            .putExtra("payload", WireCodec.encode(command.toEnvelope(android.os.SystemClock.elapsedRealtime(), System.currentTimeMillis()))))) return
        manualStatus = "PENDING"; updateUi()
    }

    private fun openFinishedWorkout() {
        if (running || resting || paused || sessionId.isNotBlank() || phoneResultPending) return
        val completed = homeStore.completion() ?: return
        val generation = ++resultGeneration
        phoneResultPending = true; phoneResultStatus = getString(R.string.watch_requesting_phone); phoneResultColor = WatchWorkoutFace.MUTED; updateUi()
        fun finish(success: Boolean) {
            if (isDestroyed || generation != resultGeneration) return
            resultGeneration += 1; phoneResultPending = false
            phoneResultStatus = getString(if (success) R.string.watch_check_phone_prompt else R.string.watch_check_link_retry)
            phoneResultColor = if (success) WatchWorkoutFace.SAGE else WatchWorkoutFace.ORANGE
            updateUi()
        }
        handler.postDelayed({ finish(false) }, 15_000)
        runCatching { resultOpener(WatchPhoneResult.intent(completed.sessionId), ::finish) }.onFailure { finish(false) }
    }

    private fun recordShadowFrameCommit() {
        if (!running || shadowCommandId.isBlank() || shadowEventIndex < 0 || shadowEmissionNs < 0 ||
            !shadowText.isAttachedToWindow || !shadowText.isHardwareAccelerated || !window.decorView.hasWindowFocus() ||
            !shadowText.getGlobalVisibleRect(android.graphics.Rect())) return
        val identity = "$sessionId|$setId|$attemptId|$shadowCommandId|$shadowEventIndex|$shadowEmissionNs"
        if (frameCommitPending == identity) return
        frameCommitPending = identity
        val session = sessionId; val set = setId; val attempt = attemptId
        val command = shadowCommandId; val index = shadowEventIndex; val emission = shadowEmissionNs
        shadowText.viewTreeObserver.registerFrameCommitCallback {
            val submittedAt = android.os.SystemClock.elapsedRealtimeNanos()
            runOnUiThread {
                if (isFinishing || isDestroyed || sessionId != session || setId != set || attemptId != attempt ||
                    shadowCommandId != command || shadowEventIndex != index || shadowEmissionNs != emission ||
                    !shadowText.getGlobalVisibleRect(android.graphics.Rect())) return@runOnUiThread
                startServiceSafely(Intent(this, WearWorkoutService::class.java)
                    .putExtra(WearWorkoutService.EXTRA_COMMAND, "PATTERN_FRAME_COMMIT")
                    .putExtra("session", session).putExtra("setId", set).putExtra("attemptId", attempt)
                    .putExtra("patternCommandId", command).putExtra("eventIndex", index)
                    .putExtra("sourceEmissionNs", emission).putExtra("feedbackAtNs", submittedAt))
            }
        }
        shadowText.invalidate()
    }

    private fun sendSideDecision(action: dev.kyungmin.watchcoach.core.WatchWorkoutAction) {
        val allowed = runtimePhase == SIDE_PHASE || runtimePhase == "OTHER_SIDE_WORKING" &&
            action == dev.kyungmin.watchcoach.core.WatchWorkoutAction.FINISH_WATCH_SIDE_ONLY
        if (!allowed || workoutControls.pending().isNotEmpty() || !workoutControls.supportsControls() ||
            sessionId.isBlank() || setId.isBlank() || attemptId.isBlank()) return
        val request = dev.kyungmin.watchcoach.core.WatchWorkoutControl(java.util.UUID.randomUUID().toString(), action, sessionId, setId, attemptId)
        startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "WORKOUT_CONTROL_SUBMIT")
            .putExtra("payload", request.encode()))
    }

    private fun requestWorkoutControl() {
        if (!resting || workoutControls.pending().isNotEmpty() || !workoutControls.supportsControls() || setId.isBlank() || attemptId.isBlank()) return
        val request = dev.kyungmin.watchcoach.core.WatchWorkoutControl(java.util.UUID.randomUUID().toString(),
            dev.kyungmin.watchcoach.core.WatchWorkoutAction.NEXT_SET, sessionId, setId, attemptId)
        startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "WORKOUT_CONTROL_SUBMIT")
            .putExtra("payload", request.encode()))
    }

    /** "정지" / "계속" on the rest screen: asks the phone to pause or resume the rest, and the screen follows the state it reports. */
    private fun toggleRestPause() {
        if (!resting || !workoutControls.supportsControls()) return
        sendWorkoutCommand(if (restPaused) "REST_RESUME" else "REST_PAUSE")
    }

    /** Morphs the rest screen to or from the paused state in 340 ms (design 4-1); the ring fades with it. */
    private fun morphRest(toPaused: Boolean) {
        val target = if (toPaused) 1f else 0f
        if (restMorphTarget == target) return
        restMorphTarget = target
        restMorphAnimator?.cancel()
        if (Moment.reducedMotion(this) || !face.isAttachedToWindow) { face.restMorph = target; restRing.fade = target; return }
        restMorphAnimator = android.animation.ValueAnimator.ofFloat(face.restMorph, target).apply {
            duration = 340; interpolator = android.view.animation.PathInterpolator(.22f, .8f, .3f, 1f)
            addUpdateListener { val v = it.animatedValue as Float; face.restMorph = v; restRing.fade = v }
            start()
        }
    }

    private fun showManualCount(editOnly: Boolean = false) {
        if (manualStatus == "PENDING" || setId.isBlank() || attemptId.isBlank()) return
        val session = sessionId
        val exercise = exerciseId
        val index = setIndex
        val set = setId
        val attempt = attemptId
        val existing = manualOutbox.latest(session, set, attempt)
        val revision = existing?.ack?.currentRevision ?: 0L
        fun submit(count: Int) {
            if (sessionId != session || setId != set || attemptId != attempt || resting || paused) {
                Toast.makeText(this, getString(R.string.watch_set_changed_check), Toast.LENGTH_LONG).show()
                return
            }
            if (editOnly) {
                WristCount(this).set(session, set, attempt, count, if (notStarted()) 0 else reps)
                updateUi()
                return
            }
            val command = ManualSetCommand(java.util.UUID.randomUUID().toString(), session, exercise, index, set, attempt,
                count, revision, if (existing?.ack != null) ManualSetOperation.EDIT else ManualSetOperation.COMPLETE)
            if (!startServiceSafely(Intent(this, WearWorkoutService::class.java).putExtra(WearWorkoutService.EXTRA_COMMAND, "MANUAL_SUBMIT")
                .putExtra("payload", WireCodec.encode(command.toEnvelope(android.os.SystemClock.elapsedRealtime(), System.currentTimeMillis()))))) return
            manualStatus = "PENDING"; updateUi()
        }
        fun editor() {
            val draftPrefs = getSharedPreferences("manual-count-drafts", MODE_PRIVATE)
            val key = "$session:$set:$attempt"
            WristCount(this).get(session, set, attempt, if (notStarted()) 0 else reps)?.let { draftPrefs.edit().putString(key, it.toString()).apply() }
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(InputFilter.LengthFilter(4))
                hint = getString(R.string.watch_reps)
                setText(draftPrefs.getString(key, null) ?: existing?.command?.performedReps?.toString() ?: if (!manualRequired && !notStarted()) reps.toString() else manualCount()?.toString().orEmpty())
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        draftPrefs.edit().putString(key, s.toString()).apply()
                    }
                    override fun afterTextChanged(s: Editable?) = Unit
                })
            }
            // A second row can disappear under the dialog buttons on small round screens.
            val controls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            fun step(symbol: String, delta: Int) {
                val button = label(symbol, 22f, WatchWorkoutFace.BONE, true).apply {
                    gravity = Gravity.CENTER
                    setOnClickListener { input.setText(((input.text.toString().toIntOrNull() ?: 0) + delta).coerceIn(0, 9_999).toString()) }
                }
                controls.addView(button, LinearLayout.LayoutParams(dp(48), dp(48)))
            }
            step("−", -1)
            input.gravity = Gravity.CENTER
            input.maxLines = 1
            input.textSize = 16f
            controls.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            step("+", 1)
            val title = label(countText(R.plurals.watch_manual_dialog_title, targetReps, index + 1, targetReps), 16f, WatchWorkoutFace.WHITE, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(8), dp(12), dp(8), dp(4))
                setAutoSizeTextTypeUniformWithConfiguration(11, 16, 1, android.util.TypedValue.COMPLEX_UNIT_DIP)
            }
            val dialog = AlertDialog.Builder(this).setCustomTitle(title)
                .setView(controls).setNegativeButton(getString(R.string.watch_cancel), null)
                .setPositiveButton(getString(if (editOnly) R.string.watch_apply else R.string.watch_record), null).create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val count = input.text.toString().toIntOrNull()?.takeIf { it in 0..9_999 }
                    if (count == null) { input.error = getString(R.string.watch_enter_actual_reps); return@setOnClickListener }
                    submit(count)
                    dialog.dismiss()
                }
            }
            dialog.show()
            dialog.fitSmallScreen()
        }
        if (!editOnly && existing?.ack?.status == ManualSetStatus.CONFLICT) {
            val phoneCount = existing.ack.currentReps
            AlertDialog.Builder(this).setTitle(getString(R.string.watch_conflict_title))
                .setItems(arrayOf(
                    getString(R.string.watch_conflict_keep_phone, phoneCount?.toString() ?: "—"),
                    getString(R.string.watch_conflict_use_watch, existing.command.performedReps),
                    getString(R.string.watch_conflict_edit),
                )) { _, which ->
                    when (which) { 0 -> phoneCount?.let(::submit); 1 -> submit(existing.command.performedReps); else -> editor() }
                }.show().fitSmallScreen()
        } else editor()
    }

    private inner class RestProgressRing : View(this@MainActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = WatchWorkoutFace.YELLOW
        }
        var timerColor = WatchWorkoutFace.YELLOW
            set(value) { if (field != value) { field = value; invalidate() } }
        private var progress: Float? = null
        private var timedProgress = 0f
        private var preparationProgress: Float? = null
        private var sensorError = false
        /** 0 while the rest runs, 1 when it is paused: the yellow arc drops to 35 % (design 4-1), the rim behind it stays. */
        var fade = 0f
            set(value) { if (field != value) { field = value; invalidate() } }

        fun setCountdown(leftMs: Long, totalMs: Long) {
            val displayedMs = (leftMs.coerceAtLeast(0L) + 999L) / 1_000L * 1_000L
            setTimedProgress(displayedMs.toFloat() / totalMs.coerceAtLeast(1))
        }

        fun setTimedProgress(fraction: Float) {
            val clamped = fraction.coerceIn(0f, 1f)
            if (progress == null && preparationProgress == null && !sensorError && timedProgress == clamped) return
            progress = null; preparationProgress = null; sensorError = false
            timedProgress = clamped
            invalidate()
        }

        /** Quiet rim fill while the wrist holds still before rep counting starts. */
        fun setPreparationProgress(fraction: Float) {
            val clamped = fraction.coerceIn(0f, 1f)
            sweepAnimator?.cancel(); lapAnimator?.cancel()
            if (progress == null && !sensorError && preparationProgress == clamped && sweep == 0f && lapShown == 0f) return
            progress = null; sensorError = false; sweep = 0f; lapShown = 0f
            preparationProgress = clamped
            invalidate()
        }

        /** Subtle red bezel cue when motion sensor delivery stopped and the set fell back to manual entry. */
        fun setSensorError() {
            sweepAnimator?.cancel(); lapAnimator?.cancel()
            if (progress == null && preparationProgress == null && sensorError) return
            progress = null; preparationProgress = null; sweep = 0f; lapShown = 0f
            sensorError = true
            invalidate()
        }

        /** Measuring: the rim fills toward the target; past the target a second, darker lap builds on top. */
        fun setProgress(fraction: Float) {
            if (progress == fraction && preparationProgress == null && !sensorError) return
            preparationProgress = null; sensorError = false
            val wasOver = (progress ?: 0f) > 1f
            progress = fraction
            val nowOver = fraction > 1f
            lapTo(if (nowOver) (fraction - 1f).coerceIn(0f, 1f) else 0f)
            if (wasOver != nowOver) sweepTo(if (nowOver) 1f else 0f)
            else if (!nowOver && sweep != 0f) { sweepAnimator?.cancel(); sweep = 0f }
            else if (nowOver && sweep != 1f && sweepAnimator?.isRunning != true) sweep = 1f
            invalidate()
        }

        /** An empty rim at once, with nothing of an earlier count left to animate away. */
        fun clearProgress() {
            sweepAnimator?.cancel(); lapAnimator?.cancel()
            if (progress == 0f && preparationProgress == null && !sensorError && sweep == 0f && lapShown == 0f) return
            progress = 0f; preparationProgress = null; sensorError = false; sweep = 0f; lapShown = 0f
            invalidate()
        }

        /** 0 is a plain sage ring, 1 is the whole ring amber; it changes in the same 0.18 s as the number rolls. */
        private var sweep = 0f
        private var lapShown = 0f
        private var lapAnimator: android.animation.ValueAnimator? = null
        private fun lapTo(target: Float) {
            if (target == lapShown) return
            lapAnimator?.cancel()
            if (Moment.reducedMotion(context) || !isAttachedToWindow) { lapShown = target; return }
            lapAnimator = android.animation.ValueAnimator.ofFloat(lapShown, target).apply {
                duration = 180; interpolator = android.view.animation.PathInterpolator(.4f, 0f, .2f, 1f)
                addUpdateListener { lapShown = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        private var sweepAnimator: android.animation.ValueAnimator? = null
        private fun sweepTo(target: Float) {
            sweepAnimator?.cancel()
            if (Moment.reducedMotion(context) || !isAttachedToWindow) { sweep = target; return }
            sweepAnimator = android.animation.ValueAnimator.ofFloat(sweep, target).apply {
                duration = 180; interpolator = android.view.animation.PathInterpolator(.4f, 0f, .2f, 1f)
                addUpdateListener { sweep = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        fun stopUiAnimations() { sweepAnimator?.end(); lapAnimator?.end() }
        override fun onDetachedFromWindow() { stopUiAnimations(); super.onDetachedFromWindow() }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val measured = progress
            val prep = preparationProgress
            if (measured == null && prep == null && !sensorError && timedProgress <= 0f) return
            val fraction = measured?.coerceIn(0f, 1f) ?: prep ?: timedProgress
            // A real round Wear display is normally square. Some emulator profiles
            // expose a tall canvas, so use the top square display region instead of
            // centering the ring in the entire scrollable-height surface.
            val canvasWidth = width.toFloat()
            val canvasHeight = height.toFloat()
            val roundDiameter = if (canvasHeight > canvasWidth * 1.15f) {
                canvasWidth
            } else {
                minOf(canvasWidth, canvasHeight)
            }
            val roundTop = if (canvasHeight > canvasWidth * 1.15f) 0f else {
                (canvasHeight - roundDiameter) / 2f
            }
            // The same 432 grid as the reference and moment screens: r=209, stroke=7.
            val scale = roundDiameter / 432f
            paint.strokeWidth = 7f * scale
            val inset = 7f * scale
            val left = (canvasWidth - roundDiameter) / 2f + inset
            val top = roundTop + inset
            val right = (canvasWidth + roundDiameter) / 2f - inset
            val bottom = roundTop + roundDiameter - inset
            // -90 degrees is 12 o'clock: the ring advances clockwise from the
            // top-center of the circular watch face.
            val oval = RectF(left, top, right, bottom)
            if (sensorError) {
                paint.color = WatchWorkoutFace.TRACK; canvas.drawArc(oval, -90f, 360f, false, paint)
                paint.color = WatchWorkoutFace.RED; paint.alpha = 180
                canvas.drawArc(oval, -90f, 360f, false, paint); paint.alpha = 255
                return
            }
            if (prep != null) {
                paint.color = WatchWorkoutFace.TRACK; canvas.drawArc(oval, -90f, 360f, false, paint)
                if (prep > 0.003f) {
                    paint.color = WatchWorkoutFace.SAGE; paint.alpha = 168
                    canvas.drawArc(oval, -90f, 360f * prep, false, paint); paint.alpha = 255
                }
                return
            }
            if (measured != null) {
                paint.color = WatchWorkoutFace.TRACK; canvas.drawArc(oval, -90f, 360f, false, paint)
                // Sage fills up to a full ring at the target. Past it the whole ring turns amber, quickly and
                // smoothly, together with the number, and a deeper amber lap grows from 12 o'clock at the same time.
                paint.color = WatchWorkoutFace.SAGE
                if (fraction > 0.003f) canvas.drawArc(oval, -90f, 360f * fraction, false, paint)
                if (sweep > 0.003f) {
                    paint.color = WatchWorkoutFace.ORANGE; paint.alpha = (255 * sweep).toInt()
                    canvas.drawArc(oval, -90f, 360f, false, paint); paint.alpha = 255
                }
                if (lapShown > 0.003f) { paint.color = WatchWorkoutFace.DEEP_AMBER; canvas.drawArc(oval, -90f, 360f * lapShown, false, paint) }
                paint.color = WatchWorkoutFace.YELLOW
                return
            }
            // The unlit rim stays visible behind the shrinking rest time, as in the design.
            paint.color = WatchWorkoutFace.TRACK; canvas.drawArc(oval, -90f, 360f, false, paint)
            paint.color = timerColor
            paint.alpha = (255 * (1f - .65f * fade)).toInt()
            canvas.drawArc(oval, -90f, 360f * fraction, false, paint)
            paint.alpha = 255
        }
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        minHeight = 0
        minimumHeight = 0
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, 0)
    }

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 0) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * resources.displayMetrics.density
            if (strokeColor != null) setStroke(strokeDp, strokeColor)
        }
}

private const val WORKING_BRIGHTNESS = 0.1f   // 2% was too dark to read the count mid-set
private const val IDLE_AWAKE_MS = 120_000L
/** How long a touch keeps the whole rest screen lit. */
private const val REST_WAKE_MS = 5_000L
/** The rest screen is fully lit for its last seconds. */
private const val REST_BRIGHT_LAST_SECONDS = 5

private const val SIDE_PHASE = "AWAITING_OTHER_SIDE"
/** Phases of a started set that is not being counted yet. */
private val GET_READY_PHASES = setOf("POSITIONING", "PREPARING", "BASELINE", "START_DIRECTION_WAITING")
