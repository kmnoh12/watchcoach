package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoField.EPOCH_DAY

/** What the user changed in one recorded set; null leaves that field, and who counted it, as stored. */
internal data class RecordSetEdit(val weightKg: Double? = null, val reps: Int? = null, val otherReps: Int? = null)

/** Durable finished sessions allow late native analysis and interrupted log writes to be replayed. */
internal class FinishedWorkoutStore(private val context: Context, private val nowMs: () -> Long = System::currentTimeMillis) {
    private val prefs = context.getSharedPreferences("finished-workouts", Context.MODE_PRIVATE)

    internal data class Evidence(val snapshot: WorkoutSnapshot, val title: String, val minutes: Int, val analysisRevision: Long, val finishedAtMs: Long = snapshot.startedAtMs + minutes * 60_000L + snapshot.totalPausedMs,
        /** The day the finish filed it under (log row and history), kept through later time-zone changes. */
        val epochDay: Long? = null) {
        // Only the filing day was saved. Keep the local time of the instant for display and use the recorded day.
        fun displayStart(): java.time.ZonedDateTime {
            val local = Instant.ofEpochMilli(snapshot.startedAtMs).atZone(ZoneId.systemDefault())
            return epochDay?.let { local.with(EPOCH_DAY, it) } ?: local
        }
    }

    /** Read current snapshots, rather than stale projected totals, for a bounded AI context. */
    fun recentEvidence(limit: Int = 30, sessionIds: Set<String>? = null): List<Evidence> = synchronized(lock) {
        require(limit in 1..100)
        readEvidence(sessionIds).take(limit)
    }

    /** A finish was recorded for this session (its "운동 완료" ran), whether or not the active session was closed after. */
    fun has(sessionId: String): Boolean = synchronized(lock) { prefs.contains("session:$sessionId") }

    fun allEvidence(): List<Evidence> = synchronized(lock) { readEvidence(null) }

    /** Personal summaries and routine baselines use the whole owned history, not a recent window. */
    fun evidenceForSessions(sessionIds: Set<String>): List<Evidence> = synchronized(lock) { readEvidence(sessionIds) }

    private fun readEvidence(sessionIds: Set<String>?): List<Evidence> {
        val until = unifiedUntilMs()
        // A single record lookup should not copy the entire preferences map.
        val records = if (sessionIds == null) prefs.all.filterKeys { it.startsWith("session:") }
        else sessionIds.associate { id ->
            val key = "session:$id"
            key to runCatching { prefs.getString(key, null) }.getOrNull()
        }
        val decoded = decodedRecords()
        if (sessionIds == null) decoded.keys.retainAll(records.keys)
        return records.mapNotNull { (key, value) ->
            decodeEntry(key, value, until, decoded)?.evidence
        }.sortedWith(compareByDescending<Evidence> { it.snapshot.startedAtMs }.thenBy { it.snapshot.sessionId })
    }

    private fun decodeEntry(key: String, value: Any?, until: Long?, decoded: MutableMap<String, Decoded>): Decoded? {
        return decoded[key]?.takeIf { it.text == value && it.unifiedUntil == until } ?: runCatching {
            val record = JSONObject(value as String)
            val snapshot = decode(record, until)
            require(key == "session:${snapshot.sessionId}")
            val evidence = Evidence(snapshot, record.getString("title"),
                record.getInt("minutes"), record.optLong("analysisRevision", 0L), record.optLong("finishedAtMs", snapshot.startedAtMs + record.getInt("minutes") * 60_000L + snapshot.totalPausedMs),
                filedDay(record))
            Decoded(value, until, evidence).also { decoded[key] = it }
        }.getOrNull()
    }

    fun confirmOther(sessionId: String, setId: String, attemptId: String, reps: Int): Boolean = synchronized(lock) {
        if (reps !in 0..9_999) return@synchronized false
        val key = "session:$sessionId"
        val record = prefs.getString(key, null)?.let(::JSONObject) ?: return@synchronized false
        val snapshot = decode(record)
        val set = snapshot.plannedSets.singleOrNull { it.setId == setId && it.attemptId == attemptId }
            ?.takeIf { it.completed && (it.unilateral?.stage == UnilateralStage.BOTH_COMPLETE || it.repSource == SetRepSource.ESTIMATED) } ?: return@synchronized false
        val corrected = snapshot.copy(plannedSets = snapshot.plannedSets.map {
            if (it === set) if (it.unilateral?.stage == UnilateralStage.BOTH_COMPLETE) it.copy(unilateral = requireNotNull(it.unilateral).confirmOther(reps))
            else it.copy(performedReps = reps, repSource = SetRepSource.MANUAL) else it
        })
        val totals = corrected.copy(performedReps = corrected.plannedSets.filter { it.completed && it.cardioSettings == null }.groupBy { it.exerciseId }
            .mapValues { (_, sets) -> sets.sumOf { it.performedReps ?: 0 } })
        record.put("snapshot", WorkoutSnapshotCodec.encode(totals)).put("projected", false)
        check(prefs.edit().putString(key, record.toString()).commit())
        HealthExport.changed(context, sessionId)
        project(key, record)
        true
    }

    fun receiveCardio(measurement: CardioMeasurement): Boolean =
        receiveCardioOutcome(measurement, sessionClosed = false) == CardioReceiveOutcome.SAVED

    internal fun receiveCardioOutcome(measurement: CardioMeasurement, sessionClosed: Boolean): CardioReceiveOutcome = synchronized(lock) {
        val id = measurement.sessionId
        val key = "session:$id"
        if (prefs.contains(PROJECTION_DELETED + id) || prefs.contains("cardio-deleted:$id") || wasDeleted(id)) {
            return@synchronized CardioReceiveOutcome.DISCARDED
        }
        val raw = prefs.getString(key, null)
        if (raw != null) {
            val record = runCatching { JSONObject(raw) }.getOrElse { return@synchronized CardioReceiveOutcome.RETRY }
            val stored = runCatching { decode(record) }.getOrElse { return@synchronized CardioReceiveOutcome.RETRY }
            val set = stored.plannedSets.singleOrNull { it.setId == measurement.setId && it.attemptId == measurement.attemptId }
                ?: return@synchronized CardioReceiveOutcome.DISCARDED
            val machine = measurement.record.settings.machine
            if (set.cardioSettings?.machine != machine) return@synchronized CardioReceiveOutcome.DISCARDED
            val saved = set.cardioRecord ?: return@synchronized CardioReceiveOutcome.RETRY
            if (saved.settings.machine != machine) return@synchronized CardioReceiveOutcome.DISCARDED
            val weight = UserProfileStore(context).workoutProfile()?.weightKg
            val updated = stored.withMeasurement(measurement, weight) ?: return@synchronized CardioReceiveOutcome.DISCARDED
            if (stored != updated) {
                record.put("snapshot", WorkoutSnapshotCodec.encode(updated))
                if (!prefs.edit().putString(key, record.toString()).commit()) return@synchronized CardioReceiveOutcome.RETRY
                HealthExport.changed(context, id)
            }
            return@synchronized CardioReceiveOutcome.SAVED
        }
        val unrecordedRaw = prefs.getString(UNRECORDED + id, null)
        if (unrecordedRaw != null) {
            val record = runCatching { JSONObject(unrecordedRaw) }.getOrElse { return@synchronized CardioReceiveOutcome.RETRY }
            val stored = runCatching { decode(record) }.getOrElse { return@synchronized CardioReceiveOutcome.RETRY }
            val set = stored.plannedSets.singleOrNull { it.setId == measurement.setId && it.attemptId == measurement.attemptId }
                ?: return@synchronized CardioReceiveOutcome.DISCARDED
            return@synchronized if (set.cardioSettings?.machine == measurement.record.settings.machine) {
                CardioReceiveOutcome.RETRY
            } else {
                CardioReceiveOutcome.DISCARDED
            }
        }
        if (sessionClosed) CardioReceiveOutcome.DISCARDED else CardioReceiveOutcome.RETRY
    }

    /** Old watch retries and backups use the original UUID as their session identity. */
    fun importCardio(row: CardioRecord, provisional: Boolean): Boolean = synchronized(lock) {
        val key = "session:${row.id}"
        if (prefs.contains("cardio-deleted:${row.id}") || wasDeleted(row.id)) return@synchronized false
        val existing = prefs.getString(key, null)?.let(::JSONObject)
        if (existing != null) {
            if (!existing.optBoolean("cardioProvisional") || provisional) {
                project(key, existing)
                return@synchronized false
            }
            check(decode(existing).plannedSets.single().cardioRecord?.id == row.id)
        }
        val snapshot = row.asSnapshot()
        val record = JSONObject().put("snapshot", WorkoutSnapshotCodec.encode(snapshot))
            .put("title", row.title(context)).put("minutes", (row.elapsedMs / 60000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .put("epochDay", existing?.let(::filedDay) ?: row.day.toEpochDay()).put("finishedAtMs", row.startedMs + row.elapsedMs)
            .put("weightsUnified", true).put("cardioProvisional", provisional)
        check(prefs.edit().putString(key, record.toString()).commit())
        HealthExport.changed(context, row.id, (row.startedMs + row.elapsedMs).takeIf { existing == null && !provisional })
        project(key, record)
        true
    }

    fun finish(active: WorkoutSnapshot, title: String, minutes: Int, usePounds: Boolean = false) = synchronized(lock) {
        val snapshot = withFinishedArm(active).withCardioResults(context)
        val key = "session:${snapshot.sessionId}"
        if (snapshot.plannedSets.none { it.completed }) {
            keepUnrecorded(snapshot, title, minutes, usePounds)
            return@synchronized
        }
        val existing = prefs.getString(key, null)
        val record = existing?.let(::JSONObject) ?: JSONObject()
            .put("snapshot", WorkoutSnapshotCodec.encode(snapshot))
            .put("title", title).put("minutes", minutes).put("usePounds", usePounds)
            .put("epochDay", startDay(snapshot))
            .put("projected", false).put("finishedAtMs", nowMs()).put("weightsUnified", true)
        // The running workout's unit slot is reused by the next session.
        if (usePounds && !record.has("poundExercises")) {
            val pounds = WorkoutUnitStore(context).poundExercises(snapshot.sessionId)
                .intersect(snapshot.plannedSets.mapTo(HashSet()) { it.exerciseId })
            if (pounds.isNotEmpty()) record.put("poundExercises", JSONArray(pounds.sorted()))
        }
        val read = SetAnalysisStore(context).readForSession(snapshot.sessionId)
        val corrected = applyAnalyses(decode(record), read.rows)
        if (record.getString("snapshot") != WorkoutSnapshotCodec.encode(corrected)) record.put("projected", false)
        record.put("snapshot", WorkoutSnapshotCodec.encode(corrected)).put("analysisRevision", read.revision)
        check(prefs.edit().putString(key, record.toString()).remove(deletedKey(snapshot.sessionId)).remove(deleteRawKey(snapshot.sessionId)).remove(PROJECTION_DELETED + snapshot.sessionId).commit()) { "Failed to save finished session" }
        val closedAt = record.optLong("finishedAtMs", snapshot.startedAtMs + minutes * 60_000L + snapshot.totalPausedMs)
        val endedAt = minOf(closedAt, SessionStore(context).endOf(snapshot.sessionId)?.atMs ?: closedAt)
        HealthExport.changed(context, snapshot.sessionId, endedAt.takeIf { existing == null })
        WorkoutTimeStore(context).close(snapshot.sessionId, endedAt)
        project(key, record)
    }

    /**
     * Nothing was done as far as this phone knows, but the watch's count of the first set may still be on its way.
     * Only the latest such workout is kept; it becomes a record when a completed set arrives for it.
     */
    private fun keepUnrecorded(snapshot: WorkoutSnapshot, title: String, minutes: Int, usePounds: Boolean) {
        val key = "session:${snapshot.sessionId}"
        if (prefs.contains(key)) return
        val record = JSONObject().put("snapshot", WorkoutSnapshotCodec.encode(snapshot))
            .put("title", title).put("minutes", minutes).put("usePounds", usePounds)
            .put("epochDay", startDay(snapshot))
            .put("projected", false).put("finishedAtMs", nowMs()).put("weightsUnified", true)
        if (usePounds) {
            val pounds = WorkoutUnitStore(context).poundExercises(snapshot.sessionId)
                .intersect(snapshot.plannedSets.mapTo(HashSet()) { it.exerciseId })
            if (pounds.isNotEmpty()) record.put("poundExercises", JSONArray(pounds.sorted()))
        }
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith(UNRECORDED) }.forEach(edit::remove)
        check(edit.putString(UNRECORDED + snapshot.sessionId, record.toString()).commit()) { "Failed to keep the unrecorded workout" }
    }

    /** The finished record, or the empty workout still waiting for its first count. */
    private fun lateRecord(sessionId: String): JSONObject? =
        (prefs.getString("session:$sessionId", null) ?: prefs.getString(UNRECORDED + sessionId, null))?.let(::JSONObject)

    private fun saveLate(sessionId: String, record: JSONObject, message: String) {
        val key = "session:$sessionId"
        val first = !prefs.contains(key)
        check(prefs.edit().putString(key, record.toString()).remove(UNRECORDED + sessionId).commit()) { message }
        HealthExport.changed(context, sessionId, record.getLong("finishedAtMs").takeIf { first })
        if (first) WorkoutTimeStore(context).close(sessionId, record.getLong("finishedAtMs"))
    }

    /** The arm that is done counts, also when the workout ends before the other one. */
    private fun withFinishedArm(active: WorkoutSnapshot): WorkoutSnapshot =
        active.plannedSets.filter { !it.completed && it.unilateral?.holdsRest == true }.fold(active) { snapshot, set ->
            val at = snapshot.copy(exerciseIndex = set.exerciseIndex, setIndex = set.setIndex, phase = WorkoutPhase.WORKING, paused = false, pausedRestRemainingMs = 0)
            when (val result = UnilateralSetReducer.apply(at, at.sessionId, set.setId, set.attemptId, UnilateralAction.FINISH_WATCH_SIDE_ONLY, nowMs())) {
                is SetCompletionResult.Applied -> snapshot.copy(plannedSets = result.snapshot.plannedSets, performedReps = result.snapshot.performedReps)
                else -> snapshot
            }
        }

    /** Persist the report and its receipts together, so a lost ACK cannot undo a later phone edit. */
    fun applyLateAway(sessionId: String, entries: List<AwayEntry>,
                      apply: (WorkoutSnapshot, AwayEntry) -> WorkoutSnapshot) = synchronized(lock) {
        val key = "session:$sessionId"
        val record = lateRecord(sessionId) ?: return@synchronized
        val unrecorded = !prefs.contains(key)
        val receipts = record.optJSONArray("awayReceipts") ?: JSONArray()
        val seen = (0 until receipts.length()).mapTo(mutableSetOf()) { receipts.getString(it) }
        val receiptCount = receipts.length()
        val finishedAt = record.optLong("finishedAtMs")
        val before = decode(record)
        var current = before
        val edited = record.optJSONObject("editedWeights")
        val manual = before.plannedSets.filter { it.repSource == SetRepSource.MANUAL }.map { it.setId }.toSet()
        for (entry in entries) {
            if (finishedAt > 0 && entry.atMs > finishedAt + LATE_COUNT_SLACK_MS) continue
            val set = current.plannedSets.singleOrNull { it.setId == entry.setId && it.attemptId == entry.attemptId } ?: continue
            if (!seen.add(entry.id)) continue
            receipts.put(entry.id)
            if (entry is AwayEntry.Edit && !set.completed && entry.previous) continue
            val change = if (entry is AwayEntry.Edit) {
                entry.copy(
                    reps = entry.reps.takeUnless { set.setId in manual },
                    weightKg = entry.weightKg.takeUnless { edited?.optBoolean(set.setId) == true },
                )
            } else entry
            current = apply(current, change)
        }
        if (unrecorded && current.plannedSets.none { it.completed }) return@synchronized
        if (receipts.length() != receiptCount) {
            record.put("awayReceipts", receipts)
            if (current != before) {
                val confirmed = applyAnalyses(current.withCardioResults(context), SetAnalysisStore(context).readForSession(sessionId, allowLegacyScan = false).rows)
                WorkoutElapsed.lastCompletedActiveMs(confirmed)?.let {
                    record.put("minutes", maxOf(record.getInt("minutes"), (it / 60_000L).toInt()))
                }
                record.put("snapshot", WorkoutSnapshotCodec.encode(confirmed)).put("projected", false).put("weightsUnified", true)
            }
            saveLate(sessionId, record, "Failed to save late watch report")
        }
        projectLateRecord(key, record)
    }

    /**
     * A count the watch made or the user typed on it before the workout ended here, arriving only now. A typed one
     * ([SetRepSource.MANUAL]) also replaces a measured one; a measured one only fills a set that has none, and not when
     * the watch went on with it after the finish ([countedAtMs]). True when the record holds this count now.
     */
    fun addLateCount(event: SetCompletionEvent, countedAtMs: Long?, editOnly: Boolean = false): Boolean = synchronized(lock) {
        val key = "session:${event.sessionId}"
        val record = lateRecord(event.sessionId) ?: return@synchronized false
        val manual = event.repSource == SetRepSource.MANUAL
        val finishedAt = record.optLong("finishedAtMs", 0L).takeIf { it > 0L }
        if (event.reps !in (if (manual) 0 else 1)..9_999 || event.setId.isBlank() ||
            countedAtMs != null && finishedAt != null && countedAtMs > finishedAt + LATE_COUNT_SLACK_MS) return@synchronized false
        val snapshot = decode(record)
        val set = snapshot.plannedSets.singleOrNull { it.setId == event.setId && it.attemptId == event.attemptId && it.exerciseId == event.exerciseId }
            ?.takeUnless(SetClock::isHold) ?: return@synchronized false
        if (editOnly && !set.completed) return@synchronized false
        // The original write may have saved the count but failed before updating the summary.
        if (prefs.contains(key)) projectLateRecord(key, record)
        if (set.completed && set.performedReps == event.reps && set.repSource == event.repSource) return@synchronized true
        if (manual && !editOnly && set.completed) return@synchronized false
        if (set.completed && set.performedReps != null && (!manual || set.repSource == SetRepSource.MANUAL)) return@synchronized false
        // A set done before the finish that the phone only hears of now moves the end of the workout to it.
        val doneActiveMs = countedAtMs?.takeIf { !set.completed && it >= snapshot.startedAtMs }?.let { WorkoutElapsed.activeMsAt(snapshot, it) }
        val sets = snapshot.plannedSets.map {
            if (it !== set) it else it.copy(completed = true, performedReps = event.reps, repSource = event.repSource,
                completedActiveMs = doneActiveMs ?: it.completedActiveMs,
                unilateral = it.unilateral?.let { side -> if (set.completed) side.withWatchReps(event.reps, event.repSource) else side.recorded(event.reps, event.repSource, null) })
        }
        val updated = snapshot.copy(plannedSets = sets, performedReps = sets.filter { it.completed && it.cardioSettings == null }.groupBy { it.exerciseId }
            .mapValues { (_, done) -> done.sumOf { it.performedReps ?: 0 } })
        // The analysis of this set may have arrived first, while the set was still open in the record.
        val confirmed = applyAnalyses(updated, SetAnalysisStore(context).readForSession(event.sessionId, allowLegacyScan = false).rows)
        if (doneActiveMs != null) record.put("minutes", maxOf(record.getInt("minutes"), (doneActiveMs / 60_000L).toInt()))
        record.put("snapshot", WorkoutSnapshotCodec.encode(confirmed)).put("projected", false)
        saveLate(event.sessionId, record, "Failed to save a late count")
        projectLateRecord(key, record)
        true
    }

    private fun projectLateRecord(key: String, record: JSONObject) {
        if (record.optBoolean("projected")) return
        project(key, record)
        context.sendBroadcast(android.content.Intent(PhoneWorkoutService.ACTION_SESSION_CHANGED)
            .setPackage(context.packageName).putExtra("recordsRecovered", true))
    }

    /**
     * Deletes one finished session and everything projected from it (log row, exercise history). With [withData], its heart
     * rate and calories are marked for [DeletedWorkoutData] in the same write, so an interruption cannot lose the mark.
     * With [deleteRaw] (when [withData] is also true), non-calibration raw sensor captures are marked for removal too.
     */
    fun delete(sessionId: String, withData: Boolean = false, deleteRaw: Boolean = false): Boolean =
        deleteAll(mapOf(sessionId to withData), if (withData && deleteRaw) setOf(sessionId) else emptySet())

    /** The entire selection is journalled in one write before cleaning the derived stores. */
    fun deleteAll(sessions: Map<String, Boolean>, deleteRawSessions: Set<String> = emptySet()): Boolean = synchronized(lock) {
        if (sessions.isEmpty()) return@synchronized true
        val before = prefs.all
        val edit = prefs.edit()
        sessions.forEach { (id, withData) ->
            if (before["session:$id"]?.let { decode(JSONObject(it as String)).plannedSets.any { set -> set.cardioRecord?.id == id } } == true)
                edit.putBoolean("cardio-deleted:$id", true)
            edit.remove("session:$id").putBoolean(PROJECTION_DELETED + id, true)
            if (withData) {
                edit.putBoolean(deletedKey(id), false)
                if (id in deleteRawSessions) edit.putBoolean(deleteRawKey(id), true)
            }
        }
        if (!edit.commit()) {
            // SharedPreferences can have applied the edit in memory even when the disk write fails.
            // Restore that view before a worker can act on its uncommitted deletion markers.
            val restore = prefs.edit()
            sessions.forEach { (id, withData) ->
                val sessionKey = "session:$id"
                restore.putString(sessionKey, before[sessionKey] as? String)
                val markers = buildList {
                    add(PROJECTION_DELETED + id)
                    if (withData) {
                        add(deletedKey(id))
                        if (id in deleteRawSessions) add(deleteRawKey(id))
                    }
                }
                markers.forEach { key ->
                    val value = before[key] as? Boolean
                    if (value == null) restore.remove(key) else restore.putBoolean(key, value)
                }
            }
            restore.commit()
            return@synchronized false
        }
        sessions.keys.forEach { HealthExport.changed(context, it, deleted = true) }
        try {
            removeDeletedProjections(sessions.keys, sessions.keys)
            true
        } catch (error: IllegalStateException) {
            android.util.Log.w("WatchCoachEvent", "Workout deletion cleanup deferred", error)
            false
        }
    }

    private fun removeDeletedProjections(sessions: Set<String>, pending: Set<String>) {
        if (sessions.isEmpty()) return
        WorkoutLogStore(context).remove(retryPending = pending.isNotEmpty()) { it.sessionId in sessions }
        ExerciseHistoryStore(context).removeSessions(sessions, retryPending = pending.isNotEmpty())
        check(CarryOverStore(context).forget(sessions, retryPending = pending.isNotEmpty())) { "Failed to clear deleted workout carry-over" }
        if (pending.isNotEmpty()) {
            check(prefs.edit().apply { pending.forEach { remove(PROJECTION_DELETED + it) } }.commit())
        }
    }

    /** Deleted with its health data; the id stays so that heart rate the watch still sends for it is not kept. */
    fun wasDeleted(sessionId: String): Boolean = prefs.contains(deletedKey(sessionId))

    /** Cardio deletion receipts also cover deletions that kept their sensor data. */
    fun wasCardioDeleted(sessionId: String): Boolean = wasDeleted(sessionId) || prefs.contains("cardio-deleted:$sessionId") ||
        context.getSharedPreferences("cardio-history", Context.MODE_PRIVATE).getString(sessionId, null) == ""

    /** True when the user also asked to remove non-calibration raw sensor captures for this deleted session. */
    fun deletesRaw(sessionId: String): Boolean = prefs.getBoolean(deleteRawKey(sessionId), false)

    fun pendingDeletions(): Set<String> = synchronized(lock) {
        prefs.all.filter { it.key.startsWith(DELETED) && it.value == false }
            .keys.mapTo(mutableSetOf()) { it.removePrefix(DELETED) }
    }

    /** False when the session was not deleted; otherwise its data is due for removal again. */
    fun reopenDeletion(sessionId: String): Boolean = synchronized(lock) {
        if (!wasDeleted(sessionId)) return@synchronized false
        check(prefs.edit().putBoolean(deletedKey(sessionId), false).commit()) { "Failed to reopen deleted workout" }
        true
    }

    fun deletionsCompleted(sessionIds: Set<String>) = synchronized(lock) {
        val edit = prefs.edit()
        sessionIds.filter(::wasDeleted).forEach { edit.putBoolean(deletedKey(it), true) }
        check(edit.commit()) { "Failed to record removed workout data" }
    }

    /**
     * Applies the fields the user typed to the record as it is stored now, and projects again. Only a typed count
     * becomes manual (so later analysis cannot overwrite it); untouched fields and sets keep their value and source,
     * including results that arrived while the editor was open. On a one-side set each side changes alone, and a side
     * that was not done never gets a count.
     */
    fun editSets(sessionId: String, edits: Map<Pair<Int, Int>, RecordSetEdit>): Boolean = synchronized(lock) {
        val key = "session:$sessionId"
        val record = prefs.getString(key, null)?.let(::JSONObject) ?: return@synchronized false
        val snapshot = decode(record)
        val edited = record.optJSONObject("editedWeights") ?: JSONObject()
        val sets = snapshot.plannedSets.map {
            val edit = edits[it.exerciseIndex to it.setIndex]
            if (edit == null || !it.completed) return@map it
            if (it.setId.isNotBlank() && edit.weightKg != null) {
                edited.put(it.setId, true)
            }
            it.copy(weightKg = edit.weightKg ?: it.weightKg, performedReps = edit.reps ?: it.performedReps,
                repSource = if (edit.reps != null) SetRepSource.MANUAL else it.repSource,
                unilateral = it.unilateral?.let { side ->
                    val first = when {
                        edit.reps == null -> side
                        // An uncounted first side left only the target on both; the other side keeps matching it, as during a workout.
                        side.watchRepSource == SetRepSource.ESTIMATED -> side.withWatchReps(edit.reps, SetRepSource.MANUAL)
                        else -> side.copy(watchReps = edit.reps, watchRepSource = SetRepSource.MANUAL)
                    }
                    if (edit.otherReps == null || first.stage != UnilateralStage.BOTH_COMPLETE) first else first.confirmOther(edit.otherReps)
                })
        }
        val updated = snapshot.copy(plannedSets = sets, performedReps = sets.filter { it.completed }
            .groupBy { it.exerciseId }.mapValues { (_, list) -> list.sumOf { it.performedReps ?: 0 } })
        record.put("snapshot", WorkoutSnapshotCodec.encode(updated)).put("projected", false)
        record.put("editedWeights", edited)
        // What is stored now already went through the 5 kg move; a weight typed here stays as typed.
        record.put("weightsUnified", true)
        if (!prefs.edit().putString(key, record.toString()).commit()) return@synchronized false
        HealthExport.changed(context, sessionId)
        // The list row is replaced by the projection; removing it first would hide the workout if the app died in between.
        ExerciseHistoryStore(context).removeSession(sessionId)
        project(key, record)
        true
    }

    fun reconcile(sessionId: String) {
        val read = SetAnalysisStore(context).readForSession(sessionId, allowLegacyScan = true)
        // Never inside this store's lock: ending a workout takes the session's lock first and this one second.
        SessionStore(context).confirmReps(sessionId, read.rows).getOrThrow()
        correct(sessionId, allowLegacyScan = true)
    }

    private fun correct(sessionId: String, allowLegacyScan: Boolean) = synchronized(lock) {
        val read = SetAnalysisStore(context).readForSession(sessionId, allowLegacyScan)
        val key = "session:$sessionId"
        val record = prefs.getString(key, null)?.let(::JSONObject) ?: return@synchronized
        val previous = record.getString("snapshot")
        val snapshot = applyAnalyses(decode(record), read.rows)
        val encoded = WorkoutSnapshotCodec.encode(snapshot)
        if (encoded != previous) record.put("snapshot", encoded).put("projected", false)
        record.put("analysisRevision", read.revision)
        check(prefs.edit().putString(key, record.toString()).commit()) { "Failed to save corrected session" }
        if (encoded != previous) HealthExport.changed(context, sessionId)
        project(key, record)
    }

    /** A record whose list row or history was not written because the app died in between. */
    fun hasInterrupted(): Boolean = synchronized(lock) {
        val records = prefs.all
        records.any { (key, value) -> key.startsWith("session:") && (value as? String)?.contains("\"projected\":false") == true } ||
            records.keys.any { it.startsWith(PROJECTION_DELETED) } ||
            WorkoutLogStore(context).hasRowFor(deletedSessions(records, DELETED))
    }

    private fun deletedSessions(records: Map<String, *>, prefix: String) = records.keys.asSequence()
        .filter { it.startsWith(prefix) }
        .map { it.removePrefix(prefix) }
        .filterNot { records.containsKey("session:$it") }
        .toSet()

    /** Startup recovery runs on the listener's worker and touches only unprojected or changed sessions. */
    fun replay(): Int {
        val analyses = SetAnalysisStore(context)
        analyses.refreshIndex()
        return synchronized(lock) {
            val records = prefs.all
            val pending = deletedSessions(records, PROJECTION_DELETED)
            val removed = deletedSessions(records, DELETED)
            removeDeletedProjections(pending + removed, pending)
            recheckHeldSets()
            var recovered = pending.size
            val unchanged = prefs.edit()
            var needsCommit = false
            prefs.all.filterKeys { it.startsWith("session:") }.forEach { (key, value) ->
                runCatching {
                    val record = JSONObject(value as String)
                    val session = key.removePrefix("session:")
                    if (!record.optBoolean("projected") || record.optLong("analysisRevision", -1L) != analyses.revision(session)) {
                        val snapshot = decode(record)
                        val read = analyses.readForSession(session, allowLegacyScan = false, savedSnapshot = snapshot)
                        val corrected = applyAnalyses(snapshot, read.rows)
                        if (record.optBoolean("projected") && corrected == snapshot) {
                            // Batch migration stamps; thousands of no-op per-record commits copy the entire prefs map.
                            record.put("analysisRevision", read.revision)
                            unchanged.putString(key, record.toString())
                            needsCommit = true
                        } else correct(session, allowLegacyScan = false)
                        recovered++
                    }
                }.onFailure { android.util.Log.e("WatchCoachEvent", "finished session recovery failed key=$key", it) }
            }
            if (needsCommit) check(unchanged.commit()) { "Failed to persist finished recovery revisions" }
            recovered
        }
    }

    /** Once: sets an older rule kept out of progression are judged again, or their exercises would stay stuck one more session. */
    fun recheckHeldSets(): Boolean = synchronized(lock) {
        if (prefs.getInt(PROGRESSION_TRUST, 1) >= 2) return@synchronized false
        val edit = prefs.edit()
        var marked = false
        ExerciseHistoryStore(context).load().all.filter { log -> log.sets.any { it.completed && !it.progressionEligible } }
            .mapNotNullTo(mutableSetOf()) { it.sessionId }.forEach { session ->
                val key = "session:$session"
                val record = prefs.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@forEach
                edit.putString(key, record.put("projected", false).toString())
                marked = true
            }
        check(edit.putInt(PROGRESSION_TRUST, 2).commit()) { "Failed to mark held sets" }
        marked
    }

    fun recordHits(sessionId: String): List<Pair<String, RecordHit>> = synchronized(lock) {
        runCatching {
            val record = prefs.getString("session:$sessionId", null)?.let(::JSONObject) ?: return@synchronized emptyList()
            val snapshot = decode(record)
            val history = historyForRecords()
            val day = filedDay(record) ?: startDay(snapshot)
            ProgressionPlanStore(context).logs(snapshot, day).flatMap { log ->
                val name = snapshot.plannedSets.firstOrNull { it.exerciseIndex == log.exerciseIndex }?.exerciseName?.ifBlank { log.exerciseId }
                    ?: return@flatMap emptyList()
                PersonalRecords.detect(history, log).map { name to it }
            }
        }.getOrElse {
            android.util.Log.e("WatchCoachEvent", "finished record hits unreadable session=$sessionId", it)
            emptyList()
        }
    }

    /** Complete owned evidence for PR comparisons; independent of the bounded progression cache. */
    fun historyForRecords(): ExerciseHistory {
        val plans = ProgressionPlanStore(context)
        val legacy: List<ExerciseLog>
        val until: Long?
        val decoded: MutableMap<String, Decoded>
        // Capture the inputs together, then release the store between workouts so a set save can proceed.
        val records = synchronized(lock) {
            legacy = ExerciseHistoryStore(context).load().all
            until = unifiedUntilMs()
            decoded = decodedRecords()
            val rows = prefs.all.filterKeys { it.startsWith("session:") }
            decoded.keys.retainAll(rows.keys)
            rows.map { (key, value) -> Triple(key, value, plans.sessionMetadata(key.removePrefix("session:"))) }
        }
        val entries = records.mapNotNull { (key, value, metadata) ->
            synchronized(lock) { decodeEntry(key, value, until, decoded) }?.let { it to metadata }
        }.sortedWith(compareByDescending<Pair<Decoded, String?>> { it.first.evidence.snapshot.startedAtMs }
            .thenBy { it.first.evidence.snapshot.sessionId })
        val full = entries.flatMap { (entry, metadata) ->
            val evidence = entry.evidence
            val snapshot = evidence.snapshot
            val day = evidence.epochDay ?: startDay(snapshot)
            val cached = entry.projection
            if (cached != null && cached.day == day && cached.metadata == metadata) cached.logs
            else plans.projectLogs(snapshot, day, metadata).also { entry.projection = Projection(day, metadata, it) }
        }
        // Prefer complete owned sessions over their cached projections, once per exercise.
        val owned = full.map { it.sessionId to it.exerciseId }.toSet()
        return ExerciseHistory((legacy.filterNot { it.sessionId != null && (it.sessionId to it.exerciseId) in owned } + full).filter(::hasDoneSet))
    }

    private fun filedDay(record: JSONObject): Long? =
        record.optLong("epochDay", Long.MIN_VALUE).takeIf { EPOCH_DAY.range().isValidValue(it) }

    private fun startDay(snapshot: WorkoutSnapshot): Long =
        Instant.ofEpochMilli(snapshot.startedAtMs).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

    /**
     * The one-time 5 kg move (ExerciseHistoryStore) rewrote only the history cache. Sessions finished before it are read
     * here with the same rule, so re-projecting an old session (an edit, a late analysis) or comparing records against
     * it does not bring the old pound-stack numbers back. The stored snapshot itself is left as recorded.
     */
    private fun decode(record: JSONObject, unifiedUntil: Long? = unifiedUntilMs()): WorkoutSnapshot {
        val raw = WorkoutSnapshotCodec.decode(record.getString("snapshot"))
        val until = unifiedUntil ?: return raw
        if (record.optBoolean("weightsUnified")) return raw
        if (record.optLong("finishedAtMs", raw.startedAtMs) > until) return raw
        return unifyWeights(raw)
    }

    private fun unifyWeights(snapshot: WorkoutSnapshot): WorkoutSnapshot {
        val sets = snapshot.plannedSets.map { set ->
            val equipment = set.equipment.ifEmpty { equipmentById[set.exerciseId].orEmpty() }
            val weight = set.weightKg?.let { ProgressionDefaults.unifiedRecordWeight(it, equipment) }
            if (weight == set.weightKg) set else set.copy(weightKg = weight)
        }
        return if (sets == snapshot.plannedSets) snapshot else snapshot.copy(plannedSets = sets)
    }

    /** Keep the released conversion boundary with the originals so loss of the history cache cannot change it. */
    private fun unifiedUntilMs(): Long? = runCatching {
        val now = System.currentTimeMillis()
        val kept = prefs.getLong(WEIGHT_CUTOFF, 0L)
        if (prefs.contains(WEIGHT_CUTOFF) && kept <= now) return@runCatching kept.takeUnless { it == Long.MIN_VALUE }
        val history = ExerciseHistoryStore(context)
        val value = if (history.isUnified()) {
            history.unifiedAtMs()?.takeIf { it in 1..now }
                ?: derivedUnifiedUntil(history).takeIf { it <= now }
        } else null
        val cutoff = value ?: Long.MIN_VALUE
        prefs.edit().putLong(WEIGHT_CUTOFF, cutoff).commit()
        cutoff.takeUnless { it == Long.MIN_VALUE }
    }.getOrNull()

    /**
     * Installs that moved before the time was kept: the latest finished session whose cached history holds the moved
     * number (differs from the recorded one) marks the move. Later sessions were saved after it and keep their numbers.
     */
    private fun derivedUnifiedUntil(history: ExerciseHistoryStore): Long {
        val cached = history.load().all.filter { it.sessionId != null }.groupBy { it.sessionId }
        var latest = Long.MIN_VALUE
        prefs.all.filterKeys { it.startsWith("session:") }.forEach { (_, value) ->
            runCatching {
                val record = JSONObject(value as String)
                if (record.optBoolean("weightsUnified")) return@runCatching
                val raw = WorkoutSnapshotCodec.decode(record.getString("snapshot"))
                val moved = unifyWeights(raw)
                if (moved == raw) return@runCatching
                val logs = cached[raw.sessionId].orEmpty()
                val confirmed = raw.plannedSets.indices.any { i ->
                    val before = raw.plannedSets[i]; val after = moved.plannedSets[i]
                    before.weightKg != after.weightKg && logs.any { log -> log.exerciseIndex == before.exerciseIndex &&
                        log.sets.getOrNull(before.setIndex)?.weightKg == after.weightKg }
                }
                if (confirmed) latest = maxOf(latest, record.optLong("finishedAtMs", raw.startedAtMs))
            }
        }
        return latest
    }

    /** Volumes of the asked sessions as they are stored now, for log rows written by an older rule. */
    internal fun volumes(sessionIds: Set<String>): Map<String, WorkoutVolume.Total> =
        evidenceForSessions(sessionIds).associate { it.snapshot.sessionId to finishedVolume(it.snapshot) }

    private fun hasDoneSet(log: ExerciseLog) = log.sets.any { it.completed && it.repsEntered }

    fun poundExercises(sessionId: String): Set<String> = synchronized(lock) {
        runCatching {
            val saved = prefs.getString("session:$sessionId", null)?.let(::JSONObject)?.optJSONArray("poundExercises")
            if (saved == null) WorkoutUnitStore(context).savedPoundExercises(sessionId)
            else (0 until saved.length()).map { saved.getString(it) }.toSet()
        }.getOrDefault(emptySet())
    }

    fun usePounds(sessionId: String): Boolean = synchronized(lock) {
        runCatching {
            prefs.getString("session:$sessionId", null)?.let(::JSONObject)?.optBoolean("usePounds") ?: false
        }.getOrElse {
            android.util.Log.e("WatchCoachEvent", "finished unit setting unreadable session=$sessionId", it)
            false
        }
    }

    private fun applyAnalyses(snapshot: WorkoutSnapshot, analyses: Map<String, SetAnalysisUi>) =
        analyses.values.fold(snapshot) { current, analysis ->
            WorkoutSessionReducer.confirmReps(current, analysis.exerciseId, analysis.setIndex, analysis.confirmedReps, analysis.setId, analysis.attemptId)
        }

    private fun project(key: String, record: JSONObject) {
        if (record.optBoolean("projected")) return
        val snapshot = decode(record)
        val done = snapshot.plannedSets.filter { it.completed }
        val day = filedDay(record) ?: startDay(snapshot)
        // An exercise the session skipped is not history: it would show as a "0회" day and push real sessions
        // out of the bounded history window.
        ExerciseHistoryStore(context).addAll(ProgressionPlanStore(context).logs(snapshot, day).filter(::hasDoneSet))
        val volume = finishedVolume(snapshot)
        WorkoutLogStore(context).add(WorkoutLog(day, record.getString("title"), record.getInt("minutes"), done.count { it.cardioSettings == null },
            volume.knownKg, snapshot.sessionId, volume.totalKg != null))
        record.put("epochDay", day).put("projected", true)
        check(prefs.edit().putString(key, record.toString()).commit()) { "Failed to confirm workout projections" }
    }

    companion object {
        private val lock = Any()
        private const val PROGRESSION_TRUST = "progression-trust"
        private const val WEIGHT_CUTOFF = "legacy-weight-cutoff-ms"
        private const val DELETED = "deleted:"
        private const val UNRECORDED = "unrecorded:"
        private const val DELETE_RAW = "deleted-raw:"
        private const val PROJECTION_DELETED = "deleted-projection:"
        private const val LATE_COUNT_SLACK_MS = 5_000L
        private fun deletedKey(sessionId: String) = "$DELETED$sessionId"
        private fun deleteRawKey(sessionId: String) = "$DELETE_RAW$sessionId"
        /**
         * Decoding is nearly the whole cost of a full read, and finished workouts rarely change. An entry holds everything
         * it was decoded from, so it is valid only while the stored text is the same; nothing has to invalidate it. Guarded by [lock].
         */
        private class Projection(val day: Long, val metadata: String?, val logs: List<ExerciseLog>)
        private class Decoded(val text: String, val unifiedUntil: Long?, val evidence: Evidence) {
            @Volatile var projection: Projection? = null
        }
        /** About 17 KB per workout, so it is softly held: the system may drop it and the next read decodes again. */
        private var decodedRef = java.lang.ref.SoftReference<HashMap<String, Decoded>>(null)
        private fun decodedRecords() = decodedRef.get() ?: HashMap<String, Decoded>().also { decodedRef = java.lang.ref.SoftReference(it) }
        internal val equipmentById by lazy { WorkoutData.catalog.associate { it.id to it.equipment } }
    }
}

/** Volume of a finished workout. Old records without equipment take it from their own exercise's definition. */
internal fun finishedVolume(snapshot: WorkoutSnapshot): WorkoutVolume.Total =
    WorkoutVolume.of(snapshot.plannedSets.filter { it.completed }) { set ->
        set.equipment.ifEmpty { FinishedWorkoutStore.equipmentById[set.exerciseId].orEmpty() }
    }
