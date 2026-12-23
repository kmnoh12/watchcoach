package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class BarGripReturnTest {
    private val grips = listOf("pull_up", "neutral_grip_pull_up", "weighted_pull_up", "assisted_pull_up")

    // This gyro-only fixture holds gravity constant, exercising the frozen bar path.
    private class Replay(id: String, version: Int? = 15, primed: Boolean = true) {
        private val p = ExerciseTrackingProfiles.resolve(id)
        val counter = ProfiledMotionRepDetector(if (version != null) TrackingProfileSnapshot.decode(
            TrackingProfileSnapshot.encode(p.copy(id = "cycle-axis-return-family-v$version"))) else p)
        var now = 0L
        var hangTilt = 0.0
        val events = mutableListOf<Long>()
        // Two different angular directions on the way up; the return retraces BOTH.
        // The first direction reverses before the top. Durations need not match on the way down.
        private fun sample(gx: Double, gy: Double): SensorSample {
            now += 20_000_000L
            return SensorSample(now, (9.81 * sin(hangTilt)).toFloat(), (-9.81 * cos(hangTilt)).toFloat(), 0f, gx.toFloat(), gy.toFloat(), 0f, 3)
        }
        init {
            counter.beginCounting()
            if (primed) counter.prime(List(85) { sample(0.0, 0.0) }) else hold(85)
        }
        fun hold(n: Int) { repeat(n) { if (counter.add(sample(0.0, 0.0)) != null) events += now } }
        fun leg(up: Boolean, n: Int = 60, fraction: Double = 1.0, loop: Boolean = false) {
            for (i in 0 until (n * fraction).toInt()) {
                val u = if (up) (i + .5) / n else 1 - (i + .5) / n
                val s = (if (up) 1.0 else -1.0) * 60 / n
                val x = 2.0 * sin(2 * PI * u)
                val y = if (loop) cos(2 * PI * u) else .75 * sin(PI * u) * if (u < .5) 0.2 else 1.0
                if (counter.add(sample(s * x, s * y)) != null) events += now
            }
        }
    }

    @Test fun eachGripCountsOnlyCompleteReturnsIncludingBeyondTarget() {
        for (id in grips) for (primed in listOf(true, false)) {
            val set = Replay(id, primed = primed)
            repeat(12) { rep ->
                set.leg(true, if (rep % 2 == 0) 60 else 75); set.hold(7)
                assertEquals(rep, set.events.size, "$id: a lift or top hold is not a return")
                set.leg(false, if (rep % 2 == 0) 48 else 69); set.hold(7)
                assertEquals(rep + 1, set.events.size, "$id return")
            }
            set.leg(true); set.leg(false, fraction = .55); set.hold(180)
            assertEquals(12, set.events.size, "$id unfinished return")
            assertTrue(set.counter.finishAll().isEmpty())
        }
    }

    @Test fun aClosedLoopOnTheWayUpIsNotARetracedStroke() {
        val set = Replay("neutral_grip_pull_up")
        repeat(3) { rep ->
            set.leg(true, loop = true); set.hold(30) // integrated endpoint is exactly back at zero
            assertEquals(rep, set.events.size)
            set.leg(false, n = 90, loop = true); set.hold(7)
            assertEquals(rep + 1, set.events.size)
        }
    }

    @Test fun dropoutDoesNotJoinBothSidesAndNextWholeStrokeStillCounts() {
        val set = Replay("assisted_pull_up")
        set.leg(true); set.now += 500_000_000L; set.leg(false); set.hold(15)
        assertTrue(set.events.isEmpty())
        set.leg(true); set.leg(false); set.hold(15)
        assertEquals(1, set.events.size)
    }

    @Test fun standingPreparationDoesNotBlockRecoveryAtTheHang() {
        for (id in grips) for (hangSamplesBeforeGap in listOf(0, 12)) {
            val set = Replay(id)
            set.hangTilt = .7
            set.hold(hangSamplesBeforeGap)
            set.now += 500_000_000L
            // The quiet-gyro neutral path has no lift-direction witness before its first rep.
            set.hold(if (id == "neutral_grip_pull_up" && hangSamplesBeforeGap > 0) 70 else 10)
            repeat(3) { i ->
                set.leg(true)
                set.hold(10)
                assertEquals(i, set.events.size, "$id lift")
                set.leg(false)
                set.hold(12)
                assertEquals(i + 1, set.events.size, "$id return")
            }
        }
    }

    @Test fun aContinuousFirstReturnSuppliesTheHangForTheNextGap() {
        val set = Replay("pull_up")
        set.hangTilt = .7
        set.leg(true, loop = true)
        set.leg(false, loop = true)
        set.leg(true, fraction = .05, loop = true)
        assertEquals(1, set.events.size)

        set.now += 500_000_000L
        set.hold(10)
        set.leg(true, loop = true)
        set.hold(10)
        assertEquals(1, set.events.size)
        set.leg(false, loop = true)
        set.hold(10)
        assertEquals(2, set.events.size)
    }

    @Test fun frozenPeaksAreNotReinterpretedAsReturns() {
        for (id in grips) {
            val set = Replay(id, version = 2)
            repeat(10) { set.leg(true); set.leg(false) }; set.hold(200)
            assertTrue(set.events.size > 10, "$id frozen")
            val v3 = Replay(id, version = 3)
            val v4 = Replay(id, version = 4)
            val current = Replay(id)
            for (r in listOf(v3, v4, current)) { repeat(10) { r.leg(true); r.leg(false) }; r.hold(200) }
            assertEquals(10, v3.events.size, "$id frozen retraced strokes")
            assertEquals(v3.events, current.events)
            assertEquals(v3.events, v4.events)
        }
    }
}
