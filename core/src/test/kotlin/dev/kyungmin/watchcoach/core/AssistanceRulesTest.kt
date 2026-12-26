package dev.kyungmin.watchcoach.core

import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Assisted exercises: the entered weight is machine help, so less help is better. */
class AssistanceRulesTest {
    private fun assistedSet(kg: Double?, reps: Int = 8) =
        LoggedSet(kg, reps, load = ProgressionLoad.ASSISTANCE)

    private fun log(day: Long, vararg sets: LoggedSet, id: String = "assisted_pull_up") =
        ExerciseLog(id, day, sets.toList(), sessionId = "s$day", startedAtMs = day * 86_400_000L)

    private fun snapshotSet(kg: Double?, reps: Int? = 8, id: String = "assisted_pull_up") =
        PlannedSetSnapshot(0, id, 0, 10, kg, true, performedReps = reps, equipment = "머신",
            exerciseName = "어시스티드 머신 풀업")

    private fun record(day: Long, kg: Double?) = ExerciseLog("assisted_pull_up", day,
        listOf(assistedSet(kg)))

    @Test fun lessAssistanceIsAPersonalRecordAndMoreIsNot() {
        val history = ExerciseHistory(listOf(record(1, 35.0)))
        val better = PersonalRecords.detect(history, record(2, 30.0)).single()
        assertEquals(RecordKind.HEAVIEST_WEIGHT, better.kind)
        assertEquals(30.0, better.value)
        assertEquals(35.0, better.previous)
        assertEquals(emptyList(), PersonalRecords.detect(ExerciseHistory(listOf(record(1, 30.0))), record(2, 35.0)))
    }

    @Test fun zeroAssistanceBeatsAnyHelp() {
        val hit = PersonalRecords.detect(ExerciseHistory(listOf(record(1, 10.0))), record(2, 0.0)).single()
        assertEquals(RecordKind.HEAVIEST_WEIGHT, hit.kind)
        assertEquals(0.0, hit.value)
        assertEquals(10.0, hit.previous)
    }

    @Test fun assistanceAddsNothingToVolume() {
        val only = WorkoutVolume.of(listOf(snapshotSet(30.0, 10)))
        assertNull(only.totalKg)
        assertEquals(0.0, only.knownKg)
        val mixed = WorkoutVolume.of(listOf(snapshotSet(30.0, 10),
            PlannedSetSnapshot(0, "bench", 0, 10, 20.0, true, performedReps = 10, equipment = "바벨")))
        assertEquals(200.0, mixed.totalKg)
        assertEquals(200.0, mixed.knownKg)
        val logOnly = helpLog("assisted_pull_up", assistedSet(30.0, 10))
        assertNull(logOnly.volume.totalKg)
        assertEquals(0.0, logOnly.volume.knownKg)
        val assistedSetType = WorkoutVolume.of(listOf(
            PlannedSetSnapshot(0, "pull_up", 0, 10, 25.0, true, setType = "ASSISTED", performedReps = 10, equipment = "머신"),
            PlannedSetSnapshot(1, "bench", 0, 10, 20.0, true, performedReps = 10, equipment = "바벨"),
        ))
        assertEquals(200.0, assistedSetType.totalKg)
        assertEquals(200.0, assistedSetType.knownKg)
    }

    @Test fun olderHistoryUsesTheSavedSetTypeWhenAvailable() {
        val encoded = "bench\t1\t40:8:8:false:true:true:one%3ANORMAL%3Awide,40:6:8:false:true:true:two%3AASSISTED%3Awide"
        val log = ExerciseHistoryCodec.decode(encoded).single()
        assertEquals(320.0, log.volume.totalKg)
        assertEquals(14, log.totalReps)
    }

    private fun helpLog(id: String, vararg sets: LoggedSet) = ExerciseLog(id, 1, sets.toList())

    @Test fun leastAssistanceIsTheBestSetInHistory() {
        val history = ExerciseHistory(listOf(log(1, assistedSet(35.0, 8)), log(2, assistedSet(30.0, 6))))
        val (day, set) = history.heaviestSet("assisted_pull_up")!!
        assertEquals(2L, day)
        assertEquals(30.0, set.weightKg)
        assertEquals(30.0, history.last("assisted_pull_up")?.topWeightKg)
    }

    @Test fun statsRecordsShowOnlyLessAssistanceAsProgress() {
        val zone = ZoneId.of("UTC")
        val now = LocalDate.ofEpochDay(3).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val pr = StatsAnalytics.records(listOf(record(1, 35.0), record(2, 30.0)), now, zone).single()
        assertEquals(2, pr.epochDay)
        assertEquals(30.0, pr.best.weightKg)
        assertEquals(emptyList(), StatsAnalytics.records(listOf(record(1, 30.0), record(2, 35.0)), now, zone))
        val reps = StatsAnalytics.records(listOf(record(1, 30.0), ExerciseLog("assisted_pull_up", 2,
            listOf(assistedSet(30.0, 10)))), now, zone).single()
        assertEquals(30.0, reps.best.weightKg)
        assertEquals(10, reps.best.reps)
    }

    @Test fun assistedNextWeightOnlyGoesDownInHelp() {
        val machine = ProgressionDefaults.increment("머신")
        assertEquals(15.0, ProgressionDefaults.nextWeight(20.0, machine, true))
        assertEquals(0.0, ProgressionDefaults.nextWeight(2.0, machine, true))
        assertEquals(0.0, ProgressionDefaults.nextWeight(0.0, machine, true))
        assertNotNull(ProgressionDefaults.nextWeight(5.0, machine, true))
        assertEquals(0.0, ProgressionDefaults.nextWeight(5.0, machine, true))
        assertEquals(5.0, ProgressionDefaults.nextWeight(10.0, machine, true))
    }

    @Test fun aSetWithoutAnEnteredAssistanceIsNeverTheBest() {
        val unknown = record(1, null)
        assertEquals(emptyList(), PersonalRecords.detect(ExerciseHistory(listOf(record(1, 30.0))), record(2, null)))
        assertNull(ExerciseHistory(listOf(unknown)).heaviestSet("assisted_pull_up"))
        assertEquals(30.0, ExerciseLog("assisted_pull_up", 1, listOf(assistedSet(null), assistedSet(30.0))).topWeightKg)
    }
}
