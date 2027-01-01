package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.HeartRateGuard

/**
 * Filters optical heart-rate samples, tracks per-set and per-session anomalies,
 * and decides when to restart the PPG sensor or emit a rate-limited sample to the phone.
 */
internal class WearHeartRateTracker {
    data class Outcome(
        val heartRate: Int,
        val restartRaw: Int? = null,
        val phonePayload: String? = null,
    )

    class Diagnostics {
        var accepted = 0; private set
        var unreliable = 0; private set
        var noContact = 0; private set
        var zeroOrInvalid = 0; private set
        var stale = 0; private set
        var suspect = 0; private set
        var restarts = 0; private set
        var rawMin = Int.MAX_VALUE; private set
        var rawMax = 0; private set
        var acceptedMin = Int.MAX_VALUE; private set
        var acceptedMax = 0; private set

        fun reset() {
            accepted = 0; unreliable = 0; noContact = 0; zeroOrInvalid = 0
            stale = 0; suspect = 0; restarts = 0; rawMin = Int.MAX_VALUE; rawMax = 0
            acceptedMin = Int.MAX_VALUE; acceptedMax = 0
        }

        private fun noteRaw(raw: Int) {
            if (raw in 20..240) {
                if (raw < rawMin) rawMin = raw
                if (raw > rawMax) rawMax = raw
            }
        }

        fun noteAccepted(raw: Int) {
            accepted += 1
            noteRaw(raw)
            acceptedMin = minOf(acceptedMin, raw)
            acceptedMax = maxOf(acceptedMax, raw)
        }
        fun noteUnreliable(raw: Int, isNoContact: Boolean) {
            unreliable += 1; if (isNoContact) noContact += 1; noteRaw(raw)
        }
        fun noteZero(isNoContact: Boolean) { zeroOrInvalid += 1; if (isNoContact) noContact += 1 }
        fun noteStale(raw: Int) { stale += 1; noteRaw(raw) }
        fun noteSuspect(raw: Int) { suspect += 1; noteRaw(raw) }
        fun noteRestart(raw: Int) { restarts += 1; noteRaw(raw) }

        val total: Int get() = accepted + unreliable + zeroOrInvalid + stale + suspect + restarts
        val hasAnomaly: Boolean get() =
            unreliable > 0 || noContact > 0 || zeroOrInvalid > 0 || stale > 0 || suspect > 0 || restarts > 0 || accepted == 0

        fun format(): String {
            val range = if (rawMax > 0) "$rawMin..$rawMax" else "none"
            return "acc=$accepted raw=$range un=$unreliable nc=$noContact z=$zeroOrInvalid st=$stale sus=$suspect rst=$restarts"
        }
    }

    var lastHeartRateNs: Long? = null
        private set
    private var lastValidHeartRateNs: Long? = null
    private val heartGuard = HeartRateGuard()
    val setDiag = Diagnostics()
    val sessionDiag = Diagnostics()
    val log = HeartRateLog()
    private var lastHeartSentNs = 0L
    private var lastHeartSentPhase = ""

    // The capture contains filtered set readings only. Keep the preceding minute in memory,
    // using callback time so a stale sensor event cannot masquerade as a fresh reading.
    private data class RestSample(val timeNs: Long, val raw: Int, val accepted: Boolean)
    private val restSamples = ArrayDeque<RestSample>()
    private var beforeSet = ""

    fun beginSet(nowNs: Long) {
        setDiag.reset()
        log.mark(HeartRateLog.Mark.SET_START, nowNs)
        // Oldest first. "-" means no callback, 0 an invalid reading, "!" at least one rejection.
        beforeSet = (6 downTo 1).joinToString(",") { bucket ->
            val samples = restSamples.filter { nowNs - it.timeNs in (bucket - 1) * TEN_SECONDS_NS until bucket * TEN_SECONDS_NS }
            if (samples.isEmpty()) return@joinToString "-"
            val low = samples.minOf { it.raw }
            val high = samples.maxOf { it.raw }
            val range = if (low == high) "$low" else "$low..$high"
            if (samples.any { !it.accepted }) "$range!" else range
        }
        restSamples.clear()
    }

    fun lowSetDetail(setIndex: Int): String? {
        // Use the guard's existing baseline floor only to select diagnostics, never to alter BPM.
        if (setDiag.acceptedMin >= HeartRateGuard.BASELINE_FLOOR) return null
        return "set=${setIndex + 1} pre10=$beforeSet accepted=${setDiag.acceptedMin}..${setDiag.acceptedMax}"
    }

    fun clearLastSampleTimestamp() {
        lastHeartRateNs = null
    }

    fun expireIfSilent(nowNs: Long): Boolean {
        val last = lastValidHeartRateNs ?: return false
        if (nowNs - last < HEART_STALE_CLEAR_NS) return false
        log.mark(HeartRateLog.Mark.READING_EXPIRED, nowNs)
        clearAcceptedReading()
        return true
    }

    private fun clearAcceptedReading() {
        lastHeartRateNs = null
        lastValidHeartRateNs = null
    }

    fun resetReading() {
        restSamples.clear()
        clearAcceptedReading()
        heartGuard.reset()
        lastHeartSentNs = 0L
    }

    fun resetSession() {
        resetReading()
        log.clear()
        beforeSet = ""
        sessionDiag.reset()
    }

    fun resetAll() {
        resetSession()
        setDiag.reset()
    }

    fun processSample(
        currentBpm: Int,
        reading: HeartReading,
        sessionId: String,
        phaseLabel: String,
    ): Outcome {
        val timestampNs = reading.measuredNs
        val nowNs = reading.arrivedNs
        var heartRate = if (expireIfSilent(nowNs)) 0 else currentBpm
        val raw = reading.bpm?.takeIf { it.isFinite() && it in 20f..240f }?.toInt() ?: 0
        val ageMs = (nowNs - timestampNs) / 1_000_000L
        val staleEvent = timestampNs > 0L && (ageMs > HEART_MAX_EVENT_AGE_MS || ageMs < -1_000L)
        val reliable = reading.trust == HeartTrust.OK
        val noContact = reading.trust == HeartTrust.NO_CONTACT
        if (!staleEvent && noContact) heartGuard.interruptSuspectRun()
        val verdict: HeartRateLog.Verdict
        var restartRaw: Int? = null
        when {
            staleEvent -> {
                verdict = HeartRateLog.Verdict.STALE
                setDiag.noteStale(raw)
                sessionDiag.noteStale(raw)
            }
            raw == 0 -> {
                verdict = HeartRateLog.Verdict.NO_VALUE
                setDiag.noteZero(noContact)
                sessionDiag.noteZero(noContact)
                heartRate = 0
                clearAcceptedReading()
            }
            !reliable -> {
                verdict = HeartRateLog.Verdict.UNTRUSTED
                setDiag.noteUnreliable(raw, noContact)
                sessionDiag.noteUnreliable(raw, noContact)
                if (noContact || lastValidHeartRateNs == null) {
                    heartRate = 0
                    clearAcceptedReading()
                }
            }
            else -> {
                // The optical sensor sometimes locks onto half the real rate; hold the last good value and, if it persists,
                // restart the sensor (what pause/resume does).
                val guarded = heartGuard.offer(timestampNs, raw)
                verdict = when (guarded.verdict) {
                    HeartRateGuard.Verdict.ACCEPTED -> {
                        heartRate = guarded.stableBpm
                        setDiag.noteAccepted(raw)
                        sessionDiag.noteAccepted(raw)
                        lastHeartRateNs = timestampNs; lastValidHeartRateNs = timestampNs
                        HeartRateLog.Verdict.ACCEPTED
                    }
                    HeartRateGuard.Verdict.SUSPECT -> {
                        setDiag.noteSuspect(raw)
                        sessionDiag.noteSuspect(raw)
                        HeartRateLog.Verdict.SUSPECT
                    }
                    HeartRateGuard.Verdict.RESTART_SENSOR -> {
                        setDiag.noteRestart(raw)
                        sessionDiag.noteRestart(raw)
                        restartRaw = raw
                        HeartRateLog.Verdict.RESTART
                    }
                }
            }
        }
        val accepted = verdict == HeartRateLog.Verdict.ACCEPTED
        log.add(reading, verdict, heartRate, phaseLabel)
        if (phaseLabel == "RESTING") {
            while (restSamples.isNotEmpty() && (nowNs - restSamples.first().timeNs >= 6 * TEN_SECONDS_NS || restSamples.size >= 300)) {
                restSamples.removeFirst()
            }
            restSamples.addLast(RestSample(nowNs, raw, accepted))
        }
        // One sample every few seconds is plenty for the phone's summary (it tolerates gaps up to 15 s) and saves the radio.
        val due = timestampNs - lastHeartSentNs >= HEART_SAMPLE_SEND_INTERVAL_NS || phaseLabel != lastHeartSentPhase
        val phonePayload = if (accepted && heartRate > 0 && ageMs in 0..HEART_MAX_EVENT_AGE_MS && sessionId.isNotBlank() && due) {
            lastHeartSentNs = timestampNs
            lastHeartSentPhase = phaseLabel
            listOf("1", sessionId, timestampNs, heartRate, ageMs, reading.status, phaseLabel).joinToString("|")
        } else null
        return Outcome(heartRate = heartRate, restartRaw = restartRaw, phonePayload = phonePayload)
    }

    companion object {
        private const val TEN_SECONDS_NS = 10_000_000_000L
        private const val HEART_MAX_EVENT_AGE_MS = 10_000L
        private const val HEART_STALE_CLEAR_NS = 15_000_000_000L
        private const val HEART_SAMPLE_SEND_INTERVAL_NS = 5_000_000_000L
    }
}
