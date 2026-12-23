package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Row v27: a set the prepared counter loses is taken over, and a hand leaving the handle is not a rep. */
class RowMissedReturnTest {
    private val ids = listOf("seated_row", "cable_seated_row", "machine_row_plate", "high_row_machine")

    private class Row {
        val samples = mutableListOf<SensorSample>()
        fun add(ax: Double, turn: Double = 0.0, az: Double = 9.80665) {
            samples += SensorSample((samples.size + 1) * 20_000_000L, ax.toFloat(), 0f, az.toFloat(), 0f, 0f, turn.toFloat(), 3)
        }
        /** One pull and return along the forearm; the wrist turns about the vertical by [turnRate] at its peak. */
        fun rep(turnRate: Double = 0.4) {
            for (i in 0 until 50) add(-3.2 * sin(2 * PI * i / 50), turnRate * sin(PI * i / 50))
            for (i in 0 until 60) add(3.2 * sin(2 * PI * i / 60), -turnRate * sin(PI * i / 60))
            repeat(10) { add(0.0) }
        }
        fun rest(steps: Int) = repeat(steps) { add(0.0) }
    }

    private fun replay(id: String, samples: List<SensorSample>, prime: Int, version: Int): List<Pair<Long, Long>> {
        val d = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(id).copy(id = "cycle-axis-return-family-v$version"))
        d.beginCounting()
        if (prime > 0) d.prime(samples.take(prime))
        val seen = mutableListOf<Pair<Long, Long>>()
        for (s in samples.drop(prime)) d.add(s)?.let { seen += it.endTimestampNs to s.timestampNs }
        d.finishAll().forEach { seen += it.endTimestampNs to samples.last().timestampNs }
        return seen
    }

    @Test fun offsetKeptFromTheHoldNoLongerHidesTheReturns() {
        for (offset in listOf(1.0, 2.0, 3.0, 4.0, 6.0)) {
            val row = Row()
            repeat(60) { row.add(offset) }
            repeat(8) { row.rep() }
            row.rest(60)
            for (id in ids) {
                if (offset >= 2.0) assertTrue(replay(id, row.samples, 60, 15).size <= 5, "$id $offset: the frozen counter loses reps")
                assertEquals(8, replay(id, row.samples, 60, 27).size, "$id $offset")
            }
        }
    }

    @Test fun aSoundHoldKeepsEveryReturnAndCueTime() {
        val row = Row()
        row.rest(60)
        repeat(8) { row.rep() }
        row.rest(60)
        for (id in ids) for (prime in listOf(0, 60)) {
            val old = replay(id, row.samples, prime, 15)
            assertEquals(8, old.size, id)
            assertEquals(old, replay(id, row.samples, prime, 27), id)
        }
    }

    @Test fun lettingGoOfTheHandleIsNotARepButARegripIs() {
        val finished = Row()
        finished.rest(60)
        repeat(8) { finished.rep() }
        finished.rep(turnRate = 1.6)
        finished.rest(60)
        val regripped = Row()
        regripped.rest(60)
        repeat(5) { regripped.rep() }
        regripped.rep(turnRate = 1.6)
        repeat(4) { regripped.rep() }
        regripped.rest(60)
        for (id in ids) for (prime in listOf(0, 60)) {
            assertEquals(9, replay(id, finished.samples, prime, 15).size, id)
            assertEquals(8, replay(id, finished.samples, prime, 27).size, id)
            assertEquals(replay(id, regripped.samples, prime, 15).map { it.first }, replay(id, regripped.samples, prime, 27).map { it.first }, id)
            assertEquals(10, replay(id, regripped.samples, prime, 27).size, id)
        }
    }

    @Test fun anOlderPhoneStillGetsVersion15() {
        for (id in ids) {
            val profile = ExerciseTrackingProfiles.resolve(id)
            assertEquals("cycle-axis-return-family-v27", profile.id)
            assertEquals("cycle-axis-return-family-v15", DetectorCompatibility.forPhone(profile, emptySet()).id)
            assertEquals(profile, DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced))
        }
        assertTrue("row-missed-returns" in DetectorCompatibility.announced)
    }
}
