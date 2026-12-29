package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals

class CardioTest {
    @Test fun everyTenthOfMphRoundTripsThroughTheMetricWireValue() {
        for (machine in listOf(CardioMachine.TREADMILL, CardioMachine.INCLINE)) {
            val initial = CardioSettings(machine)
            assertEquals("2.5", initial.primaryIn(true))
            for (tenths in 2..124) {
                val input = (tenths / 10.0).toString()
                val entered = initial.typed(false, input, miles = true)
                val stored = CardioSettings.decode(entered.encode())
                assertEquals(input, stored.primaryIn(true))
                assertEquals(((tenths + 1).coerceAtMost(124) / 10.0).toString(),
                    stored.adjust(false, 1, miles = true).primaryIn(true))
                assertEquals(((tenths - 1).coerceAtLeast(2) / 10.0).toString(),
                    stored.adjust(false, -1, miles = true).primaryIn(true))
            }
            for (metric in 3..200) {
                val stored = initial.copy(speedTenths = metric)
                val shown = stored.primaryIn(true).toDouble()
                assertEquals(stored, stored.typed(false, stored.primaryIn(true), miles = true))
                assertEquals((shown + 0.1).coerceAtMost(12.4), stored.adjust(false, 1, true).primaryIn(true).toDouble(), 1e-9)
                assertEquals((shown - 0.1).coerceAtLeast(0.2), stored.adjust(false, -1, true).primaryIn(true).toDouble(), 1e-9)
                assertEquals(metric.coerceAtMost(199) + 1, stored.adjust(false, 1).speedTenths)
            }
        }
    }

    @Test fun measuredPaceUsesTheDisplayGridWhileManualCalibrationKeepsItsExactTenth() {
        val settings = CardioSettings(CardioMachine.TREADMILL).typed(false, "2,6", miles = true)
        assertEquals("2.6", settings.primaryIn(true))
        assertEquals("3.9", settings.primaryIn(true, pace = 65))
        assertEquals("4.2", settings.primaryIn(true, pace = 70))
        assertEquals("6.5", settings.primaryIn(false, pace = 65))
        assertEquals("7", CardioSettings(CardioMachine.STAIRS).primaryIn(true))
        assertEquals(45, settings.adjust(false, 2, miles = true).speedTenths)
    }

    @Test fun paceIntegratesTheTwoDisplayedSpeedsAndPreservesTheLegacyPacket() {
        val settings = CardioSettings(CardioMachine.TREADMILL, speedTenths = 40)
        val elapsed = 600_000L
        val pace = CardioPace().add(elapsed / 2, settings, 40, null).add(elapsed / 2, settings, 100, null)
        val id = java.util.UUID.randomUUID().toString()
        val record = CardioRecord(id, 1, elapsed, settings, null, pace.calories(elapsed, settings, 70.0, null), null, pace = pace)
        assertEquals(70.0, record.averagePace, 0.0001)
        assertEquals(7.0 / 6, requireNotNull(record.distanceKm), 0.0001)
        val expected = settings.calories(elapsed / 2, 70.0, null, null) +
            settings.copy(speedTenths = 100).calories(elapsed / 2, 70.0, null, null)
        assertEquals(expected.toDouble(), record.kcal.toDouble(), 1.0)
        val packet = CardioMeasurement("session", "set", id, record, measuredMs = elapsed / 2)
        assertEquals(packet, CardioMeasurement.decode(packet.encode()))
        assertEquals(packet.copy(record = record.copy(pace = null)), CardioMeasurement.decode(packet.encode(includePace = false)))
        assertEquals(packet.copy(record = record.copy(pace = null), measuredMs = null), CardioMeasurement.decode(packet.encodeV1()))
        assertEquals(true, WearSync.supportsCardioPace(WearSync.heartbeat("phone", cardioMeasured = true, cardioPace = true)))
        assertEquals(false, WearSync.supportsCardioPace(WearSync.heartbeat("phone", cardioMeasured = true)))
    }

    private fun pressure(altitude: Double) = (1013.25 * Math.pow(1 - altitude / 44_330.0, 5.255)).toFloat()

    /** Feeds height over time in [legs] of (seconds, metres per second); returns metres up and down. */
    private fun walk(vararg legs: Pair<Int, Double>): Pair<Double, Double> {
        val meter = ClimbMeter()
        var altitude = 50.0; var at = 0L; var up = 0.0; var down = 0.0
        for ((seconds, speed) in legs) repeat(seconds * 5) {
            altitude += speed / 5; at += 200
            val noise = if (it % 2 == 0) 0.3 else -0.3
            val moved = meter.feed(at, pressure(altitude + noise))
            if (moved > 0) up += moved else down -= moved
        }
        return up to down
    }

    @Test fun realStairsCountMetresUpAndDownButNotALift() {
        val (up, down) = walk(20 to 0.0, 100 to 0.3, 20 to 0.0, 75 to -0.4, 20 to 0.0)
        assertEquals(30.0, up, 1.5)
        assertEquals(30.0, down, 1.5)
        assertEquals(0.0 to 0.0, walk(600 to 0.0))
        val lift = walk(20 to 0.0, 20 to 1.5, 20 to 0.0)
        assertEquals(true, lift.first < 3.0 && lift.second == 0.0)
    }

    @Test fun stepsLimitTheHeightTheyCanExplain() {
        assertEquals(17.0 to 17.0, ClimbMeter.checked(17.0, 17.0, 200))
        val (up, down) = ClimbMeter.checked(30.0, 10.0, 50)
        assertEquals(17.0, up + down, 0.001)
        assertEquals(3.0, up / down, 0.001)
        assertEquals(30.0 to 10.0, ClimbMeter.checked(30.0, 10.0, null))
    }

    @Test fun realStairsHaveNothingToSetAndKeepTheirHeight() {
        val stairs = CardioSettings(CardioMachine.STAIRWELL)
        assertEquals(stairs, stairs.adjust(false, 1)); assertEquals(stairs, stairs.typed(false, "9"))
        val id = java.util.UUID.randomUUID().toString()
        val row = CardioRecord(id, 1000, 600_000, stairs, 700, 80, 130, 60, 57)
        assertEquals(row, CardioRecord.decode(row.encode()))
        val up = stairs.calories(600_000, 70.0, 600, null, 100.0, 0.0)
        val down = stairs.calories(600_000, 70.0, 600, null, 0.0, 100.0)
        assertEquals(true, up > down)
    }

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

    @Test fun lateWatchCardioMeasurementRecomputesCaloriesForFullPhoneTimeWithoutFabricatingSteps() {
        val attempt = java.util.UUID.randomUUID().toString()
        val now = 1_798_450_000_000L
        val totalMs = 25 * 60_000L
        val watchMs = 5 * 60_000L

        fun checkMachine(settings: CardioSettings, watchSteps: Int?, climbedM: Int? = null, descendedM: Int? = null) {
            val saved = CardioRecord(attempt, now - totalMs, totalMs, settings, null,
                settings.calories(totalMs, 70.0, null, null), null)
            val set = PlannedSetSnapshot(
                exerciseIndex = 0, exerciseId = settings.machine.exerciseId, setIndex = 0,
                targetReps = 0, weightKg = null, completed = true,
                exerciseKind = settings.machine.kind, cardioSettings = settings, cardioRecord = saved,
                setId = "cardio", attemptId = attempt, identityRequired = true,
                workingStartedAtMs = now - totalMs, completedDurationMs = totalMs, durationSeconds = 1500,
            )
            val snapshot = WorkoutSnapshot(
                sessionId = "late-cardio", routineId = "free", exerciseIndex = 0, setIndex = 0,
                plannedSets = listOf(set), performedReps = emptyMap(), phase = WorkoutPhase.WORKING,
                restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
                startedAtMs = now - totalMs, pausedSinceMs = 0, totalPausedMs = 0,
                lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
            )
            val watchOnly = CardioRecord(attempt, now - watchMs, watchMs, settings, watchSteps,
                settings.calories(watchMs, 70.0, watchSteps, 130, climbedM?.toDouble(), descendedM?.toDouble()), 130,
                climbedM, descendedM)
            val merged = snapshot.withMeasurement(CardioMeasurement("late-cardio", "cardio", attempt, watchOnly))!!
                .plannedSets.single().cardioRecord!!
            assertEquals(totalMs, merged.elapsedMs)
            assertEquals(watchSteps, merged.steps)
            assertEquals(climbedM, merged.climbedM)
            assertEquals(descendedM, merged.descendedM)
            assertEquals(130, merged.averageBpm)
            // Calories must reflect the full 25 minutes (20 min unmeasured + 5 min watch-measured), not only the 5 min watch window.
            val expected = settings.calories(totalMs - watchMs, 70.0, null, 130) +
                settings.calories(watchMs, 70.0, watchSteps, 130, climbedM?.toDouble(), descendedM?.toDouble())
            assertEquals(expected.toDouble(), merged.kcal.toDouble(), 2.0, settings.machine.name)
        }

        checkMachine(CardioSettings(CardioMachine.INCLINE), watchSteps = 450)
        checkMachine(CardioSettings(CardioMachine.BIKE, watts = 120), watchSteps = null)
        checkMachine(CardioSettings(CardioMachine.STAIRS, level = 7), watchSteps = 310)
        checkMachine(CardioSettings(CardioMachine.STAIRWELL), watchSteps = 300, climbedM = 25, descendedM = 25)
    }

    @Test fun lateConnectedWatchWithChangedSettingsUsesActualMeasuredTimeInsteadOfFullElapsed() {
        val attempt = java.util.UUID.randomUUID().toString()
        val now = 1_798_450_000_000L
        val totalMs = 25 * 60_000L
        val measuredMs = 5 * 60_000L
        val phoneSettings = CardioSettings(CardioMachine.STAIRS, level = 10) // changed on phone!
        val watchSettings = CardioSettings(CardioMachine.STAIRS, level = 7)  // older level on watch!
        val watchSteps = 310 // 62 steps/min for the 5 min watch actually observed

        val saved = CardioRecord(attempt, now - totalMs, totalMs, phoneSettings, null,
            phoneSettings.calories(totalMs, 70.0, null, null), null)
        val set = PlannedSetSnapshot(
            exerciseIndex = 0, exerciseId = phoneSettings.machine.exerciseId, setIndex = 0,
            targetReps = 0, weightKg = null, completed = true,
            exerciseKind = phoneSettings.machine.kind, cardioSettings = phoneSettings, cardioRecord = saved,
            setId = "cardio", attemptId = attempt, identityRequired = true,
            workingStartedAtMs = now - totalMs, completedDurationMs = totalMs, durationSeconds = 1500,
        )
        val snapshot = WorkoutSnapshot(
            sessionId = "late-level-change", routineId = "free", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(set), performedReps = emptyMap(), phase = WorkoutPhase.WORKING,
            restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = now - totalMs, pausedSinceMs = 0, totalPausedMs = 0,
            lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
        )
        // Watch record carries totalMs (25 min) from phone clock, while actual watch measuredMs is only 5 min.
        val watchRecord = CardioRecord(
            attempt, now - totalMs, totalMs, watchSettings, watchSteps,
            watchSettings.calories(totalMs, 70.0, watchSteps, 130, measuredMs = measuredMs), 130,
        )
        val packet = CardioMeasurement("late-level-change", "cardio", attempt, watchRecord, measuredMs = measuredMs)
        assertEquals(true, packet.encode().startsWith("2|"))
        assertEquals(true, packet.encodeV1().startsWith("1|"))
        assertEquals(packet, CardioMeasurement.decode(packet.encode()))
        assertEquals(packet.copy(measuredMs = null), CardioMeasurement.decode(packet.encodeV1()))

        val merged = snapshot.withMeasurement(packet, 70.0)!!.plannedSets.single().cardioRecord!!
        val expected = phoneSettings.calories(totalMs, 70.0, watchSteps, 130, measuredMs = measuredMs)
        assertEquals(expected, merged.kcal)
        assertEquals(watchSteps, merged.steps)

        // Old watch (v1, no measuredMs) keeps previous fallback behavior without error.
        val oldWatchPacket = CardioMeasurement.decode(packet.encodeV1())
        assertEquals(null, oldWatchPacket.measuredMs)
        val oldMerged = snapshot.withMeasurement(oldWatchPacket, 70.0)!!.plannedSets.single().cardioRecord!!
        assertEquals(phoneSettings.calories(totalMs, 70.0, watchSteps, 130, measuredMs = totalMs), oldMerged.kcal)

        // Heartbeat capability flag is additive and does not break existing fields.
        val hbNew = WearSync.heartbeat("phone", compactRest = true, compactSet = true, cardioMeasured = true)
        val hbOld = WearSync.heartbeat("phone", compactRest = true, compactSet = true)
        assertEquals(true, WearSync.supportsCardioMeasured(hbNew))
        assertEquals(true, WearSync.supportsCompactSet(hbNew))
        assertEquals(false, WearSync.supportsCardioMeasured(hbOld))
        assertEquals(false, WearSync.supportsCardioMeasured(WearSync.heartbeat("watch", cardioMeasured = true)))
    }
}
