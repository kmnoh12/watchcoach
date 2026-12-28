package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.BodyLoad
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.ExerciseTraits
import dev.kyungmin.watchcoach.core.LoggedSet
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
            if (exercise.cardioMachine != null) {
                assertTrue(offered.isEmpty())
                continue
            }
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

    @Test
    fun `every catalogue exercise has its traits`() {
        assertEquals(WorkoutData.catalog.filter { it.cardioMachine == null }.map { it.id }.toSet(), ExerciseTraits.ids)
    }

    @Test
    fun `common exercises start with the choices a coach would name`() {
        val expected = mapOf(
            "lat_pull_down" to setOf("machine_pulldown_pin", "machine_pulldown_plate", "pull_up"),
            "pull_up" to setOf("assisted_pull_up", "lat_pull_down", "chin_up"),
            "seated_row" to setOf("cable_seated_row", "machine_row_plate", "one_arm_dumbbell_row"),
            "barbell_row" to setOf("lying_tbar_row", "bent_over_dumbbell_row"),
            "flat_bench" to setOf("dumbbell_bench", "smith_flat_bench_press"),
            "incline_bench" to setOf("incline_dumbbell_bench_press", "smith_incline_bench_press"),
            "chest_press" to setOf("machine_chest_press_plate", "flat_bench", "dumbbell_bench"),
            "machine_fly" to setOf("cable_fly_mid", "incline_dumbbell_fly"),
            "machine_shoulder_press" to setOf("smith_seated_shoulder_press", "dumbbell_shoulder_press"),
            "dumbbell_lateral_raise" to setOf("one_arm_cable_lateral", "machine_lateral_raise"),
            "machine_reverse_fly" to setOf("seated_dumbbell_rear_delt_fly", "crossover_reverse_fly"),
            "dumbbell_curl" to setOf("ez_biceps_curl", "barbell_biceps_curl", "cable_curl"),
            "hammer_curl" to setOf("rope_hammer_curl", "cross_body_hammer_curl"),
            "preacher_curl" to setOf("preacher_curl_dumbbell", "concentration_curl"),
            "rope_overhead_extension" to setOf("dumbbell_triceps_extension", "cable_overhead_extension"),
            "leg_press" to setOf("leg_press_horizontal", "hack_squat"),
            "barbell_squat" to setOf("smith_squat", "front_squat", "goblet_squat"),
            "seated_leg_curl" to setOf("lying_leg_curl", "standing_leg_curl"),
            "romanian_deadlift_barbell" to setOf("romanian_deadlift_dumbbell", "stiff_leg_deadlift"),
            "hip_thrust_barbell" to setOf("hip_thrust_machine", "glute_bridge"),
        )
        for ((id, first) in expected) assertEquals(id, first, of(id).take(first.size).map { it.id }.toSet())
        assertEquals("rope_extension", of("cable_pushdown").first().id)
        assertTrue(of("flat_bench").none { it.id in setOf("guillotine_press", "landmine_press") })
        assertTrue(of("machine_fly").none { it.id.startsWith("decline") })
        assertTrue(of("dumbbell_lateral_raise").none { "upright" in it.id })
    }

    @Test
    fun `what he does often moves up among close ones only`() {
        val today = 20_000L
        fun logs(id: String) = (1L..5L).map { ExerciseLog(id, today - it * 4, listOf(LoggedSet(50.0, 10))) }
        fun after(id: String, done: String) = exerciseAlternatives(WorkoutData.catalog.single { it.id == id }, logs(done), emptySet(), today).map { it.id }
        assertEquals("machine_chest_press_plate", after("flat_bench", "machine_chest_press_plate").first())
        val decline = after("flat_bench", "decline_dumbbell_bench_press")
        assertTrue("$decline", decline.first() != "decline_dumbbell_bench_press")
        assertTrue("squat" !in after("flat_bench", "squat"))
        assertTrue(after("flat_bench", "none").size == 6)
    }

    @Test
    fun `most lists offer two exercises on other equipment`() {
        // The rest have no good match on anything else, like machine leg curls.
        val few = WorkoutData.catalog.filter { e -> of(e.id).count { it.equipment != e.equipment } < 2 }.map { it.id }
        System.getenv("ALTERNATIVES_REPORT")?.let { java.io.File("$it.few").writeText(few.toString()) }
        assertTrue("$few", few.size <= 25)
    }

    @Test
    fun `a custom exercise with a name that says nothing is matched by its own muscles and equipment`() {
        fun custom(muscles: String, body: String, equipment: String) = ExerciseDefinition("custom_1", "비밀 병기", muscles, body, equipment)
        fun offered(e: ExerciseDefinition, done: String = "") = exerciseAlternatives(e,
            (1L..5L).map { ExerciseLog(done, 20_000L - it, listOf(LoggedSet(50.0, 10))) }, emptySet(), 20_000L)
        for (body in listOf("가슴", "등", "어깨", "이두", "삼두", "하체", "코어", "전완", "전신")) {
            val list = offered(custom(body, body, "머신"))
            assertTrue(body, list.size >= 3 && list.all { it.bodyCategory == body || body in it.muscles || body in BodyLoad.partWeights(it.bodyCategory, it.pattern, it.id) })
            assertTrue(body, list.map { it.equipment }.toSet().size >= 2)
        }
        val chest = custom("가슴, 삼두", "가슴", "덤벨")
        assertEquals("dumbbell_bench", offered(chest).first().id)
        assertEquals("machine_chest_press_plate", offered(chest, "machine_chest_press_plate").first().id)
        // The named muscle counts before the body part, and one of the two is enough.
        assertTrue(offered(custom("햄스트링", "하체", "커스텀")).all { "햄스트링" in BodyLoad.partWeights(it.bodyCategory, it.pattern, it.id) })
        assertTrue(offered(custom("사용자 정의", "등", "커스텀")).isNotEmpty())
        assertEquals(emptyList<ExerciseDefinition>(), offered(custom("사용자 정의", "전체", "커스텀")))
    }

    @Test
    fun `a custom exercise is compared by what its name says`() {
        fun custom(name: String) = ExerciseDefinition("custom_1", name, "사용자 정의", "전체", "커스텀")
        assertEquals("lat_pull_down", exerciseAlternatives(custom("해머 랫풀다운")).first().id)
        assertTrue(exerciseAlternatives(custom("인클라인 해머 프레스")).take(3).all { "incline" in it.id })
        assertEquals(emptyList<ExerciseDefinition>(), exerciseAlternatives(custom("스트레칭")))
        val mine = custom("해머 랫풀다운")
        WorkoutData.catalog += mine
        try {
            val logs = (1L..5L).map { ExerciseLog(mine.id, 20_000L - it, listOf(LoggedSet(50.0, 10))) }
            assertTrue(mine in exerciseAlternatives(WorkoutData.catalog.single { it.id == "lat_pull_down" }, logs, emptySet(), 20_000L))
        } finally { WorkoutData.catalog -= mine }
    }
}
