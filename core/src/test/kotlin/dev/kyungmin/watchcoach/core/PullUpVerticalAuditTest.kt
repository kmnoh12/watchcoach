package dev.kyungmin.watchcoach.core

import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue

/** Optional measurement experiment. A hand bob is not a positive label, even when the detector fires. */
class PullUpVerticalAuditTest {
    @Test fun compareGripBobsWithPrivateCaptureWindows() {
        val root = System.getenv("PULLUP_REPLAY_DIR")
        assumeTrue(!root.isNullOrBlank())
        val dir = File(root!!)
        val profile = ExerciseTrackingProfiles.resolve("pull_up")
        dir.resolve("vertical-events.tsv").printWriter().use { out ->
            fun replay(key: String, samples: List<SensorSample>): Int {
                val detector = ProfiledMotionRepDetector(profile)
                detector.beginCounting()
                val first = samples.first().timestampNs
                val events = samples.mapNotNull { detector.add(it) }
                val intervals = events.joinToString(" ") { "${it.startTimestampNs-first},${it.endTimestampNs-first}" }
                out.println("$key\t$intervals")
                return events.size
            }

            // 2 s of bobbing. Distance is peak to peak, matching the review's 0.6 m/s² example.
            for (cm in 2..6) for (halfHz in 1..4) for (degrees in 8..45) {
                val frequency = halfHz / 2.0
                val omega = 2 * PI * frequency
                val acceleration = cm * .005 * omega * omega
                replay("grid-$cm-$halfHz-$degrees", grip(degrees, omega, acceleration))
            }
            for (degrees in listOf(8, 10, 12, 15, 25, 45, 70)) {
                replay("review-$degrees", grip(degrees, 2 * PI, .6))
            }
            val paths = dir.resolve("live-input").readLines()
            assertEquals(3, paths.size)
            paths.forEachIndexed { i, path ->
                val records = File(path).inputStream().use { SensorCaptureFormat.read(it) }.records
                val samples = records.map(SensorRecordQuality::forCounting)
                val first = samples.first().timestampNs
                for (scale in listOf(.7, .85, 1.0, 1.15, 1.3)) {
                    val scaled = samples.map { s -> s.copy(
                        timestampNs = first + ((s.timestampNs - first) * scale).toLong(),
                        gyroscopeX = (s.gyroscopeX / scale).toFloat(),
                        gyroscopeY = (s.gyroscopeY / scale).toFloat(),
                        gyroscopeZ = (s.gyroscopeZ / scale).toFloat(),
                    ) }
                    assertEquals(if (i == 1) 11 else 10, replay("real-$i-$scale", scaled))
                }
            }
        }
    }

    private fun grip(degrees: Int, omega: Double, acceleration: Double): List<SensorSample> {
        val arc = Math.toRadians(degrees.toDouble())
        return List(200) { i ->
            val j = i - 30
            val phase = (minOf(j, 95 - j) / 35.0).coerceIn(0.0, 1.0)
            val angle = arc * phase
            val rate = when (j) {
                in 1..35 -> arc / .7
                in 61..95 -> -arc / .7
                else -> 0.0
            }
            val g = 9.81 + if (j in 0..99) acceleration * cos(omega * j / 50.0) else 0.0
            SensorSample((i + 1) * 20_000_000L, (g * cos(angle)).toFloat(), (g * sin(angle)).toFloat(),
                0f, 0f, 0f, rate.toFloat(), 3)
        }
    }
}
