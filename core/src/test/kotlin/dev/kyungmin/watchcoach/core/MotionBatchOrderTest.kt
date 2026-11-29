package dev.kyungmin.watchcoach.core

import kotlin.test.*

class MotionBatchOrderTest {
    @Test fun mergesGyroscopeFirstBatchesUsingTheOriginalSensorClock() {
        val order = MotionBatchOrder<String>()
        val seen = mutableListOf<String>()
        for (t in listOf(0L, 20L, 40L, 60L, 80L)) {
            assertTrue(order.add(t, false, "g$t"))
            order.drain(Long.MIN_VALUE, seen::add)
        }
        assertTrue(seen.isEmpty())
        for (t in listOf(0L, 20L, 40L, 60L, 80L)) {
            assertTrue(order.add(t, true, "a$t"))
            order.drain(Long.MIN_VALUE, seen::add)
        }
        assertEquals(listOf("a0", "g0", "a20", "g20", "a40", "g40", "a60", "g60", "a80", "g80"), seen)
        assertNull(order.firstPendingNs())
    }

    @Test fun flushDrainsTheTailAndResetPreventsCrossAttemptSamples() {
        val order = MotionBatchOrder<String>()
        val seen = mutableListOf<String>()
        order.add(20L, false, "last gyro")
        order.add(10L, true, "last acceleration")
        order.drain(Long.MIN_VALUE, seen::add)
        assertEquals(listOf("last acceleration"), seen)
        order.drain(Long.MAX_VALUE, seen::add)
        assertEquals(listOf("last acceleration", "last gyro"), seen)
        assertFalse(order.add(19L, true, "late acceleration"))
        order.add(30L, false, "old gyro")
        order.clear()
        order.drain(Long.MAX_VALUE, seen::add)
        assertEquals(listOf("last acceleration", "last gyro"), seen)
        assertTrue(order.add(1L, true, "new acceleration"))
    }
}
