package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Real flat machine bench sets against sensor truth (work/virtual-watch/s2-round18): a rep is an upward travel of
 * 18-60 cm followed by a 20-60 cm lowering in world-vertical velocity (truth.py). Lowering starts, stops and the
 * moment the next press is under way come from the zero-phase vertical velocity (zp.py), whose stops fall 0.04 s
 * from the bottom-contact jolt where there is one. Captures do not hold the watch's preparation window, so each set
 * is replayed with several rebuilt ones: none, still, wobbling at three amplitudes, and a short window.
 */
class MachineBenchRealSetsTest {
    private class RealSet(val resource: String, val lowStarts: List<Double>, val stops: List<Double>, val unders: List<Double?>)

    private val sets = listOf(
        RealSet("bench-20261202-123352.kcs",
            listOf(1.38, 4.22, 6.84, 9.30, 11.85, 14.27, 16.73, 19.11, 21.53, 23.77, 26.21, 28.55, 30.75, 33.13, 35.46, 38.48),
            listOf(3.20, 5.82, 8.32, 10.90, 13.31, 15.75, 18.15, 20.57, 22.93, 25.31, 27.65, 29.91, 32.15, 34.50, 36.86, 39.62),
            listOf(3.40, 6.06, 8.44, 11.06, 13.55, 15.83, 18.31, 20.67, 23.03, 25.45, 27.79, 30.05, 32.29, 34.64, 37.08, null)),
        RealSet("bench-20261202-124345.kcs",
            listOf(1.84, 5.28, 7.52, 9.67, 11.73, 14.03, 16.29, 18.63),
            listOf(3.20, 6.66, 8.86, 10.93, 13.17, 15.43, 17.71, 19.93),
            listOf(4.58, 6.76, 8.94, 11.01, 13.29, 15.53, 17.83, null)),
        // Saved 12 (watch). v4 and v6 both drop rep 5: a stop jolt 0.34 s after rep 4's release vetoed it as a placement.
        RealSet("bench-20261028-121425.kcs",
            listOf(1.96, 4.27, 6.35, 8.41, 10.42, 12.44, 14.48, 16.65, 18.77, 20.89, 23.07, 25.18),
            listOf(3.38, 5.57, 7.61, 9.61, 11.62, 13.68, 15.82, 17.93, 20.05, 22.23, 24.36, 26.38),
            listOf(3.59, 5.75, 7.73, 9.75, 11.76, 13.78, 15.96, 18.05, 20.17, 22.35, 24.46, null)),
        // Saved 10 (user). With the replay tool's wobble v6 lost the first rep (the press from rest came out at 0.17 of
        // its lowering); with this test's wobble it keeps it: v6 hung on the shape of the preparation window.
        RealSet("bench-20261028-122731.kcs",
            listOf(1.86, 4.07, 6.45, 8.69, 10.90, 13.14, 15.34, 17.75, 20.19, 22.65),
            listOf(3.25, 5.47, 7.79, 10.00, 12.30, 14.50, 16.81, 19.29, 21.77, 23.96),
            listOf(3.37, 5.67, 7.95, 10.18, 12.46, 14.60, 16.95, 19.39, 21.89, null)),
        // Saved 10 (watch). v6 counted the hand leaving the handles after the set (26.9 s).
        RealSet("bench-20261105-122356.kcs",
            listOf(1.92, 4.31, 6.63, 8.94, 11.26, 13.61, 16.01, 18.37, 20.80, 23.04),
            listOf(3.35, 5.71, 8.03, 10.34, 12.66, 15.09, 17.41, 19.79, 22.12, 24.42),
            listOf(3.51, 5.87, 8.19, 10.50, 12.88, 15.23, 17.55, 19.95, 22.22, null)),
        // Saved 12 (watch). Counting from 0.1 s in, v1 first seeded gravity on a noisy sample and lost rep 1.
        RealSet("bench-20261110-162726.kcs",
            listOf(1.56, 4.26, 6.92, 9.48, 12.14, 14.58, 16.99, 19.51, 22.05, 24.73, 27.25, 30.03),
            listOf(3.18, 5.82, 8.42, 11.02, 13.50, 15.95, 18.41, 20.99, 23.57, 26.19, 28.91, 31.33),
            listOf(3.34, 6.02, 8.66, 11.20, 13.68, 16.09, 18.59, 21.17, 23.77, 26.33, 29.05, null)),
    )

    private data class Cue(val emittedS: Double, val delayMs: Long) { val cueS get() = emittedS + delayMs / 1e3 }

    private fun samples(set: RealSet): Pair<Long, List<SensorSample>> {
        val records = SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/${set.resource}"))).records
        // The watch drops the start-trigger sample.
        return records.first().sample.timestampNs to records.drop(1).map(SensorRecordQuality::forCounting)
    }

    /** A rebuilt preparation window ending one sample before counting: still, or rotated about a horizontal axis. */
    private fun prime(first: SensorSample, windowMs: Long, gyroPeak: Double, hz: Double = 1.5): List<SensorSample> {
        val n = (windowMs / 20).toInt()
        val g = doubleArrayOf(first.accelerationX.toDouble(), first.accelerationY.toDouble(), first.accelerationZ.toDouble())
        val e = if (abs(g[0]) < abs(g[1])) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0)
        val c = doubleArrayOf(g[1] * e[2] - g[2] * e[1], g[2] * e[0] - g[0] * e[2], g[0] * e[1] - g[1] * e[0])
        val norm = sqrt(c.sumOf { it * it }); val u = c.map { it / norm }
        val amp = gyroPeak / (2 * PI * hz)
        return (n downTo 1).map { k ->
            val t = -k * 0.02
            val th = amp * sin(2 * PI * hz * t); val rate = amp * 2 * PI * hz * cos(2 * PI * hz * t)
            val co = cos(th); val si = sin(th); val d = (1 - co) * (u[0] * g[0] + u[1] * g[1] + u[2] * g[2])
            val x = DoubleArray(3) { j -> co * g[j] + si * (u[(j + 1) % 3] * g[(j + 2) % 3] - u[(j + 2) % 3] * g[(j + 1) % 3]) + d * u[j] }
            first.copy(timestampNs = first.timestampNs - k * 20_000_000L, accelerationX = x[0].toFloat(), accelerationY = x[1].toFloat(),
                accelerationZ = x[2].toFloat(), gyroscopeX = (-rate * u[0]).toFloat(), gyroscopeY = (-rate * u[1]).toFloat(),
                gyroscopeZ = (-rate * u[2]).toFloat())
        }
    }

    private val primes: Map<String, (SensorSample) -> List<SensorSample>> = mapOf(
        "none" to { _ -> emptyList() },
        "still" to { s -> prime(s, 1_200, 0.0) },
        "wobble 0.2" to { s -> prime(s, 1_200, 0.2) },
        "wobble 0.5" to { s -> prime(s, 1_200, 0.5) },
        "wobble 0.85" to { s -> prime(s, 1_200, 0.85, hz = 3.0) },
        "short 0.6 s" to { s -> prime(s, 600, 0.5) },
    )

    private fun replay(set: RealSet, prime: (SensorSample) -> List<SensorSample>, id: String? = null, skip: Int = 0, exerciseId: String = "flat_machine_bench_press"): List<Cue> {
        val (firstNs, all) = samples(set)
        val counted = all.drop(skip)
        val profile = ExerciseTrackingProfiles.resolve(exerciseId).let { if (id == null) it else it.copy(id = id) }
        val d = ProfiledMotionRepDetector(profile)
        d.beginCounting()
        prime(counted.first()).takeIf { it.isNotEmpty() }?.let(d::prime)
        return counted.mapNotNull { s -> d.add(s)?.let { Cue((s.timestampNs - firstNs) / 1e9, it.cueDelayMs) } }
    }

    @Test fun everyRepCountsOnceInItsOwnLoweringWhateverThePreparation() {
        for (set in sets) for ((name, prime) in primes) {
            val cues = replay(set, prime)
            assertEquals(set.stops.size, cues.size, "${set.resource} $name: ${cues.map { it.emittedS }}")
            cues.forEachIndexed { i, c ->
                assertTrue(c.emittedS in set.lowStarts[i]..(set.stops[i] + 0.25), "${set.resource} $name rep ${i + 1} at ${c.emittedS}")
            }
            assertEquals(replay(set, primes.getValue("none")), cues, "${set.resource}: $name changed the output")
        }
    }

    /**
     * The still-start gate lets counting begin on any sample of a loosely quiet hand. Starting 20-200 ms later (before
     * the first press) must not change the count: gravity first came from one sample, whose ±0.4 m/s^2 noise lay along
     * the travel axis, and 11/10 162726 lost its first rep when counting began 0.1 s later.
     */
    @Test fun aLaterCountingStartCountsTheSameReps() {
        for (set in sets) for (skip in listOf(1, 2, 3, 5, 10)) {
            val cues = replay(set, primes.getValue("none"), skip = skip)
            assertEquals(set.stops.size, cues.size, "${set.resource} +$skip samples: ${cues.map { it.emittedS }}")
            cues.forEachIndexed { i, c ->
                assertTrue(c.emittedS in set.lowStarts[i]..(set.stops[i] + 0.25), "${set.resource} +$skip rep ${i + 1} at ${c.emittedS}")
            }
        }
    }

    @Test fun flatBenchFollowsTheCurrentReturnWithoutChangingTheCount() {
        val oldErrors = mutableListOf<Double>()
        val errors = mutableListOf<Double>()
        for (set in sets) {
            val prime = primes.getValue("none")
            val old = replay(set, prime, "machine-bench-press-v3")
            val current = replay(set, prime)
            assertEquals(replay(set, prime, "machine-bench-press-v4"), current, set.resource)
            assertEquals(old.size, current.size, set.resource)
            val previousError = oldErrors.size
            current.forEachIndexed { i, cue ->
                assertEquals(0L, cue.delayMs)
                val stop = set.stops[i]
                oldErrors += abs(old[i].cueS - stop)
                errors += abs(cue.cueS - stop)
                assertTrue(cue.cueS >= old[i].emittedS, "rep announced before detection")
                set.unders[i]?.let { assertTrue(cue.cueS < it, "${set.resource} rep ${i + 1}: ${cue.cueS} vs $it") }
            }
            val oldTotal = oldErrors.drop(previousError).sum()
            val currentTotal = errors.drop(previousError).sum()
            assertTrue(currentTotal <= oldTotal, "${set.resource}: total cue error $currentTotal vs $oldTotal")
        }
        assertTrue(errors.count { it > 0.10 } < oldErrors.count { it > 0.10 })
        val median = errors.sorted()[errors.size / 2]
        assertTrue(median < oldErrors.sorted()[oldErrors.size / 2] && median < 0.06, "median error $median")
    }

    @Test fun v3CueWaitsAShareOfTheSetsTempoAndNeverReachesTheNextPress() {
        for (set in sets) {
            val cues = replay(set, primes.getValue("none"), "machine-bench-press-v3")
            assertEquals(450L, cues.first().delayMs, "${set.resource}: fixed hold-back before the set has a tempo")
            cues.forEachIndexed { i, c ->
                set.unders[i]?.let { assertTrue(c.cueS < it, "${set.resource} rep ${i + 1}: cue ${c.cueS} inside the next press ($it)") }
                if (i > 0) {
                    val periods = (maxOf(1, i - 2)..i).map { j -> cues[j].emittedS - cues[j - 1].emittedS }.filter { it in 0.65..4.0 }.sorted()
                    val median = if (periods.size % 2 == 1) periods[periods.size / 2] else (periods[periods.size / 2 - 1] + periods[periods.size / 2]) / 2
                    val expected = minOf(190 * median, 500.0)
                    assertTrue(abs(c.delayMs - expected) <= 2.0, "${set.resource} rep ${i + 1}: delay ${c.delayMs} vs ${expected}")
                }
            }
            // Never later than 150 ms past the stop; only a last rep, with no press after it, may reach 250 ms.
            cues.zip(set.stops).forEachIndexed { i, (c, stop) ->
                val limit = if (i == cues.lastIndex) 0.25 else 0.15
                assertTrue(c.cueS - stop <= limit, "${set.resource} rep ${i + 1}: cue ${c.cueS} vs stop $stop")
            }
        }
    }

    @Test fun setupMotionDoesNotCountAndSavedV1RetainsItsCounts() {
        val idle = mapOf("20261024-194754" to 2, "20261028-122034" to 2, "20261028-122334" to 0)
        for ((capture, legacyCount) in idle) {
            val set = RealSet("bench-$capture.kcs", emptyList(), emptyList(), emptyList())
            assertEquals(legacyCount, replay(set, primes.getValue("none"), "machine-bench-press-v1").size, capture)
            for ((name, prime) in primes) {
                assertEquals(emptyList(), replay(set, prime), "$capture $name")
            }
        }
    }

    @Test fun lyingInclineAndDeclineShareTheMachineBenchPath() {
        // Real flat motion is a routing probe. The catalog replays cover the actual incline and decline motions.
        val set = sets.first()
        val prime = primes.getValue("wobble 0.5")
        val expected = replay(set, prime, "machine-bench-press-v3")
        for (id in listOf("incline_machine_bench_press_plate", "decline_machine_bench_press_plate")) {
            // Same counts and releases; only the flat bench, which has recordings, was retuned on 2026-12-13.
            assertEquals(expected.map { it.emittedS }, replay(set, prime, exerciseId = id).map { it.emittedS }, id)
            assertEquals("machine-bench-press-v2", ExerciseTrackingProfiles.resolve(id).id)
        }
    }

    @Test fun machineBenchHasItsOwnIdAndOtherPressesKeepTheirAssignedIds() {
        val machine = ExerciseTrackingProfiles.resolve("flat_machine_bench_press")
        assertEquals("machine-bench-press-v5", machine.id)
        assertEquals(machine, TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(machine)))
        for (id in listOf("flat_bench", "smith_flat_bench_press", "incline_bench")) {
            assertEquals(ProfiledMotionRepDetector.SLOW_BENCH_RETURN, ExerciseTrackingProfiles.resolve(id).id, id)
        }
        assertEquals(MotionFamily.TRANSLATION_PRESS_RETURN.sharedAlgorithmId,
            ExerciseTrackingProfiles.resolve("dumbbell_bench").id)
        for (id in listOf("incline_machine_chest_press_plate", "incline_machine_chest_press_pin", "decline_machine_chest_press")) {
            assertEquals(MotionFamily.PRESS_RETURN.sharedAlgorithmId, ExerciseTrackingProfiles.resolve(id).id, id)
        }
    }

    @Test fun theFirstLoweringSurvivesAnEarlierSetupLobe() {
        // Recorded 11/10 16:24:47. Independently integrated vertical velocity gives 12
        // full rise/lowering pairs. Starting at sample 10 (0.20 s) makes v2 lose the first.
        val set = RealSet("bench-20261110-162447.kcs",
            listOf(3.102, 5.402, 7.841, 10.281, 12.761, 15.198, 17.597, 19.976, 22.497, 24.916, 27.433, 29.814),
            listOf(4.421, 6.802, 9.262, 11.701, 14.160, 16.577, 18.977, 21.417, 23.896, 26.414, 28.813, 30.913),
            listOf(4.561, 6.902, 9.381, 11.841, 14.259, 16.677, 19.116, 21.557, 24.056, 26.534, 28.913, null))
        val noPrime = primes.getValue("none")
        assertEquals(11, replay(set, noPrime, "machine-bench-press-v2", skip = 9).size)
        for (skip in listOf(0, 1, 2, 4, 9, 24)) {
            val cues = replay(set, noPrime, skip = skip)
            assertEquals(12, cues.size, "skip $skip")
            cues.forEachIndexed { i, cue ->
                assertTrue(cue.emittedS in set.lowStarts[i]..(set.stops[i] + 0.25), "skip $skip rep ${i + 1}: $cue")
                set.unders[i]?.let { assertTrue(cue.cueS < it, "skip $skip rep ${i + 1}: $cue") }
            }
        }
    }

    @Test fun translationPressV6MissedOrAddedRepsOnTheseSets() {
        val wobble = primes.getValue("wobble 0.5")
        val v6 = sets.associate { it.resource to replay(it, wobble, "translation-press-return-family-v6").size }
        assertEquals(mapOf("bench-20261202-123352.kcs" to 16, "bench-20261202-124345.kcs" to 8, "bench-20261028-121425.kcs" to 11,
            "bench-20261028-122731.kcs" to 10, "bench-20261105-122356.kcs" to 11, "bench-20261110-162726.kcs" to 12), v6)
        // v6 depended on the preparation window: a 0.6 s window fell back to the v4 phase.
        assertEquals(17, replay(sets[0], primes.getValue("short 0.6 s"), "translation-press-return-family-v6").size)
    }
}
