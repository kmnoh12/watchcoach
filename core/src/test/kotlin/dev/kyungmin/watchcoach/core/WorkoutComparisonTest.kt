package dev.kyungmin.watchcoach.core

import kotlin.test.*

class WorkoutComparisonTest {
    private fun set(reps: Int?, kg: Double? = 40.0, type: String = "NORMAL", equipment: String = "barbell") =
        PlannedSetSnapshot(0, "press", 0, 8, kg, true, type, performedReps = reps, equipment = equipment, family = "flat", gripType = "overhand")
    private fun record(id: String, time: Long, sets: List<PlannedSetSnapshot>, routine: String = "r") =
        WorkoutSnapshot(sessionId = id, routineId = routine, exerciseIndex = 0, setIndex = 0,
            plannedSets = sets.mapIndexed { i, s -> s.copy(setIndex = i) }, performedReps = emptyMap(),
            phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = time, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())

    @Test fun midnightAndDaylightSavingDoNotSplitAWorkout() {
        val zone = java.time.ZoneId.of("America/New_York")
        for (start in listOf("2026-12-31T23:50", "2026-03-08T01:50", "2026-11-01T01:50")) {
            val local = java.time.LocalDateTime.parse(start).atZone(zone)
            val time = local.toInstant().toEpochMilli()
            val current = record("current", time, listOf(set(9)))
            val previous = record("previous", time - 86_400_000, listOf(set(8)))
            val next = record("next", time + 1_200_000, listOf(set(10)))
            assertEquals(1_200_000L, WorkoutElapsed.activeMsAt(current, next.startedAtMs))
            assertEquals(previous, WorkoutComparison.previous(current, listOf(next, previous, current)))
            val log = WorkoutLog(local.toLocalDate().toEpochDay(), "r", 20, 1, 100.0)
            assertEquals(100.0, StatsAnalytics.weekVolumes(listOf(log), log.epochDay).last())
        }
    }

    @Test fun sameDayAndRoutineRenamesStillUseThePreviousSessionIdentity() {
        val old = record("a", 1_000, listOf(set(8))).copy(routineName = "이전 이름")
        val latest = record("b", 2_000, listOf(set(9))).copy(routineName = "바꾼 이름")
        val other = record("c", 1_900, listOf(set(20)), "other")
        assertEquals(old, WorkoutComparison.previous(latest, listOf(latest, old, other)))
        assertNull(WorkoutComparison.previous(old, listOf(old, latest, other)))
    }

    @Test fun timestampTiesDoNotInventAnOrderFromSessionNames() {
        val a = record("a", 1_000, listOf(set(8))); val b = record("b", 1_000, listOf(set(9)))
        val c = record("c", 2_000, listOf(set(10)))
        assertNull(WorkoutComparison.previous(b, listOf(a, b)))
        assertNull(WorkoutComparison.previous(c, listOf(a, b, c)))
    }

    @Test fun warmupsAndIncompleteSetsNeverInflateProgress() {
        val before = record("a", 1, listOf(set(8), set(8), set(8), set(50, 5.0, "WARMUP")))
        val after = record("b", 2, listOf(set(8), set(8), set(9), set(1, 5.0, "WARMUP"), set(90).copy(completed = false)))
        val row = WorkoutComparison.compare(after, before).single()
        assertEquals(24L, row.previous!!.reps); assertEquals(25L, row.current.reps)
        assertEquals(40.0, row.volumeChange); assertEquals(1000.0, row.current.volumeKgReps)
        assertEquals(4.1666666667, row.volumeChangePercent!!, 0.000001)
        assertEquals(1L, row.sameWeight.single().currentReps - row.sameWeight.single().previousReps)
        assertTrue(row.sameWeight.single().comparableSetCount)
    }

    @Test fun extraSetsAreNotReportedAsLikeForLikeRepProgress() {
        val row = WorkoutComparison.compare(record("b", 2, listOf(set(8), set(8), set(8))), record("a", 1, listOf(set(8), set(8)))).single()
        assertTrue(row.setCountChanged); assertFalse(row.sameWeight.single().comparableSetCount)
        assertTrue(row.sameReps.isEmpty()); assertEquals(320.0, row.volumeChange)
    }

    @Test fun equalRepsExposeWeightChangesWithoutComparingDifferentConditions() {
        val before = record("a", 1, listOf(set(8, 40.0), set(8, 42.5)))
        val after = record("b", 2, listOf(set(8, 45.0), set(8, 42.5)))
        val row = WorkoutComparison.compare(after, before).single()
        assertEquals(listOf(40.0, 42.5), row.sameReps.single().previousWeightsKg)
        assertEquals(listOf(42.5, 45.0), row.sameReps.single().currentWeightsKg)
        for (changed in listOf(set(8).copy(gripType = "neutral"), set(8).copy(exerciseId = "incline_press"))) {
            val different = WorkoutComparison.compare(record("c", 3, listOf(changed)), before).single()
            assertNull(different.previous); assertNull(different.volumeChange)
            assertTrue(different.sameReps.isEmpty()); assertTrue(different.sameWeight.isEmpty())
        }
    }

    @Test fun unknownCountsWeightsAndZeroBaselineRemainDistinct() {
        val missing = WorkoutComparison.compare(record("b", 2, listOf(set(null), set(8, null))), record("a", 1, listOf(set(8)))).single()
        assertNull(missing.current.reps); assertNull(missing.current.volumeKgReps); assertNull(missing.volumeChange)
        assertTrue(missing.sameWeight.isEmpty())
        val zero = WorkoutComparison.compare(record("b", 2, listOf(set(1))), record("a", 1, listOf(set(0)))).single()
        assertEquals(40.0, zero.volumeChange); assertNull(zero.volumeChangePercent)
        assertEquals(0L, zero.previous!!.reps)
    }

    @Test fun oldMissingMetadataIsMarkedUnknownRatherThanAssumedCorrect() {
        val blank = set(8).copy(equipment = "", gripType = "", family = "")
        val row = WorkoutComparison.compare(record("b", 2, listOf(blank)), record("a", 1, listOf(blank))).single()
        assertEquals(listOf("equipment", "grip", "family"), row.condition.missingFields)
    }

    private fun base(current: WorkoutSnapshot, records: List<WorkoutSnapshot>, id: String = "press") =
        WorkoutComparison.baseline(current, records, id, "overhand")

    @Test fun routineWorkoutPrefersItsOwnRecordAndOnlyThenBorrowsAnotherRoutines() {
        val older = record("older", 1, listOf(set(7)))
        val otherRoutine = record("other", 2, listOf(set(8), set(10).copy(exerciseId = "curl")), "other")
        val current = record("current", 4, listOf(set(9), set(12).copy(exerciseId = "curl"), set(6).copy(exerciseId = "new")))
        val records = listOf(current, older, otherRoutine)
        assertEquals(ComparisonBaseline(older, false), base(current, records))
        assertEquals(ComparisonBaseline(otherRoutine, true), base(current, records, "curl"))
        assertNull(base(current, records, "new"))
        val rows = WorkoutComparison.compare(current, records).associateBy { it.condition.exerciseId }
        assertEquals(7L, rows.getValue("press").previous!!.reps)
        assertEquals(10L, rows.getValue("curl").previous!!.reps)
        assertNull(rows.getValue("new").previous)
    }

    @Test fun freeWorkoutUsesTheLatestRecordAnywhereWithoutARoutineLabel() {
        val older = record("older", 1, listOf(set(7)), "free")
        val routine = record("routine", 2, listOf(set(8)))
        val current = record("current", 3, listOf(set(9)), "free")
        assertEquals(ComparisonBaseline(routine, false), base(current, listOf(older, routine)))
    }

    @Test fun workoutStartedFromARecordComparesWithThatRecordAndKeepsItsRoutine() {
        val source = record("source", 1, listOf(set(7)))
        val later = record("later", 2, listOf(set(8), set(11).copy(exerciseId = "curl")))
        val elsewhere = record("elsewhere", 3, listOf(set(20), set(15).copy(exerciseId = "row")), "other")
        val current = record("current", 4, listOf(set(9)), "record:source")
        val records = listOf(source, later, elsewhere, current)
        assertEquals(ComparisonBaseline(source, false), base(current, records))
        // Exercises added on the day fall back to the source's routine, then to any routine.
        assertEquals(ComparisonBaseline(later, false), base(current, records, "curl"))
        assertEquals(ComparisonBaseline(elsewhere, true), base(current, records, "row"))
        assertEquals(source, WorkoutComparison.previous(current, records))
        // The next routine workout treats the record-start one as the same routine.
        val next = record("next", 5, listOf(set(10)))
        assertEquals(ComparisonBaseline(current, false), base(next, records))
        // A deleted source leaves no routine to prefer or to label.
        assertEquals(ComparisonBaseline(elsewhere, false), base(current, listOf(later, elsewhere)))
    }

    @Test fun storedEquipmentAndFamilyNeverHideAnEarlierRecordOfTheSameExercise() {
        val before = record("a", 1, listOf(set(8).copy(equipment = "", family = "")))
        val after = record("b", 2, listOf(set(9, equipment = "machine").copy(family = "renamed")))
        assertEquals(8L, WorkoutComparison.compare(after, listOf(before)).single().previous!!.reps)
    }

    @Test fun baselineTiesRemainAmbiguousAndUnrelatedTiesDoNotBlockComparison() {
        val older = record("older", 1, listOf(set(8)))
        val current = record("current", 3, listOf(set(9)))
        val tied = record("tied", 3, listOf(set(7)))
        val earlierTie = record("earlier-tie", 1, listOf(set(6)))
        assertNull(base(current, listOf(older, tied)))
        assertNull(base(current, listOf(older, earlierTie)))
        assertEquals(older, base(current,
            listOf(older, tied.copy(plannedSets = listOf(set(7).copy(gripType = "neutral")))))?.snapshot)
    }

    @Test fun warmupIncompleteOtherGripAndFutureRecordsCannotBeTheBaseline() {
        val older = record("older", 1, listOf(set(8)))
        val current = record("current", 5, listOf(set(9)))
        val records = listOf(older, record("warmup", 2, listOf(set(50, type = "WARMUP"))),
            record("unfinished", 3, listOf(set(30).copy(completed = false))),
            record("grip", 4, listOf(set(40).copy(gripType = "neutral"))), record("future", 6, listOf(set(100))))
        assertEquals(older, base(current, records)?.snapshot)
    }
}
