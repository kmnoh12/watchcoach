package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkoutProfileStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun emptyOldProfilesStayUnknownAndStaleLocalEditsCannotReplaceSavedFacts() {
        val store = UserProfileStore(app)
        val old = WorkoutProfile().json().apply { remove("gender"); remove("skeletal_muscle_kg") }
        val decoded = WorkoutProfile.fromJson(old)
        assertEquals("", decoded.gender); assertNull(decoded.skeletalMuscleKg)
        val first = store.saveDeviceProfile(DeviceWorkoutProfile(decoded))
        assertNull(first.profile.heightCm); assertNull(first.profile.ageYears)
        val changed = store.saveDeviceProfile(first.copy(profile = first.profile.copy(goal = "업데이트")))
        try { store.saveDeviceProfile(first); fail("Stale profile edit") } catch (_: IllegalArgumentException) { }
        try { store.saveDeviceProfile(DeviceWorkoutProfile(WorkoutProfile())); fail("Changed identity") } catch (_: IllegalArgumentException) { }
        assertEquals(changed, store.deviceProfile())
        try { WorkoutProfile(weightKg = 60.0, weightMeasuredOn = "2026-10-15", skeletalMuscleKg = 70.0); fail("Invalid units/value") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun changingDefaultWearingCannotChangeAnExistingAttemptOrInferItsDirection() {
        val store = UserProfileStore(app)
        val left = WorkoutWearingSelection("LEFT", "OUTSIDE")
        val first = store.saveDeviceProfile(DeviceWorkoutProfile(WorkoutProfile(), left))
        val wearing = WorkoutWearingStore(app)
        wearing.beginSession("frozen-session", wearing.defaultSelection().getOrThrow()).getOrThrow()
        val command = WearSync.richCommand("START", "frozen-session", "dumbbell_curl", "컬", 0, 8, 5.0, 60,
            setId = "frozen-set", attemptId = "frozen-attempt")
        val frozen = wearing.bind(command).getOrThrow()
        val right = WorkoutWearingSelection("RIGHT", "INSIDE")
        store.saveDeviceProfile(first.copy(wearing = right))
        assertEquals(left, WorkoutWearingStore(app).selection("frozen-session").getOrThrow())
        assertEquals(frozen, WorkoutWearingStore(app).bind(command).getOrThrow())
        assertEquals(right, wearing.defaultSelection().getOrThrow())
        wearing.beginSession("new-session", wearing.defaultSelection().getOrThrow()).getOrThrow()
        assertEquals(right, wearing.selection("new-session").getOrThrow())
        assertNull(wearing.selection("new-session").getOrThrow()!!.deviceTop)
    }

    @Test fun explicitlyClearedDefaultsDoNotResurrectLastWorkoutOrItsExerciseVariants() {
        val wearing = WorkoutWearingStore(app)
        wearing.beginSession("legacy-session", WorkoutWearingSelection("LEFT", "OUTSIDE", "HAND",
            mapOf("external_rotation" to StartWristContext.expectedVariant("external_rotation")!!))).getOrThrow()
        assertEquals(WorkoutWearingSelection("LEFT", "OUTSIDE"), wearing.defaultSelection().getOrThrow())
        UserProfileStore(app).saveDeviceProfile(DeviceWorkoutProfile(WorkoutProfile()))
        assertNull(WorkoutWearingStore(app).defaultSelection().getOrThrow())
        assertEquals("HAND", wearing.selection("legacy-session").getOrThrow()!!.deviceTop)
    }

    @Test fun releasedProfileAndWearingDefaultsSurviveTransferAndInterruptedMigration() {
        val profile = WorkoutProfile(id = "legacy", revision = 4, weightKg = 72.5, weightMeasuredOn = "2026-12-23")
        val previous = java.io.File(app.noBackupFilesDir, "workout-profile.json")
        val destination = java.io.File(app.filesDir, "device-profile/workout-profile.json")
        val released = JSONObject().put("version", 1)
            .put("profiles", JSONObject().put("legacy", profile.json()))
            .put("session_owners", JSONObject().put("workout", "legacy"))
            .put("device_profile", JSONObject().put("profile", profile.json())
                .put("wearing", JSONObject().put("side", "RIGHT").put("placement", "INSIDE")))
            .toString()
        destination.delete()
        previous.writeText(released)
        destination.parentFile!!.mkdirs()
        java.io.File(destination.path + ".new").writeText("{")
        val store = UserProfileStore(app)
        val expected = DeviceWorkoutProfile(profile, WorkoutWearingSelection("RIGHT", "INSIDE"))
        assertEquals(expected, store.deviceProfile())
        assertEquals(profile, store.profileForSession("workout"))
        assertFalse(previous.exists())
        assertTrue(destination.exists())
        previous.writeText(released) // simulated restart just before removal of the old copy
        assertEquals(expected, UserProfileStore(app).deviceProfile())
        assertFalse(previous.exists())
        assertEquals(expected, UserProfileStore(app).deviceProfile())
    }

}
