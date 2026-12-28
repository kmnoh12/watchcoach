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
    private var lastId = ""
    private fun detectorOfANewSet(exerciseId: String): String {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        return try {
            val service = controller.get()
            service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "session-${++sessions}")
                .putExtra("exerciseId", exerciseId).putExtra("targetReps", 10), 0, 1)
            (WearWorkoutService::class.java.getDeclaredField("trackingProfile").apply { isAccessible = true }
                .get(service) as ExerciseTrackingProfile).id.also { lastId = it }.substringBefore('+')
        } finally { controller.destroy() }
    }

    @Test fun allBarPullUpsFollowPhoneSupportIndependentlyOfExtensions() {
        val overhand = listOf("pull_up", "weighted_pull_up", "assisted_pull_up")
        val otherGrips = listOf("chin_up", "assisted_chin_up", "neutral_grip_pull_up")
        assertEquals("cycle-axis-return-family-v15", detectorOfANewSet("pull_up"))
        assertEquals("cycle-axis-return-family-v15", detectorOfANewSet("chin_up"))
        heartbeat(WearSync.heartbeat("phone", detectors = setOf("short-extension-returns")))
        for (id in overhand + otherGrips) assertEquals(id, "cycle-axis-return-family-v15", detectorOfANewSet(id))
        heartbeat(WearSync.heartbeat("phone", detectors = setOf("overhand-hang-return")))
        for (id in overhand) assertEquals(id, "cycle-axis-return-family-v20", detectorOfANewSet(id))
        for (id in otherGrips) assertEquals(id, "cycle-axis-return-family-v15", detectorOfANewSet(id))
        val beforePreparedHang = DetectorCompatibility.announced - "recover-prepared-hang"
        heartbeat(WearSync.heartbeat("phone", detectors = beforePreparedHang - setOf("recover-initial-hang", "swing-hang-return")))
        for (id in overhand + otherGrips) assertEquals(id, "cycle-axis-return-family-v25", detectorOfANewSet(id))
        heartbeat(WearSync.heartbeat("phone", detectors = beforePreparedHang - "swing-hang-return"))
        for (id in overhand + otherGrips) assertEquals(id, "cycle-axis-return-family-v29", detectorOfANewSet(id))
        heartbeat(WearSync.heartbeat("phone", detectors = beforePreparedHang))
        for (id in overhand + otherGrips) assertEquals(id, "cycle-axis-return-family-v31", detectorOfANewSet(id))
        heartbeat(newPhone)
        for (id in overhand + otherGrips) assertEquals(id, "cycle-axis-return-family-v35", detectorOfANewSet(id))
        heartbeat(oldPhone)
        for (id in overhand + otherGrips) assertEquals(id, "cycle-axis-return-family-v15", detectorOfANewSet(id))
    }

    @Test fun ropeRowsAndRaiseFollowThePhonesAnnouncedChanges() {
        val versions = mapOf(
            "rope_hammer_curl" to ("flexion-extension-pose-v5" to "flexion-extension-pose-v9"),
            "single_arm_cable_seated_row" to ("cycle-axis-return-family-v15" to "cycle-axis-return-family-v21"),
            "seated_cable_row_close" to ("cycle-axis-return-family-v15" to "cycle-axis-return-family-v21"),
            "single_arm_dumbbell_lateral_raise" to ("cycle-axis-return-family-v15" to "cycle-axis-return-family-v19"),
        )
        heartbeat(oldPhone)
        for ((id, pair) in versions) assertEquals(id, pair.first, detectorOfANewSet(id))
        heartbeat(WearSync.heartbeat("phone", detectors = setOf("shallow-rope-curl")))
        assertEquals("flexion-extension-pose-v6", detectorOfANewSet("rope_hammer_curl"))
        heartbeat(newPhone)
        for ((id, pair) in versions) assertEquals(id, pair.second, detectorOfANewSet(id))
        assertEquals("cycle-axis-return-family-v15", detectorOfANewSet("single_arm_machine_seated_row"))
    }

    @Test fun setsUseTheNewVersionOnlyWhileThePhoneSaysItReadsIt() {
        assertEquals("no phone heard yet", "flexion-extension-pose-v5", detectorOfANewSet("cable_pushdown"))
        heartbeat(oldPhone)
        assertEquals("flexion-extension-pose-v5", detectorOfANewSet("machine_triceps_extension"))
        heartbeat(newPhone)
        assertEquals("flexion-extension-pose-v8", detectorOfANewSet("machine_triceps_extension"))
        assertEquals("flexion-extension-pose-v9", detectorOfANewSet("rope_extension"))
        assertEquals("flexion-extension-pose-v11", detectorOfANewSet("cable_pushdown"))
        assertEquals(ExerciseTrackingProfiles.resolve("machine_fly").id, detectorOfANewSet("machine_fly"))
        assertTrue("a phone that reads rest removal gets the mark", "+rest1" in lastId)
        heartbeat(WearSync.heartbeat("watch"))
        assertEquals("only a phone decides", "flexion-extension-pose-v11", detectorOfANewSet("cable_pushdown"))
        heartbeat(oldPhone)
        assertEquals("an older phone withdraws it", "flexion-extension-pose-v5", detectorOfANewSet("cable_pushdown"))
    }
}
