package dev.kyungmin.watchcoach.phone

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat

/** Wakes the running service at the rest boundary even when uptime stopped with the screen off. */
internal class PhoneRestWake(
    private val context: Context,
    private val handler: Handler,
    private val onWake: () -> Unit,
) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val action = "${context.packageName}.REST_DEADLINE"
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (deadlineMs > 0L) onWake()
        }
    }
    private var deadlineMs = 0L
    private var exact: AlarmManager.OnAlarmListener? = null
    private var idle: PendingIntent? = null

    fun update(endAtMs: Long, nowMs: Long) {
        val deadline = endAtMs.takeIf { it > nowMs } ?: 0L
        if (deadlineMs == deadline) return
        cancel()
        if (deadline == 0L) return
        deadlineMs = deadline
        val triggerAt = SystemClock.elapsedRealtime() + (deadline - nowMs)
        val pending = idle ?: run {
            val intent = Intent(action).setPackage(context.packageName).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
            val request = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            idle = request
            request
        }
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
                return
            } catch (_: SecurityException) {
                // Exact-alarm access can change after the check.
            }
        }

        val listener = AlarmManager.OnAlarmListener { if (deadlineMs == deadline) onWake() }
        try {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, "WatchCoach:RestDeadline", listener, handler)
            exact = listener
        } catch (_: SecurityException) {
            // Listener alarms on Android 12 and 13 can require the exact-alarm permission.
        }

        // Doze defers the exact listener. The permission-free alarm can run in idle and may be batched.
        runCatching { alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending) }
            .onFailure { Log.w("WatchCoachEvent", "rest idle alarm unavailable", it) }
    }

    fun cancel() {
        deadlineMs = 0L
        exact?.let(alarms::cancel)
        exact = null
        idle?.let(alarms::cancel)
    }

    fun close() {
        cancel()
        idle?.let {
            context.unregisterReceiver(receiver)
            it.cancel()
        }
        idle = null
    }
}
