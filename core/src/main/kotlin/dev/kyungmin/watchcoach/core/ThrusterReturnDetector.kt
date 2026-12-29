package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Combines vertical travel with optional pose evidence for a thruster. Height is a short-term
 * wrist IMU proxy. A complete vertical cycle can count without a change in the forearm angle.
 * When the wrist clearly marks the overhead and rack poses, their return boundary takes
 * precedence over the noisier height estimate within the same repetition.
 */
internal class ThrusterReturnDetector(profile: ExerciseTrackingProfile) {
    companion object {
        const val ID = "vertical-press-return-family-v6"
    }

    private enum class Evidence { POSE, RANGE }

    private val pose = ThrusterPoseReturn(profile)
    private val range = ThrusterRangeReturn(profile)
    private var pendingRange: ProfiledMotionRepEvent? = null
    private var lastEvent: ProfiledMotionRepEvent? = null
    private var lastEvidence: Evidence? = null
    private var periodNs = 0L
    private var lastSampleNs: Long? = null

    val maximumCycleNs: Long get() = pose.maximumCycleNs
    val candidateStartNs: Long? get() = pendingRange?.startTimestampNs ?: pose.candidateStartNs ?: range.candidateStartNs
    val lastMotionNs: Long get() = if (lastEvidence == Evidence.POSE) pose.lastMotionNs else range.lastMotionNs

    fun setEndCandidateNs(targetReached: Boolean): Long? = pendingRange?.startTimestampNs
        ?: if (lastEvidence == Evidence.POSE) pose.setEndCandidateNs(targetReached)
        else range.setEndCandidateNs(targetReached)

    fun reset() {
        pose.reset()
        range.reset()
        clearSelection()
    }

    fun prime(samples: Iterable<SensorSample>) {
        pose.prime(samples)
        range.prime(samples)
        clearSelection()
    }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        val now = sample.timestampNs
        if (sample.sensorAccuracy == 0 || now < 0 || !sample.accelerationX.isFinite() ||
            !sample.accelerationY.isFinite() || !sample.accelerationZ.isFinite() ||
            !sample.gyroscopeX.isFinite() || !sample.gyroscopeY.isFinite() || !sample.gyroscopeZ.isFinite()) {
            reset()
            return null
        }
        lastSampleNs?.let {
            if (now <= it) return null
            if (now - it > 450_000_000L) clearSelection()
        }
        lastSampleNs = now
        val poseEvent = pose.add(sample)
        val rangeEvent = range.add(sample)
        val previous = lastEvent
        val elapsed = previous?.let { sample.timestampNs - it.endTimestampNs } ?: Long.MAX_VALUE
        if (poseEvent != null && poseEvent.turnaroundTimestampNs > (previous?.endTimestampNs ?: Long.MIN_VALUE) &&
            (lastEvidence != Evidence.RANGE || elapsed > periodNs * 3 / 2)) {
            return accept(poseEvent, Evidence.POSE)
        }
        val rangeLooksLikePressOnly = range.hasQuietStart && pose.isolatedPress
        if (rangeEvent != null && (!rangeLooksLikePressOnly || rangeEvent.motionDisplacement >= 0.95) &&
            rangeEvent.startTimestampNs >= (previous?.endTimestampNs ?: Long.MIN_VALUE)) {
            pendingRange = rangeEvent
        }
        val pending = pendingRange ?: return null
        // Prefer matching a learned pose beat, including a three-second
        // shoulder hold. If that return never arrives, height takes over.
        val missedRack = pose.awaitingRack && elapsed >= periodNs * 3 / 4
        if (lastEvidence == Evidence.POSE && !missedRack && elapsed < periodNs * 5 / 4 + 3_000_000_000L) return null

        // Hold the first overlapping height result briefly for a pose-confirmed
        // return. Once height is driving the count it advances without this wait.
        val competingPose = pose.hasObservedOverhead
        val waitNs = (pending.turnaroundTimestampNs - pending.startTimestampNs).coerceAtMost(2_200_000_000L)
        if (lastEvidence == null && competingPose && sample.timestampNs - pending.endTimestampNs < waitNs) return null
        return accept(pending, Evidence.RANGE)
    }

    private fun accept(event: ProfiledMotionRepEvent, evidence: Evidence): ProfiledMotionRepEvent {
        periodNs = lastEvent?.let { event.endTimestampNs - it.endTimestampNs }
            ?.takeIf { lastEvidence == evidence && it in 600_000_000L..maximumCycleNs }
            ?: ((event.endTimestampNs - event.startTimestampNs) * 4 / 3)
        lastEvent = event
        lastEvidence = evidence
        pendingRange = null
        return event
    }

    private fun clearSelection() {
        pendingRange = null
        lastEvent = null
        lastEvidence = null
        periodNs = 0
        lastSampleNs = null
    }
}

private class ThrusterPoseReturn(private val profile: ExerciseTrackingProfile) {
    companion object {
        private const val GAP_NS = 450_000_000L
        private const val RACK_HOLD_S = 0.16
        private const val STILL_HOLD_S = 0.26
        private const val SQUAT_DROP = 0.11
        private const val OVERHEAD_RISE = 0.32
        private const val MIN_RETURN = 0.18
        private const val RETURN_FRACTION = 0.37
    }

    private enum class Phase { SEEK_SQUAT, RISE, LOWER, REARM }

    // The standard watch frame's Y axis runs along the forearm. Its unsigned projection is
    // unaffected by switching wrists, rotating the watch 180°, or pronating around the forearm.
    private val up = DoubleArray(3)
    private var gravity = 9.80665
    private var lastNs: Long? = null
    private var velocity = 0.0
    private var smoothedVelocity = 0.0
    private var height = 0.0
    private var stillSeconds = 0.0
    private var rackStillSeconds = 0.0
    private var accelerationActivity = 0.0
    private var turnActivity = 0.0
    private var rack: Double? = null
    private var counted = false
    var isolatedPress = false
        private set
    val hasObservedOverhead: Boolean get() = phase == Phase.LOWER
    val awaitingRack: Boolean get() = phase == Phase.REARM

    private var phase = Phase.SEEK_SQUAT
    private var startNs = 0L
    private var startHeight = 0.0
    private var startedDown = false
    private var lowHeight = 0.0
    private var lowForearm = 0.0
    private var topHeight = 0.0
    private var topNs = 0L
    private var peakSpeed = 0.0

    // Keep a candidate alive through a shoulder hold without compressing the IMU integration clock.
    val maximumCycleNs: Long get() = (profile.maximumRepMs + 3_000L) * 1_000_000L
    val candidateStartNs: Long? get() = startNs.takeIf { phase == Phase.RISE || phase == Phase.LOWER }
    var lastMotionNs: Long = 0
        private set

    fun setEndCandidateNs(targetReached: Boolean): Long? = candidateStartNs?.takeUnless {
        // Braking after the final press can look like the start of a new squat. A quiet
        // wrist after the planned count should not wait out that unfinished squat.
        targetReached && phase == Phase.RISE && (lastNs ?: 0L) - lastMotionNs >= 800_000_000L
    }

    fun reset() {
        lastNs = null
        lastMotionNs = 0
        rack = null
        counted = false
        isolatedPress = false
        velocity = 0.0
        smoothedVelocity = 0.0
        height = 0.0
        stillSeconds = 0.0
        rackStillSeconds = 0.0
        accelerationActivity = 0.0
        turnActivity = 0.0
        seekSquat(0)
    }

    fun prime(samples: Iterable<SensorSample>) {
        for (sample in samples) add(sample)
        // Keep the measured gravity and rack reference, but discard preparation motion.
        counted = false
        lastMotionNs = 0
        velocity = 0.0
        smoothedVelocity = 0.0
        height = 0.0
        seekSquat(lastNs ?: 0)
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
        if (previous == null || now - previous > GAP_NS) {
            reset()
            if (magnitude in 7.0..13.0) {
                up[0] = ax / magnitude
                up[1] = ay / magnitude
                up[2] = az / magnitude
                gravity = magnitude
                lastNs = now
            }
            return null
        }
        val dt = (now - previous) / 1e9
        lastNs = now

        // Rotate the gravity axis with the gyroscope before projecting the accelerometer.
        val x = up[0] - (wy * up[2] - wz * up[1]) * dt
        val y = up[1] - (wz * up[0] - wx * up[2]) * dt
        val z = up[2] - (wx * up[1] - wy * up[0]) * dt
        val gravityError = abs(magnitude - gravity)
        stillSeconds = if (gravityError < 0.10 && gyro < 0.15) stillSeconds + dt else 0.0
        val still = stillSeconds + 1e-9 >= STILL_HOLD_S
        val correction = if (gravityError < 0.70) dt / (if (still) 0.30 else 8.0) else 0.0
        val gx = x + (ax / magnitude - x) * correction
        val gy = y + (ay / magnitude - y) * correction
        val gz = z + (az / magnitude - z) * correction
        val norm = sqrt(gx * gx + gy * gy + gz * gz)
        if (!norm.isFinite() || norm == 0.0) {
            reset()
            return null
        }
        up[0] = gx / norm
        up[1] = gy / norm
        up[2] = gz / norm
        val verticalAcceleration = ax * up[0] + ay * up[1] + az * up[2] - gravity

        val activityWeight = dt / (0.12 + dt)
        accelerationActivity += (abs(verticalAcceleration) - accelerationActivity) * activityWeight
        turnActivity += (gyro - turnActivity) * activityWeight
        if (turnActivity >= 0.25 || accelerationActivity >= 0.25) lastMotionNs = now

        // Leak both integrals to keep residual sensor bias from accumulating across the set.
        if (still && abs(velocity) < 0.30) {
            gravity += (magnitude - gravity) * dt / 0.40
            velocity = 0.0
        }
        velocity = velocity * exp(-dt / 1.8) + verticalAcceleration * dt
        smoothedVelocity += (velocity - smoothedVelocity) * dt / (0.045 + dt)
        height = height * exp(-dt / 3.0) + smoothedVelocity * dt

        val forearm = abs(up[1])
        rackStillSeconds = if (abs(verticalAcceleration) < 0.24 && gyro < 0.20) rackStillSeconds + dt else 0.0
        if (!counted && phase == Phase.SEEK_SQUAT && rackStillSeconds + 1e-9 >= RACK_HOLD_S) {
            rack = forearm
            seekSquat(now)
        }
        val rackForearm = rack ?: return null
        if (candidateStartNs != null && now - startNs > maximumCycleNs) seekSquat(now)
        if (startedDown && phase == Phase.SEEK_SQUAT && still) seekSquat(now)

        when (phase) {
            Phase.SEEK_SQUAT -> {
                if (height >= startHeight) seekSquat(now)
                if (verticalAcceleration < -0.22 && abs(forearm - rackForearm) < 0.065) {
                    if (!startedDown) startNs = now
                    startedDown = true
                }
                // A shoulder press without a squat can only rearm on a return to the rack.
                if (!startedDown && forearm > rackForearm + 0.12) {
                    if (!counted) isolatedPress = true
                    phase = Phase.REARM
                }
                if (startedDown && startHeight - height >= SQUAT_DROP && smoothedVelocity < -0.04 &&
                    forearm < rackForearm + 0.26) {
                    lowHeight = height
                    lowForearm = forearm
                    phase = Phase.RISE
                }
            }
            Phase.RISE -> {
                if (height <= lowHeight) {
                    lowHeight = height
                    lowForearm = forearm
                }
                peakSpeed = maxOf(peakSpeed, smoothedVelocity)
                if (height - lowHeight >= OVERHEAD_RISE && forearm > rackForearm + 0.10 &&
                    forearm > lowForearm + 0.05) {
                    topHeight = height
                    topNs = now
                    phase = Phase.LOWER
                }
            }
            Phase.LOWER -> {
                if (height >= topHeight) {
                    topHeight = height
                    topNs = now
                }
                val rise = topHeight - lowHeight
                val drop = topHeight - height
                if (drop >= maxOf(MIN_RETURN, RETURN_FRACTION * rise) && forearm < rackForearm + 0.17 &&
                    now - startNs >= profile.minimumRepMs * 1_000_000L) {
                    phase = Phase.REARM
                    counted = true
                    isolatedPress = false
                    return ProfiledMotionRepEvent(
                        startNs, topNs, now, (now - startNs) / 1_000_000L,
                        peakSpeed, rise + drop, 0.0, confidence = 0.65,
                    )
                }
            }
            Phase.REARM -> {
                if (forearm < rackForearm + 0.035) seekSquat(now)
            }
        }
        return null
    }

    private fun seekSquat(now: Long) {
        phase = Phase.SEEK_SQUAT
        startHeight = height
        startNs = now
        startedDown = false
        peakSpeed = 0.0
    }
}
