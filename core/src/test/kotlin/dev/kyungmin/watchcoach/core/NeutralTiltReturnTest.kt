package dev.kyungmin.watchcoach.core

import kotlin.math.*
import kotlin.test.*

class NeutralTiltReturnTest {
    // Independent wrist fixture: one lift moves around a curved loop of gravity directions. Its
    // top and hang coincide exactly. Only the descent traces the same loop backwards.
    // Pins frozen v15 so historical neutral-grip tilt snapshots keep their original behaviour.
    private class Set(version: Int? = 15, private val mount: Double = 0.0, standing: Boolean = false) {
        private val profile = ExerciseTrackingProfiles.resolve("neutral_grip_pull_up")
        val detector = ProfiledMotionRepDetector(if (version == null) profile else TrackingProfileSnapshot.decode(
            TrackingProfileSnapshot.encode(profile.copy(id = "cycle-axis-return-family-v$version"))))
        var now = 0L
        val hits = mutableListOf<Long>()
        val starts = mutableListOf<Long>()
        var omit: LongRange = LongRange.EMPTY
        private var last = doubleArrayOf(0.0, 0.0, 9.81)
        init {
            detector.beginCounting()
            if (standing) {
                detector.prime(List(85) {
                    now += 20_000_000
                    SensorSample(now, 0f, 0f, 9.81f, 0f, 0f, 0f, 3)
                })
            } else hold(100)
        }
        private fun sample(x: Double, y: Double, z: Double, stale: Boolean = false, rate: Double = 0.0) {
            last = doubleArrayOf(x, y, z)
            now += 20_000_000L
            if (now in omit) return
            val s = SensorSample(now, (cos(mount)*x - sin(mount)*z).toFloat(), y.toFloat(),
                (sin(mount)*x + cos(mount)*z).toFloat(), (.008 + rate).toFloat(), 0f, 0f, 3)
            val input = if (!stale) s else SensorRecordQuality.forCounting(SensorCaptureRecord(s, accelerationTimestampNs = now - 60_000_000L))
            detector.add(input)?.let { assertEquals(0L, it.cueDelayMs); hits += now; starts += it.startTimestampNs }
        }
        fun hold(n: Int) { repeat(n) { sample(last[0], last[1], last[2]) } }
        fun leg(up: Boolean, n: Int = 65, fraction: Double = 1.0, stale: Boolean = false,
                gyro: Boolean = false, extent: Double = .60, sharedStem: Boolean = false) {
            for (i in 1..(n * fraction).toInt()) {
                val u = if (up) i.toDouble()/n else 1.0-i.toDouble()/n
                val x = extent * sin(PI*u).pow(2)
                val y = .16 * sin(2*PI*u) * (if (sharedStem) ((x-.30)/.12).coerceIn(0.0, 1.0) else 1.0)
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

    @Test fun afterAGapACompleteNewLiftAndDescentNeedNoSecondSetupHold() {
        // The top has exactly the same gravity direction as the hang. In particular, a gap on
        // the lift can make the *descent* the first complete loop observed after reconnecting.
        for (mount in listOf(-.55, .8)) for (offsetMs in listOf(640, 1100, 1480, 1840)) {
            val s = Set(mount = mount); val gap = s.now + offsetMs * 1_000_000L
            s.omit = gap until gap + 500_000_000L
            s.leg(true); s.leg(false); assertTrue(s.hits.isEmpty(), "counted the interrupted stroke")
            repeat(5) { i ->
                s.leg(true, if (i % 2 == 0) 70 else 57); s.hold(4)
                assertEquals(i, s.hits.size, "counted at the top: mount=$mount gap=$offsetMs rep=$i")
                val turn = s.now; s.leg(false, 68); val end = s.now; s.hold(5)
                assertEquals(i+1, s.hits.size, "lost clean return: mount=$mount gap=$offsetMs rep=$i")
                assertTrue(s.hits.last() in turn..end+250_000_000L)
                assertTrue(s.starts.last() > s.omit.last)
            }
            assertTrue(s.detector.finishAll().isEmpty())
        }
    }

    @Test fun standingPreparationDoesNotBlockTiltRecoveryAtTheHang() {
        for (mount in listOf(-.55, .8)) {
            val s = Set(mount = mount, standing = true)
            s.now += 500_000_000L
            s.hold(12)
            repeat(3) { i ->
                s.leg(true)
                s.hold(10)
                assertEquals(i, s.hits.size, "lift at mount $mount")
                s.leg(false)
                s.hold(12)
                assertEquals(i + 1, s.hits.size, "return at mount $mount")
            }
        }
    }

    @Test fun reconnectDoesNotInventPhaseFromAnUnseenLiftOrReuseAFrozenVersion() {
        for (v in listOf(15, 5, 6)) {
            val s = Set(v); val before = s.now
            // No pre-gap lift seen for the frozen v15 tilt path. Historical tilt revisions always
            // needed a continuous hang after loss, even if the first lift was observable.
            val offset = if (v == 15) 60_000_000L else 900_000_000L
            s.omit = before + offset until before + offset + 500_000_000L
            repeat(5) { s.leg(true); s.leg(false) }; s.hold(5)
            assertTrue(s.hits.isEmpty(), "ambiguous start or frozen v$v must wait for setup")
            s.hold(100); s.leg(true); s.leg(false); s.hold(5); assertEquals(1, s.hits.size)
        }
    }

    @Test fun ambiguousExitsAndAnotherLossCannotSupplyTheMissingHalf() {
        val alias = Set(); alias.leg(true, sharedStem = true); alias.leg(false, sharedStem = true); alias.hold(8)
        assertEquals(1, alias.hits.size, "the continuous path is observable from a known hang")
        alias.omit = alias.now + 900_000_000L until alias.now + 1_400_000_000L
        repeat(4) { alias.leg(true, sharedStem = true); alias.leg(false, sharedStem = true) }
        assertEquals(1, alias.hits.size, "identical departures at the hang and top do not establish phase")

        val s = Set(); s.omit = s.now + 800_000_000L until s.now + 1_300_000_000L
        s.leg(true); s.leg(false); s.leg(true)
        s.omit = s.now + 240_000_000L until s.now + 740_000_000L; s.leg(false)
        assertTrue(s.hits.isEmpty(), "the second gap interrupted the first fully observed lift")
        s.leg(true); s.hold(80); assertTrue(s.hits.isEmpty(), "a long pause at the top is not a return")
        s.leg(false); s.hold(10); assertEquals(1, s.hits.size); assertTrue(s.starts.single() > s.omit.last)
    }
}
