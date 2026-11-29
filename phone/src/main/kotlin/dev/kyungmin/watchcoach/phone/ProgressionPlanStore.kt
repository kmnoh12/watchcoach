package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.json.JSONArray
import org.json.JSONObject

/** Persists application provenance, not success counters. Targets always derive from finished records. */
internal class ProgressionPlanStore(private val context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("progression-plans", Context.MODE_PRIVATE)

    fun prefill(routine: WorkoutRoutine): Result<Unit> = synchronized(lock) { runCatching {
        val settings = ProgressionSettingsStore(context).load().getOrThrow()
        val history = ExerciseHistoryStore(context).loadForCarry().all
        val edit = prefs.edit()
        val changes = mutableListOf<() -> Unit>()
        routine.exercises.forEachIndexed { index, original ->
            val definition = original.exercise
            val ownHistory = history.filter { it.exerciseId == definition.id && it.equipment == definition.equipment }
            val key = "plan:${routine.id}:$index:${definition.id}"
            val saved = prefs.getString(key, null)?.let(::JSONObject)
                ?.takeIf { it.optString("equipment", definition.equipment) == definition.equipment }
            val beforeRepair = original.sets.joinToString("|") { "${it.weightKg}:${it.targetReps}:${it.setType}" }
            val legacyPlan = saved?.optString("source").orEmpty().substringBefore('/') != ENGINE_RULES
            val manualTargets = saved?.optJSONArray("manual")?.let { flags -> (0 until flags.length()).any { flags.optBoolean(it) } } == true
            // Routine targets and plan metadata are saved separately. Retry if the previous routine write failed.
            val retryRepair = beforeRepair.isNotEmpty() && saved?.optString("repairFrom") == beforeRepair
            val repaired = if (definition.kind != ExerciseKind.HOLD &&
                (retryRepair || (legacyPlan && !manualTargets && copiedTargets(original, history, ownHistory)))
            ) repairedSets(original, ownHistory) else null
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
            val signature = item.sets.joinToString("|") { "${it.setId}:${it.setType}:${it.gripType}" }
            val source = ownHistory
                .maxWithOrNull(compareBy<ExerciseLog> { it.epochDay }.thenBy { it.startedAtMs }
                    .thenBy { it.sessionId.orEmpty() }.thenBy { it.exerciseIndex }.thenBy { it.routineId.orEmpty() })
            // Include corrected evidence so a late manual correction is recalculated once.
            val sessionSource = source?.let { "${it.sessionId}:${it.epochDay}:${it.startedAtMs}" }.orEmpty()
            val evidenceToken = source?.let { ExerciseHistoryCodec.encode(listOf(it)) }.orEmpty()
            val sameLayout = repaired == null && saved?.optString("layout") == signature
            val oldTargets = if (sameLayout) saved?.optJSONArray("targets") else null
            val oldUpper = if (sameLayout) saved?.optJSONArray("upper") else null
            val sets = item.sets.mapIndexed { i, set ->
                val previous = oldTargets?.optJSONObject(i)
                val editedReps = previous != null && previous.getInt("reps") != set.targetReps
                val upper = if (editedReps) maxOf(ProgressionDefaults.upper(item.exercise.pattern) ?: 10, set.targetReps)
                    else oldUpper?.optInt(i)?.takeIf { it > 0 } ?: maxOf(ProgressionDefaults.upper(item.exercise.pattern) ?: 10, set.targetReps)
                ProgressionSetTarget("${set.setId}:${set.setType}:${set.gripType}", set.weightKg, set.targetReps, set.setType == SetType.WARMUP, upper)
            }
            val plan = ProgressionPlan(ProgressionKey(routine.id, item.exercise.id, index, item.exercise.equipment), sets, item.exercise.pattern, load(item))
            val increment = ProgressionIncrementStore(context).candidate(item.exercise.id, item.exercise.equipment,
                ownHistory.flatMap { it.sets }.mapNotNull { it.weightKg }).getOrThrow()
            // ENGINE_RULES changes whenever engine rules change, so targets saved by an older rule are recomputed once.
            val token = "$ENGINE_RULES/$evidenceToken/${settings.speed.name}/${increment.kg}/${increment.needsConfirmation}/${increment.observedSteps}/${increment.confirmed}"
            val previousPositions = saved?.optString("layout").orEmpty().split('|').map { it.substringBefore(':') }.toSet()
            val changedExistingLayout = saved != null && !sameLayout && item.sets.any { it.setId in previousPositions }
            val output = if (repaired != null || !settings.enabled ||
                (sameLayout && saved?.optString("source") == token) || changedExistingLayout
            ) null else ProgressionEngine().nextTargets(plan, ownHistory, settings, increment)
            val manual = sets.mapIndexed { i, target ->
                val old = oldTargets?.optJSONObject(i)
                val edited = old != null && (target.weightKg != old.nullableDouble("weight") || target.targetReps != old.getInt("reps"))
                edited || (sameLayout && saved?.optString("sessionSource") == sessionSource && saved?.optJSONArray("manual")?.optBoolean(i) == true)
            }
            val next = sets.mapIndexed { i, target ->
                val old = oldTargets?.optJSONObject(i)
                val unchanged = old == null || (target.weightKg == old.nullableDouble("weight") && target.targetReps == old.getInt("reps"))
                // Explicit user edits win, and working sets sharing that weight stay with them so one group never splits.
                val groupEdited = target.weightKg != null && !target.isWarmup && sets.indices.any { j ->
                    manual[j] && !sets[j].isWarmup && sets[j].weightKg == target.weightKg }
                if (unchanged && !manual[i] && !groupEdited) output?.getOrNull(i) ?: target else target
            }
            val record = JSONObject().put("equipment", definition.equipment).put("layout", signature).put("source", token).put("evidence", evidenceToken).put("sessionSource", sessionSource).put("manual", JSONArray(manual))
                .put("upper", JSONArray(next.map { it.upperReps }))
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
        val bodyWeight = UserProfileStore(context).deviceProfile()?.profile?.weightKg
        var offset = 0
        val rows = routine.exercises.flatMapIndexed { index, item ->
            val saved = prefs.getString("plan:${routine.id}:$index:${item.exercise.id}", null)?.let(::JSONObject)
                ?.takeIf { it.optString("equipment", item.exercise.equipment) == item.exercise.equipment &&
                    it.optString("layout") == item.sets.joinToString("|") { set -> "${set.setId}:${set.setType}:${set.gripType}" } }
            item.sets.mapIndexed { i, set -> JSONObject().put("exerciseIndex", index).put("setIndex", i)
                .put("sessionSetId", sessionSets[offset++]).put("bodyWeight", bodyWeight ?: JSONObject.NULL)
                .put("position", "${set.setId}:${set.setType}:${set.gripType}")
                .put("upper", saved?.optJSONArray("upper")?.optInt(i)?.takeIf { it > 0 }
                    ?: maxOf(ProgressionDefaults.upper(item.exercise.pattern) ?: 10, set.targetReps)) }
        }
        check(prefs.edit().putString("session:$sessionId", JSONArray(rows).toString()).commit())
    } }

    fun logs(snapshot: WorkoutSnapshot, day: Long, analyses: Map<String, SetAnalysisUi> = emptyMap()): List<ExerciseLog> = synchronized(lock) {
        val metadata = prefs.getString("session:${snapshot.sessionId}", null)?.let(::JSONArray)
        snapshot.plannedSets.groupBy { it.exerciseIndex }.map { (index, sets) ->
            ExerciseLog(sets.first().exerciseId, day, sets.sortedBy { it.setIndex }.map { set ->
                val row = metadata?.let { array -> (0 until array.length()).map { array.getJSONObject(it) }
                    .firstOrNull { it.optString("sessionSetId") == set.setId } }
                val analysis = analyses[SetIdentity.key(set.exerciseId, set.setIndex, set.setId, set.attemptId)]
                // Matches the analyzer's existing adoption threshold; explicit manual input always wins.
                val eligible = set.repSource != SetRepSource.ESTIMATED &&
                    (set.repSource == SetRepSource.MANUAL || analysis?.repConfidence?.let { it.isFinite() && it >= 0.72 } != false)
                LoggedSet(set.weightKg, set.performedReps ?: 0, set.targetReps, set.setType == "WARMUP", set.completed,
                    set.performedReps != null, row?.getString("position")?.substringBefore(":")?.let { "$it:${set.setType}:${set.gripType}" }.orEmpty(),
                    maxOf(row?.optInt("upper") ?: 0, ProgressionDefaults.upper(set.pattern) ?: 10, set.targetReps),
                    row?.let { if (it.isNull("bodyWeight")) null else it.getDouble("bodyWeight") }, progressionLoad(set.exerciseId, set.exerciseName, set.pattern, set.equipment, sets.map { it.weightKg }), eligible, set.completedDurationMs, set.durationSeconds, set.targetDurationSeconds)
            }, snapshot.sessionId, snapshot.startedAtMs, snapshot.routineId, index, sets.first().equipment)
        }
    }

    /** Old routines have no target provenance. Require a distinctive full match before changing saved inputs. */
    private fun copiedTargets(item: RoutineExercise, history: List<ExerciseLog>, ownHistory: List<ExerciseLog>): Boolean {
        if (item.sets.any { it.completed } || item.sets.map { it.weightKg to it.targetReps }.distinct().size < 2) return false
        val targets = item.sets.map { it.targetReps }
        fun matches(rows: List<LoggedSet>, weight: (Double?) -> Double? = { it }): Boolean =
            rows.size == item.sets.size && rows.indices.all { i ->
                val log = rows[i]
                val set = item.sets[i]
                log.completed && log.repsEntered && log.isWarmup == (set.setType == SetType.WARMUP) && weight(log.weightKg) == set.weightKg
            } && (rows.map { it.reps } == targets || rows.map { it.targetReps } == targets)
        fun matchesLog(log: ExerciseLog) = matches(log.sets) || matches(ExerciseDefaults.workingSets(log))
        if (ownHistory.any(::matchesLog)) return false
        return history.any { log ->
            if (log.exerciseId == item.exercise.id && log.equipment == item.exercise.equipment) return@any false
            val source = WorkoutData.catalog.firstOrNull { it.id == log.exerciseId }
            matchesLog(log) || (source != null && source.pattern.isNotBlank() && source.pattern == item.exercise.pattern &&
                matches(ExerciseDefaults.workingSets(log)) { ExerciseDefaults.legacyRelatedWeight(it, log.equipment, item.exercise) })
        }
    }

    private fun repairedSets(item: RoutineExercise, history: List<ExerciseLog>): MutableList<PlannedSet> {
        val fresh = ExerciseDefaults.newExercise(item.exercise, UserProfileStore(context).deviceProfile()?.profile, history)
        if (fresh.sets.map { it.setType } != item.sets.map { it.setType }) return fresh.sets
        return fresh.sets.zip(item.sets).mapTo(mutableListOf()) { (target, old) ->
            old.copy(weightKg = target.weightKg, targetReps = target.targetReps)
        }
    }

    private fun load(item: RoutineExercise) = progressionLoad(item.exercise.id, item.exercise.name, item.exercise.pattern, item.exercise.equipment, item.sets.map { it.weightKg })
    private fun JSONObject.nullableDouble(key: String): Double? = if (isNull(key)) null else getDouble(key)
    companion object {
        private val lock = Any()
        /** 3: identify and repair targets copied across exercise/equipment boundaries. */
        private const val ENGINE_RULES = "rules3"
    }
}

internal fun progressionLoad(id: String, name: String, pattern: String, equipment: String, weights: List<Double?>): ProgressionLoad = when {
    pattern in setOf("plank", "time", "duration") -> ProgressionLoad.TIME
    id.contains("assisted") || name.contains("어시스트") || name.contains("어시스티드") -> ProgressionLoad.ASSISTANCE
    id == "weighted_dip" || id == "weighted_pull_up" -> ProgressionLoad.WEIGHTED_BODYWEIGHT
    equipment == "맨몸" && weights.all { (it ?: 0.0) == 0.0 } -> ProgressionLoad.BODYWEIGHT
    equipment == "맨몸" -> ProgressionLoad.WEIGHTED_BODYWEIGHT
    else -> ProgressionLoad.EXTERNAL
}
