package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PushUpReturnTest {
    private class Wrist(id: String, val side: Int) {
        val profile = ExerciseTrackingProfiles.resolve(id)
        val detector = ProfiledMotionRepDetector(profile, side)
        var time = 1_000_000_000L
        var count = 0
        var angle = 0.0
        fun move(to: Double, frames: Int) {
            val from = angle
            for (i in 1..frames) {
                time += 20_000_000
                val u = PI * i / frames
                angle = from + (to - from) * (1 - cos(u)) / 2
                val rate = (to - from) * PI * 25 * sin(u) / frames
                val sample = SensorSample(time, (-side * 9.81 * cos(angle)).toFloat(),
                    (9.81 * sin(angle)).toFloat(), 0f, 0f, 0f, (side * rate).toFloat(), 3)
                detector.add(sample)?.let {
                    assertEquals(time, it.endTimestampNs)
                    assertEquals(0L, it.cueDelayMs)
                    count++
                }
            }
        }
    }

    @Test fun onlyFullReturnsCountAcrossTempoChangesAndGettingUp() {
        for (id in listOf("push_up", "diamond_push_up", "incline_push_up", "decline_push_up")) {
            for (side in listOf(-1, 1)) {
                val w = Wrist(id, side)
                w.detector.beginCounting()
                w.move(1.5, 10)
                w.move(0.0, 10)
                w.move(0.0, 70)
                repeat(10) { rep ->
                    val frames = listOf(125, 18, 75, 100, 40)[rep % 5]
                    w.move(.40, frames)
                    if (rep == 0) w.move(.40, 100)
                    if (rep == 4) {
                        w.move(.23, 30)
                        w.move(.40, 30)
                    }
                    assertEquals(rep, w.count)
                    w.move(0.0, frames)
                    assertEquals(rep + 1, w.count)
                    if (rep == 2) w.move(0.0, 100)
                    if (rep == 3) {
                        w.move(.10, 30)
                        w.move(0.0, 30)
                    }
                }
                w.move(1.6, 35)
                w.move(0.0, 35)
                assertTrue(w.detector.rackSettled)
                assertEquals(10, w.count)
                assertTrue(w.detector.finishAll().isEmpty())
                val old = DetectorCompatibility.forPhone(w.profile, emptySet())
                assertEquals(if (id == "incline_push_up") "cycle-axis-return-family-v18" else "cycle-axis-return-family-v15", old.id)
                assertEquals(1_200L, StartPoseGateConfig.workoutHoldMs(old))
            }
        }
    }
}
