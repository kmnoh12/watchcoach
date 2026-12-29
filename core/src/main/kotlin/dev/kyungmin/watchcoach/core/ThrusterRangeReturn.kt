package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Follows the vertical dip, large rise and lowering even when the forearm keeps
 * the same orientation. Leaking the acceleration average and both integrals
 * bounds the effect of beginning the recording while the wrist is already moving.
 */
internal class ThrusterRangeReturn(private val profile: ExerciseTrackingProfile) {
    private enum class Phase { DIP, RISE, LOWER }

    private val up = DoubleArray(3)
    private var lastNs: Long? = null
    private var verticalForce = 0.0
    private var accelerationBias = 0.0
    private var velocity = 0.0
    private var height = 0.0
    private var slowVelocity = 0.0
    private var slowHeight = 0.0
    private var slowLow = 0.0
    private var slowTop = 0.0
    private var observedMotion = false
    private var quietStart = 0.0
    private var peak = 0.0
    private var low = 0.0
    private var lowNs = 0L
    private var peakNs = 0L
    private var startNs = 0L
    private var peakSpeed = 0.0
    private var startedDown = false
    private var phase = Phase.DIP

    var lastMotionNs: Long = 0
        private set
    val hasQuietStart: Boolean get() = quietStart >= 0.16
    val candidateStartNs: Long? get() = startNs.takeIf { phase != Phase.DIP }

    fun setEndCandidateNs(targetReached: Boolean): Long? = candidateStartNs?.takeUnless {
        targetReached && (lastNs ?: 0) - lastMotionNs >= 800_000_000L
    }

    fun reset() {
        lastNs = null
        verticalForce = 0.0
        observedMotion = false
        quietStart = 0.0
        lastMotionNs = 0
        clearTravel(0)
    }

    fun prime(samples: Iterable<SensorSample>) {
        for (sample in samples) add(sample)
        lastMotionNs = 0
        clearTravel(lastNs ?: 0)
    }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        val now = sample.timestampNs
        val ax = sample.accelerationX.toDouble()
        val ay = sample.accelerationY.toDouble()
        val az = sample.accelerationZ.toDouble()
        val wx = sample.gyroscopeX.toDouble()
        val wy = sample.gyroscopeY.toDouble()
        val wz = sample.gyroscopeZ.toDouble()
        val magnitude = sqrt(ax * ax + ay * ay + az * az)
        val gyro = sqrt(wx * wx + wy * wy + wz * wz)
        if (sample.sensorAccuracy == 0 || now < 0 || !magnitude.isFinite() || magnitude == 0.0 || !gyro.isFinite()) {
            reset()
            return null
        }
        val previous = lastNs
        if (previous != null && now <= previous) return null
        if (previous == null || now - previous > 450_000_000L) {
            reset()
            if (magnitude in 7.0..13.0) {
                up[0] = ax / magnitude
                up[1] = ay / magnitude
                up[2] = az / magnitude
                lastNs = now
            }
            return null
        }
        val dt = (now - previous) / 1e9
        lastNs = now

        // Transport gravity with the gyro. During a moving start, a strong
        // downward acceleration can point specific force opposite to gravity.
        val x = up[0] - (wy * up[2] - wz * up[1]) * dt
        val y = up[1] - (wz * up[0] - wx * up[2]) * dt
        val z = up[2] - (wx * up[1] - wy * up[0]) * dt
        val align = if (abs(magnitude - 9.80665) < 0.70) dt / 8.0 else 0.0
        val gx = x + (ax / magnitude - x) * align
        val gy = y + (ay / magnitude - y) * align
        val gz = z + (az / magnitude - z) * align
        val norm = sqrt(gx * gx + gy * gy + gz * gz)
        if (norm == 0.0 || !norm.isFinite()) {
            reset()
            return null
        }
        up[0] = gx / norm
        up[1] = gy / norm
        up[2] = gz / norm
        val projection = ax * up[0] + ay * up[1] + az * up[2]
        verticalForce += (projection - verticalForce) * dt / (0.40 + dt)
        if (verticalForce < -5.0) {
            for (i in up.indices) up[i] = -up[i]
            verticalForce = -verticalForce
            clearTravel(now)
            return null
        }
        if (verticalForce <= 1.0) return null

        val acceleration = projection - 9.80665
        if (!observedMotion) {
            if (abs(acceleration) < 0.25 && gyro < 0.20) quietStart += dt
            else observedMotion = true
        }
        if (abs(acceleration - accelerationBias) >= 0.40 || gyro >= 0.30) lastMotionNs = now
        accelerationBias += (acceleration - accelerationBias) * (1.0 - exp(-dt / 0.8))
        velocity = velocity * exp(-dt / 1.2) + (acceleration - accelerationBias) * dt
        height = height * exp(-dt / 2.5) + velocity * dt
        slowVelocity = slowVelocity * exp(-dt / 1.8) + acceleration * dt
        slowHeight = slowHeight * exp(-dt / 3.0) + slowVelocity * dt
        if (candidateStartNs != null && now - startNs > (profile.maximumRepMs + 3_000) * 1_000_000L) {
            startDip(now)
        }

        when (phase) {
            Phase.DIP -> {
                if (height >= peak) startDip(now)
                if (acceleration < -0.22) startedDown = true
                if (startedDown && peak - height >= 0.10 && velocity < -0.04) {
                    phase = Phase.RISE
                    low = height
                    lowNs = now
                    slowLow = slowHeight
                }
            }
            Phase.RISE -> {
                if (height <= low) {
                    low = height
                    lowNs = now
                }
                slowLow = minOf(slowLow, slowHeight)
                peakSpeed = maxOf(peakSpeed, velocity)
                if (height - low >= 0.27) {
                    phase = Phase.LOWER
                    peak = height
                    slowTop = slowHeight
                    peakNs = now
                }
            }
            Phase.LOWER -> {
                if (height >= peak) {
                    peak = height
                    peakNs = now
                }
                slowTop = maxOf(slowTop, slowHeight)
                val rise = peak - low
                val drop = peak - height
                if (drop >= maxOf(0.15, 0.40 * rise) && now - startNs >= profile.minimumRepMs * 1_000_000L) {
                    val event = ProfiledMotionRepEvent(
                        startNs, peakNs, now, (now - startNs) / 1_000_000L,
                        peakSpeed, rise + drop, 0.0, confidence = 0.55,
                    )
                    // Long ascents lose more travel to the leaky filters. When
                    // the recording begins in motion, their initial level is
                    // also less reliable, so keep the basic dip/rise/return.
                    val minimumRise = if (peakNs - lowNs >= 950_000_000L) 0.36 else 0.42
                    val enoughTravel = !hasQuietStart || maxOf(rise, slowTop - slowLow) >= minimumRise
                    startDip(now)
                    if (enoughTravel) return event
                }
            }
        }
        return null
    }

    private fun clearTravel(now: Long) {
        accelerationBias = 0.0
        velocity = 0.0
        height = 0.0
        slowVelocity = 0.0
        slowHeight = 0.0
        startDip(now)
    }

    private fun startDip(now: Long) {
        phase = Phase.DIP
        peak = height
        startNs = now
        peakSpeed = 0.0
        startedDown = false
    }
}
