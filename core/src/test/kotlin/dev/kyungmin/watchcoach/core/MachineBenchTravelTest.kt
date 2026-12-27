package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MachineBenchTravelTest {
    // Independent straight rail. Position u - sin(2πu)/2π has zero velocity and
    // acceleration at each endpoint. Express both gravity and travel in the rotating watch.
    private fun rail(halfSteps: Int, wristPitch: Double, reps: Int, travel: Double = .32, slope: Double = 70.0): List<SensorSample> {
        val halfSeconds = halfSteps * .02
        val railAngle = Math.toRadians(slope)
        return (-150 until 2 * halfSteps * reps + 150).map { i ->
            val moving = i in 0 until 2 * halfSteps * reps
            val back = moving && (i / halfSteps) % 2 == 1
            val phase = if (moving) (i % halfSteps).toDouble() / halfSteps else 0.0
            val u = if (back) 1 - phase else phase
            val angle = Math.toRadians(wristPitch)
            val theta = angle * (u - sin(2 * PI * u) / (2 * PI))
            val omega = angle * (1 - cos(2 * PI * u)) / halfSeconds * (if (back) -1 else 1)
            val accel = travel * 2 * PI * sin(2 * PI * u) / (halfSeconds * halfSeconds)
            val x = cos(railAngle) * accel
            val z = sin(railAngle) * accel + 9.80665
            SensorSample((i + 151) * 20_000_000L, (cos(theta) * x - sin(theta) * z).toFloat(), 0f,
                (sin(theta) * x + cos(theta) * z).toFloat(), 0f, omega.toFloat(), 0f, 3)
        }
    }

    private fun replay(samples: List<SensorSample>, version: Int? = null, prep: Int = 150,
        exercise: String = "flat_machine_bench_press", algorithmId: String? = null): List<Long> {
        val p = ExerciseTrackingProfiles.resolve(exercise).let { if (algorithmId == null) it else it.copy(id = algorithmId) }
        val d = ProfiledMotionRepDetector(if (version == null) p else TrackingProfileSnapshot.decode(
            TrackingProfileSnapshot.encode(p.copy(id = p.family.sharedAlgorithmId.substringBeforeLast('v') + "v$version"))))
        d.beginCounting(); if (prep > 0) d.prime(samples.take(prep))
        val events = samples.drop(prep).mapNotNull { s ->
            val event = d.add(s)
            assertFalse(d.rackSettled, "no contact on this rail")
            event?.let {
                assertTrue(it.startTimestampNs < it.turnaroundTimestampNs && it.turnaroundTimestampNs < it.endTimestampNs)
                s.timestampNs // When the caller actually receives this rep, not a backdated event end.
            }
        }
        assertTrue(d.finishAll().isEmpty(), "no extra rep in the stationary tail")
        return events
    }

    @Test fun continuousShorterPressesAreNotSeparateOneWayPlacements() {
        val halfSteps = 65
        for (pitch in listOf(-7.0, 7.0)) {
            val samples = rail(halfSteps, pitch, 12)
            assertEquals(1, replay(samples, version = 1).size, "reproduce frozen v1 pitch=$pitch")
            val current = replay(samples)
            assertEquals(12, current.size, "full press/returns, including past ten; pitch=$pitch")
            current.forEachIndexed { i, emitted ->
                val turn = samples[150 + (2 * i + 1) * halfSteps].timestampNs
                val end = samples[150 + (2 * i + 2) * halfSteps].timestampNs
                assertTrue(emitted in turn..(end + 250_000_000L), "rail rep ${i + 1}, pitch=$pitch: $emitted outside return window")
            }
        }
    }

    @Test fun firstPressAndReturnAreNotPairedWithTheFollowingPress() {
        val half = 65
        val samples = rail(half, -15.0, 12, travel = .368, slope = 30.0)
        val old = replay(samples, version = 2)
        assertEquals(12, old.size)
        assertTrue(old.first() > samples[150 + 2 * half].timestampNs + 250_000_000L)
        val current = replay(samples)
        assertEquals(12, current.size)
        // Machine bench v1 averages gravity over the first 0.2 s instead of taking v3's quiet start: same reps, released
        // at most one sample apart.
        val previous = replay(samples, algorithmId = "machine-bench-press-v3")
        replay(samples, version = 3).also { v3 -> assertEquals(v3.size, previous.size)
            v3.zip(previous).forEach { (a, b) -> assertTrue(abs(a - b) <= 20_000_000L, "flat machine bench keeps its quiet start") } }
        replay(samples, prep = 0).also { live -> assertEquals(current.size, live.size)
            live.zip(current).forEach { (a, b) -> assertTrue(abs(a - b) <= 20_000_000L, "a quiet start delivered live also establishes gravity") } }
        current.forEachIndexed { i, emitted ->
            val turn = samples[150 + (2 * i + 1) * half].timestampNs
            val end = samples[150 + (2 * i + 2) * half].timestampNs
            assertTrue(emitted in turn..(end + 250_000_000L), "rep ${i + 1} emitted ${(emitted - end) / 1_000_000} ms from return")
        }
    }

    @Test fun restartedPreparationDoesNotBlendAnOldWristPoseIntoGravity() {
        val samples = rail(65, -15.0, 6, travel = .368, slope = 30.0)
        // The last 1.5 seconds are a complete new quiet pose after a gap or a bad sample.
        val last = samples.drop(75)
        val expected = replay(last, prep = 75)
        assertEquals(6, expected.size)
        val other = samples.take(75).map { it.copy(accelerationX = 9.80665f, accelerationZ = 0f) }
        val gap = other + last.map { it.copy(timestampNs = it.timestampNs + 600_000_000L) }
        assertEquals(expected.map { it + 600_000_000L }, replay(gap))
        val bad = other.dropLast(1) + other.last().copy(sensorAccuracy = 0) + last
        assertEquals(expected, replay(bad))
        val moving = samples.drop(150 + 32)
        assertEquals(replay(moving, version = 2, prep = 0), replay(moving, version = 6, prep = 0), "no invented opening pose mid-stroke")
        // Machine-bench v1 takes gravity from the first counted sample, so a set picked up mid-press keeps its phase:
        // the five complete reps each count in their own lowering, the cut-off first one does not. Saved v2-v6 count
        // six, each one 0.7 s into the following press.
        val current = replay(moving, prep = 0)
        assertEquals(5, current.size)
        current.forEachIndexed { i, emitted ->
            val turn = samples[150 + (2 * (i + 1) + 1) * 65].timestampNs
            val end = samples[150 + (2 * (i + 1) + 2) * 65].timestampNs
            assertTrue(emitted in turn..end, "mid-stroke start, rep ${i + 2} emitted outside its lowering")
        }
    }

    @Test fun rotatingMachineChestPressCountsEachReturnNotTheNextPush() {
        val half = 65
        val reps = 12
        for (pitch in listOf(-60.0, 60.0)) {
            val samples = rail(half, pitch, reps, travel = .36, slope = 30.0)
            for (exercise in listOf("chest_press", "machine_chest_press_plate", "incline_machine_chest_press_pin",
                "incline_machine_chest_press_plate", "decline_machine_chest_press")) {
                val old = replay(samples, version = 4, exercise = exercise)
                assertEquals(reps, old.size)
                assertTrue(old.first() > samples[150 + 2 * half].timestampNs + 250_000_000L)
                val current = replay(samples, exercise = exercise)
                assertEquals(reps, current.size, exercise)
                current.forEachIndexed { i, emitted ->
                    val turn = samples[150 + (2 * i + 1) * half].timestampNs
                    val end = samples[150 + (2 * i + 2) * half].timestampNs
                    assertTrue(emitted in turn..(end + 250_000_000L),
                        "$exercise rep ${i + 1} emitted ${(emitted - end) / 1_000_000} ms from return")
                }
            }
        }
    }

    @Test fun preparedBenchesCountEachReturnEvenWhenTheWristTilts() {
        val half = 65
        val reps = 12
        val exercises = listOf("smith_flat_bench_press", "smith_close_grip_bench_press",
            "smith_decline_close_grip_bench_press", "incline_dumbbell_bench_press",
            "single_arm_dumbbell_bench_press", "guillotine_press")
        for (pitch in listOf(-60.0, 60.0)) {
            val samples = rail(half, pitch, reps, travel = .36, slope = 30.0)
            for (exercise in exercises) {
                val events = replay(samples, exercise = exercise)
                assertEquals(reps, events.size, exercise)
                events.forEachIndexed { index, emitted ->
                    val turn = samples[150 + (2 * index + 1) * half].timestampNs
                    val end = samples[150 + (2 * index + 2) * half].timestampNs
                    assertTrue(emitted in turn..end + 250_000_000L, "$exercise missed the return of rep ${index + 1}")
                }
            }
        }
        val samples = rail(half, -60.0, reps, travel = .36, slope = 30.0)
        val previous = replay(samples, version = 3, exercise = "smith_flat_bench_press")
        assertEquals(reps, previous.size)
        assertTrue(previous.first() > samples[150 + 2 * half].timestampNs + 250_000_000L)
    }

    @Test fun benchPreparationIsRequiredAndRotationAloneIsInsufficient() {
        val exercise = "smith_flat_bench_press"
        val samples = rail(65, -60.0, 6, travel = .36, slope = 30.0)
        for (start in listOf(0, 180)) {
            val live = samples.drop(start)
            assertEquals(replay(live, version = 3, prep = 0, exercise = exercise),
                replay(live, prep = 0, exercise = exercise))
        }
        val wristOnly = rail(65, -60.0, 6, travel = 0.0)
        val frozen = wristOnly.map { it.copy(accelerationX = 0f, accelerationZ = 9.80665f) }
        assertTrue(replay(wristOnly, exercise = exercise).isEmpty())
        assertTrue(replay(frozen, exercise = exercise).isEmpty())
    }

    @Test fun machinePressOpeningAccelerationIsNotPartOfTheQuietReference() {
        val half = 65
        val samples = rail(half, -60.0, 6, travel = .36, slope = 30.0).toMutableList()
        // Same valid motion trigger, placed at either edge of the caller's preparation buffer.
        samples[150] = samples[150].copy(accelerationZ = 10.8f)
        for (prep in listOf(150, 151)) {
            val out = replay(samples, prep = prep, exercise = "incline_machine_chest_press_pin")
            assertEquals(6, out.size)
            out.forEachIndexed { i, t ->
                val end = samples[150 + (2 * i + 2) * half].timestampNs
                assertTrue(t in end - half * 20_000_000L..end + 250_000_000L, "prep=$prep, rep=$i, t=$t")
            }
        }
    }

    @Test fun gyroscopeAloneCannotSupplyChestPressTravel() {
        val exercise = "chest_press"
        val samples = rail(65, -60.0, 6, travel = 0.0)
        val frozen = samples.map { it.copy(accelerationX = 0f, accelerationY = 0f, accelerationZ = 9.80665f) }
        fun counts(xs: List<SensorSample>) = replay(xs, exercise = exercise).size
        val noisy = frozen.mapIndexed { i, s -> s.copy(accelerationX = (.04 * sin(i * .19)).toFloat(),
            accelerationY = (.03 * cos(i * .71)).toFloat(), accelerationZ = s.accelerationZ + (.02 * sin(i * .43)).toFloat()) }
        assertEquals(listOf(0, 0, 0), listOf(counts(frozen), counts(noisy), counts(samples)),
            "fixed accelerometer, fixed plus noise, and actual tilt about the sensor without translation")
    }

    @Test fun uncorroboratedGyroCannotPrimeTheNextRealPress() {
        val half = 81
        for (pitch in listOf(-60.0, 60.0)) {
            val samples = rail(half, pitch, 10, travel = .36, slope = 30.0)
            val realStart = 150 + 6 * 2 * half
            val mixed = samples.mapIndexed { i, s -> if (i !in 150 until realStart) s else s.copy(
                accelerationX = (.02 * sin(i * .19)).toFloat(), accelerationY = (.03 * cos(i * .71)).toFloat(),
                accelerationZ = 9.80665f) }
            val out = replay(mixed, exercise = "chest_press")
            assertEquals(4, out.size, "only the last four cycles actually travel; pitch=$pitch")
            out.forEachIndexed { i, t ->
                val turn = samples[realStart + (2 * i + 1) * half].timestampNs
                val end = samples[realStart + (2 * i + 2) * half].timestampNs
                assertTrue(t in turn..end + 250_000_000L, "press $i borrowed unobserved travel or ran late")
            }
        }
    }

    @Test fun onlyTheSamePreparedHoldMayFinishOnLiveSamples() {
        val exercise = "incline_machine_chest_press_pin"
        val rail = rail(65, -60.0, 6, travel = .36, slope = 30.0)
        val quiet = rail.first()
        // The watch retains at most 1.2 s, not a fixed sample count: 60 readings here span 1.186 s.
        val prep = (0 until 60).map { quiet.copy(timestampNs = 1_000_000_000L + it * 20_100_000L) }
        val live = rail.drop(150).map { it.copy(timestampNs = it.timestampNs + prep.last().timestampNs + 20_000_000L - rail[150].timestampNs) }
        val first = live.first().timestampNs
        val expected = replay(rail, exercise = exercise).map { it + first - rail[150].timestampNs }
        assertEquals(6, expected.size)
        assertEquals(expected, replay(prep + live, prep = prep.size, exercise = exercise), "the next quiet sample completes the hold")
    }

    @Test fun brokenOrUnpreparedHoldDoesNotAuthorizeGravityLater() {
        val exercise = "incline_machine_chest_press_pin"
        val samples = rail(65, 60.0, 6, travel = .36, slope = 30.0)
        fun unchanged(xs: List<SensorSample>, prep: Int, why: String) {
            assertEquals(replay(xs, version = 4, prep = prep, exercise = exercise),
                replay(xs, prep = prep, exercise = exercise), why)
        }
        unchanged(samples, 0, "no explicit preparation, even with a long quiet opening")
        unchanged(samples.drop(180), 0, "recording opened mid-stroke")
        val prep = samples.take(60) // 1.18 s, then enough live rest to tempt an incorrect restart.
        val live = samples.drop(60)
        fun seam(s: SensorSample) = unchanged(prep + s + live, prep.size, "interrupted at $s")
        seam(prep.last().copy(timestampNs = prep.last().timestampNs - 5_000_000L))
        seam(live.first().copy(sensorAccuracy = 0))
        seam(live.first().copy(gyroscopeY = 1f))
        unchanged(prep + live.map { it.copy(timestampNs = it.timestampNs + 200_000_000L) }, prep.size, "gap across boundary")
        unchanged(prep + live.map { it.copy(timestampNs = it.timestampNs + 600_000_000L) }, prep.size, "detector reset")
        unchanged(prep.dropLast(1) + prep.last().copy(sensorAccuracy = 0) + live, prep.size, "invalid end of preparation")
        unchanged(prep.take(30) + prep.drop(30).map { it.copy(timestampNs = it.timestampNs + 200_000_000L) } +
            live.map { it.copy(timestampNs = it.timestampNs + 200_000_000L) }, prep.size, "gap inside the preparation buffer")
    }

    @Test fun savedChestPressAndDipDetectorsKeepTheirReleaseTimes() {
        val samples = rail(65, -60.0, 10, travel = .36, slope = 30.0)
        // Release offsets on this independent rail, measured on e0885e5 (before press-family v5).
        fun offsets(id: String, version: Int?) = replay(samples, version, exercise = id)
            .map { (it - samples[150].timestampNs) / 1_000_000L }
        val legacy = (0 until 10).map { 2500L + it * 2600 }
        assertEquals(legacy, offsets("chest_press", 3))
        assertEquals(legacy, offsets("machine_dip", 3))
        assertEquals(listOf(3420L, 6000, 8600, 11200, 13800, 16400, 19000, 21600, 24200, 27160),
            offsets("chest_press", 4))
        val dip = (0 until 8).map { 6500L + it * 2600 }
        assertEquals(dip, offsets("machine_dip", 4))
        assertEquals(dip, offsets("machine_dip", 5))
    }

    // The watch hands over its last 1.2 s of start-gate samples, which allow up to 0.9 rad/s, not a
    // still hold. Rotate the preparation about a horizontal axis: gyro and accelerometer stay consistent.
    private fun wobble(samples: List<SensorSample>, prep: Int = 150, peakGyro: Double = 0.5): List<SensorSample> {
        val f = 1.5
        val amp = peakGyro / (2 * PI * f)
        val ux = 1 / Math.sqrt(2.0); val uy = ux
        return samples.mapIndexed { i, s ->
            if (i >= prep) return@mapIndexed s
            val t = (i - prep) * .02
            val th = amp * sin(2 * PI * f * t)
            val rate = amp * 2 * PI * f * cos(2 * PI * f * t)
            val ax = s.accelerationX.toDouble(); val ay = s.accelerationY.toDouble(); val az = s.accelerationZ.toDouble()
            val c = cos(th); val k = sin(th); val d = (1 - c) * (ux * ax + uy * ay)
            // Rodrigues: v cos + (u x v) sin + u (u.v)(1 - cos), u = (ux, uy, 0).
            val rx = c * ax + k * (uy * az) + d * ux
            val ry = c * ay + k * (-ux * az) + d * uy
            val rz = c * az + k * (ux * ay - uy * ax)
            val jitter = .08 * sin(i * .37)
            s.copy(accelerationX = (rx + jitter).toFloat(), accelerationY = (ry - jitter).toFloat(), accelerationZ = rz.toFloat(),
                gyroscopeX = (s.gyroscopeX - rate * ux).toFloat(), gyroscopeY = (s.gyroscopeY - rate * uy).toFloat())
        }
    }

    @Test fun watchPreparationWithWristWobbleStillSetsThePressDirection() {
        val half = 65
        for ((exercise, pitch) in listOf("flat_machine_bench_press" to -15.0, "flat_machine_bench_press" to -60.0)) {
            val samples = wobble(rail(half, pitch, 12, travel = .368, slope = 30.0))
            val old = replay(samples, version = 4, exercise = exercise)
            assertTrue(old.isEmpty() || old.first() > samples[150 + 2 * half].timestampNs + 250_000_000L,
                "reproduce v4: a wobbling watch hold gives no gravity, so the first press pairs with the next ($exercise)")
            val current = replay(samples, exercise = exercise)
            assertEquals(12, current.size, exercise)
            current.forEachIndexed { i, emitted ->
                val turn = samples[150 + (2 * i + 1) * half].timestampNs
                val end = samples[150 + (2 * i + 2) * half].timestampNs
                assertTrue(emitted in turn..(end + 250_000_000L), "$exercise rep ${i + 1} emitted ${(emitted - end) / 1_000_000} ms from return")
            }
            val still = rail(half, pitch, 12, travel = .368, slope = 30.0)
            // A still hold counts the same reps as v4, each in its own return (v1 averages gravity over the first 0.2 s
            // instead of taking v4's quiet start, so release times may differ slightly).
            val now = replay(still, exercise = exercise)
            assertEquals(replay(still, version = 4, exercise = exercise).size, now.size, exercise)
            now.forEachIndexed { i, emitted ->
                val turn = still[150 + (2 * i + 1) * half].timestampNs
                val end = still[150 + (2 * i + 2) * half].timestampNs
                assertTrue(emitted in turn..(end + 250_000_000L), "$exercise still rep ${i + 1} emitted ${(emitted - end) / 1_000_000} ms from return")
            }
        }
    }

    // Straight moves along a rail (70° default) with a still wrist: each (travel m, steps) leg starts and ends at rest.
    private fun legs(vararg moves: Pair<Double, Int>, slope: Double = 70.0): List<SensorSample> {
        val railAngle = Math.toRadians(slope)
        val accel = ArrayList<Double>()
        repeat(150) { accel.add(0.0) }
        for ((travel, steps) in moves) {
            val seconds = steps * .02
            for (j in 0 until steps) accel.add(travel * 2 * PI * sin(2 * PI * j / steps) / (seconds * seconds))
        }
        repeat(150) { accel.add(0.0) }
        return accel.mapIndexed { i, a ->
            SensorSample((i + 1) * 20_000_000L, (cos(railAngle) * a).toFloat(), 0f, (sin(railAngle) * a + 9.80665).toFloat(),
                0f, 0f, 0f, 3)
        }
    }

    @Test fun handLeavingTheBarAfterTheSetAndAStickingPointAreNotExtraReps() {
        val rep = arrayOf(.36 to 60, -.36 to 62)
        fun ends(moves: List<Pair<Double, Int>>): List<Long> {
            var at = 150; val out = ArrayList<Long>()
            for ((travel, steps) in moves) { at += steps; if (travel < -.2) out.add(at * 20_000_000L) }
            return out
        }
        // Eight reps, then a slow one-way 12 cm lift of the hand off the handles.
        val set = (1..8).flatMap { rep.toList() } + listOf(.12 to 70)
        val samples = wobble(legs(*set.toTypedArray()))
        assertEquals(9, replay(samples, version = 4).size, "reproduce v4: one-way lift after the set counted")
        val current = replay(samples)
        assertEquals(8, current.size)
        ends(set).zip(current).forEach { (end, t) -> assertTrue(t in end - 700_000_000L..end + 250_000_000L, "${t - end}") }
        // Rep 6 sticks: 14 cm, a 0.26 s stop, then 22 cm more, then the full lowering.
        val grind = (1..5).flatMap { rep.toList() } + listOf(.14 to 27, 0.0 to 13, .22 to 50, -.36 to 62) +
            (1..2).flatMap { rep.toList() }
        val g = replay(wobble(legs(*grind.toTypedArray())))
        assertEquals(8, g.size, "a sticking point is one rep")
        ends(grind).zip(g).forEach { (end, t) -> assertTrue(t in end - 700_000_000L..end + 250_000_000L, "${t - end}") }
    }

    @Test fun aLeaningWatchHoldStillCountsEachLoweringNotTheNextPress() {
        // The hand leans on the handles during the watch's hold: 1.2 m/s² of steady side load
        // tilts the averaged gravity by about 7°. The first lowering must not be paired with the next press.
        val rep = arrayOf(.36 to 60, -.36 to 62)
        val clean = legs(*(1..8).flatMap { rep.toList() }.toTypedArray(), slope = 30.0)
        val samples = wobble(clean).mapIndexed { i, s -> if (i >= 150) s else
            s.copy(accelerationX = s.accelerationX + 1.2f, accelerationZ = s.accelerationZ - .073f) }
        fun inReturn(t: Long) = (0 until 8).any { r ->
            t in (150 + 122 * r + 60) * 20_000_000L..(150 + 122 * (r + 1)) * 20_000_000L + 250_000_000L }
        val current = replay(samples)
        assertTrue(current.size >= 7, "${current.size}")
        current.forEach { assertTrue(inReturn(it), "count at ${it / 1_000_000} ms is not in a lowering") }
    }
}
