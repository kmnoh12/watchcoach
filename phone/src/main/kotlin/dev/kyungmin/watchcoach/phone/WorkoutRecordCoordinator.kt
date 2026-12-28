package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import dev.kyungmin.watchcoach.core.ExerciseKind
import dev.kyungmin.watchcoach.core.ObservedMotionMetricsCodec
import dev.kyungmin.watchcoach.phone.ui.RecordEditRow
import dev.kyungmin.watchcoach.phone.ui.RecordUi
import dev.kyungmin.watchcoach.phone.ui.ResultSectionUi
import dev.kyungmin.watchcoach.phone.ui.recordEditWeightText
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Coordinates finished workout result persistence, record evidence resolution,
 * record editing/deletion, and single-session sensor ZIP export for [MainActivity].
 */
internal object WorkoutRecordCoordinator {
    private const val EVENT_TAG = "WatchCoachEvent"
    private const val RESULTS_PREFS = "workout_results"
    private const val RESULTS_LAST_KEY = "last"
    private const val WEAR_SYNC_PREFS = "wear-sync"

    internal data class RecordEditDraft(
        val sessionId: String,
        val rows: List<RecordEditRow>,
        val note: String?,
    )

    fun persistLastWorkoutResult(context: Context, result: MainActivity.WorkoutResultUi) {
        val encode = { value: String -> Base64.encodeToString(value.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) }
        val analyses = result.analyses.values.joinToString(";") { analysis ->
            listOf(
                analysis.exerciseId,
                analysis.exerciseName,
                analysis.setIndex.toString(),
                analysis.watchReps?.toString() ?: "",
                analysis.phoneReps?.toString() ?: "",
                analysis.confirmedReps?.toString() ?: "",
                analysis.confidence.toString(),
                analysis.trackingMode,
                analysis.trackingProfileId,
                analysis.trackingStatus,
                analysis.capabilityTier,
                analysis.repConfidence?.toString() ?: "",
                analysis.wristMotionSpeed?.toString() ?: "",
                analysis.wristMotionRange?.toString() ?: "",
                analysis.tempoConsistency?.toString() ?: "",
                analysis.signalQuality?.toString() ?: "",
                analysis.averageSpeed?.toString() ?: "",
                analysis.relativeRom?.toString() ?: "",
                analysis.lateDrift?.toString() ?: "",
                analysis.setId,
                analysis.attemptId,
                analysis.captureId,
                analysis.motionMetrics?.let(ObservedMotionMetricsCodec::encode) ?: "",
            ).joinToString(",", transform = encode)
        }
        context.getSharedPreferences(RESULTS_PREFS, Context.MODE_PRIVATE).edit()
            .putString(
                RESULTS_LAST_KEY,
                listOf(encode(result.sessionId), encode(result.title), result.durationMinutes, result.completedSets, analyses).joinToString("#"),
            )
            .apply()
    }

    fun clearLastWorkoutResult(context: Context) {
        context.getSharedPreferences(RESULTS_PREFS, Context.MODE_PRIVATE).edit().remove(RESULTS_LAST_KEY).apply()
    }

    fun restoreLastWorkoutResult(context: Context): MainActivity.WorkoutResultUi? {
        val raw = context.getSharedPreferences(RESULTS_PREFS, Context.MODE_PRIVATE).getString(RESULTS_LAST_KEY, null) ?: return null
        return runCatching {
            val fields = raw.split("#", limit = 5)
            require(fields.size == 5)
            val decode = { value: String -> String(Base64.decode(value, Base64.NO_WRAP), Charsets.UTF_8) }
            val analyses = mutableMapOf<String, SetAnalysisUi>()
            fields[4].takeIf { it.isNotBlank() }?.split(';')?.forEach { encoded ->
                val values = encoded.split(',', limit = 40)
                if (values.size == 7 || values.size == 15 || values.size == 18 || values.size == 19 || values.size == 21 || values.size == 22 || values.size == 23 || values.size == 24 || values.size >= 30) {
                    val currentFormat = values.size == 18 || values.size == 19 || values.size == 21 || values.size == 22 || values.size == 23
                    val legacyExpanded = values.size >= 30
                    val tempoIndex = when {
                        currentFormat -> 14
                        legacyExpanded -> 21
                        else -> 20
                    }
                    val signalIndex = when {
                        currentFormat -> 15
                        legacyExpanded -> 22
                        else -> 21
                    }
                    val speedIndex = when {
                        currentFormat -> 16
                        legacyExpanded -> 25
                        else -> 22
                    }
                    val rangeIndex = when {
                        currentFormat -> 17
                        legacyExpanded -> 26
                        else -> 23
                    }
                    val analysis = SetAnalysisUi(
                        exerciseId = decode(values[0]),
                        exerciseName = decode(values[1]),
                        setIndex = decode(values[2]).toInt(),
                        watchReps = decode(values[3]).toIntOrNull()?.takeIf { it >= 0 },
                        phoneReps = decode(values[4]).toIntOrNull()?.takeIf { it >= 0 },
                        confirmedReps = decode(values[5]).toIntOrNull()?.takeIf { it >= 0 },
                        confidence = decode(values[6]).toDouble(),
                        trackingMode = values.getOrNull(7)?.let(decode).orEmpty().ifBlank { "WRIST_IMU_CAUTION" },
                        trackingProfileId = values.getOrNull(8)?.let(decode).orEmpty().ifBlank { "generic-wrist" },
                        trackingStatus = values.getOrNull(9)?.let(decode).orEmpty(),
                        capabilityTier = values.getOrNull(10)?.let(decode).orEmpty().ifBlank { "C_PERSONALIZED_AUTO_COUNT_BETA" },
                        repConfidence = values.getOrNull(11)?.let(decode)?.toDoubleOrNull(),
                        wristMotionSpeed = values.getOrNull(12)?.let(decode)?.toDoubleOrNull(),
                        wristMotionRange = values.getOrNull(13)?.let(decode)?.toDoubleOrNull(),
                        tempoConsistency = values.getOrNull(tempoIndex)?.let(decode)?.toIntOrNull(),
                        signalQuality = values.getOrNull(signalIndex)?.let(decode)?.toDoubleOrNull(),
                        averageSpeed = values.getOrNull(speedIndex)?.let(decode)?.toDoubleOrNull(),
                        relativeRom = values.getOrNull(rangeIndex)?.let(decode)?.toDoubleOrNull(),
                        lateDrift = if (values.size == 19 || values.size == 21 || values.size == 22 || values.size == 23) values[18].let(decode).toDoubleOrNull() else null,
                        setId = if (values.size == 21 || values.size == 22 || values.size == 23) values[19].let(decode) else "",
                        attemptId = if (values.size == 21 || values.size == 22 || values.size == 23) values[20].let(decode) else "",
                        captureId = if (values.size == 22 || values.size == 23) values[21].let(decode) else "",
                        motionMetrics = if (values.size == 23) {
                            values[22].let(decode).takeIf { it.isNotBlank() }?.let {
                                runCatching { ObservedMotionMetricsCodec.decode(it) }.getOrNull()
                            }
                        } else null,
                    )
                    analyses[analysis.key] = analysis
                }
            }
            val sessionId = decode(fields[0])
            val store = SetAnalysisStore(context)
            MainActivity.WorkoutResultUi(
                sessionId = sessionId,
                title = decode(fields[1]),
                durationMinutes = fields[2].toInt(),
                completedSets = fields[3].toInt(),
                analyses = store.matchingSaved(sessionId, analyses.values).toMutableMap().apply {
                    putAll(store.loadForSession(sessionId))
                },
            )
        }.getOrNull()
    }

    fun hydrateResultAnalyses(context: Context, result: MainActivity.WorkoutResultUi) {
        val store = SetAnalysisStore(context)
        val matching = store.matchingSaved(result.sessionId, result.analyses.values)
        result.analyses.clear()
        result.analyses.putAll(matching)
        result.analyses.putAll(store.loadForSession(result.sessionId))
    }

    fun loadFinishedWorkoutResult(context: Context, sessionId: String): MainActivity.WorkoutResultUi? {
        val saved = FinishedWorkoutStore(context).evidenceForSessions(setOf(sessionId)).singleOrNull() ?: return null
        return resultFromEvidence(context, saved)
    }

    fun resultFromEvidence(context: Context, saved: FinishedWorkoutStore.Evidence): MainActivity.WorkoutResultUi {
        val sessionId = saved.snapshot.sessionId
        return MainActivity.WorkoutResultUi(
            sessionId,
            saved.title,
            saved.minutes,
            saved.snapshot.plannedSets.count { it.completed && it.cardioSettings == null },
            SetAnalysisStore(context).loadForSession(sessionId).toMutableMap(),
        )
    }

    fun loadLastWorkoutRecords(context: Context, sessionId: String): List<RecordUi> {
        val store = FinishedWorkoutStore(context)
        val pounds = store.usePounds(sessionId)
        // The session flag only says "some exercise in lb"; the latest workout still has its per-exercise choice.
        val poundExercises = store.poundExercises(sessionId)
        return store.recordHits(sessionId).map { (name, hit) ->
            RecordPresentation.record(
                context,
                DisplayLabels.exerciseName(context, hit.exerciseId, name),
                hit,
                if (poundExercises.isEmpty()) pounds else hit.exerciseId in poundExercises,
            )
        }
    }

    fun buildResultSections(context: Context, result: MainActivity.WorkoutResultUi): List<ResultSectionUi> =
        result.analyses.values.sortedWith(compareBy<SetAnalysisUi> { it.exerciseName }.thenBy { it.setIndex })
            .mapNotNull { analysis ->
                val rows = analysis.workoutResultRows(context)
                if (rows.isEmpty()) null else ResultSectionUi(
                    context.getString(
                        R.string.record_section_set,
                        DisplayLabels.exerciseName(context, analysis.exerciseId, analysis.exerciseName),
                        analysis.setIndex + 1,
                    ),
                    rows,
                    analysis.motionMetrics?.reps?.map { it.durationMs / 1000.0 }.orEmpty(),
                )
            }

    /** The saved session behind a record row; pre-session logs fall back to that day's session. */
    fun recordEvidence(context: Context, record: WorkoutRecord): FinishedWorkoutStore.Evidence? {
        val store = FinishedWorkoutStore(context)
        record.sessionId?.let { id -> return store.evidenceForSessions(setOf(id)).singleOrNull() }
        return recordEvidenceFrom(record, store.allEvidence())
    }

    fun recordEvidenceFrom(record: WorkoutRecord, all: List<FinishedWorkoutStore.Evidence>): FinishedWorkoutStore.Evidence? {
        val day = runCatching { LocalDate.parse(record.date).toEpochDay() }.getOrNull() ?: return null
        val candidates = all.filter {
            Instant.ofEpochMilli(it.snapshot.startedAtMs).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay() == day
        }
        return candidates.firstOrNull { it.title == record.title }
            ?: candidates.firstOrNull { it.minutes == record.minutes }
            ?: candidates.singleOrNull()
    }

    fun sessionSensorCaptureCount(context: Context, sessionId: String?): Int {
        if (sessionId == null) return 0
        val captures = CaptureInbox(context.applicationContext, context.getSharedPreferences(WEAR_SYNC_PREFS, Context.MODE_PRIVATE)).captureIds(sessionId).size
        val attempts = FinishedWorkoutStore(context).evidenceForSessions(setOf(sessionId)).singleOrNull()?.snapshot?.plannedSets.orEmpty()
        return captures + attempts.count { it.cardioRecord != null &&
            java.io.File(context.filesDir, "cardio-traces/${it.cardioRecord!!.id}.csv.gz").isFile }
    }

    fun sensorExportFileName(title: String, nowMs: Long = System.currentTimeMillis()): String {
        val name = title.replace(Regex("[^0-9A-Za-z가-힣._-]+"), "_").trim('_').ifBlank { "workout" }
        return "watchcoach-sensor-$name-$nowMs.zip"
    }

    fun exportSessionSensorZip(context: Context, uri: Uri, sessionId: String): Result<Int> = runCatching {
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("Cannot open selected document")
        output.use {
            CaptureInbox(context.applicationContext, context.getSharedPreferences(WEAR_SYNC_PREFS, Context.MODE_PRIVATE))
                .exportAll(it, sessionId)
        }
    }

    fun buildRecordEditDraft(context: Context, evidence: FinishedWorkoutStore.Evidence): RecordEditDraft? {
        val done = evidence.snapshot.plannedSets.filter { it.completed }
        // Timed sets carry extra state, so they stay as recorded.
        val editable = done.filterNot(dev.kyungmin.watchcoach.core.SetClock::isHold)
            .sortedWith(compareBy({ it.exerciseIndex }, { it.setIndex }))
        if (editable.isEmpty()) return null
        // The latest workout keeps its per-exercise lb choice; older workouts fall back to the session flag.
        val store = FinishedWorkoutStore(context)
        val pounds = store.usePounds(evidence.snapshot.sessionId)
        val poundExercises = store.poundExercises(evidence.snapshot.sessionId)
        val rowPounds = { exerciseId: String ->
            if (poundExercises.isEmpty()) pounds else exerciseId in poundExercises
        }
        val rows = editable.flatMap {
            listOfNotNull(
                RecordEditRow(
                    it.exerciseIndex,
                    it.setIndex,
                    DisplayLabels.exerciseName(context, it.exerciseId, it.exerciseName.ifBlank { it.exerciseId }),
                    context.getString(R.string.set_number_label, (it.setIndex + 1).toString()),
                    showsWeight = it.weightKg != null,
                    weight = it.weightKg?.let { kg ->
                        LocaleFormat.localizeDecimalString(
                            recordEditWeightText(kg, rowPounds(it.exerciseId)),
                            LocaleFormat.activeLocale(context),
                        )
                    }.orEmpty(),
                    reps = it.performedReps?.toString().orEmpty(),
                    usePounds = rowPounds(it.exerciseId),
                ),
                otherSideEditRow(
                    it,
                    context.getString(R.string.one_side_other),
                    DisplayLabels.exerciseName(context, it.exerciseId, it.exerciseName.ifBlank { it.exerciseId }),
                ),
            )
        }
        val note = if (editable.size < done.size) context.getString(R.string.record_hold_edit_unavailable) else null
        return RecordEditDraft(evidence.snapshot.sessionId, rows, note)
    }

    fun deleteRecordsNow(
        context: Context,
        workoutLogStore: WorkoutLogStore,
        records: List<WorkoutRecord>,
        activeSessionId: String?,
        deleteRaw: Boolean,
    ): MainActivity.RecordDeletion {
        val store = FinishedWorkoutStore(context)
        val days = mutableMapOf<String, MutableSet<Long>>()
        var failed = 0
        val sessions = linkedMapOf<String, Boolean>()
        val allLegacyEvidence by lazy { store.allEvidence() }
        val legacy = records.filter { record ->
            val sessionId = record.sessionId ?: recordEvidenceFrom(record, allLegacyEvidence)?.snapshot?.sessionId
            if (sessionId == null) true else {
                val withData = record.sessionId != null && activeSessionId != sessionId
                sessions[sessionId] = sessions[sessionId] == true || withData
                false
            }
        }
        val evidence = store.evidenceForSessions(sessions.keys)
        val deleteRawSessions = if (deleteRaw) sessions.filterValues { it }.keys else emptySet()
        if (!store.deleteAll(sessions, deleteRawSessions)) failed += records.size - legacy.size
        val removed = sessions.keys.filterNot(store::has).toSet()
        if (legacy.isNotEmpty()) {
            val rows = legacy.mapNotNull { record ->
                val day = runCatching { LocalDate.parse(record.date).toEpochDay() }.getOrNull()
                day?.let { Triple(it, record.title, record.minutes to record.sets) }
            }.toSet()
            val invalidRows = legacy.count { runCatching { LocalDate.parse(it.date) }.isFailure }
            failed += invalidRows
            if (rows.isNotEmpty() && runCatching {
                    workoutLogStore.remove { it.sessionId == null && Triple(it.epochDay, it.title, it.minutes to it.sets) in rows }
                }.isFailure
            ) failed += legacy.size - invalidRows
        }
        evidence.filter { it.snapshot.sessionId in removed }.forEach {
            val day = it.epochDay ?: Instant.ofEpochMilli(it.snapshot.startedAtMs).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
            days.getOrPut(it.snapshot.routineId) { mutableSetOf() } += day
        }
        return MainActivity.RecordDeletion(removed, days, failed)
    }

    fun refreshRoutinesAfterRecordDelete(
        context: Context,
        routines: List<WorkoutRoutine>,
        removedDays: Map<String, Set<Long>>,
    ): List<WorkoutRoutine>? {
        if (removedDays.isEmpty()) return null
        val remaining = runCatching { FinishedWorkoutStore(context).allEvidence() }.getOrElse {
            Log.w(EVENT_TAG, "routine last day not refreshed after record delete", it)
            return null
        }
        val candidate = routines.toMutableList()
        var changed = false
        candidate.forEachIndexed { index, routine ->
            val current = routine.lastPerformedEpochDay ?: return@forEachIndexed
            if (current !in removedDays[routine.id].orEmpty()) return@forEachIndexed
            val latest = remaining.filter { it.snapshot.routineId == routine.id }.maxOfOrNull {
                it.epochDay ?: Instant.ofEpochMilli(it.snapshot.startedAtMs).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
            }
            if (latest == current) return@forEachIndexed
            candidate[index] = routine.copy(lastPerformedEpochDay = latest)
            changed = true
        }
        return if (changed) candidate else null
    }

    fun deleteToastMessage(context: Context, single: Boolean, totalCount: Int, failed: Int): String = when {
        single -> context.getString(if (failed == 0) R.string.record_delete_done else R.string.record_delete_failed)
        failed == 0 -> context.countText(R.plurals.record_delete_some_done, totalCount)
        else -> context.countText(R.plurals.record_delete_some_failed, failed)
    }
}
