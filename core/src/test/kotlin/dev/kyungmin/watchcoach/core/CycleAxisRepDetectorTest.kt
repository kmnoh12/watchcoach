package dev.kyungmin.watchcoach.core

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

class CycleAxisRepDetectorTest {
    private fun obliqueSet(reps: Int, periodS: Double, amplitude: Double, hz: Int = 50): List<SensorSample> {
        val axis = doubleArrayOf(0.40, 0.70, -0.59)
        val total = reps * periodS + 3.0
        return (0 until (total * hz).toInt()).map { i ->
            val t = i.toDouble() / hz
            val wave = if (t < reps * periodS) amplitude * sin(2 * PI * t / periodS) else 0.0
            SensorSample(1_000_000_000L + (t * 1e9).toLong(), 0f, 0f, 9.8f,
                (wave * axis[0]).toFloat(), (wave * axis[1]).toFloat(), (wave * axis[2]).toFloat(), 3)
        }
    }

    private fun obliqueAcceleration(reps: Int, periodS: Double, amplitude: Double, hz: Int = 50): List<SensorSample> {
        val axis = doubleArrayOf(0.40, 0.70, -0.59)
        val total = reps * periodS + 3.0
        return (0 until (total * hz).toInt()).map { i ->
            val t = i.toDouble() / hz
            val wave = if (t < reps * periodS) amplitude * sin(2 * PI * t / periodS) else 0.0
            SensorSample(1_000_000_000L + (t * 1e9).toLong(), (wave * axis[0]).toFloat(), (wave * axis[1]).toFloat(),
                (9.8 + wave * axis[2]).toFloat(), 0f, 0f, 0f, 3)
        }
    }

    /** The app requires a still wrist before counting starts, so a realistic set opens with a quiet stretch. */
    private fun withLeadingStill(samples: List<SensorSample>, seconds: Double, hz: Int = 50): List<SensorSample> {
        val still = (0 until (seconds * hz).toInt()).map { SensorSample(1_000_000_000L + it * (1e9 / hz).toLong(), 0f, 0f, 9.8f, 0f, 0f, 0f, 3) }
        val shift = seconds * 1e9.toLong()
        return still + samples.map { it.copy(timestampNs = it.timestampNs + shift.toLong()) }
    }

    private fun count(profileId: String, samples: List<SensorSample>): Int {
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(profileId))
        detector.beginCounting()
        return samples.count { detector.add(it) != null } + detector.finishAll().size
    }

    @Test
    fun obliqueRowingAxisIsCountedWithoutAFixedSensorAxis() {
        assertEquals(10, count("cable_seated_row", obliqueSet(10, 2.3, 0.8)))
    }

    @Test
    fun aMotionlessWristCountsNothing() {
        assertEquals(0, count("cable_seated_row", obliqueSet(0, 2.3, 0.8)))
    }

    @Test
    fun tinyRegularMotionIsNotARow() {
        assertEquals(0, count("cable_seated_row", obliqueSet(10, 2.3, 0.03)))
        assertEquals(0, count("cable_seated_row", obliqueSet(10, 2.3, 0.2)))
        assertEquals(0, count("cable_seated_row", obliqueAcceleration(10, 2.3, 0.03)))
        assertEquals(0, count("cable_seated_row", obliqueAcceleration(10, 2.3, 0.22)))
    }

    @Test
    fun sensorNoiseAloneCountsNothing() {
        val random = kotlin.random.Random(7)
        val noise = (0 until 1250).map { i ->
            fun n(scale: Double) = ((random.nextDouble() - 0.5) * 2 * scale).toFloat()
            SensorSample(1_000_000_000L + i * 20_000_000L, n(0.02), n(0.02), 9.8f + n(0.02), n(0.002), n(0.002), n(0.002), 3)
        }
        assertEquals(0, count("cable_seated_row", noise))
    }

    @Test
    fun aRealSizedRowStrokeIsStillCountedFromGyroOrAcceleration() {
        assertEquals(10, count("cable_seated_row", obliqueSet(10, 2.3, 0.83)))
        // Return counting needs the still lead-in every workout set has to tell the pull from the return on this weak signal.
        assertEquals(10, count("cable_seated_row", withLeadingStill(obliqueAcceleration(10, 2.3, 3.4), 0.5)))
    }

    @Test
    fun everyRepIsReportedShortlyAfterItsPeakStartingWithTheFirst() {
        val samples = withLeadingStill(obliqueSet(10, 2.3, 0.8), 2.0)
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("cable_seated_row"))
        detector.beginCounting()
        val delays = mutableListOf<Double>()
        samples.forEach { sample ->
            detector.add(sample)?.let { delays += (sample.timestampNs - it.endTimestampNs) / 1e9 }
        }
        assertEquals(10, delays.size + detector.finishAll().size)
        assertTrue(delays.size >= 9, "reps must be reported while the set runs, not at its end: ${delays.size}")
        assertTrue(delays.all { it in 0.0..0.7 }, "each rep is reported within 0.7 s of its peak: $delays")
    }

    // Rotate gravity with the wrist about the same Y/Z axis as the gyro.
    private fun overheadSwing(reps: Int): List<SensorSample> = (0..reps * 70).map { i ->
        val phase = i * 2 * PI / 70
        val angle = 0.55 * (1 - cos(phase))
        val rate = 0.55 * 2 * PI / 1.4 * sin(phase)
        SensorSample(1_000_000_000L + i * 20_000_000L,
            (6.93 * sin(angle)).toFloat(), (4.9 * (1 + cos(angle))).toFloat(), (4.9 * (1 - cos(angle))).toFloat(),
            0f, (rate * 0.707).toFloat(), (rate * 0.707).toFloat(), 3)
    }

    @Test
    fun fastExtensionsReportTheFirstReversalBeforeTheNextRep() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_triceps_extension")
        val samples = overheadSwing(5)
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting()
        val reports = samples.mapNotNull { sample ->
            detector.add(sample)?.let {
                assertEquals(0L, it.cueDelayMs)
                sample.timestampNs - samples.first().timestampNs
            }
        }
        assertEquals(5, reports.size)
        reports.forEachIndexed { index, time ->
            val top = (index + 1) * 1_400_000_000L
            assertTrue(time in (top - 100_000_000L)..top, reports.toString())
        }

        // A stand-alone lift has no preceding descent and starts outside the bent pose.
        val lift = ProfiledMotionRepDetector(profile)
        lift.beginCounting()
        val oneWay = samples.subList(35, 71).map { it.copy(accelerationZ = 4f) }
        assertTrue(oneWay.none { lift.add(it) != null })
        assertEquals(null, lift.finish())

        // Moving forward from the top can repeat the gyro swing without returning overhead.
        val putDown = overheadSwing(1).drop(1).map {
            it.copy(timestampNs = it.timestampNs + 7_000_000_000L, accelerationY = 2f)
        }
        assertTrue(putDown.none { detector.add(it) != null })
        assertEquals(null, detector.finish())
    }

    @Test
    fun extensionsCountTheSameOnTheRightWrist() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_triceps_extension")
        fun ends(samples: List<SensorSample>, handwardX: Int): List<Long> {
            val detector = ProfiledMotionRepDetector(profile, handwardX)
            detector.beginCounting()
            return samples.mapNotNull { detector.add(it)?.endTimestampNs }
        }
        val left = overheadSwing(5)
        val right = left.map { it.copy(accelerationX = -it.accelerationX, gyroscopeY = -it.gyroscopeY, gyroscopeZ = -it.gyroscopeZ) }
        assertEquals(5, ends(left, 1).size)
        assertEquals(ends(left, 1), ends(right, ForearmAxis.handwardX("RIGHT", false)))
    }

    @Test
    fun extensionsKeepTheOverheadReturnWhenTheWristIsUnset() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_triceps_extension")
        val left = overheadSwing(5)
        val right = left.map { it.copy(accelerationX = -it.accelerationX, gyroscopeY = -it.gyroscopeY, gyroscopeZ = -it.gyroscopeZ) }

        fun events(samples: List<SensorSample>, sideKnown: Boolean): List<ProfiledMotionRepEvent> {
            val detector = ProfiledMotionRepDetector(profile, forearmSideKnown = sideKnown)
            detector.beginCounting()
            return samples.mapNotNull(detector::add)
        }

        val expected = events(left, sideKnown = true)
        assertEquals(5, expected.size)
        for (samples in listOf(left, right)) {
            assertEquals(expected, events(samples, sideKnown = false))
            val document = SensorCaptureDocument(2, 50.0, samples.map(::SensorCaptureRecord))
            assertEquals(expected.map { it.endTimestampNs },
                PhoneRepAnalyzer.analyze(document, profile, forearmSideKnown = false).events.map { it.endTimestampNs })
        }
    }

    @Test
    fun extensionsCountTheSameWithTheWatchWornHalfATurnAround() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_triceps_extension")
        val left = overheadSwing(5)
        val right = left.map { it.copy(accelerationX = -it.accelerationX, gyroscopeY = -it.gyroscopeY, gyroscopeZ = -it.gyroscopeZ) }
        for ((side, samples) in listOf("LEFT" to left, "RIGHT" to right)) {
            val wearing = "owner:$side:OUTSIDE"
            fun ends(worn: List<SensorSample>, halfTurn: Boolean): List<Long> {
                val handwardX = ForearmAxis.handwardX(side, halfTurn)
                val upY = ForearmAxis.displayUpY(wearing, handwardX)
                assertEquals(if (halfTurn) -1 else 1, upY)
                val detector = ProfiledMotionRepDetector(profile, handwardX, displayUpY = upY)
                detector.beginCounting()
                val live = worn.mapNotNull { detector.add(it)?.endTimestampNs }
                val document = SensorCaptureDocument(2, 50.0, worn.map(::SensorCaptureRecord))
                assertEquals(live, PhoneRepAnalyzer.analyze(document, profile, live.size, handwardX, displayUpY = upY).events.map { it.endTimestampNs })
                return live
            }
            val turned = samples.map { it.copy(accelerationX = -it.accelerationX, accelerationY = -it.accelerationY,
                gyroscopeX = -it.gyroscopeX, gyroscopeY = -it.gyroscopeY) }
            assertEquals(5, ends(samples, false).size)
            assertEquals(ends(samples, false), ends(turned, true))
        }
        assertEquals(1, ForearmAxis.displayUpY(null, ForearmAxis.DEFAULT_HANDWARD_X))
    }

    @Test
    fun extensionFinishOnlyClosesACompletedReturnOnce() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_triceps_extension")
        val detector = ProfiledMotionRepDetector(profile)
        val samples = overheadSwing(1)
        detector.beginCounting()
        assertTrue(samples.take(50).none { detector.add(it) != null })
        assertEquals(null, detector.finish())
        detector.beginCounting()
        assertTrue(samples.take(65).none { detector.add(it) != null })
        assertEquals(samples[64].timestampNs, detector.finish()?.endTimestampNs)
        assertEquals(null, detector.finish())
    }

    @Test
    fun theFirstRepIsNotDelayedUntilThreePeaksExist() {
        val samples = withLeadingStill(obliqueSet(10, 2.3, 0.8), 2.0)
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("cable_seated_row"))
        detector.beginCounting()
        val firstReportedAt = samples.firstOrNull { detector.add(it) != null }
        val startNs = samples.first().timestampNs
        assertTrue(firstReportedAt != null && firstReportedAt.timestampNs - startNs < 4_500_000_000L + 0L,
            "first rep must be reported before the second rep finishes")
    }

    @Test
    fun theTwoLobesOfOneFirstRepAreNotCountedTwice() {
        val axis = doubleArrayOf(0.40, 0.70, -0.59)
        val hz = 50
        // A first rep whose pull and return lobes are one second apart, then regular 2.3 s reps.
        val peaksAt = listOf(1.0, 2.0) + (0 until 9).map { 4.3 + it * 2.3 }
        val samples = (0 until 28 * hz).map { i ->
            val t = i.toDouble() / hz
            val wave = peaksAt.sumOf { 0.8 * kotlin.math.exp(-((t - it) * (t - it)) / (2 * 0.12 * 0.12)) }
            SensorSample(1_000_000_000L + (t * 1e9).toLong(), 0f, 0f, 9.8f,
                (wave * axis[0]).toFloat(), (wave * axis[1]).toFloat(), (wave * axis[2]).toFloat(), 3)
        }
        assertEquals(10, count("cable_seated_row", samples))
    }

    @Test
    fun dumbbellRowKeepsCountingAfterAnOffsetDuringPreparation() {
        val samples = mutableListOf<SensorSample>()
        fun add(ax: Double) {
            samples += SensorSample((samples.size + 1) * 20_000_000L, ax.toFloat(), 0f, 9.80665f, 0f, 0f, 0f, 3)
        }
        repeat(50) { add(2.0) }
        repeat(8) {
            for (i in 0 until 50) add(-3.2 * sin(2 * PI * i / 50))
            for (i in 0 until 50) add(3.2 * sin(2 * PI * i / 50))
            repeat(10) { add(0.0) }
        }
        repeat(60) { add(0.0) }
        val profile = ExerciseTrackingProfiles.resolve("one_arm_dumbbell_row")
        fun replay(p: ExerciseTrackingProfile): Int {
            val detector = ProfiledMotionRepDetector(p)
            detector.beginCounting()
            detector.prime(samples.take(50))
            return samples.drop(50).count { detector.add(it) != null } + detector.finishAll().size
        }
        assertEquals(5, replay(profile.copy(id = "cycle-axis-return-family-v15")))
        assertEquals(8, replay(profile))
    }

    @Test
    fun rowsLateralRaisesAndTricepsUseTheCycleAxisEngine() {
        for (id in listOf("seated_row", "cable_seated_row", "barbell_row", "one_arm_dumbbell_row", "lying_tbar_row",
            "dumbbell_lateral_raise", "one_arm_cable_lateral", "dumbbell_triceps_extension", "pull_up",
            "chin_up", "one_arm_cable_row", "machine_lateral_raise", "conventional_deadlift", "goblet_squat", "crunch",
            "incline_push_up")) {
            val profile = ExerciseTrackingProfiles.resolve(id)
            assertEquals(MotionFamily.CYCLE_AXIS_RETURN, profile.family, id)
            val version = when (id) {
                "pull_up", "chin_up" -> 35
                "goblet_squat" -> 16
                "lying_tbar_row" -> 17
                "incline_push_up" -> 24
                "dumbbell_lateral_raise" -> 43
                "one_arm_cable_lateral" -> 40
                "machine_lateral_raise" -> 33
                "seated_row", "cable_seated_row" -> 45
                "one_arm_dumbbell_row" -> 36
                "dumbbell_triceps_extension" -> 42
                else -> 15
            }
            assertEquals("cycle-axis-return-family-v$version", profile.id, id)
        }
        assertEquals(MotionFamily.PULL_RETURN, ExerciseTrackingProfiles.resolve("lat_pull_down").family)
    }

    /** 2026-12-27 one_arm_cable_lateral set0 & set3: wrist axis near the orthogonal plane of [1, 0.7, 0.3] flipped 180° mid-set. */
    @Test
    fun aSlightWristDriftAcrossTheSeedPlaneDoesNotFlipRaisePhaseMidSet() {
        for (exId in listOf("one_arm_cable_lateral", "dumbbell_lateral_raise")) {
            val profile = ExerciseTrackingProfiles.resolve(exId)
            val oldId = if (exId == "one_arm_cable_lateral") "cycle-axis-return-family-v33" else "cycle-axis-return-family-v32"
            val liftPeaks = mutableListOf<Long>()
            val returnPeaks = mutableListOf<Long>()
            val samples = mutableListOf<SensorSample>()
            var t = 1_000_000_000L
            fun addSample(rate: Double, axis: DoubleArray) {
                samples += SensorSample(t, 0f, 0f, 9.80665f,
                    (rate * axis[0]).toFloat(), (rate * axis[1]).toFloat(), (rate * axis[2]).toFloat(), 3)
                t += 20_000_000L
            }
            val a1 = doubleArrayOf(-0.48, 0.84, -0.24) // dot([1, 0.7, 0.3]) = +0.036
            val a2 = doubleArrayOf(-0.56, 0.79, -0.25) // dot([1, 0.7, 0.3]) = -0.082
            repeat(60) { addSample(0.0, a1) }
            val primeCount = samples.size
            repeat(18) { rep ->
                val frac = (rep - 5).coerceIn(0, 8) / 8.0
                val raw = DoubleArray(3) { c -> a1[c] * (1.0 - frac) + a2[c] * frac }
                val norm = kotlin.math.sqrt(raw.sumOf { it * it })
                val axis = DoubleArray(3) { raw[it] / norm }
                val liftStart = t
                for (i in 0 until 55) addSample(3.2 * sin(PI * i / 55), axis)
                liftPeaks += liftStart + 27 * 20_000_000L
                val retStart = t
                for (i in 0 until 65) addSample(-1.8 * sin(PI * i / 65), axis)
                returnPeaks += retStart + 32 * 20_000_000L
                repeat(15) { addSample(0.0, axis) }
            }
            repeat(80) { addSample(0.0, a2) }

            fun run(p: ExerciseTrackingProfile): List<ProfiledMotionRepEvent> {
                val det = ProfiledMotionRepDetector(p).apply { beginCounting() }
                det.prime(samples.take(primeCount))
                return samples.drop(primeCount).mapNotNull(det::add)
            }

            val oldEvents = run(profile.copy(id = oldId))
            val newEvents = run(profile)
            fun liftCount(events: List<ProfiledMotionRepEvent>) = events.count { e ->
                liftPeaks.minOf { abs(it - e.endTimestampNs) } < returnPeaks.minOf { abs(it - e.endTimestampNs) }
            }
            assertTrue(liftCount(oldEvents) > 0, "$exId ($oldId) baseline should flip onto lift peaks when crossing seed plane")
            assertEquals(18, newEvents.size, "$exId must count all 18 reps")
            assertEquals(0, liftCount(newEvents), "$exId must keep every rep on the return lobe across the axis drift")
        }
    }

    @Test
    fun aFrozenPullReturnRecordingOfTheSameExerciseStillDecodes() {
        val recorded = "1|cable_seated_row|pull-return-family-v4|WRIST_IMU_CAUTION|COMBINED_MOTION|500|6000|650|0.0|0.15|" +
            "케이블 시티드 로우 · 당김-복귀 공통 측정|B_AUTO_COUNT_LIMITED_METRICS|AUTO_LIMITED_METRICS|PULL_RETURN|0.14|0.07|120|2200|0.0|||0.0|"
        val decoded = TrackingProfileSnapshot.decode(recorded)
        assertEquals(MotionFamily.PULL_RETURN, decoded.family)
        assertEquals("pull-return-family-v4", decoded.id)
    }

    @Test
    fun `replay on labelled MM-Fit rows lateral raises and triceps`() {
        val configured = System.getenv("WATCHCOACH_MMFIT_DIR")
        assumeTrue(!configured.isNullOrBlank(), "MM-Fit dataset not configured; accuracy replay not run")
        val dir = File(requireNotNull(configured))
        val ids = mapOf("dumbbell_rows" to "one_arm_dumbbell_row", "lateral_shoulder_raises" to "dumbbell_lateral_raise",
            "tricep_extensions" to "dumbbell_triceps_extension")
        val errors = ids.keys.associateWith { mutableListOf<Int>() }
        dir.listFiles { f -> f.name.matches(Regex("w\\d+\\.csv")) }!!.sorted().forEach { csv ->
            val samples = CurrentDetectorReplay.readSamples(csv)
            File(dir, csv.nameWithoutExtension + "_labels.csv").useLines { lines ->
                lines.drop(1).forEach { line ->
                    val p = line.split(',')
                    val start = p[0].toLong(); val end = p[1].toLong(); val expected = p[2].toInt()
                    val id = ids[p[3]] ?: return@forEach
                    val window = samples.filter { it.timestampNs in (start - 1_000_000_000L)..(end + 2_000_000_000L) }
                    if (window.size < 40) return@forEach
                    val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(id))
                    detector.beginCounting()
                    val events = buildList { window.forEach { detector.add(it)?.let(::add) }; addAll(detector.finishAll()) }
                    errors.getValue(p[3]) += events.count { it.endTimestampNs in start..(end + 2_000_000_000L) } - expected
                }
            }
        }
        errors.forEach { (exercise, list) ->
            val within1 = list.count { abs(it) <= 1 } * 100.0 / list.size
            println("cycle-axis replay $exercise: ${list.size} sets, exact ${list.count { it == 0 } * 100 / list.size}%, within1 ${"%.0f".format(within1)}%")
            assertTrue(within1 >= 80.0, "$exercise within-one rate $within1")
        }
    }
}
