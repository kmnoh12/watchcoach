package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals

class CardioTest {
    @Test fun typedValuesStayWithinWhatTheMachineCanDo() {
        val treadmill = CardioSettings(CardioMachine.TREADMILL)
        assertEquals(55, treadmill.typed(false, "5.5").speedTenths)
        assertEquals(55, treadmill.typed(false, "5,5").speedTenths)
        assertEquals(200, treadmill.typed(false, "99").speedTenths)
        assertEquals(3, treadmill.typed(false, "0").speedTenths)
        assertEquals(treadmill, treadmill.typed(false, ""))
        assertEquals(treadmill, treadmill.typed(false, "."))
        assertEquals(3, treadmill.typed(true, "1.5").gradeHalves)
        assertEquals(28, CardioSettings(CardioMachine.INCLINE).typed(true, "14").gradeHalves)
        assertEquals(20, CardioSettings(CardioMachine.STAIRS).typed(false, "45").level)
        assertEquals(120, CardioSettings(CardioMachine.BIKE).typed(true, "120").watts)
    }

    @kotlin.test.Test fun measurementIsBoundToOneAttempt() {
        val id = java.util.UUID.randomUUID().toString()
        val row = CardioRecord(id, 1000, 90000, CardioSettings(CardioMachine.STAIRS), 90, 12, 120)
        val packet = CardioMeasurement("session", "set", id, row)
        kotlin.test.assertEquals(packet, CardioMeasurement.decode(packet.encode()))
        kotlin.test.assertFails { packet.copy(attemptId = "other") }
    }

    private fun CardioSettings.estimate(bpm: Int? = null, steps: Int? = null) =
        calories(600_000, null, steps, bpm)

    @Test fun treadmillEndpointsAndInterpolation() {
        val flat = CardioSettings(CardioMachine.TREADMILL)
        assertEquals(50, flat.copy(speedTenths = 64).estimate())
        assertEquals(75, flat.copy(speedTenths = 72).estimate())
        assertEquals(106, flat.copy(speedTenths = 80).estimate())
        assertEquals(99, CardioSettings(CardioMachine.INCLINE).estimate())
        assertEquals(0, flat.calories(0, 80.0, null, null))
    }

    @Test fun stairCadenceAndFallback() {
        val stairs = CardioSettings(CardioMachine.STAIRS)
        assertEquals(160, stairs.estimate())
        assertEquals(160, stairs.estimate(steps = 620))
        assertEquals(250, stairs.estimate(steps = 1000))
    }

    @Test fun cyclingAndBoundedHeartCorrection() {
        val bike = CardioSettings(CardioMachine.BIKE, watts = 100)
        assertEquals(79, bike.estimate())
        assertEquals(82, bike.calories(600_000, 80.0, null, null))
        assertEquals(71, bike.estimate(60))
        assertEquals(86, bike.estimate(200))
        assertEquals(79, bike.estimate(0))
        for ((level, kcal) in listOf(1 to 43, 7 to 43, 8 to 74, 14 to 74, 15 to 104, 20 to 104)) {
            assertEquals(kcal, bike.copy(level = level, watts = 0).estimate())
        }
    }

    @Test fun editingAndRoundTrip() {
        val incline = CardioSettings(CardioMachine.INCLINE)
        assertEquals("16", incline.adjust(true, 1).secondary)
        assertEquals("0.3", incline.adjust(false, -100).primary)
        assertEquals("50", incline.adjust(true, 100).secondary)
        assertEquals("0.5", CardioSettings(CardioMachine.TREADMILL).adjust(true, 1).secondary)
        assertEquals(incline, CardioSettings.decode(incline.encode()))
        val row = CardioRecord(java.util.UUID.randomUUID().toString(), 100, 60000, incline, null, 10, null)
        assertEquals(row, CardioRecord.decode(row.encode()))
    }

    @Test fun completingCardioBeforeSetClockStartsDoesNotRecordEpochSeconds() {
        val now = 1_798_450_000_000L
        val attempt = java.util.UUID.randomUUID().toString()
        val settings = CardioSettings(CardioMachine.TREADMILL)
        val set = PlannedSetSnapshot(
            exerciseIndex = 0, exerciseId = settings.machine.exerciseId, setIndex = 0,
            targetReps = 0, weightKg = null, completed = false,
            exerciseKind = settings.machine.kind, cardioSettings = settings,
            setId = "cardio", attemptId = attempt, identityRequired = true,
            workingStartedAtMs = 0L,
        )
        val snapshot = WorkoutSnapshot(
            sessionId = "cardio-unstarted", routineId = "free", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(set), performedReps = emptyMap(), phase = WorkoutPhase.RESTING,
            restEndAtMs = now + 10_000L, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = now - 5_000L, pausedSinceMs = 0, totalPausedMs = 0,
            lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
        )
        val result = WorkoutSessionReducer.completeSet(
            snapshot,
            SetCompletionEvent("cardio-unstarted", settings.machine.exerciseId, 0, 0, now + 60_000L, 0,
                SetRepSource.MANUAL, "cardio", attempt, completedAtMs = now),
        ) as SetCompletionResult.Applied
        val completed = result.snapshot.plannedSets.single()
        assertEquals(0, completed.durationSeconds)
        assertEquals(null, completed.completedDurationMs)
    }
}
