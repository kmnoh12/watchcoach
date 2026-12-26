package dev.kyungmin.watchcoach.core

import java.io.File
import kotlin.math.*
import kotlin.test.*

class PullUpHangReturnTest {
    private class Trace(id: String = "pull_up", version: String? = null) {
        private val profile = ExerciseTrackingProfiles.resolve(id)
        val detector = ProfiledMotionRepDetector(if (version == null) profile else profile.copy(id = version))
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
        for (id in listOf("pull_up", "weighted_pull_up", "assisted_pull_up", "chin_up", "assisted_chin_up", "neutral_grip_pull_up")) with(Trace(id)) {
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

    @Test fun narrowGripElevatedValleysAndSlowFirstRepCountAcrossAllBarGrips() {
        val allGrips = listOf("pull_up", "weighted_pull_up", "assisted_pull_up", "chin_up", "assisted_chin_up", "neutral_grip_pull_up")
        for (id in allGrips) with(Trace(id)) {
            move(0.0, 25, loaded = false)
            // Slow 3.2 s first rep with gentle vertical acceleration (only a few samples exceed ±0.25 m/s²).
            repeat(160) { i ->
                val u = i / 160.0
                val deg = 23.0 * sin(PI * u)
                val mag = when {
                    i in 10..15 -> 9.81 + 0.45
                    i in 75..80 -> 9.81 - 0.40
                    else -> 9.81
                }
                time += 20_000_000L
                val rad = Math.toRadians(deg)
                detector.add(SensorSample(time, (mag * cos(rad)).toFloat(), (mag * sin(rad)).toFloat(), 0f, 0f, 0f, 0.3f, 3))?.let { events += it }
            }
            assertEquals(1, events.size, "$id slow first rep")
            // Subsequent narrow-grip reps never return below 6.5 deg from the initial hang.
            angle = 6.5
            repeat(4) { i ->
                move(27.0, 32)
                move(6.5, 32)
                move(6.5, 10)
                assertEquals(i + 2, events.size, "$id narrow rep ${i + 2}")
            }
            // Frozen v20 misses the elevated-valley narrow reps.
            val v20 = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("pull_up").copy(id = "cycle-axis-return-family-v20"))
            var v20Count = 0
            var t = 0L
            fun feed(deg: Double, n: Int) = repeat(n) {
                t += 20_000_000L; val rad = Math.toRadians(deg)
                val m = 9.81 + 0.9 * sin(t / 1e9 * 8 * PI)
                if (v20.add(SensorSample(t, (m * cos(rad)).toFloat(), (m * sin(rad)).toFloat(), 0f, 0f, 0f, 0.6f, 3)) != null) v20Count++
            }
            feed(0.0, 20)
            repeat(5) { feed(26.0, 35); feed(6.5, 35) }
            assertEquals(0, v20Count, "frozen v20 keeps its 5 deg return threshold")
        }
    }

    @Test fun dismountStandingAndWalkingTailNeverAddsARep() = with(Trace("chin_up")) {
        move(0.0, 20, loaded = false)
        repeat(5) { move(22.0, 35); move(3.0, 35); move(3.0, 10) }
        assertEquals(5, events.size)
        // Drop off the bar to 85 deg, pause still for 1 s, then walk swinging arm ±22 deg at 0.7 Hz.
        move(85.0, 20)
        move(85.0, 50, loaded = false)
        repeat(250) { i ->
            time += 20_000_000L
            val sec = i * 0.02
            val rad = Math.toRadians(85.0 + 22.0 * sin(2 * PI * 0.7 * sec))
            val rate = Math.toRadians(22.0) * 2 * PI * 0.7 * cos(2 * PI * 0.7 * sec)
            val mag = 9.81 + 2.0 * sin(2 * PI * 1.4 * sec)
            detector.add(SensorSample(time, (mag * cos(rad)).toFloat(), (mag * sin(rad)).toFloat(), 0f, 0f, 0f, rate.toFloat(), 3))?.let { events += it }
        }
        assertEquals(5, events.size, "dismount and walking must not add a rep")
    }

    @Test fun primedStillHangMirroring3DRotationAndTempoScalingStayExact() {
        // Build a 5-rep synthetic trace, then test primed vs unprimed, mirrored wrist, 3D rotation, and 0.75x..1.5x tempo.
        val base = buildList {
            var t = 0L
            fun addStep(deg: Double, loaded: Boolean) {
                t += 20_000_000L
                val rad = Math.toRadians(deg)
                val mag = if (loaded) 9.81 + 0.85 * sin(t / 1e9 * 6 * PI) else 9.81
                add(SensorSample(t, (mag * cos(rad)).toFloat(), (mag * sin(rad)).toFloat(), 0f, 0f, 0f, if (loaded) 0.5f else 0f, 3))
            }
            repeat(20) { addStep(0.0, false) }
            repeat(5) {
                for (i in 1..35) addStep(2.0 + 20.0 * sin(PI * i / 70.0), true)
                for (i in 1..35) addStep(2.0 + 20.0 * cos(PI * i / 70.0), true)
                repeat(12) { addStep(2.0, false) }
            }
        }
        val primeHold = (1..30).map { i -> SensorSample(i * 20_000_000L, 9.81f, 0f, 0f, 0f, 0f, 0f, 3) }
        fun count(samples: List<SensorSample>, id: String = "neutral_grip_pull_up", primed: Boolean = false): Int {
            val d = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(id))
            d.beginCounting()
            if (primed) d.prime(primeHold)
            return samples.mapNotNull { d.add(it) }.size
        }
        assertEquals(5, count(base, primed = false))
        assertEquals(5, count(base.drop(20).map { it.copy(timestampNs = it.timestampNs + 600_000_000L) }, primed = true))
        // Mirrored wrist (left <-> right reflection).
        val mirrored = base.map { it.copy(accelerationX = -it.accelerationX, gyroscopeY = -it.gyroscopeY, gyroscopeZ = -it.gyroscopeZ) }
        assertEquals(5, count(mirrored))
        // 3D rotation (orthogonal matrix: 90 deg around X then 45 deg around Y).
        val c = cos(PI / 4); val s = sin(PI / 4)
        val rotated = base.map { sample ->
            val x1 = sample.accelerationX.toDouble(); val y1 = -sample.accelerationZ.toDouble(); val z1 = sample.accelerationY.toDouble()
            val gx1 = sample.gyroscopeX.toDouble(); val gy1 = -sample.gyroscopeZ.toDouble(); val gz1 = sample.gyroscopeY.toDouble()
            sample.copy(
                accelerationX = (c * x1 + s * z1).toFloat(), accelerationY = y1.toFloat(), accelerationZ = (-s * x1 + c * z1).toFloat(),
                gyroscopeX = (c * gx1 + s * gz1).toFloat(), gyroscopeY = gy1.toFloat(), gyroscopeZ = (-s * gx1 + c * gz1).toFloat(),
            )
        }
        assertEquals(5, count(rotated))
        // Tempo range 0.75x..1.5x.
        val t0 = base.first().timestampNs
        for (scale in listOf(0.75, 1.0, 1.25, 1.5)) {
            val scaled = base.map { it.copy(timestampNs = t0 + ((it.timestampNs - t0) / scale).toLong(),
                gyroscopeX = (it.gyroscopeX * scale).toFloat(), gyroscopeY = (it.gyroscopeY * scale).toFloat(), gyroscopeZ = (it.gyroscopeZ * scale).toFloat()) }
            assertEquals(5, count(scaled), "tempo $scale")
        }
    }

    @Test fun setEndGateStaysOpenDuringHangRestAndSlowRepAndClosesWhenStopped() {
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("pull_up"))
        val gate = SetEndGate()
        val target = 5
        var reps = 0
        var t = 0L
        var ended = false
        fun step(deg: Double, loaded: Boolean) {
            if (ended) return
            t += 20_000_000L
            val rad = Math.toRadians(deg)
            val mag = if (loaded) 9.81 + 0.85 * sin(t / 1e9 * 6 * PI) else 9.81
            val s = SensorSample(t, (mag * cos(rad)).toFloat(), (mag * sin(rad)).toFloat(), 0f, 0f, 0f, if (loaded) 0.5f else 0f, 3)
            val wait = SetEndGate.waitNs(reps, target, 3_000_000_000L)
            if (gate.shouldEnd(t, detector.candidateStartNs, detector.maximumCycleNs, wait, detector.lastMotionNs)) {
                ended = true
                return
            }
            detector.add(s)?.let { if (gate.rep(it.endTimestampNs)) reps++ }
        }
        repeat(20) { step(0.0, false) }
        // Rep 1, then 4.5 s quiet hang rest (below 7 s pre-target wait), then slow 4.5 s Rep 2.
        repeat(35) { i -> step(20.0 * sin(PI * i / 70.0), true) }
        repeat(35) { i -> step(20.0 * cos(PI * i / 70.0), true) }
        repeat(10) { step(0.0, false) }
        assertEquals(1, reps)
        repeat(225) { step(0.0, false) } // 4.5 s quiet hang rest
        assertTrue(!ended, "must not end early during a 4.5 s hang rest before target")
        repeat(110) { i -> step(22.0 * sin(PI * i / 220.0), true) }
        repeat(110) { i -> step(22.0 * cos(PI * i / 220.0), true) }
        repeat(10) { step(0.0, false) }
        assertEquals(2, reps)
        assertTrue(!ended, "must not end early during a slow 4.5 s rep")
        // After stopping quietly past the pre-target wait (8 s), the set ends cleanly.
        repeat(400) { step(0.0, false) }
        assertTrue(ended, "must end after stopping")
        assertEquals(2, reps)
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

    @Test fun stillHangAfterWrongSetupRecoversAcrossAllGripsOnTheObservedReturn() {
        for (id in listOf("pull_up", "weighted_pull_up", "assisted_pull_up", "chin_up", "assisted_chin_up", "neutral_grip_pull_up")) {
            fun trace(version: String? = null) = Trace(id, version).apply {
                angle = 40.0
                move(40.0, 25, loaded = false)
                move(0.0, 25, loaded = false)
                move(0.0, 30, loaded = false)
                assertTrue(events.isEmpty(), "$id setup")
                repeat(4) { rep ->
                    move(-24.0, 38)
                    assertEquals(if (version == null) rep else 0, events.size, "$id ascent")
                    move(0.0, 38)
                    move(0.0, 18, loaded = false)
                    assertEquals(if (version == null) rep + 1 else 0, events.size, "$id return")
                }
                move(80.0, 22)
                move(80.0, 40, loaded = false)
                assertTrue(detector.finishAll().isEmpty(), "$id finish")
            }
            assertEquals(4, trace().events.size, "$id dismount")
            assertTrue(trace("cycle-axis-return-family-v25").events.isEmpty(), "$id frozen v25")
        }
    }

    @Test fun wrongPreparedHangCanRecoverOnlyAfterARealPullAndReturn() {
        for (offset in listOf(-40.0, 30.0, 40.0)) {
            fun trace(version: String? = null) = Trace(version = version).apply {
                val angleRad = Math.toRadians(offset)
                val hold = (1..30).map {
                    SensorSample(it * 20_000_000L, (9.81 * cos(angleRad)).toFloat(),
                        (9.81 * sin(angleRad)).toFloat(), 0f, 0f, 0f, 0f, 3)
                }
                detector.beginCounting()
                detector.primeHang(checkNotNull(HangReference.from(hold)))
                angle = offset
                move(0.0, 30, loaded = false)
                move(0.0, 30, loaded = false)
                assertTrue(events.isEmpty())
                repeat(4) {
                    move(-24.0, 38)
                    move(0.0, 38)
                    move(0.0, 18, loaded = false)
                }
                move(80.0, 22, loaded = false)
                move(80.0, 40, loaded = false)
            }
            assertEquals(4, trace().events.size, "offset=$offset")
            assertTrue(trace("cycle-axis-return-family-v31").events.isEmpty(), "offset=$offset")
        }
    }

    @Test fun normalReturnKeepsItsTimeAfterAStillPauseAtTheTop() {
        fun trace(version: String? = null) = Trace(version = version).apply {
            move(0.0, 30, loaded = false)
            repeat(3) {
                move(32.0, 40)
                move(32.0, 35, loaded = false)
                move(0.0, 40)
                move(0.0, 15, loaded = false)
            }
        }.events
        val previous = trace("cycle-axis-return-family-v29")
        assertEquals(3, previous.size)
        assertEquals(previous, trace())
    }

    @Test fun smoothSwingWithVerticalBobDoesNotCountOrHoldTheSetOpen() {
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("pull_up"))
        val still = List(60) { i -> SensorSample(i * 20_000_000L, 9.81f, 0f, 0f, 0f, 0f, 0f, 3) }
        val reference = checkNotNull(HangReference.from(still))
        detector.primeHang(checkNotNull(HangReference.decode(reference.encode())))
        val gate = SetEndGate()
        gate.rep(still.last().timestampNs)
        val omega = 2 * PI * .59
        repeat(300) { i ->
            val t = (i + 60) * 20_000_000L
            val phase = omega * i * .02
            val angle = Math.toRadians(12.0) * sin(phase)
            val magnitude = 9.81 + .06 * omega * omega * sin(phase)
            val sample = SensorSample(t, (magnitude * cos(angle)).toFloat(), (magnitude * sin(angle)).toFloat(),
                0f, 0f, 0f, (-Math.toRadians(12.0) * omega * cos(phase)).toFloat(), 3)
            assertNull(detector.add(sample))
            if (i == 49) assertTrue(gate.shouldEnd(t, detector.candidateStartNs, detector.maximumCycleNs,
                SetEndGate.TARGET_HIT_WAIT_NS, detector.lastMotionNs))
        }
    }

    @Test fun snapshotScopeAndPhoneReplay() {
        for (id in listOf("pull_up", "weighted_pull_up", "assisted_pull_up", "chin_up", "assisted_chin_up", "neutral_grip_pull_up")) {
            assertEquals("cycle-axis-return-family-v35", ExerciseTrackingProfiles.resolve(id).id, id)
        }
        val p = ExerciseTrackingProfiles.resolve("pull_up")
        val current = TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(p))
        val v20 = TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(p.copy(id = "cycle-axis-return-family-v20")))
        val old = TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(p.copy(id = "cycle-axis-return-family-v15")))
        val doc = SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/pullup-20261103-170950.kcs")))
        val now = PhoneRepAnalyzer.analyze(doc, current).events
        val frozen20 = PhoneRepAnalyzer.analyze(doc, v20).events
        val samples = doc.records.map(SensorRecordQuality::forCounting)
        val reference = checkNotNull(HangReference.from(samples.take(15)))
        val restored = ProfiledMotionRepDetector(current)
        restored.primeHang(checkNotNull(HangReference.decode(reference.encode())))
        val replay = PhoneRepAnalyzer.analyze(doc, current, hangReference = reference).events
        assertEquals(samples.mapNotNull { restored.add(it)?.endTimestampNs }, replay.map { it.endTimestampNs })
        val before = PhoneRepAnalyzer.analyze(doc, old).events
        assertEquals(10, before.size)
        assertEquals(10, frozen20.size)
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
