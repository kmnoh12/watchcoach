package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Handler
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.SetClock

internal interface WearSetClockHost {
    var holdClockValue: Long
    var setClockValue: Long
    var setClockWarned: Boolean
    var setClockFinished: Boolean
    val setClockTicker: Runnable
    fun isSetClockActive(): Boolean
    fun onSetClockCue()
    fun onSetClockCheckpoint()
    fun onSetClockBroadcast()
    fun onSetClockFinished()
}

/**
 * Owns timed-set countdown and hold-exercise elapsed-clock state and scheduling for
 * [WearWorkoutService]. Reflection-tested clock fields remain backed by [WearSetClockHost].
 */
internal class WearSetClockController(
    private val handler: Handler,
    private val host: WearSetClockHost,
) {
    var holdExercise = false
    var holdTargetSeconds = 30
    var setClockTotal = 1L
    var setClockPaused = false
    var setClockKey = ""

    // Re-anchor at each command or restore. Only wall times go into the checkpoint, never the previous boot's uptime.
    private var wallOffset = System.currentTimeMillis() - SystemClock.elapsedRealtime()

    fun followClock(nowMs: Long = System.currentTimeMillis()) {
        val offset = nowMs - SystemClock.elapsedRealtime()
        val shift = offset - wallOffset
        if (kotlin.math.abs(shift) < 2_000L) return
        wallOffset = offset
        if (setClockPaused) return
        if (host.holdClockValue >= 0) host.holdClockValue += shift
        if (host.setClockValue >= 0) host.setClockValue += shift
    }

    fun holdElapsed(nowMs: Long = System.currentTimeMillis()): Long {
        followClock(nowMs)
        if (host.holdClockValue < 0) return -1L
        return (if (setClockPaused) host.holdClockValue else nowMs - host.holdClockValue).coerceAtLeast(0)
    }

    fun remaining(nowMs: Long = System.currentTimeMillis()): Long {
        followClock(nowMs)
        if (host.setClockValue < 0) return -1L
        return (if (setClockPaused) host.setClockValue else host.setClockValue - nowMs).coerceAtLeast(0)
    }

    fun isActive(): Boolean = host.isSetClockActive() && !setClockPaused

    fun onTick() {
        if (isActive() && !host.setClockFinished) {
            val left = remaining()
            if (holdExercise) {
                if (holdTargetSeconds != Int.MAX_VALUE && holdElapsed() >= holdTargetSeconds * 1_000L) {
                    host.setClockFinished = true
                    host.onSetClockCue()
                    host.onSetClockCheckpoint()
                }
            } else if (left == 0L || left in 1..5000 && !host.setClockWarned) {
                if (left == 0L) host.setClockFinished = true else host.setClockWarned = true
                host.onSetClockCue()
                host.onSetClockCheckpoint()
            }
            host.onSetClockBroadcast()
            schedule()
            if (host.setClockFinished) host.onSetClockFinished()
        }
    }

    fun schedule() {
        handler.removeCallbacks(host.setClockTicker)
        if (!isActive() || host.setClockFinished) return
        val delay = when {
            holdExercise && host.holdClockValue >= 0L -> if (holdTargetSeconds == Int.MAX_VALUE) return else holdTargetSeconds * 1_000L - holdElapsed()
            !holdExercise && host.setClockValue >= 0L -> remaining() - if (host.setClockWarned) 0L else 5_000L
            else -> return
        }
        handler.postDelayed(host.setClockTicker, delay.coerceAtLeast(0L))
    }

    fun cancel() {
        handler.removeCallbacks(host.setClockTicker)
    }

    fun clear() {
        host.setClockValue = -1L
        host.holdClockValue = -1L
        cancel()
    }

    fun applyCommand(intent: Intent, type: String, mutatingCommands: Set<String>) {
        if (type !in mutatingCommands) return
        followClock()
        if (!holdExercise && type == "REST" && host.setClockValue >= 0 && !host.setClockFinished && !setClockPaused && remaining() == 0L) {
            host.setClockFinished = true
            host.onSetClockCue()
        }
        if (!intent.hasExtra("setClockValue") && type in setOf("PAUSE", "RESUME")) {
            if (holdExercise && host.holdClockValue >= 0) {
                if (type == "PAUSE" && !setClockPaused) {
                    host.holdClockValue = holdElapsed()
                    setClockPaused = true
                } else if (type == "RESUME" && setClockPaused) {
                    host.holdClockValue = System.currentTimeMillis() - host.holdClockValue
                    setClockPaused = false
                }
            }
            if (type == "PAUSE" && host.setClockValue >= 0 && !setClockPaused) {
                host.setClockValue = remaining()
                setClockPaused = true
            } else if (type == "RESUME" && host.setClockValue >= 0 && setClockPaused) {
                host.setClockValue += System.currentTimeMillis()
                setClockPaused = false
            }
            return
        }
        val key = listOf(intent.getStringExtra("session"), intent.getStringExtra("setId"), intent.getStringExtra("attemptId")).joinToString(":")
        if (key != setClockKey) {
            setClockKey = key
            host.setClockWarned = false
            host.setClockFinished = false
        }
        holdExercise = intent.getBooleanExtra("holdExercise", false)
        holdTargetSeconds = intent.getIntExtra(
            "holdTargetSeconds",
            if (intent.getStringExtra("cardioSettings") != null) Int.MAX_VALUE else 30,
        )
        host.holdClockValue = intent.getLongExtra("holdClockValue", -1L)
        host.setClockValue = intent.getLongExtra("setClockValue", -1L)
        setClockTotal = intent.getLongExtra("setClockTotal", 1L).coerceAtLeast(1)
        setClockPaused = intent.getBooleanExtra("setClockPaused", false)
        wallOffset = System.currentTimeMillis() - SystemClock.elapsedRealtime()
    }

    fun adjust(deltaSeconds: Int) {
        if (host.setClockValue < 0) return
        val left = remaining()
        val applied = (left + deltaSeconds * 1_000L).coerceIn(0, SetClock.MAX_LIMIT_MS) - left
        host.setClockValue += applied
        setClockTotal = (setClockTotal + applied).coerceAtLeast(1)
        host.setClockFinished = false
        host.setClockWarned = false
        schedule()
    }

    fun startedAtPhoneMs(holdsRest: Boolean, phoneNowMs: Long): Long = when {
        holdsRest -> 0L
        holdExercise && host.holdClockValue >= 0 -> phoneNowMs - holdElapsed()
        !holdExercise && host.setClockValue >= 0 -> phoneNowMs - (setClockTotal - remaining()).coerceAtLeast(0)
        else -> 0L
    }

    fun isTimedOut(between: Boolean, resting: Boolean, paused: Boolean): Boolean =
        host.setClockFinished && !holdExercise && host.setClockValue >= 0 && !between && !resting && !paused

    fun restore(decoded: DecodedRuntimeState) {
        holdExercise = decoded.holdExercise
        holdTargetSeconds = decoded.holdTargetSeconds
        host.holdClockValue = decoded.holdClockValue
        host.setClockValue = decoded.setClockValue
        setClockTotal = decoded.setClockTotal
        setClockPaused = decoded.setClockPaused
        wallOffset = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        setClockKey = decoded.setClockKey
        host.setClockWarned = decoded.setClockWarned
        host.setClockFinished = decoded.setClockFinished
    }
}
