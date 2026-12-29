package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.WeightUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchWeightTest {
    @Test fun poundsDisplayUsesPhoneRounding() {
        assertEquals("50", watchWeightText(50.0 / 2.20462, WeightUnit.LB))
        assertEquals("27.6", watchWeightText(12.5, WeightUnit.LB))
        assertEquals("226", watchWeightText(102.5, WeightUnit.LB))
        assertEquals("226", watchWeightInputText(102.5, WeightUnit.LB))
        assertEquals("12.56", watchWeightText(12.56, WeightUnit.KG))
    }

    @Test fun poundEntryConvertsBackToKgAndPreservesUntouchedWeight() {
        val storedKg = 12.5
        val initial = watchWeightInputText(storedKg, WeightUnit.LB)
        assertEquals("27.6", initial)
        assertEquals(storedKg, watchWeightToSave(initial, initial, storedKg, WeightUnit.LB)!!, 0.0)
        val editedKg = watchWeightToSave("52.5", initial, storedKg, WeightUnit.LB)!!
        assertEquals(52.5 / 2.20462, editedKg, 0.0)
        assertEquals("52.5", watchWeightInputText(editedKg, WeightUnit.LB))
        assertNull(watchWeightToSave("NaN", initial, storedKg, WeightUnit.LB))
    }

    @Test fun weightButtonsStepInTheDisplayedUnit() {
        val weightKg = 50.0 / 2.20462
        assertEquals(51.0 / 2.20462, stepWatchWeight(weightKg, 1, WeightUnit.LB), 1e-10)
        assertEquals(45.0 / 2.20462, stepWatchWeight(weightKg, -5, WeightUnit.LB), 1e-10)
        assertEquals(0.0, stepWatchWeight(weightKg, -100, WeightUnit.LB), 0.0)
        assertEquals(15.0, stepWatchWeight(10.0, 5, WeightUnit.KG), 0.0)
    }
}
