package dev.kyungmin.watchcoach.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.kyungmin.watchcoach.core.SetClock
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSessionReducer

/** Testable boundary for Android's background foreground-promotion refusal. */
internal fun promoteForegroundSafely(start: () -> Unit): Boolean = try {
    start()
    true
} catch (error: RuntimeException) {
    Log.e("WatchCoachEvent", "foreground promotion refused; durable work retained", error)
    false
}

internal fun restWatchIntervalMs(snapshot: WorkoutSnapshot?, nowMs: Long, holdWaiting: Boolean, manualAutoFinish: Boolean): Long {
    val active = snapshot?.takeUnless { it.paused }
    if (active?.phase == WorkoutPhase.RESTING) {
        val leftMs = active.restEndAtMs - nowMs
        if (leftMs in 1L..250L) return leftMs
    }
    val hasDeadline = active != null && (holdWaiting || active.phase == WorkoutPhase.RESTING ||
        SetClock.remainingMs(active, nowMs, manualAutoFinish) != null)
    return if (hasDeadline) 250L else PhoneWorkoutService.HEARTBEAT_INTERVAL_MS
}

/**
 * Owns the phone-to-watch liveness loop independently from MainActivity.
 * The UI may disappear while an active workout continues, so heartbeat must
 * not be tied to Activity.onStart/onStop.
 */
class PhoneWorkoutService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val wearBridge by lazy { PhoneWearBridge(this) }
    private var heartbeatTicker: Runnable? = null
    private var restTicker: Runnable? = null
    private val restWake by lazy {
        PhoneRestWake(this, handler) {
            restTicker?.let { tick ->
                handler.removeCallbacks(tick)
                tick.run()
            }
        }
    }
    private val restFeedback by lazy { PhoneRestFeedback(this) }
    private val sessionStore by lazy { SessionStore(this) }
    private val sessionController by lazy { PhoneSessionController(sessionStore, wearBridge::sendRaw) }
    private var idleSinceMs = -1L
    private var taskRemoved = false
    // Newest start request this instance has seen; idle stops are only valid against it.
    private var lastStartId = 0
    private var runtimeInitialized = false
    private val workoutControls by lazy { WorkoutControls(this) }
    private var postedWorkout: WorkoutNotificationContent? = null
    private val sessionPrefs by lazy { getSharedPreferences(SessionStore.PREFS_NAME, MODE_PRIVATE) }
    private val liveCountPrefs by lazy { WorkoutLiveCount(this).prefs }
    private val unitPrefs by lazy { WorkoutUnitStore(this).prefs }
    private val notificationChanged = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (prefs !== sessionPrefs || key == SessionStore.KEY_ACTIVE_SNAPSHOT) updateWorkoutNotification()
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        // Meet the foreground-start deadline before recovery can touch capture files or locks.
        createNotificationChannel()
        // onCreate has no startId: never cancel a queued foreground start before onStartCommand can acknowledge it.
        promoteToForeground()
        listOf(sessionPrefs, liveCountPrefs, unitPrefs).forEach { it.registerOnSharedPreferenceChangeListener(notificationChanged) }
    }

    private fun initializeRuntime() {
        if (runtimeInitialized) return
        runtimeInitialized = true
        CalibrationCaptureStore(this).recoverAfterProcessRestart().onSuccess { previous ->
            if (previous != null && sessionStore.loadActive().getOrNull() == null) {
                runCatching { PhoneCommandOutbox(this).enqueue(WearSync.command("STOP", previous.id, "", 0, 0)) }
                    .onFailure { Log.w("WatchCoachEvent", "camera owner STOP retained; enqueue deferred", it) }
            }
        }.onFailure { Log.w("WatchCoachEvent", "interrupted camera owner recovery retained", it) }
        wearBridge.sendHello()
        startHeartbeat()
        startRestTicker()
        if (PhoneCommandOutbox(this).pending() == null) {
            sessionController.resync().onFailure { Log.e("WatchCoachEvent", "initial watch resync failed", it) }
        } else wearBridge.retryPendingCommand()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A foreground request can reach this same instance after stopForeground/stopSelf
        // but before onDestroy. onCreate alone cannot acknowledge that new request.
        lastStartId = startId
        LocalExitDiagnostics.event("fgs-start", intent?.getStringExtra(EXTRA_ACTION) ?: intent?.getStringExtra(EXTRA_PATH).orEmpty(), startId)
        if (!promoteToForeground()) {
            LocalExitDiagnostics.event("fgs-promote-refused", "", startId)
            notifyCommandRejected(this, "FOREGROUND_PROMOTION")
            stopForStart(startId)
            return START_NOT_STICKY
        }
        initializeRuntime()
        taskRemoved = false
        idleSinceMs = -1L
        startHeartbeat()
        startRestTicker()
        if (intent?.getStringExtra(EXTRA_ACTION) == ACTION_PING) {
            wearBridge.sendHeartbeat()
        }
        if (intent?.getStringExtra(EXTRA_ACTION) == ACTION_RETRY) wearBridge.retryPendingCommand()
        val path = intent?.getStringExtra(EXTRA_PATH)
        val payload = intent?.getStringExtra(EXTRA_PAYLOAD)
        if (!path.isNullOrBlank() && payload != null) {
            if (intent.getBooleanExtra(EXTRA_DURABLE_COMMAND, false)) wearBridge.retryPendingCommand()
            else runCatching { wearBridge.sendRaw(path, payload) }.onFailure {
                Log.w("WatchCoachEvent", "foreground command rejected; state retained", it)
                notifyCommandRejected(this, "BINDING")
            }
            if (path == WearSync.PATH_COMMAND) startRestTicker()
        }
        return if (!taskRemoved && hasActiveRuntime()) START_STICKY else START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        taskRemoved = true
        WorkoutTermination(this).stopRemoved().onFailure {
            Log.e("WatchCoachEvent", "Task removal discard deferred; stop intent retained", it)
        }
        CalibrationCaptureStore(this).recoverInterrupted().mapCatching { previous ->
            if (previous != null) PhoneCommandOutbox(this).enqueue(WearSync.command("STOP", previous.id, "", 0, 0))
        }.onFailure { Log.w("WatchCoachEvent", "Removed camera session recovery deferred", it) }
        // Best effort now; durable outbox survives until reconnect if delivery fails.
        runCatching { wearBridge.retryPendingCommand() }
            .onFailure { Log.w("WatchCoachEvent", "Removed task STOP delivery deferred", it) }
        stopForStart(lastStartId)
        super.onTaskRemoved(rootIntent)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // The persisted session and command outbox remain available for reconnection.
        LocalExitDiagnostics.event("fgs-timeout", "type=$fgsType", startId)
        stopForStart(startId)
    }

    override fun onDestroy() {
        listOf(sessionPrefs, liveCountPrefs, unitPrefs).forEach { it.unregisterOnSharedPreferenceChangeListener(notificationChanged) }
        heartbeatTicker?.let(handler::removeCallbacks)
        heartbeatTicker = null
        restTicker?.let(handler::removeCallbacks)
        restTicker = null
        restWake.close()
        restFeedback.close()
        if (taskRemoved) wearBridge.closeAfterPendingDelivery() else wearBridge.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startHeartbeat() {
        heartbeatTicker?.let(handler::removeCallbacks)
        val tick = object : Runnable {
            override fun run() {
                if (stopIfIdle(SystemClock.elapsedRealtime())) return
                if (hasActiveRuntime()) { wearBridge.sendHeartbeat(); wearBridge.sendPlanIfChanged() } else wearBridge.retryPendingCommand()
                handler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
            }
        }
        heartbeatTicker = tick
        handler.post(tick)
    }

    private fun startRestTicker() {
        restTicker?.let(handler::removeCallbacks)
        val tick = object : Runnable {
            override fun run() {
                if (stopIfIdle(SystemClock.elapsedRealtime())) return
                val now = System.currentTimeMillis()
                if (runCatching { sessionStore.takeClockMoved() }.getOrDefault(false)) {
                    sessionController.resync()
                    publishSessionChanged(this@PhoneWorkoutService)
                }
                sessionController.advanceRest(now, onRestExpired = { deadline ->
                    if (now - deadline <= REST_CUE_MAX_DELAY_MS) restFeedback.play(ending = true)
                })
                    .onSuccess { if (it != null) publishSessionChanged(this@PhoneWorkoutService) }
                    .onFailure { Log.e("WatchCoachEvent", "background rest transition failed", it) }
                val snapshot = sessionStore.loadActive().getOrNull()
                if (snapshot != null && WorkoutIdleReminder.maybeNotify(
                        this@PhoneWorkoutService, snapshot, now, SystemClock.elapsedRealtime()
                    )) {
                    publishSessionChanged(this@PhoneWorkoutService)
                }
                val elapsed = snapshot?.takeUnless { it.paused }?.let { SetClock.holdElapsedMs(it, now) }
                var holdWaiting = false
                if (elapsed != null) {
                    val set = dev.kyungmin.watchcoach.core.WorkoutSessionReducer.nextPendingSet(snapshot)!!
                    val key = "${snapshot.sessionId}:${set.setId}:${set.attemptId}"
                    val buzz = getSharedPreferences("hold-target-haptic", MODE_PRIVATE)
                    if (set.cardioSettings == null && buzz.getString("attempt", "") != key) {
                        holdWaiting = elapsed < (set.targetDurationSeconds ?: 30) * 1000L
                        if (!holdWaiting) {
                            buzz.edit().putString("attempt", key).apply()
                            getSystemService(android.os.Vibrator::class.java)?.vibrate(android.os.VibrationEffect.createOneShot(120, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                        }
                    }
                }
                handler.postDelayed(this, restWatchIntervalMs(snapshot, now, holdWaiting,
                    ManualAutoFinishSetting.isEnabled(this@PhoneWorkoutService)))
            }
        }
        restTicker = tick
        handler.post(tick)
    }

    private fun hasActiveRuntime(): Boolean {
        if (taskRemoved || WorkoutTermination(this).pending()) return false
        if (CalibrationCaptureStore(this).active().getOrElse { return true } != null) return true
        val snapshot = sessionStore.loadActive().getOrElse { return true } ?: return false
        LocalExitDiagnostics.workoutPhase(snapshot.phase.name)
        // With every set done the service stays only until the forgotten-finish reminder is out.
        return WorkoutSessionReducer.nextPendingSet(snapshot) != null || snapshot.phase == WorkoutPhase.RESTING || snapshot.paused ||
            !WorkoutIdleReminder.isNotified(this, snapshot.sessionId)
    }

    private fun stopIfIdle(nowMs: Long): Boolean {
        if (lastStartId == 0) return false
        if (hasActiveRuntime()) { idleSinceMs = -1L; return false }
        if (idleSinceMs < 0) idleSinceMs = nowMs
        val delivering = PhoneCommandOutbox(this).pendingForDelivery() != null || wearBridge.hasPendingDelivery() ||
            PatternTransferOutbox(this).pending().getOrElse { emptyList() }.isNotEmpty()
        if (delivering && nowMs - idleSinceMs < IDLE_DELIVERY_GRACE_MS) return false
        // A plain stopSelf() would also drop a startForegroundService request that is already queued for this
        // instance, which then never calls startForeground and crashes the app. Stop only if no newer start exists.
        if (!stopForStart(lastStartId)) {
            idleSinceMs = -1L
            return false
        }
        return true
    }

    private fun stopForStart(startId: Int): Boolean {
        // A stale timeout or queued newer start must keep both foreground status and tickers intact.
        if (startId <= 0 || startId != lastStartId || !stopSelfResult(startId)) {
            LocalExitDiagnostics.event("fgs-stop-refused", "latest=$lastStartId", startId)
            return false
        }
        LocalExitDiagnostics.event("fgs-stop", "", startId)
        heartbeatTicker?.let(handler::removeCallbacks)
        restTicker?.let(handler::removeCallbacks)
        restTicker = null
        restWake.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        notificationForeground = false
        postedWorkout = null
        return true
    }

    /**
     * Android can refuse a foreground promotion after a background start. The service must not
     * let that exception escape the main looper; durable commands remain in the outbox.
     */
    private fun promoteToForeground(): Boolean {
        val promoted = promoteForegroundSafely {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(postedWorkout),
                // Declared specialUse in the manifest; ServiceCompat drops it below Android 14.
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        }
        if (promoted) {
            notificationForeground = true
            // Read durable workout state only after meeting the foreground-start deadline.
            updateWorkoutNotification()
        }
        return promoted
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_workout_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private var notificationForeground = false

    private fun updateWorkoutNotification() {
        if (!notificationForeground) return
        val state = workoutControls.state()
        val restEndAtMs = state?.workout?.takeIf { !it.paused && it.phase == WorkoutPhase.RESTING }?.restEndAtMs ?: 0L
        restWake.update(restEndAtMs, System.currentTimeMillis())
        val content = state?.notification(this)
        if (content == postedWorkout) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(content)) }
            .onSuccess { postedWorkout = content }
            .onFailure { Log.w("WatchCoachEvent", "workout notification update failed", it) }
    }

    private fun buildNotification(content: WorkoutNotificationContent?): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_workout_notification)
        .setContentTitle(getString(R.string.app_name))
        .setContentText(getString(R.string.notif_workout_keeping_watch_connected))
        .setOngoing(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(openWorkoutPendingIntent(this))
        .setOnlyAlertOnce(true)
        .apply { if (content != null) applyWorkoutContent(this@PhoneWorkoutService, content) }
        .build()

    companion object {
        const val ACTION_PING = "dev.kyungmin.watchcoach.phone.PING"
        const val ACTION_RETRY = "dev.kyungmin.watchcoach.phone.RETRY_COMMAND"
        const val EXTRA_ACTION = "action"
        const val EXTRA_PATH = "path"
        const val EXTRA_PAYLOAD = "payload"
        private const val EXTRA_DURABLE_COMMAND = "durableCommand"
        const val ACTION_SESSION_CHANGED = "dev.kyungmin.watchcoach.phone.SESSION_CHANGED"
        internal const val CHANNEL_ID = "watchcoach_workout"
        private const val NOTIFICATION_ID = 4101
        /** Power saving can deliver the deadline late; a cue some seconds late still tells a resting user to start. */
        private const val REST_CUE_MAX_DELAY_MS = 15_000L
        internal const val HEARTBEAT_INTERVAL_MS = 3_000L
        private const val IDLE_DELIVERY_GRACE_MS = 30_000L

        fun retryPending(context: android.content.Context) {
            if (SessionStore(context).loadActive().getOrNull() != null) return
            if (PhoneCommandOutbox(context).pendingForDelivery() == null &&
                PatternTransferOutbox(context).pending().getOrElse { emptyList() }.isEmpty()) return
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(context,
                    Intent(context, PhoneWorkoutService::class.java).putExtra(EXTRA_ACTION, ACTION_RETRY))
            }.onFailure { Log.w("WatchCoachEvent", "watch command retry retained until service can start", it) }
        }

        /** Triggers delivery of an already-enqueued outbox command even if the active session close was journalled. */
        internal fun flushPending(context: android.content.Context) {
            if (PhoneCommandOutbox(context).pendingForDelivery() == null) return
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(context,
                    Intent(context, PhoneWorkoutService::class.java).putExtra(EXTRA_ACTION, ACTION_RETRY))
            }.onFailure { Log.w("WatchCoachEvent", "watch command flush retained until service can start", it) }
        }

        fun publishSessionChanged(context: android.content.Context) {
            context.sendBroadcast(Intent(ACTION_SESSION_CHANGED).setPackage(context.packageName))
        }

        /** Returns false when the command could not be frozen or handed to the service; never throws for those cases. */
        fun send(context: android.content.Context, path: String, payload: String): Boolean =
            sendToNode(context, path, payload, null)

        internal fun sendToNode(context: android.content.Context, path: String, payload: String, targetNodeId: String?): Boolean {
            val type = runCatching { WearSync.parse(payload).getOrNull(1) }.getOrNull()
            if (path == WearSync.PATH_COMMAND && type == null) {
                Log.w("WatchCoachEvent", "watch command rejected: invalid payload")
                notifyCommandRejected(context, "INVALID")
                return false
            }
            val durable = path == WearSync.PATH_COMMAND && type != "QUERY"
            val bound: String = if (durable) {
                try {
                    WorkoutWearingStore(context).bind(payload).getOrThrow()
                } catch (error: RuntimeException) {
                    // A set identity frozen to one exercise cannot be reused for a replacement.
                    Log.w("WatchCoachEvent", "watch command rejected before it reached the service", error)
                    notifyCommandRejected(context, "BINDING")
                    return false
                }
            } else payload
            if (durable) {
                try {
                    PhoneCommandOutbox(context).enqueueForNode(bound, targetNodeId)
                } catch (error: RuntimeException) {
                    Log.w("WatchCoachEvent", "watch command could not be persisted", error)
                    notifyCommandRejected(context, "OUTBOX")
                    return false
                }
            }
            val intent = Intent(context, PhoneWorkoutService::class.java).apply {
                putExtra(EXTRA_PATH, path)
                putExtra(EXTRA_PAYLOAD, bound)
                putExtra(EXTRA_DURABLE_COMMAND, durable)
            }
            return runCatching { androidx.core.content.ContextCompat.startForegroundService(context, intent) }
                .onFailure {
                    Log.w("WatchCoachEvent", "watch service start deferred; durable commands retained", it)
                    notifyCommandRejected(context, "SERVICE_START")
                }.isSuccess
        }

        internal fun notifyCommandRejected(context: android.content.Context, reason: String) {
            runCatching {
                context.sendBroadcast(Intent(PhoneWearListenerService.ACTION_COMMAND_REJECTED)
                    .setPackage(context.packageName).putExtra("reason", reason))
            }.onFailure { Log.w("WatchCoachEvent", "rejection notice deferred", it) }
        }
    }
}
