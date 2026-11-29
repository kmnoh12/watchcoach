package dev.kyungmin.watchcoach.wear

import android.app.AlarmManager
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock

/** Wakes the running workout service before the final cues, then bridges to the phone's SET. */
internal class RestDeadlineWake(
    private val alarms: AlarmManager,
    private val power: PowerManager,
    private val handler: Handler,
) {
    private var alarm: AlarmManager.OnAlarmListener? = null
    private var deadlineMs = 0L
    private var lock: PowerManager.WakeLock? = null

    fun arm(endAtMs: Long, tick: () -> Unit): Boolean {
        cancelAlarm()
        deadlineMs = endAtMs
        val delay = endAtMs - System.currentTimeMillis() - LEAD_MS
        if (delay <= 0L) {
            hold()
            return true
        }
        releaseLock()
        val listener = object : AlarmManager.OnAlarmListener {
            override fun onAlarm() {
                if (alarm !== this || deadlineMs != endAtMs) return
                alarm = null
                hold()
                tick()
            }
        }
        alarm = listener
        return runCatching {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delay,
                "WatchCoach:RestDeadline", listener, handler)
        }.onFailure { alarm = null }.isSuccess
    }

    fun holdForSetStart() {
        if (!power.isInteractive) hold()
    }

    fun cancel(keepHandoff: Boolean = false) {
        cancelAlarm()
        deadlineMs = 0L
        if (!keepHandoff) releaseLock()
    }

    private fun hold() {
        val wake = lock ?: power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchCoach:RestHandoff")
            .apply { setReferenceCounted(false) }.also { lock = it }
        if (wake.isHeld) wake.release()
        wake.acquire(HANDOFF_MS)
    }

    private fun cancelAlarm() {
        alarm?.let(alarms::cancel)
        alarm = null
    }

    private fun releaseLock() {
        lock?.takeIf { it.isHeld }?.release()
    }

    private companion object {
        const val LEAD_MS = 4_000L
        const val HANDOFF_MS = 12_000L
    }
}
