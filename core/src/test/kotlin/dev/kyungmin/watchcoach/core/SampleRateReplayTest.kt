package dev.kyungmin.watchcoach.core

import java.io.File
import java.util.Random
import java.util.stream.Collectors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Replays recorded sets as if another watch had delivered them: 25-200 Hz, jittered, with short losses. Everything is
 * resampled in memory. Optional: WATCHCOACH_RATE_INDEX is a TSV `kcs_path\texercise_id\ttarget`, WATCHCOACH_RATE_OUT the
 * result TSV, WATCHCOACH_RATE_VARIANTS a comma list of [VARIANTS] names (`rec` = as recorded).
 * Each variant runs without and with [MotionRateNormalizer]; `rec` must be identical in both.
 */
class SampleRateReplayTest {
    private class Variant(val hz: Double, val jitter: Double = .2, val gaps: Boolean = true, val separate: Boolean = false, val lateMs: Int = 0)
    private class Motion(val t: Long, val a: FloatArray, val g: FloatArray, val accuracy: Int, val accelerationNs: Long, val accelerationAccuracy: Int)
    private class Result(val text: String)

    @Test fun replayAtOtherRates() {
        val index = System.getenv("WATCHCOACH_RATE_INDEX")?.takeIf { it.isNotBlank() }
        assumeTrue(index != null, "Optional real capture index not configured")
        val variants = (System.getenv("WATCHCOACH_RATE_VARIANTS")?.takeIf { it.isNotBlank() } ?: "rec").split(',')
        val only = System.getenv("WATCHCOACH_RATE_NORMALIZER")?.takeIf { it.isNotBlank() }?.toInt()
        val lines = File(index!!).readLines().drop(1).filter { it.isNotBlank() }
        val changed = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val rows = lines.parallelStream().map { line ->
            val (path, exercise, target) = line.split('\t')
            val records = SensorCaptureFormat.read(File(path).inputStream()).records
            val out = StringBuilder()
            for (name in variants) for (end in listOf(target.toIntOrNull(), null).distinct()) {
                val runs = (only?.let(::listOf) ?: listOf(0, 1)).map { n ->
                    replay(records, exercise, VARIANTS.getValue(name), name.hashCode() * 31 + File(path).parentFile.name.hashCode(), n == 1, end).also {
                        out.append("${File(path).parentFile.parentFile.name}/${File(path).parentFile.name}\t$exercise\t$name\t$n\t${if (end == null) "raw" else "set"}\t${it.text}\n")
                    }
                }
                if (name == "rec" && runs.any { it.text != runs[0].text }) changed += path
            }
            out.toString()
        }.collect(Collectors.toList())
        File(System.getenv("WATCHCOACH_RATE_OUT")).writeText(rows.joinToString(""))
        assertEquals(emptyList<String>(), changed.toList(), "changed at the recorded rate")
    }

    private fun replay(records: List<SensorCaptureRecord>, exercise: String, variant: Variant?, seed: Int, normalize: Boolean, target: Int?): Result {
        val profile = ExerciseTrackingProfiles.resolve(exercise)
        val hang = ProfiledMotionRepDetector.usesHangReturn(profile)
        val counted = records.drop(if (hang) 0 else 1)
        val firstNs = counted.first().sample.timestampNs
        // The preparation is not in the capture: its last still pose is mirrored back in time, as in VirtualWatchRealCaptureReplayTest.
        val hold = if (hang) emptyList() else preparation(profile, counted, if (variant == null) PRIME_NS else PRIME_NS + 3_000_000_000L)
        var source = hold + counted.map { r ->
            Motion(r.sample.timestampNs, floatArrayOf(r.sample.accelerationX, r.sample.accelerationY, r.sample.accelerationZ),
                floatArrayOf(r.sample.gyroscopeX, r.sample.gyroscopeY, r.sample.gyroscopeZ), r.sample.sensorAccuracy ?: UNKNOWN,
                r.accelerationTimestampNs ?: r.sample.timestampNs, r.accelerationAccuracy ?: UNKNOWN)
        }
        val events = ArrayList<Pair<Boolean, Motion>>()
        if (variant == null) source.forEach { events += true to it; events += false to it }
        else {
            source = source.map { Motion(it.t, it.a, it.g, 3, it.t, 3) }
            val times = times(variant, source.first().t, source.last().t, Random(seed.toLong()))
            val g = resample(source, times, variant.hz)
            if (!variant.separate) g.forEach { events += true to it; events += false to it }
            else {
                val own = times(variant, source.first().t, source.last().t, Random(seed + 1L))
                events += (resample(source, own, variant.hz).map { true to it } + g.map { false to it }).sortedBy { it.second.t }
            }
        }

        val rotation = if (profile.signal == TrackingSignal.FOREARM_ROTATION) ForearmRotationRepDetector(profile) else null
        val detector = if (rotation == null) ProfiledMotionRepDetector(profile) else null
        val prime = ArrayDeque<SensorSample>()
        var started = false
        var ended = false
        var reps = 0
        val gate = SetEndGate(); val guard = PostTargetTempoGuard()
        val found = ArrayList<String>()
        fun emit(e: Long, turn: Long, now: Long, cue: Long) {
            if (target != null && (!guard.accept(e, reps, target) || !gate.rep(e))) return
            reps++
            found += "%.4f/%.4f/%.4f/%d".format((e - firstNs) / 1e9, (turn - firstNs) / 1e9, (now - firstNs) / 1e9, cue)
        }
        fun start() {
            started = true
            rotation?.beginCounting(); detector?.beginCounting()
            if (!hang) detector?.prime(prime.toList())
        }
        fun sample(s: SensorSample) {
            if (ended) return
            val now = s.timestampNs
            if (now < firstNs) {
                prime.addLast(s)
                while (prime.size > 150 || now - prime.first().timestampNs > PRIME_NS) prime.removeFirst()
                return
            }
            if (!started) start()
            val lastMotion = if (rotation != null) rotation.lastMotionNs else detector!!.lastMotionNs
            val candidate = if (rotation != null) rotation.candidateStartNs else detector!!.candidateStartNs
            val wait = if (detector?.rackSettled == true) 0L else SetEndGate.waitNs(reps, target ?: 0, 3_000_000_000L)
            if (target != null && gate.shouldEnd(now, candidate, detector?.maximumCycleNs ?: (profile.maximumRepMs * 1_000_000L), wait, lastMotion)) {
                ended = true
                return
            }
            if (rotation != null) rotation.add(s)?.let { emit(it.endTimestampNs, it.turnaroundTimestampNs, now, 0L) }
            else detector!!.add(s)?.let {
                if (profile.family == MotionFamily.VERTICAL_PRESS_RETURN && !VerticalRepAmplitude.accepts(it)) return
                detector.recoveredPushUps.forEach { r -> emit(r.endTimestampNs, r.turnaroundTimestampNs, now, r.cueDelayMs) }
                emit(it.endTimestampNs, it.turnaroundTimestampNs, now, it.cueDelayMs)
            }
        }

        // As in WearWorkoutService: the newest accelerometer event is paired with every gyroscope event.
        var acceleration = FloatArray(3); var accelerationNs: Long? = null; var accelerationAccuracy: Int? = null
        val pair = MotionRateNormalizer.Output { accelerometer, t, accuracy, v ->
            if (accelerometer) { acceleration = v; accelerationNs = t; accelerationAccuracy = accuracy.takeIf { it != UNKNOWN } }
            else {
                val s = SensorSample(t, acceleration[0], acceleration[1], acceleration[2], v[0], v[1], v[2], accuracy.takeIf { it != UNKNOWN })
                sample(if (SensorRecordQuality.hasAccelerationFault(accelerationAccuracy, accelerationNs, t)) s.copy(sensorAccuracy = 0) else s)
            }
        }
        val normalizer = MotionRateNormalizer()
        fun deliver(accelerometer: Boolean, m: Motion) {
            val t = if (accelerometer) m.accelerationNs else m.t
            val accuracy = if (accelerometer) m.accelerationAccuracy else m.accuracy
            val v = if (accelerometer) m.a else m.g
            if (normalize) normalizer.add(accelerometer, t, accuracy, v, pair) else pair.motion(accelerometer, t, accuracy, v)
        }
        if (variant == null || variant.lateMs == 0) events.forEach { (accelerometer, m) -> deliver(accelerometer, m) }
        else {
            val order = MotionBatchOrder<Pair<Boolean, Motion>>()
            events.groupBy { it.second.t / (variant.lateMs * 1_000_000L) }.toSortedMap().forEach { (batch, all) ->
                val end = (batch + 1) * variant.lateMs * 1_000_000L
                for (accelerometer in listOf(false, true)) all.filter { it.first == accelerometer }.forEach { event ->
                    val now = end + if (accelerometer) 5_000_000L else 0L
                    order.arrived(now - event.second.t)
                    if (order.add(event.second.t, accelerometer, event))
                        order.drain(now - if (normalize) order.waitNs(125_000_000L) else 125_000_000L) { deliver(it.first, it.second) }
                }
            }
            order.drain(Long.MAX_VALUE) { deliver(it.first, it.second) }
        }
        val last = events.last().second.t
        if (!ended) {
            rotation?.finish()?.let { emit(it.endTimestampNs, it.turnaroundTimestampNs, last, 0L) }
            detector?.finishAll()?.forEach { emit(it.endTimestampNs, it.turnaroundTimestampNs, last, it.cueDelayMs) }
        }
        return Result("$reps\t${if (normalizer.active) 1 else 0}\t${found.joinToString(" ")}")
    }

    private fun times(variant: Variant, from: Long, to: Long, random: Random): List<Long> {
        val period = 1e9 / variant.hz
        val times = ArrayList<Long>()
        var t = from.toDouble(); var nextGap = from + 4e9 + random.nextDouble() * 16e9
        while (t <= to) {
            times += t.toLong()
            t += period * (1 + variant.jitter * (2 * random.nextDouble() - 1))
            if (variant.gaps && t >= nextGap) { t += (60 + 60 * random.nextDouble()) * 1e6; nextGap = t + 8e9 + random.nextDouble() * 14e9 }
        }
        return times
    }

    private fun resample(source: List<Motion>, times: List<Long>, hz: Double): List<Motion> {
        var i = 0
        val cutoff = .45 * hz; val reach = (2e9 / hz).toLong()
        return times.map { t ->
            val v = FloatArray(6)
            if (hz >= 45) {
                while (i < source.size - 2 && source[i + 1].t <= t) i++
                val a = source[i]; val b = source[min(i + 1, source.lastIndex)]
                val f = if (b.t <= a.t) 0.0 else ((t - a.t).toDouble() / (b.t - a.t)).coerceIn(0.0, 1.0)
                for (k in 0..5) { val x = a[k]; v[k] = (x + (b[k] - x) * f).toFloat() }
            } else {
                // Hann-windowed sinc low-pass, normalised so that lost samples do not change the level.
                while (i < source.size - 1 && source[i].t < t - reach) i++
                var j = i; var sum = 0.0; val total = DoubleArray(6)
                while (j < source.size && source[j].t <= t + reach) {
                    val s = (source[j].t - t) / 1e9
                    val x = 2 * PI * cutoff * s
                    val w = (if (abs(x) < 1e-9) 1.0 else sin(x) / x) * (.5 + .5 * cos(PI * (source[j].t - t) / reach))
                    sum += w; for (k in 0..5) total[k] += w * source[j][k]; j++
                }
                val near = source[min(i, source.lastIndex)]
                for (k in 0..5) v[k] = (if (sum > .2) total[k] / sum else near[k].toDouble()).toFloat()
            }
            Motion(t, v.copyOfRange(0, 3), v.copyOfRange(3, 6), 3, t, 3)
        }
    }

    private operator fun Motion.get(k: Int) = if (k < 3) a[k] else g[k - 3]

    private fun preparation(profile: ExerciseTrackingProfile, counted: List<SensorCaptureRecord>, windowNs: Long): List<Motion> {
        val gate = StartPoseStabilityGate(StartPoseGateConfig.forProfile(profile).copy(
            requireSetupMotion = false, stableDurationMs = StartPoseGateConfig.WORKOUT_HOLD_MS))
        val samples = counted.map(SensorRecordQuality::forCounting)
        val pattern = samples.asSequence().takeWhile { gate.observe(it).stable }.take(150).toList().ifEmpty { listOf(samples.first()) }
        val intervals = samples.take(51).zipWithNext { a, b -> b.timestampNs - a.timestampNs }.sorted()
        // Not the median: with every other sample lost it reads 40 ms, a hold no 50 Hz watch delivers.
        val period = intervals.getOrNull(intervals.size / 10)?.takeIf { it > 0L } ?: 20_000_000L
        val size = (windowNs / period).toInt() + 1
        val cycle = maxOf(1, 2 * pattern.size - 2)
        return List(size) { i ->
            val m = (size - 1 - i) % cycle
            val s = pattern[if (m < pattern.size) m else cycle - m]
            val t = samples.first().timestampNs - (size - i) * period
            Motion(t, floatArrayOf(s.accelerationX, s.accelerationY, s.accelerationZ), floatArrayOf(s.gyroscopeX, s.gyroscopeY, s.gyroscopeZ),
                s.sensorAccuracy ?: UNKNOWN, t, s.sensorAccuracy ?: UNKNOWN)
        }
    }

    private companion object {
        const val PRIME_NS = 1_200_000_000L
        const val UNKNOWN = -9
        val VARIANTS = mapOf(
            "rec" to null,
            "25" to Variant(25.0), "33" to Variant(33.0), "40" to Variant(40.0), "50" to Variant(50.0),
            "100" to Variant(100.0), "200" to Variant(200.0),
            // No jitter or losses.
            "25clean" to Variant(25.0, 0.0, false), "50clean" to Variant(50.0, 0.0, false), "100clean" to Variant(100.0, 0.0, false),
            "60" to Variant(60.0), "200clean" to Variant(200.0, 0.0, false),
            // Each sensor on its own clock: an accelerometer reading is up to a period old when the gyroscope reports.
            "25split" to Variant(25.0, separate = true), "33split" to Variant(33.0, separate = true),
            "50split" to Variant(50.0, separate = true), "100split" to Variant(100.0, separate = true),
            // Batches handed over 300 ms late, gyroscope first: n=0 waits 125 ms as before, n=1 as MotionBatchOrder.waitNs.
            "50late" to Variant(50.0, lateMs = 300), "100late" to Variant(100.0, lateMs = 300),
        )
    }
}
