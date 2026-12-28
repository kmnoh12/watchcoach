package dev.kyungmin.watchcoach.phone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.kyungmin.watchcoach.core.LiveStairs

/** The steps on real stairs the watch told last. Only for the 3D: the workout's record never reads it. */
object LiveStairsState {
    var latest by mutableStateOf<LiveStairs?>(null)
        private set

    @Synchronized fun receive(payload: String) {
        val next = LiveStairs.decode(payload) ?: return
        latest = latest?.newer(next) ?: next
    }
}
