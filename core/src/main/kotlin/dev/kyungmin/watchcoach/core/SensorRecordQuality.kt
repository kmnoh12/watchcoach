package dev.kyungmin.watchcoach.core

/** Missing legacy metadata is unknown; explicitly unusable acceleration is never silently reliable. */
object SensorRecordQuality {
    fun forCounting(record: SensorCaptureRecord): SensorSample =
        if (hasAccelerationFault(record)) record.sample.copy(sensorAccuracy = 0) else record.sample

    fun hasAccelerationFault(record: SensorCaptureRecord): Boolean {
        return hasAccelerationFault(record.accelerationAccuracy, record.accelerationTimestampNs, record.sample.timestampNs)
    }
    fun hasAccelerationFault(accelerationAccuracy: Int?, accelerationTimestampNs: Long?, gyroNs: Long): Boolean {
        if (accelerationAccuracy == 0) return true
        val accelerationNs = accelerationTimestampNs ?: return false
        return accelerationNs < 0 || accelerationNs > gyroNs || gyroNs - accelerationNs > MAX_ACCELERATION_AGE_NS
    }

    /**
     * A 25 Hz accelerometer with jitter is up to 48 ms old when the gyroscope reports, without any fault. The 40 ms used
     * before threw such samples away and reset the counters. Watch8 stamps both sensors alike (age 0), so it is unaffected.
     */
    internal const val MAX_ACCELERATION_AGE_NS = 50_000_000L
}
