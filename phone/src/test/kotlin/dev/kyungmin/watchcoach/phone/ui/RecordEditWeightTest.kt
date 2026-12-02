package dev.kyungmin.watchcoach.phone.ui

import dev.kyungmin.watchcoach.core.cleanWeightText

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** QA2-07: the record edit sheet showed a 50 lb stack as "22.67961..." kg; it now rounds like the rest of the app. */
class RecordEditWeightTest {
    private val fiftyPounds = 50 / 2.20462

    @Test fun poundStackShowsRoundedAndAnUntouchedFieldKeepsTheStoredValue() {
        val shown = cleanWeightText(fiftyPounds)
        assertEquals("22.7", shown)
        val row = RecordEditRow(0, 0, "머신", "1세트", showsWeight = true, weight = shown, reps = "10")
        assertEquals(fiftyPounds, row.weightToSave(fiftyPounds)!!, 0.0)
    }

    @Test fun anEditedFieldSavesWhatWasTyped() {
        val row = RecordEditRow(0, 0, "머신", "1세트", showsWeight = true, weight = cleanWeightText(fiftyPounds), reps = "10")
        row.weight = "25"
        assertEquals(25.0, row.weightToSave(fiftyPounds)!!, 0.0)
        row.weight = "1.2.3"
        assertNull(row.weightToSave(fiftyPounds))
    }

    @Test fun aPoundWorkoutShowsAndTakesPounds() {
        assertEquals("50", recordEditWeightText(fiftyPounds, usePounds = true))
        assertEquals("22.7", recordEditWeightText(fiftyPounds, usePounds = false))
        val row = RecordEditRow(0, 0, "머신", "1세트", showsWeight = true, weight = "50", reps = "10", usePounds = true)
        assertEquals("lb", row.weightUnit)
        assertEquals(fiftyPounds, row.weightToSave(fiftyPounds)!!, 0.0)
        row.weight = "60"
        assertEquals(60 / 2.20462, row.weightToSave(fiftyPounds)!!, 1e-12)
        assertEquals("kg", RecordEditRow(0, 0, "머신", "1세트", showsWeight = true, weight = "30", reps = "10").weightUnit)
    }

    @Test fun openingAndSavingAPoundRecordNeverMovesTheStoredKg() {
        val stored = listOf(50 / 2.20462, 22.5, 60 / 2.20462, 1.25, 100.0, 0.4)
        for (kg in stored) for (pounds in listOf(true, false)) {
            val shown = recordEditWeightText(kg, pounds)
            val row = RecordEditRow(0, 0, "머신", "1세트", showsWeight = true, weight = shown, reps = "10", usePounds = pounds)
            assertEquals("kg=$kg pounds=$pounds", kg, row.weightToSave(kg)!!, 0.0)
        }
    }

    @Test fun wholeNumbersStayWholeAndBodyweightSetsHaveNoWeight() {
        assertEquals("60", cleanWeightText(60.0))
        assertEquals("62.5", cleanWeightText(62.5))
        assertNull(RecordEditRow(0, 0, "풀업", "1세트", showsWeight = false, weight = "", reps = "8").weightToSave(null))
    }
}
