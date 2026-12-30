package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.wear.remote.interactions.RemoteActivityHelper
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.ClockProbeProtocol
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WireCodec
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal class WatchAppConnection(
    context: Context,
    private val onStatus: (WatchAppStatus?) -> Unit,
) {
    // Built in MainActivity's field initializers, before the activity has a base context.
    private val app by lazy { context.applicationContext }
    private val presence = WatchAppPresence(capabilityRequired = BuildConfig.STORE_BUILD)
    private var connectedNodes = emptyList<String>()

    suspend fun monitor() {
        while (true) {
            val snapshot = withContext(Dispatchers.IO) { scan() }
            if (snapshot != null) {
                val (nodes, installed) = snapshot
                connectedNodes = nodes
                val prefs = app.getSharedPreferences("wear-sync", Context.MODE_PRIVATE)
                val usedWatch = prefs.contains("pairedAt") || prefs.contains("watchUiReadyAt")
                val now = SystemClock.elapsedRealtime()
                onStatus(presence.status(nodes, installed, now, usedWatch))
                val legacyNodes = nodes.filter { it !in installed.orEmpty() && presence.needsProbe(it, now) }
                if (legacyNodes.isNotEmpty()) probe(legacyNodes)
            }
            delay(POLL_MS)
        }
    }

    fun onReply(nodeId: String) {
        if (nodeId !in connectedNodes) return
        presence.recordReply(nodeId, SystemClock.elapsedRealtime())
        onStatus(WatchAppStatus.Connected)
    }

    fun openStore(nodeId: String) {
        if (!BuildConfig.STORE_BUILD) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${BuildConfig.APPLICATION_ID}"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val executor = ContextCompat.getMainExecutor(app)
        runCatching { RemoteActivityHelper(app, executor).startRemoteActivity(intent, nodeId) }
            .onSuccess { future ->
                future.addListener({
                    runCatching { future.get() }.onFailure { Log.w(TAG, "Watch Play Store did not open", it) }
                }, executor)
            }
            .onFailure { Log.w(TAG, "Watch Play Store request failed", it) }
    }

    private fun scan(): Pair<List<String>, Set<String>?>? {
        val nodes = runCatching {
            Tasks.await(Wearable.getNodeClient(app).connectedNodes, QUERY_SECONDS, TimeUnit.SECONDS)
        }.getOrNull() ?: return null
        if (nodes.isEmpty()) return emptyList<String>() to emptySet()
        val installed = runCatching {
            val query = Wearable.getCapabilityClient(app).getCapability(CAPABILITY, CapabilityClient.FILTER_ALL)
            Tasks.await(query, QUERY_SECONDS, TimeUnit.SECONDS).nodes.mapTo(hashSetOf()) { it.id }
        }.getOrNull()
        return nodes.sortedByDescending { it.isNearby }.map { it.id } to installed
    }

    private fun probe(nodes: List<String>) {
        // The shipped 0.2.50 watch answers this request even when its activity is closed.
        val request = ClockProbeProtocol.request(PROBE_SESSION, UUID.randomUUID().toString(),
            SystemClock.elapsedRealtimeNanos(), PROBE_SESSION, epochVerified = false)
        val payload = WireCodec.encode(request).toByteArray()
        runCatching {
            val messages = Wearable.getMessageClient(app)
            nodes.forEach { messages.sendMessage(it, WearSync.PATH_CLOCK_REQUEST, payload) }
        }.onFailure { Log.d(TAG, "Watch presence probe unavailable", it) }
    }

    companion object {
        const val PROBE_SESSION = "watch-app-presence"
        private const val CAPABILITY = "watchcoach_watch_app"
        private const val TAG = "WatchAppConnection"
        private const val POLL_MS = 6_000L
        private const val QUERY_SECONDS = 2L
    }
}
