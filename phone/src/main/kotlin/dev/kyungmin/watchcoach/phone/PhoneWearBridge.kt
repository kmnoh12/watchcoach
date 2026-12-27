package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.EmulatorBridgeClient
import dev.kyungmin.watchcoach.core.WearSync
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PhoneWearBridge(
    private val context: Context,
    private val connectedNodes: () -> List<String> = {
        Tasks.await(Wearable.getNodeClient(context).connectedNodes, 2, TimeUnit.SECONDS).map { it.id }
    },
    private val sendToNode: (nodeId: String, path: String, payload: String) -> Unit = { nodeId, path, payload ->
        Tasks.await(Wearable.getMessageClient(context).sendMessage(nodeId, path, payload.toByteArray()), 2, TimeUnit.SECONDS)
    },
) {
    private val emulatorBridge = EmulatorBridgeClient { _, _ -> }
    private val recordOutbox = PhoneRecordOutbox(context)
    private val commandOutbox = PhoneCommandOutbox(context)
    private val queueLock = Any()
    private val pendingMessages = linkedMapOf<String, Pair<String, String>>()
    private var draining = false
    private var closed = false
    private val outboundExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "watchcoach-phone-wear-outbound").apply { isDaemon = true }
    }

    fun sendHello() {
        sendPath(WearSync.PATH_PAIR, WearSync.hello("phone") + "|WORKOUT_CONTROL_V1")
    }

    fun sendStart(
        sessionId: String,
        exerciseId: String,
        exerciseName: String,
        setIndex: Int,
        targetReps: Int,
        weightKg: Double?,
        restSeconds: Int,
    ) {
        sendPath(
            WearSync.PATH_COMMAND,
            WearSync.richCommand("START", sessionId, exerciseId, exerciseName, setIndex, targetReps, weightKg, restSeconds),
        )
    }

    fun sendSet(
        sessionId: String,
        exerciseId: String,
        exerciseName: String,
        setIndex: Int,
        targetReps: Int,
        weightKg: Double?,
        restSeconds: Int,
    ) {
        sendPath(
            WearSync.PATH_COMMAND,
            WearSync.richCommand("SET", sessionId, exerciseId, exerciseName, setIndex, targetReps, weightKg, restSeconds),
        )
    }

    fun sendRest(sessionId: String, restSeconds: Int, restEndAtMs: Long) {
        sendPath(
            WearSync.PATH_COMMAND,
            WearSync.richCommand("REST", sessionId, "", "", 0, 0, null, restSeconds, restEndAtMs),
        )
    }

    fun sendPause(sessionId: String) = sendLifecycle("PAUSE", sessionId)

    fun sendResume(sessionId: String) = sendLifecycle("RESUME", sessionId)

    fun sendStop(sessionId: String) = sendLifecycle("STOP", sessionId)

    fun sendComplete(sessionId: String) = sendLifecycle("COMPLETE", sessionId)

    /** Also names the detector changes and active app language this phone uses. */
    internal fun heartbeatPayload() = WearSync.heartbeat(
        "phone",
        compactRest = true,
        detectors = dev.kyungmin.watchcoach.core.DetectorCompatibility.announced,
        languageTag = AppLanguage.effectiveTag(context),
        compactSet = true,
    )

    private val planSender = WatchPlanSender(context)

    /** With the heartbeat: the coming sets, only when they changed, so the watch can go on if it loses this phone. */
    fun sendPlanIfChanged() {
        runCatching { planSender.due()?.let { dispatch(WearSync.PATH_PLAN, it) } }
            .onFailure { Log.w("WatchCoachEvent", "workout plan for the watch deferred", it) }
    }

    fun sendHeartbeat() {
        sendPath(WearSync.PATH_HEARTBEAT, heartbeatPayload())
        retryPendingCommand()
    }

    fun retryPendingCommand() {
        PhoneCardio(context).pending().forEach { command ->
            dispatch(dev.kyungmin.watchcoach.core.CardioCommand.CONTROL, command.encode())
        }
        runCatching { recordOutbox.pending()?.let { dispatch(WearSync.PATH_SET_RECORD, it) } }
            .onFailure { Log.w("WatchCoachEvent", "record retry retained", it) }
        runCatching { commandOutbox.pendingForDelivery()?.let { dispatch(WearSync.PATH_COMMAND, it) } }
            .onFailure { Log.w("WatchCoachEvent", "command retry retained", it) }
        PatternTransferOutbox(context).pending().onSuccess { commands ->
            commands.forEach { command ->
                runCatching { dispatch(WearSync.PATH_PATTERN_PROFILE, command.encode()) }
                    .onFailure { Log.w("WatchCoachEvent", "profile transfer retained", it) }
            }
        }.onFailure { Log.w("WatchCoachEvent", "profile transfers retained until recovery", it) }
    }

    fun hasPendingDelivery(): Boolean = synchronized(queueLock) { draining || pendingMessages.isNotEmpty() }

    fun sendRaw(path: String, payload: String) = sendPath(path, payload)

    /** Run after the already-queued STOP drain, rather than dropping it during Service teardown. */
    fun closeAfterPendingDelivery() {
        outboundExecutor.execute(::close)
    }

    fun close() {
        synchronized(queueLock) { closed = true; pendingMessages.clear() }
        outboundExecutor.shutdown()
        emulatorBridge.stop()
    }

    private fun sendLifecycle(type: String, sessionId: String) {
        sendPath(WearSync.PATH_COMMAND, WearSync.command(type, sessionId, "", 0, 0))
    }

    private fun sendPath(path: String, payload: String) {
        if (path == WearSync.PATH_SET_RECORD) {
            runCatching { recordOutbox.enqueue(payload)?.let { dispatch(path, it) } }
                .onFailure {
                    Log.w("WatchCoachEvent", "record announcement retained; state unchanged", it)
                    PhoneWorkoutService.notifyCommandRejected(context, "OUTBOX")
                }
            return
        }
        if (path != WearSync.PATH_COMMAND) { dispatch(path, payload); return }
        val durable = runCatching {
            val fields = WearSync.parse(payload)
            val active = SessionStore(context).loadActive().getOrThrow()?.takeIf { it.sessionId == fields.getOrNull(2) }
            val timed = if (active != null && fields.getOrNull(1) in setOf("START", "SET", "SYNC", "PAUSE", "RESUME"))
                WearSync.withSetClock(payload, active, System.currentTimeMillis(), ManualAutoFinishSetting.isEnabled(context)) else payload
            commandOutbox.enqueue(WorkoutWearingStore(context).bind(timed).getOrThrow())
        }.getOrElse {
            Log.w("WatchCoachEvent", "watch command was not frozen; state retained", it)
            PhoneWorkoutService.notifyCommandRejected(context, "BINDING")
            return
        }
        dispatch(path, durable)
    }

    private fun dispatch(path: String, payload: String) {
        val key = runCatching {
            when {
                path == dev.kyungmin.watchcoach.core.CardioCommand.CONTROL -> "$path:${payload.substringBefore('|')}"
                path == WearSync.PATH_COMMAND && WearSync.parse(payload).getOrNull(1) == "QUERY" -> "$path:query"
                path == WearSync.PATH_PATTERN_PROFILE -> {
                    val profile = dev.kyungmin.watchcoach.core.PatternProfileCommand.decode(payload)
                    val channel = if (profile.operation == dev.kyungmin.watchcoach.core.PatternProfileOperation.SHADOW) "shadow" else "active"
                    "$path:$channel:${profile.runtime.compatibility}"
                }
                else -> path
            }
        }.getOrElse {
            Log.w("WatchCoachEvent", "outbound message rejected before queueing path=$path", it)
            return
        }
        synchronized(queueLock) {
            if (closed) return
            pendingMessages[key] = path to payload
            if (draining) return
            draining = true
            outboundExecutor.execute(::drain)
        }
    }

    /** Coalesce repeated heartbeats/desired state while the link is down; never grow an unbounded task backlog. */
    private fun drain() {
        while (true) {
            val message = synchronized(queueLock) {
                val entry = pendingMessages.entries.minByOrNull {
                    when (it.value.first) { WearSync.PATH_SET_ACK, WearSync.PATH_AWAY_ACK -> 0; WearSync.PATH_COMMAND -> 1; else -> 2 }
                }
                if (entry == null || closed) { draining = false; return }
                pendingMessages.remove(entry.key)
                entry.value
            }
            val path = message.first
            val commandType = runCatching { WearSync.parse(message.second).getOrNull(1) }.getOrNull()
            val payload = if (path == dev.kyungmin.watchcoach.core.CardioCommand.CONTROL) {
                PhoneCardio(context).pendingFor(message.second.substringBefore('|'))?.encode() ?: continue
            } else if (path == WearSync.PATH_COMMAND && commandType != "QUERY") {
                commandOutbox.pendingForDelivery() ?: continue
            } else if (path == WearSync.PATH_PATTERN_PROFILE) {
                val decoded = runCatching { dev.kyungmin.watchcoach.core.PatternProfileCommand.decode(message.second) }
                if (decoded.isFailure) {
                    Log.w("WatchCoachEvent", "stored profile transfer retained", decoded.exceptionOrNull())
                    continue
                }
                val requested = decoded.getOrThrow()
                val current = PatternTransferOutbox(context).pending().getOrNull()
                    ?.singleOrNull { it.commandId == requested.commandId } ?: continue
                if (current != requested) continue
                current.encode()
            } else if (path == WearSync.PATH_SET_RECORD) {
                recordOutbox.pending()?.takeIf { it == message.second } ?: continue
            } else message.second
            val nodes = runCatching { connectedNodes() }.getOrElse {
                Log.w("WatchCoachEvent", "watch command delivery deferred path=$path", it)
                emptyList()
            }
            nodes.forEach { node ->
                if (path == WearSync.PATH_COMMAND && commandType != "QUERY" && !commandOutbox.shouldDeliverTo(node, payload)) {
                    return@forEach
                }
                runCatching { sendToNode(node, path, payload) }
                    .onFailure { Log.w("WatchCoachEvent", "watch command delivery deferred node=$node path=$path", it) }
            }
            // Deterministic local-emulator path. The host relay is only used
            // for the two emulator instances and never for a real Watch8.
            if (Build.FINGERPRINT.contains("generic", true) || Build.MODEL.contains("sdk", true)) emulatorBridge.send(path, payload)
        }
    }
}
