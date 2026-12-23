package dev.kyungmin.watchcoach.core

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Numbers about past workouts, with every expected value worked out by hand. */
class NumberAuditTest {
    private val utc = ZoneId.of("UTC")
    private fun log(day: Long, vararg sets: LoggedSet, id: String = "bench", session: String = "s$day", at: Long = day * 86_400_000L + 1) =
        ExerciseLog(id, day, sets.toList(), session, at)

    @Test fun volumeWeekTotalsAndSameWeekdayComparison() {
        // 2027-01-01 is a Friday; its week starts 2026-12-28, the week before 2026-12-21.
        val friday = LocalDate.of(2027, 1, 1).toEpochDay()
        fun row(date: LocalDate, kg: Double) = WorkoutLog(date.toEpochDay(), "A", 10, 1, kg)
        val logs = listOf(row(LocalDate.of(2026, 12, 28), 1000.0), row(LocalDate.of(2026, 12, 31), 250.5),
            row(LocalDate.of(2027, 1, 1), 100.0), row(LocalDate.of(2027, 1, 1), 50.0),
            row(LocalDate.of(2026, 12, 25), 900.0), row(LocalDate.of(2026, 12, 27), 70.0))
        assertEquals(listOf(1000.0, 1000.0, 1000.0, 1250.5, 1400.5), StatsAnalytics.weekVolumes(logs, friday))
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 900.0, 900.0, 970.0), StatsAnalytics.weekVolumes(logs, friday, true))
    }

    @Test fun theSameSetsInAnotherOrderCompareAsEqual() {
        val monday = LocalDate.of(2026, 12, 21).toEpochDay()
        fun row(day: Long, kg: Double) = WorkoutLog(day, "A", 10, 1, kg)
        // 0.1 + 0.2 + 0.3 and 0.3 + 0.2 + 0.1 differ by one bit as doubles.
        val logs = listOf(row(monday - 7, 0.3), row(monday - 6, 0.2), row(monday - 5, 0.1),
            row(monday, 0.1), row(monday + 1, 0.2), row(monday + 2, 0.3))
        val delta = StatsAnalytics.weekVolumes(logs, monday + 2).last() - StatsAnalytics.weekVolumes(logs, monday + 2, true)[2]
        assertEquals(0.0, delta, 0.0)
    }

    @Test fun newRecordListIgnoresWarmupsAndAssistance() {
        val now = 30 * 86_400_000L
        // Working 60x10 then 60x10 again: the 45x20 warm-up (900) is not a record over 600.
        assertEquals(emptyList(), StatsAnalytics.records(listOf(log(1, LoggedSet(60.0, 10)),
            log(2, LoggedSet(45.0, 20, isWarmup = true), LoggedSet(60.0, 10))), now, utc))
        // 30 kg of help instead of 20 kg is an easier set, not a record.
        fun assisted(kg: Double) = LoggedSet(kg, 8, load = ProgressionLoad.ASSISTANCE)
        assertEquals(emptyList(), StatsAnalytics.records(listOf(log(1, assisted(20.0)), log(2, assisted(30.0))), now, utc))
    }

    @Test fun bodyweightRepRecordDoesNotDependOnHowNoLoadWasStored() {
        fun body(kg: Double?, reps: Int) = LoggedSet(kg, reps, load = ProgressionLoad.BODYWEIGHT)
        val hit = PersonalRecords.detect(ExerciseHistory(listOf(log(1, body(null, 8), id = "pull_up"))),
            log(2, body(0.0, 10), id = "pull_up")).single()
        assertEquals(RecordKind.SAME_WEIGHT_REPS, hit.kind)
        assertEquals(10.0, hit.value)
        assertEquals(8.0, hit.previous)
    }

    @Test fun anEarlierWorkoutStaysEarlierWhenItsLocalDateIsLaterAfterTravel() {
        // 80 kg, then 100 kg filed on local day 11 (Korea), then 90 kg later in time but filed on local day 10 (flown west).
        val history = ExerciseHistory(listOf(log(5, LoggedSet(80.0, 5), at = 1000),
            log(11, LoggedSet(100.0, 5), at = 2000)))
        assertEquals(emptyList(), PersonalRecords.detect(history, log(10, LoggedSet(90.0, 5), session = "now", at = 3000)))
    }

    @Test fun heaviestSetShowsTheMostRepsDoneAtThatWeight() {
        val history = ExerciseHistory(listOf(log(1, LoggedSet(100.0, 8)), log(2, LoggedSet(100.0, 3), LoggedSet(90.0, 12))))
        val (day, set) = history.heaviestSet("bench")!!
        assertEquals(8, set.reps)
        assertEquals(1L, day)
    }

    @Test fun estimatedOneRepMaxAndOverload() {
        assertTrue(abs(EstimatedOneRepMax.epley(60.0, 9)!! - 78.0) < 1e-9)   // 60 * (1 + 9/30)
        assertNull(EstimatedOneRepMax.epley(60.0, 11))
        // Brzycki: 37 - 65 * (37 - 10) / 60 = 7.75 -> 7 reps at 65 kg.
        assertEquals(7, EstimatedOneRepMax.repsAt(60.0, 10, 65.0))
    }

    @Test fun fatigueValuesOverTime() {
        // 6 completed chest sets, weight 1: 6/15 = 0.4 for the first day, half of that curve at 72 h, gone at 96 h.
        val logs = listOf(log(10, *Array(6) { LoggedSet(60.0, 8) }, at = 1_000_000L))
        fun at(hours: Int) = BodyLoad.fatigueByPartAt(logs, { mapOf("가슴" to 1.0) }, 1_000_000L + hours * 3_600_000L, utc)["가슴"]
        assertEquals(0.4, at(0)!!, 1e-9)
        assertEquals(0.4, at(24)!!, 1e-9)
        assertEquals(0.2, at(72)!!, 1e-9)
        assertNull(at(96))
        assertNull(at(-1))
    }
}
