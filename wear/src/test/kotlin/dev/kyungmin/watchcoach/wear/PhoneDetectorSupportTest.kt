package dev.kyungmin.watchcoach.wear

import android.content.Intent
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A watch updated before its phone must not send sets the phone cannot analyse. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneDetectorSupportTest {
    private val newPhone = WearSync.heartbeat("phone", compactRest = true, detectors = DetectorCompatibility.announced)
    private val oldPhone = WearSync.heartbeat("phone", compactRest = true)

    private fun heartbeat(payload: String) {
        val listener = Robolectric.buildService(WearCommandService::class.java).get()
        WearCommandService::class.java.getDeclaredMethod("observeRestHeartbeat", String::class.java, String::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(listener, WearSync.PATH_HEARTBEAT, payload, "phone-node")
    }

    /** A set already under way keeps the version it started with, so every check starts its own workout. */
    private var sessions = 0
    private fun detectorOfANewSet(exerciseId: String): String {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        return try {
            val service = controller.get()
            service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "session-${++sessions}")
                .putExtra("exerciseId", exerciseId).putExtra("targetReps", 10), 0, 1)
            (WearWorkoutService::class.java.getDeclaredField("trackingProfile").apply { isAccessible = true }
                .get(service) as ExerciseTrackingProfile).id
        } finally { controller.destroy() }
    }

    @Test fun overhandSetsFollowPhoneSupportIndependentlyOfExtensions() {
        val ids = listOf("pull_up", "weighted_pull_up", "assisted_pull_up")
        assertEquals("cycle-axis-return-family-v15", detectorOfANewSet("pull_up"))
        heartbeat(WearSync.heartbeat("phone", detectors = setOf("short-extension-returns")))
        for (id in ids) assertEquals(id, "cycle-axis-return-family-v15", detectorOfANewSet(id))
        heartbeat(newPhone)
        for (id in ids) assertEquals(id, "cycle-axis-return-family-v20", detectorOfANewSet(id))
        heartbeat(oldPhone)
        for (id in ids) assertEquals(id, "cycle-axis-return-family-v15", detectorOfANewSet(id))
    }

    @Test fun setsUseTheNewVersionOnlyWhileThePhoneSaysItReadsIt() {
        assertEquals("no phone heard yet", "flexion-extension-pose-v5", detectorOfANewSet("cable_pushdown"))
        heartbeat(oldPhone)
        assertEquals("flexion-extension-pose-v5", detectorOfANewSet("machine_triceps_extension"))
        heartbeat(newPhone)
        for (id in listOf("machine_triceps_extension", "cable_pushdown", "rope_extension"))
            assertEquals(id, "flexion-extension-pose-v6", detectorOfANewSet(id))
        assertEquals(ExerciseTrackingProfiles.resolve("machine_fly").id, detectorOfANewSet("machine_fly"))
        heartbeat(WearSync.heartbeat("watch"))
        assertEquals("only a phone decides", "flexion-extension-pose-v6", detectorOfANewSet("cable_pushdown"))
        heartbeat(oldPhone)
        assertEquals("an older phone withdraws it", "flexion-extension-pose-v5", detectorOfANewSet("cable_pushdown"))
    }
}
