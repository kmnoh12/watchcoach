package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.CameraCaptureGuide
import dev.kyungmin.watchcoach.core.MeasurementRecipe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LabCoreTextTest {
    @After fun back() { LabText.korean = true }

    @Test
    fun englishLabScreensShowNoKoreanFromCore() {
        LabText.korean = false
        val texts = MeasurementRecipe.entries.map { it.label } + WorkoutData.catalog.flatMap { exercise ->
            listOf(true, false).flatMap { left ->
                val guide = CameraCaptureGuide.forExercise(exercise.id, left)
                listOfNotNull(guide.headline, guide.startHint)
            }
        }
        val korean = texts.map(::labCore).filter { text -> text.any { it in '가'..'힣' } }.distinct()
        assertEquals(emptyList<String>(), korean)
    }

    @Test
    fun koreanIsUntouched() {
        LabText.korean = true
        assertEquals("랫풀다운", labCore("랫풀다운"))
        assertFalse(labCore("정면").isEmpty())
    }
}
