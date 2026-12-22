package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SupersetsTest {
    private fun ex(name: String, sets: Int = 3, done: Int = 0, group: String? = null, type: String = "NORMAL") =
        SupersetExercise(name, List(sets) { SupersetSet(type, it < done, group?.let { id -> SupersetLink(id) }) })

    private fun List<SupersetExercise>.groups() = joinToString(" ") { exercise ->
        exercise.name + exercise.sets.joinToString("") { it.link?.groupId ?: "-" }
    }
    private fun SupersetEdit.on(exercises: List<SupersetExercise>) = apply(exercises).groups()

    @Test fun `grouping pulls the chosen exercises together and keeps the rest in order`() {
        val list = listOf(ex("A", 1), ex("X", 1), ex("B", 1), ex("Y", 1), ex("C", 1))
        val edit = assertNotNull(Supersets.group(list, listOf(4, 0, 2), "g", 15))
        assertEquals("Ag Bg Cg X- Y-", edit.on(list))
        assertEquals(listOf(0, 2, 4, 1, 3), edit.order)
        assertEquals(3, edit.newIndexOf(1))
        assertEquals(15, edit.links.first().first()?.transitionSeconds)
        assertEquals(10, Supersets.group(list, listOf(0, 1), "g")?.links?.first()?.first()?.transitionSeconds)
    }

    @Test fun `a group needs two exercises that still have work sets`() {
        val list = listOf(ex("A"), ex("B", 0), ex("C", type = "WARMUP"), ex("D", done = 1))
        assertNull(Supersets.group(list, listOf(0), "g")); assertNull(Supersets.group(list, listOf(0, 0), "g"))
        assertNull(Supersets.group(list, listOf(0, 9), "g"))
        assertNull(Supersets.refusal(list, 0))
        assertEquals(SupersetRefusal.NO_SETS_LEFT, Supersets.refusal(list, 1))
        assertEquals(SupersetRefusal.NO_SETS_LEFT, Supersets.refusal(list, 2))
        assertEquals(SupersetRefusal.ALREADY_STARTED, Supersets.refusal(list, 3))
        assertNull(Supersets.group(list, listOf(0, 3), "g"))
    }

    @Test fun `during a workout the current exercise joins from its next set and leads`() {
        val list = listOf(ex("B"), ex("A", 4, done = 1), ex("C", done = 1))
        assertEquals("A--gg Bggg C---", Supersets.group(list, listOf(0, 1), "g", current = SupersetCurrent(1, 1, working = true))!!.on(list))
        assertEquals("A-ggg Bggg C---", Supersets.group(list, listOf(0, 1), "g", current = SupersetCurrent(1, 1, working = false))!!.on(list))
        assertEquals(SupersetRefusal.ALREADY_STARTED, Supersets.refusal(list, 2, SupersetCurrent(1, 1, true)))
        assertEquals(SupersetRefusal.NO_SETS_LEFT, Supersets.refusal(list, 1, SupersetCurrent(1, 3, true)))
        // Nothing done yet: even the set under way belongs to round 1.
        val fresh = listOf(ex("A"), ex("B"))
        assertEquals("Aggg Bggg", Supersets.group(fresh, listOf(0, 1), "g", current = SupersetCurrent(0, 0, true))!!.on(fresh))
    }

    @Test fun `a running group cannot be regrouped but an untouched one can change members`() {
        val running = listOf(ex("A", done = 1, group = "g"), ex("B", group = "g"), ex("C"))
        assertEquals(SupersetRefusal.ALREADY_STARTED, Supersets.refusal(running, 0, SupersetCurrent(0, 1, false)))
        val idle = listOf(ex("A", 1, group = "g"), ex("B", 1, group = "g"), ex("C", 1))
        assertEquals("An Bn Cn", Supersets.group(idle, listOf(0, 1, 2), "n")!!.on(idle))
        // Taking one of a pair into another group leaves no group of one behind.
        assertEquals("A- Bn Cn", Supersets.group(idle, listOf(1, 2), "n")!!.on(idle))
        // Same id with fewer members: the one left out is ungrouped.
        val three = listOf(ex("A", 1, group = "g"), ex("B", 1, group = "g"), ex("C", 1, group = "g"))
        assertEquals("Ag Bg C-", Supersets.group(three, listOf(0, 1), "g")!!.on(three))
    }

    @Test fun `ungrouping during a workout leaves no sets behind the cursor`() {
        val list = listOf(ex("X", 1), ex("A", 2, 1, "g"), ex("B", 2, 1, "g"), ex("C", 2, 0, "g"), ex("Y", 1))
        assertEquals("X- A-- B-- C-- Y-", Supersets.ungroup(list, "g").on(list))
        assertEquals("X- C-- A-- B-- Y-", Supersets.ungroup(list, "g", currentExerciseIndex = 3).on(list))
        assertEquals("X- A-- B-- C-- Y-", Supersets.ungroup(list, "g", currentExerciseIndex = 4).on(list))
    }

    @Test fun `taking one exercise out keeps the group together`() {
        val list = listOf(ex("A", 1, group = "g"), ex("B", 1, group = "g"), ex("C", 1, group = "g"), ex("Y", 1))
        assertEquals("Ag Cg B- Y-", Supersets.removeMember(list, 1).on(list))
        assertEquals("B- Ag Cg Y-", Supersets.removeMember(list, 1, currentExerciseIndex = 1).on(list))
        assertEquals("A- B- Y-", listOf(list[0], list[1], list[3]).let { Supersets.removeMember(it, 0).on(it) })
        assertEquals("Ag Bg Cg Y-", Supersets.removeMember(list, 3).on(list))
    }

    @Test fun `moving exercises reorders, leaves or slides past a group but never splits it`() {
        val list = listOf(ex("X", 1), ex("A", 1, group = "g"), ex("B", 1, group = "g"), ex("C", 1, group = "g"), ex("Y", 1))
        assertEquals("X- Bg Ag Cg Y-", Supersets.move(list, 1, 2).on(list))
        assertEquals("X- Ag Cg Y- B-", Supersets.move(list, 2, 4).on(list))
        assertEquals("Ag Bg Cg X- Y-", Supersets.move(list, 0, 1).on(list))
        assertEquals("Ag Bg Cg X- Y-", Supersets.move(list, 0, 2).on(list))
        assertEquals("X- Y- Ag Bg Cg", Supersets.move(list, 4, 2).on(list))
        assertEquals("X- Ag Bg Cg Y-", Supersets.move(list, 2, 2).on(list))
        val pair = list.take(3)
        assertEquals("A- X- B-", Supersets.move(pair, 1, 0).on(pair))
        // Two neighbouring groups: a member dropped into the other group slides past it and leaves its own.
        val two = listOf(ex("A", 1, group = "g"), ex("B", 1, group = "g"), ex("C", 1, group = "h"), ex("D", 1, group = "h"))
        assertEquals("A- Ch Dh B-", Supersets.move(two, 1, 2).on(two))
    }

    @Test fun `broken links are repaired and valid ones are left alone`() {
        val valid = listOf(ex("A", 2, group = "g"), ex("B", 1, group = "g"), ex("C", 1))
        assertEquals(valid.map { e -> e.sets.map { it.link } }, Supersets.normalizedLinks(valid))
        fun repaired(vararg e: SupersetExercise) = e.toList().let { SupersetEdit(it.indices.toList(), Supersets.normalizedLinks(it)).on(it) }
        assertEquals("A- X-", repaired(ex("A", 1, group = "g"), ex("X", 1)))
        assertEquals("A- X- Bg Cg", repaired(ex("A", 1, group = "g"), ex("X", 1), ex("B", 1, group = "g"), ex("C", 1, group = "g")))
        val mixed = SupersetExercise("A", listOf(SupersetSet(), SupersetSet(link = SupersetLink("g")), SupersetSet(), SupersetSet(link = SupersetLink("g"))))
        assertEquals("A-ggg Bg", repaired(mixed, ex("B", 1, group = "g")))
        val slow = SupersetExercise("B", listOf(SupersetSet(link = SupersetLink("g", 30))))
        assertEquals(listOf(10, 10), Supersets.normalizedLinks(listOf(ex("A", 1, group = "g"), slow)).map { it.single()?.transitionSeconds })
    }

    @Test fun `the transition is per group and limited`() {
        val list = listOf(ex("A", 1, group = "g"), ex("B", 1, group = "g"), ex("C", 1, group = "h"), ex("D", 1, group = "h"))
        assertEquals(listOf(0, 0, 10, 10), Supersets.setTransition(list, "g", 0).map { it.single()?.transitionSeconds })
        assertFails { Supersets.setTransition(list, "g", 31) }
        assertFails { SupersetLink("g", -1) }; assertFails { SupersetLink("a b") }
    }

    @Test fun `a routine made from a record gets whole groups under new ids`() {
        val midway = SupersetExercise("A", listOf(SupersetSet(completed = true), SupersetSet(completed = true, link = SupersetLink("g", 20))))
        val record = listOf(midway, ex("B", 1, 1, "g"), ex("C", 1, 1), ex("D", 1, 1, "h"))
        val links = Supersets.linksForRoutine(record) { "new" }
        assertEquals(listOf(2, 1, 0, 0), links.map { sets -> sets.count { it?.groupId == "new" } })
        assertEquals(20, links[0][0]?.transitionSeconds)
        assertEquals(listOf(null), links[3]) // its partner was never done, so there is nothing to group with
    }

    @Test fun `the summary counts shared rounds and what one exercise does alone`() {
        fun summary(vararg sets: Int) = sets.mapIndexed { i, n -> ex("운동${i + 1}", n, group = "g") }.let { Supersets.summary(it, "g") }
        assertEquals("2라운드 + A 개별 2세트", summary(4, 2).text())
        assertEquals("2라운드 + 운동2 개별 1세트", summary(2, 3).text { it.name })
        assertEquals("3라운드", summary(3, 3).text())
        val three = summary(4, 3, 2)
        assertEquals("3라운드 + A 개별 1세트", three.text())
        assertEquals(listOf(listOf(0, 1, 2), listOf(0, 1, 2), listOf(0, 1)), three.roundMembers)
        assertEquals(SupersetExtra(0, "A", "운동1", 1), three.individual)
        assertEquals("", Supersets.summary(listOf(ex("A")), "g").text())
    }
}
