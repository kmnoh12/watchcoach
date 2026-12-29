package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.Log
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.calories
import dev.kyungmin.watchcoach.core.cardioDisplayMeasure
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId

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
        val weight = UserProfileStore(context).workoutProfile()?.weightKg
        FinishedWorkoutStore(context).importCardio(CardioRecord(fields[0], fields[1].toLong(), elapsed, settings, null,
            settings.calories(elapsed, weight, null, null), null), true)
        check(old.edit().clear().commit())
    }

    fun receive(record: CardioRecord): Boolean = synchronized(lock) {
        migrate()
        if (history.getString(record.id, null) == "") return@synchronized false
        FinishedWorkoutStore(context).importCardio(record, false)
    }

    fun load(): List<CardioRecord> = loadWithDays().map { it.second }

    fun loadWithDays(): List<Pair<java.time.LocalDate, CardioRecord>> {
        migrate()
        return FinishedWorkoutStore(context).allEvidence().flatMap { evidence ->
            val records = evidence.snapshot.plannedSets.mapNotNull { it.cardioRecord }
            if (records.isEmpty()) return@flatMap emptyList()
            val day = evidence.displayStart().toLocalDate()
            records.map { day to it }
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

internal fun Context.cardioUsesMiles() = WorkoutUnitStore(this).defaultUnitIsPounds()

internal fun Context.cardioSpeedUnit(miles: Boolean) = if (miles) getString(R.string.cardio_mph_unit) else "km/h"

private fun Context.cardioDistanceUnit(miles: Boolean) = if (miles) getString(R.string.cardio_mile_unit) else "km"

internal fun Context.cardioSpeedText(speed: String, miles: Boolean) =
    getString(if (miles) R.string.cardio_mph_value else R.string.cardio_speed_value, speed)

internal fun CardioSettings.primaryText(context: Context, miles: Boolean, pace: Int = paceValue): String =
    LocaleFormat.localizeDecimalString(primaryIn(miles, pace), LocaleFormat.activeLocale(context))

internal fun CardioSettings.secondaryText(context: Context): String? =
    secondary?.let { LocaleFormat.localizeDecimalString(it, LocaleFormat.activeLocale(context)) }

internal fun CardioSettings.metrics(context: Context, withUnits: Boolean = true): List<Pair<String, String>> = buildList {
    if (!adjustable) return@buildList
    val miles = treadmill && context.cardioUsesMiles()
    val number = primaryText(context, miles)
    val speed = if (treadmill && withUnits) context.cardioSpeedText(number, miles) else number
    add(context.getString(primaryLabel()) to speed)
    if (treadmill) {
        val grade = secondaryText(context).orEmpty()
        add(context.getString(R.string.cardio_grade) to if (withUnits) context.getString(R.string.cardio_grade_value, grade) else grade)
    }
    if (machine == CardioMachine.BIKE && watts > 0) add(context.getString(R.string.cardio_watts) to if (withUnits) "$watts W" else watts.toString())
}

private fun CardioRecord.metrics(context: Context): List<Pair<String, String>> {
    val inputs = settings.metrics(context)
    val locale = context.resources.configuration.locales[0]
    val decimal = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }
    if (settings.treadmill) {
        val miles = context.cardioUsesMiles()
        val distance = decimal.format(requireNotNull(distanceKm).cardioDisplayMeasure(miles))
        val speed = decimal.cardioAverageSpeed(averagePace / 10, miles)
        return listOf(
            context.getString(R.string.cardio_avg_speed) to context.cardioSpeedText(speed, miles),
            context.getString(R.string.cardio_distance) to "$distance ${context.cardioDistanceUnit(miles)}",
        ) + inputs.drop(1)
    }
    if (settings.machine == CardioMachine.STAIRS && pace != null) {
        return listOf(context.getString(R.string.cardio_avg_level) to decimal.format(averagePace))
    }
    return inputs
}

private fun NumberFormat.cardioAverageSpeed(kmh: Double, miles: Boolean): String {
    minimumFractionDigits = 1
    if (miles) maximumFractionDigits = 1
    return format(kmh.cardioDisplayMeasure(miles))
}

/** Steps, and on real stairs the floors gone up and down. */
private fun CardioRecord.stepText(context: Context): String? = listOfNotNull(
    steps?.takeIf { it > 0 }?.let {
        val label = if (settings.machine == CardioMachine.STAIRS) R.string.cardio_flights else R.string.cardio_steps
        context.getString(label, NumberFormat.getIntegerInstance().format(it))
    },
    climbedM?.takeIf { it > 0 || descendedM!! > 0 }?.let { context.getString(R.string.cardio_floors, floors(it), floors(descendedM!!)) },
).joinToString(" · ").ifEmpty { null }

private fun floors(meters: Int) = NumberFormat.getIntegerInstance().format(Math.round(meters / dev.kyungmin.watchcoach.core.FLOOR_METERS))

internal fun cardioMinutes(elapsedMs: Long) = Math.round(elapsedMs / 60_000.0)
    .coerceAtLeast(if (elapsedMs > 0) 1 else 0)

internal fun Context.cardioDuration(minutes: Long) = getString(R.string.stats_count_minutes, minutes.toString())

internal data class CardioStat(val value: String, val unit: String, val label: String, val primary: Boolean = false)

internal fun List<CardioRecord>.cardioStats(context: Context): List<CardioStat> {
    val locale = context.resources.configuration.locales[0]
    val decimal = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }
    fun stat(value: String, unit: String, label: Int) = CardioStat(value, unit, context.getString(label),
        label == R.string.cardio_distance || label == R.string.cardio_stair_count || label == R.string.cardio_floors_up)
    fun count(value: Long, unit: Int, label: Int) = stat(NumberFormat.getIntegerInstance(locale).format(value), context.getString(unit), label)
    val elapsed = sumOf { it.elapsedMs }
    val machine = first().settings.machine
    val rows = this
    val same = rows.all { it.settings.machine == machine }
    return buildList {
        when {
            rows.all { it.settings.treadmill } && elapsed > 0 -> {
                val miles = context.cardioUsesMiles()
                val distance = rows.sumOf { it.distanceKm!! }
                add(stat(decimal.format(distance.cardioDisplayMeasure(miles)), context.cardioDistanceUnit(miles), R.string.cardio_distance))
                add(stat(decimal.cardioAverageSpeed(distance * 3_600_000 / elapsed, miles), context.cardioSpeedUnit(miles), R.string.cardio_avg_speed))
            }
            same && machine == CardioMachine.STAIRS -> {
                if (rows.all { it.steps != null }) rows.sumOf { it.steps!!.toLong() }.takeIf { it > 0 }?.let {
                    add(count(it, R.string.cardio_stair_unit, R.string.cardio_stair_count))
                }
                if (elapsed > 0) {
                    val level = rows.sumOf { it.averagePace * it.elapsedMs } / elapsed
                    add(stat(decimal.format(level), "", R.string.cardio_avg_level))
                }
            }
            same && machine == CardioMachine.STAIRWELL && rows.all { it.climbedM != null } -> {
                val up = rows.sumOf { Math.round(it.climbedM!! / dev.kyungmin.watchcoach.core.FLOOR_METERS) }
                val down = rows.sumOf { Math.round(it.descendedM!! / dev.kyungmin.watchcoach.core.FLOOR_METERS) }
                if (up > 0) add(count(up, R.string.cardio_floor_unit, R.string.cardio_floors_up))
                if (down > 0) add(count(down, R.string.cardio_floor_unit, R.string.cardio_floors_down))
            }
            same && machine == CardioMachine.BIKE -> {
                val settings = rows.first().settings
                if (rows.all { it.settings.level == settings.level }) add(stat(settings.primary, "", R.string.cardio_intensity))
                if (settings.watts > 0 && rows.all { it.settings.watts == settings.watts }) add(stat(settings.watts.toString(), "W", R.string.cardio_watts))
            }
        }
    }
}

internal fun CardioRecord.details(context: Context): String = buildList {
    if (elapsedMs > 0) add(context.cardioDuration(cardioMinutes(elapsedMs)))
    if (settings.treadmill) {
        if (elapsedMs > 0) {
            val distance = listOf(this@details).cardioStats(context).first()
            add("${distance.value} ${distance.unit}")
        }
        if (settings.gradeHalves > 0) add("${context.getString(R.string.cardio_grade)} ${context.getString(R.string.cardio_grade_value, settings.secondaryText(context))}")
    } else metrics(context).forEach { (name, value) -> add("$name $value") }
    stepText(context)?.let(::add)
}.joinToString(" · ")

internal fun CardioRecord.summary(context: Context): String {
    val fields = metrics(context).map { (label, value) -> "$label $value" }
    val measures = buildList {
        if (kcal > 0) add("${kcal}kcal")
        averageBpm?.let { add("${context.getString(R.string.result_avg_hr)} $it bpm") }
        stepText(context)?.let(::add)
    }
    return listOf(cardioTime(elapsedMs), fields.joinToString(" · "), measures.joinToString(" · ")).filter { it.isNotEmpty() }.joinToString("\n")
}

/** A phone completion is durable even when the watch is offline. The attempt UUID also identifies its trace. */
internal fun WorkoutSnapshot.withCardioResults(context: Context): WorkoutSnapshot {
    if (plannedSets.none { it.completed && it.cardioSettings != null && it.cardioRecord == null }) return this
    val weight = UserProfileStore(context).workoutProfile()?.weightKg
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
