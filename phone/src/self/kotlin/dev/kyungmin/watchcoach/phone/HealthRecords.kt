package dev.kyungmin.watchcoach.phone

import android.health.connect.datatypes.ActiveCaloriesBurnedRecord
import android.health.connect.datatypes.ExerciseSessionRecord
import android.health.connect.datatypes.ExerciseSessionType.*
import android.health.connect.datatypes.HeartRateRecord
import android.health.connect.datatypes.Metadata
import android.health.connect.datatypes.Record
import android.health.connect.datatypes.units.Energy
import androidx.annotation.RequiresApi
import dev.kyungmin.watchcoach.core.CardioMachine
import java.time.Instant

private data class Interval(val start: Long, val end: Long, val type: Int, val kcal: Int?)

@RequiresApi(34)
internal fun healthRecords(
    evidence: FinishedWorkoutStore.Evidence,
    points: List<WorkoutHeartPoint>,
    totalKcal: Int?,
    revision: Long,
): List<Record> {
    val snapshot = evidence.snapshot
    val start = snapshot.startedAtMs
    val end = evidence.finishedAtMs
    if (start <= 0 || end <= start) return emptyList()
    val sets = snapshot.plannedSets.filter { it.completed }
    val cardio = sets.mapNotNull { it.cardioRecord }.sortedBy { it.startedMs }
    val strength = sets.filter { it.cardioSettings == null }
    val intervals = mutableListOf<Interval>()
    var cursor = start
    fun strengthUntil(limit: Long) {
        if (strength.any { it.workingStartedAtMs in cursor until limit } ||
            (cardio.isEmpty() && strength.isNotEmpty())) {
            intervals.add(Interval(cursor, limit, EXERCISE_SESSION_TYPE_STRENGTH_TRAINING, null))
        }
    }
    for (row in cardio) {
        val from = maxOf(cursor, row.startedMs)
        val to = minOf(end, row.startedMs + row.elapsedMs)
        if (from >= to) continue
        if (cursor < from) strengthUntil(from)
        val type = when (row.settings.machine) {
            CardioMachine.TREADMILL, CardioMachine.INCLINE -> {
                val tenths = row.pace?.average(row.elapsedMs, row.settings) ?: row.settings.speedTenths.toDouble()
                // Halfway through the walk-to-run range the calorie estimate uses.
                if (tenths < 72) EXERCISE_SESSION_TYPE_WALKING else EXERCISE_SESSION_TYPE_RUNNING_TREADMILL
            }
            CardioMachine.STAIRS -> EXERCISE_SESSION_TYPE_STAIR_CLIMBING_MACHINE
            CardioMachine.STAIRWELL -> EXERCISE_SESSION_TYPE_STAIR_CLIMBING
            CardioMachine.BIKE -> EXERCISE_SESSION_TYPE_BIKING_STATIONARY
        }
        intervals.add(Interval(from, to, type, row.kcal))
        cursor = to
    }
    if (cursor < end) strengthUntil(end)

    fun metadata(key: String) = Metadata.Builder().setClientRecordId(key)
        .setClientRecordVersion(revision).setRecordingMethod(Metadata.RECORDING_METHOD_ACTIVELY_RECORDED).build()
    return buildList {
        for ((index, interval) in intervals.withIndex()) {
            val id = if (index == 0) snapshot.sessionId else "${snapshot.sessionId}:$index"
            val from = Instant.ofEpochMilli(interval.start)
            val to = Instant.ofEpochMilli(interval.end)
            add(ExerciseSessionRecord.Builder(metadata(id), from, to, interval.type).build())
            val samples = points.filter { point ->
                point.receivedAtMs >= interval.start &&
                    (point.receivedAtMs < interval.end || index == intervals.lastIndex && point.receivedAtMs == interval.end)
            }.map { HeartRateRecord.HeartRateSample(it.bpm.toLong(), Instant.ofEpochMilli(it.receivedAtMs)) }
            if (samples.isNotEmpty()) add(HeartRateRecord.Builder(metadata("$id:heart"), from, to, samples).build())
            if (interval.kcal != null && interval.kcal > 0) {
                add(ActiveCaloriesBurnedRecord.Builder(metadata("$id:kcal"), from, to,
                    Energy.fromCalories(interval.kcal * 1000.0)).build())
            }
        }
        // The app estimates strength energy for the entire session, not separately for each strength block.
        val strengthKcal = totalKcal?.minus(cardio.sumOf { it.kcal })
        if (strengthKcal != null && strengthKcal > 0 && strength.isNotEmpty()) {
            val first = intervals.firstOrNull { it.kcal == null }
            val last = intervals.lastOrNull { it.kcal == null }
            if (first != null && last != null) {
                add(ActiveCaloriesBurnedRecord.Builder(metadata("${snapshot.sessionId}:strength-kcal"),
                    Instant.ofEpochMilli(first.start), Instant.ofEpochMilli(last.end),
                    Energy.fromCalories(strengthKcal * 1000.0)).build())
            }
        }
    }
}
