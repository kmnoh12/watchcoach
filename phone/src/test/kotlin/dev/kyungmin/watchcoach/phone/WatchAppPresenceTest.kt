package dev.kyungmin.watchcoach.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchAppPresenceTest {
    private val nodes = listOf("galaxy-watch")

    @Test fun noWatchStaysHiddenAndPairingAloneDoesNotMeanConnected() {
        val presence = WatchAppPresence(capabilityRequired = false)
        assertNull(presence.status(emptyList(), emptySet(), 0, hasUsedWatch = false))
        assertNull(presence.status(nodes, emptySet(), 6_000, hasUsedWatch = false))
        assertNull(presence.status(nodes, emptySet(), 12_000, hasUsedWatch = false))
    }

    @Test fun olderWatchReplyKeepsConnectionThroughBriefSilence() {
        val presence = WatchAppPresence(capabilityRequired = false)
        presence.recordReply(nodes.first(), 0)
        assertFalse(presence.needsProbe(nodes.first(), 6_000))
        assertTrue(presence.needsProbe(nodes.first(), 30_000))
        assertEquals(WatchAppStatus.Connected, presence.status(nodes, null, 30_000, hasUsedWatch = true))
        assertEquals(WatchAppStatus.Connected, presence.status(emptyList(), emptySet(), 36_000, hasUsedWatch = true))
        assertEquals(WatchAppStatus.Disconnected, presence.status(emptyList(), emptySet(), 48_000, hasUsedWatch = true))
    }

    @Test fun playBuildRequiresTwoSuccessfulScansForTheSameMissingNode() {
        val presence = WatchAppPresence(capabilityRequired = true)
        assertNull(presence.status(nodes, emptySet(), 0, hasUsedWatch = false))
        assertNull(presence.status(nodes, null, 6_000, hasUsedWatch = false))
        assertNull(presence.status(nodes, emptySet(), 12_000, hasUsedWatch = false))
        val replacement = listOf("watch-2")
        assertNull(presence.status(replacement, emptySet(), 18_000, hasUsedWatch = false))
        assertEquals(WatchAppStatus.Missing("watch-2"),
            presence.status(replacement, emptySet(), 24_000, hasUsedWatch = false))
        assertEquals(WatchAppStatus.Connected,
            presence.status(replacement + nodes, nodes.toSet(), 30_000, hasUsedWatch = false))
    }

    @Test fun legacyReplyAlsoOverridesThePlayBuildMissingState() {
        val presence = WatchAppPresence(capabilityRequired = true)
        assertNull(presence.status(nodes, emptySet(), 0, hasUsedWatch = false))
        presence.recordReply(nodes.first(), 2_000)
        assertEquals(WatchAppStatus.Connected, presence.status(nodes, emptySet(), 6_000, hasUsedWatch = false))
    }
}
