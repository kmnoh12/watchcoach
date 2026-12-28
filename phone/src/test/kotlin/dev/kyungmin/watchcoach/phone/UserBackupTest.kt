package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UserBackupTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val cardio = CardioRecord(UUID.randomUUID().toString(), 1_700_000_000_000, 600_000,
        CardioSettings(CardioMachine.INCLINE), 1200, 99, 130)
    private val custom = ExerciseDefinition("custom_my_press", "My press", "chest", "chest", "바벨", false, "press", "press")

    @Before fun seed() {
        wipe()
        val routines = RoutineLibraryStore(app)
        routines.load().getOrThrow()
        routines.save(RoutineLibrary(listOf(WorkoutRoutine("r1", "Push", "chest", "-",
            mutableListOf(RoutineExercise(custom, mutableListOf(PlannedSet(40.0, 8)), 90)))), listOf(custom))).getOrThrow()
        FinishedWorkoutStore(app).finish(WorkoutSnapshot(sessionId = "s1", routineId = "r1", exerciseIndex = 0, setIndex = 0,
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING,
            restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_700_000_000_000, pausedSinceMs = 0, totalPausedMs = 0,
            lastSequence = 0, lastCompletedSetKey = "", captureStates = emptyMap(), plannedSets = listOf(PlannedSetSnapshot(0, custom.id, 0, 8, 40.0, true,
                exerciseName = custom.name, performedReps = 8, repSource = SetRepSource.MANUAL, setId = "a", attemptId = "a",
                equipment = "바벨"))), "Push", 30)
        CardioHistory(app).receive(cardio)
        WorkoutVitalsStore(app).receive("1|s1|1000|120|0|3|WORKING", 1_700_000_001_000)
        UserProfileStore(app).saveDeviceProfile(DeviceWorkoutProfile(WorkoutProfile(heightCm = 175.0, weightKg = 70.0,
            weightMeasuredOn = "2026-01-02"), null))
        DefaultRestSetting.save(app, RestMuscleGroup.SMALL, 45)
        ProgressionSettingsStore(app).save(ProgressionSettings(enabled = false)).getOrThrow()
        WorkoutUnitStore(app).saveDefaultUnitIsPounds(true)
        PersonalizationSetting.setEnabled(app, false)
        app.getSharedPreferences("wear-sync", 0).edit().putString("analysis:capture1", "raw").commit()
        File(app.filesDir, "captures").mkdirs()
        File(app.filesDir, "captures/capture1.bin").writeText("sensor")
    }

    private fun wipe() {
        File(app.applicationInfo.dataDir, "shared_prefs").listFiles().orEmpty()
            .forEach { app.getSharedPreferences(it.name.removeSuffix(".xml"), 0).edit().clear().commit() }
        app.filesDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
    }

    private fun exported() = ByteArrayOutputStream().also { UserBackup(app).export(it) }.toByteArray()
    private fun read(bytes: ByteArray) = UserBackup(app).read(ByteArrayInputStream(bytes))

    private fun state(): List<Any?> = listOf(
        RoutineLibraryStore(app).load().getOrThrow().toString().replace(Regex("@[0-9a-f]+"), ""),
        FinishedWorkoutStore(app).allEvidence(),
        WorkoutLogStore(app).load(),
        ExerciseHistoryCodec.encode(ExerciseHistoryStore(app).load().all),
        CardioHistory(app).load(),
        WorkoutVitalsStore(app).summary("s1", 0, Long.MAX_VALUE).points,
        UserProfileStore(app).deviceProfile(),
        DefaultRestSetting.seconds(app, RestMuscleGroup.SMALL),
        ProgressionSettingsStore(app).load().getOrThrow(),
        WorkoutUnitStore(app).defaultUnitIsPounds(),
        PersonalizationSetting.isEnabled(app),
    )

    @Test fun roundTripRestoresEverythingButSensorData() {
        val before = state()
        val file = exported()
        val names = ZipInputStream(ByteArrayInputStream(file)).use { zip -> generateSequence { zip.nextEntry?.name }.toList() }
        assertFalse(names.any { "capture" in it })
        assertFalse(read(file).prefs.getValue("wear-sync").containsKey("analysis:capture1"))
        wipe()
        assertNotEquals(before, state())
        UserBackup(app).restore(read(file))
        assertEquals(before, state())
        assertTrue(RoutineLibraryStore(app).load().getOrThrow()!!.customExercises.any { it.id == custom.id })
    }

    // The 5 lb snapping of suggested weights is held in memory, so a restore has to set it again.
    @Test fun restoredUnitAlsoDecidesHowSuggestedWeightsAreRounded() {
        val bench = WorkoutData.catalog.first { it.id == "flat_bench" }
        fun pounds() = ExerciseDefaults.startingWeight(bench)!! * POUNDS_PER_KG
        val pound = exported()
        WorkoutUnitStore(app).saveDefaultUnitIsPounds(false)
        val kilogram = exported()
        val kilogramStart = pounds()
        UserBackup(app).restore(read(pound))
        assertEquals(roundPounds(pounds()), pounds(), 1e-6)
        UserBackup(app).restore(read(kilogram))
        assertEquals(kilogramStart, pounds(), 1e-6)
    }

    @Test fun restoreReplacesLaterDataAndKeepsDeviceState() {
        val file = exported()
        val before = state()
        CardioHistory(app).receive(cardio.copy(id = UUID.randomUUID().toString()))
        app.getSharedPreferences("wear-sync", 0).edit().putString("keep", "me").commit()
        UserBackup(app).restore(read(file))
        assertEquals(before, state())
        assertEquals("me", app.getSharedPreferences("wear-sync", 0).getString("keep", null))
    }

    /** Rewrites one entry without updating its checksum, or drops it. */
    private fun rezip(file: ByteArray, target: String, bytes: ByteArray?): ByteArray {
        val output = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(file)).use { input -> ZipOutputStream(output).use { zip ->
            while (true) {
                val entry = input.nextEntry ?: break
                val content = input.readBytes()
                val next = if (entry.name == target) bytes ?: continue else content
                zip.putNextEntry(ZipEntry(entry.name)); zip.write(next); zip.closeEntry()
            }
        } }
        return output.toByteArray()
    }

    @Test fun damagedCutOffForeignAndNewerFilesAreRefused() {
        val file = exported()
        val before = state()
        val newer = """{"format":"watchcoach-backup","version":2,"entries":{}}""".toByteArray()
        listOf("hello".toByteArray(), file.copyOf(file.size / 2), rezip(file, "prefs.json", "{}".toByteArray()),
            rezip(file, "files/routine-library.json", null), rezip(file, "manifest.json", null),
            rezip(file, "manifest.json", newer)).forEach { bad ->
            assertThrows(Exception::class.java) { read(bad) }
        }
        assertEquals(before, state())
    }

    @Test fun aFailureHalfWayLeavesTheOldData() {
        val file = exported()
        CardioHistory(app).receive(cardio.copy(id = UUID.randomUUID().toString()))
        DefaultRestSetting.save(app, RestMuscleGroup.SMALL, 60)
        val before = state()
        var failed = false
        val failing = UserBackup(app) { step -> if (step == "files" && !failed) { failed = true; error("disk full") } }
        assertThrows(IllegalStateException::class.java) { failing.restore(failing.read(ByteArrayInputStream(file))) }
        assertEquals(before, state())
        assertFalse(File(app.noBackupFilesDir, "backup-restore.journal").exists())
    }

    @Test fun aKilledRestoreIsUndoneAtTheNextStart() {
        val file = exported()
        DefaultRestSetting.save(app, RestMuscleGroup.SMALL, 60)
        val before = state()
        // Every write fails from the files on, the rollback's too: what a killed process leaves behind.
        var dead = false
        val dying = UserBackup(app) { step -> if (step == "files") dead = true; if (dead) error("killed") }
        assertThrows(IllegalStateException::class.java) { dying.restore(dying.read(ByteArrayInputStream(file))) }
        assertNotEquals(before, state())
        UserBackup(app).recoverInterrupted()
        assertEquals(before, state())
    }

    @Test fun nothingIsReplacedWhileAWorkoutRuns() {
        val file = exported()
        app.getSharedPreferences("calibration-captures", 0).edit().putString("active", "x").commit()
        DefaultRestSetting.save(app, RestMuscleGroup.SMALL, 60)
        assertThrows(UserBackup.Busy::class.java) { UserBackup(app).restore(read(file)) }
        assertEquals(60, DefaultRestSetting.seconds(app, RestMuscleGroup.SMALL))
    }
}
