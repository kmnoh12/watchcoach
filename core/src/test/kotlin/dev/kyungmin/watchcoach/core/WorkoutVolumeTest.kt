package dev.kyungmin.watchcoach.core

import kotlin.test.*

class WorkoutVolumeTest {
    private fun set(kg: Double?, reps: Int?, equipment: String = "바벨", id: String = "bench") =
        PlannedSetSnapshot(0, id, 0, 10, kg, true, performedReps = reps, equipment = equipment)
    private fun kg(vararg sets: PlannedSetSnapshot) = WorkoutVolume.of(sets.toList()).totalKg

    @Test fun decimalsAreKept() = assertEquals(637.5, kg(set(62.5, 10), set(2.5, 5)))

    @Test fun aMissingWeightOrCountMakesTheTotalUnknownButKeepsTheKnownPart() {
        for (missing in listOf(set(null, 10), set(60.0, null))) {
            val total = WorkoutVolume.of(listOf(set(50.0, 10), missing))
            assertNull(total.totalKg); assertEquals(500.0, total.knownKg)
        }
    }

    @Test fun aBodyweightSetHasNoLoadToMissSoTheWeightedTotalStands() {
        assertEquals(500.0, kg(set(50.0, 10), set(null, 12, "맨몸", "pull_up")))
        assertEquals(500.0, kg(set(50.0, 10), set(null, null, "맨몸", "pull_up")))
        assertEquals(500.0, kg(set(50.0, 10), set(null, 8, "기타", "weighted_pull_up")))
        assertEquals(550.0, kg(set(50.0, 10), set(5.0, 10, "기타", "weighted_pull_up")))
        assertNull(kg(set(50.0, 10), set(5.0, null, "맨몸", "pull_up")))
    }

    @Test fun aWorkoutWithNoLoadHasNoVolumeRatherThanZero() {
        assertNull(kg(set(null, 12, "맨몸", "pull_up"))); assertNull(kg())
        assertEquals(0.0, kg(set(50.0, 0)))
    }

    @Test fun timedSetsNeverCountAsRepetitionVolume() {
        val hold = set(40.0, 0, id = "plate_pinch").copy(exerciseKind = ExerciseKind.HOLD, durationSeconds = 45)
        assertEquals(500.0, kg(set(50.0, 10), hold)); assertNull(kg(hold))
    }

    @Test fun poundsRoundInsteadOfFallingOneShort() {
        val stored = 45.0 / POUNDS_PER_KG
        assertEquals(450, WorkoutVolume.display(stored * 10, POUNDS_PER_KG))
        assertEquals(200, WorkoutVolume.display(200.0, 1.0))
    }

    @Test fun exerciseHistoryUsesTheSameRule() {
        val log = ExerciseLog("bench", 1, listOf(LoggedSet(62.5, 10), LoggedSet(null, 10)))
        assertEquals(625.0, log.volumeKg); assertNull(log.volume.totalKg)
        assertEquals(625.0, log.copy(sets = listOf(LoggedSet(62.5, 10), LoggedSet(null, 10, load = ProgressionLoad.BODYWEIGHT))).volume.totalKg)
    }

    @Test fun logRowsKeepDecimalsAndUnknownTotalsAndStillReadOldRows() {
        val rows = listOf(WorkoutLog(1, "a", 2, 3, 637.5, "s1"), WorkoutLog(1, "b", 2, 3, 500.0, "s2", volumeKnown = false), WorkoutLog(1, "c", 2, 3, 30.0))
        assertEquals(rows, WorkoutLogCodec.decode(WorkoutLogCodec.encode(rows)))
        assertEquals(listOf(WorkoutLog(1, "a", 2, 3, 637.0, "s1"), WorkoutLog(2, "b", 2, 3, 40.0)),
            WorkoutLogCodec.decode("1\ta\t2\t3\t637\ts1\n2\tb\t2\t3\t40"))
    }
}
