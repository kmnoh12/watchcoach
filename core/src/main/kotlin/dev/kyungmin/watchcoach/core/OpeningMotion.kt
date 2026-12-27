package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A wrist turning once to grip a handle can look like a return when a filtered signal
 * decays back to zero. Before accepting a first rep, require independent evidence:
 * a change in acceleration magnitude or a reversal of the integrated rotation.
 * This check uses no learned axis and queues no additional reps.
 */
internal class OpeningMotion {
    private var previousNs: Long? = null
    private var x = 0.0
    private var y = 0.0
    private var z = 0.0
    private var farthest = 0.0
    var confirmed = false
        private set

    fun reset() {
        previousNs = null
        x = 0.0
        y = 0.0
        z = 0.0
        farthest = 0.0
        confirmed = false
    }

    fun observe(sample: SensorSample) {
        if (confirmed) return
        val previous = previousNs
        previousNs = sample.timestampNs
        if (previous == null) return

        val seconds = (sample.timestampNs - previous) / 1e9
        x += sample.gyroscopeX * seconds
        y += sample.gyroscopeY * seconds
        z += sample.gyroscopeZ * seconds
        val distance = sqrt(x * x + y * y + z * z)
        farthest = maxOf(farthest, distance)
        val reversed = farthest > 0.0 && distance <= farthest / 2
        val accelerated = abs(sample.accelerationMagnitude - 9.80665) >= ProfiledMotionRepDetector.MOTION_ACCELERATION_FLOOR
        confirmed = reversed || accelerated
    }
}
