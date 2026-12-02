package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.*

/** A vertical rail with an analytic acceleration, unrelated to the app clip. Negative travel goes down.
 * Change depth, speed, grip angle, and holds independently; the detector gets no height or timing labels. */
class GobletSquatReturnTest {
    private class Rail(version: Int? = null, val mount: Double = .6, setupNoise: Double = 0.0, id: String = "goblet_squat") {
        val profile = ExerciseTrackingProfiles.resolve(id)
        val detector = ProfiledMotionRepDetector(if (version == null) profile else TrackingProfileSnapshot.decode(
            TrackingProfileSnapshot.encode(profile.copy(id = "cycle-axis-return-family-v$version"))))
        val hits = mutableListOf<Pair<Long, ProfiledMotionRepEvent>>()
        var now = 1_000_000_000L
        var gap = LongRange.EMPTY
        /** Deterministic force disturbance added on top of the motion, e.g. a sensor noise sequence. */
        var forceNoise: (Long) -> Double = { 0.0 }
        fun sample(az: Double, horizontal: Double = 0.0, pitch: Double = mount, gyro: Double = 0.0, accuracy: Int = 3) {
            now += 20_000_000L
            if (now in gap) return
            val f = 9.80665 + az + forceNoise(now)
            detector.add(SensorSample(now, (cos(pitch)*horizontal - sin(pitch)*f).toFloat(), 0f,
                (sin(pitch)*horizontal + cos(pitch)*f).toFloat(), 0f, gyro.toFloat(), 0f, accuracy))?.let { hits += now to it }
        }
        init { detector.beginCounting(); repeat(125) { sample(if (it % 2 == 0) setupNoise else -setupNoise) } }
        fun hold(n: Int) { repeat(n) { sample(0.0) } }
        fun leg(metres: Double, n: Int, spin: (Int, Double) -> Double = { _, _ -> 0.0 }) {
            val omega = PI/(n*.02)
            repeat(n) { i ->
                val phase = PI*(i+.5)/n
                sample(.5*metres*omega*omega*cos(phase), gyro = spin(i, omega*sin(phase)))
            }
        }
        fun lateral() { repeat(900) { i ->
            val t = i*.02; val pitch = mount + .5*sin(2*t)
            sample(0.0, 2.0*cos(2*t), pitch, cos(2*t))
        } }
    }

    @Test fun descentAndStandingReturnAreVisibleIndependentlyOfTempo() {
        for ((depth, ticks) in listOf(.44 to 78, .55 to 84, .34 to 56)) {
            val r = Rail(mount = if (ticks % 4 == 0) -.9 else .5)
            repeat(12) { i ->
                r.leg(-depth, ticks); val turn = r.now
                assertEquals(i, r.hits.size, "the bottom is not standing")
                r.leg(depth, if (i % 2 == 0) ticks+6 else ticks-5); val end = r.now
                r.hold(12)
                assertEquals(i+1, r.hits.size, "depth=$depth ticks=$ticks rep=$i")
                assertTrue(r.hits.last().first in turn..end+250_000_000L)
                val (emitted, event) = r.hits.last()
                assertTrue(event.startTimestampNs < event.turnaroundTimestampNs && event.turnaroundTimestampNs < event.endTimestampNs)
                assertTrue(event.endTimestampNs <= emitted); assertEquals(0L, event.cueDelayMs)
            }
            r.hold(300); assertEquals(12, r.hits.size); assertTrue(r.detector.finishAll().isEmpty())
        }
    }

    @Test fun holdsPartialReturnAndSmallOrHorizontalMotionNeverFinishARep() {
        val r = Rail(); r.leg(-.48, 72); r.hold(65); assertTrue(r.hits.isEmpty())
        r.leg(.19, 54); r.hold(300); assertTrue(r.hits.isEmpty(), "stopping part-way up is not standing")
        val full = Rail(); full.leg(-.48, 72); full.hold(65); full.leg(.48, 83); full.hold(12)
        assertEquals(1, full.hits.size, "a bottom pause is allowed")
        val small = Rail(); repeat(12) { small.leg(-.04, 40); small.leg(.04, 40) }; small.hold(100)
        assertTrue(small.hits.isEmpty()); small.lateral(); small.hold(200)
        assertTrue(small.hits.isEmpty()); assertTrue(small.detector.finishAll().isEmpty())
    }

    @Test fun aMissingTurnCannotBeCountedAndIntactFollowingCyclesCan() {
        for (upTicks in listOf(51, 65, 79)) {
            val r = Rail(); r.gap = (r.now + 1_080_000_000L)..(r.now + 1_540_000_000L)
            val windows = (1..6).map {
                r.leg(-.46, 65); val turn = r.now; r.leg(.46, upTicks); turn..r.now+250_000_000L
            }
            r.hold(150)
            assertEquals(listOf(0,1,1,1,1,1), windows.map { window -> r.hits.count { it.first in window } }, "ascent=$upTicks")
            assertEquals(5, r.hits.size); assertTrue(r.hits.all { it.second.startTimestampNs > r.gap.last })
            assertTrue(r.detector.finishAll().isEmpty())
        }
    }

    @Test fun partialRiseCannotBorrowTheNextDescentEvenAcrossASensorGap() {
        for (gap in listOf(false, true)) for (nextDown in listOf(48, 58, 65, 85)) {
            val r = Rail()
            if (gap) r.gap = (r.now + 1_080_000_000L)..(r.now + 1_540_000_000L)
            repeat(6) { i -> r.leg(-.46, if (i == 0) 65 else nextDown); r.leg(.34, 65) }
            r.hold(120)
            assertTrue(r.hits.isEmpty(), "partial rise, gap=$gap, descent=$nextDown")
            assertTrue(r.detector.finishAll().isEmpty())
        }
    }

    @Test fun aSimilarDescentImpulseAfterAGapDoesNotProveAStandingReturn() {
        val counts = listOf(.34 to 79, .36 to 65).map { (up, ticks) ->
            val r = Rail(); r.gap = (r.now + 1_080_000_000L)..(r.now + 1_540_000_000L)
            repeat(6) { i -> r.leg(-.46, if (i == 0) 65 else 63); r.leg(up, ticks) }
            r.hold(120); assertTrue(r.detector.finishAll().isEmpty()); r.hits.size
        }
        assertEquals(listOf(0, 0), counts, "46 cm descents but only 34 or 36 cm rises")
    }

    @Test fun ambiguousForceRegistrationWaitsForQuietThenCountsANewDeparture() {
        // At this measured noise level several time shifts of the same smooth opening fit.
        val r = Rail(setupNoise = .045)
        r.gap = (r.now + 1_080_000_000L)..(r.now + 1_540_000_000L)
        repeat(6) { r.leg(-.46, 65); r.leg(.46, 65) }
        r.hold(125); assertTrue(r.hits.isEmpty(), "do not guess which sample was standing")
        r.leg(-.46, 65); r.leg(.46, 65); r.hold(30)
        assertEquals(1, r.hits.size); assertTrue(r.detector.finishAll().isEmpty())
    }

    @Test fun wristReversalAfterAGapLocatesTheTopButDoesNotProveTheDistance() {
        for (up in listOf(.46, .34, .36)) {
            val r = Rail(); r.gap = (r.now + 1_080_000_000L)..(r.now + 1_540_000_000L)
            val windows = (0 until 6).map { rep ->
                r.leg(-.46, if (rep == 0) 65 else 63) { _, speed -> .28*speed }; val turn = r.now
                r.leg(up, 79) { _, speed -> -.28*speed }; turn..r.now + 250_000_000L
            }
            r.hold(125)
            val expected = if (up == .46) listOf(0,1,1,1,1,1) else List(6) { 0 }
            assertEquals(expected, windows.map { w -> r.hits.count { it.first in w } }, "rise=$up")
            assertEquals(expected.sum(), r.hits.size); assertTrue(r.hits.all { it.second.startTimestampNs > r.gap.last })
            assertTrue(r.detector.finishAll().isEmpty())
        }
    }

    @Test fun aRotatingWristCannotCompleteAShorterAscentAtDifferentCadences() {
        val counts = listOf(Triple(63, .36, 65), Triple(61, .34, 72)).map { (down, up, rise) ->
            val r = Rail(); r.gap = (r.now + 1_080_000_000L)..(r.now + 1_540_000_000L)
            repeat(6) { rep ->
                r.leg(-.46, if (rep == 0) 65 else down) { _, speed -> .28*speed }
                r.leg(up, rise) { _, speed -> -.28*speed }
            }
            r.hold(120); assertTrue(r.detector.finishAll().isEmpty()); r.hits.size
        }
        assertEquals(listOf(0, 0), counts, "same wrist reversal, but neither ascent covered the descent")
    }

    @Test fun aShorterCompleteAscentStillCountsOnTimeIncludingTheFinalStop() {
        val r = Rail(); r.gap = (r.now + 1_080_000_000L)..(r.now + 1_540_000_000L)
        val windows = (0 until 6).map { rep ->
            r.leg(-.46, if (rep == 0) 65 else 63) { _, speed -> .28*speed }; val turn = r.now
            r.leg(.46, 51) { _, speed -> -.28*speed }; turn..r.now + 250_000_000L
        }
        r.hold(120)
        assertEquals(listOf(0,1,1,1,1,1), windows.map { w -> r.hits.count { it.first in w } })
        assertEquals(5, r.hits.size); assertTrue(r.detector.finishAll().isEmpty())
    }

    @Test fun lateStandingConfirmationKeepsTheFirstSamplesOfTheNextDescent() {
        val r = Rail()
        val windows = (0 until 6).map { rep ->
            r.leg(-.46, 65) { i, speed -> if (rep == 3 && i < 7) .003 else .28*speed }; val turn = r.now
            r.leg(.46, 65) { i, speed -> if (rep == 2 && i >= 63) 0.0 else -.28*speed }
            turn..r.now + 250_000_000L
        }
        r.hold(120)
        assertEquals(List(6) { 1 }, windows.map { w -> r.hits.count { it.first in w } })
        assertEquals(6, r.hits.size); assertTrue(r.detector.finishAll().isEmpty())
    }

    @Test fun aFaultOrExpiredCandidateCannotBeFinishedByALaterRise() {
        for (fault in 0..2) {
            val r = Rail(); r.leg(-.46, 65)
            assertNotNull(r.detector.candidateStartNs)
            when (fault) {
                0 -> r.sample(0.0, accuracy = 0)
                1 -> r.sample(Double.NaN)
                else -> r.hold((r.detector.maximumCycleNs / 20_000_000L).toInt()+2)
            }
            assertNull(r.detector.candidateStartNs)
            r.leg(.46, 65); r.hold(150)
            assertTrue(r.hits.isEmpty(), "fault=$fault"); assertTrue(r.detector.finishAll().isEmpty())
            r.leg(-.46, 65); r.leg(.46, 65); r.hold(25)
            assertEquals(1, r.hits.size, "fresh descent after quiet setup, fault=$fault")
        }
    }

    @Test fun movingOnlyTheWristOrEndingHalfWayNeverCounts() {
        val r = Rail()
        repeat(800) { i ->
            val phase = i*.02*2.5
            r.sample(0.0, pitch = r.mount+.5*sin(phase), gyro = 1.25*cos(phase))
        }
        r.hold(80); r.leg(-.48, 72); r.leg(.19, 54)
        assertTrue(r.hits.isEmpty()); assertNull(r.detector.finish())
        assertTrue(r.detector.finishAll().isEmpty())
    }

    private val torsoLoaded = listOf("barbell_squat", "box_squat", "dumbbell_goblet_squat", "overhead_squat", "smith_squat", "zercher_squat")

    @Test fun torsoLoadedSquatsCountEachStandingReturnFromV13Only() {
        for (id in torsoLoaded) {
            val r = Rail(id = id)
            val windows = (0 until 6).map {
                r.leg(-.46, 65) { _, speed -> .28*speed }; val turn = r.now
                r.leg(.46, 65) { _, speed -> -.28*speed }; turn..r.now + 250_000_000L
            }
            r.hold(120)
            assertEquals(List(6) { 1 }, windows.map { w -> r.hits.count { it.first in w } }, id)
            assertEquals(6, r.hits.size, id); assertTrue(r.detector.finishAll().isEmpty())
        }
        // Saved v12 keeps the cycle-axis path for these exercises, and hanging dumbbells keep it at v13.
        for ((id, version) in torsoLoaded.map { it to 12 } + torsoLoaded.map { it to null } + listOf("dumbbell_squat" to null)) {
            val g = Rail(version, id = id); g.leg(-.46, 65) { _, speed -> .28*speed }
            val goblet = version == null && id in torsoLoaded
            assertEquals(goblet, g.detector.candidateStartNs != null, "$id v$version: an observed descent candidate")
        }
    }

    @Test fun aWristThatStoppedRotatingFinishesTheLastRepThroughForceNoise() {
        // After the last standing return the wrist is still, but the force sequence keeps crossing the quiet
        // threshold. v13 finishes on the stopped rotation; v12 waits for force quiet and misses the window.
        val hits = listOf(13, 12).map { version ->
            val r = Rail(version)
            var standing = Long.MAX_VALUE
            r.forceNoise = { t -> if (t <= standing) 0.0 else if ((t / 20_000_000L) % 4 == 0L) .5 else 0.0 }
            repeat(4) { r.leg(-.46, 65) { _, speed -> .28*speed }; r.leg(.46, 65) { _, speed -> -.28*speed } }
            standing = r.now; r.hold(150)
            r.hits.count { it.first in standing - 1_300_000_000L..standing + 250_000_000L } to r.hits.map { (it.first - standing)/1_000_000L }
        }
        assertEquals(listOf(1, 0), hits.map { it.first }, hits.toString())
    }

    @Test fun aRejectedStrokeHandsItsWristReversalToTheNextDescent() {
        // Rep 3 stops short. Rep 4 returns to standing from the next observed descent.
        val counts = listOf(null, 13, 12).map { version ->
            val r = Rail(version)
            val windows = (0 until 6).map { rep ->
                r.leg(if (rep == 3) -.34 else -.46, 65) { _, speed -> .28*speed }; val turn = r.now
                r.leg(if (rep == 2) .34 else .46, 65) { _, speed -> -.28*speed }; turn..r.now + 250_000_000L
            }
            r.hold(120); assertTrue(r.detector.finishAll().isEmpty())
            windows.map { w -> r.hits.count { it.first in w } } to r.hits.size
        }
        assertEquals(listOf(1, 1, 0, 1, 1, 1) to 5, counts[0])
        assertEquals(listOf(1, 1, 0, 0, 1, 1) to 4, counts[1])
        assertEquals(listOf(1, 1, 0, 0, 0, 0) to 2, counts[2])
    }

    @Test fun aGapAtAnObservedStandingStopKeepsTheNextCompleteStroke() {
        fun replay(version: Int?): List<Int> {
            val r = Rail(version)
            return (0 until 4).map { rep ->
                if (rep == 1) {
                    r.gap = (r.now + 20_000_000L)..(r.now + 500_000_000L)
                    r.hold(31)
                }
                val before = r.hits.size
                r.leg(-.46, 56 + 3 * rep) { _, speed -> .28 * speed }
                r.leg(.46, 62 - 2 * rep) { _, speed -> -.28 * speed }
                r.hold(14)
                r.hits.size - before
            }
        }
        assertEquals(listOf(1, 1, 1, 1), replay(null))
        assertEquals(listOf(1, 0, 0, 0), replay(15))
    }

    @Test fun savedV5RetainsTheSlowRailMiss() {
        val r = Rail(5); repeat(4) { r.leg(-.44, 82); r.leg(.44, 82) }; r.hold(250)
        assertTrue(r.hits.isEmpty()); assertTrue(r.detector.finishAll().isEmpty())
    }
}
