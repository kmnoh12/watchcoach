package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.Log
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.calories
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.CardioSettings
import java.time.Instant
import java.time.ZoneId
import java.text.NumberFormat

internal val CardioRecord.day get() = Instant.ofEpochMilli(startedMs).atZone(ZoneId.systemDefault()).toLocalDate()

/** Read-only compatibility for the old preferences. Remove each row only after the finished session is durable. */
internal class CardioHistory(private val context: Context) {
    private val history = context.getSharedPreferences("cardio-history", Context.MODE_PRIVATE)
    private val pulse = context.getSharedPreferences("cardio-pulse", Context.MODE_PRIVATE)

    fun migrate() = synchronized(lock) {
        runCatching { importUnfinished() }.onFailure { Log.w("WatchCoachCardio", "old running cardio kept for a later try", it) }
        for ((id, value) in history.all) {
            val text = value as? String ?: continue
            if (text.isEmpty()) continue // Keep old deletion receipts.
            // This runs at every start: one bad row stays where it is and must not stop the app or the other rows.
            runCatching {
                val row = CardioRecord.decode(text)
                require(row.id == id)
                val bpm = pulse.getInt(id, 0).takeIf { it > 0 } ?: row.averageBpm
                FinishedWorkoutStore(context).importCardio(row.copy(averageBpm = bpm), pulse.getBoolean("provisional:$id", false))
                check(history.edit().remove(id).commit())
                check(pulse.edit().remove(id).remove("provisional:$id").commit())
            }.onFailure { Log.w("WatchCoachCardio", "old cardio record kept for a later try id=$id", it) }
        }
    }

    /**
     * The one cardio an older app version was still running. It is saved with the time so far; the watch's own result
     * replaces it by ID when it arrives. Stored as "since/acknowledged/id|started|settings|phase|elapsed|...".
     */
    private fun importUnfinished() {
        val old = context.getSharedPreferences("phone-cardio", Context.MODE_PRIVATE)
        val (since, _, command) = old.getString("active", null)?.split('/', limit = 3) ?: return
        val fields = command.split('|')
        val settings = CardioSettings.decode(fields[2])
        val running = if (fields[3] == "RUNNING") (System.currentTimeMillis() - since.toLong()).coerceAtLeast(0) else 0L
        val elapsed = fields[4].toLong() + running
        val weight = UserProfileStore(context).deviceProfile()?.profile?.weightKg
        FinishedWorkoutStore(context).importCardio(CardioRecord(fields[0], fields[1].toLong(), elapsed, settings, null,
            settings.calories(elapsed, weight, null, null), null), true)
        check(old.edit().clear().commit())
    }

    fun receive(record: CardioRecord): Boolean = synchronized(lock) {
        migrate()
        if (history.getString(record.id, null) == "") return@synchronized false
        FinishedWorkoutStore(context).importCardio(record, false)
    }

    fun load(): List<CardioRecord> {
        migrate()
        return FinishedWorkoutStore(context).allEvidence().flatMap { evidence ->
            evidence.snapshot.plannedSets.mapNotNull { it.cardioRecord }
        }
    }

    companion object { private val lock = Any() }
}

internal fun CardioRecord.asSnapshot(): WorkoutSnapshot {
    val exercise = WorkoutData.catalog.single { it.id == settings.machine.exerciseId }
    val set = dev.kyungmin.watchcoach.core.PlannedSetSnapshot(0, exercise.id, 0, 0, null, true,
        exerciseName = exercise.name, exerciseKind = exercise.kind, bodyCategory = exercise.bodyCategory,
        equipment = exercise.equipment, pattern = exercise.pattern, setId = id, attemptId = id, identityRequired = true,
        workingStartedAtMs = startedMs, completedDurationMs = elapsedMs, completedActiveMs = elapsedMs,
        durationSeconds = (elapsedMs / 1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        cardioSettings = settings, cardioRecord = this)
    return WorkoutSnapshot(sessionId = id, routineId = "free", routineName = exercise.name, exerciseIndex = 0,
        setIndex = 0, plannedSets = listOf(set), performedReps = emptyMap(),
        phase = dev.kyungmin.watchcoach.core.WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = startedMs, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = null, captureStates = emptyMap())
}

internal fun CardioRecord.title(context: Context) = settings.machine.exerciseId.let { id ->
    DisplayLabels.exerciseName(context, WorkoutData.catalog.single { it.id == id })
}

internal fun cardioTime(elapsedMs: Long): String {
    val seconds = elapsedMs / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%02d:%02d".format(seconds / 60, seconds % 60)
}

internal fun CardioSettings.primaryLabel() = when {
    treadmill -> R.string.cardio_speed
    machine == CardioMachine.BIKE -> R.string.cardio_intensity
    else -> R.string.cardio_level
}

internal fun CardioSettings.metrics(context: Context, withUnits: Boolean = true): List<Pair<String, String>> = buildList {
    if (!adjustable) return@buildList
    val speed = if (treadmill && withUnits) context.getString(R.string.cardio_speed_value, primary) else primary
    add(context.getString(primaryLabel()) to speed)
    if (treadmill) {
        val grade = if (withUnits) context.getString(R.string.cardio_grade_value, secondary) else secondary.orEmpty()
        add(context.getString(R.string.cardio_grade) to grade)
    }
    if (machine == CardioMachine.BIKE && watts > 0) add(context.getString(R.string.cardio_watts) to if (withUnits) "$watts W" else watts.toString())
}

internal fun CardioRecord.metrics(context: Context, withUnits: Boolean = true): List<Pair<String, String>> {
    val inputs = settings.metrics(context, withUnits)
    val locale = context.resources.configuration.locales[0]
    val decimal = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }
    if (settings.treadmill) {
        val speed = (decimal.clone() as NumberFormat).apply { minimumFractionDigits = 1 }.format(averagePace / 10)
        val distance = decimal.format(requireNotNull(distanceKm))
        return listOf(
            context.getString(R.string.cardio_avg_speed) to if (withUnits) context.getString(R.string.cardio_speed_value, speed) else speed,
            context.getString(R.string.cardio_distance) to if (withUnits) "$distance km" else distance,
        ) + inputs.drop(1)
    }
    if (settings.machine == CardioMachine.STAIRS && pace != null) {
        return listOf(context.getString(R.string.cardio_avg_level) to decimal.format(averagePace))
    }
    return inputs
}

/** Steps, and on real stairs the floors gone up and down. */
internal fun CardioRecord.stepText(context: Context): String? = listOfNotNull(
    steps?.let {
        val label = if (settings.machine == CardioMachine.STAIRS) R.string.cardio_flights else R.string.cardio_steps
        context.getString(label, NumberFormat.getIntegerInstance().format(it))
    },
    climbedM?.let { context.getString(R.string.cardio_floors, floors(it), floors(descendedM ?: 0)) },
).joinToString(" · ").ifEmpty { null }

private fun floors(meters: Int) = NumberFormat.getIntegerInstance().format(Math.round(meters / dev.kyungmin.watchcoach.core.FLOOR_METERS))

internal fun CardioRecord.summary(context: Context, withUnits: Boolean = false): String {
    val fields = metrics(context, withUnits).map { (label, value) -> "$label $value" }
    val measures = buildList {
        add("${kcal}kcal")
        averageBpm?.let { add("♥ $it") }
        stepText(context)?.let(::add)
    }
    return listOf(cardioTime(elapsedMs), fields.joinToString(" · "), measures.joinToString(" · ")).filter { it.isNotEmpty() }.joinToString("\n")
}

/** A phone completion is durable even when the watch is offline. The attempt UUID also identifies its trace. */
internal fun WorkoutSnapshot.withCardioResults(context: Context): WorkoutSnapshot {
    if (plannedSets.none { it.completed && it.cardioSettings != null && it.cardioRecord == null }) return this
    val weight = UserProfileStore(context).deviceProfile()?.profile?.weightKg
    return copy(plannedSets = plannedSets.map { set ->
        val settings = set.cardioSettings
        if (settings == null || !set.completed || set.cardioRecord != null) return@map set
        val elapsed = set.completedDurationMs ?: (set.durationSeconds ?: 0) * 1000L
        val id = runCatching { java.util.UUID.fromString(set.attemptId).toString() }.getOrElse {
            java.util.UUID.nameUUIDFromBytes("$sessionId:${set.setId}:${set.attemptId}".toByteArray()).toString()
        }
        val started = set.workingStartedAtMs.takeIf { it > 0 } ?: startedAtMs
        set.copy(cardioRecord = CardioRecord(id, started.coerceAtLeast(1), elapsed, settings, null,
            settings.calories(elapsed, weight, null, null), null))
    })
}
