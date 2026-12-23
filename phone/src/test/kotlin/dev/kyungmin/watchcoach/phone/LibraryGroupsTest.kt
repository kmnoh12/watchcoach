package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.ExerciseHistory
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.ExerciseTaxonomy
import dev.kyungmin.watchcoach.core.LoggedSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryGroupsTest {
    private fun rows(body: String) = WorkoutData.catalog.filter { body in ExerciseTaxonomy.bodies(it.bodyCategory, it.pattern, it.id) }
        .let { list -> list to LibraryGroups.of(list.map { it to ExerciseTaxonomy.section(body, it.pattern).first }) { ExerciseTaxonomy.section(body, it.pattern).second } }

    @Test
    fun `every exercise is in exactly one row of its body part and has its own short name there`() {
        System.getenv("LIBRARY_REPORT")?.let { path ->
            java.io.File(path).writeText(ExerciseTaxonomy.bodyOrder.joinToString("\n") { body -> rows(body).second.joinToString("\n") { g ->
                "$body | ${g.title} | ${g.members.joinToString { LibraryGroups.shortName(g.title, it) }}" } })
        }
        for (body in ExerciseTaxonomy.bodyOrder) {
            val (all, groups) = rows(body)
            assertEquals(body, all.map { it.id }.sorted(), groups.flatMap { g -> g.members.map { it.id } }.sorted())
            assertEquals(body, groups.map { it.title }.distinct(), groups.map { it.title })
            for (group in groups) {
                val names = group.members.map { LibraryGroups.shortName(group.title, it) }
                assertEquals("${group.title} $names", names.size, names.toSet().size)
                assertTrue("${group.title} $names", names.none { it.isBlank() })
                // Only the last row may be a lone exercise.
                assertTrue(group.title, group.members.size >= 2 || group === groups.last())
            }
        }
    }

    @Test
    fun `short names leave out what the title says`() {
        fun name(title: String, id: String) = LibraryGroups.shortName(title, WorkoutData.catalog.single { it.id == id })
        assertEquals("플랫", name("바벨 벤치 프레스", "flat_bench"))
        assertEquals("디클라인", name("바벨 벤치 프레스", "decline_barbell_bench_press"))
        assertEquals("인클라인 핀식", name("체스트 프레스", "incline_machine_chest_press_pin"))
        assertEquals("하이", name("케이블 플라이", "cable_fly_high"))

        // Non-Korean locales keep the full localized name intact without Korean word stripping.
        val flat = WorkoutData.catalog.single { it.id == "flat_bench" }
        assertEquals("Barbell Bench Press", LibraryGroups.shortName("바벨 벤치 프레스", flat, "Barbell Bench Press", isKorean = false))
        assertEquals("Bankdrücken", LibraryGroups.shortName("바벨 벤치 프레스", flat, "Bankdrücken", isKorean = false))

        // Every library group across every body part has an ASCII code key.
        val ascii = Regex("^[a-z0-9_]+$")
        for (body in ExerciseTaxonomy.bodyOrder) {
            for (group in rows(body).second) {
                assertTrue("Non-ASCII group key: ${group.key} for ${group.title}", ascii.matches(group.key))
            }
        }
    }

    private val today = 20_000L
    private fun log(id: String, ago: Long, vararg sets: LoggedSet) = ExerciseLog(id, today - ago, sets.toList(), startedAtMs = 1_000 - ago)

    @Test
    fun `history gives the best set of the last session and the lists by recency and habit`() {
        val history = LibraryHistory.from(ExerciseHistory(listOf(
            log("flat_bench", 9, LoggedSet(100.0, 5)),
            log("flat_bench", 2, LoggedSet(20.0, 20, isWarmup = true), LoggedSet(60.0, 10), LoggedSet(60.0, 12), LoggedSet(62.5, 8, completed = false)),
            log("pull_up", 1, LoggedSet(null, 11)),
            log("plank", 5, LoggedSet(null, 0, durationSeconds = 45, repsEntered = false)),
            log("leg_press", 3, LoggedSet(null, 0, repsEntered = false)),
            log("squat", 40, LoggedSet(null, 30)), log("squat", 30, LoggedSet(null, 30)), log("squat", 35, LoggedSet(null, 30)),
        )), today)
        assertEquals("60kg × 12", history.last["flat_bench"])
        assertEquals("11회", history.last["pull_up"])
        assertTrue("${history.last}", "45" in history.last.getValue("plank"))
        assertEquals(listOf("pull_up", "flat_bench", "plank", "squat"), history.recent)
        assertEquals(listOf("squat", "flat_bench"), history.frequent)
    }
}
