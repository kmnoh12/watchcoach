package dev.kyungmin.watchcoach.wear

import android.content.Context

/**
 * The count the user set on the wrist during a set, kept with the measured count at that moment, so the reps done
 * after the correction are added to it. The screen shows it and the service sends it when the set ends by itself.
 */
internal class WristCount(context: Context) {
    private val prefs = context.getSharedPreferences("manual-count-drafts", Context.MODE_PRIVATE)

    fun set(sessionId: String, setId: String, attemptId: String, count: Int, measured: Int) {
        prefs.edit().putString("$sessionId:$setId:$attemptId", count.toString())
            .putString(key(sessionId, setId, attemptId), "$count,$measured").apply()
    }

    fun get(sessionId: String, setId: String, attemptId: String, measured: Int): Int? {
        val saved = prefs.getString(key(sessionId, setId, attemptId), null)?.split(',')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 2 } ?: return null
        return (saved[0] + (measured - saved[1]).coerceAtLeast(0)).coerceIn(0, 9_999)
    }

    private fun key(sessionId: String, setId: String, attemptId: String) = "$sessionId:$setId:$attemptId#set"
}
