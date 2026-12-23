package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.ExerciseKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExerciseDescriptionTest {
    @Test
    fun `topic particle follows the final consonant and skips a closing parenthesis`() {
        val expected = mapOf("바벨 로우" to "바벨 로우는", "플랭크" to "플랭크는", "랫풀다운" to "랫풀다운은", "해머 컬" to "해머 컬은",
            "케이블 플라이(하이)" to "케이블 플라이(하이)는", "머신 풀다운(핀식)" to "머신 풀다운(핀식)은",
            "체스트 프레스(핀식)" to "체스트 프레스(핀식)는", "My Row" to "My Row은(는)", "" to "은(는)")
        for ((name, text) in expected) assertEquals(text, withTopicParticle(name))
    }

    @Test
    fun `bodyweight and timed exercises never talk about weights or grips`() {
        for (exercise in WorkoutData.catalog.filter { it.id != "pull_up" }) {
            val text = exerciseDescription(exercise)
            assertTrue(exercise.id, withTopicParticle(exercise.name) in text)
            val hold = exercise.kind == ExerciseKind.HOLD
            if (hold || exercise.equipment == "맨몸") for (word in listOf("무게", "기구와 그립"))
                assertFalse("${exercise.id}: $word", word in text)
            if (hold) for (word in listOf("반복", "들어 올리", "횟수")) assertFalse("${exercise.id}: $word", word in text)
        }
        assertTrue("무게를 올립니다" in exerciseDescription(WorkoutData.catalog.single { it.id == "barbell_row" }))
        assertTrue("시간을 늘립니다" in exerciseDescription(WorkoutData.catalog.single { it.id == "plate_pinch" }))
    }
}
