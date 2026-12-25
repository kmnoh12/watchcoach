package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.phone.ui.FoldState
import androidx.compose.ui.graphics.toArgb
import androidx.activity.OnBackPressedCallback
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import dev.kyungmin.watchcoach.phone.ui.CalibrationActions
import dev.kyungmin.watchcoach.core.cleanWeightText
import dev.kyungmin.watchcoach.core.POUNDS_PER_KG
import dev.kyungmin.watchcoach.phone.ui.freeWorkoutTitle
import dev.kyungmin.watchcoach.phone.ui.RecordEditSheet
import dev.kyungmin.watchcoach.phone.ui.RecordMenuItem
import dev.kyungmin.watchcoach.phone.ui.RecordMenuSheet
import dev.kyungmin.watchcoach.phone.ui.CalibrationButtonUi
import dev.kyungmin.watchcoach.phone.ui.LiveLine
import dev.kyungmin.watchcoach.phone.ui.LivePanelText
import dev.kyungmin.watchcoach.phone.ui.CalibrationScreen
import dev.kyungmin.watchcoach.phone.ui.ResultUi
import dev.kyungmin.watchcoach.phone.ui.WorkoutResultScreen
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import dev.kyungmin.watchcoach.phone.ui.ChoiceSheet
import dev.kyungmin.watchcoach.phone.ui.ConfirmDialog
import dev.kyungmin.watchcoach.phone.ui.DeleteRecordsDialog
import dev.kyungmin.watchcoach.phone.ui.RecordBannerUi
import dev.kyungmin.watchcoach.phone.ui.RecordUi
import dev.kyungmin.watchcoach.phone.ui.StopWorkoutDialog
import dev.kyungmin.watchcoach.phone.ui.InputDialog
import dev.kyungmin.watchcoach.phone.ui.ExerciseInfoScreen
import dev.kyungmin.watchcoach.phone.ui.ExerciseInfoUi
import dev.kyungmin.watchcoach.phone.ui.ExerciseRecordScreen
import dev.kyungmin.watchcoach.phone.ui.KColors
import dev.kyungmin.watchcoach.phone.ui.KIcon
import dev.kyungmin.watchcoach.phone.ui.LibraryActions
import dev.kyungmin.watchcoach.phone.ui.FavoriteUi
import dev.kyungmin.watchcoach.phone.ui.LibraryScreen
import dev.kyungmin.watchcoach.phone.ui.LibraryState
import dev.kyungmin.watchcoach.phone.ui.ChoiceOption
import dev.kyungmin.watchcoach.phone.ui.KeyedChoiceSheet
import dev.kyungmin.watchcoach.phone.ui.Overlay
import dev.kyungmin.watchcoach.phone.ui.OverlayHost
import dev.kyungmin.watchcoach.phone.ui.UndoNotice
import dev.kyungmin.watchcoach.phone.ui.OverlayState
import dev.kyungmin.watchcoach.phone.ui.PickDialog
import dev.kyungmin.watchcoach.phone.ui.SheetItem
import dev.kyungmin.watchcoach.phone.ui.SheetOptions
import androidx.compose.ui.platform.ComposeView
import dev.kyungmin.watchcoach.phone.ui.ActiveWorkoutScreen
import dev.kyungmin.watchcoach.core.PersonalRecords
import dev.kyungmin.watchcoach.core.SetRecordCommand
import dev.kyungmin.watchcoach.core.WorkoutElapsed
import dev.kyungmin.watchcoach.core.ExerciseHistory
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.StartCountdown
import dev.kyungmin.watchcoach.core.Supersets
import dev.kyungmin.watchcoach.phone.ui.HistoryUi
import dev.kyungmin.watchcoach.phone.ui.HomeActions
import dev.kyungmin.watchcoach.phone.ui.HomeUi
import dev.kyungmin.watchcoach.phone.ui.RoutineRowUi2
import dev.kyungmin.watchcoach.phone.ui.RunningNow
import dev.kyungmin.watchcoach.phone.ui.HomeScreen
import dev.kyungmin.watchcoach.phone.ui.Motion
import dev.kyungmin.watchcoach.phone.ui.MenuActions
import dev.kyungmin.watchcoach.phone.ui.MenuScreen
import dev.kyungmin.watchcoach.phone.ui.RecordsActions
import dev.kyungmin.watchcoach.phone.ui.RecordsScreen
import dev.kyungmin.watchcoach.phone.ui.FloatingTabBar
import dev.kyungmin.watchcoach.phone.ui.RoutineDetailActions
import dev.kyungmin.watchcoach.phone.ui.RoutineDetailScreen
import dev.kyungmin.watchcoach.phone.ui.WorkoutPreparationPanel
import dev.kyungmin.watchcoach.phone.ui.RoutineRowUi
import dev.kyungmin.watchcoach.phone.ui.RunningUi
import dev.kyungmin.watchcoach.phone.ui.MAX_SET_REST_SECONDS
import dev.kyungmin.watchcoach.phone.ui.SetField
import dev.kyungmin.watchcoach.phone.ui.SetRestConfig
import dev.kyungmin.watchcoach.phone.ui.StatsScreen
import dev.kyungmin.watchcoach.phone.ui.SetSheet
import dev.kyungmin.watchcoach.phone.ui.SheetAction
import dev.kyungmin.watchcoach.phone.ui.SegGroup
import dev.kyungmin.watchcoach.phone.ui.SegOption
import dev.kyungmin.watchcoach.phone.ui.StatsUi
import dev.kyungmin.watchcoach.phone.ui.UpdateUi
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import dev.kyungmin.watchcoach.phone.ui.WorkoutUiModel
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WatchCoachEventMarker
import dev.kyungmin.watchcoach.core.WatchCoachEventTrace
import dev.kyungmin.watchcoach.core.CaptureState
import dev.kyungmin.watchcoach.core.ExerciseKind
import dev.kyungmin.watchcoach.core.HoldExercise
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.WorkoutSessionReducer
import dev.kyungmin.watchcoach.core.WireCodec
import dev.kyungmin.watchcoach.core.WirePayloadKeys
import dev.kyungmin.watchcoach.core.SetIdentity
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.ExerciseTrackingProfiles
import dev.kyungmin.watchcoach.core.TrackingMode
import com.google.android.gms.wearable.Wearable
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.max

class MainActivity : ComponentActivity() {
    private enum class RootTab { HOME, RECORDS, STATS, CALIBRATION, MENU }
    private enum class Screen { ROOT, ROUTINE, FREE, LIBRARY, EXERCISE_INFO, EXERCISE_RECORD, ACTIVE, REST }

    private var visibleWorkoutResultSessionId: String? = null
    private var sensorExportSessionId: String? = null
    private val saveSessionSensorLogs = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val sessionId = sensorExportSessionId
        sensorExportSessionId = null
        if (uri != null && sessionId != null) lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                WorkoutRecordCoordinator.exportSessionSensorZip(this@MainActivity, uri, sessionId)
            }
            Toast.makeText(this@MainActivity,
                saved.getOrNull()?.let { getString(R.string.record_sensor_saved, it) }
                    ?: getString(R.string.settings_sensor_save_failed), Toast.LENGTH_LONG).show()
        }
    }
    private val handledResultRequests = mutableSetOf<String>()
    /** Plain system prompt (Android 13+), asked once; the answer needs no handling here. */
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val cameraBodyweightLauncher = registerForActivityResult(CameraBodyweightContract()) { result ->
        if (result != null) applyCameraBodyweightResult(result)
    }

    internal data class WorkoutResultUi(
        val sessionId: String,
        val title: String,
        val durationMinutes: Int,
        val completedSets: Int,
        val analyses: MutableMap<String, SetAnalysisUi> = mutableMapOf(),
    )

    internal data class ActiveWorkout(
        val routine: WorkoutRoutine,
        var startedAtMs: Long = System.currentTimeMillis(),
        val sessionId: String = "phone-${System.currentTimeMillis()}",
        var exerciseIndex: Int = 0,
        // Browsing during rest never moves the execution cursor.
        var restingPageIndex: Int? = null,
        var setIndex: Int = 0,
        var completedSets: Int = 0,
        val performedRepsByExercise: MutableMap<String, Int> = mutableMapOf(),
        var paused: Boolean = false,
        var pausedSinceMs: Long = 0L,
        var totalPausedMs: Long = 0L,
        val poundExercises: MutableSet<String> = mutableSetOf(),
        var selectedEditSetIndex: Int = 0,
        var scrollY: Int = 0,
        val setIndexByExercise: MutableMap<String, Int> = mutableMapOf(),
        val selectedSetIndexByExercise: MutableMap<String, Int> = mutableMapOf(),
        val scrollYByExercise: MutableMap<String, Int> = mutableMapOf(),
        val analyses: MutableMap<String, SetAnalysisUi> = mutableMapOf(),
        var phase: WorkoutPhase = WorkoutPhase.WORKING,
        var lastSequence: Long = 0L,
        var lastCompletedSetKey: String? = null,
        val captureStates: MutableMap<String, CaptureState> = mutableMapOf(),
    ) {
        /** Results and records carry one unit, so any exercise in pounds shows them in pounds. */
        val usePounds: Boolean get() = poundExercises.isNotEmpty()
    }

    private val bg get() = KColors.Bg.toArgb()
    private val surface = Color.rgb(14, 14, 13)
    private val surfaceRaised = Color.rgb(28, 27, 25)
    private val white = Color.rgb(237, 232, 220)
    private val muted = Color.rgb(143, 139, 130)
    private val faint = Color.rgb(92, 89, 82)
    private val amber = Color.rgb(99, 214, 222)
    private val amberDark = Color.rgb(99, 214, 222)
    private val blue = Color.rgb(163, 159, 152)
    private val green = Color.rgb(99, 214, 222)

    private val routines = WorkoutData.defaultRoutines()
    private val routineLibraryStore by lazy { RoutineLibraryStore(this) }
    private val freeExercises = mutableListOf<RoutineExercise>()
    private val handler = Handler(Looper.getMainLooper())

    private var wearLiveStatus: LiveLine? = null
    private var activeLiveStatus: LiveLine? = null
    private var restHeartStatus: TextView? = null
    private var activeRestStartAtMs = 0L
    private var activeRestEndAtMs = 0L
    private var pausedRestRemainingMs = 0L
    private var lastCompletedLiveKey: String? = null
    private var lastWearLiveSessionId = ""
    private var lastWearLive: LivePanelText? = null
    private var detailTransitionRunning = false
    private var workoutComposeView: ComposeView? = null
    private var workoutComposeWorkout: ActiveWorkout? = null
    /** The workout screen's one 3D viewer; it morphs into the next exercise instead of being rebuilt per page. */
    private var workoutViewer: Exercise3DView? = null
    /**
     * The exercise record and info screens' one 3D viewer. Hopping record -> info -> record (or reopening the same
     * exercise) reuses the running page; another exercise reloads it in place. Off screen it is paused and, after
     * [DETAIL_VIEWER_IDLE_MS], torn down, so a warm WebView never lingers.
     */
    private var detailViewer: Exercise3DView? = null
    private val workoutVersion = mutableIntStateOf(0)
    private var removedPlanSet: Pair<String, PhonePlanEdit.RestoreSet>? = null
    private var lastRemovedSet: Triple<RoutineExercise, Int, PlannedSet>? = null
    private var finishAfterDeleteTask: Runnable? = null
    private val restCueTracker = PhoneRestCueTracker()
    private val restTone by lazy { android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 80) }
    private val wearReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            try {
                val payload = intent.getStringExtra("payload").orEmpty()
                when (intent.action) {
                PhoneWorkoutService.ACTION_SESSION_CHANGED -> {
                    if (intent.getBooleanExtra("recordsRecovered", false)) {
                        historyCache = null
                        lastWorkoutResult?.let(::hydrateResultAnalyses)
                        if (currentScreen == Screen.ROOT) when (currentTab) {
                            RootTab.HOME -> showHome()
                            RootTab.RECORDS -> if (visibleWorkoutResultSessionId == null) showRecords() else refreshVisibleWorkoutResult()
                            RootTab.STATS -> showStats()
                            else -> Unit
                        }
                    }
                    refreshActiveSession()
                }
                PhoneWearListenerService.ACTION_COMMAND_REJECTED -> {
                    val reason = intent.getStringExtra("reason")
                    Log.w(EVENT_TAG, "watch command rejected: $reason")
                    // Diagnostics must not replace the live count/heart rate over the viewer.
                    val message = if (reason == "CLOSED_SESSION") getString(R.string.workout_closed_session)
                        else getString(R.string.workout_check_watch)
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                }
                PhoneWearListenerService.ACTION_PAIR -> {
                    updateWearConnectionStatus()
                    wearLiveStatus?.apply {
                        if (tag != WATCH_PANEL_TELEMETRY) {
                            text = getString(R.string.workout_watch8_connected)
                            setTextColor(green)
                        }
                    }
                }
                PhoneWearListenerService.ACTION_WATCH_UI_READY -> {
                    watchUiReady = true
                    updateWearConnectionStatus()
                    wearLiveStatus?.apply {
                        if (tag != WATCH_PANEL_TELEMETRY) {
                            text = getString(R.string.workout_watch8_ready)
                            setTextColor(green)
                        }
                    }
                    // The set checked off to start the workout is over by now, so send where the workout stands.
                    activeWorkout?.let(::resyncActiveWorkoutToWatch)
                }
                PhoneWearListenerService.ACTION_LIVE -> {
                    val fields = WearSync.parse(payload)
                    if (fields.getOrNull(1) == calibrationSessionId) {
                        val phase = fields.getOrNull(9).orEmpty()
                        val reps = fields.getOrNull(5)?.toIntOrNull() ?: 0
                        ActiveWorkoutUiPresenter.formatCalibrationLivePhase(phase, reps)?.let { liveText ->
                            calibrationButtonOverride.value = CalibrationButtonUi(liveText, calibrationButtonOverride.value?.enabled ?: true)
                        }
                    } else {
                        handleLivePayload(payload)
                    }
                }
                PhoneWearListenerService.ACTION_STATE -> {
                    val fields = WearSync.parse(payload)
                    if (
                        fields.size >= 7 &&
                        currentScreen != Screen.ACTIVE &&
                        wearLiveStatus?.tag != WATCH_PANEL_TELEMETRY
                    ) {
                        wearLiveStatus?.text = ActiveWorkoutUiPresenter.formatWatchStateText(this@MainActivity, fields)
                        wearLiveStatus?.setTextColor(green)
                    }
                }
                PhoneWearListenerService.ACTION_COMPLETE -> {
                    val fields = WearSync.parse(payload)
                    val phase = fields.getOrNull(6).orEmpty()
                    wearLiveStatus?.takeIf { it.tag != WATCH_PANEL_TELEMETRY }?.apply {
                        text = if (phase == "COMPLETE") getString(R.string.workout_watch8_finished_data) else getString(R.string.workout_watch8_finished)
                        setTextColor(green)
                    }
                }
                PhoneWearListenerService.ACTION_CAPTURE_MANIFEST -> {
                    runCatching { WireCodec.decode(payload) }.getOrNull()?.let { manifest ->
                        val captureId = manifest.payload[WirePayloadKeys.CAPTURE_ID].orEmpty()
                        activeWorkout?.takeIf { it.sessionId == manifest.sessionId }?.let { workout ->
                            if (captureId.isNotBlank()) workout.captureStates[captureId] = CaptureState.PENDING_UPLOAD
                            persistActiveWorkout(workout)
                        }
                    }
                }
                PhoneWearListenerService.ACTION_CAPTURE_STATE -> {
                    val captureId = intent.getStringExtra("captureId").orEmpty()
                    val sessionId = intent.getStringExtra("sessionId").orEmpty()
                    val state = intent.getStringExtra("captureState")
                        ?.let { name -> CaptureState.entries.firstOrNull { it.name == name } }
                        ?: return
                    activeWorkout?.takeIf { it.sessionId == sessionId }?.let { workout ->
                        if (captureId.isNotBlank()) workout.captureStates[captureId] = state
                        persistActiveWorkout(workout)
                    }
                    if (state == CaptureState.ANALYZING) {
                        activeLiveStatus
                            ?.takeIf { it.tag != WATCH_PANEL_TELEMETRY }
                            ?.text = lab("센서 원본 저장 완료 · 분석 중", "Raw sensor data saved · analyzing")
                    }
                }
                PhoneWearListenerService.ACTION_CALIBRATION_RAW_SAVED -> {
                    if (intent.getStringExtra("sessionId").orEmpty() == calibrationSessionId) {
                        calibrationButtonOverride.value = CalibrationButtonUi(lab("원본 저장 완료 · 보정 설정 만드는 중…", "Raw data saved · building calibration…"), false)
                    }
                }
                PhoneWearListenerService.ACTION_CALIBRATION_RESULT -> {
                    val sessionId = intent.getStringExtra("sessionId").orEmpty()
                    if (sessionId != calibrationSessionId) return
                    cancelCalibrationSaveTimeout()
                    val succeeded = intent.getBooleanExtra("succeeded", false)
                    val validReps = intent.getIntExtra("validReps", 0)
                    if (succeeded) {
                        Toast.makeText(
                            this@MainActivity,
                            lab("보정 설정 저장 완료 · 감지 ${validReps}회", "Calibration saved · ${validReps} detected"),
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        Toast.makeText(this@MainActivity, lab("유효 반복 ${validReps}회로 프로필 미생성 · 다시 보정해 주세요", "No profile from ${validReps} valid reps · calibrate again"), Toast.LENGTH_LONG).show()
                    }
                    calibrationSessionId = null
                    activeCalibrationExerciseId = null
                    calibrationStopRequested = false
                    if (currentTab == RootTab.CALIBRATION) showCalibration()
                }
                PhoneWearListenerService.ACTION_CAPTURE -> {
                    historyCache = null
                    refreshActiveSession()
                    val captureId = intent.getStringExtra("captureId").orEmpty()
                    val sessionId = intent.getStringExtra("sessionId").orEmpty()
                    val exerciseId = intent.getStringExtra("exerciseId").orEmpty()
                    val exerciseName = intent.getStringExtra("exerciseName").orEmpty().ifBlank { lab("운동", "Exercise") }
                    val setIndex = intent.getIntExtra("setIndex", 0)
                    if (calibrationSessionId == sessionId) {
                        val calibratedName = WorkoutData.catalog
                            .firstOrNull { it.id == activeCalibrationExerciseId }
                            ?.name ?: exerciseName
                        calibrationSessionId = null
                        activeCalibrationExerciseId = null
                        calibrationStopRequested = false
                        Toast.makeText(this@MainActivity, lab("$calibratedName 보정 기록 저장 완료", "Calibration record for $calibratedName saved"), Toast.LENGTH_LONG).show()
                        if (currentTab == RootTab.CALIBRATION) showCalibration()
                        return@onReceive
                    }
                    val analysis = SetAnalysisStore(this@MainActivity).loadForSession(sessionId).values.firstOrNull { it.captureId == captureId } ?: return@onReceive
                    activeWorkout?.takeIf { it.sessionId == sessionId }?.let { workout ->
                        workout.analyses[analysis.key] = analysis
                        if (
                            captureId.isNotBlank() &&
                            workout.captureStates[captureId] != CaptureState.ACKED
                        ) {
                            workout.captureStates[captureId] = CaptureState.RECEIVED
                        }
                        persistActiveWorkout(workout)
                    }
                    lastWorkoutResult?.takeIf { it.sessionId == sessionId }?.analyses?.set(analysis.key, analysis)
                    lastWorkoutResult?.takeIf { it.sessionId == sessionId }?.let(::persistLastWorkoutResult)
                    wearLiveStatus?.takeIf { it.tag != WATCH_PANEL_TELEMETRY }?.apply {
                        text = getString(R.string.workout_set_analysis_done, (analysis.confirmedReps ?: analysis.watchReps)?.let { countText(R.plurals.count_reps, it) } ?: getString(R.string.workout_reps_unmeasured))
                        setTextColor(green)
                    }
                    if (visibleWorkoutResultSessionId == sessionId) refreshVisibleWorkoutResult()
                }
                PhoneWearListenerService.ACTION_CAPTURE_ERROR -> {
                    val captureId = intent.getStringExtra("captureId").orEmpty()
                    val stage = intent.getStringExtra("stage").orEmpty()
                    if (intent.getStringExtra("sessionId").orEmpty() == calibrationSessionId) {
                        cancelCalibrationSaveTimeout()
                        calibrationStopRequested = false
                        calibrationButtonOverride.value = CalibrationButtonUi(lab("보정 종료·저장", "Stop & save calibration"), true)
                    }
                    activeWorkout?.let { workout ->
                        if (captureId.isNotBlank()) workout.captureStates[captureId] = CaptureState.ANALYSIS_FAILED
                        persistActiveWorkout(workout)
                    }
                    wearLiveStatus?.takeIf { it.tag != WATCH_PANEL_TELEMETRY }?.apply {
                        text = if (stage == "analysis") {
                            lab("센서 원본 저장 완료 · 분석만 실패", "Raw sensor data saved · analysis failed")
                        } else {
                            lab("센서 원본 검증 실패 · 재전송 대기", "Raw data check failed · waiting to resend")
                        }
                        setTextColor(amber)
                    }
                }
                }
            } catch (error: Throwable) {
                Log.e(EVENT_TAG, "wear UI event failed action=${intent.action}", error)
                getSharedPreferences("wear-sync", MODE_PRIVATE).edit()
                    .putString("lastUiError", "${intent.action}:${error.message}")
                    .putLong("lastUiErrorAt", System.currentTimeMillis())
                    .apply()
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@MainActivity, getString(R.string.workout_watch_data_display_error), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    private lateinit var root: FrameLayout
    private val overlays = OverlayState()
    private val historyStore by lazy { ExerciseHistoryStore(applicationContext) }
    private var historyCache: ExerciseHistory? = null
        set(value) { field = value; carryHistoryCache = null }
    private val history: ExerciseHistory get() = historyCache ?: historyStore.load().also { historyCache = it }
    // "Last time" lines read this: sessions the user chose not to carry over are left out. Stats keep reading `history`.
    private var carryHistoryCache: ExerciseHistory? = null
    private val carryHistory: ExerciseHistory get() = carryHistoryCache ?: historyStore.loadForCarry().also { carryHistoryCache = it }
    // Set only while the just-finished result is on screen; the "루틴 저장" switch shows for that session alone.
    private var carryChoiceSessionId: String? = null
    /** What "루틴 저장" needs to flip the just-finished day's exercise changes on and off; memory only, like the switch itself. */
    private class CarryDay(val sessionId: String, val routineId: String, val original: List<RoutineExercise>, val day: List<RoutineExercise>)
    private var carryDay: CarryDay? = null
    private lateinit var otaCoordinator: dev.kyungmin.watchcoach.updates.OtaCoordinator
    private lateinit var sessionStore: SessionStore
    private var currentTab = RootTab.HOME
    private var currentScreen = Screen.ROOT
        set(value) {
            field = value
            LocalExitDiagnostics.state(value.name, activeWorkout?.phase?.name ?: "IDLE")
        }
    /** Which routine / free-workout / exercise-list screen is open, kept across a rebuilt Activity. */
    private var restorablePlace: String? = null
    private var selectedRoutine: WorkoutRoutine? = null
    private var activeWorkout: ActiveWorkout? = null
    private var previewWorkout: ActiveWorkout? = null
    private var lastWorkoutResult: WorkoutResultUi? = null
    private var recordMonth: YearMonth = YearMonth.now()
    private var ticker: Runnable? = null
    private var watchUiReady = false
    private var defaultWorkoutWearing by mutableStateOf<WorkoutWearingSelection?>(null)
    private var workoutWearingReadFailed by mutableStateOf(false)
    private var preparationConnection by mutableStateOf("")
    private var calibrationSessionId: String? = null
    private var activeCalibrationExerciseId: String? = null
    private var selectedCalibrationExerciseId: String? = null
    private var calibrationStopRequested = false
    private val calibrationButtonOverride = mutableStateOf<CalibrationButtonUi?>(null)
    private var calibrationSaveTimeoutTask: Runnable? = null

    /** Set when this start follows an update; shown once at the top of the menu, then cleared. */
    private var pendingUpdateNotice: dev.kyungmin.watchcoach.updates.OtaNotice? = null
    private var returnFromLibrary: (() -> Unit)? = null
    private var libraryPicks: LibraryPicks? = null
    private var returnFromExerciseInfo: (() -> Unit)? = null
    private var returnFromExerciseRecord: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val createdAtMs = android.os.SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        preparationConnection = getString(R.string.workout_watch_checking)
        onBackPressedDispatcher.addCallback(screenBack)
        lifecycleScope.launch { followFold(this@MainActivity) }
        // Give the first start after an update a longer icon splash, then show the completion notice in the menu.
        // OEM update overlays have their own timing; this does not guarantee that they expose our splash.
        val startupUpdates = dev.kyungmin.watchcoach.updates.OtaCoordinator.get(this)
        startupUpdates.recover()
        pendingUpdateNotice = startupUpdates.store.let { store ->
            store.notice()?.takeIf { System.currentTimeMillis() - it.atMs < UPDATE_NOTICE_MAX_AGE_MS }.also { if (it == null) store.clearNotice() }
        }
        val splashMinMs = if (pendingUpdateNotice != null) SPLASH_AFTER_UPDATE_MS else SPLASH_MIN_MS
        // Cold start only: keep the system splash (icon on the app background) up for a beat so the
        // home screen never just pops in; the listener does not fire on a resume.
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            splashScreen.setOnExitAnimationListener { splash ->
                val wait = (splashMinMs - (android.os.SystemClock.elapsedRealtime() - createdAtMs)).coerceAtLeast(0L)
                splash.postDelayed({ splash.remove() }, wait)
            }
        }
        val resetHome = WorkoutTermination(this).consumeHomeReset()
        val restorationState = savedInstanceState.takeUnless { resetHome }
        window.statusBarColor = bg
        window.navigationBarColor = bg
        otaCoordinator = dev.kyungmin.watchcoach.updates.OtaCoordinator.get(this)
        sessionStore = SessionStore(this)
        restoreRoutineLibrary()
        lastWorkoutResult = restoreLastWorkoutResult()
        activeWorkout = restoreActiveWorkout()
        root = FrameLayout(this).apply { setBackgroundColor(bg) }
        AppTheme.addListener(themeListener)
        AppLanguage.addListener(languageListener)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            // Android 15+ draws edge-to-edge; keep every screen clear of both bars here
            // and consume the insets so nested Compose content doesn't pad twice.
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            // The system keyboard counts as a bottom bar, so a focused field near the bottom stays above it.
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            FoldState.keyboardPx = (keyboard.bottom - bars.bottom).coerceAtLeast(0)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)
        addContentView(
            tabBarView(),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
        )
        addContentView(
            ComposeView(this).apply { setContent { OverlayHost(overlays) } },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        runCatching { startService(Intent(this, PhoneWearListenerService::class.java)) }
            .onFailure { Log.w(EVENT_TAG, "watch listener start deferred until the next foreground launch", it) }
        runCatching { startService(Intent(this, PhoneWorkoutService::class.java)) }
            .onFailure { Log.w(EVENT_TAG, "watch runtime start deferred; durable commands remain", it) }
        handledResultRequests.addAll(restorationState?.getStringArrayList(STATE_HANDLED_RESULT_REQUESTS).orEmpty())
        val requestKey = WorkoutResultIntent.requestKey(intent)
        val replayedRequest = requestKey != null && requestKey in handledResultRequests
        val requestedResultShown = !resetHome && !replayedRequest && showRequestedWorkoutResult(intent)
        val restoredResult = if (requestedResultShown) null else restorationState?.getString(STATE_VISIBLE_RESULT)
            ?.let { loadFinishedWorkoutResult(it) ?: lastWorkoutResult?.takeIf { saved -> saved.sessionId == it } }
        if (restoredResult != null) showWorkoutResult(restoredResult)
        val resultShown = requestedResultShown || restoredResult != null
        selectedCalibrationExerciseId = restorationState?.getString(STATE_CALIBRATION_EXERCISE)
            ?: selectedCalibrationExerciseId
        val restoredTab = if (pendingUpdateNotice != null && activeWorkout == null) RootTab.MENU else
            restorationState?.getString(STATE_ROOT_TAB)
                ?.let { saved -> RootTab.values().firstOrNull { it.name == saved } }
        if (!resultShown && restoredTab != null) {
            when (restoredTab) {
                RootTab.HOME -> showHome()
                RootTab.RECORDS -> showRecords()
                RootTab.STATS -> showStats()
                RootTab.CALIBRATION -> showCalibration()
                RootTab.MENU -> showMenu()
            }
        }
        val placeRestored = !resultShown && restoredTab == null && restorationState?.getString(STATE_PLACE)
            ?.let { restorePlace(it, restorationState.getStringArrayList(STATE_FREE_EXERCISES).orEmpty(),
                restorationState.getStringArrayList(STATE_FREE_SUPERSETS).orEmpty()) } == true
        val screenRestored = resultShown || restoredTab != null || placeRestored
        activeWorkout?.let { workout ->
            lastCompletedLiveKey = workout.lastCompletedSetKey
            if (!screenRestored) {
                if (workout.exerciseIndex >= workout.routine.exercises.size) finishWorkout()
                else showActiveWorkout(forceRebuild = true)
            }
            sendWear(
                WearSync.PATH_COMMAND,
                WearSync.command("QUERY", workout.sessionId, "", workout.setIndex, 0),
            )
        } ?: run { if (!screenRestored) showHome() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // onResume follows and closes a workout with no set left; with sets still open the reminder shows the workout.
        if (intent.getBooleanExtra(WorkoutIdleReminder.EXTRA_OPEN_ACTIVE_WORKOUT, false)) {
            refreshActiveSession()
            if (activeWorkout != null) showActiveWorkout(forceRebuild = true)
            return
        }
        showRequestedWorkoutResult(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(STATE_HANDLED_RESULT_REQUESTS, ArrayList(handledResultRequests))
        if (currentScreen == Screen.ROOT) outState.putString(STATE_ROOT_TAB, currentTab.name)
        restorablePlace?.takeIf { currentScreen == Screen.ROUTINE || currentScreen == Screen.FREE || currentScreen == Screen.LIBRARY }?.let {
            outState.putString(STATE_PLACE, it)
            outState.putStringArrayList(STATE_FREE_EXERCISES, ArrayList(freeExercises.map { item -> item.exercise.id }))
            outState.putStringArrayList(STATE_FREE_SUPERSETS, ArrayList(freeExercises.map { item -> item.sets.lastOrNull()?.superset.orEmpty() }))
        }
        outState.putString(STATE_CALIBRATION_EXERCISE, selectedCalibrationExerciseId)
        if (currentScreen == Screen.ROOT && currentTab == RootTab.RECORDS) {
            visibleWorkoutResultSessionId?.let { outState.putString(STATE_VISIBLE_RESULT, it) }
        }
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(
            wearReceiver,
            IntentFilter().apply {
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
            },
            Context.RECEIVER_NOT_EXPORTED,
        )
        historyCache = null
        val defaults = WorkoutWearingStore(this).defaultSelection()
        val answers = WorkoutWearingStore(this).preparationAnswers()
        defaultWorkoutWearing = defaults.getOrNull()
        workoutWearingReadFailed = defaults.isFailure || answers.isFailure
        lastWorkoutResult?.let { result ->
            hydrateResultAnalyses(result)
            persistLastWorkoutResult(result)
        }
        refreshVisibleWorkoutResult()
        refreshActiveSession()
        updateWearConnectionStatus()
        WatchOverviewPublisher.publish(this)
    }

    override fun onStop() {
        // A keypad number applies in memory and is saved when the keypad closes. Leaving with it open (home,
        // a theme or font-size change that rebuilds the screen, the system reclaiming the app) saves it here.
        pendingWorkoutRollback?.first?.takeIf { it === activeWorkout || it === previewWorkout }
            ?.let(::savePendingWorkoutEdit)
        stopTicker()
        unregisterReceiver(wearReceiver)
        super.onStop()
    }

    private val themeListener: () -> Unit = { root.setBackgroundColor(bg) }
    private val languageListener: () -> Unit = { runOnUiThread { recreate() } }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onDestroy() {
        AppTheme.removeListener(themeListener)
        AppLanguage.removeListener(languageListener)
        if (::otaCoordinator.isInitialized) otaCoordinator.detach(this)
        statsFigureView?.destroyNow()
        statsFigureView = null
        workoutViewer?.destroyNow()
        workoutViewer = null
        detailViewer?.destroyNow()
        detailViewer = null
        calibrationSaveTimeoutTask?.let(handler::removeCallbacks)
        calibrationSaveTimeoutTask = null
        cancelFinishAfterDeletedSet()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        otaCoordinator.attach(this)
        refreshHomeWatch()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Hidden or short of memory: a parked detail viewer and the inflated viewer assets are only a speed-up.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            detailViewer?.takeIf { !it.isAttachedToWindow }?.let { it.destroyNow(); if (it.isDestroyed) detailViewer = null }
            Exercise3DView.trimAssetCache()
        }
    }

    override fun onPause() {
        otaCoordinator.detach(this)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The prompt waits for a focused window instead of interrupting the splash; it is asked only once.
        if (hasFocus) runCatching { requestNotificationsIfNeeded(this, notificationPermission) }
    }

    /**
     * The screen stack is managed manually. Registered before any screen and without a lifecycle owner, so it stays below
     * every Compose BackHandler: an open keypad, sheet or rest panel closes first.
     */
    private val screenBack = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = leaveCurrentScreen()
    }

    /** Nothing left to leave: the system's own back (the app goes to the background). */
    private fun systemBack() {
        screenBack.isEnabled = false
        try { onBackPressedDispatcher.onBackPressed() } finally { screenBack.isEnabled = true }
    }

    private fun leaveCurrentScreen() {
        when (currentScreen) {
            Screen.ROOT -> {
                if (currentTab == RootTab.RECORDS && visibleWorkoutResultSessionId != null) showRecords()
                else if (currentTab != RootTab.HOME) showHome()
                // Backing out of the last screen would finish the activity while the workout keeps running.
                else if (activeWorkout != null) confirmStopWorkout()
                else systemBack()
            }
            Screen.ROUTINE, Screen.FREE -> showHome()
            Screen.LIBRARY -> returnFromLibrary?.invoke() ?: showHome()
            Screen.EXERCISE_INFO -> returnFromExerciseInfo?.invoke() ?: showHome()
            Screen.EXERCISE_RECORD -> returnFromExerciseRecord?.invoke() ?: showHome()
            // Same as the screen's own back arrow: a preview opened from a routine goes back to that routine, not home.
            Screen.ACTIVE, Screen.REST -> workoutActions.onBack()
        }
    }

    /** Back leaves the active page for the running overview (session title, clock, set progress, complete/add), never the workout. */
    private fun leaveActiveWorkoutPage() {
        val workout = activeWorkout ?: return showHome()
        showRoutine(workout.routine, active = workout)
    }

    private val workoutLogStore by lazy { WorkoutLogStore(applicationContext) }

    private fun workoutRecords(): List<WorkoutRecord> =
        workoutLogStore.load().sortedByDescending { it.epochDay }.map {
            WorkoutRecord(LocalDate.ofEpochDay(it.epochDay).toString(), it.title, it.minutes, it.sets, it.volumeKg, it.sessionId, it.volumeKnown)
        }

    private fun showHome() {
        stopTicker()
        if (activeWorkout == null) previewWorkout = null
        currentTab = RootTab.HOME
        currentScreen = Screen.ROOT

        val running = activeWorkout
        val runningUi = running?.let { workout ->
            val current = workout.routine.exercises.getOrNull(workout.exerciseIndex)
            val detail = current?.let { countText(R.plurals.routine_running_detail, it.sets.workSetCount(), DisplayLabels.exerciseName(this, it.exercise), it.sets.completedWorkSetCount(), it.sets.workSetCount()) }.orEmpty()
            val now = current?.let { RunningNow(DisplayLabels.exerciseName(this, it.exercise), (it.sets.completedWorkSetCount() + 1).coerceAtMost(it.sets.workSetCount()),
                workout.exerciseIndex + 1, workout.routine.exercises.size) }
            RunningUi(DisplayLabels.title(this, workout.routine.name), detail, workout.paused, now) { workoutElapsedSeconds(workout) }
        }
        val today = LocalDate.now()
        val rows = routines.map { RoutineRowUi2(it, it.daysSincePerformed(today)) }
        // The log is read once; earlier weeks are built from it only when the strip is swiped to them.
        val weeks = HomeWeeks(workoutRecords(), today, LocaleFormat.activeLocale(this))
        val thisWeek = weeks.week(0)
        val homeUi = HomeUi(
            week = thisWeek.days,
            weekCount = thisWeek.count,
            weeksBack = weeks.weeksBack,
            earlierWeek = weeks::week,
            rows = rows,
            longestRest = rows.filter { it.daysAgo != null }.maxByOrNull { it.daysAgo!! },
        )
        val actions = HomeActions(
            openRoutine = { routine ->
                // The workout runs on a copy of the routine, so match by id to show what is actually being done.
                val running = activeWorkout?.takeIf { it.routine === routine || it.routine.id == routine.id }
                selectedRoutine = running?.routine ?: routine
                showRoutine(running?.routine ?: routine, active = running, animateIn = true)
            },
            routineMenu = ::showRoutineMenu,
            freeWorkout = ::showFreeWorkout,
            add = ::showAddSheet,
            openRunning = { showActiveWorkout() },
            openRunningList = { running?.let { showRoutine(it.routine, active = it, animateFromBottom = true) } },
            togglePause = {
                running?.let(::toggleWorkoutPause)
                showHome()
            },
            stop = ::confirmStopWorkout,
            startRoutine = { routine ->
                selectedRoutine = routine
                startWorkout(routine)
            },
        )
        val home = ComposeView(this).apply {
            setContent { HomeScreen(homeUi, runningUi, actions, homeWatch) }
        }
        refreshHomeWatch()
        showScaffold(home, null, RootTab.HOME)
    }

    private fun showRoutine(
        routine: WorkoutRoutine,
        reorderMode: Boolean = false,
        active: ActiveWorkout? = null,
        onExit: (() -> Unit)? = null,
        animateIn: Boolean = false,
        animateFromBottom: Boolean = false,
    ) {
        if (active == null) {
            // The running workout owns its own copy of the routine; always show that one so taps reach the live exercise.
            activeWorkout?.takeIf { it.routine === routine || it.routine.id == routine.id }
                ?.let { return showRoutine(it.routine, reorderMode, it, onExit, animateIn, animateFromBottom) }
        }
        if (active == null && activeWorkout == null) {
            prefillProgression(routine)
        }
        stopTicker()
        currentScreen = Screen.ROUTINE
        selectedRoutine = routine
        restorablePlace = if (active != null) PLACE_RUNNING else PLACE_ROUTINE + routine.id
        updateWearConnectionStatus()
        if (active == null && activeWorkout == null) prepareRoutineForWatch(routine)

        val reload = { showRoutine(routine, reorderMode, active, onExit) }
        val rows = routine.exercises.mapIndexed { index, item ->
            RoutineRowUi(
                key = index,
                name = DisplayLabels.exerciseName(this, item.exercise),
                subtitle = countText(R.plurals.routine_exercise_subtitle, item.sets.workSetCount(), DisplayLabels.muscleLine(this, item.exercise.muscles), item.sets.workSetCount(), if (item.exercise.kind == ExerciseKind.HOLD) getString(R.string.unit_sec_format, item.sets.sumOf { it.targetDurationSeconds ?: 30 }) else countText(R.plurals.count_reps, item.sets.sumOf { it.targetReps })),
                thumbnail = { exerciseAnimationView(item.exercise, 58, compact = true) },
                doneSets = active?.takeIf { it.routine === routine }?.let { item.sets.completedWorkSetCount() },
                plannedSets = item.sets.workSetCount(),
            )
        }
        val actions = RoutineDetailActions(
            back = { onExit?.invoke() ?: onBackPressedDispatcher.onBackPressed() },
            open = { index ->
                if (active != null && active.routine === routine) {
                    showWorkoutExercise(active, index)
                } else showExercisePreview(routine, index)
            },
            info = { index -> showExerciseInfo(routine.exercises[index].exercise, reload) },
            menu = { index -> showExerciseMenu(routine, index, active, reload) },
            chains = { routine.exercises.chainStates() },
            toggleChain = { index -> toggleSupersetChain(routine, index, active) },
            move = { from, to -> moveRoutineExercise(routine, from, to, active, announce = false) },
            moveFinished = { if (finishRoutineMove(routine)) reload() },
            primary = { if (active != null) finishWorkout() else startWorkout(routine) },
            addExercise = { openRoutineLibrary(routine, active) },
        )
        val body = ComposeView(this).apply {
            setContent {
                RoutineDetailScreen(
                    title = DisplayLabels.title(this@MainActivity, routine.name),
                    rows = rows,
                    primaryLabel = if (active != null) getString(R.string.workout_finish) else getString(R.string.workout_start),
                    primaryIcon = if (active != null) KIcon.Flag else KIcon.Play,
                    showHandle = reorderMode,
                    actions = actions,
                    preparationContent = if (active == null) ({ RoutinePreparation(routine) }) else null,
                    onRename = { showRenameRoutineDialog(routine, reload) },
                    elapsedSeconds = active?.let { running -> { workoutElapsedSeconds(running) } },
                    paused = active?.paused == true,
                    onMore = if (active != null) ({ startSetup -> showWorkoutMenu(startSetup) }) else null,
                )
            }
        }
        showDetail(body, null, animateFromRight = animateIn, animateFromBottom = animateFromBottom)
    }

    /** The exercise list for adding to [routine]; also what a rebuilt screen reopens (see [restorePlace]). */
    private fun openRoutineLibrary(routine: WorkoutRoutine, active: ActiveWorkout?) {
        openLibrary(
            onSelect = { addRoutineExercise(routine, it) },
            onRemove = { index -> takeBackExercise(routine, index) },
            onReturn = { showRoutine(routine, active = active) },
            inWorkout = { routine.exercises },
            place = PLACE_ROUTINE_LIBRARY + routine.id,
        )
    }

    private fun addRoutineExercise(routine: WorkoutRoutine, exercise: ExerciseDefinition): Boolean {
        routine.exercises += newRoutineExercise(exercise)
        if (routines.any { saved -> saved === routine } && !saveRoutineLibrary()) {
            // Not saved: keep the list as stored instead of showing an exercise the next save would slip in.
            routine.exercises.removeAt(routine.exercises.lastIndex)
            return false
        }
        commitRunningRoutineEdit(routine)
        return true
    }

    private fun openFreeLibrary() {
        openLibrary(
            onSelect = {
                if (freeExercises.none { row -> row.exercise.id == it.id }) {
                    freeExercises += newRoutineExercise(it)
                }
                true
            },
            onRemove = { index -> takeBackExercise(freeRoutine(), index) },
            onReturn = { showFreeWorkout() },
            inWorkout = { freeExercises },
            place = PLACE_FREE_LIBRARY,
        )
    }

    /**
     * Reopens the routine, free-workout or exercise-list screen after the Activity was rebuilt (theme or font size
     * change) or the app was reclaimed. A running workout still owns the screen unless the place belongs to it.
     */
    private fun restorePlace(place: String, freeIds: List<String>, freeSupersets: List<String>): Boolean {
        val running = activeWorkout
        fun routineFor(id: String): Pair<WorkoutRoutine, ActiveWorkout?>? = when {
            running != null -> running.takeIf { it.routine.id == id }?.let { it.routine to it }
            else -> routines.firstOrNull { it.id == id }?.let { it to null }
        }
        fun restoreFree(): Boolean {
            if (running != null) return false
            RoutineListEditor.restoreFreeExercises(freeExercises, freeIds, freeSupersets, ::newRoutineExercise)
            return true
        }
        when {
            place == PLACE_RUNNING -> running?.let { showRoutine(it.routine, active = it) } ?: return false
            place.startsWith(PLACE_ROUTINE_LIBRARY) ->
                routineFor(place.removePrefix(PLACE_ROUTINE_LIBRARY))?.let { (routine, active) -> openRoutineLibrary(routine, active) } ?: return false
            place.startsWith(PLACE_ROUTINE) ->
                routineFor(place.removePrefix(PLACE_ROUTINE))?.let { (routine, active) -> showRoutine(routine, active = active) } ?: return false
            place == PLACE_FREE_LIBRARY -> if (restoreFree()) openFreeLibrary() else return false
            place == PLACE_FREE -> if (restoreFree()) showFreeWorkout() else return false
            else -> return false
        }
        return true
    }

    private fun freeRoutine() = WorkoutRoutine("free", "자유운동", "선택 운동", "오늘", freeExercises)

    private fun showFreeWorkout() {
        stopTicker()
        currentScreen = Screen.FREE
        restorablePlace = PLACE_FREE
        updateWearConnectionStatus()
        val reload = { showFreeWorkout() }
        val rows = freeExercises.mapIndexed { index, item ->
            RoutineRowUi(
                key = index,
                name = DisplayLabels.exerciseName(this, item.exercise),
                subtitle = countText(R.plurals.routine_exercise_subtitle, item.sets.workSetCount(), DisplayLabels.muscleLine(this, item.exercise.muscles), item.sets.workSetCount(), if (item.exercise.kind == ExerciseKind.HOLD) getString(R.string.unit_sec_format, item.sets.sumOf { it.targetDurationSeconds ?: 30 }) else countText(R.plurals.count_reps, item.sets.sumOf { it.targetReps })),
                thumbnail = { exerciseAnimationView(item.exercise, 58, compact = true) },
            )
        }
        val actions = RoutineDetailActions(
            back = { onBackPressedDispatcher.onBackPressed() },
            open = { index -> showExercisePreview(freeRoutine(), index) },
            info = { index -> showExerciseInfo(freeExercises[index].exercise, reload) },
            menu = { index -> showExerciseMenu(freeRoutine(), index, null, reload) },
            chains = { freeExercises.chainStates() },
            toggleChain = { index -> freeExercises.toggleSuperset(index) },
            move = { from, to -> freeExercises.add(to, freeExercises.removeAt(from)) },
            moveFinished = { freeExercises.repairSupersets() },
            primary = { startWorkout(freeRoutine()) },
            addExercise = { openFreeLibrary() },
        )
        val body = ComposeView(this).apply {
            setContent {
                RoutineDetailScreen(
                    title = freeWorkoutTitle(this@MainActivity, java.time.LocalDateTime.now()),
                    rows = rows,
                    primaryLabel = if (freeExercises.isNotEmpty()) getString(R.string.workout_start) else null,
                    primaryIcon = KIcon.Play,
                    showHandle = false,
                    actions = actions,
                    preparationContent = { RoutinePreparation(freeRoutine()) },
                    addFilled = freeExercises.isEmpty(),
                )
            }
        }
        showDetail(body, null)
    }

    /**
     * [onSelect] returns whether the exercise was added; a refused save already told the user why. [inWorkout] is what the
     * tiles mark as added, and [state] where the user was when the screen opens again after an exercise's info.
     * [onRemove] and [visit] are for [LibraryPicks].
     */
    private fun openLibrary(
        onSelect: (ExerciseDefinition) -> Boolean, onReturn: () -> Unit, inWorkout: () -> List<RoutineExercise>, place: String? = null,
        state: LibraryState = LibraryState(), onRemove: (Int) -> Unit, visit: MutableSet<String> = mutableSetOf(),
    ) {
        stopTicker()
        currentScreen = Screen.LIBRARY
        restorablePlace = place
        returnFromLibrary = onReturn
        val done = LibraryHistory.from(history, java.time.LocalDate.now().toEpochDay())
        val picks = LibraryPicks(inWorkout, onSelect, onRemove, visit).also { libraryPicks = it }
        showStandalone(ComposeView(this).apply {
            setContent {
                var added by remember { mutableStateOf(picks.added()) }
                var removable by remember { mutableStateOf(picks.removable()) }
                val favoriteStore = remember { FavoriteExercises(this@MainActivity) }
                var favoriteIds by remember { mutableStateOf(favoriteStore.all()) }
                LibraryScreen(
                    catalog = WorkoutData.catalog,
                    actions = LibraryActions(
                        back = onReturn,
                        custom = { showCustomExerciseDialog(onSelect, onReturn) },
                        add = { picks.toggle(it); added = picks.added(); removable = picks.removable() },
                        info = { row ->
                            // Start with the one he does; the others are one tap away on the info screen.
                            val first = row.minByOrNull { (_, e) -> done.recent.indexOf(e.id).let { if (it < 0) Int.MAX_VALUE else it } }
                            if (first != null) showExerciseInfo(first.second, row) { openLibrary(onSelect, onReturn, inWorkout, place, state, onRemove, visit) }
                        },
                    ),
                    history = done, added = added, removable = removable,
                    favorites = FavoriteUi(favoriteIds) { id -> favoriteIds = favoriteStore.toggle(id) },
                    state = state,
                ) { exerciseAnimationView(it, 56, compact = true) }
            }
        })
    }

    private fun persistLastWorkoutResult(result: WorkoutResultUi) =
        WorkoutRecordCoordinator.persistLastWorkoutResult(this, result)

    private fun restoreLastWorkoutResult(): WorkoutResultUi? =
        WorkoutRecordCoordinator.restoreLastWorkoutResult(this)

    private fun showRecords() {
        visibleWorkoutResultSessionId = null
        carryChoiceSessionId = null
        stopTicker()
        currentTab = RootTab.RECORDS
        currentScreen = Screen.ROOT
        val actions = RecordsActions(
            openResult = { showWorkoutResult(lastWorkoutResult) },
            openRecord = { record -> openRecordResult(record) },
            monthChanged = { recordMonth = it },
            recordMenu = { record -> showRecordMenu(record) { showRecords() } },
            deleteRecords = { list, all -> confirmDeleteRecords(list, all) { showRecords() } },
        )
        val title = lastWorkoutResult?.title
        showScaffold(ComposeView(this).apply {
            setContent { RecordsScreen(workoutRecords(), recordMonth, title, actions) }
        }, null, RootTab.RECORDS)
    }

    private fun hydrateResultAnalyses(result: WorkoutResultUi) =
        WorkoutRecordCoordinator.hydrateResultAnalyses(this, result)

    private fun loadFinishedWorkoutResult(sessionId: String): WorkoutResultUi? =
        WorkoutRecordCoordinator.loadFinishedWorkoutResult(this, sessionId)

    private fun resultFromEvidence(saved: FinishedWorkoutStore.Evidence): WorkoutResultUi =
        WorkoutRecordCoordinator.resultFromEvidence(this, saved)

    private fun openRecordResult(record: WorkoutRecord) {
        val result = runCatching { loadRecordResult(record) }.getOrNull()
        if (result == null) {
            Toast.makeText(this, getString(R.string.record_detail_missing), Toast.LENGTH_SHORT).show()
            return
        }
        showWorkoutResult(result)
    }

    /** The saved session behind a record row; pre-session logs fall back to that day's session. */
    private fun recordEvidence(record: WorkoutRecord): FinishedWorkoutStore.Evidence? =
        WorkoutRecordCoordinator.recordEvidence(this, record)

    /** Saves only this workout's raw watch sensor captures as one ZIP, same layout as the full export. */
    private fun exportSessionSensorLogs(sessionId: String?, title: String) {
        val count = WorkoutRecordCoordinator.sessionSensorCaptureCount(this, sessionId)
        if (sessionId == null || count == 0) {
            Toast.makeText(this, getString(R.string.record_sensor_missing), Toast.LENGTH_SHORT).show()
            return
        }
        sensorExportSessionId = sessionId
        saveSessionSensorLogs.launch(WorkoutRecordCoordinator.sensorExportFileName(title))
    }

    /** A record row opens the same result screen as the newest workout. */
    private fun loadRecordResult(record: WorkoutRecord): WorkoutResultUi? {
        val evidence = recordEvidence(record) ?: return null
        return resultFromEvidence(evidence)
    }

    /** Three-dot menu of a finished record in the records list. */
    private fun showRecordMenu(record: WorkoutRecord, afterChange: () -> Unit) {
        showSheet { dismiss ->
            RecordMenuSheet(
                "${DisplayLabels.title(this, record.title)} · ${record.date.replace("-", ".")}",
                listOf(RecordMenuItem(getString(R.string.record_start)), RecordMenuItem(getString(R.string.record_make_routine)), RecordMenuItem(getString(R.string.record_edit)), RecordMenuItem(getString(R.string.record_export_sensors)), RecordMenuItem(getString(R.string.record_delete), destructive = true)),
            ) { index ->
                dismiss()
                when (index) {
                    0 -> startWorkoutFromRecord(record)
                    1 -> createRoutineFromRecord(record)
                    2 -> showRecordEditor(record, afterChange)
                    3 -> exportSessionSensorLogs(recordEvidence(record)?.snapshot?.sessionId, record.title)
                    else -> confirmDeleteRecord(record, afterChange)
                }
            }
        }
    }

    /** Same conversion as getString(R.string.routine_load_record), but saved right away as a new routine and opened. */
    private fun createRoutineFromRecord(record: WorkoutRecord) {
        val evidence = recordEvidence(record)
        if (evidence == null) {
            Toast.makeText(this, getString(R.string.record_sets_missing), Toast.LENGTH_SHORT).show()
            return
        }
        val exercises = routineExercisesFromSnapshot(evidence.snapshot, ::newRoutineExercise)
        if (exercises.isEmpty()) {
            Toast.makeText(this, getString(R.string.record_routine_missing), Toast.LENGTH_SHORT).show()
            return
        }
        val routine = WorkoutRoutine(
            id = "custom_${System.currentTimeMillis()}",
            name = record.title,
            muscles = exercises.map { it.exercise.muscles }.distinct().joinToString("·"),
            lastPerformed = "기록 없음",
            exercises = exercises.toMutableList(),
        )
        if (!saveRoutineLibrary(routines + routine)) return
        routines += routine
        selectedRoutine = routine
        Toast.makeText(this, getString(R.string.record_routine_created), Toast.LENGTH_SHORT).show()
        showRoutine(routine)
    }

    private fun startWorkoutFromRecord(record: WorkoutRecord) {
        val evidence = recordEvidence(record)
        if (evidence == null) {
            Toast.makeText(this, getString(R.string.record_sets_missing), Toast.LENGTH_SHORT).show()
            return
        }
        val exercises = routineExercisesFromSnapshot(evidence.snapshot, ::newRoutineExercise)
        if (exercises.isEmpty()) {
            Toast.makeText(this, getString(R.string.record_workout_missing), Toast.LENGTH_SHORT).show()
            return
        }
        val muscles = exercises.map { it.exercise.muscles }.distinct().joinToString("·")
        startWorkout(WorkoutRoutine("record:${evidence.snapshot.sessionId}", record.title, muscles, "오늘", exercises.toMutableList()))
    }

    private fun showRecordEditor(record: WorkoutRecord, afterChange: () -> Unit) {
        val evidence = recordEvidence(record)
        if (evidence == null) {
            Toast.makeText(this, getString(R.string.record_sets_missing), Toast.LENGTH_SHORT).show()
            return
        }
        val draft = WorkoutRecordCoordinator.buildRecordEditDraft(this, evidence)
        if (draft == null) {
            Toast.makeText(this, getString(R.string.record_no_editable_sets), Toast.LENGTH_SHORT).show()
            return
        }
        showSheet { dismiss ->
            RecordEditSheet(getString(R.string.record_edit), draft.rows, draft.note, onCancel = dismiss, onSave = {
                val edits = dev.kyungmin.watchcoach.phone.ui.recordEdits(draft.rows)
                if (edits == null) {
                    Toast.makeText(this, getString(R.string.record_invalid_input), Toast.LENGTH_SHORT).show()
                    return@RecordEditSheet
                }
                dismiss()
                if (edits.isEmpty()) return@RecordEditSheet
                val saved = runCatching { FinishedWorkoutStore(this).editSets(draft.sessionId, edits) }
                    .onFailure { Log.w(EVENT_TAG, "record edit cleanup deferred", it) }.getOrDefault(false)
                if (saved) {
                    historyCache = null
                    Toast.makeText(this, getString(R.string.record_edit_done), Toast.LENGTH_SHORT).show()
                    afterChange()
                } else {
                    Toast.makeText(this, getString(R.string.record_edit_failed), Toast.LENGTH_SHORT).show()
                }
            })
        }
    }

    internal data class RecordDeletion(val sessionIds: Set<String>, val days: Map<String, Set<Long>>, val failed: Int)

    private fun deleteRecordsNow(records: List<WorkoutRecord>, activeSessionId: String?): RecordDeletion =
        deleteRecordsNow(records, activeSessionId, deleteRaw = false)

    private fun deleteRecordsNow(records: List<WorkoutRecord>, activeSessionId: String?, deleteRaw: Boolean): RecordDeletion =
        WorkoutRecordCoordinator.deleteRecordsNow(this, workoutLogStore, records, activeSessionId, deleteRaw)

    private fun deleteConfirmedRecords(records: List<WorkoutRecord>, single: Boolean, deleteRaw: Boolean, afterChange: () -> Unit) {
        val activeSessionId = activeWorkout?.sessionId
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { deleteRecordsNow(records, activeSessionId, deleteRaw) }
                    .onFailure { Log.w(EVENT_TAG, "record delete cleanup deferred", it) }
                    .getOrElse { RecordDeletion(emptySet(), emptyMap(), records.size) }
            }
            if (lastWorkoutResult?.sessionId in outcome.sessionIds) {
                lastWorkoutResult = null
                WorkoutRecordCoordinator.clearLastWorkoutResult(this@MainActivity)
            }
            historyCache = null
            afterRecordsDeleted(outcome.days)
            val message = WorkoutRecordCoordinator.deleteToastMessage(this@MainActivity, single, records.size, outcome.failed)
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            afterChange()
        }
    }

    /**
     * After records were deleted: a routine whose last workout was one of them shows its newest remaining workout
     * (or "기록 없음") instead of a day that no longer has a record, and the watch's idle summary drops them too.
     */
    private fun afterRecordsDeleted(removedDays: Map<String, Set<Long>>) {
        WatchOverviewPublisher.publish(this)
        DeletedWorkoutData.removePendingInBackground(this)
        val candidate = WorkoutRecordCoordinator.refreshRoutinesAfterRecordDelete(this, routines, removedDays) ?: return
        if (saveRoutineLibrary(candidate)) candidate.forEachIndexed { index, routine -> routines[index] = routine }
    }

    private fun confirmDeleteRecords(records: List<WorkoutRecord>, all: Boolean, afterChange: () -> Unit) {
        if (records.isEmpty()) return
        showDeleteRecordsDialog(
            records = records,
            single = false,
            title = if (all) getString(R.string.record_delete_all_confirm) else getString(R.string.record_delete_some_confirm, records.size),
            message = (if (all) getString(R.string.record_delete_all_notice, records.size) else "") +
                getString(R.string.record_delete_notice),
            afterChange = afterChange,
        )
    }

    private fun confirmDeleteRecord(record: WorkoutRecord, afterChange: () -> Unit) {
        showDeleteRecordsDialog(
            records = listOf(record),
            single = true,
            title = getString(R.string.record_delete_confirm),
            message = getString(R.string.record_delete_notice),
            afterChange = afterChange,
        )
    }

    private fun showDeleteRecordsDialog(
        records: List<WorkoutRecord>,
        single: Boolean,
        title: String,
        message: String,
        afterChange: () -> Unit,
    ) {
        val activeSessionId = activeWorkout?.sessionId
        val targetSessions = records.mapNotNull { it.sessionId }.filter { it != activeSessionId }.toSet()
        lifecycleScope.launch {
            val rawSummary = withContext(Dispatchers.IO) {
                runCatching { DeletedWorkoutData(applicationContext).inspectRawCaptures(targetSessions) }
                    .getOrDefault(RawCaptureDeletionSummary())
            }
            if (isFinishing || isDestroyed) return@launch
            showPopup { dismiss ->
                DeleteRecordsDialog(
                    title = title,
                    message = message,
                    rawSummary = rawSummary,
                    negative = getString(R.string.action_cancel),
                    positive = getString(R.string.action_delete),
                    dismiss = dismiss,
                ) { deleteRaw ->
                    deleteConfirmedRecords(records, single = single, deleteRaw = deleteRaw, afterChange = afterChange)
                }
            }
        }
    }

    private fun showRequestedWorkoutResult(request: Intent?): Boolean {
        if (request == null || !WorkoutResultIntent.isRequest(request)) return false
        WorkoutResultIntent.requestKey(request)?.let(handledResultRequests::add)
        // Consume this navigation request so leaving the result does not reopen it on recreation.
        setIntent(Intent(request).apply { action = Intent.ACTION_MAIN; data = null; removeExtra(WorkoutResultIntent.EXTRA_SESSION_ID) })
        val id = WorkoutResultIntent.sessionId(request)
        val result = id?.let { runCatching { loadFinishedWorkoutResult(it) }.getOrNull() }
        if (result == null) {
            Toast.makeText(this, getString(R.string.record_result_missing), Toast.LENGTH_LONG).show()
            return false
        }
        overlays.dismiss()
        showWorkoutResult(result)
        return true
    }

    private fun refreshVisibleWorkoutResult() {
        if (currentScreen != Screen.ROOT || currentTab != RootTab.RECORDS) return
        val id = visibleWorkoutResultSessionId ?: return
        val result = loadFinishedWorkoutResult(id) ?: lastWorkoutResult?.takeIf { it.sessionId == id }
        if (result != null) showWorkoutResult(result)
    }

    private fun showWorkoutResult(result: WorkoutResultUi?) {
        if (result == null) return showRecords()
        hydrateResultAnalyses(result)
        if (lastWorkoutResult?.sessionId == result.sessionId) {
            lastWorkoutResult = result
            lastWorkoutRecords = WorkoutRecordCoordinator.loadLastWorkoutRecords(this, result.sessionId)
        }
        if (lastWorkoutResult?.sessionId == result.sessionId) persistLastWorkoutResult(result)
        stopTicker()
        currentTab = RootTab.RECORDS
        currentScreen = Screen.ROOT
        val sections = WorkoutRecordCoordinator.buildResultSections(this, result)
        val ui = ResultUi(
            title = DisplayLabels.title(this, result.title),
            subtitle = countText(R.plurals.records_duration_sets, result.completedSets, result.durationMinutes, result.completedSets),
            sections = sections,
            records = if (lastWorkoutResult?.sessionId == result.sessionId) lastWorkoutRecords else emptyList(),
            footnote = getString(R.string.record_rep_time_note),
            sessionId = result.sessionId,
            carryOver = if (carryChoiceSessionId == result.sessionId) CarryOverStore(this).carries(result.sessionId) else null,
            onCarryChange = { carry ->
                CarryOverStore(this).setCarry(result.sessionId, carry).also { saved ->
                    if (saved) { carryHistoryCache = null; applyCarryChoice(result.sessionId, carry) }
                    else Toast.makeText(this, getString(R.string.record_carry_save_failed), Toast.LENGTH_SHORT).show()
                }
            },
        )
        showStandalone(ComposeView(this).apply {
            setContent {
                WorkoutResultScreen(
                    ui, back = { carryChoiceSessionId = null; onBackPressedDispatcher.onBackPressed() }, toRecords = { recordMonth = YearMonth.now(); showRecords() },
                    onMenu = {
                        val record = workoutRecords().firstOrNull { it.sessionId == result.sessionId }
                            ?: WorkoutRecord(LocalDate.now().toString(), result.title, result.durationMinutes, result.completedSets, 0.0, result.sessionId)
                        showSheet { dismiss ->
                            RecordMenuSheet(result.title, listOf(RecordMenuItem(getString(R.string.record_edit_action)), RecordMenuItem(getString(R.string.record_export_sensors)))) { index ->
                                dismiss()
                                if (index == 1) exportSessionSensorLogs(result.sessionId, result.title)
                                else showRecordEditor(record) {
                                    showWorkoutResult(loadFinishedWorkoutResult(result.sessionId))
                                }
                            }
                        }
                    },
                )
            }
        })
        visibleWorkoutResultSessionId = result.sessionId
    }

    private fun showStats() {
        stopTicker()
        currentTab = RootTab.STATS
        currentScreen = Screen.ROOT
        showScaffold(ComposeView(this).apply { val stats = statsUi()
            setContent { StatsScreen(stats) } }, null, RootTab.STATS)
    }

    private fun startOrStopCalibration() {
        val session = calibrationSessionId
        if (session != null) {
            if (calibrationStopRequested) return
            calibrationStopRequested = true
            calibrationButtonOverride.value = CalibrationButtonUi(lab("보정 원본 저장 중…", "Saving calibration raw data…"), false)
            sendWear(WearSync.PATH_COMMAND, WearSync.command("STOP", session, "", 0, 0))
            Toast.makeText(this, lab("워치 센서 기록 저장 중", "Saving watch sensor data"), Toast.LENGTH_LONG).show()
            scheduleCalibrationSaveTimeout(session)
            return
        }

        if (activeWorkout != null || sessionStore.loadActive().getOrNull() != null) {
            Toast.makeText(this, lab("진행 중인 운동을 종료한 뒤 함께 촬영해 주세요", "Finish the running workout before recording together"), Toast.LENGTH_LONG).show()
            return
        }
        val selected = calibrationExercises().firstOrNull { it.id == selectedCalibrationExerciseId } ?: return
        startActivity(Intent(this, CalibrationCameraActivity::class.java).putExtra("exerciseId", selected.id).putExtra("exerciseName", selected.name))
    }

    private fun scheduleCalibrationSaveTimeout(sessionId: String) {
        cancelCalibrationSaveTimeout()
        val timeout = Runnable {
            if (calibrationSessionId != sessionId || !calibrationStopRequested) return@Runnable
            calibrationSessionId = null
            activeCalibrationExerciseId = null
            calibrationStopRequested = false
            calibrationButtonOverride.value = CalibrationButtonUi(lab("보정 전송 지연 · 다시 시작", "Calibration transfer delayed · start again"), true, textAmber = true)
            Toast.makeText(this, lab("20초 동안 워치 기록을 받지 못했습니다 · 연결을 확인하고 다시 보정해 주세요", "No watch data for 20 s · check the connection and calibrate again"), Toast.LENGTH_LONG).show()
        }
        calibrationSaveTimeoutTask = timeout
        handler.postDelayed(timeout, CALIBRATION_SAVE_TIMEOUT_MS)
    }

    private fun cancelCalibrationSaveTimeout() {
        calibrationSaveTimeoutTask?.let(handler::removeCallbacks)
        calibrationSaveTimeoutTask = null
    }

    private fun calibrationExercises(): List<ExerciseDefinition> =
        ActiveWorkoutUiPresenter.calibrationExercises()

    private fun showCalibration() {
        stopTicker()
        currentTab = RootTab.CALIBRATION
        currentScreen = Screen.ROOT
        val selectable = calibrationExercises()
        val ui = ActiveWorkoutUiPresenter.buildCalibrationUi(this, selectable)
        val actions = CalibrationActions(
            toggle = ::startOrStopCalibration,
            deleteProfile = { id ->
                selectable.firstOrNull { it.id == id }
                    ?.takeIf { ActiveWorkoutUiPresenter.hasPersonalProfile(this, id) }
                    ?.let { confirmDeletePersonalProfile(it.id, it.name) }
            },
            openSensorView = ::showSensorView,
            openCaptureReview = { startActivity(Intent(this, CalibrationResultActivity::class.java)) },
            select = { id ->
                if (calibrationSessionId == null && id in ui.selectableIds) {
                    selectedCalibrationExerciseId = id
                    startOrStopCalibration()
                }
            },
        )
        showScaffold(ComposeView(this).apply {
            setContent {
                CalibrationScreen(
                    ui = ui,
                    sessionActive = { calibrationSessionId != null },
                    button = {
                        calibrationButtonOverride.value ?: CalibrationButtonUi(
                            if (calibrationStopRequested) lab("보정 원본 저장 중…", "Saving calibration raw data…") else lab("보정 종료·저장", "Stop & save calibration"),
                            !calibrationStopRequested,
                        )
                    },
                    actions = actions,
                    thumbnail = { exerciseAnimationView(it, 56, compact = true) },
                )
            }
        }, null, RootTab.CALIBRATION)
    }

    private fun showSensorView() {
        if (calibrationSessionId != null || activeWorkout != null || sessionStore.loadActive().getOrNull() != null) {
            Toast.makeText(this, lab("운동이나 보정을 종료한 뒤 센서 화면을 열어 주세요", "Finish the workout or calibration before opening sensors"), Toast.LENGTH_LONG).show()
            return
        }
        startActivity(Intent(this, ProbeActivity::class.java))
    }

    private fun confirmDeletePersonalProfile(exerciseId: String, exerciseName: String) {
        showPopup { dismiss ->
            ConfirmDialog(
                title = lab("보정된 기록 삭제", "Delete calibration record"),
                message = lab("$exerciseName 보정 기록을 폰과 워치에서 삭제할까요?\n", "Delete the $exerciseName calibration record from phone and watch?\n") +
                    lab("삭제하면 이 운동은 일반 기준으로 측정됩니다.", "This exercise will then use the general model."),
                negative = lab("취소", "Cancel"),
                positive = lab("삭제", "Delete"),
                dismiss = dismiss,
            ) {
                val prefs = getSharedPreferences("wear-sync", MODE_PRIVATE)
                prefs.edit()
                    .remove("personalProfile:$exerciseId")
                    .remove("calibration:$exerciseId:status")
                    .remove("calibration:$exerciseId:rawSavedAt")
                    .remove("calibration:$exerciseId:completedAt")
                    .remove("calibration:$exerciseId:error")
                    .apply()
                sendWear(WearSync.PATH_PERSONAL_PROFILE_DELETE, exerciseId)
                Toast.makeText(this, lab("$exerciseName 보정 기록 삭제 완료", "$exerciseName calibration record deleted"), Toast.LENGTH_LONG).show()
                showCalibration()
            }
        }
    }

    private fun showSheet(content: @Composable (dismiss: () -> Unit) -> Unit) = overlays.show(Overlay(true, content))

    private fun showPopup(content: @Composable (dismiss: () -> Unit) -> Unit) = overlays.show(Overlay(false, content))

    private fun showMenu() {
        stopTicker()
        currentTab = RootTab.MENU
        currentScreen = Screen.ROOT
        val actions = MenuActions(
            checkUpdate = { report ->
                otaCoordinator.checkBoth()
                val state = otaCoordinator.ui()
                report(UpdateUi(state.message, state.readyToInstall, state.busy, state.card))
            },
            install = { otaCoordinator.installBoth(this) },
            openSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
            observeUpdate = { report -> otaCoordinator.observe { state -> report(UpdateUi(state.message, state.readyToInstall, state.busy, state.card)) } },
        )
        showScaffold(ComposeView(this).apply {
            setContent {
                val wearing = if (activeWorkout != null) WorkoutWearingStore(this@MainActivity).selection(activeWorkout!!.sessionId).getOrNull()
                    else defaultWorkoutWearing
                MenuScreen(BuildConfig.VERSION_NAME, actions, wearing, pendingUpdateNotice) {
                    otaCoordinator.store.clearNotice(); pendingUpdateNotice = null
                }
            }
        }, null, RootTab.MENU)
    }

    @Composable
    private fun RoutinePreparation(routine: WorkoutRoutine) {
        WorkoutPreparationPanel(
            wearing = defaultWorkoutWearing,
            connection = preparationConnection, wearingReadFailed = workoutWearingReadFailed,
            openProfile = { startActivity(Intent(this, WorkoutProfileActivity::class.java)) },
        )
    }

    private fun startWorkout(
        routine: WorkoutRoutine,
        startExerciseIndex: Int = 0,
        startSetIndex: Int = 0,
        onStarted: ((ActiveWorkout) -> Unit)? = null,
    ) {
        if (calibrationSessionId != null) {
            Toast.makeText(this, getString(R.string.workout_stop_calibration_first), Toast.LENGTH_LONG).show()
            return
        }
        if (routine.exercises.isEmpty() || routine.exercises.all { it.sets.isEmpty() }) {
            Toast.makeText(this, getString(R.string.workout_add_first), Toast.LENGTH_SHORT).show()
            return
        }
        if (sessionStore.loadActive().getOrNull() != null) {
            activeWorkout = restoreActiveWorkout()
            if (activeWorkout != null) showActiveWorkout()
            return
        }
        prefillProgression(routine)
        val wearing = runCatching {
            val settings = WorkoutWearingStore(this)
            WorkoutPreparation.selection(settings.defaultSelection().getOrThrow(),
                routine.exercises.map { it.exercise.id }, settings.preparationAnswers().getOrThrow())
        }.getOrElse {
            Toast.makeText(this, getString(R.string.workout_wearing_load_failed), Toast.LENGTH_LONG).show()
            return
        }
        val previewPounds = previewWorkout?.takeIf { it.routine === routine }?.poundExercises.orEmpty().toSet()
        previewWorkout = null
        val safeExerciseIndex = startExerciseIndex.coerceIn(
            0,
            routine.exercises.lastIndex.coerceAtLeast(0),
        )
        val safeSetIndex = startSetIndex.coerceIn(
            0,
            routine.exercises.getOrNull(safeExerciseIndex)
                ?.sets?.lastIndex?.coerceAtLeast(0) ?: 0,
        )
        val workout = ActiveWorkout(
            routine = routine.copy(exercises = routine.exercises.map { item ->
                item.copy(sets = item.sets.map { it.copy(completed = false, durationSeconds = null, performedReps = null, repSource = null, unilateral = null, setId = java.util.UUID.randomUUID().toString(), attemptId = java.util.UUID.randomUUID().toString(), identityRequired = true) }.toMutableList())
            }.toMutableList()),
            exerciseIndex = safeExerciseIndex,
            setIndex = safeSetIndex,
        )
        if (ProgressionPlanStore(this).register(workout.sessionId, routine,
                workout.routine.exercises.flatMap { it.sets }.map { it.setId }).isFailure) return
        WorkoutWearingStore(this).beginSession(workout.sessionId, wearing).onFailure {
            Toast.makeText(this, getString(R.string.workout_wearing_save_failed), Toast.LENGTH_LONG).show()
            return
        }
        if (previewPounds.isNotEmpty()) {
            workout.poundExercises += previewPounds
            runCatching { WorkoutUnitStore(this).save(workout.sessionId, workout.poundExercises) }
        }
        activeWorkout = workout
        // Time to get to the machine. Starting by checking off a set needs none: that set is already done.
        val countdown = onStarted == null
        if (countdown) {
            val now = System.currentTimeMillis()
            workout.phase = WorkoutPhase.RESTING
            activeRestStartAtMs = now
            activeRestEndAtMs = now + StartCountdown.SECONDS * 1_000L
            pausedRestRemainingMs = 0L
        }
        if (!persistActiveWorkout(workout)) {
            activeWorkout = restoreActiveWorkout()
            if (activeWorkout != null) showActiveWorkout()
            return
        }
        if (countdown) {
            restCueTracker.onRestState(workout.sessionId, null, workout.phase, false, activeRestEndAtMs, activeRestStartAtMs)
            resyncActiveWorkoutToWatch(workout)
            activeLiveStatus?.text = if (watchUiReady) getString(R.string.workout_watch_app_ready) else getString(R.string.workout_open_watch_app)
            showActiveWorkout()
            return
        }
        val first = workout.routine.exercises.getOrNull(safeExerciseIndex)
        if (first != null) {
            if (watchUiReady) {
                sendWear(WearSync.PATH_COMMAND, PhoneSessionController.command(workoutSnapshot(workout), "START"))
                activeLiveStatus?.text = getString(R.string.workout_watch_app_ready)
            } else {
                activeLiveStatus?.text = getString(R.string.workout_open_watch_app)
                wearLiveStatus?.apply {
                    text = getString(R.string.workout_watch_connecting)
                    setTextColor(amber)
                }
                syncWorkingSet(workout)
            }
        }
        if (onStarted != null) onStarted(workout) else showActiveWorkout()
    }

    private fun prepareRoutineForWatch(routine: WorkoutRoutine) {
        if (calibrationSessionId != null || routine.exercises.none { it.sets.isNotEmpty() }) return
        val prepared = ActiveWorkout(routine = routine.copy(exercises = routine.exercises.map { item ->
            item.copy(sets = item.sets.map { it.copy(completed = false, durationSeconds = null, performedReps = null, repSource = null, unilateral = null,
                setId = java.util.UUID.randomUUID().toString(), attemptId = java.util.UUID.randomUUID().toString(),
                identityRequired = true) }.toMutableList())
        }.toMutableList()))
        if (ProgressionPlanStore(this).register(prepared.sessionId, routine,
                prepared.routine.exercises.flatMap { it.sets }.map { it.setId }).isFailure) return
        val plan = workoutSnapshot(prepared).copy(startedAtMs = 0, restEndAtMs = 0, pausedRestRemainingMs = 0)
        sessionStore.prepareForWatch(plan, System.currentTimeMillis())
            .onSuccess { sendWear(WearSync.PATH_WORKOUT_OFFER, it.encode()) }
            .onFailure { Log.w(EVENT_TAG, "watch routine offer not prepared", it) }
    }

    private fun adjustRestDuration(workout: ActiveWorkout, deltaSeconds: Int, toSeconds: Int? = null) {
        // Rest changes during a rest are one-off; the exercise's saved rest time is edited only from its menu.
        if (activeWorkout === workout) {
            val snapshot = PhoneSessionController(sessionStore, ::sendWear)
                .adjustRest(workout.sessionId, deltaSeconds, System.currentTimeMillis(), toSeconds).getOrNull() ?: return
            applySnapshotToWorkout(workout, snapshot)
        }
        bumpWorkoutUi()
    }

    private fun resyncActiveWorkoutToWatch(workout: ActiveWorkout) {
        // Resynchronize from the committed session, including paused rest.
        PhoneSessionController(SessionStore(this), ::sendWear).resync()
            .onFailure { Log.e(EVENT_TAG, "active watch resync failed", it) }
        activeLiveStatus?.apply {
            text = getString(R.string.workout_watch_resyncing)
            tag = WATCH_PANEL_CONNECTION
        }
    }

    private fun showActiveWorkout(preview: ActiveWorkout? = null, forceRebuild: Boolean = false) {
        if (preview != null) previewWorkout = preview
        val workout = activeWorkout ?: previewWorkout ?: return showHome()
        if (workout.exerciseIndex >= workout.routine.exercises.size) {
            // Its last rest ran out while another screen was up: opening it closes it.
            if (activeWorkout === workout) finishWorkout()
            return
        }
        val reuse = currentScreen == Screen.ACTIVE &&
            workoutComposeView?.parent === root &&
            workoutComposeWorkout === workout
        if (reuse) {
            // Same screen: re-render in place so only what changed animates.
            bumpWorkoutUi()
        } else {
            stopTicker()
            currentScreen = Screen.ACTIVE
            workoutComposeWorkout = workout
            val (liveTitle, liveTelemetry) = buildLivePanel(workout)
            val composeView = ComposeView(this).apply {
                setContent {
                    workoutVersion.intValue
                    val current = workoutComposeWorkout ?: return@setContent
                    val model = buildWorkoutModel(current)
                    ActiveWorkoutScreen(
                        model = model,
                        actions = workoutActions,
                        liveTitle = liveTitle,
                        liveTelemetry = liveTelemetry,
                        has3DModel = { id -> Exercise3DView.has(this@MainActivity, id) },
                        animationView = { index ->
                            current.routine.exercises.getOrNull(index)?.let {
                                workoutViewer(it.exercise, model.exercises.getOrNull(index)?.viewerLoadKg)
                            }
                                ?: android.view.View(this@MainActivity)
                        },
                    )
                }
            }
            workoutComposeView = composeView
            navVisible.value = false
            root.removeAllViews()
            root.addView(composeView, FrameLayout.LayoutParams(-1, -1))
            updateWearConnectionStatus()
        }
        val isPreview = activeWorkout == null
        if (isPreview || ticker != null) return
        ticker = object : Runnable {
            override fun run() {
                try {
                    if (activeWorkout !== workout || currentScreen != Screen.ACTIVE) {
                        ticker = null
                        return
                    }
                    val now = System.currentTimeMillis()
                    if (activeRestEndAtMs > 0L) {
                        val leftMs = activeRestEndAtMs - now
                        restCue(leftMs)
                        showNextExerciseMidRest(workout)
                        if (leftMs <= 0L) {
                            restCue(0L)
                            // PhoneWorkoutService advances the durable session, even without this screen.
                        }
                    }
                    handler.postDelayed(this, restCueTracker.nextDelayMs(now, activeRestEndAtMs, nextMidRestAtMs(workout)))
                } catch (error: Exception) {
                    reportWorkoutUiError("active_ticker", error)
                    ticker = null
                }
            }
        }.also { handler.post(it) }
    }

    private fun bumpWorkoutUi() {
        workoutVersion.intValue++
    }

    /** Only workout edits and position changes save state and update the watch. */
    private fun saveWorkoutChanges(workout: ActiveWorkout, forceRebuild: Boolean = false): Boolean {
        val prepared = runCatching {
            workoutSnapshot(workout) // Validate before any library write as well.
            if (routines.any { it === workout.routine }) check(saveRoutineLibrary())
        }.onFailure { Log.e(EVENT_TAG, "workout edit validation or library save failed", it) }.isSuccess
        if (!prepared) {
            finishWorkoutEdit(workout, false)
            return false
        }
        if (activeWorkout === workout) {
            if (!persistActiveWorkout(workout)) return false
            if (workout.exerciseIndex >= workout.routine.exercises.size) {
                finishWorkout()
                return true
            }
            syncWorkingSet(workout)
        } else {
            finishWorkoutEdit(workout, true)
        }
        showActiveWorkout(forceRebuild = forceRebuild)
        return true
    }

    private fun syncWorkingSet(workout: ActiveWorkout) {
        if (activeWorkout === workout && !workout.paused && workout.phase == WorkoutPhase.WORKING && activeRestEndAtMs <= 0L) {
            if (workout.routine.exercises.getOrNull(workout.exerciseIndex)?.sets?.getOrNull(workout.setIndex)?.unilateral?.holdsRest == true) {
                resyncActiveWorkoutToWatch(workout)
                return
            }
            sendWear(WearSync.PATH_COMMAND, PhoneSessionController.command(workoutSnapshot(workout), "SET"))
        } else if (activeWorkout === workout && workout.paused && pausedRestRemainingMs <= 0L) {
            resyncActiveWorkoutToWatch(workout) // A paused set can be swapped for another one too.
        }
    }

    private var otherSideAskedKey: String? = null
    private var otherSideSheet: Overlay? = null

    private fun dismissOtherSideSheet() {
        if (otherSideSheet != null && overlays.current === otherSideSheet) overlays.dismiss()
        otherSideSheet = null
    }

    /** Legacy AWAITING snapshots only. New completions apply the global preference atomically in SessionStore. */
    private fun askOtherSide(snapshot: WorkoutSnapshot) {
        val set = snapshot.plannedSets.firstOrNull {
            !it.completed && it.unilateral?.stage == dev.kyungmin.watchcoach.core.UnilateralStage.AWAITING_OTHER_SIDE
        }
        if (set == null) { otherSideAskedKey = null; dismissOtherSideSheet(); return }
        val key = "${snapshot.sessionId}|${set.setId}|${set.attemptId}"
        if (key == otherSideAskedKey) return
        otherSideAskedKey = key
        dismissOtherSideSheet()
        val sheet = Overlay(true) { dismiss ->
            val measure = getString(R.string.workout_measure_side, CoreLocalizedLabels.otherSideName(this, set.exerciseId))
            ChoiceSheet(measure, listOf("start" to measure, "rest" to getString(R.string.notif_break_rest))) { value ->
                dismiss()
                chooseOtherSide(snapshot.sessionId, set.setId, set.attemptId, value)
            }
        }
        otherSideSheet = sheet
        overlays.show(sheet)
    }

    private fun chooseOtherSide(sessionId: String, setId: String, attemptId: String, value: String) {
        dismissOtherSideSheet()
        val latest = sessionStore.loadActive().getOrNull()
        val set = latest?.takeIf { it.sessionId == sessionId }?.plannedSets?.singleOrNull {
            it.setId == setId && it.attemptId == attemptId
        }
        if (latest == null || set == null || set.completed ||
            set.unilateral?.stage != dev.kyungmin.watchcoach.core.UnilateralStage.AWAITING_OTHER_SIDE ||
            latest.paused || latest.phase != WorkoutPhase.WORKING) {
            Toast.makeText(this, getString(R.string.workout_state_changed), Toast.LENGTH_SHORT).show()
            refreshActiveSession()
            return
        }
        val action = if (value == "start") dev.kyungmin.watchcoach.core.UnilateralAction.START_OTHER_SIDE
            else dev.kyungmin.watchcoach.core.UnilateralAction.FINISH_WATCH_SIDE_ONLY
        PhoneSessionController(sessionStore, ::sendWear)
            .unilateralAction(sessionId, setId, attemptId, action, System.currentTimeMillis())
            .onSuccess {
                if (it.ack.status != dev.kyungmin.watchcoach.core.WatchWorkoutControlStatus.APPLIED)
                    Toast.makeText(this, getString(R.string.workout_state_changed), Toast.LENGTH_SHORT).show()
            }.onFailure {
                Log.e(EVENT_TAG, "other side choice failed", it)
                Toast.makeText(this, getString(R.string.workout_apply_choice_failed_state), Toast.LENGTH_SHORT).show()
            }
        refreshActiveSession()
    }

    private fun refreshActiveSession() {
        if (activeWorkout == null) {
            activeWorkout = restoreActiveWorkout() ?: return
            previewWorkout = null
        }
        val workout = activeWorkout ?: return
        val snapshot = sessionStore.loadActive().getOrElse {
            Log.e(EVENT_TAG, "active session refresh failed", it)
            return
        } ?: return
        if (snapshot.sessionId != workout.sessionId) return
        // A commit that arrives while a set is being edited keeps its own fields; the typed ones stay on screen unsaved.
        val base = pendingWorkoutBase?.takeIf { pendingWorkoutRollback?.first === workout }
        val edited = base?.let { runCatching { workoutSnapshot(workout) }.getOrNull() }
        applySnapshotToWorkout(workout, snapshot)
        if (base != null && edited != null) {
            // The edit now starts from the committed state, so a refused save also returns there.
            pendingWorkoutRollback = null
            beginWorkoutEdit(workout)
            applySnapshotToWorkout(workout, reapplyUnsavedSetEdits(snapshot, base, edited))
        }
        workout.analyses.clear()
        workout.analyses.putAll(SetAnalysisStore(this).loadForSession(workout.sessionId))
        lastCompletedLiveKey = snapshot.lastCompletedSetKey
        askOtherSide(snapshot)
        if ((snapshot.exerciseIndex >= workout.routine.exercises.size || noSetLeft(snapshot)) &&
            (currentScreen in setOf(Screen.ACTIVE, Screen.REST) || currentScreen == Screen.ROOT && currentTab == RootTab.HOME)) {
            finishWorkout()
            return
        }
        if (currentScreen == Screen.ACTIVE || currentScreen == Screen.REST) showActiveWorkout()
        else if (currentScreen == Screen.ROUTINE && selectedRoutine?.id == workout.routine.id) {
            showRoutine(workout.routine, active = workout)
        }
        else if (currentScreen == Screen.ROOT && currentTab == RootTab.HOME) showHome()
    }

    private var midRestStartAtMs = 0L
    private var midRestTotalMs = 0L
    private var midRestShown = false

    /** The next exercise of the running group, when the rest now running leads there. */
    private fun supersetPageAhead(workout: ActiveWorkout): Int? {
        val group = workout.routine.exercises.getOrNull(workout.exerciseIndex)?.sets?.lastOrNull()?.superset ?: return null
        return nextWorkoutTarget(workout)?.takeIf { it.superset == group && it.exerciseIndex != workout.exerciseIndex }?.exerciseIndex
    }

    /**
     * In a superset the page moves to the next exercise as soon as the rest starts.
     * After an exercise's last set, the page moves to the next exercise once half of the rest has passed, so the
     * second half is spent looking at what comes next. Half of the rest as it started: +/- changes do not move it.
     * Once per rest, and never while the user is browsing another page; the rest itself is untouched.
     */
    private fun showNextExerciseMidRest(workout: ActiveWorkout) {
        if (activeRestStartAtMs <= 0L) return
        if (midRestStartAtMs != activeRestStartAtMs) {
            midRestStartAtMs = activeRestStartAtMs
            midRestTotalMs = (activeRestEndAtMs - activeRestStartAtMs).coerceAtLeast(0L)
            midRestShown = false
        }
        if (midRestShown || workout.restingPageIndex != null) return
        val ahead = supersetPageAhead(workout)
        if (ahead == null && System.currentTimeMillis() < activeRestStartAtMs + midRestTotalMs / 2) return
        midRestShown = true
        if (ahead != null) {
            workout.restingPageIndex = ahead
            bumpWorkoutUi()
            return
        }
        val exercises = workout.routine.exercises
        val current = exercises.getOrNull(workout.exerciseIndex) ?: return
        if (current.sets.any { !it.completed }) return
        // After the last one, back to the first that was passed over.
        val next = (exercises.indices.drop(workout.exerciseIndex + 1) + exercises.indices.take(workout.exerciseIndex))
            .firstOrNull { i -> exercises[i].sets.any { !it.completed } } ?: return
        workout.restingPageIndex = next
        bumpWorkoutUi()
    }

    private fun nextMidRestAtMs(workout: ActiveWorkout): Long? {
        if (activeRestStartAtMs <= 0L || activeRestEndAtMs <= 0L || midRestShown || workout.restingPageIndex != null) return null
        val total = if (midRestStartAtMs == activeRestStartAtMs) midRestTotalMs
            else (activeRestEndAtMs - activeRestStartAtMs).coerceAtLeast(0L)
        if (total <= 0L) return null
        return activeRestStartAtMs + total / 2L
    }

    /** 3·2·1 short cues and a longer one at zero, once each per rest. */
    private fun restCue(leftMs: Long) {
        val second = restCueTracker.tick(leftMs, activeRestEndAtMs > 0L) ?: return
        playRestCue(second)
    }

    private fun playRestCue(second: Int) {
        val vibrator = getSystemService(android.os.Vibrator::class.java)
        if (second == 0) {
            vibrator?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 180, 90, 260), -1))
            runCatching { restTone.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 220) }
        } else {
            vibrator?.vibrate(android.os.VibrationEffect.createOneShot(60, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            runCatching { restTone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 90) }
        }
    }

    private fun buildLivePanel(workout: ActiveWorkout): Pair<LiveLine, LiveLine> {
        val cached = lastWearLive.takeIf { lastWearLiveSessionId == workout.sessionId }
        val tag = if (cached != null) WATCH_PANEL_TELEMETRY else WATCH_PANEL_CONNECTION
        val title = LiveLine(getString(R.string.workout_watch8_checking), tag)
        cached?.let(title::show)
        val telemetry = LiveLine(cached?.detail ?: getString(R.string.workout_watch_waiting), tag)
        if (cached == null) telemetry.setTextColor(muted)
        activeLiveStatus = telemetry
        wearLiveStatus = title
        return title to telemetry
    }

    private fun effectiveRestSeconds(routineExercise: RoutineExercise, setIndex: Int): Int =
        ActiveWorkoutUiPresenter.effectiveRestSeconds(routineExercise, setIndex)

    private fun usesPounds(workout: ActiveWorkout, exerciseId: String) = exerciseId in workout.poundExercises

    private fun toggleExerciseUnit(workout: ActiveWorkout, exerciseId: String) {
        if (!workout.poundExercises.remove(exerciseId)) workout.poundExercises += exerciseId
        // Survives a recreated screen; otherwise a theme change or the system reclaiming the app flips it back to kg.
        runCatching { WorkoutUnitStore(this).save(workout.sessionId, workout.poundExercises) }
            .onSuccess { if (activeWorkout === workout) resyncActiveWorkoutToWatch(workout) }
            .onFailure { Log.w(EVENT_TAG, "unit choice not saved", it) }
    }

    private fun volumeUnit(workout: ActiveWorkout, exerciseId: String) = if (usesPounds(workout, exerciseId)) POUNDS_PER_KG else 1.0

    /** Remembers what was really done today, so the next session can compare and build on it. */
    private var lastWorkoutRecords: List<RecordUi> = emptyList()

    private fun recordDisplay(name: String, hit: dev.kyungmin.watchcoach.core.RecordHit, pounds: Boolean): RecordUi =
        RecordPresentation.record(this, DisplayLabels.exerciseName(this, hit.exerciseId, name), hit, pounds)

    // Record shown for a few seconds after a set. State is per running session so a restart does not replay it.
    private var recordBannerSession: String? = null
    private var recordBannerKey: String? = null
    private var recordBannerState: RecordBannerUi? = null
    private var recordBannerAtMs = 0L
    private var recordBannerSeq = 0L
    private var recordBase: dev.kyungmin.watchcoach.core.ExerciseHistory? = null
    private val recordTracker = RecordBannerTracker()

    private fun recordBannerFor(workout: ActiveWorkout): RecordBannerUi? {
        if (activeWorkout !== workout) return null
        if (workout.sessionId != recordBannerSession) {
            recordBannerSession = workout.sessionId
            recordBannerKey = workout.lastCompletedSetKey // already done before this screen existed: nothing to announce
            recordBannerState = null
            recordBase = null
            recordTracker.reset()
            return null
        }
        val key = workout.lastCompletedSetKey
        if (key != recordBannerKey) {
            recordBannerKey = key
            if (key != null) runCatching { detectRecordAfterSet(workout, key) }
                .onFailure { Log.w(EVENT_TAG, "record check after set failed", it) }
        }
        return recordBannerState?.takeIf { System.currentTimeMillis() - recordBannerAtMs < RECORD_BANNER_MODEL_MS }
    }

    private fun detectRecordAfterSet(workout: ActiveWorkout, key: String) {
        val exerciseIndex = workout.routine.exercises.withIndex().firstNotNullOfOrNull { (exerciseIndex, exercise) ->
            exercise.sets.withIndex().firstOrNull { (setIndex, set) ->
                set.completed && "${workout.sessionId}:${SetIdentity.key(exercise.exercise.id, setIndex, set.setId, set.attemptId)}" == key
            }?.let { exerciseIndex }
        } ?: return
        val today = java.time.Instant.ofEpochMilli(workout.startedAtMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
        val log = ProgressionPlanStore(this).logs(workoutSnapshot(workout), today, workout.analyses)
            .firstOrNull { it.exerciseIndex == exerciseIndex } ?: return
        if (log.sets.none { it.completed && it.repsEntered }) return
        val base = recordBase ?: FinishedWorkoutStore(this).historyForRecords().also { recordBase = it }
        val hit = recordTracker.pick(PersonalRecords.detect(base, log)) ?: return
        recordBannerState = RecordBannerUi(++recordBannerSeq,
            RecordPresentation.record(this, DisplayLabels.exerciseName(this, workout.routine.exercises[exerciseIndex].exercise), hit,
                usesPounds(workout, workout.routine.exercises[exerciseIndex].exercise.id)))
        recordBannerAtMs = System.currentTimeMillis()
        val snapshot = workoutSnapshot(workout)
        snapshot.plannedSets.firstOrNull { SetIdentity.completionKey(snapshot.sessionId, it) == key }
            ?.takeIf { it.setId.isNotBlank() }?.let { set ->
                sendWear(WearSync.PATH_SET_RECORD,
                    SetRecordCommand.fromHit(snapshot.sessionId, set.setId, set.attemptId, hit).encode())
            }
    }

    /** The finished store writes the record list and the exercise history; the result screen reads the new bests from it. */
    private fun recordWorkoutLog(workout: ActiveWorkout) {
        val snapshot = workoutSnapshot(workout)
        FinishedWorkoutStore(this).finish(snapshot, workout.routine.name,
            WorkoutElapsed.finishMinutes(snapshot, workoutElapsedSeconds(workout) * 1000L), workout.usePounds)
        if (routines.any { it.id == workout.routine.id }) {
            markPerformed(workout)
            carryDayStructure(workout)
        }
        WatchOverviewPublisher.publish(this)
        historyCache = null
    }

    /** The routine's "N일 전" follows saved records only: a workout with nothing done leaves none. */
    private fun markPerformed(workout: ActiveWorkout) {
        val index = routines.indexOfFirst { it.id == workout.routine.id }
        if (index < 0 || !FinishedWorkoutStore(this).has(workout.sessionId)) return
        val performedDay = java.time.Instant.ofEpochMilli(workout.startedAtMs)
            .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
        val updated = routines[index].copy(lastPerformedEpochDay = performedDay)
        val candidate = routines.toMutableList().apply { set(index, updated) }
        if (saveRoutineLibrary(candidate)) routines[index] = updated
    }

    private fun setRoutineExercises(routine: WorkoutRoutine, exercises: List<RoutineExercise>): Boolean {
        val before = routine.exercises.toList()
        routine.exercises.clear(); routine.exercises.addAll(exercises)
        if (saveRoutineLibrary()) return true
        routine.exercises.clear(); routine.exercises.addAll(before)
        return false
    }

    /** "루틴 저장" is on by default: exercises added, removed or reordered during the day become the saved routine. */
    private fun carryDayStructure(workout: ActiveWorkout) {
        val saved = routines.firstOrNull { it.id == workout.routine.id } ?: return
        val day = workout.routine.exercises.toList()
        val carried = RoutineDayStructure.carried(saved.exercises, day) ?: return
        val original = saved.exercises.toList()
        if (setRoutineExercises(saved, carried)) carryDay = CarryDay(workout.sessionId, saved.id, original, day)
    }

    /** The switch on the fresh result: off puts the routine back as it was before the day, on applies the day again. */
    private fun applyCarryChoice(sessionId: String, carry: Boolean) {
        val state = carryDay?.takeIf { it.sessionId == sessionId } ?: return
        val saved = routines.firstOrNull { it.id == state.routineId } ?: return
        val target = if (carry) RoutineDayStructure.carried(saved.exercises, state.day) else state.original
        if (target != null && setRoutineExercises(saved, target)) WatchOverviewPublisher.publish(this)
    }

    private fun statsUi(): StatsUi =
        ActiveWorkoutUiPresenter.buildStatsUi(this, workoutLogStore, { history }, ::statsFigure)

    private var statsFigureView: Exercise3DView? = null

    /** One body-figure WebView for the whole activity: tab switches only move it, so fast switching builds nothing. */
    private fun statsFigure(): Exercise3DView =
        statsFigureView ?: Exercise3DView(this, "", "human_stats.html", keepAlive = true).also { statsFigureView = it }

    private fun newRoutineExercise(exercise: ExerciseDefinition): RoutineExercise =
        ExerciseDefaults.newExercise(exercise, UserProfileStore(this).deviceProfile()?.profile,
            ExerciseHistoryStore(this).loadForCarry().all,
            DefaultRestSetting.seconds(this, ExerciseDefaults.restGroup(exercise)))

    private fun prefillProgression(routine: WorkoutRoutine) {
        carryChoiceSessionId = null   // targets are about to be built from history, so the carry choice is final
        ProgressionPlanStore(this).prefill(routine)
            .onSuccess { if (routines.any { it === routine }) saveRoutineLibrary() }
            .onFailure { Log.e(EVENT_TAG, "progression prefill failed", it) }
    }

    private fun historyUi(item: RoutineExercise, workout: ActiveWorkout, last: ExerciseLog?): HistoryUi? =
        ActiveWorkoutUiPresenter.historyUi(this, item, workout, last)

    /** Replaces the not-yet-started sets of an exercise with what was done last time. */
    private fun loadLastSets(item: RoutineExercise, last: ExerciseLog) =
        RoutineListEditor.loadLastSets(item, last)

    /** The rest after a grouped set and whether a running one is only a move; null leaves it to the exercise's own rest. */
    private fun supersetRest(workout: ActiveWorkout): Pair<Int, Boolean>? {
        if (workout.routine.exercises.none { item -> item.sets.any { it.superset != null } }) return null
        val snapshot = workoutSnapshot(workout)
        val resting = activeRestEndAtMs > 0L || pausedRestRemainingMs > 0L
        val set = if (resting) Supersets.restingSet(snapshot) else WorkoutSessionReducer.nextPendingSet(snapshot)
        return set?.takeIf { it.superset != null }?.let { Supersets.restSeconds(snapshot, it) to (resting && Supersets.isMove(snapshot, it)) }
    }

    private fun buildWorkoutModel(workout: ActiveWorkout): WorkoutUiModel {
        val isActive = activeWorkout === workout
        return ActiveWorkoutUiPresenter.buildWorkoutModel(
            context = this,
            workout = workout,
            isActive = isActive,
            activeRestStartAtMs = activeRestStartAtMs,
            activeRestEndAtMs = activeRestEndAtMs,
            pausedRestRemainingMs = pausedRestRemainingMs,
            carryHistory = carryHistory,
            nextTarget = if (isActive) nextWorkoutTarget(workout) else null,
            supersetRest = if (isActive) supersetRest(workout) else null,
            recordBanner = recordBannerFor(workout),
        )
    }

    // Keep the pre-edit state until the whole edit has been durably accepted.
    private var pendingWorkoutRollback: Pair<ActiveWorkout, () -> Unit>? = null
    // The same pre-edit state as a snapshot, so a refused final save can lay the edit over the reloaded store.
    private var pendingWorkoutBase: WorkoutSnapshot? = null

    private fun beginWorkoutEdit(workout: ActiveWorkout) {
        if (pendingWorkoutRollback?.first === workout) return
        pendingWorkoutBase = runCatching { workoutSnapshot(workout) }.getOrNull()
        pendingWorkoutRollback = workout to ActiveWorkoutSnapshotMapper.captureRollback(
            workout = workout,
            restStartAtMs = activeRestStartAtMs,
            restEndAtMs = activeRestEndAtMs,
            pausedRestRemainingMs = pausedRestRemainingMs,
            lastCompletedLiveKey = lastCompletedLiveKey,
            lastRemovedSet = lastRemovedSet,
        ) { restStart, restEnd, pausedRest, liveKey, removed ->
            activeRestStartAtMs = restStart
            activeRestEndAtMs = restEnd
            pausedRestRemainingMs = pausedRest
            lastCompletedLiveKey = liveKey
            lastRemovedSet = removed
        }
    }

    private fun finishWorkoutEdit(workout: ActiveWorkout, saved: Boolean) {
        val rollback = pendingWorkoutRollback?.takeIf { it.first === workout }?.second
        if (saved) {
            if (rollback != null) { pendingWorkoutRollback = null; pendingWorkoutBase = null }
            return
        }
        rollback?.invoke()
        pendingWorkoutRollback = null
        pendingWorkoutBase = null
        bumpWorkoutUi()
    }

    /**
     * Saves the final state when the workout ends, retrying once on the reloaded store. A refused save rolls the
     * unsaved edit back and reloads the store; the edit is laid over the reload each time, so the record keeps the
     * user's last number even when both saves fail. Returns whether the store accepted it.
     */
    private fun persistFinalWorkout(workout: ActiveWorkout): Boolean {
        val base = pendingWorkoutBase?.takeIf { pendingWorkoutRollback?.first === workout }
        val edited = base?.let { runCatching { workoutSnapshot(workout) }.getOrNull() }
        fun reapplyEdit() {
            if (base == null || edited == null) return
            runCatching { applySnapshotToWorkout(workout, reapplyUnsavedSetEdits(workoutSnapshot(workout), base, edited)) }
                .onFailure { Log.e(EVENT_TAG, "final edit could not be laid over the reloaded workout", it) }
        }
        if (persistActiveWorkout(workout)) return true
        reapplyEdit()
        if (persistActiveWorkout(workout)) return true
        reapplyEdit()
        return false
    }

    private fun savePendingWorkoutEdit(workout: ActiveWorkout): Boolean =
        pendingWorkoutRollback?.first !== workout || saveWorkoutChanges(workout)

    /** Active plan intents return durable snapshots; preview/library editing remains separate. */
    private fun editActivePlan(workout: ActiveWorkout, edit: PhonePlanEdit): Boolean {
        if (!savePendingWorkoutEdit(workout)) return false
        val result = PhoneSessionController(sessionStore) { path, payload ->
            PhoneWorkoutService.send(this, path, payload)
        }.editPlan({ workoutSnapshot(workout) }, edit)
        val applied = result.getOrElse { return false }
        finishWorkoutEdit(workout, true)
        val navigation = ActiveWorkoutSnapshotMapper.captureNavigation(workout)
        val restStartedAt = activeRestStartAtMs
        applySnapshotToWorkout(workout, applied.snapshot)
        ActiveWorkoutSnapshotMapper.restoreNavigation(workout, navigation)
        // Preserve the running rest's progress origin when changing a future preset.
        activeRestStartAtMs = restStartedAt
        workout.selectedEditSetIndex = workout.selectedEditSetIndex.coerceAtMost(
            workout.routine.exercises.getOrNull(workout.exerciseIndex)?.sets?.lastIndex?.coerceAtLeast(0) ?: 0)
        if (applied.syncFailure != null) {
            Toast.makeText(this, getString(R.string.workout_saved_watch_sync_failed), Toast.LENGTH_SHORT).show()
        }
        bumpWorkoutUi()
        return true
    }

    /** No set is left open and no rest keeps the session alive. */
    private fun noSetLeft(snapshot: WorkoutSnapshot): Boolean =
        WorkoutSessionReducer.nextPendingSet(snapshot) == null &&
            snapshot.plannedSets.any { it.completed } &&
            snapshot.restEndAtMs <= 0L && snapshot.pausedRestRemainingMs <= 0L

    /**
     * The undo bar keeps an emptied workout open for a moment. Once it expires with no set restored,
     * the shared refresh path finishes and records the session.
     */
    private fun scheduleFinishAfterDeletedSet(sessionId: String) {
        cancelFinishAfterDeletedSet()
        val task = Runnable {
            finishAfterDeleteTask = null
            if (activeWorkout?.sessionId != sessionId) return@Runnable
            val current = sessionStore.loadActive().getOrNull() ?: return@Runnable
            if (noSetLeft(current)) refreshActiveSession()
        }
        finishAfterDeleteTask = task
        handler.postDelayed(task, FINISH_AFTER_DELETE_MS)
    }

    private fun cancelFinishAfterDeletedSet() {
        finishAfterDeleteTask?.let(handler::removeCallbacks)
        finishAfterDeleteTask = null
    }

    private val workoutActions = object : WorkoutActions {
        private fun workout() = activeWorkout ?: previewWorkout
        private fun exercise(index: Int) = workout()?.routine?.exercises?.getOrNull(index)

        override fun onBack() {
            val workout = workout() ?: return showHome()
            if (activeWorkout == null) {
                previewWorkout = null
                if (workout.routine.exercises === freeExercises) showFreeWorkout() else showRoutine(workout.routine)
            } else {
                leaveActiveWorkoutPage()
            }
        }

        override fun onMenu() {
            workout()?.let(::showWorkoutMenu)
        }

        override fun onExerciseInfo(exerciseIndex: Int) {
            val exercise = exercise(exerciseIndex) ?: return
            showExerciseInfo(exercise.exercise) { showActiveWorkout() }
        }

        override fun onPageSettled(exerciseIndex: Int) {
            val workout = workout() ?: return
            if (exerciseIndex != (workout.restingPageIndex ?: workout.exerciseIndex)) showWorkoutExercise(workout, exerciseIndex)
        }

        override fun onEditValue(exerciseIndex: Int, setIndex: Int, field: SetField, value: String) {
            val workout = workout() ?: return
            val routineExercise = exercise(exerciseIndex) ?: return
            val targets = listOfNotNull(routineExercise.sets.getOrNull(setIndex))
            val weight = if (field == SetField.WEIGHT) {
                // A lone "." is the start of ".5", not a mistake; it counts as 0 like an empty field.
                val parsed = if (value.isBlank() || value == "." || value == ",") 0.0 else LocaleFormat.parseDecimal(value)
                if (parsed == null || !parsed.isFinite() || parsed < 0.0) {
                    Log.w(EVENT_TAG, "invalid workout weight rejected")
                    Toast.makeText(this@MainActivity, getString(R.string.workout_weight_invalid), Toast.LENGTH_SHORT).show()
                    return
                }
                if (usesPounds(workout, routineExercise.exercise.id)) parsed / POUNDS_PER_KG else parsed
            } else null
            beginWorkoutEdit(workout)
            targets.forEach { set ->
                when (field) {
                    SetField.WEIGHT -> {
                        set.weightKg = weight
                    }
                    SetField.REPS -> {
                        val reps = value.toIntOrNull()?.takeIf { it in 0..9_999 } ?: return@forEach
                        if (routineExercise.exercise.kind == ExerciseKind.HOLD) {
                            if (set.completed) set.durationSeconds = reps else set.targetDurationSeconds = reps
                        } else if (set.completed) {
                            set.performedReps = reps
                            set.repSource = SetRepSource.MANUAL
                            set.unilateral = set.unilateral?.withWatchReps(reps, SetRepSource.MANUAL)
                        } else set.targetReps = reps
                    }
                }
            }
            workout.selectedEditSetIndex = setIndex
            bumpWorkoutUi()
        }

        override fun onEditFinished(): Boolean =
            workout()?.let(::savePendingWorkoutEdit) ?: true

        override fun onFinishWatchSideOnly(exerciseIndex: Int, setIndex: Int) {
            val workout = workout()?.takeIf { activeWorkout === it } ?: return
            val set = exercise(exerciseIndex)?.sets?.getOrNull(setIndex) ?: return
            PhoneSessionController(sessionStore, ::sendWear).unilateralAction(workout.sessionId, set.setId, set.attemptId,
                dev.kyungmin.watchcoach.core.UnilateralAction.FINISH_WATCH_SIDE_ONLY, System.currentTimeMillis())
                .onSuccess { if (it.ack.status != dev.kyungmin.watchcoach.core.WatchWorkoutControlStatus.APPLIED)
                    Toast.makeText(this@MainActivity, getString(R.string.workout_state_changed), Toast.LENGTH_SHORT).show() }
                .onFailure { Toast.makeText(this@MainActivity, getString(R.string.workout_apply_choice_failed), Toast.LENGTH_SHORT).show() }
            refreshActiveSession()
        }

        override fun onToggleSet(exerciseIndex: Int, setIndex: Int) {
            val workout = workout() ?: return
            if (!savePendingWorkoutEdit(workout)) return
            val routineExercise = exercise(exerciseIndex) ?: return
            val plannedSet = routineExercise.sets.getOrNull(setIndex) ?: return
            if (!plannedSet.completed) {
                if (activeWorkout !== workout) {
                    startWorkout(
                        routine = workout.routine,
                        startExerciseIndex = exerciseIndex,
                        startSetIndex = setIndex,
                    ) { startedWorkout ->
                        val startedExercise = startedWorkout.routine.exercises
                            .getOrNull(startedWorkout.exerciseIndex) ?: return@startWorkout
                        val startedSet = startedExercise.sets.getOrNull(setIndex) ?: return@startWorkout
                        requestSetCompletion(startedWorkout, startedExercise, setIndex, startedSet)
                    }
                    return
                }
                // Checking the first set off during the countdown means it is done: no need to wait the countdown out.
                if (sessionStore.loadActive().getOrNull()?.let(StartCountdown::isRunning) == true) onSkipRest()
                requestSetCompletion(workout, routineExercise, setIndex, plannedSet)
            } else {
                beginWorkoutEdit(workout)
                renewInterruptedAttempt(workout)
                plannedSet.completed = false
                plannedSet.unilateral = null
                val current = workout.performedRepsByExercise[routineExercise.exercise.id] ?: 0
                workout.performedRepsByExercise[routineExercise.exercise.id] =
                    (current - (plannedSet.performedReps ?: 0)).coerceAtLeast(0)
                plannedSet.durationSeconds = null
                plannedSet.completedActiveMs = -1L
                plannedSet.performedReps = null
                plannedSet.repSource = null
                plannedSet.attemptId = java.util.UUID.randomUUID().toString()
                plannedSet.identityRequired = true
                workout.analyses.clear()
                workout.phase = if (workout.paused) WorkoutPhase.PAUSED else WorkoutPhase.WORKING
                workout.exerciseIndex = exerciseIndex
                workout.setIndex = setIndex
                activeRestStartAtMs = 0L
                activeRestEndAtMs = 0L
                pausedRestRemainingMs = 0L
                restCueTracker.reset()
                if (workout.lastCompletedSetKey != null) {
                    workout.lastCompletedSetKey = null
                    lastCompletedLiveKey = null
                }
                if (!persistActiveWorkout(workout)) return
                if (activeWorkout === workout) resyncActiveWorkoutToWatch(workout)
                bumpWorkoutUi()
            }
        }

        override fun onSetMenu(exerciseIndex: Int, setIndex: Int) {
            val workout = workout() ?: return
            if (!savePendingWorkoutEdit(workout)) return
            val routineExercise = exercise(exerciseIndex) ?: return
            workout.selectedEditSetIndex = setIndex
            showSetMenu(workout, routineExercise, setIndex)
        }

        override fun onApplySuggestion(exerciseIndex: Int) {
            if (exercise(exerciseIndex) == null) return
            // Targets are prefilled once from finished history; user edits remain authoritative.
            workout()?.let(::persistActiveWorkout)
            bumpWorkoutUi()
        }

        override fun onAddSet(exerciseIndex: Int) {
            val routineExercise = exercise(exerciseIndex) ?: return
            val workout = workout() ?: return
            if (activeWorkout === workout) {
                editActivePlan(workout, PhonePlanEdit.AddSet(exerciseIndex))
                return
            }
            beginWorkoutEdit(workout)
            val source = routineExercise.sets.lastOrNull() ?: newRoutineExercise(routineExercise.exercise).sets.first()
            routineExercise.sets += PlannedSet(source.weightKg, source.targetReps, gripType = source.gripType, restSeconds = source.restSeconds, targetDurationSeconds = source.targetDurationSeconds, superset = source.superset)
            if (!persistActiveWorkout(workout)) return
            if (activeWorkout === workout) resyncActiveWorkoutToWatch(workout)
            bumpWorkoutUi()
        }

        override fun onRemoveSet(exerciseIndex: Int, setIndex: Int) {
            val workout = workout() ?: return
            val routineExercise = exercise(exerciseIndex) ?: return
            if (routineExercise.sets.size <= 1 || setIndex !in routineExercise.sets.indices) return
            val removedLabel = routineExercise.sets.workSetLabel(setIndex).let { if (it == "W") getString(R.string.set_type_warmup) else getString(R.string.set_number_label, it) }
            if (activeWorkout === workout) {
                val removed = runCatching {
                    val visible = workoutSnapshot(workout).plannedSets.single { it.exerciseIndex == exerciseIndex && it.setIndex == setIndex }
                    val saved = requireNotNull(SessionStore(this@MainActivity).loadActive().getOrThrow())
                    val set = saved.plannedSets.single { it.setId == visible.setId && it.attemptId == visible.attemptId }
                    PhonePlanEdit.RestoreSet(set, wasNext = WorkoutSessionReducer.nextPendingSet(saved) === set,
                        wasWorking = saved.phase != WorkoutPhase.RESTING && saved.pausedRestRemainingMs == 0L,
                        partners = saved.plannedSets.filter { it.superset != null && it.superset == set.superset }.map { it.setId }.toSet())
                }.getOrElse {
                    Log.e(EVENT_TAG, "remove set snapshot failed", it)
                    Toast.makeText(this@MainActivity, getString(R.string.workout_set_delete_failed), Toast.LENGTH_SHORT).show()
                    return
                }
                if (editActivePlan(workout, PhonePlanEdit.RemoveSet(exerciseIndex, setIndex))) {
                    removedPlanSet = workout.sessionId to removed
                    lastRemovedSet = null
                    offerSetUndo(removedLabel)
                    val saved = SessionStore(this@MainActivity).loadActive().getOrNull()
                    if (saved != null && noSetLeft(saved)) scheduleFinishAfterDeletedSet(workout.sessionId)
                }
                return
            }
            val measuring = routineExercise.sets.getOrNull(workout.setIndex)
            val removed = routineExercise.sets.removeAt(setIndex)
            lastRemovedSet = Triple(routineExercise, setIndex, removed)
            workout.selectedEditSetIndex = workout.selectedEditSetIndex.coerceAtMost(routineExercise.sets.lastIndex)
            if (exerciseIndex == workout.exerciseIndex) {
                workout.setIndex = routineExercise.sets.indexOf(measuring).takeIf { it >= 0 } ?: workout.setIndex.coerceAtMost(routineExercise.sets.lastIndex)
            }
            if (!persistActiveWorkout(workout)) return
            if (activeWorkout === workout) resyncActiveWorkoutToWatch(workout)
            bumpWorkoutUi()
            offerSetUndo(removedLabel)
        }

        private fun offerSetUndo(label: String) =
            overlays.showUndo(UndoNotice(getString(R.string.workout_item_deleted, label), onUndo = { onUndoRemoveSet() }, actionLabel = getString(R.string.action_undo), delayBeforeAutoHide = true))

        override fun onUndoRemoveSet() {
            val active = activeWorkout
            val removed = removedPlanSet
            if (active != null && removed?.first == active.sessionId) {
                if (editActivePlan(active, removed.second)) {
                    removedPlanSet = null
                    cancelFinishAfterDeletedSet()
                }
                return
            }
            val (routineExercise, index, set) = lastRemovedSet ?: return
            lastRemovedSet = null
            val workout = workout() ?: return
            val measuring = routineExercise.sets.getOrNull(workout.setIndex)
            routineExercise.sets.add(index.coerceAtMost(routineExercise.sets.size), set)
            if (workout.routine.exercises.getOrNull(workout.exerciseIndex) === routineExercise) {
                workout.setIndex = routineExercise.sets.indexOf(measuring).takeIf { it >= 0 } ?: index
            }
            if (!persistActiveWorkout(workout)) return
            if (activeWorkout === workout) resyncActiveWorkoutToWatch(workout)
            bumpWorkoutUi()
        }

        override fun onSetRest(exerciseIndex: Int, setIndex: Int) {
            val workout = workout() ?: return
            val routineExercise = exercise(exerciseIndex) ?: return
            val set = routineExercise.sets.getOrNull(setIndex) ?: return
            val sessionId = workout.sessionId
            val exerciseId = routineExercise.exercise.id
            val setId = set.setId
            showKeyedChoiceSheet(
                getString(R.string.workout_rest_after_this_set),
                selected = set.restSeconds,
                items = listOf(ChoiceOption<Int?>(null, getString(R.string.action_default), getString(R.string.workout_default_rest, routineExercise.restSeconds))) +
                    DefaultRestSetting.choices.map { ChoiceOption<Int?>(it, getString(R.string.unit_sec_format, it)) },
            ) { seconds ->
                val (currentWorkout, ei, si) = resolveSetLocation(sessionId, exerciseId, setId) ?: return@showKeyedChoiceSheet
                applySetRest(currentWorkout, ei, si, seconds)
            }
        }

        override fun onAllSetsDone(exerciseIndex: Int) {
            val workout = workout() ?: return
            if (!savePendingWorkoutEdit(workout)) return
            if (activeWorkout !== workout) {
                startWorkout(workout.routine, startExerciseIndex = exerciseIndex) { started ->
                    started.routine.exercises.getOrNull(exerciseIndex)?.let { requestAllSetsCompletion(started, it) }
                }
                return
            }
            exercise(exerciseIndex)?.let { requestAllSetsCompletion(workout, it) }
        }

        override fun onAdjustSetClock(deltaSeconds: Int) {
            val workout = workout() ?: return
            val next = sessionStore.adjustSetClock(workout.sessionId, deltaSeconds, System.currentTimeMillis()).getOrNull() ?: return
            applySnapshotToWorkout(workout, next)
            resyncActiveWorkoutToWatch(workout)
            bumpWorkoutUi()
        }

        override fun onAdjustRest(deltaSeconds: Int) {
            val workout = workout() ?: return
            adjustRestDuration(workout, deltaSeconds)
        }

        override fun onRestPreset(seconds: Int) {
            val workout = workout() ?: return
            adjustRestDuration(workout, 0, toSeconds = seconds)
        }

        override fun onSkipRest() {
            if (activeWorkout == null) return
            if (activeRestEndAtMs <= 0L && pausedRestRemainingMs <= 0L) return
            restCueTracker.markSkipped()
            stopTicker()
            PhoneSessionController(sessionStore, ::sendWear).advanceRest(System.currentTimeMillis(), skip = true)
                .onSuccess { refreshActiveSession() }
                .onFailure { Log.e(EVENT_TAG, "rest skip failed; session retained", it) }
        }

        override fun onTogglePause() {
            activeWorkout?.let(::toggleWorkoutPause)
        }

        override fun onStop() {
            if (activeWorkout != null) confirmStopWorkout()
        }

        override fun onToggleUnit(exerciseIndex: Int) {
            val workout = workout() ?: return
            val routineExercise = exercise(exerciseIndex) ?: return
            toggleExerciseUnit(workout, routineExercise.exercise.id)
            bumpWorkoutUi()
        }
    }

    private var telemetrySessionId = ""
    private var telemetrySequence = 0L

    private fun handleLivePayload(payload: String) {
        val fields = WearSync.parse(payload)
        if (fields.size < 12 || fields[0] != "2") return
        val sessionId = fields[1]
        val exerciseName = fields[3]
        val setIndex = fields[4].toIntOrNull() ?: return
        val reps = fields[5].toIntOrNull() ?: 0
        val targetReps = fields[6].toIntOrNull() ?: 0
        val weight = fields[7].takeIf { it.isNotBlank() }?.toDoubleOrNull()
        val heartRate = fields[8].toIntOrNull() ?: 0
        val phase = fields[9]
        val sequence = fields[11].toLongOrNull() ?: 0L
        val personalizedTracking = fields.getOrNull(15)?.toBooleanStrictOrNull() == true
        val workout = activeWorkout ?: return
        if (workout.sessionId != sessionId) return
        val observed = SetIdentity.resolve(workoutSnapshot(workout), fields[2], setIndex, fields.getOrNull(17).orEmpty(), fields.getOrNull(18).orEmpty()) ?: return
        // The watch's telemetry clock must never be compared with a phone-side completion timestamp.
        if (sessionId != telemetrySessionId) {
            telemetrySessionId = sessionId
            telemetrySequence = 0L
        }
        if (phase != "SET_COMPLETE") {
            val target = nextWorkoutTarget(workout) ?: return
            if (fields[2] != target.exerciseId || observed.setId != target.setId || observed.attemptId != target.attemptId) return
            // The order key is the watch's wall clock. A small step back is a late message; a big one is the
            // watch clock being set back, and waiting for it to catch up would freeze the live count.
            if (sequence > 0L && sequence < telemetrySequence && telemetrySequence - sequence < TELEMETRY_CLOCK_JUMP_MS) return
            telemetrySequence = sequence
        }

        val live = LivePanelText.of(this, phase, reps, targetReps, heartRate)
            .copy(set = observed.exerciseIndex to observed.setIndex)
            .let { if (phase == "RESTING" && workout.lastCompletedSetKey == null) it.copy(title = getString(R.string.rest_start_prep)) else it }
        lastWearLiveSessionId = sessionId
        lastWearLive = live
        activeLiveStatus?.apply {
            text = live.detail
            tag = WATCH_PANEL_TELEMETRY
            setTextColor(green)
        }
        restHeartStatus?.text = if (heartRate in 20..240) getString(R.string.workout_hr_value, heartRate) else getString(R.string.workout_hr_waiting)
        wearLiveStatus?.apply {
            show(live)
            tag = WATCH_PANEL_TELEMETRY
            setTextColor(green)
        }

        // Completion and rest progression are committed by the background service.
        // This screen only reads the durable result, including when the notification arrived first.
        if (phase == "SET_COMPLETE") refreshActiveSession()
    }

    /** Whether a watch is reachable, for the home title; null until the phone has answered, or if it cannot. */
    private var homeWatch by mutableStateOf<Boolean?>(null)

    private fun refreshHomeWatch() {
        runCatching {
            Wearable.getNodeClient(this).connectedNodes
                .addOnSuccessListener { nodes -> homeWatch = nodes.isNotEmpty() }
                .addOnFailureListener { homeWatch = null }
        }
    }

    private fun updateWearConnectionStatus() {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                preparationConnection = if (nodes.isNotEmpty()) getString(R.string.workout_watch_connected) else getString(R.string.workout_watch_disconnected_auto)
                wearLiveStatus?.takeIf { it.tag == WATCH_PANEL_CONNECTION }?.apply {
                    text = if (nodes.isNotEmpty()) {
                        getString(R.string.workout_watch8_ready)
                    } else {
                        getString(R.string.workout_watch8_disconnected)
                    }
                    setTextColor(if (nodes.isNotEmpty()) green else muted)
                }
            }
            .addOnFailureListener {
                preparationConnection = getString(R.string.workout_watch_check_failed)
                wearLiveStatus?.takeIf { it.tag == WATCH_PANEL_CONNECTION }?.apply {
                    text = getString(R.string.workout_watch8_disconnected)
                    setTextColor(muted)
                }
            }
    }

    private fun workoutElapsedSeconds(workout: ActiveWorkout, now: Long = System.currentTimeMillis()): Long {
        sessionStore.endOf(workout.sessionId)?.let { return it.activeMs(workout.startedAtMs, now) / 1000 }
        val pausedNow = if (workout.paused) now - workout.pausedSinceMs else 0L
        return ((now - workout.startedAtMs - workout.totalPausedMs - pausedNow) / 1000).coerceAtLeast(0)
    }

    private fun toggleWorkoutPause(workout: ActiveWorkout) {
        val snapshot = PhoneSessionController(sessionStore, ::sendWear)
            .setPaused(workout.sessionId, !workout.paused, System.currentTimeMillis()).getOrNull() ?: return
        applySnapshotToWorkout(workout, snapshot)
        showActiveWorkout(forceRebuild = true)
    }

    private fun formatActiveWeight(weightKg: Double?, usePounds: Boolean): String =
        ActiveWorkoutUiPresenter.formatActiveWeight(this, weightKg, usePounds)

    private fun requestSetCompletion(workout: ActiveWorkout, exercise: RoutineExercise, setIndex: Int, set: PlannedSet) {
        if (exercise.exercise.kind == ExerciseKind.HOLD && workout.paused) return
        val otherSide = dev.kyungmin.watchcoach.core.UnilateralStage.OTHER_SIDE_WORKING
        // The watch may have just finished the first arm behind this screen: a check meant for that arm must not finish the other one too.
        val saved = SessionStore(this).loadActive().getOrNull()?.takeIf { it.sessionId == workout.sessionId }
            ?.plannedSets?.singleOrNull { it.setId == set.setId && it.attemptId == set.attemptId }
        if (saved?.unilateral?.stage == otherSide && set.unilateral?.stage != otherSide) { refreshActiveSession(); return }
        val revision = sessionStore.manualSetRevision(workout.sessionId, set.setId, set.attemptId).getOrNull() ?: return
        // Tapping the phone check mark manually completes the set with the row's rep count (or the watch-side count
        // when finishing the other arm of a unilateral set).
        val count = if (exercise.exercise.kind == ExerciseKind.HOLD) 0 else set.unilateral?.takeIf { it.stage == dev.kyungmin.watchcoach.core.UnilateralStage.OTHER_SIDE_WORKING }?.watchReps ?: set.targetReps
        completeWorkoutSet(workout, exercise, setIndex, set, count, revision)
    }

    private fun requestAllSetsCompletion(workout: ActiveWorkout, exercise: RoutineExercise) {
        if (exercise.exercise.kind == ExerciseKind.HOLD) {
            Toast.makeText(this, getString(R.string.workout_hold_complete_one), Toast.LENGTH_SHORT).show()
            return
        }
        val remaining = exercise.sets.withIndex().filter { !it.value.completed }
        if (remaining.isEmpty()) return
        val before = SessionStore(this).loadActive().getOrNull() ?: return
        val identities = remaining.map { it.value.setId to it.value.attemptId }
        // Each side of a one-side set is asked on its own; a side the watch already counted is not asked again.
        val asked = bulkCounts(before, identities, askOther = !OneArmSetting.isEnabled(this))
        if (asked.isEmpty()) { refreshActiveSession(); return }
        showSheet { dismiss ->
            dev.kyungmin.watchcoach.phone.ui.ManualCountSheet(getString(R.string.workout_complete_all), asked.map { it.target }, asked.map { it.setNumber }, asked.map { row -> row.side?.let { _ -> CoreLocalizedLabels.otherSideName(this, before.plannedSets.first { it.setId == row.id.first }.exerciseId) } }) { counts ->
                dismiss()
                val current = sessionStore.loadActive().getOrNull()
                // A rest ending or a watch rest change while the counts are typed must not throw the counts away.
                if (activeWorkout !== workout || current == null || !bulkTargetsStillOpen(current, before, identities) ||
                    remaining.map { it.value.setId to it.value.attemptId } != identities) {
                    Toast.makeText(this, getString(R.string.workout_set_changed), Toast.LENGTH_LONG).show()
                    refreshActiveSession()
                    return@ManualCountSheet
                }
                val updated = bulkCompleted(current, asked, counts)
                if (!sessionStore.saveActive(updated)) { refreshActiveSession(); return@ManualCountSheet }
                applySnapshotToWorkout(workout, updated)
                if (noSetLeft(updated)) {
                    finishWorkout()
                    return@ManualCountSheet
                }
                resyncActiveWorkoutToWatch(workout)
                bumpWorkoutUi()
            }
        }
    }

    private fun completeWorkoutSet(
        workout: ActiveWorkout,
        routineExercise: RoutineExercise,
        setIndex: Int,
        plannedSet: PlannedSet,
        performedReps: Int,
        expectedRevision: Long,
    ) {
        val transaction = sessionStore.completeChecked(
            dev.kyungmin.watchcoach.core.ManualSetCommand(java.util.UUID.randomUUID().toString(), workout.sessionId,
                routineExercise.exercise.id, setIndex, plannedSet.setId, plannedSet.attemptId,
                performedReps, expectedRevision, dev.kyungmin.watchcoach.core.ManualSetOperation.COMPLETE), System.currentTimeMillis(),
        ).getOrElse {
            activeLiveStatus?.takeIf { it.tag != WATCH_PANEL_TELEMETRY }?.apply {
                text = getString(R.string.workout_complete_save_failed)
                setTextColor(amber)
            }
            return
        }
        if (transaction.ack.status != dev.kyungmin.watchcoach.core.ManualSetStatus.APPLIED) {
            // A set cannot be checked while its rest runs; say so instead of "the set changed".
            val resting = sessionStore.loadActive().getOrNull()?.takeIf { it.sessionId == workout.sessionId }
                ?.let { it.phase == WorkoutPhase.RESTING || it.pausedRestRemainingMs > 0 } == true
            val refusedByRest = resting && transaction.ack.status == dev.kyungmin.watchcoach.core.ManualSetStatus.REJECTED
            Toast.makeText(this, getString(if (refusedByRest) R.string.workout_skip_rest_first else R.string.workout_set_changed), Toast.LENGTH_LONG).show()
            refreshActiveSession()
            return
        }
        val saved = requireNotNull(transaction.snapshot)
        val restSeconds = Supersets.restingSet(saved)?.takeIf { it.superset != null }?.let { Supersets.restSeconds(saved, it) }
            ?: effectiveRestSeconds(routineExercise, setIndex)
        applySnapshotToWorkout(workout, saved)
        lastCompletedLiveKey = workout.lastCompletedSetKey
        activeRestStartAtMs = if (saved.restEndAtMs > 0) saved.restEndAtMs - restSeconds * 1_000L else 0L
        activeRestEndAtMs = saved.restEndAtMs
        if (activeWorkout === workout && transaction.restStarted && !saved.paused) {
            sendWear(
                WearSync.PATH_COMMAND,
                PhoneSessionController.command(saved, "REST", restSeconds),
            )
        }
        if (transaction.restStarted && !saved.paused) showRest(restSeconds, saved.restEndAtMs)
        else { resyncActiveWorkoutToWatch(workout); showActiveWorkout(forceRebuild = true) }
    }

    private fun workoutExerciseKey(exercise: RoutineExercise): String =
        ActiveWorkoutSnapshotMapper.workoutExerciseKey(exercise)

    /** The set being done is left for another one: coming back to it later is a new attempt with its own count and clock. */
    private fun renewInterruptedAttempt(workout: ActiveWorkout) {
        val exercise = workout.routine.exercises.getOrNull(workout.exerciseIndex) ?: return
        val set = exercise.sets.getOrNull(workout.setIndex)?.takeIf { !it.completed && it.unilateral?.holdsRest != true } ?: return
        workout.analyses.remove(SetIdentity.key(exercise.exercise.id, workout.setIndex, set.setId, set.attemptId))
        set.attemptId = java.util.UUID.randomUUID().toString()
        set.identityRequired = true
    }

    private fun showWorkoutExercise(workout: ActiveWorkout, index: Int): Boolean {
        if (index !in workout.routine.exercises.indices) return false
        if (activeWorkout === workout && (activeRestEndAtMs > 0L || pausedRestRemainingMs > 0L)) {
            workout.restingPageIndex = index
            if (currentScreen == Screen.ACTIVE) bumpWorkoutUi() else showActiveWorkout(forceRebuild = true)
            return true
        }
        beginWorkoutEdit(workout)
        workout.restingPageIndex = null
        workout.routine.exercises.getOrNull(workout.exerciseIndex)?.let { previous ->
            val key = workoutExerciseKey(previous)
            workout.setIndexByExercise[key] = workout.setIndex
            workout.selectedSetIndexByExercise[key] = workout.selectedEditSetIndex
            workout.scrollYByExercise[key] = workout.scrollY
        }
        if (workout.exerciseIndex != index) renewInterruptedAttempt(workout)
        val targetExercise = workout.routine.exercises[index]
        val targetExerciseKey = workoutExerciseKey(targetExercise)
        workout.exerciseIndex = index
        workout.setIndex = (targetExercise.groupedOpenSet() ?: workout.setIndexByExercise[targetExerciseKey])
            ?.coerceIn(0, targetExercise.sets.lastIndex.coerceAtLeast(0)) ?: 0
        workout.selectedEditSetIndex = workout.selectedSetIndexByExercise[targetExerciseKey]
            ?.coerceIn(0, targetExercise.sets.lastIndex.coerceAtLeast(0)) ?: workout.setIndex
        workout.scrollY = workout.scrollYByExercise[targetExerciseKey] ?: 0
        workout.phase = if (workout.paused) WorkoutPhase.PAUSED else WorkoutPhase.WORKING
        activeRestStartAtMs = 0L
        activeRestEndAtMs = 0L
        pausedRestRemainingMs = 0L
        restCueTracker.reset()
        return saveWorkoutChanges(workout, forceRebuild = true)
    }

    /**
     * List edits made while resting (add/replace exercise, add sets) rebuild the page from the execution cursor.
     * Point the rest-time page back at what the user was looking at; the rest deadline itself is untouched.
     */
    private fun returnToBrowsedWorkoutPage(workout: ActiveWorkout, pageIndex: Int) {
        if (activeWorkout !== workout) return showActiveWorkout(forceRebuild = true)
        if ((activeRestEndAtMs > 0L || pausedRestRemainingMs > 0L) && pageIndex in workout.routine.exercises.indices) {
            workout.restingPageIndex = pageIndex
        }
        showActiveWorkout(forceRebuild = true)
    }

    private fun showWorkoutMenu(workout: ActiveWorkout) {
        val pageIndex = workout.restingPageIndex ?: workout.exerciseIndex
        val routineExercise = workout.routine.exercises.getOrNull(pageIndex) ?: return
        val last = carryHistory.lastDone(routineExercise.exercise.id, workout.routine.id, pageIndex, routineExercise.exercise.equipment)
        showSheet { dismiss ->
            SheetOptions(
                DisplayLabels.exerciseName(this, routineExercise.exercise),
                listOf(
                    SheetItem(KIcon.Sliders, if (usesPounds(workout, routineExercise.exercise.id)) getString(R.string.workout_unit_kg) else getString(R.string.workout_unit_lb)) {
                        toggleExerciseUnit(workout, routineExercise.exercise.id)
                        dismiss()
                        showActiveWorkout()
                    },
                    SheetItem(KIcon.Clock, getString(R.string.label_rest_time), featured = true, value = getString(R.string.unit_sec_format, routineExercise.restSeconds)) {
                        showKeyedChoiceSheet(
                            getString(R.string.label_rest_time),
                            selected = routineExercise.restSeconds,
                            items = listOf(
                                ChoiceOption(30, getString(R.string.unit_sec_format, 30), getString(R.string.rest_short)),
                                ChoiceOption(60, getString(R.string.unit_sec_format, 60), getString(R.string.rest_normal)),
                                ChoiceOption(90, getString(R.string.unit_sec_format, 90), getString(R.string.rest_hypertrophy)),
                                ChoiceOption(120, getString(R.string.unit_sec_format, 120), getString(R.string.rest_heavy)),
                                ChoiceOption(160, getString(R.string.unit_sec_format, 160), getString(R.string.rest_long)),
                            ),
                        ) { seconds ->
                            if (activeWorkout === workout) {
                                if (editActivePlan(workout, PhonePlanEdit.ExerciseRest(pageIndex, seconds))) {
                                    if (routines.any { it === workout.routine }) saveRoutineLibrary()
                                    showActiveWorkout()
                                }
                            } else {
                                routineExercise.restSeconds = seconds
                                saveWorkoutChanges(workout)
                            }
                        }
                    },
                    SheetItem(KIcon.Swap, getString(R.string.action_replace_exercise), featured = true) {
                        dismiss()
                        showExerciseAlternatives(workout.routine, pageIndex) { returnToBrowsedWorkoutPage(workout, pageIndex) }
                    },
                    SheetItem(KIcon.Plus, getString(R.string.routine_add_exercise), featured = true) {
                        dismiss()
                        openLibrary(
                            onSelect = {
                                workout.routine.exercises += newRoutineExercise(it)
                                commitRunningRoutineEdit(workout.routine)
                            },
                            onRemove = { index -> takeBackExercise(workout.routine, index) },
                            onReturn = { returnToBrowsedWorkoutPage(workout, pageIndex) },
                            inWorkout = { workout.routine.exercises },
                        )
                    },
                    SheetItem(KIcon.Trash, getString(R.string.action_delete_exercise), destructive = true) {
                        dismiss()
                        removeExerciseWithUndo(workout.routine, pageIndex, workout) { showActiveWorkout(forceRebuild = true) }
                    },
                ) + (if (dev.kyungmin.watchcoach.core.CameraBodyweightRepCounter.isSupported(routineExercise.exercise.id) &&
                    routineExercise.sets.any { !it.completed }) listOf(
                    SheetItem(KIcon.Phone, lab("카메라 자동 측정 (베타)", "Camera auto count (Beta)")) {
                        dismiss()
                        launchCameraBodyweight(workout, pageIndex, routineExercise)
                    },
                ) else emptyList()) + (if (last != null && routineExercise.sets.none { it.completed }) listOf(
                    SheetItem(KIcon.Reload, getString(R.string.workout_load_last_sets)) {
                        dismiss()
                        loadLastSets(routineExercise, last)
                        saveWorkoutChanges(workout, forceRebuild = true)
                    },
                ) else emptyList()),
            )
        }
    }

    private fun launchCameraBodyweight(workout: ActiveWorkout, exerciseIndex: Int, routineExercise: RoutineExercise) {
        val targetSetIndex = routineExercise.sets.indexOfFirst { !it.completed }.takeIf { it >= 0 } ?: return
        if (activeWorkout !== workout) {
            startWorkout(routine = workout.routine, startExerciseIndex = exerciseIndex, startSetIndex = targetSetIndex) { started ->
                val startedExercise = started.routine.exercises.getOrNull(started.exerciseIndex) ?: return@startWorkout
                launchCameraBodyweight(started, started.exerciseIndex, startedExercise)
            }
            return
        }
        val set = routineExercise.sets.getOrNull(targetSetIndex) ?: return
        cameraBodyweightLauncher.launch(
            CameraBodyweightLaunchRequest(
                exerciseId = routineExercise.exercise.id,
                exerciseName = DisplayLabels.exerciseName(this, routineExercise.exercise),
                targetReps = set.targetReps,
                sessionId = workout.sessionId,
                exerciseIndex = exerciseIndex,
                setIndex = targetSetIndex,
                setId = set.setId,
                attemptId = set.attemptId,
            ),
        )
    }

    private fun applyCameraBodyweightResult(result: CameraBodyweightResult) {
        val transaction = CameraBodyweightSetCompletion.apply(sessionStore, result, System.currentTimeMillis()).getOrElse {
            Toast.makeText(this, getString(R.string.workout_complete_save_failed), Toast.LENGTH_LONG).show()
            return
        }
        if (transaction.ack.status != dev.kyungmin.watchcoach.core.ManualSetStatus.APPLIED) {
            val resting = sessionStore.loadActive().getOrNull()?.takeIf { it.sessionId == result.sessionId }
                ?.let { it.phase == WorkoutPhase.RESTING || it.pausedRestRemainingMs > 0 } == true
            val refusedByRest = resting && transaction.ack.status == dev.kyungmin.watchcoach.core.ManualSetStatus.REJECTED
            Toast.makeText(this, getString(if (refusedByRest) R.string.workout_skip_rest_first else R.string.workout_set_changed), Toast.LENGTH_LONG).show()
            refreshActiveSession()
            return
        }
        val workout = activeWorkout?.takeIf { it.sessionId == result.sessionId } ?: run { refreshActiveSession(); return }
        val saved = requireNotNull(transaction.snapshot)
        val routineExercise = workout.routine.exercises.getOrNull(result.exerciseIndex)
        val restSeconds = Supersets.restingSet(saved)?.takeIf { it.superset != null }?.let { Supersets.restSeconds(saved, it) }
            ?: routineExercise?.let { effectiveRestSeconds(it, result.setIndex) } ?: 60
        applySnapshotToWorkout(workout, saved)
        lastCompletedLiveKey = workout.lastCompletedSetKey
        activeRestStartAtMs = if (saved.restEndAtMs > 0) saved.restEndAtMs - restSeconds * 1_000L else 0L
        activeRestEndAtMs = saved.restEndAtMs
        if (transaction.restStarted && !saved.paused) {
            sendWear(WearSync.PATH_COMMAND, PhoneSessionController.command(saved, "REST", restSeconds))
            showRest(restSeconds, saved.restEndAtMs)
        } else {
            resyncActiveWorkoutToWatch(workout)
            showActiveWorkout(forceRebuild = true)
        }
    }

    private fun resolveSetLocation(sessionId: String, exerciseId: String, setId: String): Triple<ActiveWorkout, Int, Int>? {
        val currentWorkout = (activeWorkout ?: previewWorkout)?.takeIf { it.sessionId == sessionId } ?: return null
        currentWorkout.routine.exercises.forEachIndexed { ei, item ->
            if (item.exercise.id != exerciseId) return@forEachIndexed
            val si = item.sets.indexOfFirst { it.setId == setId }
            if (si >= 0) return Triple(currentWorkout, ei, si)
        }
        return null
    }

    private fun applySetRest(workout: ActiveWorkout, exerciseIndex: Int, setIndex: Int, seconds: Int?): Boolean {
        val clean = seconds?.coerceIn(0, MAX_SET_REST_SECONDS)
        val routineExercise = workout.routine.exercises.getOrNull(exerciseIndex) ?: return false
        val set = routineExercise.sets.getOrNull(setIndex) ?: return false
        if (set.restSeconds == clean) return true
        if (activeWorkout === workout) {
            return editActivePlan(workout, PhonePlanEdit.SetRest(exerciseIndex, setIndex, clean))
        }
        beginWorkoutEdit(workout)
        set.restSeconds = clean
        if (!persistActiveWorkout(workout)) return false
        bumpWorkoutUi()
        return true
    }

    private fun showSetMenu(workout: ActiveWorkout, routineExercise: RoutineExercise, setIndex: Int) {
        val set = routineExercise.sets.getOrNull(setIndex) ?: return
        val setLabel = routineExercise.sets.workSetLabel(setIndex).let { if (it == "W") getString(R.string.set_type_warmup) else getString(R.string.set_number_label, it) }
        val subtitle = "${DisplayLabels.exerciseName(this, routineExercise.exercise)} · ${if (routineExercise.exercise.kind == ExerciseKind.HOLD) HoldExercise.time(set.targetDurationSeconds ?: 30) else countText(R.plurals.count_reps, set.targetReps)}"
        val sessionId = workout.sessionId
        val targetExerciseId = routineExercise.exercise.id
        val targetSetId = set.setId
        val initialType = set.setType
        val initialRpe = set.rpe
        val initialRestOverride = set.restSeconds
        val defaultRestSeconds = routineExercise.restSeconds
        // Keep Activity-owned edit callbacks outside the composable lambda and resolve by setId
        // so snapshot refreshes or undo/reorder never write to a stale or shifted set.
        val saveRest: (Int?) -> Boolean = { seconds ->
            val target = resolveSetLocation(sessionId, targetExerciseId, targetSetId)
            if (target == null) false
            else applySetRest(target.first, target.second, target.third, seconds)
        }
        val saveSetType: (SetType) -> Boolean = { next ->
            val target = resolveSetLocation(sessionId, targetExerciseId, targetSetId)
            if (target == null) false
            else {
                val (currentWorkout, ei, si) = target
                val liveSet = currentWorkout.routine.exercises.getOrNull(ei)?.sets?.getOrNull(si)
                if (liveSet == null) false
                else {
                    beginWorkoutEdit(currentWorkout)
                    liveSet.setType = next
                    saveWorkoutChanges(currentWorkout)
                }
            }
        }
        val saveRpe: (String?) -> Boolean = { next ->
            val target = resolveSetLocation(sessionId, targetExerciseId, targetSetId)
            if (target == null) false
            else {
                val (currentWorkout, ei, si) = target
                val liveSet = currentWorkout.routine.exercises.getOrNull(ei)?.sets?.getOrNull(si)
                if (liveSet == null) false
                else {
                    beginWorkoutEdit(currentWorkout)
                    liveSet.rpe = next
                    saveWorkoutChanges(currentWorkout)
                }
            }
        }
        val openRpeDetail: (String?) -> Unit = { currentRpe ->
            showKeyedChoiceSheet(
                getString(R.string.workout_rpe),
                selected = currentRpe,
                items = listOf(
                    ChoiceOption<String?>(null, getString(R.string.action_none), ""),
                    ChoiceOption("10", "10", getString(R.string.rpe_10)),
                    ChoiceOption("9.5", "9.5", getString(R.string.rpe_95)),
                    ChoiceOption("9", "9", getString(R.string.rpe_9)),
                    ChoiceOption("8.5", "8.5", getString(R.string.rpe_85)),
                    ChoiceOption("8", "8", getString(R.string.rpe_8)),
                    ChoiceOption("7", "7", getString(R.string.rpe_7)),
                    ChoiceOption("6", "6", getString(R.string.rpe_6)),
                ),
            ) { value ->
                saveRpe(value)
            }
        }
        val duplicateSet: () -> Unit = duplicate@{
            val (currentWorkout, exerciseIndex, liveSetIndex) = resolveSetLocation(sessionId, targetExerciseId, targetSetId) ?: return@duplicate
            if (activeWorkout === currentWorkout) {
                editActivePlan(currentWorkout, PhonePlanEdit.DuplicateSet(exerciseIndex, liveSetIndex))
            } else {
                beginWorkoutEdit(currentWorkout)
                val liveExercise = currentWorkout.routine.exercises.getOrNull(exerciseIndex) ?: return@duplicate
                if (liveExercise.sets.duplicateAfter(liveSetIndex) != null) saveWorkoutChanges(currentWorkout)
            }
        }
        val removeSet: () -> Unit = remove@{
            val (_, exerciseIndex, liveSetIndex) = resolveSetLocation(sessionId, targetExerciseId, targetSetId) ?: return@remove
            workoutActions.onRemoveSet(exerciseIndex, liveSetIndex)
        }
        val restConfig = SetRestConfig(
            initialOverrideSeconds = initialRestOverride,
            defaultSeconds = defaultRestSeconds,
            onCommit = saveRest,
            key = targetSetId,
        )
        showSheet { dismiss ->
            var type by remember { mutableStateOf(initialType) }
            var rpe by remember { mutableStateOf(initialRpe) }
            // Supersets are made with the chain between exercises; the old label only stays where a set already has it.
            val quickTypes = SetType.entries.filter { it != SetType.SUPER || initialType == SetType.SUPER }
            val quickRpe = listOf("6", "7", "8", "9", "10")
            val typeNotes = mapOf(
                SetType.NORMAL to getString(R.string.set_normal_note),
                SetType.WARMUP to getString(R.string.set_warmup_note),
                SetType.SUPER to getString(R.string.set_super_note),
                SetType.DROP to getString(R.string.set_drop_note),
                SetType.FAILURE to getString(R.string.set_failure_note),
                SetType.ASSISTED to getString(R.string.set_assisted_note),
            )
            val rpeNotes = mapOf("10" to getString(R.string.rpe_10), "9.5" to getString(R.string.rpe_95), "9" to getString(R.string.rpe_9), "8.5" to getString(R.string.rpe_85), "8" to getString(R.string.rpe_8), "7" to getString(R.string.rpe_7), "6" to getString(R.string.rpe_6))
            SetSheet(
                title = setLabel,
                subtitle = subtitle,
                groups = listOf(
                    SegGroup(
                        getString(R.string.workout_set_type),
                        note = typeNotes[type] ?: "",
                        options = quickTypes.map { option ->
                            SegOption(DisplayLabels.setType(this, option), type == option) {
                                if (saveSetType(option)) type = option
                            }
                        },
                    ),
                    SegGroup(
                        getString(R.string.workout_rpe),
                        note = rpeNotes[rpe] ?: getString(R.string.action_not_recorded),
                        options = listOf(SegOption("-", rpe == null) {
                            if (saveRpe(null)) rpe = null
                        }) + quickRpe.map { value ->
                            SegOption(value, rpe == value) {
                                if (saveRpe(value)) rpe = value
                            }
                        } + SegOption(if (rpe != null && rpe !in quickRpe) rpe!! else getString(R.string.action_details), rpe != null && rpe !in quickRpe) {
                            openRpeDetail(rpe)
                        },
                    ),
                ),
                actions = listOf(
                    SheetAction(getString(R.string.workout_duplicate_set), false) { dismiss(); duplicateSet() },
                    SheetAction(getString(R.string.workout_delete_set), true) { dismiss(); removeSet() },
                ),
                rest = restConfig,
            )
        }
    }

    private fun <T> showKeyedChoiceSheet(
        title: String,
        items: List<ChoiceOption<T>>,
        selected: T? = null,
        onSelect: (T) -> Unit,
    ) {
        showSheet { dismiss ->
            KeyedChoiceSheet(title, items, selected) { value ->
                dismiss()
                onSelect(value)
            }
        }
    }

    private fun showChoiceSheet(title: String, items: List<Pair<String, String>>, selected: String? = null, onSelect: (String) -> Unit) {
        showSheet { dismiss ->
            ChoiceSheet(title, items, selected) { value ->
                dismiss()
                onSelect(value)
            }
        }
    }

    private fun nextWorkoutTarget(workout: ActiveWorkout): PlannedSetSnapshot? =
        WorkoutSessionReducer.nextPendingSet(workoutSnapshot(workout))

    private fun showRest(seconds: Int, synchronizedEndAtMs: Long? = null) {
        val workout = activeWorkout ?: run {
            Log.e(EVENT_TAG, "rest transition ignored: active workout missing")
            return
        }
        val wasActiveScreen = currentScreen == Screen.ACTIVE
        currentScreen = Screen.ACTIVE
        activeRestEndAtMs = synchronizedEndAtMs
            ?: (System.currentTimeMillis() + seconds.coerceAtLeast(0) * 1_000L)
        activeRestStartAtMs = activeRestEndAtMs - seconds.coerceAtLeast(0) * 1_000L
        workout.phase = WorkoutPhase.RESTING
        restCueTracker.onRestState(
            workout.sessionId,
            workout.lastCompletedSetKey,
            WorkoutPhase.RESTING,
            workout.paused,
            activeRestEndAtMs,
            System.currentTimeMillis(),
        )
        if (!persistActiveWorkout(workout)) return
        try {
            showActiveWorkout(forceRebuild = !wasActiveScreen)
            rescheduleTicker()
        } catch (error: Exception) {
            reportWorkoutUiError("enter_rest", error)
            // Session/rest state was committed before rendering. A clean rebuild
            // is safer than letting an Activity-only UI exception close the app.
            runCatching { showActiveWorkout(forceRebuild = true) }
                .onFailure { reportWorkoutUiError("enter_rest_rebuild", it) }
        }
    }

    private fun reportWorkoutUiError(stage: String, error: Throwable) {
        Log.e(EVENT_TAG, "workout UI failure stage=$stage", error)
        getSharedPreferences("wear-sync", MODE_PRIVATE).edit()
            .putString("lastUiError", "$stage:${error.message}")
            .putLong("lastUiErrorAt", System.currentTimeMillis())
            .apply()
    }

    private fun finishWorkout() {
        stopTicker()
        val completedWorkout = activeWorkout
        var enqueuedComplete = false
        if (completedWorkout != null) {
            // One lock from the record to the close: a watch count arriving in between would be saved into the
            // session that is about to be cleared. It waits, then finds the session closed and joins the record.
            // Keep WorkoutWearingStore.bind() outside this lock (strict lock order avoids UI-thread ANR deadlocks).
            synchronized(WorkoutRuntimeLock.monitor) {
                // If the store refuses twice, the records below still carry the user's last edit (kept in memory),
                // and FinishedWorkoutStore keeps that first record against a later recovery close.
                if (!persistFinalWorkout(completedWorkout)) {
                    Log.w(EVENT_TAG, "finish: snapshot save failed twice; recording the screen state with the last edit")
                }
                completedWorkout.analyses.putAll(SetAnalysisStore(this).loadForSession(completedWorkout.sessionId))
                // Recording is idempotent per session, so a second attempt cannot duplicate logs.
                val record = { runCatching { recordWorkoutLog(completedWorkout) } }
                if (!record().recoverCatching { record().getOrThrow() }.onFailure {
                        Log.e(EVENT_TAG, "workout recording failed; active session retained", it)
                        Toast.makeText(this, getString(R.string.workout_result_save_failed), Toast.LENGTH_LONG).show()
                    }.isSuccess) return
                val completePayload = WearSync.complete(workoutSnapshot(completedWorkout), mayGoOn = false)
                enqueuedComplete = runCatching { PhoneCommandOutbox(this).enqueue(completePayload) }.onFailure {
                    Log.w("WatchCoachEvent", "watch complete command could not be persisted; app kept running", it)
                    Toast.makeText(this, getString(R.string.workout_sync_failed_reopen), Toast.LENGTH_SHORT).show()
                }.isSuccess
                if (!closeFinishedSession(this, sessionStore, completedWorkout.sessionId)) {
                    Toast.makeText(this, getString(R.string.workout_result_saved_finish_reopen), Toast.LENGTH_LONG).show()
                }
            }
        }
        // Build the displayed result AFTER persistFinalWorkout so any watch completion merged at the finish
        // instant is reflected immediately on the result screen.
        lastWorkoutResult = completedWorkout?.let { workout ->
            WorkoutResultUi(
                sessionId = workout.sessionId,
                title = workout.routine.name,
                durationMinutes = WorkoutElapsed.finishMinutes(workoutSnapshot(workout), workoutElapsedSeconds(workout) * 1000L),
                completedSets = workout.routine.exercises.sumOf { exercise -> exercise.sets.count { it.completed || it.unilateral?.holdsRest == true } },
                analyses = workout.analyses.toMutableMap(),
            )
        }
        lastWorkoutResult?.let(::persistLastWorkoutResult)
        if (enqueuedComplete) PhoneWorkoutService.flushPending(this)
        activeWorkout = null
        activeRestStartAtMs = 0L
        activeRestEndAtMs = 0L
        pausedRestRemainingMs = 0L
        restCueTracker.reset()
        carryChoiceSessionId = completedWorkout?.sessionId   // the switch is offered only on this fresh result
        showWorkoutResult(lastWorkoutResult)
    }

    private fun showExerciseRecord(
        routine: WorkoutRoutine,
        index: Int,
        active: ActiveWorkout?,
        onReturn: () -> Unit,
    ) {
        val routineExercise = routine.exercises.getOrNull(index) ?: return
        stopTicker()
        currentScreen = Screen.EXERCISE_RECORD
        returnFromExerciseRecord = onReturn
        val record = ActiveWorkoutUiPresenter.buildExerciseRecordUi(this, routine, index, active) { history } ?: return
        showStandalone(ComposeView(this).apply {
            setContent {
                ExerciseRecordScreen(
                    record,
                    back = onReturn,
                    openInfo = { showExerciseInfo(routineExercise.exercise) { showExerciseRecord(routine, index, active, onReturn) } },
                    animation = { height -> exerciseAnimationView(routineExercise.exercise, height) },
                )
            }
        })
    }

    private fun showExercisePreview(routine: WorkoutRoutine, index: Int) {
        if (index !in routine.exercises.indices) return
        if (activeWorkout == null) prefillProgression(routine)
        val pounds = previewWorkout?.takeIf { it.routine === routine }?.poundExercises.orEmpty().toMutableSet()
        showActiveWorkout(ActiveWorkout(routine = routine, exerciseIndex = index, poundExercises = pounds))
    }

    private fun anatomyPlaceholder(heightDp: Int): View = FrameLayout(this).apply {
        minimumHeight = dp(heightDp)
        background = rounded(KColors.Viewer.toArgb(), 20)
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        clipToOutline = true
    }

    /** ActiveWorkoutScreen creates its shared viewer once and forwards exercise changes in place. */
    private fun workoutViewer(exercise: ExerciseDefinition, loadKg: Double?): View {
        return exerciseAnimationView(exercise, 190, keepAlive = true, loadKg = loadKg).also { view ->
            if (view is Exercise3DView) workoutViewer = view
        }
    }

    /** The kept detail viewer showing [exerciseId], taken from the screen that last held it. */
    private fun detailViewer(exerciseId: String): Exercise3DView {
        val kept = detailViewer?.takeIf { !it.isDestroyed && !it.isAttachedToWindow }
        // Still on screen (two detail screens at once) or gone: this screen gets its own viewer, as before.
        if (kept == null && detailViewer?.isAttachedToWindow == true) return Exercise3DView(this, exerciseId)
        val view = kept ?: Exercise3DView(this, exerciseId, keepAlive = true, releaseWhenDetachedMs = DETAIL_VIEWER_IDLE_MS).also { created ->
            detailViewer = created
            created.onAbandoned = { if (detailViewer === it) detailViewer = null }
        }
        if (view.exerciseId != exerciseId) view.reload(exerciseId)
        (view.parent as? ViewGroup)?.removeView(view)
        return view
    }

    private fun exerciseAnimationView(
        exercise: ExerciseDefinition,
        heightDp: Int,
        compact: Boolean = false,
        loadKg: Double? = null,
        keepAlive: Boolean = false,
    ): View {
        // Lists only ever get the light preview; a live 3D view per row is what made scrolling break.
        if (compact && ExercisePreviews.has(this, exercise.id)) return ExercisePreviewView(this, exercise.id)
        if (!compact && Exercise3DView.has(this, exercise.id)) {
            val radiusDp = if (compact) 12 else 10 // same as the sticky viewer clip (KShape.Panel, 10dp)
            val view = if (keepAlive) Exercise3DView(this, exercise.id, keepAlive = true, initialLoadKg = loadKg)
                else detailViewer(exercise.id)
            return view.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp))
                background = rounded(KColors.Viewer.toArgb(), radiusDp)
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                contentDescription = getString(R.string.cd_exercise_3d, DisplayLabels.exerciseName(context, exercise))
                if (keepAlive) onAbandoned = { if (workoutViewer === it) workoutViewer = null }
            }
        }
        return anatomyPlaceholder(heightDp)
    }

    private fun detailTopBar(title: String): View = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(label("‹", 48f, white).apply {
            gravity = Gravity.CENTER
            setOnTapClickListener { onBackPressedDispatcher.onBackPressed() }
        }, fixedParams(54, 58))
        addView(label(title, 25f, white, bold = true), weightParams(1f, -2))
        addView(label("•••", 18f, muted, bold = true).apply { gravity = Gravity.CENTER }, fixedParams(54, 58))
    }

    private fun showExerciseMenu(
        routine: WorkoutRoutine,
        index: Int,
        active: ActiveWorkout?,
        onReturn: () -> Unit,
    ) {
        val exercise = routine.exercises.getOrNull(index)?.exercise ?: return
        showSheet { dismiss ->
            SheetOptions(
                DisplayLabels.exerciseName(this, exercise),
                listOf(
                    SheetItem(KIcon.Play, getString(R.string.exercise_animation)) { dismiss(); showExerciseInfo(exercise, onReturn) },
                    SheetItem(KIcon.Info, getString(R.string.exercise_info), featured = true) { dismiss(); showExerciseInfo(exercise, onReturn) },
                    SheetItem(KIcon.Trash, getString(R.string.action_delete_exercise), destructive = true) { dismiss(); removeExerciseWithUndo(routine, index, active, onReturn) },
                    SheetItem(KIcon.Swap, getString(R.string.action_replace_exercise), featured = true) { dismiss(); showExerciseAlternatives(routine, index, onReturn) },
                ),
            )
        }
    }

    private fun showExerciseInfo(exercise: ExerciseDefinition, onReturn: () -> Unit) = showExerciseInfo(exercise, emptyList(), onReturn)

    /** [variants]: the exercises of the library row this was opened from, to switch between them here. */
    private fun showExerciseInfo(opened: ExerciseDefinition, variants: List<Pair<String, ExerciseDefinition>>, onReturn: () -> Unit) {
        stopTicker()
        currentScreen = Screen.EXERCISE_INFO
        returnFromExerciseInfo = onReturn

        showStandalone(ComposeView(this).apply {
            setContent {
                var exercise by remember { mutableStateOf(opened) }
                androidx.compose.runtime.key(exercise.id) {
                    val favoriteStore = remember { FavoriteExercises(this@MainActivity) }
                    var favoriteIds by remember { mutableStateOf(favoriteStore.all()) }
                    val actual by androidx.compose.runtime.produceState<ExerciseRecordOverview?>(null, exercise.id) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { ExerciseRecordOverview.from(this@MainActivity, FinishedWorkoutStore(this@MainActivity).historyForRecords(), exercise.id, exercise.kind == ExerciseKind.HOLD) }
                                .getOrElse {
                                    Log.e(EVENT_TAG, "exercise history read failed", it)
                                    ExerciseRecordOverview(listOf(getString(R.string.record_load_failed) to getString(R.string.record_reload_later)), emptyList())
                                }
                        }
                    }
                    val description = remember(exercise.id) { exerciseDescription(this@MainActivity, exercise) }
                    val info = ExerciseInfoUi(
                        name = DisplayLabels.exerciseName(this@MainActivity, exercise), muscles = DisplayLabels.muscleLine(this@MainActivity, exercise.muscles), description = description,
                        myRecord = actual?.records ?: listOf(getString(R.string.record_loading) to ""), stats = actual?.stats.orEmpty(),
                        analysisNote = if (ExerciseTrackingProfiles.resolve(exercise.id, exercise.name).mode == TrackingMode.MANUAL_REQUIRED)
                            getString(R.string.exercise_manual_count_note) else "",
                    )
                    ExerciseInfoScreen(
                        info, back = onReturn,
                        variants = variants.map { (name, item) -> Triple(name, item.id == exercise.id) { exercise = item } },
                        favorite = if (variants.isEmpty()) null else (exercise.id in favoriteIds) to { favoriteIds = favoriteStore.toggle(exercise.id) },
                    ) { height -> exerciseAnimationView(exercise, height) }
                }
            }
        })
    }

    private fun moveRoutineExercise(
        routine: WorkoutRoutine,
        from: Int,
        to: Int,
        active: ActiveWorkout?,
        announce: Boolean = true,
    ) {
        if (from !in routine.exercises.indices || to !in routine.exercises.indices || from == to) return
        active?.takeIf { it.routine === routine }?.let(::beginWorkoutEdit)
        if (!RoutineListEditor.moveExercise(routine, from, to, active)) return
        if (announce) Toast.makeText(this, getString(R.string.routine_order_saved), Toast.LENGTH_SHORT).show()
    }

    /** One tap on the chain between two exercises. Returns the new order of the list, or null when it was not saved. */
    private fun toggleSupersetChain(routine: WorkoutRoutine, index: Int, active: ActiveWorkout?): List<Int>? {
        if (routine.exercises.chainStates().getOrNull(index) == null) return null
        val workout = active?.takeIf { it.routine === routine }
        workout?.let(::beginWorkoutEdit)
        val toggled = RoutineListEditor.applySupersetToggle(
            routine = routine,
            index = index,
            workout = workout,
            resting = workout != null && (activeRestEndAtMs > 0L || pausedRestRemainingMs > 0L),
        ) ?: return null
        if (workout != null) midRestStartAtMs = 0L
        if (routines.any { it === routine } && !saveRoutineLibrary()) {
            RoutineListEditor.rollbackSupersetToggle(routine, toggled)
            return null
        }
        if (!commitRunningRoutineEdit(routine)) return null
        refreshWatchOffer(routine)
        return toggled.order
    }

    /** Returns whether the list on screen has to be rebuilt because the workout needed another order. */
    private fun finishRoutineMove(routine: WorkoutRoutine): Boolean {
        val workout = activeWorkout?.takeIf { it.routine === routine }
        val reordered = RoutineListEditor.repairAfterMove(routine, workout)
        if (!commitRunningRoutineEdit(routine)) return reordered
        if (routines.any { it === routine } && !saveRoutineLibrary()) return reordered
        refreshWatchOffer(routine)
        return reordered
    }

    /** The list was edited in place: a workout started from the watch must use it as it is now, not as it was opened. */
    private fun refreshWatchOffer(routine: WorkoutRoutine) {
        if (activeWorkout == null) prepareRoutineForWatch(routine)
    }

    /** Saves and resyncs the watch when [routine] is the running workout's list, which edits alone do not do. */
    private fun commitRunningRoutineEdit(routine: WorkoutRoutine): Boolean {
        val workout = activeWorkout?.takeIf { it.routine === routine } ?: return true
        if (workout.exerciseIndex >= routine.exercises.size) workout.exerciseIndex = max(0, routine.exercises.lastIndex)
        workout.routine.exercises.getOrNull(workout.exerciseIndex)?.let {
            workout.setIndex = workout.setIndex.coerceIn(0, it.sets.lastIndex.coerceAtLeast(0))
        }
        // Editing the list during rest keeps the page and rest timer on screen; only a deleted page falls back to the executing exercise.
        workout.restingPageIndex = workout.restingPageIndex?.takeIf { it in routine.exercises.indices }
        val saved = persistActiveWorkout(workout)
        if (saved) resyncActiveWorkoutToWatch(workout)
        return saved
    }

    private fun removeExerciseWithUndo(routine: WorkoutRoutine, index: Int, active: ActiveWorkout?, onReturn: () -> Unit) =
        removeExercise(routine, index, active, onReturn, offerUndo = true)

    /** Unchecking in the exercise list: the same removal, without a notice, since the tile itself undoes it. */
    private fun takeBackExercise(routine: WorkoutRoutine, index: Int) =
        removeExercise(routine, index, activeWorkout?.takeIf { it.routine === routine }, {}, offerUndo = false)

    private fun removeExercise(routine: WorkoutRoutine, index: Int, active: ActiveWorkout?, onReturn: () -> Unit, offerUndo: Boolean) {
        val exercise = routine.exercises.getOrNull(index)?.exercise ?: return
        if (activeWorkout?.routine === routine) {
            if (routine.exercises.size <= 1) return Toast.makeText(this, getString(R.string.routine_only_exercise), Toast.LENGTH_SHORT).show()
            if (routine.exercises[index].sets.any { it.completed || it.unilateral?.holdsRest == true }) return Toast.makeText(this, getString(R.string.routine_completed_exercise_delete), Toast.LENGTH_SHORT).show()
        }
        // No "are you sure": remove right away. The list itself shows it, so only a running workout offers to take it back.
        val runningBeforeRemoval = activeWorkout?.takeIf { it.routine === routine }
        runningBeforeRemoval?.let(::beginWorkoutEdit)
        val plan = RoutineListEditor.applyExerciseRemoval(routine, index, active, runningBeforeRemoval)
        if (routines.any { it === routine } && !saveRoutineLibrary()) {
            // Not saved: put it back rather than offer an undo for a removal the file never got.
            routine.exercises.add(index, plan.removed)
            routine.exercises.relink(plan.partners, plan.removedGroup)
            onReturn(); return
        }
        if (!commitRunningRoutineEdit(routine)) { onReturn(); return }
        if (offerUndo && runningBeforeRemoval != null) overlays.showUndo(UndoNotice(getString(R.string.routine_exercise_deleted, DisplayLabels.exerciseName(this, exercise)), onUndo = {
            val running = activeWorkout?.takeIf { it.routine === routine }
            if (!RoutineListEditor.restoreRemovedExercise(routine, index, plan, running, activeRestEndAtMs, pausedRestRemainingMs, ::beginWorkoutEdit, ::renewInterruptedAttempt)) {
                return@UndoNotice
            }
            if (routines.any { it === routine }) saveRoutineLibrary()
            commitRunningRoutineEdit(routine)
            onReturn()
        }))
        onReturn()
    }

    private fun showExerciseAlternatives(routine: WorkoutRoutine, index: Int, onReturn: () -> Unit) {
        val current = routine.exercises.getOrNull(index)?.exercise ?: return
        val alternatives = exerciseAlternatives(current, history.all, FavoriteExercises(this).all())
        val labels = alternatives.map { "${DisplayLabels.exerciseName(this, it)}\n${DisplayLabels.muscleLine(this, it.muscles)} · ${DisplayLabels.equipment(this, it.equipment)}" }
        showPopup { dismiss ->
            PickDialog(getString(R.string.routine_replace_title, DisplayLabels.exerciseName(this, current)), labels, dismiss) { which ->
                if (which !in alternatives.indices || index !in routine.exercises.indices) { dismiss(); return@PickDialog }
                val replacement = alternatives[which]
                if (routine.exercises[index].exercise == current && substituteRoutineExercise(routine, index, replacement)) {
                    Toast.makeText(this, getString(R.string.routine_replaced, DisplayLabels.exerciseName(this, replacement)), Toast.LENGTH_SHORT).show()
                }
                onReturn()
            }
        }
    }

    internal fun substituteRoutineExercise(routine: WorkoutRoutine, index: Int, replacement: ExerciseDefinition): Boolean {
        val previous = routine.exercises.getOrNull(index) ?: return false
        val running = activeWorkout?.takeIf { it.routine === routine }
        if (running != null && previous.sets.any { it.completed || it.unilateral?.holdsRest == true }) {
            Toast.makeText(this, getString(R.string.routine_completed_exercise_replace), Toast.LENGTH_SHORT).show()
            return false
        }
        RoutineListEditor.applySubstitution(routine, index, replacement, running, ::newRoutineExercise, ::beginWorkoutEdit)
        if (running != null) return commitRunningRoutineEdit(routine)
        if (routines.any { it === routine } && !saveRoutineLibrary()) {
            routine.exercises[index] = previous
            return false
        }
        return true
    }

    private fun showAddSheet() {
        showSheet { dismiss ->
            SheetOptions(
                getString(R.string.routine_new_title),
                listOf(
                    SheetItem(KIcon.Plus, getString(R.string.routine_add_custom)) { dismiss(); showNewRoutineDialog() },
                    SheetItem(KIcon.Reload, getString(R.string.routine_load_record)) { dismiss(); showRecords() },
                ),
            )
        }
    }

    private fun customExercises() = WorkoutData.catalog.filter { it.id !in WorkoutData.builtInExerciseIds }

    private fun restoreRoutineLibrary() {
        routineLibraryStore.load().onSuccess { saved ->
            if (saved != null) {
                RoutineListEditor.applyRestoredLibrary(this, routines, saved, ::newRoutineExercise) { saveRoutineLibrary() }
            }
        }.onFailure {
            Log.e(EVENT_TAG, "routine library load failed; file retained", it)
            Toast.makeText(this, getString(R.string.routine_read_failed), Toast.LENGTH_LONG).show()
        }
    }

    private fun saveRoutineLibrary(
        plans: List<WorkoutRoutine> = routines,
        customExercises: List<ExerciseDefinition> = customExercises(),
    ): Boolean = routineLibraryStore.save(RoutineLibrary(plans.onEach { it.exercises.repairSupersets() }, customExercises)).onFailure {
        Log.e(EVENT_TAG, "routine library save failed; previous file retained", it)
        Toast.makeText(this, getString(R.string.routine_save_failed), Toast.LENGTH_LONG).show()
    }.isSuccess

    private fun showRenameRoutineDialog(routine: WorkoutRoutine, onDone: () -> Unit) {
        showPopup { dismiss ->
            InputDialog(getString(R.string.routine_rename), getString(R.string.routine_name), dismiss, initial = routine.name, confirm = getString(R.string.action_save)) { typed ->
                val name = typed.trim()
                if (name.isEmpty() || name == routine.name) return@InputDialog
                // The running workout works on a copy of the saved routine; keep both names in step.
                val saved = routines.filter { it.id == routine.id }
                val previous = routine.name
                routine.name = name
                saved.forEach { it.name = name }
                if (saved.isNotEmpty() && !saveRoutineLibrary()) {
                    routine.name = previous
                    saved.forEach { it.name = previous }
                    return@InputDialog
                }
                activeWorkout?.takeIf { it.routine === routine }?.let(::persistActiveWorkout)
                onDone()
            }
        }
    }

    private fun showNewRoutineDialog() {
        showPopup { dismiss ->
            InputDialog(getString(R.string.routine_add_custom), getString(R.string.routine_name), dismiss) { typed ->
                val routine = WorkoutRoutine(
                    id = "custom_${System.currentTimeMillis()}",
                    name = typed.ifBlank { getString(R.string.home_new_routine) },
                    muscles = "",
                    lastPerformed = "기록 없음",
                    exercises = mutableListOf(),
                )
                if (!saveRoutineLibrary(routines + routine)) return@InputDialog
                routines += routine
                selectedRoutine = routine
                showRoutine(routine)
            }
        }
    }

    private fun showCustomExerciseDialog(onSelect: (ExerciseDefinition) -> Boolean, onReturn: () -> Unit) {
        showSheet { dismiss ->
            SheetOptions(getString(R.string.exercise_record_type), listOf(
                SheetItem(KIcon.Plus, getString(R.string.exercise_count_kind)) { dismiss(); showCustomExerciseName(ExerciseKind.RESISTANCE, onSelect, onReturn) },
                SheetItem(KIcon.Plus, getString(R.string.exercise_time_kind)) { dismiss(); showCustomExerciseName(ExerciseKind.HOLD, onSelect, onReturn) },
            ))
        }
    }

    private fun showCustomExerciseName(kind: ExerciseKind, onSelect: (ExerciseDefinition) -> Boolean, onReturn: () -> Unit) {
        showPopup { dismiss ->
            InputDialog(getString(R.string.exercise_custom_add), getString(R.string.exercise_name), dismiss) { name ->
                if (name.isNotEmpty()) {
                    val custom = ExerciseDefinition(
                        id = "custom_${System.currentTimeMillis()}",
                        name = name,
                        muscles = "사용자 정의",
                        bodyCategory = "전체",
                        equipment = "커스텀",
                        kind = kind,
                    )
                    if (!saveRoutineLibrary(customExercises = customExercises() + custom)) return@InputDialog
                    WorkoutData.catalog += custom
                    onSelect(custom)
                    onReturn()
                }
            }
        }
    }

    private fun showRoutineMenu(routine: WorkoutRoutine) {
        showSheet { dismiss ->
            SheetOptions(
                DisplayLabels.title(this, routine.name),
                listOf(
                    SheetItem(KIcon.Menu, getString(R.string.action_view_details), featured = true) { dismiss(); showRoutine(routine) },
                    SheetItem(KIcon.Plus, getString(R.string.routine_add_exercise), featured = true) {
                        dismiss()
                        openRoutineLibrary(routine, null)
                    },
                ) + if (activeWorkout?.routine === routine) emptyList<SheetItem>() else listOf(
                    SheetItem(KIcon.Trash, getString(R.string.action_delete), destructive = true) {
                        dismiss()
                        deleteRoutineWithUndo(routine)
                    },
                ),
            )
        }
    }

    /** Removes a routine right away (no "are you sure") and leaves a short window to put it back where it was. */
    private fun deleteRoutineWithUndo(routine: WorkoutRoutine) {
        val index = routines.indexOfFirst { it === routine || it.id == routine.id }
        if (index < 0) return
        val removed = routineLibraryStore.removeRoutine(routines[index].id).onFailure {
            Log.e(EVENT_TAG, "routine delete failed; previous file retained", it)
            Toast.makeText(this, getString(R.string.routine_save_failed), Toast.LENGTH_LONG).show()
        }.getOrElse { return }
        routines.removeAt(index)
        overlays.showUndo(UndoNotice(getString(R.string.action_deleted), onUndo = {
            if (routineLibraryStore.restoreRemoved(removed).onFailure {
                    Log.e(EVENT_TAG, "routine restore failed", it)
                    Toast.makeText(this, getString(R.string.routine_restore_failed), Toast.LENGTH_SHORT).show()
                }.isFailure) return@UndoNotice
            // The list may have changed since the delete; the store put it back at its old place.
            val at = routines.indexOfFirst { it.id == removed.routine.id }
            routines.add(if (at >= 0) at else removed.index.coerceAtMost(routines.size), removed.routine)
            showHome()
        }, actionLabel = getString(R.string.action_undo), delayBeforeAutoHide = true))
        showHome()
    }

    /** Three-dot menu on the running-workout screen; getString(R.string.workout_stop) opens the same save/discard dialog as the home bar's stop button. */
    private fun showWorkoutMenu(startSupersetSetup: () -> Unit) {
        showSheet { dismiss ->
            SheetOptions(
                getString(R.string.cd_workout_menu),
                listOf(
                    SheetItem(KIcon.Link, getString(R.string.workout_superset_settings)) { dismiss(); startSupersetSetup() },
                    SheetItem(KIcon.Stop, getString(R.string.workout_stop), destructive = true) { dismiss(); confirmStopWorkout() },
                ),
            )
        }
    }

    private fun confirmStopWorkout() {
        val workout = activeWorkout
        val completed = workout?.routine?.exercises?.sumOf { it.sets.completedWorkSetCount() } ?: 0
        showPopup { dismiss ->
            if (completed == 0) {
                ConfirmDialog(getString(R.string.workout_stop_confirm), getString(R.string.workout_no_done_sets), getString(R.string.workout_continue), getString(R.string.workout_end), dismiss) { endWorkout(save = false) }
            } else {
                StopWorkoutDialog(getString(R.string.workout_stop_confirm), getString(R.string.workout_save_done_sets, completed), dismiss,
                    onSave = { endWorkout(save = true) }, onDiscard = { endWorkout(save = false) })
            }
        }
    }

    /** Ends the running workout from inside the app; [save] keeps the finished sets, otherwise everything is dropped. */
    private fun endWorkout(save: Boolean) {
        val stoppedWorkout = activeWorkout
        if (stoppedWorkout != null) {
            val termination = WorkoutTermination(this)
            val stopped = synchronized(WorkoutRuntimeLock.monitor) {
                // A second refused save still stops; the termination journal carries the screen state with the
                // user's last edit, so the saved record does not fall back to the older stored snapshot.
                // Holding WorkoutRuntimeLock across persistFinalWorkout and termination.stop keeps a watch
                // count arriving at this instant from slipping in between and being dropped.
                val finalSnapshot = if (save && !persistFinalWorkout(stoppedWorkout)) {
                    Log.w(EVENT_TAG, "stop: snapshot save failed twice; journalling the screen state with the last edit")
                    runCatching { workoutSnapshot(stoppedWorkout) }.getOrNull()
                } else null
                !(termination.stop(saveCompleted = save, finalSnapshot = finalSnapshot).onFailure {
                    Log.e(EVENT_TAG, "workout stop failed; journal retained", it)
                }.isFailure && !termination.pending())
            }
            if (!stopped) {
                Toast.makeText(this, getString(R.string.workout_end_save_failed), Toast.LENGTH_LONG).show()
                return
            }
            PhoneWorkoutService.retryPending(this)
            if (save) markPerformed(stoppedWorkout)
        }
        activeWorkout = null
        activeRestStartAtMs = 0L
        activeRestEndAtMs = 0L
        pausedRestRemainingMs = 0L
        restCueTracker.reset()
        showHome()
    }

    private fun showScaffold(body: View, actions: View?, selected: RootTab) {
        val switchingTab = currentScreen == Screen.ROOT && root.childCount > 0
        root.removeAllViews()
        val column = vertical()
        column.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        actions?.let { column.addView(it) }
        // Room under the content for the floating bar, which is drawn by the app-level tab bar view.
        // The bar is 80dp tall but its pill starts 12dp below the top, so home reserves only up to the pill (68dp);
        // the home buttons' own 12dp bottom padding then leaves the gap. Other tabs keep 86dp.
        if (selected != RootTab.STATS) column.addView(View(this), matchParams(if (selected == RootTab.HOME) 68 else 86))
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        navSelected.intValue = selected.ordinal
        navVisible.value = true
        if (switchingTab) {
            body.alpha = 0f
            body.animate().alpha(1f).setDuration(Motion.UI_MS.toLong()).setInterpolator(uiInterpolator).start()
        }
    }

    private fun showDetail(body: View, actions: View?, animateFromRight: Boolean = false, animateFromBottom: Boolean = false) {
        navVisible.value = false
        val frame = FrameLayout(this)
        frame.addView(body, FrameLayout.LayoutParams(-1, -1))
        actions?.let { frame.addView(it, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)) }
        if (animateFromBottom && root.childCount > 0) {
            // Pulled up from the running bar: the new screen rises over the old one like a drawer.
            if (detailTransitionRunning) {
                root.removeAllViews()
                root.addView(frame, FrameLayout.LayoutParams(-1, -1))
                detailTransitionRunning = false
                return
            }
            detailTransitionRunning = true
            val previous = root.getChildAt(root.childCount - 1)
            val heightPx = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            root.addView(frame, FrameLayout.LayoutParams(-1, -1))
            frame.translationY = heightPx.toFloat()
            frame.post {
                if (frame.parent !== root) return@post
                frame.animate()
                    .translationY(0f)
                    .setDuration(Motion.PANEL_MS.toLong())
                    .setInterpolator(panelInterpolator)
                    .withEndAction {
                        if (previous.parent === root) root.removeView(previous)
                        frame.translationY = 0f
                        detailTransitionRunning = false
                    }
                    .start()
            }
            return
        }
        if (animateFromRight && root.childCount > 0) {
            if (detailTransitionRunning) {
                root.removeAllViews()
                root.addView(frame, FrameLayout.LayoutParams(-1, -1))
                detailTransitionRunning = false
                return
            }
            detailTransitionRunning = true
            val previous = root.getChildAt(root.childCount - 1)
            val widthPx = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            previous.animate().cancel()
            root.addView(frame, FrameLayout.LayoutParams(-1, -1))
            frame.translationX = widthPx.toFloat()
            frame.post {
                if (frame.parent !== root) return@post
                previous.animate()
                    .translationX(-widthPx.toFloat())
                    .setDuration(Motion.PANEL_MS.toLong())
                    .setInterpolator(panelInterpolator)
                    .start()
                frame.animate()
                    .translationX(0f)
                    .setDuration(Motion.PANEL_MS.toLong())
                    .setInterpolator(panelInterpolator)
                    .withEndAction {
                        if (previous.parent === root) root.removeView(previous)
                        frame.translationX = 0f
                        frame.alpha = 1f
                        detailTransitionRunning = false
                    }
                    .start()
            }
            return
        }
        detailTransitionRunning = false
        root.removeAllViews()
        root.addView(frame, FrameLayout.LayoutParams(-1, -1))
    }

    private fun showStandalone(body: View, bottomOverlay: View? = null) {
        navVisible.value = false
        root.removeAllViews()
        if (bottomOverlay == null) {
            root.addView(body, FrameLayout.LayoutParams(-1, -1))
            return
        }
        if (body is ScrollView) {
            body.setPadding(body.paddingLeft, body.paddingTop, body.paddingRight, dp(62))
            body.clipToPadding = false
        }
        val frame = FrameLayout(this)
        frame.addView(body, FrameLayout.LayoutParams(-1, -1))
        frame.addView(bottomOverlay, FrameLayout.LayoutParams(-1, dp(52), Gravity.BOTTOM).apply {
            setMargins(dp(12), 0, dp(12), dp(8))
        })
        root.addView(frame, FrameLayout.LayoutParams(-1, -1))
    }

    private val panelInterpolator = PathInterpolator(0.785f, 0.135f, 0.15f, 0.86f)
    private val uiInterpolator = PathInterpolator(0.42f, 0f, 0.58f, 1f)

    private val navSelected = mutableIntStateOf(0)
    private val navVisible = mutableStateOf(false)

    /** One floating tab bar for the whole app; it lives above every screen and only shows on the tab screens. */
    private fun tabBarView(): View = ComposeView(this).apply {
        setContent {
            FloatingTabBar(navSelected.intValue, navVisible.value) { index ->
                when (RootTab.values()[index]) {
                    RootTab.HOME -> showHome()
                    // Coming from another tab always opens the current month; tapping the tab again keeps the month being browsed.
                    RootTab.RECORDS -> { if (currentTab != RootTab.RECORDS) recordMonth = YearMonth.now(); showRecords() }
                    RootTab.STATS -> showStats()
                    RootTab.CALIBRATION -> showCalibration()
                    RootTab.MENU -> showMenu()
                }
            }
        }
    }

    private fun progressBar(index: Int, total: Int): View = row().apply {
        repeat(total) { item ->
            addView(View(this@MainActivity).apply {
                background = rounded(if (item <= index) amberDark else surfaceRaised, 3)
            }, weightParams(1f, 5).apply {
                marginEnd = if (item == total - 1) 0 else dp(5)
            })
        }
    }

    private fun primaryButton(
        text: String,
        backgroundColor: Int,
        textColor: Int = white,
        onClick: () -> Unit,
    ) = Button(this).apply {
        this.text = text
        setTextColor(textColor)
        textSize = 18f
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        backgroundTintList = null
        background = rounded(backgroundColor, 18)
        stateListAnimator = null
        setOnTapClickListener { onClick() }
    }

    private fun horizontalCard() = row().apply { background = rounded(surface, 22) }
    private fun vertical() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

    private fun space(sizeDp: Int) = Space(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun weightSpace() = Space(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    }

    private fun Int.toDrawable() = android.graphics.drawable.ColorDrawable(this)

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 0) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
        }

    private fun fixedParams(widthDp: Int, heightDp: Int) =
        LinearLayout.LayoutParams(if (widthDp < 0) widthDp else dp(widthDp), if (heightDp < 0) heightDp else dp(heightDp))

    private fun matchParams(heightDp: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (heightDp < 0) heightDp else dp(heightDp))

    private fun weightParams(weight: Float, heightDp: Int) =
        LinearLayout.LayoutParams(0, if (heightDp <= 0) heightDp else dp(heightDp), weight)

    private fun gridParams() = GridLayout.LayoutParams().apply {
        width = 0
        height = dp(54)
        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun cleanWeight(value: Double): String = cleanWeightText(value)

    private fun timeText(totalSeconds: Long): String =
        "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)

    private fun stopTicker() {
        ticker?.let(handler::removeCallbacks)
        ticker = null
    }

    private fun rescheduleTicker() {
        val active = ticker ?: return
        handler.removeCallbacks(active)
        handler.post(active)
    }

    private fun sendWear(path: String, payload: String) {
        // A rejected binding (e.g. an edit that changed a frozen set) must never take the whole app down mid-workout.
        runCatching { PhoneWorkoutService.send(this, path, payload) }.onFailure {
            Log.w("WatchCoachEvent", "watch command rejected; app kept running", it)
            Toast.makeText(this, getString(R.string.workout_sync_failed_reopen), Toast.LENGTH_SHORT).show()
        }
    }

    private fun workoutSnapshot(workout: ActiveWorkout): WorkoutSnapshot =
        ActiveWorkoutSnapshotMapper.toSnapshot(this, workout, activeRestEndAtMs, pausedRestRemainingMs)

    private fun persistActiveWorkout(workout: ActiveWorkout): Boolean {
        val saved = runCatching {
            workout.routine.exercises.repairSupersets()
            if (previewWorkout === workout && activeWorkout !== workout) {
                workoutSnapshot(workout) // Validate preview edits before saving the library too.
                return@runCatching if (routines.any { it === workout.routine }) saveRoutineLibrary() else true
            }
            ActiveWorkoutSnapshotMapper.prepareForPersist(this, workout)
            sessionStore.saveActive(workoutSnapshot(workout))
        }.getOrElse {
            Log.e(EVENT_TAG, "workout snapshot creation or save failed", it)
            false
        }
        Log.i(
            EVENT_TAG,
            WatchCoachEventTrace.format(
                marker = if (saved) WatchCoachEventMarker.SNAPSHOT_SAVED else WatchCoachEventMarker.EVENT_FAILED,
                sessionId = workout.sessionId,
                exerciseId = workout.routine.exercises.getOrNull(workout.exerciseIndex)?.exercise?.id.orEmpty(),
                setIndex = workout.setIndex,
                detail = if (saved) "" else "snapshot_save_failed",
            ),
        )
        finishWorkoutEdit(workout, saved)
        if (!saved) {
            sessionStore.loadActive().getOrNull()?.takeIf { it.sessionId == workout.sessionId }?.let {
                applySnapshotToWorkout(workout, it)
                bumpWorkoutUi()
            }
        }
        return saved
    }

    private fun restoreActiveWorkout(): ActiveWorkout? {
        val restored = ActiveWorkoutSnapshotMapper.restore(this, sessionStore, routines, restCueTracker) ?: return null
        restored.restStartAtMs?.let { activeRestStartAtMs = it }
        activeRestEndAtMs = restored.restEndAtMs
        pausedRestRemainingMs = restored.pausedRestRemainingMs
        return restored.workout
    }

    private fun applySnapshotToWorkout(workout: ActiveWorkout, snapshot: WorkoutSnapshot) {
        val applied = ActiveWorkoutSnapshotMapper.applySnapshot(
            workout = workout,
            snapshot = snapshot,
            currentRestEndAtMs = activeRestEndAtMs,
            restCueTracker = restCueTracker,
            onLayoutRejected = {
                activeLiveStatus?.apply {
                    text = getString(R.string.workout_set_read_failed)
                    setTextColor(amber)
                }
            },
        ) ?: return
        activeRestStartAtMs = applied.restStartAtMs
        activeRestEndAtMs = applied.restEndAtMs
        pausedRestRemainingMs = applied.pausedRestRemainingMs
        if (applied.missedZeroCue != null && activeWorkout === workout && currentScreen == Screen.ACTIVE &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            playRestCue(applied.missedZeroCue)
        }
        if (applied.restEndChanged && activeWorkout === workout && currentScreen == Screen.ACTIVE) {
            rescheduleTicker()
        }
    }

    companion object {
        private const val TELEMETRY_CLOCK_JUMP_MS = 60_000L
        private const val EVENT_TAG = "WatchCoachEvent"
        /** How long the parked detail viewer waits off screen before it is torn down. */
        private const val DETAIL_VIEWER_IDLE_MS = 30_000L
        private const val RECORD_BANNER_MODEL_MS = 6_000L
        private const val SPLASH_MIN_MS = 300L
        private const val SPLASH_AFTER_UPDATE_MS = 1_200L
        private const val UPDATE_NOTICE_MAX_AGE_MS = 24 * 60 * 60 * 1_000L
        private const val STATE_VISIBLE_RESULT = "visibleFinishedWorkoutResult"
        private const val STATE_ROOT_TAB = "visibleRootTab"
        private const val STATE_PLACE = "visiblePlace"
        private const val STATE_FREE_EXERCISES = "freeWorkoutExercises"
        private const val STATE_FREE_SUPERSETS = "freeWorkoutSupersets"
        private const val PLACE_RUNNING = "running"
        private const val PLACE_ROUTINE = "routine:"
        private const val PLACE_ROUTINE_LIBRARY = "routineLibrary:"
        private const val PLACE_FREE = "free"
        private const val PLACE_FREE_LIBRARY = "freeLibrary"
        private const val STATE_CALIBRATION_EXERCISE = "selectedCalibrationExercise"
        private const val STATE_HANDLED_RESULT_REQUESTS = "handledWorkoutResultRequests"
        private const val WATCH_PANEL_CONNECTION = "watch-panel-connection"
        private const val WATCH_PANEL_TELEMETRY = "watch-panel-telemetry"
        private const val CALIBRATION_SAVE_TIMEOUT_MS = 20_000L
        /** Covers the undo notice's visible time and grace before an emptied workout closes. */
        private const val FINISH_AFTER_DELETE_MS = 2_500L
    }
}
