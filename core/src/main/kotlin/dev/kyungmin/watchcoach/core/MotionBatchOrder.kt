package dev.kyungmin.watchcoach.core

import java.util.PriorityQueue

/** Merges ordered per-sensor streams coming from separate hardware FIFOs. */
class MotionBatchOrder<T> {
    private data class Entry<T>(val timestampNs: Long, val accelerometer: Boolean, val value: T)

    private val pending = PriorityQueue(compareBy<Entry<T>> { it.timestampNs }.thenBy { !it.accelerometer })
    private var accelerationThrough = Long.MIN_VALUE
    private var gyroscopeThrough = Long.MIN_VALUE
    private var deliveredThrough = Long.MIN_VALUE
    private var deliveredGyroscope = false

    fun add(timestampNs: Long, accelerometer: Boolean, value: T): Boolean {
        if (timestampNs < deliveredThrough || timestampNs == deliveredThrough && (deliveredGyroscope || accelerometer)) return false
        pending.add(Entry(timestampNs, accelerometer, value))
        if (accelerometer) accelerationThrough = maxOf(accelerationThrough, timestampNs)
        else gyroscopeThrough = maxOf(gyroscopeThrough, timestampNs)
        return true
    }

    fun drain(throughNs: Long, deliver: (T) -> Unit) {
        val sharedThrough = minOf(accelerationThrough, gyroscopeThrough)
        val until = maxOf(sharedThrough, throughNs)
        while (pending.peek()?.timestampNs?.let { it <= until } == true) {
            val entry = pending.remove()
            deliveredThrough = entry.timestampNs
            deliveredGyroscope = !entry.accelerometer
            deliver(entry.value)
        }
    }

    fun clear() {
        pending.clear()
        accelerationThrough = Long.MIN_VALUE
        gyroscopeThrough = Long.MIN_VALUE
        deliveredThrough = Long.MIN_VALUE
        deliveredGyroscope = false
    }

    fun firstPendingNs(): Long? = pending.peek()?.timestampNs
}
