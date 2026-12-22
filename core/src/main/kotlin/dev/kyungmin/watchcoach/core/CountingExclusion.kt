package dev.kyungmin.watchcoach.core

/**
 * A stretch of one recording during which the watch was not counting because a set value was being edited: every sample
 * after [afterNs] up to and including [untilNs]. The samples stay in the recording; the replay leaves them out and, like the
 * watch, starts counting afresh behind them.
 */
data class CountingExclusion(val afterNs: Long, val untilNs: Long) {
    init { require(afterNs >= 0 && untilNs >= afterNs) }
    operator fun contains(timestampNs: Long) = timestampNs > afterNs && timestampNs <= untilNs

    companion object {
        const val PAYLOAD_KEY = "countingExclusions"

        fun encode(items: List<CountingExclusion>): String = items.joinToString(",") { "${it.afterNs}-${it.untilNs}" }

        /** Recordings made before this mark existed have none; an unreadable mark counts as none, so the recording stays usable. */
        fun decode(text: String?): List<CountingExclusion> = if (text.isNullOrBlank()) emptyList() else runCatching {
            text.split(',').map { part -> part.split('-').let { require(it.size == 2); CountingExclusion(it[0].toLong(), it[1].toLong()) } }
        }.getOrDefault(emptyList())

        /** The counted stretches in order, cut wherever the watch stopped counting even if no sample arrived meanwhile. */
        fun countedSegments(records: List<SensorCaptureRecord>, exclusions: List<CountingExclusion>): List<List<SensorCaptureRecord>> {
            if (exclusions.isEmpty()) return listOf(records)
            val segments = mutableListOf<MutableList<SensorCaptureRecord>>()
            var previousNs: Long? = null
            for (record in records) {
                val t = record.sample.timestampNs
                if (exclusions.any { t in it }) continue
                if (previousNs == null || exclusions.any { previousNs!! <= it.afterNs && t > it.untilNs }) segments += mutableListOf<SensorCaptureRecord>()
                segments.last() += record
                previousNs = t
            }
            return segments
        }

        /** Whether the watch was still counting when the last counted sample arrived, not cut off by an edit that stayed open. */
        fun endsCounting(counted: List<SensorCaptureRecord>, exclusions: List<CountingExclusion>): Boolean =
            counted.lastOrNull()?.let { last -> exclusions.none { it.afterNs >= last.sample.timestampNs } } ?: true

        /** The segments moved together with one normal sample step between them, so signal quality sees no false sensor gap. */
        fun joined(segments: List<List<SensorCaptureRecord>>, stepNs: Long): List<SensorCaptureRecord> {
            if (segments.size < 2) return segments.firstOrNull().orEmpty()
            var shift = 0L
            var lastNs: Long? = null
            return segments.flatMap { segment ->
                lastNs?.let { shift = segment.first().sample.timestampNs - it - stepNs }
                segment.map { it.copy(sample = it.sample.copy(timestampNs = it.sample.timestampNs - shift),
                    accelerationTimestampNs = it.accelerationTimestampNs?.minus(shift), gyroscopeTimestampNs = it.gyroscopeTimestampNs?.minus(shift)) }
                    .also { lastNs = it.last().sample.timestampNs }
            }
        }
    }
}
