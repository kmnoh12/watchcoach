package dev.kyungmin.watchcoach.core

import java.io.File
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Replays real Watch captures (exported from the phone's settings) through the production profile resolver and
 * ProfiledMotionRepDetector. Optional: set WATCHCOACH_REAL_CAPTURE_INDEX to a TSV with the header
 * `kcs_path\texercise_id\tcounting_start_ns\toutput_path`. Only the raw detector runs (no start gate, target guard or
 * cue delay), so event times are detection times, not what the watch buzzed.
 *
 * Optional columns after output_path:
 * 5. `legacy` replays without return counting (what a watch app older than 0.2.25 does for rows).
 * 6. `hold` primes the detector with a preparation hold the way the watch does since the still-start gate
 *    (WearWorkoutService.beginMeasurementCounting: the last 1.2 s / 150 gate-stable samples go to prime()).
 *    Workout captures do not store that hold (only paired-reference/start-direction captures do), so it is
 *    rebuilt from the capture's own leading gate-stable samples, mirrored back in time to end one sample period
 *    before the first counted sample. Every capture sample is still counted as before. Empty = no prime.
 *    `wobble` is the same hold rotated ±3° about a horizontal axis at 1.5 Hz (gyro peak 0.5 rad/s, inside the
 *    watch gate's 0.9 rad/s) with small linear jitter: what a real hand on the handles hands over.
 *    `hold:<ms>` and `wobble:<gyro peak>:<Hz>:<ms>[:<lean deg>[:<jitter>]]` are robustness variants of these.
 * 7. A tracking profile id (e.g. `cycle-axis-return-family-v13`) replays a saved version instead of the current one.
 * 8. A target rep count applies what the watch does with each sample of a workout set, in the service's order: the
 *    set-end gate first (the replay stops where the set would close), then the detector, then the post-target guard.
 * 9. `-1` for a watch whose X axis points to the elbow (right wrist, [ForearmAxis]).
 *
 * External rotations run [ForearmRotationRepDetector], as on the watch and in [PhoneRepAnalyzer]; it takes no preparation.
 */
class VirtualWatchRealCaptureReplayTest {
    @Test fun replayRealCapturesWithProductionDetector() {
        val index = System.getenv("WATCHCOACH_REAL_CAPTURE_INDEX")?.takeIf { it.isNotBlank() }
        assumeTrue(index != null, "Optional real capture index not configured")
        val lines = File(index!!).readLines()
        require(lines.first().startsWith("kcs_path\texercise_id\tcounting_start_ns\toutput_path"))
        lines.drop(1).filter { it.isNotBlank() }.groupBy { it.substringBefore('\t') }.forEach { (path, entries) ->
            val records = SensorCaptureFormat.read(File(path).inputStream()).records
            val first = records.first().sample.timestampNs
            entries.forEach { line ->
                val fields = line.split('\t'); val (_, exercise, startText, out) = fields
                // Optional 5th column: `legacy` replays without return counting (what a watch app older than 0.2.25 does for rows).
                val resolved = ExerciseTrackingProfiles.resolve(exercise)
                val legacy = if (fields.getOrNull(4) == "legacy") resolved.copy(exerciseId = "legacy_probe") else resolved
                val prepare = fields.getOrNull(5).orEmpty()
                val variant = PrimeVariant.parse(prepare)
                val profile = fields.getOrNull(6)?.takeIf { it.isNotBlank() }?.let { legacy.copy(id = it) } ?: legacy
                val detector = ProfiledMotionRepDetector(profile, fields.getOrNull(8)?.toIntOrNull() ?: ForearmAxis.DEFAULT_HANDWARD_X)
                val rotation = if (profile.signal == TrackingSignal.FOREARM_ROTATION) ForearmRotationRepDetector(profile) else null
                fun ForearmRotationRepEvent.profiled() = ProfiledMotionRepEvent(startTimestampNs, turnaroundTimestampNs, endTimestampNs,
                    durationMs, peakAngularVelocity, angularDisplacement, 0.0, confidence)
                val countingStart = startText.toLongOrNull() ?: 0L
                val text = StringBuilder("end_s\tturnaround_s\tstart_s\tduration_ms\temitted_s\tcue_delay_ms\n")
                var started = false
                fun emit(e: ProfiledMotionRepEvent, emittedNs: Long) {
                    text.appendLine("${(e.endTimestampNs - first) / 1e9}\t${(e.turnaroundTimestampNs - first) / 1e9}\t${(e.startTimestampNs - first) / 1e9}\t${e.durationMs}\t${(emittedNs - first) / 1e9}\t${e.cueDelayMs}")
                }
                // 시작 게이트가 없는 풀업은 첫 표본부터 센다.
                val counted = records.drop(if (countingStart == 0L && !ProfiledMotionRepDetector.usesHangReturn(profile)) 1 else 0).map(SensorRecordQuality::forCounting)
                    .filter { countingStart <= 0L || it.timestampNs >= countingStart }
                var holdInfo = ""
                val target = fields.getOrNull(7)?.toIntOrNull()
                val gate = SetEndGate()
                val guard = PostTargetTempoGuard()
                var reps = 0
                var ended = false
                for (sample in counted) {
                    if (!started) {
                        detector.beginCounting(); rotation?.beginCounting(); started = true
                        if (variant != null && rotation == null) {
                            val hold = preparationHold(profile, counted, variant.windowNs)
                            detector.prime(when {
                                prepare == "wobble" -> wobble(hold.samples)
                                variant.gyroPeak > 0.0 || variant.leanDeg != 0.0 || variant.jitter > 0.0 -> wobble(hold.samples,
                                    variant.gyroPeak, variant.hz, variant.leanDeg, variant.jitter)
                                else -> hold.samples
                            })
                            holdInfo = " hold=${hold.samples.size} lead=${hold.leadSamples}"
                        }
                    }
                    if (target != null && gate.shouldEnd(sample.timestampNs,
                            if (rotation != null) rotation.candidateStartNs else detector.setEndCandidateNs(sample.timestampNs, target > 0 && reps >= target), detector.maximumCycleNs,
                            if (detector.rackSettled) 0L else SetEndGate.waitNs(reps, target, 3_000_000_000L), rotation?.lastMotionNs ?: detector.setEndMotionNs(target > 0 && reps >= target))) {
                        text.appendLine("#set_end\t${(sample.timestampNs - first) / 1e9}")
                        ended = true
                        break
                    }
                    val event = (if (rotation != null) rotation.add(sample)?.profiled() else detector.add(sample)) ?: continue
                    val accepted = profile.family != MotionFamily.VERTICAL_PRESS_RETURN || VerticalRepAmplitude.accepts(event)
                    if (!accepted) continue
                    // The watch credits recovered opening push-ups at the first verified return.
                    // Keep their original end times, but publish them at the same sample.
                    for (rep in detector.recoveredPushUps + event) {
                        if (target != null) {
                            if (!guard.accept(rep.endTimestampNs, reps, target) || !gate.rep(rep.endTimestampNs)) continue
                            reps++
                        }
                        emit(rep, sample.timestampNs)
                    }
                }
                val lastNs = records.last().sample.timestampNs
                if (!ended) (if (rotation != null) listOfNotNull(rotation.finish()?.profiled()) else detector.finishAll()).forEach { emit(it, lastNs) }
                File(out).also { it.parentFile.mkdirs() }.writeText(text.toString())
                val live = text.lines().count { it.isNotBlank() && !it.startsWith("#") } - 1
                println("REAL $exercise ${File(path).parentFile.name} reps=$live last=${lastNs - first}$holdInfo")
            }
        }
    }

    private class PreparationHold(val samples: List<SensorSample>, val leadSamples: Int)

    /** The watch's still-start gate config for a workout set and its 1.2 s / 150-sample prime window. */
    private fun preparationHold(profile: ExerciseTrackingProfile, counted: List<SensorSample>,
        windowNs: Long = PRIME_WINDOW_NS): PreparationHold {
        val gate = StartPoseStabilityGate(StartPoseGateConfig.forProfile(profile).copy(
            requireSetupMotion = false, stableDurationMs = StartPoseGateConfig.WORKOUT_HOLD_MS))
        val lead = mutableListOf<SensorSample>()
        for (sample in counted) {
            if (!gate.observe(sample).stable) break
            lead += sample
            if (lead.size >= MAX_PRIME_SAMPLES) break
        }
        val pattern = lead.ifEmpty { listOf(counted.first()) }
        val intervals = counted.take(51).zipWithNext { a, b -> b.timestampNs - a.timestampNs }.sorted()
        val periodNs = intervals.getOrNull(intervals.size / 2)?.takeIf { it > 0L } ?: 20_000_000L
        val size = minOf(MAX_PRIME_SAMPLES, (windowNs / periodNs).toInt() + 1)
        val firstNs = counted.first().timestampNs
        // Mirror the lead back in time (ping-pong) so the hold joins the first counted sample without a jump.
        val cycle = maxOf(1, 2 * pattern.size - 2)
        val samples = List(size) { i ->
            val m = (size - 1 - i) % cycle
            pattern[if (m < pattern.size) m else cycle - m].copy(timestampNs = firstNs - (size - i) * periodNs)
        }
        return PreparationHold(samples, lead.size)
    }

    /**
     * Prime-robustness variants (`wobble:<gyro peak rad/s>:<Hz>:<window ms>[:<lean deg>[:<jitter m/s^2>]]`, `hold:<window ms>`):
     * the same mirrored hold, rotated about a horizontal axis by a sine wobble plus a steady lean that ends at the first
     * counted sample's orientation (gyro consistent with both), with linear jitter. The watch gate passes up to 0.9 rad/s
     * and 0.20 (about 11 deg) orientation drift within its 1.2 s window.
     */
    private class PrimeVariant(val windowNs: Long, val gyroPeak: Double, val hz: Double, val leanDeg: Double, val jitter: Double) {
        companion object {
            fun parse(mode: String): PrimeVariant? {
                if (mode.isEmpty()) return null
                val f = mode.split(':')
                return when (f[0]) {
                    "hold" -> PrimeVariant(f.getOrNull(1)?.toLong()?.times(1_000_000L) ?: PRIME_WINDOW_NS, 0.0, 0.0, 0.0, 0.0)
                    "wobble" -> if (f.size == 1) PrimeVariant(PRIME_WINDOW_NS, 0.5, 1.5, 0.0, 0.08) else PrimeVariant(
                        f[3].toLong() * 1_000_000L, f[1].toDouble(), f[2].toDouble(),
                        f.getOrNull(4)?.toDouble() ?: 0.0, f.getOrNull(5)?.toDouble() ?: 0.08)
                    else -> throw IllegalArgumentException("Unknown prepare mode $mode")
                }
            }
        }
    }

    private fun wobble(samples: List<SensorSample>, gyroPeak: Double, hz: Double, leanDeg: Double, jitterAmp: Double): List<SensorSample> {
        val endNs = samples.last().timestampNs
        val spanS = maxOf(1e-3, (endNs - samples.first().timestampNs) / 1e9)
        val g = samples.last().let { doubleArrayOf(it.accelerationX.toDouble(), it.accelerationY.toDouble(), it.accelerationZ.toDouble()) }
        val e = if (Math.abs(g[0]) < Math.abs(g[1])) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0)
        val u0 = doubleArrayOf(g[1] * e[2] - g[2] * e[1], g[2] * e[0] - g[0] * e[2], g[0] * e[1] - g[1] * e[0])
        val un = Math.sqrt(u0.sumOf { it * it }); val u = u0.map { it / un }
        val amp = if (hz > 0) gyroPeak / (2 * Math.PI * hz) else 0.0
        val lean = Math.toRadians(leanDeg); val leanRate = lean / spanS
        return samples.mapIndexed { i, s ->
            val t = (s.timestampNs - endNs) / 1e9
            val th = amp * Math.sin(2 * Math.PI * hz * t) + lean * t / spanS
            val rate = amp * 2 * Math.PI * hz * Math.cos(2 * Math.PI * hz * t) + leanRate
            val a = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
            val c = Math.cos(th); val k = Math.sin(th); val d = (1 - c) * (u[0] * a[0] + u[1] * a[1] + u[2] * a[2])
            val x = DoubleArray(3) { j -> c * a[j] + k * (u[(j + 1) % 3] * a[(j + 2) % 3] - u[(j + 2) % 3] * a[(j + 1) % 3]) + d * u[j] }
            val jitter = jitterAmp * Math.sin(i * .37)
            s.copy(accelerationX = (x[0] + jitter).toFloat(), accelerationY = (x[1] - jitter).toFloat(), accelerationZ = x[2].toFloat(),
                gyroscopeX = (s.gyroscopeX - rate * u[0]).toFloat(), gyroscopeY = (s.gyroscopeY - rate * u[1]).toFloat(),
                gyroscopeZ = (s.gyroscopeZ - rate * u[2]).toFloat())
        }
    }

    private fun wobble(samples: List<SensorSample>): List<SensorSample> {
        val endNs = samples.last().timestampNs
        val g = samples.last().let { doubleArrayOf(it.accelerationX.toDouble(), it.accelerationY.toDouble(), it.accelerationZ.toDouble()) }
        // Horizontal axis: perpendicular to the measured gravity.
        val e = if (Math.abs(g[0]) < Math.abs(g[1])) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0)
        val u0 = doubleArrayOf(g[1] * e[2] - g[2] * e[1], g[2] * e[0] - g[0] * e[2], g[0] * e[1] - g[1] * e[0])
        val un = Math.sqrt(u0.sumOf { it * it }); val u = u0.map { it / un }
        val f = 1.5; val amp = 0.5 / (2 * Math.PI * f)
        return samples.mapIndexed { i, s ->
            val t = (s.timestampNs - endNs) / 1e9
            val th = amp * Math.sin(2 * Math.PI * f * t); val rate = amp * 2 * Math.PI * f * Math.cos(2 * Math.PI * f * t)
            val a = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
            val c = Math.cos(th); val k = Math.sin(th); val d = (1 - c) * (u[0] * a[0] + u[1] * a[1] + u[2] * a[2])
            val x = DoubleArray(3) { j -> c * a[j] + k * (u[(j + 1) % 3] * a[(j + 2) % 3] - u[(j + 2) % 3] * a[(j + 1) % 3]) + d * u[j] }
            val jitter = .08 * Math.sin(i * .37)
            s.copy(accelerationX = (x[0] + jitter).toFloat(), accelerationY = (x[1] - jitter).toFloat(), accelerationZ = x[2].toFloat(),
                gyroscopeX = (s.gyroscopeX - rate * u[0]).toFloat(), gyroscopeY = (s.gyroscopeY - rate * u[1]).toFloat(),
                gyroscopeZ = (s.gyroscopeZ - rate * u[2]).toFloat())
        }
    }

    private companion object {
        const val PRIME_WINDOW_NS = 1_200_000_000L
        const val MAX_PRIME_SAMPLES = 150
    }
}
