package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals

class WearSyncTest {
    @Test
    fun `new watch decodes old phone messages as kg`() {
        val legacy = "2|REST|session|bench|Bench|1|8|22.6796|90|12345|12||||||||||||5|1|||||||"
        val fields = WearSync.parse(legacy)
        assertEquals(31, fields.size)
        assertEquals(WeightUnit.KG to WeightUnit.KG, WearSync.weightUnits(fields))
        assertEquals(WeightUnit.KG to WeightUnit.KG, WearSync.weightUnits(WearSync.parse("1|SET|session|bench|1|8")))
        assertEquals(legacy, WearSync.withWeightUnits(legacy, WeightUnit.KG))
    }

    @Test
    fun `old watch reads the same command and kg weight from a new phone`() {
        val oldPhone = "2|REST|session|bench|Bench|1|8|22.6796|90|12345|12||||||||||||5|1|||||||"
        val fields = WearSync.parse(WearSync.withWeightUnits(oldPhone, WeightUnit.LB, WeightUnit.KG))
        // The released reader consumes positional fields 0 through 30 and ignores remaining fields.
        assertEquals(WearSync.parse(oldPhone), fields.take(31))
        assertEquals("REST", fields[1])
        assertEquals(22.6796, fields[7].toDouble())
        assertEquals(WeightUnit.LB to WeightUnit.KG, WearSync.weightUnits(fields))
        assertEquals(WeightUnit.KG to WeightUnit.LB,
            WearSync.weightUnits(WearSync.parse(WearSync.withWeightUnits(oldPhone, WeightUnit.KG, WeightUnit.LB))))
    }

    @Test
    fun `heartbeat contains only connection fields`() {
        val fields = WearSync.parse(WearSync.heartbeat("phone"))
        assertEquals(3, fields.size)
        assertEquals("1", fields[0])
        assertEquals("phone", fields[1])
        check(fields[2].toLong() > 0L)
    }

    @Test
    fun `live state exposes actual personal profile use without shifting legacy fields`() {
        val fields = WearSync.parse(
            WearSync.liveState(
                sessionId = "session-1",
                exerciseId = "external_rotation",
                exerciseName = "케이블 익스터널 로테이션",
                setIndex = 1,
                reps = 4,
                targetReps = 12,
                weightKg = 5.0,
                heartRate = 103,
                phase = "WORKING",
                recording = true,
                restEndAtMs = 0L,
                sampleCount = 120,
                trackingProfileId = "external-rotation+personal-1",
                personalized = true,
            ),
        )

        assertEquals("WORKING", fields[9])
        assertEquals("0", fields[12])
        assertEquals("120", fields[13])
        assertEquals("external-rotation+personal-1", fields[14])
        assertEquals("true", fields[15])
    }

    @Test
    fun `rest skipped flag appends additively without shifting legacy fields`() {
        val base = "2|SET|session|bench|Bench|1|8|22.5|90|0|12||||||||||||5|1|||||||"
        val flagged = WearSync.withRestSkipped(base)
        val fields = WearSync.parse(flagged)
        assertEquals(WearSync.parse(base), fields.take(31))
        kotlin.test.assertFalse(WearSync.restSkipped(WearSync.parse(base)))
        kotlin.test.assertTrue(WearSync.restSkipped(fields))
    }
}
