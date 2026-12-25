package dev.kyungmin.watchcoach.wear

import android.hardware.SensorManager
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

        fun reset() {
            accepted = 0; unreliable = 0; noContact = 0; zeroOrInvalid = 0
            stale = 0; suspect = 0; restarts = 0; rawMin = Int.MAX_VALUE; rawMax = 0
        }

        private fun noteRaw(raw: Int) {
            if (raw in 20..240) {
                if (raw < rawMin) rawMin = raw
                if (raw > rawMax) rawMax = raw
            }
        }

        fun noteAccepted(raw: Int) { accepted += 1; noteRaw(raw) }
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
    private var lastHeartSentNs = 0L
    private var lastHeartSentPhase = ""

    fun clearLastSampleTimestamp() {
        lastHeartRateNs = null
    }

    fun resetReading() {
        lastHeartRateNs = null
        lastValidHeartRateNs = null
        heartGuard.reset()
        lastHeartSentNs = 0L
    }

    fun resetSession() {
        resetReading()
        sessionDiag.reset()
    }

    fun resetAll() {
        resetReading()
        setDiag.reset()
        sessionDiag.reset()
    }

    fun processSample(
        currentBpm: Int,
        reading: Float?,
        accuracy: Int,
        timestampNs: Long,
        nowNs: Long,
        sessionId: String,
        phaseLabel: String,
    ): Outcome {
        var heartRate = currentBpm
        val raw = reading?.takeIf { it.isFinite() && it in 20f..240f }?.toInt() ?: 0
        val ageMs = (nowNs - timestampNs) / 1_000_000L
        val staleEvent = timestampNs > 0L && (ageMs > HEART_MAX_EVENT_AGE_MS || ageMs < -1_000L)
        val reliableAccuracy = accuracy in 1..3
        var accepted = false
        var restartRaw: Int? = null
        when {
            raw == 0 -> {
                val noContact = accuracy == SensorManager.SENSOR_STATUS_NO_CONTACT
                setDiag.noteZero(noContact)
                sessionDiag.noteZero(noContact)
                heartRate = 0; lastHeartRateNs = null; lastValidHeartRateNs = null
            }
            staleEvent -> {
                setDiag.noteStale(raw)
                sessionDiag.noteStale(raw)
            }
            !reliableAccuracy -> {
                val noContact = accuracy == SensorManager.SENSOR_STATUS_NO_CONTACT
                setDiag.noteUnreliable(raw, noContact)
                sessionDiag.noteUnreliable(raw, noContact)
                val lastGood = lastValidHeartRateNs
                val expired = noContact || lastGood == null ||
                    (timestampNs > 0L && timestampNs - lastGood >= HEART_STALE_CLEAR_NS)
                if (expired) {
                    heartRate = 0; lastHeartRateNs = null; lastValidHeartRateNs = null
                }
            }
            else -> {
                // The optical sensor sometimes locks onto half the real rate; hold the last good value and, if it persists,
                // restart the sensor (what pause/resume does).
                val guarded = heartGuard.offer(timestampNs, raw)
                heartRate = guarded.stableBpm
                when (guarded.verdict) {
                    HeartRateGuard.Verdict.ACCEPTED -> {
                        setDiag.noteAccepted(raw)
                        sessionDiag.noteAccepted(raw)
                        lastHeartRateNs = timestampNs; lastValidHeartRateNs = timestampNs; accepted = true
                    }
                    HeartRateGuard.Verdict.SUSPECT -> {
                        setDiag.noteSuspect(raw)
                        sessionDiag.noteSuspect(raw)
                    }
                    HeartRateGuard.Verdict.RESTART_SENSOR -> {
                        setDiag.noteRestart(raw)
                        sessionDiag.noteRestart(raw)
                        restartRaw = raw
                    }
                }
            }
        }
        // One sample every few seconds is plenty for the phone's summary (it tolerates gaps up to 15 s) and saves the radio.
        val due = timestampNs - lastHeartSentNs >= HEART_SAMPLE_SEND_INTERVAL_NS || phaseLabel != lastHeartSentPhase
        val phonePayload = if (accepted && heartRate > 0 && reliableAccuracy && ageMs in 0..HEART_MAX_EVENT_AGE_MS && sessionId.isNotBlank() && due) {
            lastHeartSentNs = timestampNs
            lastHeartSentPhase = phaseLabel
            listOf("1", sessionId, timestampNs, heartRate, ageMs, accuracy, phaseLabel).joinToString("|")
        } else null
        return Outcome(heartRate = heartRate, restartRaw = restartRaw, phonePayload = phonePayload)
    }

    companion object {
        private const val HEART_MAX_EVENT_AGE_MS = 10_000L
        private const val HEART_STALE_CLEAR_NS = 15_000_000_000L
        private const val HEART_SAMPLE_SEND_INTERVAL_NS = 5_000_000_000L
    }
}
