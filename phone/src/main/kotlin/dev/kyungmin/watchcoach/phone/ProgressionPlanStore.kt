package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.json.JSONArray
import org.json.JSONObject

/** Persists application provenance, not success counters. Targets always derive from finished records. */
internal class ProgressionPlanStore(private val context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("progression-plans", Context.MODE_PRIVATE)

    fun prefill(routine: WorkoutRoutine, poundExercises: Set<String>? = null): Result<Unit> = synchronized(lock) { runCatching {
        val settings = ProgressionSettingsStore(context).load().getOrThrow()
        val defaultPounds = poundExercises == null && WorkoutUnitStore(context).defaultUnitIsPounds()
        val history = ExerciseHistoryStore(context).loadForCarry().all
        val edit = prefs.edit()
        val changes = mutableListOf<() -> Unit>()
        routine.exercises.forEachIndexed { index, original ->
            val definition = original.exercise
            if (definition.cardioMachine != null) return@forEachIndexed
            val ownHistory = history.filter { it.exerciseId == definition.id && it.equipment == definition.equipment }
            val key = "plan:${routine.id}:$index:${definition.id}"
            val saved = prefs.getString(key, null)?.let(::JSONObject)
                ?.takeIf { it.optString("equipment", definition.equipment) == definition.equipment }
            val beforeRepair = original.sets.joinToString("|") { "${it.weightKg}:${it.targetReps}:${it.setType}" }
            // Plans saved before rules4 predate the copied-target repair; later rule bumps only recompute targets.
            val savedRules = saved?.optString("source").orEmpty().substringBefore('/').removePrefix("rules").toIntOrNull() ?: 0
            val legacyPlan = savedRules < 4
            // Only trust retries recorded by the current repair, which requires preexisting own history.
            val retryRepair = !legacyPlan && beforeRepair.isNotEmpty() && saved?.optString("repairFrom") == beforeRepair
            val repairNeeded = when {
                definition.kind == ExerciseKind.HOLD -> false
                retryRepair -> ownHistory.any { ExerciseDefaults.workingSets(it).isNotEmpty() }
                legacyPlan -> copiedTargets(routine.id, index, original, history, ownHistory, saved)
                else -> false
            }
            val repaired = if (repairNeeded) repairedSets(original, ownHistory) else null
            if (!settings.enabled && repaired == null) return@forEachIndexed
            val item = if (repaired == null) original else original.copy(sets = repaired)
            if (item.exercise.kind == ExerciseKind.HOLD) {
                val source = ownHistory
                    .maxWithOrNull(compareBy<ExerciseLog> { it.epochDay }.thenBy { it.startedAtMs }
                        .thenBy { it.sessionId.orEmpty() }.thenBy { it.exerciseIndex }.thenBy { it.routineId.orEmpty() })
                if (source != null) {
                    val key = "hold:${routine.id}:$index:${item.exercise.id}"
                    val token = ExerciseHistoryCodec.encode(listOf(source))
                    if (prefs.getString(key, null) != token) {
                        val work = source.sets.filter { !it.isWarmup }
                        val met = HoldExercise.nextTarget(work, 30) > 30
                        edit.putString(key, token)
                        changes += { if (met) item.sets.filter { !it.completed && it.setType != SetType.WARMUP }.forEach { it.targetDurationSeconds = ((it.targetDurationSeconds ?: 30) + 5).coerceAtMost(9_999) } }
                    }
                }
                return@forEachIndexed
            }
            val signature = layout(item)
            val engine = ProgressionEngine()
            val planKey = ProgressionKey(routine.id, item.exercise.id, index, item.exercise.equipment, routine.otherSlots(index))
            val source = engine.sessions(planKey, ownHistory).firstOrNull()
            // Include corrected evidence so a late manual correction is recalculated once.
            val sessionSource = source?.let { "${it.sessionId}:${it.epochDay}:${it.startedAtMs}" }.orEmpty()
            val evidenceToken = source?.let { ExerciseHistoryCodec.encode(listOf(it)) }.orEmpty()
            val sameLayout = repaired == null && saved?.optString("layout") == signature
            // A warmup or a new set can change array indices. Keep edits and ceilings with their original set.
            val positions = saved?.optString("layout").orEmpty().split('|')
            val savedIndices = item.sets.map { set ->
                if (repaired != null) -1 else positions.indexOfFirst { it.substringBefore(':') == set.setId }
            }
            val oldTargets = saved?.optJSONArray("targets")
            val oldUpper = saved?.optJSONArray("upper")
            val sets = item.sets.mapIndexed { i, set ->
                val previous = oldTargets?.optJSONObject(savedIndices[i])
                val editedReps = previous != null && previous.getInt("reps") != set.targetReps
                val default = ProgressionDefaults.upper(item.exercise.pattern) ?: 10
                // Before rules11 the ceiling saved here could be the temporary 20 of a big step; it must not stick.
                val savedUpper = oldUpper?.optInt(savedIndices[i])?.takeIf { it > 0 }
                    ?.let { if (savedRules < 11 && it == 20) default else maxOf(default, it) }
                val upper = if (editedReps) maxOf(default, set.targetReps) else savedUpper ?: maxOf(default, set.targetReps)
                ProgressionSetTarget(set.positionKey(), set.weightKg, set.targetReps, set.setType == SetType.WARMUP, upper)
            }
            val plan = ProgressionPlan(planKey, sets, item.exercise.pattern, load(item))
            val unit = if (defaultPounds || definition.id in poundExercises.orEmpty()) WeightUnit.LB else WeightUnit.KG
            val increment = ProgressionIncrementStore(context).candidate(item.exercise.id, item.exercise.equipment,
                ownHistory.flatMap { it.sets }.mapNotNull { it.weightKg }, unit).getOrThrow()
            // ENGINE_RULES changes whenever engine rules change, so targets saved by an older rule are recomputed once.
            val token = "$ENGINE_RULES/$evidenceToken/${settings.speed.name}/${increment.kg}/${increment.needsConfirmation}/${increment.observedSteps}/${increment.confirmed}" +
                if (unit == WeightUnit.LB) "/lb" else ""
            val output = if (repaired != null || !settings.enabled ||
                (sameLayout && saved?.optString("source") == token)
            ) null else engine.nextTargets(plan, ownHistory, settings, increment)
            val manual = sets.mapIndexed { i, target ->
                val old = oldTargets?.optJSONObject(savedIndices[i])
                val edited = old != null && (target.weightKg != old.nullableDouble("weight") || target.targetReps != old.getInt("reps"))
                edited || (saved?.optString("sessionSource") == sessionSource && saved?.optJSONArray("manual")?.optBoolean(savedIndices[i]) == true)
            }
            val next = sets.mapIndexed { i, target ->
                // Explicit user edits win, and working sets sharing that weight stay with them so one group never splits.
                val groupEdited = target.weightKg != null && !target.isWarmup && sets.indices.any { j ->
                    manual[j] && !sets[j].isWarmup && sets[j].weightKg == target.weightKg }
                if (!manual[i] && !groupEdited) output?.getOrNull(i) ?: target else target
            }
            val record = JSONObject().put("equipment", definition.equipment).put("layout", signature).put("source", token).put("evidence", evidenceToken).put("sessionSource", sessionSource).put("manual", JSONArray(manual))
                .put("upper", JSONArray(sets.map { it.upperReps }))
                .put("targets", JSONArray(next.map { JSONObject().put("weight", it.weightKg ?: JSONObject.NULL).put("reps", it.targetReps) }))
            if (repaired != null) record.put("repairFrom", beforeRepair)
            edit.putString(key, record.toString())
            changes += {
                if (repaired != null) {
                    original.sets.clear()
                    original.sets.addAll(repaired)
                }
                next.forEachIndexed { i, target ->
                    original.sets[i].weightKg = target.weightKg
                    original.sets[i].targetReps = target.targetReps
                }
            }
        }
        check(edit.commit())
        changes.forEach { it() }
    } }

    /** Called before a session/offer is persisted; snapshot IDs may differ from routine IDs. */
    fun register(sessionId: String, routine: WorkoutRoutine, sessionSets: List<String>): Result<Unit> = synchronized(lock) { runCatching {
        val bodyWeight = UserProfileStore(context).workoutProfile()?.weightKg
        var offset = 0
        val rows = routine.exercises.flatMapIndexed { index, item ->
            val saved = prefs.getString("plan:${routine.id}:$index:${item.exercise.id}", null)?.let(::JSONObject)
                ?.takeIf { it.optString("equipment", item.exercise.equipment) == item.exercise.equipment &&
                    it.optString("layout") == layout(item) }
            item.sets.mapIndexed { i, set -> JSONObject().put("exerciseIndex", index).put("setIndex", i)
                .put("sessionSetId", sessionSets[offset++]).put("bodyWeight", bodyWeight ?: JSONObject.NULL)
                .put("position", set.positionKey())
                .put("upper", saved?.optJSONArray("upper")?.optInt(i)?.takeIf { it > 0 }
                    ?: maxOf(ProgressionDefaults.upper(item.exercise.pattern) ?: 10, set.targetReps)) }
        }
        check(prefs.edit().putString("session:$sessionId", JSONArray(rows).toString()).commit())
    } }

    internal fun sessionMetadata(sessionId: String): String? = prefs.getString("session:$sessionId", null)

    /** Session IDs are fresh. The registered position points back to the saved routine set. */
    fun routineSetIds(sessionId: String): Map<String, String> = runCatching {
        val rows = JSONArray(sessionMetadata(sessionId) ?: return emptyMap())
        buildMap {
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val id = row.optString("position").substringBefore(':')
                if (id.isNotEmpty()) putIfAbsent(row.optString("sessionSetId"), id)
            }
        }
    }.getOrDefault(emptyMap())

    fun logs(snapshot: WorkoutSnapshot, day: Long, analyses: Map<String, SetAnalysisUi> = emptyMap()): List<ExerciseLog> = synchronized(lock) {
        projectLogs(snapshot, day, sessionMetadata(snapshot.sessionId), analyses)
    }

    internal fun projectLogs(snapshot: WorkoutSnapshot, day: Long, rawMetadata: String?, analyses: Map<String, SetAnalysisUi> = emptyMap()): List<ExerciseLog> {
        val metadata = rawMetadata?.let(::JSONArray)
        // Sets added during the workout have no row of their own; the body weighed the same for them.
        val bodyWeight = metadata?.let { array -> (0 until array.length()).map { array.getJSONObject(it) }
            .firstOrNull { !it.isNull("bodyWeight") }?.getDouble("bodyWeight") }
        val rowsBySet = buildMap {
            if (metadata != null && snapshot.plannedSets.isNotEmpty()) {
                for (index in 0 until metadata.length()) {
                    val row = metadata.getJSONObject(index)
                    putIfAbsent(row.optString("sessionSetId"), row)
                }
            }
        }
        return snapshot.plannedSets.filter { it.exerciseKind.cardioMachine == null }.groupBy { it.exerciseIndex }.map { (index, sets) ->
            ExerciseLog(sets.first().exerciseId, day, sets.sortedBy { it.setIndex }.map { set ->
                val row = rowsBySet[set.setId]
                val analysis = analyses[SetIdentity.key(set.exerciseId, set.setIndex, set.setId, set.attemptId)]
                // The confidence is nearly a constant per exercise (lateral raises 0.59, shoulder presses 0.55), so a recount
                // that agrees with the saved reps is enough on its own. Explicit manual input always wins.
                val recounted = analysis?.phoneReps?.let { kotlin.math.abs(it - (set.performedReps ?: 0)) <= 1 } == true
                val eligible = set.repSource != SetRepSource.ESTIMATED && (set.repSource == SetRepSource.MANUAL || recounted ||
                    analysis?.repConfidence?.let { it.isFinite() && it >= 0.72 } != false)
                LoggedSet(set.weightKg, set.performedReps ?: 0, set.targetReps, set.setType == "WARMUP", set.completed,
                    set.performedReps != null, row?.getString("position")?.substringBefore(":")?.let { "$it:${set.setType}:${set.gripType}" }.orEmpty(),
                    // The ceiling the plan had. Reps already above it must not lift it, or the result shows another goal.
                    row?.optInt("upper")?.takeIf { it > 0 } ?: maxOf(ProgressionDefaults.upper(set.pattern) ?: 10, set.targetReps),
                    row?.takeUnless { it.isNull("bodyWeight") }?.getDouble("bodyWeight") ?: bodyWeight,
                    progressionLoad(set.exerciseId, set.exerciseName, set.pattern, set.equipment, sets.map { it.weightKg }),
                    eligible, set.completedDurationMs, set.durationSeconds, set.targetDurationSeconds,
                    assistedSet = set.setType == "ASSISTED")
            }, snapshot.sessionId, snapshot.startedAtMs, snapshot.routineId, index, sets.first().equipment)
        }
    }

    /** Legacy plans have no copy date. Leave a potential first-time borrow alone if any matching log is old enough. */
    private fun copiedTargets(
        routineId: String, index: Int, item: RoutineExercise, history: List<ExerciseLog>,
        ownHistory: List<ExerciseLog>, saved: JSONObject?,
    ): Boolean {
        val ownWork = ownHistory.filter { ExerciseDefaults.workingSets(it).isNotEmpty() }
        if (ownWork.isEmpty() || item.sets.any { it.completed } ||
            item.sets.map { it.weightKg to it.targetReps }.distinct().size < 2
        ) return false
        val targets = item.sets.map { it.targetReps }
        fun matches(rows: List<LoggedSet>, weight: (Double?) -> Double? = { it }): Boolean =
            rows.size == item.sets.size && rows.indices.all { i ->
                val log = rows[i]
                val set = item.sets[i]
                log.completed && log.repsEntered && log.isWarmup == (set.setType == SetType.WARMUP) && weight(log.weightKg) == set.weightKg
            } && (rows.map { it.reps } == targets || rows.map { it.targetReps } == targets)
        fun matchesLog(log: ExerciseLog) = matches(log.sets) || matches(ExerciseDefaults.workingSets(log))
        if (ownHistory.any(::matchesLog)) return false
        val donors = history.mapNotNull { log ->
            if (log.exerciseId == item.exercise.id && log.equipment == item.exercise.equipment) return@mapNotNull null
            val raw = matchesLog(log)
            val shared = raw && sharesSavedTargets(routineId, index, item, log)
            val related = item.exercise.pattern.isNotBlank() &&
                WorkoutData.catalog.any { it.id == log.exerciseId && it.pattern == item.exercise.pattern }
            val copied = shared || (related && (raw || matches(ExerciseDefaults.workingSets(log)) {
                // Old copies were rounded to 1 kg.
                ExerciseDefaults.relatedWeight(it, log.equipment, item.exercise, dumbbellStep = false)
            }))
            (log to shared).takeIf { copied }
        }
        if (donors.isEmpty() || donors.any { (donor, _) -> ownWork.none { own -> recordedBefore(own, donor) } }) return false
        val manualTargets = saved?.optJSONArray("manual")?.let { flags -> (0 until flags.length()).any { flags.optBoolean(it) } } == true
        // An old round trip reused the IDs and could mark the copied numbers as manual. Require both saved plans to match.
        return !manualTargets || (saved != null && savedTargetsMatch(saved, item) && donors.any { (_, shared) -> shared })
    }

    private fun recordedBefore(own: ExerciseLog, donor: ExerciseLog): Boolean =
        own.epochDay < donor.epochDay ||
            (own.epochDay == donor.epochDay && own.startedAtMs > 0 && own.startedAtMs < donor.startedAtMs)

    private fun sharesSavedTargets(routineId: String, index: Int, item: RoutineExercise, donor: ExerciseLog): Boolean {
        if (donor.exerciseId == item.exercise.id) return false
        val other = prefs.getString("plan:$routineId:$index:${donor.exerciseId}", null)?.let(::JSONObject) ?: return false
        return other.optString("equipment", donor.equipment) == donor.equipment && savedTargetsMatch(other, item)
    }

    private fun savedTargetsMatch(saved: JSONObject, item: RoutineExercise): Boolean {
        if (saved.optString("layout") != layout(item)) return false
        val rows = saved.optJSONArray("targets") ?: return false
        return rows.length() == item.sets.size && item.sets.indices.all { i ->
            val set = item.sets[i]
            val row = rows.optJSONObject(i) ?: return@all false
            row.nullableDouble("weight") == set.weightKg && row.optInt("reps", -1) == set.targetReps
        }
    }

    private fun layout(item: RoutineExercise): String =
        item.sets.joinToString("|") { it.positionKey() }

    private fun repairedSets(item: RoutineExercise, history: List<ExerciseLog>): MutableList<PlannedSet> {
        val fresh = ExerciseDefaults.newExercise(item.exercise, UserProfileStore(context).workoutProfile(), history)
        if (fresh.sets.map { it.setType } != item.sets.map { it.setType }) return fresh.takingSupersetOf(item).sets
        return fresh.sets.zip(item.sets).mapTo(mutableListOf()) { (target, old) ->
            old.copy(weightKg = target.weightKg, targetReps = target.targetReps)
        }
    }

    private fun load(item: RoutineExercise) = progressionLoad(item.exercise.id, item.exercise.name, item.exercise.pattern, item.exercise.equipment, item.sets.map { it.weightKg })
    private fun JSONObject.nullableDouble(key: String): Double? = if (isNull(key)) null else getDouble(key)
    companion object {
        private val lock = Any()
        /**
         * 4: repair copied targets only when the destination already had usable history.
         * 5: a plan the latest record cannot explain (sets added that day) is rebuilt from that record (#41).
         * 6: a weight raise moves one set first, with reps estimated from the old load.
         * 7: rebuild from actual working sets, including missed top sets, independently of warmups.
         * 8: retry a missed top set still in the routine after a one-off change in set count.
         * 9: also retry a missed top set shifted by a replacement at the same count.
         * 10: a set that failed at the old weight no longer follows a raise; a skipped repeat keeps its own record.
         * 11: hinges, loaded small moves and bodyweight reps progress; kettlebells and plates have a step; the 20-rep ceiling
         *     ends with the big step; sets at or over the ceiling confirm a raise; a one-off set count still counts.
         * 12: the reps after a raise are rounded to the nearest; climbing sets raise the last one; only cable lateral raises and
         *     rotations still keep their weight on a big step.
         */
        private const val ENGINE_RULES = "rules12"
    }
}

/** Other positions holding the same exercise on the same equipment. */
internal fun WorkoutRoutine.otherSlots(index: Int): Set<Int> = exercises.indices.filterTo(mutableSetOf()) {
    it != index && exercises[it].exercise.id == exercises[index].exercise.id &&
        exercises[it].exercise.equipment == exercises[index].exercise.equipment
}

internal fun PlannedSet.positionKey() = "$setId:$setType:$gripType"

internal fun progressionLoad(id: String, name: String, pattern: String, equipment: String, weights: List<Double?>): ProgressionLoad = when {
    pattern in setOf("plank", "time", "duration") -> ProgressionLoad.TIME
    AssistedExercise.matches(id, name) -> ProgressionLoad.ASSISTANCE
    id == "weighted_dip" || id == "weighted_pull_up" -> ProgressionLoad.WEIGHTED_BODYWEIGHT
    equipment == "맨몸" && weights.all { (it ?: 0.0) == 0.0 } -> ProgressionLoad.BODYWEIGHT
    equipment == "맨몸" -> ProgressionLoad.WEIGHTED_BODYWEIGHT
    else -> ProgressionLoad.EXTERNAL
}
