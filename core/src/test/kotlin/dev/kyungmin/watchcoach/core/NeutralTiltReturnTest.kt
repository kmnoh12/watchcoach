package dev.kyungmin.watchcoach.core

import kotlin.math.*
import kotlin.test.*

class NeutralTiltReturnTest {
    // Independent wrist fixture: one lift moves around a curved loop of gravity directions. Its
    // top and hang coincide exactly. Only the descent traces the same loop backwards.
    private class Set(version: Int? = null, private val mount: Double = 0.0) {
        private val profile = ExerciseTrackingProfiles.resolve("neutral_grip_pull_up")
        val detector = ProfiledMotionRepDetector(if (version == null) profile else TrackingProfileSnapshot.decode(
            TrackingProfileSnapshot.encode(profile.copy(id = "cycle-axis-return-family-v$version"))))
        var now = 0L
        val hits = mutableListOf<Long>()
        private var last = doubleArrayOf(0.0, 0.0, 9.81)
        init { detector.beginCounting(); hold(100) }
        private fun sample(x: Double, y: Double, z: Double, stale: Boolean = false, rate: Double = 0.0) {
            last = doubleArrayOf(x, y, z)
            now += 20_000_000L
            val s = SensorSample(now, (cos(mount)*x - sin(mount)*z).toFloat(), y.toFloat(),
                (sin(mount)*x + cos(mount)*z).toFloat(), (.008 + rate).toFloat(), 0f, 0f, 3)
            val input = if (!stale) s else SensorRecordQuality.forCounting(SensorCaptureRecord(s, accelerationTimestampNs = now - 60_000_000L))
            detector.add(input)?.let { assertEquals(0L, it.cueDelayMs); hits += now }
        }
        fun hold(n: Int) { repeat(n) { sample(last[0], last[1], last[2]) } }
        fun leg(up: Boolean, n: Int = 65, fraction: Double = 1.0, stale: Boolean = false,
                gyro: Boolean = false, extent: Double = .60) {
            for (i in 1..(n * fraction).toInt()) {
                val u = if (up) i.toDouble()/n else 1.0-i.toDouble()/n
                val x = extent * sin(PI*u).pow(2); val y = .16 * sin(2*PI*u)
                val scale = 9.81 / sqrt(x*x+y*y+1)
                sample(scale*x, scale*y, scale, stale, if (gyro) (if (up) 1 else -1)*sin(PI*u) else 0.0)
            }
        }
        fun translate() { // Up to 3.5 m/s² of linear motion, but the wrist never tilts.
            repeat(1200) { i -> sample(3.5*sin(i*.07), 0.0, 9.81 + sin(i*.07)) }
        }
        fun openArc(up: Boolean, n: Int) {
            for (i in 1..n) {
                val u = if (up) i.toDouble() / n else 1.0 - i.toDouble() / n
                val x = .60*u; val y = .25*sin(PI*u); val scale = 9.81 / sqrt(1+x*x+y*y)
                sample(x*scale, y*scale, scale)
            }
        }
    }

    @Test fun aQuietGyroDoesNotHideAMeasuredRetracedTilt() {
        for (mount in listOf(-.55, .8)) {
            val s = Set(mount = mount)
            repeat(12) { i ->
                s.leg(true); s.hold(12)
                assertEquals(i, s.hits.size, "the lift and top hold are not a rep")
                val turn = s.now
                s.leg(false, if (i % 2 == 0) 77 else 55); val end = s.now; s.hold(10)
                assertEquals(i+1, s.hits.size, "missing observed descent")
                assertTrue(s.hits.last() in turn..(end+250_000_000L))
            }
            s.leg(true); s.leg(false, fraction = .52); s.hold(150)
            assertEquals(12, s.hits.size); assertTrue(s.detector.finishAll().isEmpty())
        }
    }
    @Test fun missingOrIndistinguishableMotionIsNotARep() {
        val s = Set(); s.translate(); s.hold(100); assertTrue(s.hits.isEmpty())
        repeat(4) { s.leg(true) } // Repeating the same loop is NOT retracing it.
        assertTrue(s.hits.isEmpty())
        val mismatch = Set(); mismatch.leg(true); mismatch.leg(false, extent = .36); mismatch.hold(20)
        assertTrue(mismatch.hits.isEmpty(), "opposite winding without retracing is not a return")
        val broken = Set(); broken.leg(true); broken.now += 500_000_000L; broken.leg(false); broken.hold(100)
        assertTrue(broken.hits.isEmpty()); broken.leg(true); broken.leg(false); broken.hold(10)
        assertEquals(1, broken.hits.size)
        val stale = Set(); repeat(4) { stale.leg(true, stale = true); stale.leg(false, stale = true) }; stale.hold(100)
        assertTrue(stale.hits.isEmpty())
        for (v in listOf(3, 4)) { val frozen = Set(v); frozen.leg(true); frozen.leg(false); frozen.hold(20); assertTrue(frozen.hits.isEmpty()) }
    }

    @Test fun gyroAndTiltNeverBothOwnAReturn() {
        val s = Set(); s.leg(true); s.leg(false); s.hold(15)
        assertEquals(1, s.hits.size)
        s.leg(true); s.leg(false, gyro = true); s.hold(100)
        assertEquals(1, s.hits.size, "gyro waking on the way down cannot borrow a tilt lift")
        repeat(3) { s.leg(true, gyro = true); s.leg(false, gyro = true); s.hold(15) }
        assertEquals(4, s.hits.size)
        s.leg(true); s.leg(false); s.hold(15)
        assertEquals(4, s.hits.size, "do not bounce between sources after the gyro has taken ownership")
    }

    @Test fun whenTheTopIsAwayFromHangOneCurvedExcursionContainsBothLegs() {
        val s = Set(mount = .7)
        repeat(4) { i ->
            s.openArc(true, 55); s.hold(18); assertEquals(i, s.hits.size)
            s.openArc(false, 77); s.hold(18); assertEquals(i+1, s.hits.size)
        }
    }
}
