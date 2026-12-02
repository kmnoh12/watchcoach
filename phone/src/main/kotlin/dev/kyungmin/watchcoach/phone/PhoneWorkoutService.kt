package dev.kyungmin.watchcoach.phone

import android.app.Activity
import android.app.Application.ActivityLifecycleCallbacks
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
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
    private val sessionStore by lazy { SessionStore(this) }
    private val sessionController by lazy { PhoneSessionController(sessionStore, wearBridge::sendRaw) }
    private var idleSinceMs = -1L
    private var taskRemoved = false
    // Newest start request this instance has seen; idle stops are only valid against it.
    private var lastStartId = 0
    private var runtimeInitialized = false
    private var openTargetTaskId = 0
    private var mainActivity: MainActivity? = null

    override fun onCreate() {
        super.onCreate()
        application.registerActivityLifecycleCallbacks(openTargetCallbacks)
        // A notification posted before the first activity resumed follows the task that last showed the app.
        openTargetTaskId = OpenTaskIds.lastShowingTaskId(this).coerceAtLeast(0)
        // Meet the foreground-start deadline before recovery can touch capture files or locks.
        createNotificationChannel()
        // onCreate has no startId: never cancel a queued foreground start before onStartCommand can acknowledge it.
        promoteToForeground()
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
        WorkoutTermination(this).stop(saveCompleted = false).onFailure {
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
        heartbeatTicker?.let(handler::removeCallbacks)
        heartbeatTicker = null
        restTicker?.let(handler::removeCallbacks)
        restTicker = null
        if (taskRemoved) wearBridge.closeAfterPendingDelivery() else wearBridge.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startHeartbeat() {
        heartbeatTicker?.let(handler::removeCallbacks)
        val tick = object : Runnable {
            override fun run() {
                if (stopIfIdle(SystemClock.elapsedRealtime())) return
                if (hasActiveRuntime()) wearBridge.sendHeartbeat() else wearBridge.retryPendingCommand()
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
                sessionController.advanceRest(now)
                    .onSuccess { if (it != null) publishSessionChanged(this@PhoneWorkoutService) }
                    .onFailure { Log.e("WatchCoachEvent", "background rest transition failed", it) }
                val snapshot = sessionStore.loadActive().getOrNull()
                val elapsed = snapshot?.takeUnless { it.paused }?.let { SetClock.holdElapsedMs(it, now) }
                var holdWaiting = false
                if (elapsed != null) {
                    val set = dev.kyungmin.watchcoach.core.WorkoutSessionReducer.nextPendingSet(snapshot)!!
                    val key = "${snapshot.sessionId}:${set.setId}:${set.attemptId}"
                    val buzz = getSharedPreferences("hold-target-haptic", MODE_PRIVATE)
                    if (buzz.getString("attempt", "") != key) {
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
        return WorkoutSessionReducer.nextPendingSet(snapshot) != null || snapshot.phase == WorkoutPhase.RESTING || snapshot.paused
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
        stopForeground(STOP_FOREGROUND_REMOVE)
        return true
    }

    /**
     * Android can refuse a foreground promotion after a background start. The service must not
     * let that exception escape the main looper; durable commands remain in the outbox.
     */
    private fun promoteToForeground(): Boolean {
        // A task assigned after onCreate points the first notification at the real task from its very start.
        val taskId = currentTaskId()
        if (taskId > 0) openTargetTaskId = taskId
        return promoteForegroundSafely { startForeground(NOTIFICATION_ID, buildNotification()) }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "워치코치 운동 세션",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun currentTaskId(): Int = mainActivity?.taskId ?: 0

    /** A resumed activity may not have its task assigned yet; a later resume or destroy records the real one. */
    private fun recordAndRefresh() {
        val taskId = currentTaskId()
        if (taskId > 0) {
            // A hidden app keeps this so an early start taps through to the task it last showed.
            OpenTaskIds.remember(this, taskId)
            refreshOpenTarget()
        }
    }

    private val openTargetCallbacks = object : ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (activity === mainActivity) mainActivity = null
            recordAndRefresh()
        }
        override fun onActivityResumed(activity: Activity) {
            if (activity is MainActivity) mainActivity = activity
            recordAndRefresh()
        }
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) = Unit
    }

    private fun buildNotification(): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.ic_media_play)
        .setContentTitle("워치코치")
        .setContentText("워치 연결 상태를 유지하는 중")
        .setOngoing(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(openAppPendingIntent(this, openTargetTaskId))
        .build()

    /**
     * Keeps the notification pointed at MainActivity's task: while the app is hidden only its task id is known,
     * and Android drops a notification whose own task has ended, so a stale task must not outlive the app.
     */
    private fun refreshOpenTarget() {
        val taskId = currentTaskId()
        if (taskId == openTargetTaskId) return
        val stillTheSameTask = openTargetTaskId <= 0 || taskId == openTargetTaskId
        openTargetTaskId = taskId
        if (stillTheSameTask) {
            runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification()) }
                .onFailure { Log.w("WatchCoachEvent", "notification open target update deferred", it) }
            return
        }
        // The task it pointed at went away; its service dies with it, so do not leave a tap to a dead task behind.
        runCatching { stopForStart(lastStartId) }
            .onFailure { Log.w("WatchCoachEvent", "notification open target retired with the app task", it) }
    }

    companion object {
        const val ACTION_PING = "dev.kyungmin.watchcoach.phone.PING"
        const val ACTION_RETRY = "dev.kyungmin.watchcoach.phone.RETRY_COMMAND"
        const val EXTRA_ACTION = "action"
        const val EXTRA_PATH = "path"
        const val EXTRA_PAYLOAD = "payload"
        private const val EXTRA_DURABLE_COMMAND = "durableCommand"
        const val ACTION_SESSION_CHANGED = "dev.kyungmin.watchcoach.phone.SESSION_CHANGED"
        private const val CHANNEL_ID = "watchcoach_workout"
        private const val NOTIFICATION_ID = 4101
        internal const val HEARTBEAT_INTERVAL_MS = 3_000L
        private const val IDLE_DELIVERY_GRACE_MS = 30_000L

        fun retryPending(context: android.content.Context) {
            if ((PhoneCommandOutbox(context).pendingForDelivery() == null && PatternTransferOutbox(context).pending().getOrElse { emptyList() }.isEmpty()) ||
                SessionStore(context).loadActive().getOrNull() != null) return
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(context,
                    Intent(context, PhoneWorkoutService::class.java).putExtra(EXTRA_ACTION, ACTION_RETRY))
            }.onFailure { Log.w("WatchCoachEvent", "watch command retry retained until service can start", it) }
        }

        fun publishSessionChanged(context: android.content.Context) {
            context.sendBroadcast(Intent(ACTION_SESSION_CHANGED).setPackage(context.packageName))
        }

        /** Returns false when the command could not be frozen or handed to the service; never throws for those cases. */
        fun send(context: android.content.Context, path: String, payload: String): Boolean {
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
                    PhoneCommandOutbox(context).enqueue(bound)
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
