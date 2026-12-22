package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What one tap on a chain does. */
class SupersetsTest {
    /** "A3" = 3 open sets, "A3+1" = the first of 3 is done; ":s1" = grouped. Set marks after a toggle: '.' ungrouped, digit = group. */
    private fun list(vararg text: String): List<List<SupersetSet>> = text.map { t ->
        val (body, group) = t.split(':').let { it[0] to it.getOrNull(1) }
        val (sets, done) = body.drop(1).split('+').let { it[0].toInt() to (it.getOrNull(1)?.toInt() ?: 0) }
        List(sets) { SupersetSet(completed = it < done, group = group) }
    }

    private fun List<List<String?>>.show(names: List<String>) =
        zip(names).joinToString(" ") { (sets, name) -> name + sets.joinToString("") { it?.removePrefix("s") ?: "." } }

    private fun tap(index: Int, vararg text: String, current: Int? = null, resting: Boolean = false): String? =
        Supersets.toggle(list(*text), index, current, resting)?.let { edit -> edit.groups.show(edit.order.map { text[it].take(1) }) }

    @Test fun `one tap links two neighbours and the next chain adds a third`() {
        assertEquals("A111 B111 C..", tap(0, "A3", "B3", "C2"))
        assertEquals("A111 B111 C11", tap(1, "A3:s1", "B3:s1", "C2"))
        assertEquals("Z11 A11 B11", tap(0, "Z2", "A2:s1", "B2:s1"))
        assertEquals("A1 B1 C2 D2", tap(2, "A1:s1", "B1:s1", "C1", "D1"))
        assertEquals("A1 B1 C1 D1", tap(1, "A1:s1", "B1:s1", "C1:s2", "D1:s2"))
    }

    @Test fun `tapping again takes that link apart and leaves the others`() {
        assertEquals("A.. B..", tap(0, "A2:s1", "B2:s1"))
        assertEquals("A. B2 C2", tap(0, "A1:s1", "B1:s1", "C1:s1"))
        assertEquals("A1 B1 C.", tap(1, "A1:s1", "B1:s1", "C1:s1"))
        assertEquals("A1 B1 C2 D2", tap(1, "A1:s1", "B1:s1", "C1:s1", "D1:s1"))
    }

    @Test fun `a chain needs an exercise on both sides with something left to do`() {
        val list = list("A3+3", "B3", "C3")
        assertFalse(Supersets.canToggle(list, 0)); assertTrue(Supersets.canToggle(list, 1))
        assertFalse(Supersets.canToggle(list, 2)); assertFalse(Supersets.canToggle(list, -1))
        assertNull(Supersets.toggle(list, 0))
        // A link that exists can always be taken apart.
        assertTrue(Supersets.canToggle(list("A1+1:s1", "B1:s1"), 0))
    }

    @Test fun `linking during a workout starts with the sets that are left`() {
        assertEquals("A.11 B111", tap(0, "A3+1", "B3", current = 0))                  // A2 is being done
        assertEquals("A111 B111", tap(0, "A3+1", "B3", current = 0, resting = true))  // A1 was just done: B1 is its partner
        assertEquals("A.11 B111", tap(0, "A3+2", "B3", current = 0, resting = true))
    }

    @Test fun `a newcomer starts level with the round the group is in`() {
        assertEquals("A..11 B..11 C111", tap(1, "A4+2:s1", "B4+2:s1", "C3", current = 1, resting = true))
        assertEquals("A..11 B..11 C111", tap(1, "A4+3:s1", "B4+2:s1", "C3", current = 1))
        // A finished member stays in, so the ones around it remain neighbours.
        assertEquals("A..11 B.1 C..11 D11", tap(2, "A4+2:s1", "B2+2:s1", "C4+2:s1", "D2", current = 2, resting = true))
    }

    @Test fun `unlinking during a workout leaves no sets behind the current exercise`() {
        assertEquals("B... A...", tap(0, "A3+1:s1", "B3+1:s1", current = 1))
        assertEquals("A... B...", tap(0, "A3+1:s1", "B3+1:s1", current = 0))
        assertEquals("A. B..", tap(0, "A1+1:s1", "B2:s1", current = 1)) // nothing left in A: the list stays as it is
        assertEquals("B22 C22 A..", tap(0, "A2+1:s1", "B2:s1", "C2:s1", current = 1))
        assertEquals("C.. A11 B11", tap(1, "A2+1:s1", "B2+1:s1", "C2:s1", current = 2))
        assertEquals("A.. B..", tap(0, "A2:s1", "B2:s1", current = 5))
    }

    @Test fun `groups are repaired after the list changed`() {
        fun repaired(vararg text: String) = Supersets.normalized(list(*text)).show(text.map { it.take(1) })
        assertEquals("A. X. B.", repaired("A1:s1", "X1", "B1:s1"))
        assertEquals("A1 B1 X. C2 D2", repaired("A1:s1", "B1:s1", "X1", "C1:s1", "D1:s1"))
        assertEquals("A. B1 C1", repaired("A1:s2", "B1:s1", "C1:s1"))
        assertEquals("A11 B11", repaired("A2:s1", "B2:s1"))
        // A set put back in the middle of a grouped exercise is grouped too; one before the group is not.
        val gap = listOf(listOf(SupersetSet(), SupersetSet(group = "s1"), SupersetSet()), listOf(SupersetSet(group = "s1")))
        assertEquals("A.11 B1", Supersets.normalized(gap).show(listOf("A", "B")))
    }

    @Test fun `a routine made from a workout groups whole exercises`() {
        val day = listOf(listOf(SupersetSet(), SupersetSet(group = "s1")), listOf(SupersetSet(group = "s1")), listOf(SupersetSet()))
        assertEquals("A11 B1 C.", Supersets.wholeExercises(day).show(listOf("A", "B", "C")))
    }
}
