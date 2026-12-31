package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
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
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What the screens show must be the same after a move to an install that has nothing: the store app, a new phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BackupMoveTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val sync get() = app.getSharedPreferences("wear-sync", 0)
    private val day = 86_400_000L
    private val start = 1_767_330_000_000L // 2026-01-02
    private val cardioId = "a15d4bc9-ce67-4292-a985-761ec476f2da"
    private val custom = ExerciseDefinition("custom_my_press", "My press", "chest", "chest", "바벨", false, "press", "press")
    private lateinit var routine: WorkoutRoutine

    private fun set(exercise: Int, id: String, index: Int, kg: Double?, reps: Int?, type: String = "NORMAL", seconds: Int? = null,
                    side: UnilateralProgress? = null): PlannedSetSnapshot {
        val item = WorkoutData.catalog.firstOrNull { it.id == id } ?: custom
        return PlannedSetSnapshot(exercise, id, index, 10, kg, true, setType = type, exerciseName = item.name, performedReps = reps,
            repSource = if (reps == null) null else SetRepSource.WATCH, exerciseMuscles = item.muscles, bodyCategory = item.bodyCategory,
            equipment = item.equipment, pattern = item.pattern, rpe = "8", setId = "set-$exercise-$index", attemptId = "try-$exercise-$index",
            identityRequired = true, unilateral = side, exerciseKind = item.kind, durationSeconds = seconds)
    }

    private fun workout(id: String, at: Long, extraKg: Double) = WorkoutSnapshot(sessionId = id, routineId = routine.id, exerciseIndex = 0,
        setIndex = 0, plannedSets = listOf(
            set(0, "flat_bench", 0, 40.0, 10, "WARMUP"), set(0, "flat_bench", 1, 80.0 + extraKg, 10), set(0, "flat_bench", 2, 60.0, 12, "DROP"),
            set(1, "one_arm_cable_lateral", 0, 5.0, 12, side = UnilateralProgress(UnilateralStage.BOTH_COMPLETE, 12, SetRepSource.WATCH, 11, SetRepSource.MANUAL)),
            set(2, "assisted_pull_up", 0, 20.0, 8), set(3, "weighted_dip", 0, 10.0 + extraKg, 8), set(4, "plank", 0, null, null, seconds = 45),
            set(5, custom.id, 0, 50.0 + extraKg, 9)),
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
        startedAtMs = at, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
        routineName = routine.name)

    private fun analysis(session: String, capture: String) {
        val reps = (0 until 10).map { i -> val at = i * 3_000_000_000L
            ObservedRepMotion(at, at + 1_000_000_000, at + 2_000_000_000 + i * 90_000_000L, 1000.0, 900.0, null, null, null, 2.0, 1.0) }
        val fields = MutableList(25) { "" }
        fields[0] = "10"; fields[1] = "10"; fields[2] = "10"; fields[9] = "121.5"; fields[10] = "150"; fields[11] = "0.9"; fields[12] = "test"
        fields[13] = "WRIST_IMU_CAUTION"; fields[14] = "generic-wrist"; fields[16] = "C_PERSONALIZED_AUTO_COUNT_BETA"
        fields[24] = ObservedMotionMetricsCodec.encode(ObservedMotionMetrics("GENERIC_WRIST_CANDIDATE", reps))
        val manifest = WireEnvelope(messageType = WireMessageType.CAPTURE_MANIFEST, sessionId = session, setId = "set-0-1",
            source = WireSource.WATCH, sentAtElapsedMs = 0, sentAtWallMs = 0, payload = mapOf(WirePayloadKeys.CAPTURE_ID to capture,
                WirePayloadKeys.EXERCISE_ID to "flat_bench", WirePayloadKeys.EXERCISE_NAME to "벤치", WirePayloadKeys.SET_INDEX to "1",
                WirePayloadKeys.ATTEMPT_ID to "try-0-1", WirePayloadKeys.SHA256 to "0".repeat(64)))
        sync.edit().putString("analysis:$capture", fields.joinToString("|")).putString(CaptureInbox.manifestKey(capture), WireCodec.encode(manifest))
            .putString(CaptureInbox.pathKey(capture), "${app.filesDir}/captures/$capture.kcs").putLong(CaptureInbox.receivedAtKey(capture), 5).commit()
    }

    @Before fun seed() {
        wipe()
        WorkoutData.catalog // loaded before the routine names one of its exercises
        routine = WorkoutRoutine("r1", "Push", "chest", "-", mutableListOf(
            RoutineExercise(WorkoutData.catalog.first { it.id == "flat_bench" }, mutableListOf(PlannedSet(80.0, 10, setId = "p1", attemptId = "a1")), 90),
            RoutineExercise(custom, mutableListOf(PlannedSet(50.0, 8, setId = "p2", attemptId = "a2")), 90)))
        RoutineLibraryStore(app).run { load().getOrThrow(); save(RoutineLibrary(listOf(routine), listOf(custom))).getOrThrow() }
        UserProfileStore(app).saveDeviceProfile(DeviceWorkoutProfile(WorkoutProfile(heightCm = 175.0, weightKg = 70.0, ageYears = 30,
            weightMeasuredOn = "2026-01-01", calorieBasis = "RESISTANCE_MULTIPLE_8_15"), null))
        for ((i, id) in listOf("s1", "s2").withIndex()) {
            val snapshot = workout(id, start + i * day, i * 5.0)
            WorkoutWearingStore(app).beginSession(id, WorkoutWearingSelection("LEFT", "OUTSIDE")).getOrThrow()
            analysis(id, "cap-$id")
            FinishedWorkoutStore(app) { snapshot.startedAtMs + 3_600_000 }.finish(snapshot, routine.name, 60)
            WorkoutVitalsStore(app).receive("1|$id|1000|120|0|3|WORKING", snapshot.startedAtMs + 1_000)
        }
        CardioHistory(app).receive(CardioRecord(cardioId, start + 2 * day, 600_000, CardioSettings(CardioMachine.INCLINE), 1200, 99, 130))
        File(app.filesDir, "cardio-traces").mkdirs()
        GZIPOutputStream(File(app.filesDir, "cardio-traces/$cardioId.csv.gz").outputStream()).use { it.write("h,0,110\nh,5000,130\n".toByteArray()) }
        FavoriteExercises(app).toggle("plank")
        AppTheme.choose(app, ThemeChoice.LIGHT)
    }

    private fun wipe() {
        File(app.applicationInfo.dataDir, "shared_prefs").listFiles().orEmpty()
            .forEach { app.getSharedPreferences(it.name.removeSuffix(".xml"), 0).edit().clear().commit() }
        app.filesDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
    }

    private fun exported() = ByteArrayOutputStream().also { UserBackup(app).export(it) }.toByteArray()
    private fun restore(bytes: ByteArray) = UserBackup(app).run { restore(read(ByteArrayInputStream(bytes))) }

    private fun next(): Any = RoutineLibraryStore(app).load().getOrThrow()!!.routines.single().also {
        ProgressionPlanStore(app).prefill(it).getOrThrow()
    }.exercises.map { item -> item.exercise to item.sets.map { it.weightKg to it.targetReps } }

    /** Records, statistics, results, favourites, theme and next targets, as the screens read them. */
    private fun shown(): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        put("evidence", FinishedWorkoutStore(app).allEvidence())
        put("log", WorkoutLogStore(app).load())
        put("records", ExerciseHistoryCodec.encode(FinishedWorkoutStore(app).historyForRecords().all))
        put("favorites", FavoriteExercises(app).all())
        put("theme", AppTheme.choice(app))
        put("profile", UserProfileStore(app).deviceProfile())
        for (id in listOf("s1", "s2", cardioId)) {
            val result = loadResultPresentation(app, id)
            put("$id kcal", result.kcal); put("$id tempo", result.exercises.map { it.toString() }); put("$id heart", result.heartPoints)
            put("$id result", result.copy(heartPoints = emptyList(), exercises = emptyList()).toString())
        }
        put("next", next())
    }

    private fun assertSame(before: Map<String, Any?>, after: Map<String, Any?>) =
        assertEquals("", before.keys.filter { before[it] != after[it] }.joinToString("\n") { "$it: ${before[it]} -> ${after[it]}" })

    @Test fun everyScreenShowsTheSameAfterTheMove() {
        val file = exported() // before any result was opened: nothing may depend on that
        val before = shown()
        assertNotEquals("—", before["s2 kcal"])
        assertTrue(before["s2 tempo"].toString(), "tempo=null" !in before["s2 tempo"].toString().substringBefore("), ResultExercise"))
        wipe()
        restore(file)
        assertSame(before, shown())
    }

    @Test fun oldHeldSetsAreRecheckedBeforeTheFirstTargetEvenOnAnAlreadyMigratedPhone() {
        val finished = FinishedWorkoutStore(app)
        val history = ExerciseHistoryStore(app)
        val bench = history.load().all.single { it.sessionId == "s2" && it.exerciseId == "flat_bench" }
        history.add(bench.copy(sets = bench.sets.map { it.copy(progressionEligible = false) }))
        val old = exported()
        finished.replay()
        val expected = next()
        assertEquals(2, app.getSharedPreferences("finished-workouts", 0).getInt("progression-trust", 0))
        restore(old)
        assertTrue(history.load().all.single { it.sessionId == "s2" && it.exerciseId == "flat_bench" }
            .sets.all { it.progressionEligible })
        assertEquals(expected, next())
    }

    @Test fun oneArmRestFollowsTheImportedRoutineAndItsOwnMigrationFlag() {
        val store = RoutineLibraryStore(app)
        store.load().getOrThrow()
        val arm = WorkoutData.catalog.first { it.id == "one_arm_cable_lateral" }
        routine.exercises.add(RoutineExercise(arm, mutableListOf(PlannedSet(5.0, 10)), 90))
        store.save(RoutineLibrary(listOf(routine), listOf(custom))).getOrThrow()
        val old = exported()
        fun open(): RoutineExercise {
            val library = store.load().getOrThrow()!!
            val routines = mutableListOf<WorkoutRoutine>()
            RoutineListEditor.applyRestoredLibrary(app, routines, library, { error("Unexpected replacement") }) {
                store.save(library).isSuccess
            }
            return routines.single().exercises.last()
        }
        assertEquals(60, open().restSeconds)
        restore(old)
        assertEquals(60, open().restSeconds)
        val chosen = store.load().getOrThrow()!!
        chosen.routines.single().exercises.last().restSeconds = 90
        store.save(chosen).getOrThrow()
        val newer = exported()
        wipe()
        restore(newer)
        assertEquals(90, open().restSeconds)
    }

    @Test fun theFileCarriesNoSensorPathPackageOrHeartRateOfASet() {
        val prefs = UserBackup(app).read(ByteArrayInputStream(exported())).prefs
        val text = prefs.toString() + prefs.getValue("wear-sync").filterKeys { it.endsWith(":manifest") }.values.map { WireCodec.decode(it as String) }
        for (hidden in listOf(app.packageName, app.filesDir.path, "content://", "121.5", "0".repeat(64))) assertFalse(hidden, hidden in text)
    }

    @Test fun importingTwiceAddsNothingAndLeavesThisPhonesSensorRows() {
        val before = shown()
        val file = exported()
        val rows = sync.all.filterKeys { it.startsWith("capture:") || it.startsWith("analysis:") }
        restore(file)
        restore(file)
        assertSame(before, shown())
        assertEquals(rows, sync.all.filterKeys { it in rows })
    }

    /** Written by 0.2.63 from [seed]: no rep times and no frozen body profile in it. */
    @Test fun aFileFromTheReleasedAppIsStillRead() {
        val before = shown()
        wipe()
        restore(javaClass.getResourceAsStream("/backup-0.2.63.zip")!!.readBytes())
        val after = shown()
        for (key in listOf("evidence", "log", "records", "favorites", "theme", "next", "s1 heart")) assertEquals(key, before[key], after[key])
    }

    @Test fun anotherAppsLargeZipIsRefusedBeforeItIsRead() {
        val file = ByteArrayOutputStream().also { ZipOutputStream(it).use { zip ->
            zip.putNextEntry(ZipEntry("photo.bin")); repeat(64) { zip.write(ByteArray(1 shl 20)) }; zip.closeEntry()
        } }.toByteArray()
        val input = ByteArrayInputStream(file)
        assertThrows(IllegalArgumentException::class.java) { UserBackup(app).read(input) }
        assertTrue(input.available() > file.size / 2)
    }

    @Test fun withNoRoomForTheSafetyCopyNothingChanges() {
        val file = exported()
        AppTheme.choose(app, ThemeChoice.DARK)
        val before = shown()
        val journal = File(app.noBackupFilesDir, "backup-restore.journal")
        File(journal, "x").mkdirs()
        assertThrows(IllegalStateException::class.java) { restore(file) }
        assertSame(before, shown())
        assertFalse(File(journal.path + ".restoring").exists())
        journal.deleteRecursively()
    }
}
