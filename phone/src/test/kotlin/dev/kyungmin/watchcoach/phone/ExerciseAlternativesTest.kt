package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.BodyLoad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExerciseAlternativesTest {
    private fun of(id: String) = exerciseAlternatives(WorkoutData.catalog.single { it.id == id })

    @Test
    fun `every exercise gets substitutes that share its muscles`() {
        val report = StringBuilder()
        for (exercise in WorkoutData.catalog) {
            fun parts(e: ExerciseDefinition) = BodyLoad.partWeights(e.bodyCategory, e.pattern, e.id)
            val offered = exerciseAlternatives(exercise)
            report.append(exercise.id).append(": ").append(offered.joinToString { it.id }).append('\n')
            assertTrue(exercise.id, offered.size >= 2)
            for (other in offered) assertTrue("${exercise.id} -> ${other.id}", parts(exercise).keys.any { it in parts(other) })
        }
        System.getenv("ALTERNATIVES_REPORT")?.let { java.io.File(it).writeText(report.toString()) }
    }

    @Test
    fun `opposite and unrelated muscles are not offered`() {
        assertFalse(of("hip_adduction").any { it.id == "hip_abduction" })
        assertFalse(of("hip_abduction").any { it.id == "hip_adduction" })
        for (id in listOf("upright_row_barbell", "upright_row_dumbbell", "cable_upright_row"))
            assertEquals(id, setOf("어깨"), of(id).map { it.bodyCategory }.toSet())
        for (id in listOf("wrist_curl", "reverse_wrist_curl", "plate_pinch"))
            assertTrue(id, of(id).all { "전완" in it.muscles })
        for (id in listOf("close_grip_bench_press", "jm_press", "smith_jm_press", "smith_close_grip_bench_press",
            "smith_decline_close_grip_bench_press", "diamond_push_up"))
            assertTrue(id, of(id).take(4).all { it.bodyCategory == "삼두" })
        assertTrue(of("sit_up").take(3).all { it.pattern == "core_flexion" })
    }

    @Test
    fun `an old saved definition is ranked with the current catalog values`() {
        val old = WorkoutData.catalog.single { it.id == "sit_up" }.copy(muscles = "복근", pattern = "sit_up")
        assertEquals(of("sit_up"), exerciseAlternatives(old))
    }
}
