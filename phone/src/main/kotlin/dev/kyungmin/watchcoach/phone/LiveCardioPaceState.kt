package dev.kyungmin.watchcoach.phone

import androidx.compose.runtime.mutableStateMapOf
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.LiveCardioPace

internal object LiveCardioPaceState {
    private val latest = mutableStateMapOf<String, LiveCardioPace>()

    fun value(id: String, settings: CardioSettings): Int? =
        latest[id]?.takeIf { it.matches(id, settings) }?.value

    @Synchronized fun receive(payload: String) {
        val next = LiveCardioPace.decode(payload) ?: return
        if ((latest[next.attemptId]?.at ?: -1L) > next.at) return
        latest[next.attemptId] = next
        if (latest.size > 4) latest.values.minByOrNull { it.at }?.let { latest.remove(it.attemptId) }
    }
}
