package dev.kyungmin.watchcoach.core

import java.io.File
import kotlin.math.*
import kotlin.test.*

class PullUpHangReturnTest {
    private class Trace(id: String = "pull_up") {
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(id))
        val events = mutableListOf<ProfiledMotionRepEvent>()
        var time = 0L
        var angle = 0.0
        fun move(to: Double, frames: Int, loaded: Boolean = true) {
            val delta = (to - angle) / frames
            repeat(frames) {
                angle += delta
                time += 20_000_000L
                val rad = Math.toRadians(angle)
                val magnitude = if (loaded && delta != 0.0) 9.81 + .9 * sin(time / 1e9 * 8 * PI) else 9.81
                val s = SensorSample(time, (magnitude * cos(rad)).toFloat(), (magnitude * sin(rad)).toFloat(), 0f,
                    0f, 0f, Math.toRadians(delta * 50).toFloat(), 3)
                detector.add(s)?.let {
                    assertEquals(0L, it.cueDelayMs)
                    assertEquals(time, it.endTimestampNs)
                    assertTrue(it.startTimestampNs < it.turnaroundTimestampNs && it.turnaroundTimestampNs < time)
                    events += it
                }
            }
        }
    }

    @Test fun gripBeforeAndAfterARealStrokeIsNotARep() {
        for (degrees in listOf(8, 10, 12, 15, 25, 45, 70)) with(Trace()) {
            fun grip() {
                move(0.0, 30, false)
                move(degrees.toDouble(), 35, false)
                move(degrees.toDouble(), 25, false)
                move(0.0, 35, false)
                move(0.0, 60, false)
            }
            grip()
            assertTrue(events.isEmpty(), "mount $degrees")
            move(17.0, 40)
            move(0.0, 40)
            move(0.0, 20)
            assertEquals(1, events.size, "first rep $degrees")
            grip()
            assertEquals(1, events.size, "dismount $degrees")
        }
    }

    @Test fun doublePeakAndIncompleteLastLift() {
        for (id in listOf("pull_up", "weighted_pull_up", "assisted_pull_up")) with(Trace(id)) {
            move(0.0, 20)
            repeat(12) { i ->
                val drift = i * .3
                move(17 + drift, 30)
                move(6 + drift, 20)
                move(16 + drift, 20)
                assertEquals(i, events.size)
                move(drift, 35)
                move(drift, 25)
                assertEquals(i + 1, events.size)
            }
            move(15.0, 35)
            move(12.0, 40)
            assertTrue(detector.finishAll().isEmpty())
            assertEquals(12, events.size)
        }
    }

    @Test fun mountDropoutAndDismountNeverCompleteAStroke() = with(Trace()) {
        move(0.0, 30)
        move(78.0, 55)
        move(78.0, 50)
        move(95.0, 40)
        time += 500_000_000
        move(78.0, 12)
        move(78.0, 40)
        assertTrue(events.isEmpty())
        move(96.0, 40)
        move(78.0, 40)
        move(78.0, 25)
        assertEquals(1, events.size)
        move(0.0, 50)
        move(0.0, 100)
        assertEquals(1, events.size)
    }

    @Test fun initialMissingAccelerationDoesNotRequireAStillHold() = with(Trace()) {
        detector.add(SensorSample(1L, 0f, 0f, 0f, 0f, 0f, 0f, 0))
        move(3.0, 14)
        move(18.0, 32)
        move(18.0, 12)
        move(0.0, 40)
        move(0.0, 20)
        assertEquals(1, events.size)
    }

    @Test fun snapshotScopeAndPhoneReplay() {
        for (id in listOf("chin_up", "assisted_chin_up", "neutral_grip_pull_up")) {
            assertEquals("cycle-axis-return-family-v15", ExerciseTrackingProfiles.resolve(id).id)
        }
        val p = ExerciseTrackingProfiles.resolve("pull_up")
        val current = TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(p))
        val old = TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(p.copy(id = "cycle-axis-return-family-v15")))
        val doc = SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/pullup-20261103-170950.kcs")))
        val now = PhoneRepAnalyzer.analyze(doc, current).events
        val before = PhoneRepAnalyzer.analyze(doc, old).events
        assertEquals(10, before.size)
        assertEquals(10, now.size)
        assertNotEquals(before.first().endTimestampNs, now.first().endTimestampNs)
        val live = ProfiledMotionRepDetector(current)
        assertEquals(now.map { it.endTimestampNs }, doc.records.mapNotNull { live.add(SensorRecordQuality.forCounting(it))?.endTimestampNs })
    }

    @Test fun privateWaveformRegression() {
        val root = System.getenv("PULLUP_REPLAY_DIR")
        org.junit.jupiter.api.Assumptions.assumeTrue(!root.isNullOrBlank())
        val dir = File(root!!)
        val returns = dir.resolve("return-times").readLines().map { line -> line.split(" ").map { it.toLong() } }
        var trials = 0
        dir.resolve("stress-results").printWriter().use { out ->
            dir.resolve("stress.bin").inputStream().buffered().let { java.io.DataInputStream(it) }.use { input ->
                while (input.available() > 0) {
                    val key = input.readUTF()
                    val index = key.substringBefore('-').toInt()
                    val id = if (index == 4) "assisted_pull_up" else "pull_up"
                    val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(id))
                    detector.beginCounting()
                    val ends = mutableListOf<Long>()
                    repeat(input.readInt()) {
                        val sample = SensorSample(input.readLong(), input.readFloat(), input.readFloat(), input.readFloat(),
                            input.readFloat(), input.readFloat(), input.readFloat(), 3)
                        detector.add(sample)?.let { ends += it.endTimestampNs - 1_000_000_000L }
                    }
                    out.println("$key " + ends.joinToString(" "))
                    val expected = when (index) {
                        8, 10 -> 10
                        9 -> 11
                        else -> 0
                    }
                    assertEquals(expected, ends.size, key)
                    assertTrue(detector.finishAll().isEmpty(), key)
                    // One live event per observed return, none during setup, regrips, pauses or exit.
                    if (expected > 0 && (key.endsWith("-raw") || key.contains("-tilt"))) {
                        val windows = returns[index - 8]
                        assertEquals(windows.size, ends.size)
                        windows.zip(ends).forEach { (bottom, end) ->
                            val tolerance = if (key.endsWith("-raw")) 300_000_000L else 500_000_000L
                            assertTrue(abs(end - bottom) <= tolerance, "$key: $end outside $bottom")
                        }
                    }
                    trials++
                }
            }
        }
        assertEquals(47, trials)
    }
}
