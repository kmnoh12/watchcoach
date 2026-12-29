package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.EmulatorBridgeClient
import dev.kyungmin.watchcoach.core.WearSync
import java.io.File
import java.io.FileNotFoundException
import java.util.Base64
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns raw capture upload scheduling, phone ACK handling, Wearable DataItem cleanup,
 * and capture storage reporting for [WearWorkoutService].
 */
internal class WearCaptureTransferCoordinator(
    private val context: Context,
    private val handler: Handler,
    private val pendingCaptureRetry: Runnable,
    private val capturePrefsProvider: () -> SharedPreferences,
    private val executorProvider: () -> ThreadPoolExecutor,
    private val emulatorBridge: EmulatorBridgeClient,
    private val isEmulator: () -> Boolean,
    private val isServiceDestroyed: () -> Boolean,
    private val isPaired: () -> Boolean,
    private val drainPersistence: () -> Boolean,
    private val chunkFilesProvider: () -> List<File>,
    private val captureRecoveryErrorProvider: () -> String?,
    private val onPendingDrained: () -> Unit,
) {
    private val dataCleanupInFlight = AtomicBoolean(false)
    private val captureSendInFlight = mutableSetOf<String>()
    private val captureBackoff = DeliveryBackoff()

    fun pendingIds(): Set<String> = capturePrefsProvider().getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty()

    fun hasPendingCaptures(): Boolean = pendingIds().isNotEmpty()

    fun resetBackoffAndRetry() {
        captureBackoff.reset()
        handler.removeCallbacks(pendingCaptureRetry)
        retryDataCleanup()
        retryPendingCaptures()
    }

    fun sendCaptureToPhone(capture: SavedCapture) = queueCaptureTransfer(capture.captureId) { capture }

    /** Reserve on the owner thread; load and encode at most once on the bounded transfer worker. */
    fun queueCaptureTransfer(captureId: String, load: () -> SavedCapture) {
        if (isServiceDestroyed() || !captureSendInFlight.add(captureId)) return
        submitCaptureTransfer(captureId) {
            if (isServiceDestroyed()) return@submitCaptureTransfer
            val emulator = isEmulator()
            var missingOriginal = false
            runCatching {
                val capture = load()
                check(captureId in pendingIds()) { "Capture already acknowledged" }
                if (emulator) {
                    // Base64 is only the emulator relay format. Physical watches send the original Asset bytes.
                    val payload = listOf(
                        captureId,
                        Base64.getEncoder().encodeToString(capture.manifest.toByteArray(Charsets.UTF_8)),
                        Base64.getEncoder().encodeToString(capture.bytes),
                    ).joinToString("|")
                    val relayWrite = emulatorBridge.send(WearSync.PATH_CAPTURE_ASSET_EMULATOR, payload)
                    Log.i(TAG, "capture send id=$captureId emulator=true relayWrite=$relayWrite bytes=${capture.bytes.size}")
                } else {
                    val request = PutDataMapRequest.create(WearSync.captureAssetPath(captureId))
                    request.dataMap.putString("wireManifest", capture.manifest)
                    request.dataMap.putAsset("captureAsset", Asset.createFromBytes(capture.bytes))
                    // An older phone reads only the two entries above. The log never pushes the item over the 100 KB Data Layer limit.
                    capture.heartLog?.takeIf { it.size <= WearSync.MAX_HEART_LOG_BYTES && it.size + capture.manifest.length < 90_000 }?.let { request.dataMap.putByteArray(WearSync.KEY_HEART_LOG, it) }
                    request.dataMap.putLong("updatedAt", System.currentTimeMillis())
                    Tasks.await(
                        Wearable.getDataClient(context).putDataItem(request.asPutDataRequest().setUrgent()),
                        CAPTURE_TRANSFER_TIMEOUT_MS,
                        TimeUnit.MILLISECONDS,
                    )
                }
            }.onFailure {
                missingOriginal = it is FileNotFoundException
                Log.w(TAG, "capture transfer deferred id=$captureId", it)
            }
            handler.post {
                if (isServiceDestroyed()) return@post
                val settle = Runnable {
                    captureSendInFlight.remove(captureId)
                    if (isServiceDestroyed()) return@Runnable
                    // Neither a relay write nor a DataItem write is a durable phone ACK.
                    val prefs = capturePrefsProvider()
                    val pending = prefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().contains(captureId)
                    if (pending && !missingOriginal) schedulePendingCaptureRetry()
                    else if (!pending && !emulator && prefs.getString(KEY_ACKED_CAPTURE_IDS, "").orEmpty().lines().contains(captureId)) {
                        val cleanup = prefs.getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty().toMutableSet()
                        cleanup.add(captureId)
                        if (prefs.edit().putStringSet(KEY_PENDING_DATA_CLEANUP, cleanup).commit()) retryDataCleanup()
                    }
                }
                settle.run()
            }
        }
    }

    private fun submitCaptureTransfer(captureId: String, action: () -> Unit) {
        try {
            executorProvider().execute(Runnable { action() })
        } catch (error: RejectedExecutionException) {
            captureSendInFlight.remove(captureId)
            Log.w(TAG, "capture upload queue full id=$captureId", error)
            schedulePendingCaptureRetry()
        }
    }

    private fun schedulePendingCaptureRetry() {
        if (isServiceDestroyed() || handler.hasCallbacks(pendingCaptureRetry)) return
        handler.postDelayed(pendingCaptureRetry, captureBackoff.next(isPaired()))
    }

    fun acknowledgeCapture(captureId: String) {
        if (!captureId.matches(Regex("[A-Za-z0-9._-]{1,160}"))) return
        val prefs = capturePrefsProvider()
        val pending = prefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().toMutableSet()
        if (!pending.remove(captureId)) return
        val cleanup = prefs.getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty().toMutableSet()
        if (!isEmulator()) cleanup.add(captureId)
        val acked = (prefs.getString(KEY_ACKED_CAPTURE_IDS, "").orEmpty().lines().filter { it.isNotBlank() } + captureId).distinct().takeLast(256)
        check(
            prefs.edit()
                .putStringSet(KEY_PENDING_CAPTURE_IDS, pending)
                .putStringSet(KEY_PENDING_DATA_CLEANUP, cleanup)
                .putString(KEY_ACKED_CAPTURE_IDS, acked.joinToString("\n"))
                .commit(),
        ) { "Failed to persist capture acknowledgement" }
        context.deleteFile("$captureId.kcs")
        context.deleteFile("$captureId.manifest")
        context.deleteFile("$captureId.heart")
        captureSendInFlight.remove(captureId)
        retryDataCleanup()
        writeStorageReport()
        if (pending.isEmpty()) {
            handler.removeCallbacks(pendingCaptureRetry)
            captureBackoff.reset()
        }
        onPendingDrained()
    }

    /** Only transport copies with a durable phone ACK may be removed. Failed removals stay queued. */
    fun retryDataCleanup() {
        if (isServiceDestroyed() || !dataCleanupInFlight.compareAndSet(false, true)) return
        val prefs = capturePrefsProvider()
        val id = prefs.getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty().firstOrNull()
        if (id == null) {
            dataCleanupInFlight.set(false)
            return
        }
        val settled = AtomicBoolean(false)
        val timeout = Runnable {
            if (settled.compareAndSet(false, true)) {
                dataCleanupInFlight.set(false)
                Log.w(TAG, "DataItem cleanup timed out; retained id=$id")
            }
        }
        handler.postDelayed(timeout, CAPTURE_TRANSFER_TIMEOUT_MS)
        runCatching {
            val uri = Uri.parse("wear://*${WearSync.captureAssetPath(id)}")
            Wearable.getDataClient(context)
                .deleteDataItems(uri, DataClient.FILTER_LITERAL)
                .addOnCompleteListener { task ->
                    if (!settled.compareAndSet(false, true)) return@addOnCompleteListener
                    handler.removeCallbacks(timeout)
                    dataCleanupInFlight.set(false)
                    if (task.isSuccessful) {
                        val raw = File(context.filesDir, "$id.kcs")
                        val manifest = File(context.filesDir, "$id.manifest")
                        val heart = WearCaptureStorage.heartLogFile(context.filesDir, id)
                        if ((heart.isFile && !heart.delete()) || (raw.isFile && !raw.delete()) || (manifest.isFile && !manifest.delete())) return@addOnCompleteListener
                        val latest = capturePrefsProvider().getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty().toMutableSet()
                        latest.remove(id)
                        if (capturePrefsProvider().edit().putStringSet(KEY_PENDING_DATA_CLEANUP, latest).commit()) {
                            writeStorageReport()
                            retryDataCleanup()
                        }
                    } else Log.w(TAG, "Acknowledged DataItem cleanup deferred id=$id", task.exception)
                }
        }.onFailure {
            if (settled.compareAndSet(false, true)) {
                handler.removeCallbacks(timeout)
                dataCleanupInFlight.set(false)
            }
            Log.w(TAG, "DataItem cleanup retained id=$id", it)
        }
    }

    fun writeStorageReport() {
        runCatching {
            drainPersistence()
            val prefs = capturePrefsProvider()
            WearCaptureStorage.writeStorageReport(
                filesDir = context.filesDir,
                pending = prefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty(),
                cleanup = prefs.getStringSet(KEY_PENDING_DATA_CLEANUP, emptySet()).orEmpty(),
                chunkFiles = chunkFilesProvider(),
                captureRecoveryError = captureRecoveryErrorProvider(),
            )
        }.onFailure { Log.w(TAG, "Watch storage report unavailable", it) }
    }

    fun rememberPendingCapture(captureId: String) {
        val prefs = capturePrefsProvider()
        val pending = prefs.getStringSet(KEY_PENDING_CAPTURE_IDS, emptySet()).orEmpty().toMutableSet()
        if (pending.add(captureId)) {
            check(prefs.edit().putStringSet(KEY_PENDING_CAPTURE_IDS, pending).commit()) { "Failed to save pending capture" }
        }
    }

    fun retryPendingCaptures() {
        pendingIds().forEach { captureId ->
            queueCaptureTransfer(captureId) {
                WearCaptureStorage.loadPendingCapture(context.filesDir, captureId)
            }
        }
    }

    companion object {
        private const val TAG = "WatchCoachCapture"
        const val CAPTURE_PREFS = "capture-outbox"
        const val KEY_PENDING_CAPTURE_IDS = "pendingCaptureIds"
        const val KEY_PENDING_DATA_CLEANUP = "pendingDataCleanup"
        const val KEY_ACKED_CAPTURE_IDS = "ackedCaptureIds"
        const val CAPTURE_TRANSFER_TIMEOUT_MS = 12_000L
    }
}
