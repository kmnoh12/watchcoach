package dev.kyungmin.watchcoach.phone

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StarterRoutinesTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val library get() = RoutineLibraryStore(app).load().getOrThrow()

    private fun installed(first: Long, updated: Long) {
        val info = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
        info.firstInstallTime = first
        info.lastUpdateTime = updated
        File(app.filesDir, "routine-library.json").delete()
        File(app.filesDir, "device-profile").deleteRecursively()
        app.getSharedPreferences("starter-routines", 0).edit().clear().commit()
        app.getSharedPreferences("ui-settings", 0).edit().clear().commit()
        File(app.applicationInfo.dataDir, "shared_prefs").deleteRecursively()
    }

    private fun weights(routines: List<WorkoutRoutine>) =
        routines.map { r -> r.id to r.exercises.map { e -> e.exercise.id to e.sets.map { it.weightKg to it.targetReps } } }

    @Test fun anUpdatedAppKeepsTheOldRoutinesAndSkipsTheProfileStep() {
        installed(first = 1_000, updated = 2_000)
        StarterRoutines.seedIfFreshInstall(app)
        assertNull(library)
        assertFalse(StarterRoutines.profileStepPending(app))
        val bench = WorkoutData.defaultRoutines().first { it.id == "chest_triceps" }.exercises.first { it.exercise.id == "flat_bench" }
        assertEquals(listOf(20.0, 60.0, 60.0, 60.0, 60.0), bench.sets.map { it.weightKg })
        assertTrue(WorkoutData.defaultRoutines().flatMap { it.exercises }.any { it.exercise.id == "lying_tbar_row" })
    }

    @Test fun earlierDataWithoutARoutineFileAlsoCountsAsAnExistingInstall() {
        installed(first = 1_000, updated = 1_000)
        File(app.filesDir, "device-profile").mkdirs()
        File(app.filesDir, "device-profile/workout-profile.json").writeText("{}")
        StarterRoutines.seedIfFreshInstall(app)
        assertNull(library)
        assertFalse(StarterRoutines.profileStepPending(app))
    }

    @Test fun aFreshInstallGetsTheStarterRoutinesOnce() {
        installed(first = 1_000, updated = 1_000)
        StarterRoutines.seedIfFreshInstall(app)
        val routines = library!!.routines
        assertEquals(listOf("full_a", "full_b"), routines.map { it.id })
        val ids = routines.flatMap { it.exercises }.map { it.exercise.id }.toSet()
        assertTrue(listOf("pull_up", "lying_tbar_row", "preacher_curl", "crossover_reverse_fly").none { it in ids })
        assertTrue(StarterRoutines.profileStepPending(app))
        StarterRoutines.seedIfFreshInstall(app)
        assertEquals(weights(routines), weights(library!!.routines))
    }

    @Test fun theFirstProfileSetsWeightsButAnEditedRoutineOrALaterSaveChangesNothing() {
        val man = WorkoutProfile(gender = "MALE", experience = "INTERMEDIATE", weightKg = 75.0, weightMeasuredOn = "2026-12-27")
        installed(first = 1_000, updated = 1_000)
        StarterRoutines.seedIfFreshInstall(app)
        StarterRoutines.finishProfileStep(app, man, RoutineSplit.FOUR)
        assertEquals(weights(StarterRoutines.routines(man, RoutineSplit.FOUR)), weights(library!!.routines))
        assertFalse(StarterRoutines.profileStepPending(app))
        assertTrue(StarterRoutines.consumeReload(app))
        StarterRoutines.finishProfileStep(app, man.copy(experience = "ADVANCED"))
        assertEquals(weights(StarterRoutines.routines(man, RoutineSplit.FOUR)), weights(library!!.routines))

        installed(first = 1_000, updated = 1_000)
        StarterRoutines.seedIfFreshInstall(app)
        val store = RoutineLibraryStore(app).also { it.load() }
        val edited = store.load().getOrThrow()!!
        edited.routines[0].exercises[0].sets[0].weightKg = 7.0
        store.save(edited).getOrThrow()
        StarterRoutines.finishProfileStep(app, man)
        assertEquals(weights(edited.routines), weights(library!!.routines))
    }

    @Test fun damagedStarterFileDoesNotTrapAnAlreadySavedProfileInOnboarding() {
        for (contents in listOf("", "{")) {
            installed(first = 1_000, updated = 1_000)
            StarterRoutines.seedIfFreshInstall(app)
            val file = File(app.filesDir, "routine-library.json").apply { writeText(contents) }
            val profiles = UserProfileStore(app)
            val saved = profiles.saveDeviceProfile(DeviceWorkoutProfile(WorkoutProfile(), null))
            assertFalse(StarterRoutines.finishProfileStep(app, saved.profile))
            assertFalse(StarterRoutines.profileStepPending(app))
            assertFalse(StarterRoutines.consumeReload(app))
            assertEquals(saved, profiles.deviceProfile())
            assertEquals(contents, file.readText())
        }
    }

    @Test fun everySplitGoesFromLargeMusclesToSmallOnesAndIsLighterForSomeoneNew() {
        assertEquals(listOf("등·이두", "가슴·삼두", "어깨·하체"), StarterRoutines.dayNames(RoutineSplit.THREE))
        assertEquals(listOf("어깨", "등·이두", "가슴·삼두", "팔·하체"), StarterRoutines.dayNames(RoutineSplit.FOUR))
        val size = mapOf("하체" to 0, "등" to 1, "가슴" to 1, "어깨" to 2, "삼두" to 3, "이두" to 3, "코어" to 4)
        fun sets(day: WorkoutRoutine) = day.exercises.sumOf { it.sets.size }
        for (split in RoutineSplit.entries) {
            val newcomer = StarterRoutines.routines(WorkoutProfile(experience = "NEW"), split)
            val regular = StarterRoutines.routines(WorkoutProfile(experience = "INTERMEDIATE"), split)
            for (day in newcomer + regular) {
                val order = day.exercises.map { size.getValue(it.exercise.bodyCategory) }
                assertEquals("${day.id} $order", order.sorted(), order)
                assertEquals(day.id, day.exercises.size, day.exercises.distinctBy { it.exercise.id }.size)
                assertTrue("${day.id} ${sets(day)}", day.exercises.size in 3..7 && sets(day) in 10..26)
            }
            newcomer.zip(regular).forEach { (easy, full) -> assertTrue(easy.id, sets(easy) <= sets(full)) }
            if (split in listOf(RoutineSplit.FULL, RoutineSplit.TWO)) {
                assertTrue((newcomer + regular).flatMap { it.exercises }.none { it.exercise.bodyCategory in listOf("이두", "삼두") })
            }
        }
    }

    @Test fun recommendedWeightsFollowTheProfileAndStayOnRealSteps() {
        fun kg(id: String, profile: WorkoutProfile?) =
            ExerciseDefaults.startingWeight(WorkoutData.catalog.first { it.id == id }, profile)!!
        val woman = WorkoutProfile(gender = "FEMALE", experience = "NEW", weightKg = 55.0, weightMeasuredOn = "2026-12-27")
        val man = WorkoutProfile(gender = "MALE", experience = "INTERMEDIATE", weightKg = 75.0, weightMeasuredOn = "2026-12-27")
        assertEquals(20.0, kg("flat_bench", woman), 0.0)
        assertEquals(50.0, kg("flat_bench", man), 0.0)
        assertTrue(kg("assisted_pull_up", woman) > kg("assisted_pull_up", man))
        for (id in listOf("leg_press", "lat_pull_down", "dumbbell_lateral_raise", "barbell_row")) {
            assertTrue(id, kg(id, woman) < kg(id, man))
            assertTrue(id, kg(id, null) <= kg(id, man))
        }
        for (profile in listOf(null, woman, man)) {
            for (item in RoutineSplit.entries.flatMap { StarterRoutines.routines(profile, it) }.flatMap { it.exercises }) {
                if (item.exercise.id == "crunch") { assertTrue(item.sets.all { it.weightKg == null }); continue }
                val step = when (item.exercise.equipment) { "바벨" -> 5.0; "덤벨" -> 2.0; else -> 5.0 }
                item.sets.forEach { assertEquals(item.exercise.id, 0.0, it.weightKg!! % step, 0.0) }
            }
        }
    }
}
