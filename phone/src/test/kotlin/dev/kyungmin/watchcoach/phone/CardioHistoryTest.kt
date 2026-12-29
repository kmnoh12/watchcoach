package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.headline
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardioHistoryTest {
    @Test
    @Config(qualifiers = "en-rUS")
    fun milesAreUsedForCardioOnlyCommandsAndTheMixedWorkoutResult() {
        val context = RuntimeEnvironment.getApplication()
        val units = WorkoutUnitStore(context)
        assertTrue(units.defaultUnitIsPounds())
        val treadmill = CardioSettings(CardioMachine.TREADMILL)
        val row = CardioRecord(UUID.randomUUID().toString(), 1_700_000_000_000, 600_000, treadmill, null, 50, null)
        val snapshot = row.asSnapshot()
        units.save(snapshot.sessionId, emptySet())
        fun command(id: String) = WearSync.parse(PhoneCommandOutbox(context).enqueue(
            WearSync.richCommand("START", snapshot.sessionId, id, id, 0, 0, null, 0)))
        assertEquals(WeightUnit.LB, WearSync.weightUnits(command(treadmill.machine.exerciseId)).first)
        assertTrue(WearSync.treadmillMiles(command(treadmill.machine.exerciseId)))
        assertEquals(WeightUnit.LB, WearSync.weightUnits(command(CardioMachine.INCLINE.exerciseId)).first)
        assertEquals(WeightUnit.KG, WearSync.weightUnits(command("lat_pull_down")).first)
        val strength = PlannedSetSnapshot(1, "lat_pull_down", 0, 10, 50.0, true, performedReps = 10)
        val mixed = snapshot.copy(plannedSets = snapshot.plannedSets + strength)
        val store = FinishedWorkoutStore(context)
        store.finish(mixed, "Mixed", 12)
        val result = loadResultPresentation(context, snapshot.sessionId)
        assertEquals(1, result.setCount)
        assertTrue(result.exercises.first { it.cardio != null }.best.contains("0.41 mi"))
        val text = ResultTextExport.format(context, store.evidenceForSessions(setOf(snapshot.sessionId)).single(), false)
        assertTrue(text.contains("2.5 mph") && text.contains("0.41 mi") && text.contains("50 kg"))
        val active = snapshot.plannedSets.single().copy(completed = false, cardioRecord = null)
        assertTrue(WorkoutControlState(snapshot, active, null, emptySet(), null).notification(context)!!.title.contains("2.5 mph"))
        units.saveDefaultUnitIsPounds(false)
        assertEquals(WeightUnit.KG, WearSync.weightUnits(command(treadmill.machine.exerciseId)).first)
        assertFalse(WearSync.treadmillMiles(command(treadmill.machine.exerciseId)))
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun twoTreadmillsRoundTheDistanceOnlyAfterSummingBothRecords() {
        val context = RuntimeEnvironment.getApplication()
        val rows = listOf(CardioMachine.TREADMILL, CardioMachine.INCLINE).map {
            CardioRecord(UUID.randomUUID().toString(), 1, 360_000, CardioSettings(it, speedTenths = 6), null, 0, null)
        }
        assertEquals(listOf("0.04", "0.04"), rows.map { listOf(it).cardioStats(context).first().value })
        assertEquals(listOf("0.07" to "mi", "0.4" to "mph"), rows.cardioStats(context).map { it.value to it.unit })
        WorkoutUnitStore(context).saveDefaultUnitIsPounds(false)
        assertEquals(listOf("0.12" to "km", "0.6" to "km/h"), rows.cardioStats(context).map { it.value to it.unit })
    }

    @Test fun oldPulseAndDeletionReceiptsSurviveMigration() {
        val context = RuntimeEnvironment.getApplication()
        val row = CardioRecord(UUID.randomUUID().toString(), 1700000000000, 42000,
            CardioSettings(CardioMachine.STAIRS), 75, 15, 121)
        val deleted = UUID.randomUUID().toString()
        context.getSharedPreferences("cardio-history", 0).edit()
            .putString(row.id, row.copy(averageBpm = null).encode()).putString(deleted, "").commit()
        context.getSharedPreferences("cardio-pulse", 0).edit().putInt(row.id, 121).commit()
        val store = CardioHistory(context)
        store.migrate()
        store.migrate()
        assertEquals(listOf(row), store.load())
        assertFalse(store.receive(row.copy(id = deleted)))
        assertEquals(1, WorkoutLogStore(context).load().size)
    }

    @Test fun aTraceRecordedByAnOlderVersionIsExportedWithItsOwnRecordOnly() {
        val context = RuntimeEnvironment.getApplication()
        val row = CardioRecord(UUID.randomUUID().toString(), 1700000000000, 1_606_000,
            CardioSettings(CardioMachine.INCLINE), 183, 280, 138)
        context.getSharedPreferences("cardio-history", 0).edit().putString(row.id, row.encode()).commit()
        val folder = java.io.File(context.filesDir, "cardio-traces").apply { mkdirs() }
        for (id in listOf(row.id, UUID.randomUUID().toString()))
            java.util.zip.GZIPOutputStream(java.io.File(folder, "$id.csv.gz").outputStream()).use { it.write("a,0,0,0,9.8\nh,10,138\n".toByteArray()) }
        CardioHistory(context).migrate()
        val session = WorkoutLogStore(context).load().single().sessionId!!
        assertEquals(1, WorkoutRecordCoordinator.sessionSensorCaptureCount(context, session))
        val file = java.io.File(context.cacheDir, "one.zip")
        val written = CaptureInbox(context, context.getSharedPreferences("wear-sync", 0)).exportAll(file.outputStream(), session)
        assertEquals(1, written)
        val names = java.util.zip.ZipFile(file).use { zip -> zip.entries().toList().map { it.name } }
        assertEquals(1, names.count { it.endsWith("trace.csv.gz") })
        assertTrue(names.any { it.endsWith("_${row.id.takeLast(8)}/trace.csv.gz") })
    }

    @Test fun anUnreadableOldRowIsKeptAndDoesNotStopTheAppOrTheOtherRows() {
        val context = RuntimeEnvironment.getApplication()
        val row = CardioRecord(UUID.randomUUID().toString(), 1700000000000, 42000,
            CardioSettings(CardioMachine.STAIRS), 75, 15, 121)
        val old = context.getSharedPreferences("cardio-history", 0)
        old.edit().putString("broken", "not a record").putString(row.id, row.encode()).commit()
        org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        assertEquals(listOf(row), CardioHistory(context).load())
        assertEquals(mapOf("broken" to "not a record"), old.all)
    }

    @Test fun anUnreadableOldRowDoesNotBlockRestoringABackup() {
        val context = RuntimeEnvironment.getApplication()
        RoutineLibraryStore(context).load().getOrThrow()
        context.getSharedPreferences("cardio-history", 0).edit().putString("broken", "not a record").commit()
        val file = java.io.ByteArrayOutputStream().also { UserBackup(context).export(it) }.toByteArray()
        UserBackup(context).restore(UserBackup(context).read(java.io.ByteArrayInputStream(file)))
        assertEquals("not a record", context.getSharedPreferences("cardio-history", 0).getString("broken", null))
    }

    @Test fun cardioResultReadsTheSessionHeartRateLikeStrength() {
        val context = RuntimeEnvironment.getApplication()
        val started = System.currentTimeMillis() - 600000
        val row = CardioRecord(UUID.randomUUID().toString(), started, 600000, CardioSettings(CardioMachine.INCLINE), 1200, 99, null)
        CardioHistory(context).receive(row)
        listOf(120, 130, 150).forEachIndexed { i, bpm ->
            WorkoutVitalsStore(context).receive("1|${row.id}|${i + 1}000|$bpm|0|3|WORKING", started + 10000 + i * 5000)
        }
        val result = loadResultPresentation(context, row.id)
        assertEquals(listOf(120, 130, 150), result.heartPoints.map { it.second })
        assertEquals("150", result.maxHeart)
        assertEquals("125", result.avgHeart)
    }

    @Test fun twoCardioExercisesShowTimeAndCaloriesInsteadOfVolumeAndSets() {
        val context = RuntimeEnvironment.getApplication()
        val rows = listOf(CardioMachine.INCLINE to 600000L, CardioMachine.STAIRS to 300000L).mapIndexed { i, (machine, ms) ->
            CardioRecord(UUID.randomUUID().toString(), 1700000000000 + i * 600000, ms, CardioSettings(machine), 100, 50 + i, null)
        }
        val first = rows[0].asSnapshot()
        val both = first.copy(sessionId = "two", plannedSets = rows.mapIndexed { i, row ->
            row.asSnapshot().plannedSets.single().copy(exerciseIndex = i)
        })
        FinishedWorkoutStore(context).finish(both, "유산소", 15)
        val result = loadResultPresentation(context, "two")
        assertEquals(listOf("15", "101"), result.headline(context).map { it.first })
    }

    @Test fun cardioComparesOnlyEarlierRecordsOfTheSameMachine() {
        val context = RuntimeEnvironment.getApplication()
        val store = FinishedWorkoutStore(context)
        val rows = listOf(24, 27, 27, 20).mapIndexed { index, minutes ->
            CardioRecord(UUID.randomUUID().toString(), 1700000000000 + index * 3600000L, minutes * 60000L,
                CardioSettings(CardioMachine.INCLINE), null, 100, null)
        }
        rows.reversed().forEach { store.importCardio(it, false) }
        store.importCardio(rows[0].copy(id = UUID.randomUUID().toString(), startedMs = rows[1].startedMs - 1,
            settings = CardioSettings(CardioMachine.BIKE)), false)
        val results = rows.map { loadResultPresentation(context, it.id) }
        assertEquals(listOf(null, 1, 0, -1), results.map { it.exercises.single().direction })
        assertEquals("+" + context.cardioDuration(3), results[1].exercises.single().delta)
        assertFalse(results[1].hasHeart)
        assertEquals(listOf(context.getString(R.string.unit_min_short), "km", "km/h"), results[1].headline(context).map { it.second })
    }

    @Test fun missingStairMeasurementsLeaveOnlyTimeAndCalories() {
        val context = RuntimeEnvironment.getApplication()
        val record = CardioRecord(UUID.randomUUID().toString(), 1700000000000, 600000,
            CardioSettings(CardioMachine.STAIRWELL), null, 64, null)
        FinishedWorkoutStore(context).importCardio(record, false)
        val result = loadResultPresentation(context, record.id)
        assertEquals(listOf("10", "64"), result.headline(context).map { it.first })
        assertEquals(context.cardioDuration(10), result.exercises.single().best)
        assertFalse(result.hasHeart)
    }

    @Test fun mixedWorkoutCountsCardioCaloriesOnceAndKeepsStrengthUnits() {
        val context = RuntimeEnvironment.getApplication()
        val record = CardioRecord(UUID.randomUUID().toString(), 1700000000000, 600000,
            CardioSettings(CardioMachine.BIKE), null, 100, 128)
        val snapshot = record.asSnapshot()
        val strength = PlannedSetSnapshot(0, "lat_pull_down", 0, 10, 50.0, true,
            exerciseName = "랫풀다운", performedReps = 10, repSource = SetRepSource.MANUAL)
        val mixed = snapshot.copy(sessionId = "mixed", plannedSets = listOf(strength, snapshot.plannedSets.single().copy(exerciseIndex = 1)))
        UserProfileStore(context).saveDeviceProfile(DeviceWorkoutProfile(WorkoutProfile(
            weightKg = 80.0, ageYears = 30, weightMeasuredOn = record.day.toString(), calorieBasis = "RESISTANCE_MULTIPLE_8_15")))
        WorkoutWearingStore(context).beginSession("mixed", null).getOrThrow()
        FinishedWorkoutStore(context).finish(mixed, "등", 30, usePounds = true)
        val result = loadResultPresentation(context, "mixed")
        assertEquals(30, result.minutes)
        assertEquals(1, result.setCount)
        assertEquals("lb", result.volumeUnit)
        assertEquals("170", result.kcal)
        assertEquals(listOf("lat_pull_down", record.settings.machine.exerciseId), result.exercises.map { it.exerciseId })
    }

    @Test fun theCardioAnOlderVersionWasRunningIsSavedAndTheWatchResultReplacesIt() {
        val context = RuntimeEnvironment.getApplication()
        val id = UUID.randomUUID().toString()
        val started = System.currentTimeMillis() - 700000
        val settings = CardioSettings(CardioMachine.BIKE)
        fun old(phase: String) = context.getSharedPreferences("phone-cardio", 0).edit()
            .putString("active", "${System.currentTimeMillis() - 60000}/0/$id|$started|${settings.encode()}|$phase|600000|4|0").commit()
        old("RUNNING")
        val history = CardioHistory(context)
        history.migrate()
        assertTrue(history.load().single().elapsedMs in 660000L..670000L)
        assertTrue(context.getSharedPreferences("phone-cardio", 0).all.isEmpty())
        val measured = CardioRecord(id, started, 655000, settings.copy(watts = 110), null, 70, 124)
        assertTrue(history.receive(measured))
        assertFalse(history.receive(measured))
        assertEquals(listOf(measured), history.load())
        old("PAUSED")
        history.migrate()
        assertEquals(listOf(measured), history.load())
        assertEquals(id, WorkoutLogStore(context).load().single().sessionId)
    }

    @Test fun replayAndDeletionKeepStrengthAndPulseSeparate() {
        val context = RuntimeEnvironment.getApplication()
        val history = CardioHistory(context)
        val row = CardioRecord(UUID.randomUUID().toString(), System.currentTimeMillis(), 600000,
            CardioSettings(CardioMachine.INCLINE), 1200, 99, 130)
        assertTrue(history.receive(row))
        assertFalse(CardioHistory(context).receive(row))
        assertEquals(listOf(row), history.load())
        val summary = row.summary(context)
        assertTrue(summary.contains("10:00"))
        assertTrue(summary.contains("km/h"))
        assertTrue(summary.contains("15%"))
        assertTrue(summary.contains(context.getString(R.string.result_avg_hr) + " 130 bpm"))
        assertEquals(1, WatchOverviewPublisher.snapshot(context).getInt("weekWorkoutCount"))
        assertEquals(row.id, WorkoutLogStore(context).load().single().sessionId)
        assertEquals(row, FinishedWorkoutStore(context).allEvidence().single().snapshot.plannedSets.single().cardioRecord)
        FinishedWorkoutStore(context).delete(row.id)
        assertFalse(history.receive(row))
        assertTrue(history.load().isEmpty())
    }
}
