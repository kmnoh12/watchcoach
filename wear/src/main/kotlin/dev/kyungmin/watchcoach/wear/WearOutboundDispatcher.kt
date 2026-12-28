package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.EmulatorBridgeClient
import dev.kyungmin.watchcoach.core.WearSync
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns priority-ordered outbound Wearable/emulator message queueing, coalescing,
 * and live/rest/set telemetry dispatch for [WearWorkoutService].
 */
internal class WearOutboundDispatcher(
    private val context: Context,
    private val outboundQueue: PriorityBlockingQueue<Runnable>,
    private val executorProvider: () -> ThreadPoolExecutor,
    private val pendingDeliveryKeys: MutableSet<String>,
    private val emulatorBridge: EmulatorBridgeClient,
    private val isEmulator: () -> Boolean,
) {
    private val outboundSequence = AtomicLong()
    var maxObservedQueue = 0

    fun dispatchLiveState(
        sessionId: String,
        exerciseId: String,
        exerciseName: String,
        setIndex: Int,
        reportedReps: Int,
        measuredReps: Int,
        targetReps: Int,
        weightKg: Double?,
        heartRate: Int,
        phase: String,
        recording: Boolean,
        restEndAtMs: Long,
        captureSampleCount: Int,
        trackingProfileId: String,
        calibrated: Boolean,
        setId: String,
        attemptId: String,
        force: Boolean,
        restTelemetry: Boolean,
        periodicRest: Boolean,
        repAnnouncement: Boolean,
    ) {
        val critical = phase == "SET_COMPLETE" || phase == "CALIBRATION_RESULT" || phase == "REST_COMPLETE" ||
            restTelemetry && phase in setOf("STOPPED", "COMPLETE")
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
            trackingProfileId,
            calibrated,
            setId = setId,
            attemptId = attemptId,
            measuredReps = measuredReps.takeIf { it != reportedReps },
        ).let(PhoneClock(context)::liveToPhone)
        val state = WearSync.state(sessionId, exerciseId, setIndex, reportedReps, heartRate, recording)
        if (restTelemetry) sendRestTelemetry(live, state, periodicRest, critical)
        else if (repAnnouncement) {
            sendToPhone(WearSync.PATH_LIVE, live, coalescible = !critical, repAnnouncement = true)
        } else if (!force) sendSetTelemetry(live, state, critical)
        else {
            sendToPhone(WearSync.PATH_LIVE, live, coalescible = !critical)
            sendToPhone(WearSync.PATH_STATE, state)
        }
    }

    fun sendSetTelemetry(live: String, state: String, critical: Boolean) {
        enqueueOutbound(SET_TELEMETRY_TASK, PRIORITY_LIVE, !critical) {
            fun paths(peer: String) = RestTelemetry.peers.setPaths(peer, SystemClock.elapsedRealtime())
            fun payload(path: String) = if (path == WearSync.PATH_LIVE) live else state
            runCatching {
                val nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes, 2, TimeUnit.SECONDS)
                nodes.forEach { node ->
                    paths(node.id).forEach { path ->
                        runCatching {
                            Tasks.await(Wearable.getMessageClient(context).sendMessage(node.id, path, payload(path).toByteArray()), 2, TimeUnit.SECONDS)
                        }
                    }
                }
            }
            if (isEmulator()) paths(RestTelemetry.EMULATOR_PEER).forEach { path -> emulatorBridge.send(path, payload(path)) }
        }
    }

    fun sendRestTelemetry(live: String, state: String, periodic: Boolean, critical: Boolean) {
        val key = when {
            periodic -> PERIODIC_REST_TASK
            critical -> TERMINAL_REST_TASK
            else -> IMMEDIATE_REST_TASK
        }
        enqueueOutbound(key, if (periodic) PRIORITY_LIVE else PRIORITY_CONTROL, !critical) {
            fun paths(peer: String) = RestTelemetry.peers.paths(peer, SystemClock.elapsedRealtime(), immediate = !periodic)
            fun payload(path: String) = if (path == WearSync.PATH_LIVE) live else state
            runCatching {
                val nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes, 2, TimeUnit.SECONDS)
                nodes.forEach { node ->
                    paths(node.id).forEach { path ->
                        runCatching {
                            Tasks.await(Wearable.getMessageClient(context).sendMessage(node.id, path, payload(path).toByteArray()), 2, TimeUnit.SECONDS)
                        }
                    }
                }
            }
            if (isEmulator()) paths(RestTelemetry.EMULATOR_PEER).forEach { path -> emulatorBridge.send(path, payload(path)) }
        }
    }

    fun outboundPriority(path: String, coalescible: Boolean, repAnnouncement: Boolean = false): Int = when {
        !coalescible -> PRIORITY_CONTROL
        repAnnouncement && path == WearSync.PATH_LIVE -> PRIORITY_REP_LIVE
        path == WearSync.PATH_CAPTURE_MANIFEST_V3 -> PRIORITY_CAPTURE
        path == WearSync.PATH_LIVE || path == WearSync.PATH_STATE || path == WearSync.PATH_SAMPLE ||
            path == WearSync.PATH_HEART_RATE_SAMPLE || path == dev.kyungmin.watchcoach.core.LiveStairs.PATH ||
            path == dev.kyungmin.watchcoach.core.LiveCardioPace.PATH -> PRIORITY_LIVE
        else -> PRIORITY_CONTROL
    }

    fun sendToPhone(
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
                    Tasks.await(Wearable.getNodeClient(context).connectedNodes, 2, TimeUnit.SECONDS).forEach { node ->
                        Tasks.await(Wearable.getMessageClient(context).sendMessage(node.id, path, payload.toByteArray()), 2, TimeUnit.SECONDS)
                    }
                }
                if (isEmulator()) emulatorBridge.send(path, payload)
            } finally {
                if (key != null) pendingDeliveryKeys.remove(key)
            }
        }
        if (!queued && key != null) pendingDeliveryKeys.remove(key)
    }

    fun enqueueOutbound(path: String, priority: Int, coalescible: Boolean, action: () -> Unit): Boolean {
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
                executorProvider().execute(task)
            } catch (_: RejectedExecutionException) {
                return false
            }
            maxObservedQueue = maxOf(maxObservedQueue, outboundQueue.size)
            return true
        }
    }

    fun removePeriodicRestTasks() {
        synchronized(outboundQueue) {
            outboundQueue.removeIf { it is OutboundTask && it.path == PERIODIC_REST_TASK }
        }
    }

    internal class OutboundTask(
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

    companion object {
        private const val TAG = "WatchCoachCapture"
        const val MAX_OUTBOUND_QUEUE = 32
        const val LIVE_STATE_MIN_INTERVAL_MS = 1_000L
        const val PERIODIC_REST_TASK = "periodic-rest"
        const val IMMEDIATE_REST_TASK = "immediate-rest"
        const val TERMINAL_REST_TASK = "terminal-rest"
        const val SET_TELEMETRY_TASK = "set-telemetry"
        const val PRIORITY_CONTROL = 0
        const val PRIORITY_REP_LIVE = 1
        const val PRIORITY_CAPTURE = 2
        const val PRIORITY_LIVE = 3
    }
}
