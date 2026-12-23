package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class ChinUpReturnTest {
    // One authored ascent: the dominant wrist axis folds halfway up, but the
    // transverse component keeps travelling. Only playing it backward is a descent.
    // Pins frozen v15 (and v1) so historical chin-up snapshots keep their original behaviour.
    private class SetReplay(id: String, frozen: Boolean = false) {
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(id).let {
            val version = if (frozen) "cycle-axis-return-family-v1" else "cycle-axis-return-family-v15"
            TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(it.copy(id = version)))
        })
        var t = 0L
        var tilt = 0.0
        val live = mutableListOf<Long>()

        private fun sample(x: Double = 0.0, y: Double = 0.0): SensorSample {
            t += 20_000_000L
            return SensorSample(t, (9.81 * sin(tilt)).toFloat(), 0f, (9.81 * kotlin.math.cos(tilt)).toFloat(),
                x.toFloat(), y.toFloat(), 0.3f * y.toFloat(), 3)
        }

        init {
            detector.beginCounting()
            detector.prime(List(60) { sample() })
        }

        private fun feed(s: SensorSample) {
            val event = detector.add(s) ?: return
            live += t
            if (!frozenDetector) {
                assertTrue(event.startTimestampNs < event.turnaroundTimestampNs)
                assertTrue(event.turnaroundTimestampNs < event.endTimestampNs && event.endTimestampNs <= t)
                assertEquals(0L, event.cueDelayMs, "The return has already happened")
            }
        }

        private val frozenDetector = frozen
        fun hold(n: Int) = repeat(n) { feed(sample()) }

        fun stroke(up: Boolean, n: Int = 70, extent: Double = 1.0, folded: Boolean = true) {
            for (i in 0 until (n * extent).toInt()) {
                val u = (i + 0.5) / n
                val phase = if (up) u else 1.0 - u
                val scale = (if (up) 1.0 else -1.0) * 70.0 / n
                val x = if (folded) 1.8 * sin(2 * PI * phase) else 1.8 * sin(PI * phase)
                val s = sample(scale * x, scale * 0.55 * sin(PI * phase))
                feed(s)
            }
        }
    }

    @Test fun foldedWristCountsOneLiveEventPerReturnIncludingElevenAndTwelve() {
        for (id in listOf("chin_up", "assisted_chin_up")) {
            val replay = SetReplay(id)
            val returns = List(12) {
                replay.stroke(up = true)
                val top = replay.t
                replay.stroke(up = false)
                top..replay.t + 250_000_000L
            }
            replay.hold(250)
            assertEquals(12, replay.live.size, id)
            for (window in returns) assertEquals(1, replay.live.count { it in window }, "$id: $window")
            assertTrue(replay.detector.finishAll().isEmpty())
        }
    }

    @Test fun pullTopHoldAndUnfinishedDescentNeverBecomeARep() {
        val set = SetReplay("chin_up")
        set.stroke(up = true)
        set.hold(80)
        set.stroke(up = false, extent = 0.5)
        set.hold(400)
        assertTrue(set.live.isEmpty())
        assertTrue(set.detector.finishAll().isEmpty())
    }

    @Test fun straightWristWithDifferentLiftAndReturnSpeedsStillCountsEveryRep() {
        val set = SetReplay("assisted_chin_up")
        repeat(3) { i ->
            set.stroke(up = true, n = 95, folded = false)
            set.hold(90)
            assertEquals(i, set.live.size)
            set.stroke(up = false, n = 38, folded = false)
            set.hold(15)
            assertEquals(i + 1, set.live.size)
        }
        assertTrue(set.detector.finishAll().isEmpty())
    }

    @Test fun missingTurnDoesNotJoinTwoHalfRepsOrInvertTheNextRep() {
        val set = SetReplay("chin_up")
        set.stroke(up = true)
        set.t += 500_000_000L
        set.tilt = 0.35 // The wrist is still at the top when the signal comes back.
        set.hold(10)
        set.stroke(up = false)
        set.tilt = 0.0
        set.hold(15)
        assertTrue(set.live.isEmpty())
        set.stroke(up = true)
        set.hold(15)
        assertTrue(set.live.isEmpty())
        set.stroke(up = false)
        set.hold(15)
        assertEquals(1, set.live.size)
    }

    @Test fun standingPreparationDoesNotBlockRecoveryAtTheHang() {
        for (id in listOf("chin_up", "assisted_chin_up")) {
            val set = SetReplay(id)
            set.tilt = .7
            set.hold(12)
            set.t += 500_000_000L
            set.hold(8)
            repeat(3) { i ->
                set.stroke(up = true)
                set.hold(10)
                assertEquals(i, set.live.size, "$id lift")
                set.stroke(up = false)
                set.hold(12)
                assertEquals(i + 1, set.live.size, "$id return")
            }
        }
    }

    @Test fun aLongTopHoldAcrossTheFirstGapCannotBecomeTheHang() {
        val set = SetReplay("chin_up")
        set.stroke(up = true)
        set.tilt = .7
        set.hold(70)
        set.t += 500_000_000L
        set.hold(70)
        set.stroke(up = false)
        set.tilt = 0.0
        set.hold(12)
        assertTrue(set.live.isEmpty())
        set.stroke(up = true)
        set.hold(12)
        assertTrue(set.live.isEmpty(), "the new lift cannot complete the interrupted descent")
        set.stroke(up = false)
        set.hold(12)
        assertEquals(1, set.live.size)
    }

    @Test fun frozenV1ChinUpSnapshotStillReplaysItsOriginalPeaks() {
        val set = SetReplay("chin_up", frozen = true)
        repeat(12) { set.stroke(up = true); set.stroke(up = false) }
        set.hold(250)
        assertEquals(24, set.live.size)
    }
}
