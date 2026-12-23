package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExerciseSubstitutesTest {
    private fun c(id: String, equipment: String, move: String = "press", angle: Double = 0.0, preference: Double = 0.0, grip: Char = '-',
        base: String = id, station: String = "", parts: Map<String, Double> = emptyMap()) =
        SubstituteCandidate(id, equipment, ExerciseTraits(listOf(move to angle), grip, 's', 0, base, station), parts, preference)

    private fun ids(source: SubstituteCandidate, vararg pool: SubstituteCandidate) =
        ExerciseSubstitutes.rank(source, pool.toList() + source).map { it.id }

    private val flat = c("flat", "바벨")

    @Test
    fun `the same angle comes first and then the neighbouring one, whatever the user prefers`() {
        assertEquals(listOf("same", "near", "far"), ids(flat, c("far", "덤벨", angle = 2.0, preference = 1.0),
            c("near", "덤벨", angle = 1.0, preference = 1.0), c("same", "머신")))
    }

    @Test
    fun `habits order equally close candidates and the id never does`() {
        assertEquals(listOf("z_often", "m", "a"), ids(flat, c("m", "머신"), c("a", "덤벨"), c("z_often", "케이블", preference = 0.5)))
    }

    @Test
    fun `unrelated actions are left out and nothing pads the list`() {
        assertEquals(listOf("push"), ids(flat, c("push", "맨몸"), c("row", "바벨", "pull", 3.0), c("curl", "바벨", "curl")))
        assertEquals(emptyList(), ids(flat.copy(traits = null), c("push", "맨몸")))
    }

    @Test
    fun `an upright row does not replace a lateral raise but the raise replaces the row`() {
        val raise = c("raise", "덤벨", "lateral", parts = mapOf("측면어깨" to 1.0))
        val upright = c("upright", "케이블", "upright", parts = mapOf("측면어깨" to 1.0, "상부승모" to 0.5))
        assertEquals(emptyList(), ids(raise, upright))
        assertEquals(listOf("raise"), ids(upright, raise))
    }

    @Test
    fun `one-arm versions share a slot and the source's own one comes last`() {
        val pool = arrayOf(c("other", "머신"), c("other_one_arm", "머신", base = "1:other"), c("flat_one_arm", "바벨", base = "1:flat", preference = 1.0))
        assertEquals(listOf("other", "flat_one_arm"), ids(flat, *pool))
        assertEquals("other_one_arm", ids(c("one", "바벨", base = "1:one"), pool[0], pool[1]).first())
    }

    @Test
    fun `at least two use other equipment when good ones exist`() {
        val same = (1..8).map { c("bar$it", "바벨", preference = 1.0) }
        val ranked = ExerciseSubstitutes.rank(flat, same + c("dumbbell", "덤벨", angle = 1.5) + c("machine", "머신", angle = 2.0))
        assertEquals(6, ranked.size)
        assertEquals(setOf("dumbbell", "machine"), ranked.filter { it.equipment != "바벨" }.map { it.id }.toSet())
        // A far match is not worth a slot just because it is on something else.
        assertTrue(ExerciseSubstitutes.rank(flat, same + c("fly", "머신", "fly")).none { it.id == "fly" })
    }

    @Test
    fun `grips on the station that is taken get two slots at most`() {
        val source = c("bar", "머신", "pull", station = "랫풀다운")
        val ranked = ids(source, *(1..4).map { c("grip$it", "머신", "pull", station = "랫풀다운") }.toTypedArray(), c("machine", "머신", "pull"))
        assertEquals("machine", ranked.first())
        assertEquals(2, ranked.count { it.startsWith("grip") })
    }

    @Test
    fun `turning the hand over makes another curl`() {
        val curl = c("curl", "덤벨", "curl", grip = 'U')
        assertEquals(listOf("cable", "hammer", "reverse"),
            ids(curl, c("reverse", "바벨", "curl", grip = 'O'), c("hammer", "로프", "curl", grip = 'N'), c("cable", "케이블", "curl", grip = 'U')))
    }

    @Test
    fun `preference grows with recent sessions and never passes one`() {
        val today = 20_000L
        fun of(vararg ago: Long, favorite: Boolean = false) = ExerciseSubstitutes.preference(ago.map { today - it }, today, favorite)
        assertEquals(0.0, of())
        assertTrue(of(1, 8) > of(1) && of(1) > of(200) && of(1, favorite = true) > of(1))
        assertEquals(of(3), of(3, 3))
        assertEquals(0.0, of(-5))
        assertEquals(1.0, of(*(0L..30L).toList().toLongArray()))
    }

    @Test
    fun `every one-sided exercise is marked so`() {
        val marked = ExerciseTraits.ids.filter { ExerciseTraits.of(it)!!.oneSided }.toSet()
        // Not in the catalogue any more; alternating curls and the single-leg press are counted as one set but still versions of the two-sided one.
        val differs = setOf("single_arm_machine_lat_pulldown", "alternating_dumbbell_curl", "alternating_hammer_curl", "single_leg_press")
        assertEquals(UnilateralExercises.ids - differs, marked - differs)
        for (id in ExerciseTraits.ids) assertFalse(ExerciseTraits.of(id)!!.group.let { it != id && ExerciseTraits.of(it) == null }, id)
    }
}
