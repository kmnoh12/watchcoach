package dev.kyungmin.watchcoach.core

import kotlin.test.*

/** Moving the wrist while a set value is edited must not count in the phone's replay of the recording. */
class CountingExclusionTest {
    private val step = 20_000_000L
    private class Tape { val rows = mutableListOf<SensorCaptureRecord>(); var t = 1_000_000_000L }
    private fun Tape.add(ax: Double, az: Double, gx: Double, gz: Double) {
        rows += SensorCaptureRecord(SensorSample(t, ax.toFloat(), 0f, az.toFloat(), gx.toFloat(), 0f, gz.toFloat(), sensorAccuracy = 3), heartRateBpm = 100,
            accelerationTimestampNs = t, gyroscopeTimestampNs = t, accelerationAccuracy = 3)
        t += step
    }
    private fun Tape.still(n: Int) = repeat(n) { add(0.0, 9.80665, 0.0, 0.0) }
    /** Forearm turned out and back. */
    private fun Tape.rotations(n: Int) = repeat(n) { for (rate in listOf(1.45, 0.0, -1.45, 0.0)) repeat(if (rate == 0.0) 12 else 35) { add(0.0, 9.80665, 0.0, rate) } }
    /** Pulldown-like wrist cycles. */
    private fun Tape.pulls(n: Int) = repeat(n) { for (rate in listOf(1.2, 0.0, -1.2, 0.0)) repeat(50) { add(0.0, 9.80665, rate, 0.0) } }
    private fun document(rows: List<SensorCaptureRecord>) = SensorCaptureDocument(2, 50.0, rows)

    private fun check(id: String, move: Tape.(Int) -> Unit) {
        val profile = ExerciseTrackingProfiles.resolve(id)
        val clean = Tape().apply { still(50); move(4); still(50); move(4); still(60) }
        val expected = PhoneRepAnalyzer.analyze(document(clean.rows), profile, 8).result
        assertEquals(8, expected.confirmedReps, "$id without an edit")

        val tape = Tape().apply { still(50); move(4); still(50) }
        val from = tape.rows.last().sample.timestampNs
        tape.move(3); tape.still(5)
        val until = tape.rows.last().sample.timestampNs
        tape.move(4); tape.still(60)
        val edited = document(tape.rows)
        assertEquals(11, PhoneRepAnalyzer.analyze(edited, profile, 8).result.phoneReanalyzedReps, "$id: an unmarked recording reads as before")
        val output = PhoneRepAnalyzer.analyze(edited, profile, 8, exclusions = listOf(CountingExclusion(from, until)))
        assertEquals(8, output.result.phoneReanalyzedReps, id)
        assertEquals(8, output.result.confirmedReps, "$id: the edit is not a sensor gap")
        assertEquals(expected.signalQuality, output.result.signalQuality, id)
        assertEquals(expected.motionMetrics?.reps?.size, output.result.motionMetrics?.reps?.size, id)
        assertTrue(output.events.none { it.endTimestampNs > from && it.startTimestampNs <= until })
        assertEquals((1..8).toList(), output.events.map { it.repIndex })

        // A real gap elsewhere still limits the quality.
        val holed = document(tape.rows.filterIndexed { i, _ -> i !in 60..90 })
        assertTrue(PhoneRepAnalyzer.analyze(holed, profile, 8, exclusions = listOf(CountingExclusion(from, until))).result.signalQuality!! <= .70)
        // The whole recording made during an edit, for example a set finished from the editor.
        val nothing = PhoneRepAnalyzer.analyze(edited, profile, 0, exclusions = listOf(CountingExclusion(0, tape.t))).result
        assertNull(nothing.confirmedReps); assertNull(nothing.phoneReanalyzedReps)
    }

    @Test fun genericReplayLeavesTheEditOut() = check("lat_pull_down") { pulls(it) }
    @Test fun rotationReplayLeavesTheEditOut() = check("external_rotation") { rotations(it) }

    @Test fun aHalfRepBeforeTheEditIsNotJoinedToOneAfterIt() {
        val tape = Tape().apply { still(50); rotations(4); still(20); repeat(35) { add(0.0, 9.80665, 0.0, 1.45) } }
        val from = tape.rows.last().sample.timestampNs
        repeat(35) { tape.add(0.0, 9.80665, 0.0, -1.45) }; tape.still(60)   // counting resumed with the arm still out
        val profile = ExerciseTrackingProfiles.resolve("external_rotation")
        assertEquals(5, PhoneRepAnalyzer.analyze(document(tape.rows), profile, 4).events.size)
        // No sample fell inside this very short edit; the watch still restarted its counting there.
        assertEquals(4, PhoneRepAnalyzer.analyze(document(tape.rows), profile, 4, exclusions = listOf(CountingExclusion(from, from + 1))).events.size)
    }

    @Test fun theMarkSurvivesTheWireAndDamagedOrMissingMarksExcludeNothing() {
        val marks = listOf(CountingExclusion(0, 5), CountingExclusion(7, 7), CountingExclusion(9, 12))
        assertEquals(marks, CountingExclusion.decode(CountingExclusion.encode(marks)))
        assertEquals("", CountingExclusion.encode(emptyList()))
        for (text in listOf(null, "", "x", "5-3", "1-2-3", "1-2,", "-1-4")) assertEquals(emptyList(), CountingExclusion.decode(text), "$text")
    }
}
