package dev.kyungmin.watchcoach.wear

import android.content.SharedPreferences
import android.util.Log
import dev.kyungmin.watchcoach.core.SensorCaptureRecord
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates synchronous and asynchronous runtime state + capture chunk persistence
 * for [WearWorkoutService], preserving crash-safe chunk journals and retry ordering.
 */
internal class WearPersistenceCoordinator(
    private val filesDirProvider: () -> File,
    private val runtimePrefsProvider: () -> SharedPreferences,
    private val executorProvider: () -> ThreadPoolExecutor,
    private val captureRecords: ArrayList<SensorCaptureRecord>,
    private val captureChunkFiles: MutableList<File>,
    private val isServiceDestroyed: () -> Boolean,
    private val buildStateJson: () -> String,
    private val commandRevisionProvider: () -> Long,
    private val appliedCommandProvider: () -> String,
    private val nextChunkFileProvider: () -> File,
    private val onChunkIndexIncremented: () -> Unit,
) {
    private val persistenceLock = Any()
    private val pendingPersistenceTasks = AtomicInteger(0)
    private val failedAsyncChunks = ArrayList<PendingChunkWrite>()
    private var asyncRuntimeDirty = false

    val chunkJournal: File
        get() = File(filesDirProvider(), "capture-checkpoint.json")

    fun enqueueCheckpoint() {
        val executor = executorProvider()
        if (isServiceDestroyed() || executor.isShutdown) {
            flushCaptureChunk(alwaysPersistRuntime = true)
            return
        }
        val chunk = if (captureRecords.isNotEmpty()) {
            val records = captureRecords.toList()
            captureRecords.clear()
            buildChunkWrite(records)
        } else null
        val stateJson = chunk?.journalStateJson ?: buildStateJson()
        val request = PersistenceRequest(chunk, stateJson, commandRevisionProvider(), appliedCommandProvider())
        pendingPersistenceTasks.incrementAndGet()
        try {
            executor.execute {
                try {
                    runPersistenceRequest(request)
                } finally {
                    pendingPersistenceTasks.decrementAndGet()
                }
            }
        } catch (_: RejectedExecutionException) {
            try {
                runPersistenceRequest(request)
            } finally {
                pendingPersistenceTasks.decrementAndGet()
            }
        }
    }

    private fun buildChunkWrite(records: List<SensorCaptureRecord>): PendingChunkWrite {
        val chunk = nextChunkFileProvider()
        captureChunkFiles += chunk
        onChunkIndexIncremented()
        return PendingChunkWrite(chunk, records, buildStateJson())
    }

    private fun writeChunkToDisk(chunk: PendingChunkWrite): Boolean =
        WearCaptureStorage.writeChunkToDisk(chunkJournal, chunk)

    private fun retryFailedAsyncChunksLocked(): Boolean {
        if (failedAsyncChunks.isEmpty()) return true
        val remaining = ArrayList<PendingChunkWrite>()
        var ok = true
        for (chunk in failedAsyncChunks) {
            if (ok && writeChunkToDisk(chunk)) continue
            ok = false
            remaining += chunk
        }
        failedAsyncChunks.clear()
        failedAsyncChunks.addAll(remaining)
        return ok
    }

    private fun runPersistenceRequest(request: PersistenceRequest): Boolean = synchronized(persistenceLock) {
        if (!retryFailedAsyncChunksLocked()) {
            request.chunk?.let { failedAsyncChunks += it }
            asyncRuntimeDirty = true
            return false
        }
        if (request.chunk != null && !writeChunkToDisk(request.chunk)) {
            failedAsyncChunks += request.chunk
            asyncRuntimeDirty = true
            return false
        }
        val persisted = commitRuntimeState(request.stateJson, request.commandRevision, request.appliedCommand)
        asyncRuntimeDirty = !persisted
        persisted
    }

    fun drain(): Boolean {
        val executor = executorProvider()
        if (pendingPersistenceTasks.get() > 0 && !executor.isShutdown) {
            val barrier = CountDownLatch(1)
            try {
                executor.execute { barrier.countDown() }
                barrier.await()
            } catch (_: RejectedExecutionException) {
                // Executor shut down concurrently; verify retained chunks below.
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return synchronized(persistenceLock) { retryFailedAsyncChunksLocked() }
    }

    private fun commitRuntimeState(stateJson: String, commandRevision: Long, appliedCommand: String): Boolean = runCatching {
        val saved = runtimePrefsProvider().edit()
            .putString("state", stateJson)
            .putLong("commandRevision", commandRevision)
            .putString("lastAppliedCommand", appliedCommand)
            .commit()
        if (saved && chunkJournal.exists()) check(chunkJournal.delete()) { "Chunk checkpoint journal could not be retired" }
        saved
    }.onFailure { Log.e(TAG, "watch runtime persistence failed", it) }.getOrDefault(false)

    private fun persistRuntimeLocked(): Boolean {
        val saved = commitRuntimeState(buildStateJson(), commandRevisionProvider(), appliedCommandProvider())
        asyncRuntimeDirty = !saved
        return saved
    }

    fun persistRuntime(): Boolean {
        if (!drain()) return false
        return synchronized(persistenceLock) { persistRuntimeLocked() }
    }

    fun flushCaptureChunk(alwaysPersistRuntime: Boolean = false): Boolean {
        if (!drain()) return false
        if (captureRecords.isEmpty()) {
            val needsPersist = alwaysPersistRuntime || chunkJournal.isFile || synchronized(persistenceLock) { asyncRuntimeDirty }
            return !needsPersist || synchronized(persistenceLock) { persistRuntimeLocked() }
        }
        return synchronized(persistenceLock) {
            runCatching {
                val chunk = nextChunkFileProvider()
                val bytes = WearCaptureStorage.encodeRecords(captureRecords.toList())
                captureChunkFiles += chunk
                try {
                    WearCaptureStorage.commitChunkFiles(chunkJournal, chunk, buildStateJson(), bytes)
                } catch (error: Exception) {
                    captureChunkFiles.remove(chunk) // The original records remain in memory for a retry.
                    throw error
                }
                onChunkIndexIncremented()
                captureRecords.clear()
                persistRuntimeLocked()
            }.getOrElse {
                Log.e(TAG, "capture chunk flush failed", it)
                false
            }
        }
    }

    fun clearAsyncState() {
        drain()
        synchronized(persistenceLock) {
            failedAsyncChunks.clear()
            asyncRuntimeDirty = false
        }
    }

    companion object {
        private const val TAG = "WatchCoachCapture"
    }
}
