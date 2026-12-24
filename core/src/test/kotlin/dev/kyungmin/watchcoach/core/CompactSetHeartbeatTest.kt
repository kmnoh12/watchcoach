package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompactSetHeartbeatTest {
    @Test
    fun `compact set is a separate field and leaves older heartbeat fields unchanged`() {
        val restOnly = WearSync.heartbeat("phone", compactRest = true, detectors = setOf("d1"), languageTag = "de")
        assertTrue(WearSync.supportsCompactRest(restOnly))
        assertFalse(WearSync.supportsCompactSet(restOnly))
        assertEquals(listOf("1", "phone", WearSync.parse(restOnly)[2], "COMPACT_REST_V1", "d1", "de"),
            WearSync.parse(restOnly))

        val both = WearSync.heartbeat(
            "phone", compactRest = true, detectors = setOf("d1"), languageTag = "de", compactSet = true,
        )
        val fields = WearSync.parse(both)
        assertTrue(WearSync.supportsCompactRest(both), "older watches still read field 3")
        assertTrue(WearSync.supportsCompactSet(both))
        assertEquals("COMPACT_REST_V1", fields[3])
        assertEquals("d1", fields[4])
        assertEquals("de", fields[5])
        assertEquals(WearSync.COMPACT_SET_V1, fields[6])
    }

    @Test
    fun `compact set is announced without language or rest capability`() {
        val onlySet = WearSync.heartbeat("phone", compactSet = true)
        val fields = WearSync.parse(onlySet)
        assertTrue(WearSync.supportsCompactSet(onlySet))
        assertFalse(WearSync.supportsCompactRest(onlySet))
        assertNull(WearSync.phoneLanguage(onlySet))
        assertEquals(emptySet(), WearSync.phoneDetectors(onlySet))
        assertEquals("", fields[3])
        assertEquals("", fields[4])
        assertEquals("", fields[5])
        assertEquals(WearSync.COMPACT_SET_V1, fields[6])

        val setWithDetector = WearSync.heartbeat("phone", detectors = setOf("d1"), compactSet = true)
        assertTrue(WearSync.supportsCompactSet(setWithDetector))
        assertNull(WearSync.phoneLanguage(setWithDetector))
        assertEquals(setOf("d1"), WearSync.phoneDetectors(setWithDetector))
        assertEquals(WearSync.COMPACT_SET_V1, WearSync.parse(setWithDetector)[6])
    }

    @Test
    fun `only phone heartbeats can announce compact set`() {
        assertFalse(WearSync.supportsCompactSet("1|watch|1|||de|COMPACT_SET_V1"))
        assertFalse(WearSync.supportsCompactSet("2|phone|1|||de|COMPACT_SET_V1"))
        assertFalse(WearSync.supportsCompactSet("1|phone|1|COMPACT_REST_V1|d1|de"))
        assertFalse(WearSync.supportsCompactSet("1|phone|1|COMPACT_REST_V1|d1|de|OTHER"))
    }
}
