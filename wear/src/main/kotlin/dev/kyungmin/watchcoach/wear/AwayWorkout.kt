package dev.kyungmin.watchcoach.wear

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * The workout while the phone is out of reach. The phone leaves its coming sets here ([WatchPlan]); once it stops
 * answering, the watch follows them with the same rules and keeps what it did, in order, until the phone has stored it.
 * The plan and the finished attempts have their own file; [state] is saved with the runtime, in one write.
 */
internal class AwayWorkout(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private data class Kept(val session: String, val seq: Long, val entry: AwayEntry)

    /** The watch goes on by itself and has not yet been put right by the phone. */
    var active = false; private set
    private var seq = 0L
    val steppedAtMs get() = seq
    private var answered = 0L
    private var phoneIsHere = false
    private val kept = mutableListOf<Kept>()
    private var plan: WatchPlan? = null
    private var planText: String? = null

    fun state(): JSONObject = JSONObject().put("active", active).put("seq", seq).put("answered", answered).put("here", phoneIsHere)
        .put("entries", JSONArray(kept.map { JSONObject().put("session", it.session).put("seq", it.seq).put("entry", it.entry.encode()) }))

    fun restore(state: JSONObject?) {
        kept.clear()
        active = state?.optBoolean("active") == true
        seq = state?.optLong("seq") ?: 0; answered = state?.optLong("answered") ?: 0; phoneIsHere = state?.optBoolean("here") == true
        val rows = state?.optJSONArray("entries") ?: return
        for (i in 0 until rows.length()) rows.getJSONObject(i).let { kept += Kept(it.getString("session"), it.getLong("seq"), AwayEntry.decode(it.getString("entry"))) }
    }

    /** Decoded once per plan, never for drawing. */
    fun plan(sessionId: String): WatchPlan? {
        val text = prefs.getString(KEY_PLAN, null)
        if (text != planText) { plan = text?.let { runCatching { WatchPlan.decode(it) }.getOrNull() }; planText = text }
        return plan?.takeIf { sessionId.isNotBlank() && it.sessionId == sessionId }
    }

    private fun marks(sessionId: String) = prefs.getStringSet(KEY_DONE, null).orEmpty().filterTo(mutableSetOf()) { it.startsWith("$sessionId|") }
    private fun mark(sessionId: String, setId: String, attemptId: String) = "$sessionId|$setId|$attemptId"
    fun isDone(sessionId: String, setId: String, attemptId: String) = mark(sessionId, setId, attemptId) in prefs.getStringSet(KEY_DONE, null).orEmpty()

    /** An attempt this watch finished stays finished for it, also before the phone's next plan says so. */
    fun markDone(sessionId: String, setId: String, attemptId: String, done: Boolean) {
        if (setId.isBlank() || isDone(sessionId, setId, attemptId) == done) return
        val marks = marks(sessionId)
        if (done) marks += mark(sessionId, setId, attemptId) else marks -= mark(sessionId, setId, attemptId)
        prefs.edit().putStringSet(KEY_DONE, marks).commit()
    }

    /** The plan standing at one of its sets, which is being done; null when the phone never told about that set. */
    fun at(sessionId: String, setId: String, attemptId: String): WorkoutSnapshot? {
        val snapshot = plan(sessionId)?.snapshot ?: return null
        val set = snapshot.plannedSets.singleOrNull { setId.isNotBlank() && it.setId == setId && it.attemptId == attemptId } ?: return null
        val marks = marks(sessionId)
        return snapshot.copy(exerciseIndex = set.exerciseIndex, setIndex = set.setIndex, plannedSets = snapshot.plannedSets.map {
            it.copy(completed = if (it === set) false else it.completed || mark(sessionId, it.setId, it.attemptId) in marks)
        })
    }

    fun begin() { if (!active) { active = true; step() } }
    /** Every step on the watch: the phone's older answers no longer describe where it is. */
    fun step() { seq = maxOf(seq + 1, System.currentTimeMillis()); phoneIsHere = false }
    fun end() { active = false }

    fun keep(sessionId: String, entry: AwayEntry) {
        if (kept.any { it.session == sessionId && it.entry.id == entry.id }) return
        step(); kept += Kept(sessionId, seq, entry)
    }

    fun hasEntries() = kept.isNotEmpty()
    fun unanswered() = kept.isNotEmpty() || active && answered != seq
    /** The phone knows this moment, so what it says now is newer. [counting]: a set in progress is only left when the phone is at it. */
    fun caughtUp(sessionId: String, counting: Boolean) = kept.none { it.session == sessionId } && answered == seq && (phoneIsHere || !counting)

    fun report(sessionId: String, position: AwayReport): AwayReport? {
        if (!unanswered()) return null
        val session = kept.firstOrNull()?.session ?: sessionId
        val entries = kept.filter { it.session == session }.map { it.entry }
        return if (active && session == sessionId) position.copy(seq = seq, entries = entries) else AwayReport(session, seq, entries = entries)
    }

    fun acknowledge(ack: AwayAck, sessionId: String) {
        kept.removeAll { it.session == ack.sessionId && it.seq <= ack.seq }
        if (ack.sessionId == sessionId && ack.seq == seq) { answered = seq; phoneIsHere = ack.here }
    }

    companion object {
        private const val PREFS = "away-workout"
        private const val KEY_PLAN = "plan"
        private const val KEY_DONE = "done"
        const val KEY_STATE = "away"

        fun waiting(runtime: JSONObject?): Boolean = (runtime?.optJSONObject(KEY_STATE)?.optJSONArray("entries")?.length() ?: 0) > 0

        /** Stores the phone's plan and returns its fingerprint for the answer; null when it is damaged. */
        fun receive(context: Context, payload: String): String? = runCatching {
            val incoming = WatchPlan.decode(payload)
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val held = prefs.getString(KEY_PLAN, null)?.split('|', limit = 5)
            // A plan that was overtaken on the way must not replace the newer one.
            if (held != null && held[1] == incoming.sessionId && held[2].toLong() > incoming.rev) return@runCatching held[3]
            check(prefs.edit().putString(KEY_PLAN, payload).commit())
            incoming.fingerprint
        }.getOrNull()

        fun fingerprint(context: Context): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PLAN, null)?.split('|', limit = 5)?.getOrNull(3).orEmpty()
    }
}
