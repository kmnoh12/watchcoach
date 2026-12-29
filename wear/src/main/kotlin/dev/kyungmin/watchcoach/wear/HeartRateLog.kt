package dev.kyungmin.watchcoach.wear

import android.hardware.SensorManager
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/** Who measured a heart reading. Another sensor adds its name here and a factory in [HeartReading]. */
internal enum class HeartSource { ANDROID }

/** What the source itself says about a reading, in terms every source shares. */
internal enum class HeartTrust { OK, UNRELIABLE, NO_CONTACT }

/** One heart event as the sensor delivered it. [status] is the source's own code behind [trust]. */
internal data class HeartReading(
    val bpm: Float?,
    val measuredNs: Long,
    val arrivedNs: Long,
    val trust: HeartTrust,
    val status: Int,
    val source: HeartSource,
) {
    companion object {
        fun android(bpm: Float?, accuracy: Int, measuredNs: Long, arrivedNs: Long) = HeartReading(
            bpm, measuredNs, arrivedNs,
            when (accuracy) {
                in 1..3 -> HeartTrust.OK
                SensorManager.SENSOR_STATUS_NO_CONTACT -> HeartTrust.NO_CONTACT
                else -> HeartTrust.UNRELIABLE
            },
            accuracy, HeartSource.ANDROID,
        )
    }
}

/**
 * Every heart event and sensor switch since the last saved capture, so a set travels with the rest before it. Memory only
 * and bounded: it is written once, next to the capture it belongs to. Times are elapsed-realtime milliseconds, the clock of
 * the capture itself.
 */
internal class HeartRateLog {
    enum class Verdict { ACCEPTED, STALE, NO_VALUE, UNTRUSTED, SUSPECT, RESTART }
    enum class Mark { SENSOR_ON, SENSOR_OFF, SENSOR_RESTART, SET_START, SET_END, REST_START, PAUSE, READING_EXPIRED }

    private class Row(val atNs: Long, val mark: Mark?, val reading: HeartReading?, val verdict: Verdict?, val shown: Int, val phase: String)

    private val rows = ArrayDeque<Row>()
    private var dropped = 0
    /** The last sensor switch before the oldest row, so a continuous registration stays visible in every log. */
    private var earlierSwitch: Row? = null
    /** The capture of this workout the rows follow; blank before the first one. */
    var lastCaptureId = ""
        private set

    val isEmpty: Boolean get() = rows.isEmpty()
    val hasReadings: Boolean get() = rows.any { it.reading != null }

    fun add(reading: HeartReading, verdict: Verdict, shown: Int, phase: String) =
        append(Row(reading.arrivedNs, null, reading, verdict, shown, phase))

    fun mark(mark: Mark, atNs: Long) = append(Row(atNs, mark, null, null, 0, ""))

    private fun append(row: Row) {
        if (rows.size >= MAX_ROWS) { forget(rows.removeFirst()); dropped++ }
        rows.addLast(row)
    }

    private fun forget(row: Row) {
        if (row.mark == Mark.SENSOR_ON || row.mark == Mark.SENSOR_OFF) earlierSwitch = row
    }

    /** The rows now belong to a saved capture. */
    fun savedWith(captureId: String) { drop(); lastCaptureId = captureId }

    /** A new workout: nothing of the previous one may travel with it. */
    fun clear() { drop(); lastCaptureId = "" }

    private fun drop() { rows.forEach(::forget); rows.clear(); dropped = 0 }

    fun text(device: String): String = buildString {
        append("# watchcoach heart log 1; ").append(device.replace('\n', ' ')).append("; dropped=").append(dropped).append('\n')
        append("arrived_ms,measured_ms,event,bpm,trust,status,shown_bpm,phase,source\n")
        (listOfNotNull(earlierSwitch) + rows).forEach { row ->
            append(row.atNs / 1_000_000L).append(',')
            val reading = row.reading
            if (reading == null) append(',').append(row.mark).append(",,,,,,")
            else append(reading.measuredNs / 1_000_000L).append(',').append(row.verdict).append(',')
                .append(reading.bpm?.let { if (it.isFinite() && it == it.toInt().toFloat()) it.toInt().toString() else it.toString() }.orEmpty()).append(',')
                .append(reading.trust).append(',').append(reading.status).append(',').append(row.shown).append(',')
                .append(row.phase).append(',').append(reading.source)
            append('\n')
        }
    }

    fun encode(device: String): ByteArray = ByteArrayOutputStream().also { output ->
        GZIPOutputStream(output).use { it.write(text(device).toByteArray(Charsets.UTF_8)) }
    }.toByteArray()

    companion object {
        /** About 15 minutes at one reading a second. */
        const val MAX_ROWS = 900
    }
}
