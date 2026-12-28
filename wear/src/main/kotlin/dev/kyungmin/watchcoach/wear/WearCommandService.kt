package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Build
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import androidx.core.content.ContextCompat
import dev.kyungmin.watchcoach.core.CardioCommand
import dev.kyungmin.watchcoach.core.CardioPhase
import dev.kyungmin.watchcoach.core.EmulatorBridgeClient
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WireCodec
import dev.kyungmin.watchcoach.core.WirePayloadKeys
import dev.kyungmin.watchcoach.core.PersonalCalibrationProfileCodec
import org.json.JSONObject
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class WearCommandService : WearableListenerService() {
    private var emulatorBridge: EmulatorBridgeClient? = null

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(WatchLanguage.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        dev.kyungmin.watchcoach.updates.OtaCoordinator.get(this).recover()
        if (Build.FINGERPRINT.contains("generic", true) || Build.MODEL.contains("sdk_gwear", true)) emulatorBridge = EmulatorBridgeClient { path, payload ->
            observeRestHeartbeat(path, payload, RestTelemetry.EMULATOR_PEER)
            handlePayload(path, payload)
        }.also { it.start() }
        sendPairHello()
    }

    override fun onDestroy() {
        emulatorBridge?.stop()
        emulatorBridge = null
        super.onDestroy()
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (dev.kyungmin.watchcoach.updates.OtaDataLayer.receive(this, event.path, String(event.data), event.sourceNodeId)) return
        if (event.path == WearSync.PATH_PATTERN_PROFILE) {
            receivePatternProfile(String(event.data), event.sourceNodeId)
            return
        }
        if (event.path == dev.kyungmin.watchcoach.core.CardioMeasurement.ACK) {
            CardioStore(this).acknowledgeMeasurement(String(event.data))
            return
        }
        if (event.path == dev.kyungmin.watchcoach.core.CardioRecord.ACK) {
            CardioStore(this).acknowledge(String(event.data))
            return
        }
        val payload = String(event.data)
        observeRestHeartbeat(event.path, payload, event.sourceNodeId)
        handlePayload(event.path, payload)
    }

    override fun onDataChanged(events: com.google.android.gms.wearable.DataEventBuffer) {
        dev.kyungmin.watchcoach.updates.OtaDataLayer.receive(this, events)
    }

    override fun onPeerConnected(peer: com.google.android.gms.wearable.Node) {
        super.onPeerConnected(peer)
        CardioStore(this).retry()
        dev.kyungmin.watchcoach.updates.OtaCoordinator.get(this).recover()
        askPhoneTime()
        if (hasPendingWorkout()) dispatchCommand("REST_LINK_READY", emptyList())
    }

    override fun onPeerDisconnected(peer: com.google.android.gms.wearable.Node) {
        super.onPeerDisconnected(peer)
        RestTelemetry.peers.forget(peer.id)
    }

    private fun observeRestHeartbeat(path: String, payload: String, nodeId: String) {
        if (path != WearSync.PATH_HEARTBEAT) return
        CardioStore(this).retry()
        RestTelemetry.peers.onHeartbeat(nodeId, payload, android.os.SystemClock.elapsedRealtime())
        PhoneDetectorSupport.onHeartbeat(this, payload)
        WearSync.phoneLanguage(payload)?.let { tag ->
            if (WatchLanguage.updatePhoneTag(this, tag)) {
                sendBroadcast(Intent(WatchLanguage.ACTION_LANGUAGE_CHANGED).setPackage(packageName))
            }
        }
    }

    private fun handlePayload(path: String, payload: String) {
        val receivedNs = android.os.SystemClock.elapsedRealtimeNanos()
        if (path == CardioCommand.CONTROL) {
            val command = runCatching { CardioCommand.decode(payload) }.getOrNull() ?: return
            val store = CardioStore(this)
            val current = store.current()
            if (current == null) {
                val strengthSession = getSharedPreferences("workout-runtime", MODE_PRIVATE).getString("state", null)
                    ?.let { runCatching { JSONObject(it).optString("session") }.getOrNull() }.orEmpty()
                if (strengthSession.isNotBlank() || !store.start(command)) {
                    if (store.closed(command.id)) store.sendState(command.copy(phase = CardioPhase.FINISHED))
                    return
                }
            } else if (current.id != command.id) return
            else if (current.editing) {
                check(store.save(current.settings))
                store.retry()
                store.sendState(current.copy(revision = maxOf(current.revision, command.revision)))
                return
            }
            val type = when (command.phase) {
                CardioPhase.RUNNING -> "SET"
                CardioPhase.PAUSED -> "SYNC"
                CardioPhase.FINISHED -> "COMPLETE"
            }
            val name = command.settings.machine.exerciseId
            val fields = WearSync.parse(WearSync.richCommand(type, command.id, name, name, 0, 0, null, 0,
                setId = command.id, attemptId = command.id)).toMutableList()
            while (fields.size <= 40) fields.add("")
            fields[11] = if (command.phase == CardioPhase.PAUSED) "PAUSED" else "WORKING"
            fields[27] = (command.phase == CardioPhase.PAUSED).toString()
            fields[28] = "HOLD"
            fields[30] = (if (command.phase == CardioPhase.PAUSED) command.elapsedMs else System.currentTimeMillis() - command.elapsedMs).toString()
            fields[40] = command.settings.encode()
            startWorkoutOwner(commandIntent(this, type, fields).putExtra("legacyCardio", payload)
                .putExtra("commandRevision", 0L))
            return
        }
        if (path == WatchHomeStore.PATH_OVERVIEW) {
            CardioStore(this).retry()
            if (WatchHomeStore(this).receiveOverview(payload))
                sendBroadcast(Intent(WatchHomeStore.ACTION_OVERVIEW).setPackage(packageName))
            return
        }
        if (path == WearSync.PATH_WORKOUT_OFFER) {
            runCatching { check(WatchWorkoutOutbox(this).receiveOffer(payload)) }.onSuccess {
                sendBroadcast(Intent(WearWorkoutService.ACTION_WORKOUT_CONTROL).setPackage(packageName))
            }
            return
        }
        if (path == WearSync.PATH_WORKOUT_CONTROL_ACK) {
            if (runCatching { dev.kyungmin.watchcoach.core.WatchWorkoutControlAck.decode(payload) }.isFailure) return
            startWorkoutOwner(Intent(this, WearWorkoutService::class.java)
                .putExtra(WearWorkoutService.EXTRA_COMMAND, "WORKOUT_CONTROL_ACK").putExtra("payload", payload))
            return
        }
        if (path == WearSync.PATH_PATTERN_PROFILE) {
            receivePatternProfile(payload, null)
            return
        }
        if (path == WearSync.PATH_CALIBRATION_CAMERA_STATE) {
            if (runCatching { dev.kyungmin.watchcoach.core.CalibrationCameraState.decode(payload) }.isFailure) return
            startWorkoutOwner(Intent(this, WearWorkoutService::class.java)
                .putExtra(WearWorkoutService.EXTRA_COMMAND, "CALIBRATION_CAMERA_STATE").putExtra("payload", payload))
            return
        }
        if (path == dev.kyungmin.watchcoach.core.WallClockProbe.PATH_REPLY) {
            PhoneClock(this).accept(payload)
            return
        }
        if (path == WearSync.PATH_HEARTBEAT || path == WearSync.PATH_PAIR) askPhoneTime()
        if (path == WearSync.PATH_CLOCK_REQUEST) {
            val reply = runCatching {
                val request = WireCodec.decode(payload)
                val epoch = WearClockEpoch.current(this)
                val reply = dev.kyungmin.watchcoach.core.ClockProbeProtocol.reply(request, receivedNs,
                    android.os.SystemClock.elapsedRealtimeNanos(), epoch.id, epoch.verified)
                WireCodec.encode(reply.copy(payload = reply.payload + mapOf("pairedReferenceSupported" to "true", "captureFormats" to "1,2",
                    "patternShadowCaptureSupported" to "true", "patternProfileFormat" to "1", "patternActiveBindingSupported" to "true",
                    "startWristContextFormat" to "1", "startDirectionProfileFormat" to "1", "tempoSettingsFormat" to "1", "calibrationCameraStateFormat" to "1")))
            }.getOrNull() ?: return
            replies.execute {
                runCatching { Tasks.await(Wearable.getNodeClient(this).connectedNodes, 2, TimeUnit.SECONDS).forEach { node ->
                    Tasks.await(Wearable.getMessageClient(this).sendMessage(node.id, WearSync.PATH_CLOCK_REPLY, reply.toByteArray()), 2, TimeUnit.SECONDS)
                } }
                emulatorBridge?.send(WearSync.PATH_CLOCK_REPLY, reply)
            }
            return
        }
        if (path == WearSync.PATH_MANUAL_ACK) {
            if (runCatching { dev.kyungmin.watchcoach.core.ManualSetAck.decode(payload) }.isFailure) return
            startWorkoutOwner(Intent(this, WearWorkoutService::class.java)
                .putExtra(WearWorkoutService.EXTRA_COMMAND, "MANUAL_ACK").putExtra("payload", payload))
            return
        }
        if (path == WearSync.PATH_PLAN) {
            val fingerprint = AwayWorkout.receive(this, payload) ?: return
            replies.execute {
                val ack = "1|$fingerprint"
                runCatching { Tasks.await(Wearable.getNodeClient(this).connectedNodes, 2, TimeUnit.SECONDS).forEach { node ->
                    Tasks.await(Wearable.getMessageClient(this).sendMessage(node.id, WearSync.PATH_PLAN_ACK, ack.toByteArray()), 2, TimeUnit.SECONDS)
                } }
                emulatorBridge?.send(WearSync.PATH_PLAN_ACK, ack)
            }
            return
        }
        if (path == WearSync.PATH_AWAY_ACK) {
            if (!hasPendingWorkout() || runCatching { dev.kyungmin.watchcoach.core.AwayAck.decode(payload) }.isFailure) return
            startWorkoutOwner(Intent(this, WearWorkoutService::class.java)
                .putExtra(WearWorkoutService.EXTRA_COMMAND, "AWAY_ACK").putExtra("payload", payload))
            return
        }
        if (path == WearSync.PATH_SET_RECORD) {
            if (runCatching { dev.kyungmin.watchcoach.core.SetRecordCommand.decode(payload) }.isFailure) return
            startWorkoutOwner(Intent(this, WearWorkoutService::class.java)
                .putExtra(WearWorkoutService.EXTRA_COMMAND, "SET_RECORD").putExtra("payload", payload))
            return
        }
        if (path == WearSync.PATH_SET_ACK) {
            // A delayed duplicate after cleanup has no completion left to acknowledge.
            if (!hasPendingWorkout()) return
            startWorkoutOwner(Intent(this, WearWorkoutService::class.java)
                .putExtra(WearWorkoutService.EXTRA_COMMAND, "SET_ACK").putExtra("payload", payload))
            return
        }
        if (path == WearSync.PATH_PROBE_START || path == WearSync.PATH_PROBE_STOP) {
            if (!BuildConfig.STORE_BUILD) handleProbe(start = path == WearSync.PATH_PROBE_START)
            return
        }
        if (path == WearSync.PATH_HEARTBEAT) {
            if (!hasPendingWorkout()) return
            dispatchCommand("HEARTBEAT", emptyList())
            return
        }
        if (path == WearSync.PATH_ACK_V3) {
            val envelope = runCatching { WireCodec.decode(payload) }.getOrNull() ?: return
            val captureId = envelope.payload[WirePayloadKeys.ACK_CAPTURE_ID] ?: return
            if (captureId !in pendingCaptureIds()) return
            dispatchCommand("CAPTURE_ACK", listOf(captureId))
            return
        }
        if (path == WearSync.PATH_PERSONAL_PROFILE) {
            val profile = runCatching { PersonalCalibrationProfileCodec.decode(payload) }.getOrNull() ?: return
            getSharedPreferences("personal-profiles", MODE_PRIVATE)
                .edit()
                .putString(profile.exerciseId, payload)
                .commit()
            return
        }
        if (path == WearSync.PATH_PERSONAL_PROFILE_DELETE) {
            val exerciseId = payload.trim()
            if (exerciseId.isBlank()) return
            getSharedPreferences("personal-profiles", MODE_PRIVATE)
                .edit()
                .remove(exerciseId)
                .commit()
            return
        }
        if (path != WearSync.PATH_COMMAND && path != WearSync.PATH_PAIR) return
        val fields = WearSync.parse(payload)
        if (path == WearSync.PATH_PAIR) {
            if (fields.getOrNull(1) == "phone") {
                WatchWorkoutOutbox(this).receivePhoneHello(fields)
                sendBroadcast(Intent(WearWorkoutService.ACTION_WORKOUT_CONTROL).setPackage(packageName))
            }
            // Discovery is already persisted above. Do not restore/destroy an idle workout owner for every hello.
            if (hasPendingWorkout()) dispatchCommand("HELLO", fields)
            return
        }
        if (fields.size < 2) return
        dispatchCommand(fields[1], fields)
    }

    private fun pendingCaptureIds() = getSharedPreferences("capture-outbox", MODE_PRIVATE)
        .getStringSet("pendingCaptureIds", emptySet()).orEmpty()

    private fun hasPendingWorkout(): Boolean {
        val state = getSharedPreferences("workout-runtime", MODE_PRIVATE).getString("state", null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        val ownsSession = state?.optString("session").orEmpty().isNotBlank()
        val hasCompletion = state != null && !state.isNull("pendingCompletion")
        val hasCaptures = pendingCaptureIds().isNotEmpty()
        // A chunk journal may be newer than preferences after an interrupted checkpoint.
        return ownsSession || hasCompletion || hasCaptures || AwayWorkout.waiting(state) || java.io.File(filesDir, "capture-checkpoint.json").isFile ||
            ManualSetOutbox(this).pending().isNotEmpty() || WatchWorkoutOutbox(this).pending().isNotEmpty()
    }

    private fun receivePatternProfile(payload: String, sourceNodeId: String?) {
        val command = runCatching { dev.kyungmin.watchcoach.core.PatternProfileCommand.decode(payload) }.getOrNull() ?: return
        val response = PatternProfileStore(this).stage(command).getOrElse {
            android.util.Log.w("WatchCoachPattern", "Profile staging failed; no acknowledgement sent", it)
            return
        }
        val encoded = response.encode()
        replies.execute {
            runCatching {
                val nodes = sourceNodeId?.takeIf { it.isNotBlank() }?.let(::listOf)
                    ?: Tasks.await(Wearable.getNodeClient(this).connectedNodes, 2, TimeUnit.SECONDS).map { it.id }
                nodes.forEach { node -> Tasks.await(Wearable.getMessageClient(this).sendMessage(node,
                    WearSync.PATH_PATTERN_PROFILE_ACK, encoded.toByteArray()), 2, TimeUnit.SECONDS) }
            }
            emulatorBridge?.send(WearSync.PATH_PATTERN_PROFILE_ACK, encoded)
        }
    }

    /** On connect and now and then while the phone sends its signal; an older phone never answers. */
    private fun askPhoneTime() {
        if (!PhoneClock(this).shouldAsk()) return
        val path = dev.kyungmin.watchcoach.core.WallClockProbe.PATH_REQUEST
        replies.execute {
            runCatching { Tasks.await(Wearable.getNodeClient(this).connectedNodes, 2, TimeUnit.SECONDS).forEach { node ->
                // Stamped here, so finding the phone is not counted as part of the trip.
                val request = dev.kyungmin.watchcoach.core.WallClockProbe.request(android.os.SystemClock.elapsedRealtime())
                Tasks.await(Wearable.getMessageClient(this).sendMessage(node.id, path, request.toByteArray()), 2, TimeUnit.SECONDS)
            } }
            emulatorBridge?.send(path, dev.kyungmin.watchcoach.core.WallClockProbe.request(android.os.SystemClock.elapsedRealtime()))
        }
    }

    private fun dispatchCommand(type: String, fields: List<String>) = startWorkoutOwner(commandIntent(this, type, fields))

    companion object {
        // Replies can outlive a listener instance. Reuse idle threads without queuing clock probes behind a slow ACK.
        private val replies = Executors.newCachedThreadPool { task -> Thread(task, "watchcoach-listener-reply") }

        /** The service's form of a phone command, its times on this watch's clock. */
        internal fun commandIntent(context: android.content.Context, type: String, fields: List<String>): Intent {
            val clock = PhoneClock(context)
            return Intent(context, WearWorkoutService::class.java).apply {
                putExtra(WearWorkoutService.EXTRA_COMMAND, type)
                if (type == "CAPTURE_ACK") {
                    putExtra("captureId", fields.firstOrNull().orEmpty())
                } else if (fields.firstOrNull() == "2") {
                    putExtra("session", fields.getOrNull(2).orEmpty())
                    putExtra("exerciseId", fields.getOrNull(3).orEmpty())
                    putExtra("exerciseName", fields.getOrNull(4).orEmpty())
                    putExtra("setIndex", fields.getOrNull(5)?.toIntOrNull() ?: 0)
                    putExtra("targetReps", fields.getOrNull(6)?.toIntOrNull() ?: 10)
                    putExtra("weightKg", fields.getOrNull(7)?.toDoubleOrNull() ?: Double.NaN)
                    putExtra("restSeconds", fields.getOrNull(8)?.toIntOrNull() ?: 60)
                    putExtra("restEndAtMs", clock.toWatch(fields.getOrNull(9)?.toLongOrNull() ?: 0L))
                    putExtra("commandRevision", fields.getOrNull(10)?.toLongOrNull() ?: 0L)
                    putExtra("syncPhase", fields.getOrNull(11).orEmpty())
                    putExtra("pausedRestRemainingMs", fields.getOrNull(12)?.toLongOrNull() ?: 0L)
                    putExtra("setId", fields.getOrNull(13).orEmpty())
                    putExtra("attemptId", fields.getOrNull(14).orEmpty())
                    putExtra("patternShadowCommandId", fields.getOrNull(15).orEmpty())
                    putExtra("patternBinding", fields.getOrNull(16).orEmpty())
                    putExtra("patternWearing", fields.getOrNull(17).orEmpty())
                    putExtra("patternSelectionMode", fields.getOrNull(18).orEmpty())
                    putExtra("startWristContext", fields.getOrNull(19).orEmpty())
                    putExtra("startDirectionSnapshot", fields.getOrNull(20).orEmpty())
                    putExtra("tempoSettings", fields.getOrNull(21).orEmpty())
                    putExtra("unilateralProgress", fields.getOrNull(24).orEmpty())
                    // Running clocks are moments (the phone's); paused ones are durations.
                    val running = fields.getOrNull(27) != "true"
                    val setClock = fields.getOrNull(25)?.toLongOrNull() ?: -1L
                    putExtra("setClockValue", if (running) clock.toWatch(setClock) else setClock)
                    putExtra("setClockTotal", fields.getOrNull(26)?.toLongOrNull() ?: 1L)
                    putExtra("setClockPaused", fields.getOrNull(27) == "true")
                    putExtra("holdExercise", fields.getOrNull(28) == "HOLD")
                    val machine = dev.kyungmin.watchcoach.core.CardioMachine.fromId(fields.getOrNull(3).orEmpty())
                    if (machine != null) {
                        val settings = fields.getOrNull(40)?.takeIf { it.isNotEmpty() }?.let {
                            dev.kyungmin.watchcoach.core.CardioSettings.decode(it)
                        } ?: dev.kyungmin.watchcoach.core.CardioSettings(machine)
                        require(settings.machine == machine)
                        putExtra("cardioSettings", settings.encode())
                    }
                    putExtra("holdTargetSeconds", fields.getOrNull(29)?.toIntOrNull() ?: if (machine != null) Int.MAX_VALUE else 30)
                    val holdClock = fields.getOrNull(30)?.toLongOrNull() ?: -1L
                    putExtra("holdClockValue", if (running) clock.toWatch(holdClock) else holdClock)
                    WearSync.repAdjustment(fields)?.let { putExtra("repAdjustment", it) }
                    WearSync.lastSetReps(fields)?.let { putExtra("lastSetReps", it) }
                    WearSync.lastSetWeight(fields)?.let { putExtra("lastSetWeight", it) }
                    WearSync.lastSetIdentity(fields)?.let { (lastSetId, lastSetAttemptId) ->
                        putExtra("lastSetId", lastSetId); putExtra("lastSetAttemptId", lastSetAttemptId)
                    }
                    if (WearSync.restSkipped(fields)) putExtra("restSkipped", true)
                    if (WearSync.mayGoOn(fields)) putExtra("mayGoOn", true)
                    WearSync.doneAttempts(fields)?.let { putExtra("doneAttempts", it.toTypedArray()) }
                    val (targetUnit, previousUnit) = WearSync.weightUnits(fields)
                    putExtra("weightUnit", targetUnit.label)
                    putExtra("previousWeightUnit", previousUnit.label)
                    if (fields.getOrNull(22)?.toLongOrNull() != null) putExtra("restRev", fields[22].toLong())
                    putExtra("watchRestSeq", fields.getOrNull(23)?.toLongOrNull() ?: 0L)
                } else {
                    putExtra("session", fields.getOrNull(2).orEmpty())
                    putExtra("exerciseId", fields.getOrNull(3).orEmpty())
                    putExtra("setIndex", fields.getOrNull(4)?.toIntOrNull() ?: 0)
                    putExtra("targetReps", fields.getOrNull(5)?.toIntOrNull() ?: 10)
                }
            }
        }
    }

    private fun startWorkoutOwner(intent: Intent) {
        try { ContextCompat.startForegroundService(this, intent) }
        catch (error: RuntimeException) {
            // The sender's durable outbox retries: starting the service is never an application ACK.
            LocalExitDiagnostics.event("service-launch-failed", "", "UNAVAILABLE", 0, error)
            android.util.Log.e("WatchCoachWear", "Workout service launch deferred; no command acknowledgement", error)
        }
    }

    /** The phone's probe screen opened or closed: stream (or stop) without anyone touching the watch. */
    private fun handleProbe(start: Boolean) {
        val service = Intent(this, ProbeService::class.java)
        if (!start) {
            stopService(service)
            return
        }
        if (!ProbeStatus.running) runCatching { ContextCompat.startForegroundService(this, service) }
        // Bring the probe screen up when the system lets us (the app is on screen); the ongoing activity covers the rest.
        runCatching {
            startActivity(
                Intent(this, ProbeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
    }

    private fun sendPairHello() {
        replies.execute {
            runCatching {
                emulatorBridge?.send(WearSync.PATH_PAIR, WearSync.hello("watch"))
            }
        }
    }
}
