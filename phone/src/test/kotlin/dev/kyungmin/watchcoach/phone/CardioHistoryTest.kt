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
        assertEquals(listOf("15:00", "101"), result.headline(context).map { it.first })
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
        assertFalse(summary.contains("km/h"))
        assertFalse(summary.contains("%"))
        assertEquals(1, WatchOverviewPublisher.snapshot(context).getInt("weekWorkoutCount"))
        assertEquals(row.id, WorkoutLogStore(context).load().single().sessionId)
        assertEquals(row, FinishedWorkoutStore(context).allEvidence().single().snapshot.plannedSets.single().cardioRecord)
        FinishedWorkoutStore(context).delete(row.id)
        assertFalse(history.receive(row))
        assertTrue(history.load().isEmpty())
    }
}
