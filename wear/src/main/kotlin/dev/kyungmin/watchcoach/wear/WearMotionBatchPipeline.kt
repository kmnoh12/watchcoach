package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.hardware.Sensor
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.MotionBatchOrder
import dev.kyungmin.watchcoach.core.MotionRateNormalizer
import java.util.ArrayDeque

internal data class MotionSampleEvent(
    val type: Int,
    val timestampNs: Long,
    val accuracy: Int,
    val values: FloatArray,
)

internal enum class BatchIngestOutcome {
    DROPPED_PRE_REGISTRATION,
    ADDED,
    OUT_OF_ORDER,
}

internal data class SilentMotionOutcome(
    val newlyLost: Boolean,
    val retryAttempt: Int?,
)

/**
 * Owns hardware FIFO motion batch ordering, 50 Hz rate normalization, flush-deferred command
 * queuing, and silent-sensor gap/recovery tracking for [WearWorkoutService].
 */
internal class WearMotionBatchPipeline {
    private val motionOrder = MotionBatchOrder<MotionSampleEvent>()
    private val motionRate = MotionRateNormalizer()
    private val flushedMotionSensors = mutableSetOf<Int>()
    private val deferredWorkCommands = ArrayDeque<Triple<Intent, Int, Int>>()

    // A sensor that goes quiet is not a still wrist. Times of delivery are uptime, so a sleeping CPU never counts as silence.
    private var motionListeningSinceMs = 0L
    private var accelerometerHeardMs = 0L
    private var gyroscopeHeardMs = 0L
    private var lastAccelerationSampleNs = 0L
    private var lastRotationSampleNs = 0L
    private var motionRetries = 0
    var sensorLost = false
        private set

    fun resetWatch() {
        motionListeningSinceMs = 0L
        accelerometerHeardMs = 0L
        gyroscopeHeardMs = 0L
        lastAccelerationSampleNs = 0L
        lastRotationSampleNs = 0L
        motionRetries = 0
        sensorLost = false
    }

    fun noteListeningStarted(hasBothSensors: Boolean, nowUptimeMs: Long = SystemClock.uptimeMillis()) {
        motionListeningSinceMs = if (hasBothSensors) nowUptimeMs else 0L
    }

    /** Both sensors have been heard in this set and one of them is missing now. */
    fun isMotionInterrupted(nowUptimeMs: Long = SystemClock.uptimeMillis()): Boolean =
        minOf(accelerometerHeardMs, gyroscopeHeardMs).let {
            maxOf(accelerometerHeardMs, gyroscopeHeardMs) > 0L && nowUptimeMs - it > MOTION_GAP_MS
        }

    /**
     * Records arrival of an accelerometer or gyroscope sample.
     * Returns true if [sensorLost] recovered back to false and UI state should be rebroadcast.
     */
    fun noteMotion(
        acceleration: Boolean,
        timestampNs: Long,
        setEndGateArmed: Boolean,
        onGapResumeSetEnd: (Long) -> Unit,
        nowUptimeMs: Long = SystemClock.uptimeMillis(),
    ): Boolean {
        val previousNs = if (acceleration) lastAccelerationSampleNs else lastRotationSampleNs
        // Samples that are only late keep their spacing; a hole means unseen time, which is not quiet time.
        if (previousNs > 0L && timestampNs - previousNs > MOTION_GAP_MS * 1_000_000L && setEndGateArmed) {
            onGapResumeSetEnd(timestampNs)
        }
        if (acceleration) {
            lastAccelerationSampleNs = timestampNs
            accelerometerHeardMs = nowUptimeMs
        } else {
            lastRotationSampleNs = timestampNs
            gyroscopeHeardMs = nowUptimeMs
        }
        if (sensorLost && minOf(accelerometerHeardMs, gyroscopeHeardMs) >= motionListeningSinceMs) {
            sensorLost = false
            return true
        }
        return false
    }

    /** Evaluates whether motion sensors have been silent past [MOTION_SILENT_MS] and whether a re-register retry is due. */
    fun checkSilentMotion(nowUptimeMs: Long = SystemClock.uptimeMillis()): SilentMotionOutcome {
        if (motionListeningSinceMs == 0L) return SilentMotionOutcome(newlyLost = false, retryAttempt = null)
        val heard = maxOf(minOf(accelerometerHeardMs, gyroscopeHeardMs), motionListeningSinceMs)
        if (nowUptimeMs - heard < MOTION_SILENT_MS) return SilentMotionOutcome(newlyLost = false, retryAttempt = null)
        val newlyLost = !sensorLost
        if (newlyLost) sensorLost = true
        val retryAttempt = if (motionRetries < MAX_MOTION_RETRIES) {
            motionRetries += 1
            motionRetries
        } else null
        return SilentMotionOutcome(newlyLost = newlyLost, retryAttempt = retryAttempt)
    }

    /** A stillness deadline cannot race ahead of motion still inside the hardware FIFO. */
    fun stillnessNowNs(nowNs: Long, batchMotion: Boolean): Long =
        nowNs - if (batchMotion) motionOrder.waitNs(MOTION_DELIVERY_NS) else 0L

    fun clearDelivery() {
        motionOrder.clear()
        motionRate.clear()
    }

    fun deferCommand(intent: Intent, flags: Int, startId: Int) {
        deferredWorkCommands.add(Triple(intent, flags, startId))
    }

    fun resetFlushedSensors() {
        flushedMotionSensors.clear()
    }

    fun onFlushCompleted(sensorType: Int): Boolean {
        if (sensorType != Sensor.TYPE_ACCELEROMETER && sensorType != Sensor.TYPE_GYROSCOPE) return false
        flushedMotionSensors.add(sensorType)
        return flushedMotionSensors.size == 2
    }

    fun drainDeferredCommands(apply: (Intent, Int, Int) -> Unit) {
        while (deferredWorkCommands.isNotEmpty()) {
            val (intent, flags, startId) = deferredWorkCommands.removeFirst()
            apply(intent, flags, startId)
        }
    }

    fun clearDeferredCommands() {
        deferredWorkCommands.clear()
    }

    fun ingestBatchEvent(
        type: Int,
        timestampNs: Long,
        accuracy: Int,
        values: FloatArray,
        motionRegistrationNs: Long,
        nowNs: Long = SystemClock.elapsedRealtimeNanos(),
    ): BatchIngestOutcome {
        if (timestampNs < motionRegistrationNs) return BatchIngestOutcome.DROPPED_PRE_REGISTRATION
        motionOrder.arrived(nowNs - timestampNs)
        val added = motionOrder.add(
            timestampNs,
            type == Sensor.TYPE_ACCELEROMETER,
            MotionSampleEvent(type, timestampNs, accuracy, values.copyOf()),
        )
        return if (added) BatchIngestOutcome.ADDED else BatchIngestOutcome.OUT_OF_ORDER
    }

    /** Counting, capture and the start gate all see the same motion, at 50 Hz also on a watch that delivers faster. */
    fun deliverNormalized(
        type: Int,
        timestampNs: Long,
        accuracy: Int,
        values: FloatArray,
        onDeliver: (Int, Long, Int, FloatArray) -> Unit,
    ) {
        if (type != Sensor.TYPE_ACCELEROMETER && type != Sensor.TYPE_GYROSCOPE) {
            onDeliver(type, timestampNs, accuracy, values)
            return
        }
        motionRate.add(type == Sensor.TYPE_ACCELEROMETER, timestampNs, accuracy, values) { accelerometer, t, quality, v ->
            onDeliver(if (accelerometer) Sensor.TYPE_ACCELEROMETER else Sensor.TYPE_GYROSCOPE, t, quality, v)
        }
    }

    /**
     * Drains ordered events up to the FIFO wait deadline (or all pending events when [flush] is true).
     * Returns the delay in milliseconds until the next pending event is due, or null if none remain.
     */
    fun drain(
        flush: Boolean,
        nowNs: Long = SystemClock.elapsedRealtimeNanos(),
        onDeliver: (MotionSampleEvent) -> Unit,
    ): Long? {
        val wait = motionOrder.waitNs(MOTION_DELIVERY_NS)
        val through = if (flush) Long.MAX_VALUE else nowNs - wait
        motionOrder.drain(through, onDeliver)
        return motionOrder.firstPendingNs()?.let { next ->
            ((next + wait - nowNs + 999_999L) / 1_000_000L).coerceAtLeast(1L)
        }
    }

    companion object {
        const val MOTION_LATENCY_US = 100_000
        const val MOTION_DELIVERY_NS = 125_000_000L
        /** Longer than any batch is late: the set may not end by stillness across such a hole. */
        const val MOTION_GAP_MS = 3_000L
        const val MOTION_SILENT_MS = 10_000L
        const val MAX_MOTION_RETRIES = 3
        const val MOTION_FLUSH_TIMEOUT_MS = 200L
        val MOTION_BOUNDARY_COMMANDS = setOf(
            "START", "SET", "REST", "PAUSE", "SYNC", "STOP", "END",
            "COMPLETE", "SET_COMPLETE", "MANUAL_SUBMIT", "COUNTING_PAUSE",
            "COUNTING_RESUME", "START_DIRECTION_BYPASS",
        )

        fun shouldBatch(auto: Boolean, accelerometer: Sensor?, gyroscope: Sensor?): Boolean =
            auto && accelerometer != null && gyroscope != null &&
                (accelerometer.fifoMaxEventCount > 0 || gyroscope.fifoMaxEventCount > 0)
    }
}
