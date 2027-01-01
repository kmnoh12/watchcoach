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
        /** The same stroke lengths at another speed: [pull] and [back] stretch the time of each half. */
        fun paced(pull: Double, back: Double) {
            val p = (50 * pull).toInt(); val b = (60 * back).toInt()
            for (i in 0 until p) add(-3.2 / (pull * pull) * sin(2 * PI * i / p), 0.4 / pull * sin(PI * i / p))
            for (i in 0 until b) add(3.2 / (back * back) * sin(2 * PI * i / b), -0.4 / back * sin(PI * i / b))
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
                for (version in listOf(27, 45)) assertEquals(8, replay(id, row.samples, 60, version).size, "$id $offset v$version")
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
            for (version in listOf(27, 45)) assertEquals(8, replay(id, finished.samples, prime, version).size, "$id v$version")
            assertEquals(replay(id, regripped.samples, prime, 15).map { it.first }, replay(id, regripped.samples, prime, 27).map { it.first }, id)
            assertEquals(10, replay(id, regripped.samples, prime, 27).size, id)
        }
    }

    /** 2027-01-01: reps with a slow pull or a slow return among normal ones went uncounted. */
    @Test fun aChangingTempoKeepsEveryRep() {
        val tempos = listOf(2.0 to 1.0, 1.0 to 2.5, 2.0 to 2.0, 0.65 to 1.0, 1.0 to 0.65)
        for ((pull, back) in tempos) {
            val row = Row()
            row.rest(60)
            repeat(3) { row.rep() }
            repeat(3) { row.paced(pull, back); row.rep() }
            row.rest(60)
            for (id in ids) for (prime in listOf(0, 60)) assertEquals(9, replay(id, row.samples, prime, 45).size, "$id pull x$pull return x$back prime $prime")
        }
        val slow = Row()
        slow.rest(60)
        repeat(3) { slow.rep() }
        repeat(3) { slow.paced(2.0, 2.0); slow.rep() }
        slow.rest(60)
        for (id in ids) assertTrue(replay(id, slow.samples, 60, 27).size < 9, id)
    }

    /** 2027-01-01: the watch delivered nothing for a moment in the tenth rep and two of twelve reps went uncounted. */
    @Test fun aHoleInTheSensorStreamDuringThePullLosesNoRep() {
        val row = Row()
        row.rest(60)
        repeat(10) { row.paced(0.8, 1.0) }
        row.rest(60)
        for (at in listOf(15, 20, 25, 30, 35)) {
            val start = 60 + 6 * 110 + at
            val samples = row.samples.filterIndexed { i, _ -> i !in start until start + 30 }
            assertEquals(10, replay("seated_row", samples, 60, 45).size, "hole at $at")
            assertTrue(replay("seated_row", samples, 60, 27).size < 10, "v27 hole at $at")
        }
    }

    @Test fun anOlderPhoneStillGetsVersion15() {
        for (id in ids) {
            val profile = ExerciseTrackingProfiles.resolve(id)
            assertEquals("cycle-axis-return-family-v45", profile.id)
            assertEquals("cycle-axis-return-family-v27", DetectorCompatibility.forPhone(profile, setOf("row-missed-returns")).id)
            assertEquals("cycle-axis-return-family-v15", DetectorCompatibility.forPhone(profile, emptySet()).id)
            // The cable row also carries a rest marker.
            assertEquals(profile.id, DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced).id.substringBefore('+'))
        }
        assertTrue("row-missed-returns" in DetectorCompatibility.announced)
    }
}
