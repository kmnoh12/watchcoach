package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.InsertRecordsResponse
import android.health.connect.RecordIdFilter
import android.health.connect.datatypes.ActiveCaloriesBurnedRecord
import android.health.connect.datatypes.ExerciseSessionRecord
import android.health.connect.datatypes.HeartRateRecord
import android.health.connect.datatypes.Record
import android.os.Build
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object HealthExport {
    private val scope = CoroutineScope(Dispatchers.IO)
    private val sending = Mutex()

    fun changed(context: Context, id: String, finishedAt: Long? = null, deleted: Boolean = false) {
        if (Build.VERSION.SDK_INT < 34) return
        val app = context.applicationContext
        runCatching {
            if (HealthQueue(app).mark(id, finishedAt, deleted)) send(app, id)
        }
    }

    fun retry(context: Context) {
        if (Build.VERSION.SDK_INT < 34) return
        send(context.applicationContext, null)
    }

    @RequiresApi(34)
    private fun send(app: Context, only: String?) {
        scope.launch {
            sending.withLock {
                val queue = HealthQueue(app)
                if (!queue.enabled()) return@withLock
                val manager = app.getSystemService(HealthConnectManager::class.java) ?: return@withLock
                val writer = PlatformHealthWriter(manager)
                for ((id, revision) in queue.pending()) {
                    if (only == null || only == id) {
                        runCatching { queue.deliver(id, revision, writer) }
                    }
                }
            }
        }
    }
}

internal class HealthQueue(private val app: Context) {
    private val prefs = app.getSharedPreferences("health-connect", Context.MODE_PRIVATE)

    fun enable(at: Long) = prefs.edit().putLong("since", at).commit()
    fun disable() = prefs.edit().remove("since").apply()

    fun enabled(): Boolean {
        if (!prefs.contains("since")) return false
        if (healthPermissions.all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) return true
        disable()
        return false
    }

    fun pending(): Map<String, Long> = prefs.all.filterKeys { it.startsWith("pending:") }
        .mapKeys { it.key.removePrefix("pending:") }.mapValues { it.value as Long }

    // A previously saved workout cannot become eligible just because the user edited it.
    fun mark(id: String, finishedAt: Long?, deleted: Boolean = false): Boolean = synchronized(lock) {
        val since = prefs.getLong("since", Long.MAX_VALUE)
        if (since == Long.MAX_VALUE && !deleted) return@synchronized false
        val previous = prefs.getLong("version:$id", 0)
        if (previous == 0L && (finishedAt == null || finishedAt < since)) return@synchronized false
        val edit = prefs.edit().putLong("version:$id", previous + 1).putLong("pending:$id", previous + 1)
        if (finishedAt != null) edit.putLong("end:$id", finishedAt)
        edit.apply()
        since != Long.MAX_VALUE
    }

    @RequiresApi(34)
    suspend fun deliver(id: String, version: Long, writer: HealthWriter) {
        if (prefs.getLong("pending:$id", 0) != version) return
        val store = FinishedWorkoutStore(app)
        val saved = store.evidenceForSessions(setOf(id)).singleOrNull()
        val records = if (saved == null) {
            check(!store.has(id))
            emptyList()
        } else {
            val end = prefs.getLong("end:$id", saved.finishedAtMs)
            val points = WorkoutVitalsStore(app).summary(id, saved.snapshot.startedAtMs, end).points
            val kcal = runCatching {
                val fallback = UserProfileStore(app).profileForSession(id)
                val profile = WorkoutWearingStore(app).frozenBodyProfile(id, fallback).getOrThrow()
                (WorkoutEnergyStore(app).estimate(saved, profile, persist = false).opt("active_kcal") as? Number)?.toInt()
            }.getOrNull()
            healthRecords(saved.copy(finishedAtMs = end), points, kcal, version)
        }
        val keys = records.mapTo(mutableSetOf()) { it.key() }
        val known = prefs.getStringSet("keys:$id", emptySet()).orEmpty()
        // Journal the possible IDs first. A crash after insertion must still allow deletion.
        check(prefs.edit().putStringSet("keys:$id", known + keys).commit())
        if (records.isNotEmpty()) writer.insert(records)
        val obsolete = known - keys
        if (obsolete.isNotEmpty()) writer.delete(obsolete)
        synchronized(lock) {
            if (prefs.getLong("pending:$id", 0) != version) return
            val edit = prefs.edit().remove("pending:$id")
            if (saved == null) edit.remove("version:$id").remove("keys:$id").remove("end:$id")
            else edit.putStringSet("keys:$id", keys)
            edit.apply()
        }
    }

    companion object { private val lock = Any() }
}

@RequiresApi(34)
private fun Record.key(): String {
    val type = when (this) {
        is ExerciseSessionRecord -> "exercise"
        is HeartRateRecord -> "heart"
        is ActiveCaloriesBurnedRecord -> "energy"
        else -> error("Unknown record")
    }
    return "$type:${metadata.clientRecordId}"
}

internal interface HealthWriter {
    suspend fun insert(records: List<Record>)
    suspend fun delete(keys: Set<String>)
}

@RequiresApi(34)
private class PlatformHealthWriter(private val manager: HealthConnectManager) : HealthWriter {
    override suspend fun insert(records: List<Record>) {
        await<InsertRecordsResponse> { manager.insertRecords(records, Runnable::run, it) }
    }

    override suspend fun delete(keys: Set<String>) {
        val filters = keys.map { key ->
            val type = when (key.substringBefore(':')) {
                "exercise" -> ExerciseSessionRecord::class.java
                "heart" -> HeartRateRecord::class.java
                "energy" -> ActiveCaloriesBurnedRecord::class.java
                else -> error("Unknown record")
            }
            RecordIdFilter.fromClientRecordId(type, key.substringAfter(':'))
        }
        await<Void?> { manager.deleteRecords(filters, Runnable::run, it) }
    }

    private suspend fun <T> await(call: (OutcomeReceiver<T, HealthConnectException>) -> Unit) =
        suspendCancellableCoroutine<T> { continuation ->
            call(object : OutcomeReceiver<T, HealthConnectException> {
                override fun onResult(result: T) = continuation.resume(result)
                override fun onError(error: HealthConnectException) = continuation.resumeWithException(error)
            })
        }
}
