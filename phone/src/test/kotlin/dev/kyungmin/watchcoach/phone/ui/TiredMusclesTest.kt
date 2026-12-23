package dev.kyungmin.watchcoach.phone.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TiredMusclesTest {
    @Test fun aBackDayNamesThreeDifferentMusclesNotTheLatsAndTeresMajorTwice() {
        val pull = mapOf("대원근" to 0.9, "후면어깨" to 0.4, "광배근" to 1.0, "이두" to 0.5, "중앙승모" to 0.6, "상부승모" to 0.3)
        assertEquals("광배근 · 중앙승모 · 이두", tiredMuscles(pull))
        assertEquals("광배근 · 이두 · 후면 어깨", tiredMuscles(pull + mapOf("중앙승모" to 0.0, "광배근" to 0.9)))
    }

    @Test fun nearlyRecoveredMusclesAreNotNamed() {
        assertEquals("", tiredMuscles(mapOf("기립근" to 0.07)))
        assertEquals("기립근", tiredMuscles(mapOf("기립근" to 0.08)))
    }
}
