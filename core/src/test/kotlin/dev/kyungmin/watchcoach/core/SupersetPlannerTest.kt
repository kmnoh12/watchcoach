package dev.kyungmin.watchcoach.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SupersetPlannerTest {
    /** "A3" = exercise A with 3 grouped sets; lower case "d2" = ungrouped. [types] overrides set types per exercise. */
    private fun plan(vararg exercises: String, types: Map<Char, List<String>> = emptyMap(), transition: Int = 10): WorkoutSnapshot =
        snapshot(exercises.flatMapIndexed { index, text ->
            val name = text[0].uppercaseChar()
            List(text.drop(1).toInt()) { i ->
                PlannedSetSnapshot(index, "ex_$name", i, 10, 20.0, false, setType = types[name]?.get(i) ?: "NORMAL",
                    exerciseName = name.toString(), restSeconds = 60 + index, setId = "$name${i + 1}", attemptId = "try-$name${i + 1}",
                    identityRequired = true, superset = if (text[0].isUpperCase()) SupersetLink("g", transition) else null)
            }
        })

    private fun snapshot(sets: List<PlannedSetSnapshot>) = WorkoutSnapshot(sessionId = "s", routineId = "r", exerciseIndex = 0,
        setIndex = 0, plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0,
        pausedRestRemainingMs = 0, paused = false, startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = null, captureStates = emptyMap())

    /** What the wired reducer will do: complete the current set and start its rest. */
    private fun WorkoutSnapshot.done(): WorkoutSnapshot {
        val set = SupersetPlanner.nextSet(this)!!
        val (exercise, index) = SupersetPlanner.cursorAfter(this, set)
        return copy(plannedSets = plannedSets.map { if (it === set) it.copy(completed = true) else it }, exerciseIndex = exercise,
            setIndex = index, phase = WorkoutPhase.RESTING, restEndAtMs = 99, lastCompletedSetKey = SetIdentity.completionKey(sessionId, set))
    }

    private fun WorkoutSnapshot.next() = SupersetPlanner.nextSet(this)?.setId
    private fun WorkoutSnapshot.step() = SupersetPlanner.startNext(done())
    private fun WorkoutSnapshot.jump(exercise: Int, set: Int = 0) = copy(exerciseIndex = exercise, setIndex = set, phase = WorkoutPhase.WORKING, restEndAtMs = 0)

    /** Each step as "set>kind seconds", checked against the rest-time view and a save/restore on the way. */
    private fun WorkoutSnapshot.run(): List<String> {
        val log = mutableListOf<String>()
        var now = this
        while (true) {
            val set = SupersetPlanner.nextSet(now) ?: return log
            val rest = SupersetPlanner.restAfter(now, set)
            log += "${set.setId}>${rest.kind.name.first()}${rest.seconds}"
            val resting = now.done()
            assertEquals(rest.kind to rest.next?.setId, SupersetPlanner.currentRest(resting)!!.let { it.kind to it.next?.setId })
            assertEquals(rest.next?.setId, resting.next())
            val restored = WorkoutSnapshotCodec.decode(WorkoutSnapshotCodec.encode(resting))
            assertEquals(resting, restored)
            now = SupersetPlanner.startNext(restored)
            assertEquals(rest.next?.setId, now.next())
            check(log.size <= plannedSets.size) { "endless: $log" }
        }
    }

    private fun WorkoutSnapshot.order() = run().joinToString(" ") { it.substringBefore('>') }

    @Test fun `a pair alternates with a transition inside a round and the last exercise's rest after it`() {
        assertEquals("A1>T10 B1>R61 A2>T10 B2>N61", plan("A2", "B2").run().joinToString(" "))
    }

    @Test fun `leftover sets run alone with the ordinary rest`() {
        assertEquals("A1>T10 B1>R61 A2>T10 B2>R61 A3>N60 A4>N60", plan("A4", "B2").run().joinToString(" "))
        assertEquals("A1 B1 B2 B3", plan("A1", "B3").order())
    }

    @Test fun `three unequal exercises drop out one by one`() {
        assertEquals("A1 B1 C1 A2 B2 C2 A3 B3 A4", plan("A4", "B3", "C2").order())
        assertEquals("A1>T10 B1>T10 C1>R62 B2>T10 C2>R62 C3>N62", plan("A1", "B2", "C3").run().joinToString(" "))
    }

    @Test fun `ungrouped neighbours and a second group keep their places`() {
        val sets = plan("d2", "A2", "B2", "e1", "C1", "F1").plannedSets
            .map { if (it.exerciseIndex >= 4) it.copy(superset = SupersetLink("other", 0)) else it }
        assertEquals("D1>N60 D2>N60 A1>T10 B1>R62 A2>T10 B2>N62 E1>N63 C1>T0 F1>N65", snapshot(sets).run().joinToString(" "))
    }

    @Test fun `warm-ups come first and a drop set stays with its work set`() {
        val types = mapOf('A' to listOf("WARMUP", "NORMAL", "DROP", "NORMAL"), 'B' to listOf("NORMAL", "NORMAL"))
        val plan = plan("A4", "B2", types = types)
        assertEquals("A1>N60 A2>N60 A3>T10 B1>R61 A4>T10 B2>N61", plan.run().joinToString(" "))
        assertEquals("2라운드", Supersets.summary(plan.supersetExercises(), "g").text())
        assertEquals("A1 B1 A2 B2", plan("A2", "B2", types = mapOf('A' to listOf("DROP", "FAILURE"))).order())
        assertEquals("A1 B1 A2 B2 A3 B3", plan("A3", "B3", types = mapOf('A' to listOf("WARMUP", "NORMAL", "NORMAL"),
            'B' to listOf("WARMUP", "NORMAL", "NORMAL"))).order())
    }

    // --- Same as today without groups -------------------------------------------------------------------------------

    /** Copy of WorkoutSessionReducer.nextPendingSet as of 2026-12-22, so the proof survives the reducer delegating here. */
    private fun frozenToday(s: WorkoutSnapshot) = s.plannedSets.firstOrNull {
        !it.completed && (it.exerciseIndex > s.exerciseIndex || (it.exerciseIndex == s.exerciseIndex && it.setIndex >= s.setIndex))
    }

    @Test fun `an ungrouped workout is step for step what the app does today`() {
        repeat(400) { seed ->
            val random = Random(seed)
            var today = plan(*Array(random.nextInt(1, 6)) { "${'a' + it}${random.nextInt(1, 6)}" })
            var steps = 0
            while (steps++ < 60) {
                val expected = WorkoutSessionReducer.nextPendingSet(today)
                assertEquals(frozenToday(today), expected)
                assertEquals(expected, SupersetPlanner.nextSet(today))
                assertEquals(expected, SupersetPlanner.groupedNext(today)) // the grouping rule itself, without the shortcut
                assertNull(SupersetPlanner.progress(today))
                if (expected == null) break
                val rest = SupersetPlanner.restAfter(today, expected)
                assertEquals(SupersetRestKind.NORMAL to expected.restSeconds, rest.kind to rest.seconds)
                val completed = WorkoutSessionReducer.completeSet(today, SetCompletionEvent("s", expected.exerciseId, expected.setIndex,
                    8, 5_000, 0, setId = expected.setId, attemptId = expected.attemptId)) as SetCompletionResult.Applied
                assertEquals(completed.snapshot.exerciseIndex to completed.snapshot.setIndex, SupersetPlanner.cursorAfter(today, expected))
                assertEquals(WorkoutSessionReducer.nextPendingSet(completed.snapshot), rest.next)
                assertEquals(SupersetPlanner.groupedNext(completed.snapshot), rest.next)
                val advanced = WorkoutSessionReducer.advanceAfterRest(completed.snapshot, 5_000)!!
                assertEquals(advanced, SupersetPlanner.startNext(completed.snapshot))
                today = when (random.nextInt(8)) {
                    // Open another exercise, which the app lets the user do at any time.
                    0 -> advanced.jump(random.nextInt(advanced.plannedSets.maxOf { it.exerciseIndex } + 1))
                    // Take a finished set back.
                    1 -> advanced.plannedSets.filter { it.completed }.random(random).let { undone ->
                        advanced.copy(lastCompletedSetKey = null, plannedSets = advanced.plannedSets.map {
                            if (it === undone) it.copy(completed = false, attemptId = "again-$steps") else it })
                            .jump(undone.exerciseIndex, undone.setIndex)
                    }
                    else -> advanced
                }
            }
        }
    }

    // --- Changes during a group -------------------------------------------------------------------------------------

    @Test fun `opening another exercise does it now and the round is caught up afterwards`() {
        val jumped = plan("A2", "B2", "C2").jump(1)
        assertEquals("B1 A1 C1 A2 B2 C2", jumped.order())
        // Opening a page whose first sets are done starts at that exercise's next open set.
        assertEquals("B2", plan("A3", "B3").step().step().jump(1).next())
    }

    @Test fun `undoing a set repeats exactly that set and then resumes the round`() {
        val inRound2 = plan("A3", "B3").step().step().step()
        assertEquals("B2", inRound2.next())
        val undone = inRound2.copy(plannedSets = inRound2.plannedSets.map { if (it.setId == "A1") it.copy(completed = false, attemptId = "again") else it }).jump(0)
        assertEquals("A1 B2 A3 B3", undone.order())
        // Undoing the last set of a finished group returns there once, then moves on.
        val past = plan("A1", "B1", "d1").step().step()
        val redo = past.copy(plannedSets = past.plannedSets.map { if (it.setId == "A1") it.copy(completed = false) else it }).jump(0)
        assertEquals("A1 D1", redo.order())
    }

    @Test fun `adding and removing sets only changes the rounds that are left`() {
        val resting = plan("A2", "B2").done()
        val sets = resting.plannedSets
        val added = sets.first { it.setId == "A2" }.copy(setIndex = 2, setId = "A3", attemptId = "x")
        assertEquals("B1 A2 B2 A3", resting.copy(plannedSets = sets.take(2) + added + sets.drop(2)).order())
        assertEquals("B1 A2", resting.copy(plannedSets = sets.dropLast(1)).order())
        assertEquals("B1 B2", resting.copy(plannedSets = sets.filter { it.setId != "A2" }).order())
        // The finished set itself is removed during its rest: the cursor now sits on an open set of the same exercise.
        val removed = sets.filter { it.setId != "A1" }.map { if (it.setId == "A2") it.copy(setIndex = 0) else it }
        assertEquals("A2 B1 B2", resting.copy(plannedSets = removed).order())
    }

    @Test fun `reordering members mid-round never skips anyone`() {
        val resting = plan("A2", "B2").step().step().done() // A2 done, B2 next
        val swapped = resting.copy(exerciseIndex = 1, plannedSets = resting.plannedSets.map { it.copy(exerciseIndex = 1 - it.exerciseIndex) }
            .sortedBy { it.exerciseIndex })
        assertEquals("B2", swapped.next())
        assertEquals("B2", swapped.order())
    }

    @Test fun `a deleted partner or an ungrouped exercise falls back to the ordinary order`() {
        val resting = plan("A3", "B2", "d1").done()
        val alone = resting.plannedSets.filter { it.exerciseIndex != 1 }.map { it.copy(exerciseIndex = it.exerciseIndex.coerceAtMost(1), superset = null) }
        assertEquals("A2 A3 D1", resting.copy(plannedSets = alone).order())
    }

    @Test fun `a paused rest keeps its next set and a paused workout stays paused`() {
        val resting = plan("A2", "B2").done()
        val paused = resting.copy(phase = WorkoutPhase.PAUSED, paused = true, restEndAtMs = 0, pausedRestRemainingMs = 4_000)
        assertEquals("B1", paused.next())
        assertEquals(SupersetRestKind.TRANSITION, SupersetPlanner.currentRest(paused)?.kind)
        val started = SupersetPlanner.startNext(paused)
        assertTrue(started.paused); assertEquals(WorkoutPhase.PAUSED, started.phase); assertEquals("B1", started.next())
        assertEquals(1 to 0, started.exerciseIndex to started.setIndex)
    }

    @Test fun `a zero second transition can start the next exercise in the same save`() {
        val plan = plan("A1", "B1", transition = 0)
        val rest = SupersetPlanner.restAfter(plan, SupersetPlanner.nextSet(plan)!!)
        assertEquals(SupersetRestKind.TRANSITION to 0, rest.kind to rest.seconds)
        val next = plan.step()
        assertEquals(WorkoutPhase.WORKING, next.phase); assertEquals(0L, next.restEndAtMs); assertEquals("B1", next.next())
    }

    @Test fun `the end of the workout rests like today and then points past the last exercise`() {
        val last = plan("A1", "B1").step().done()
        assertNull(last.next())
        assertEquals(SupersetRest(SupersetRestKind.NORMAL, 61, null), SupersetPlanner.currentRest(last))
        assertEquals(2 to 0, SupersetPlanner.startNext(last).let { it.exerciseIndex to it.setIndex })
        assertNull(SupersetPlanner.currentRest(plan("A1", "B1")))
    }

    @Test fun `any mix of set counts finishes every set exactly once in round order`() {
        repeat(300) { seed ->
            val random = Random(seed)
            val plan = plan(*Array(random.nextInt(2, 5)) { "${'A' + it}${random.nextInt(1, 6)}" })
            val order = plan.order().split(" ")
            assertEquals(plan.plannedSets.map { it.setId }.sorted(), order.sorted())
            // Rounds never go backwards, and only the longest exercise's extra sets follow one another.
            val rounds = order.map { it.drop(1).toInt() }
            assertEquals(rounds.sorted(), rounds)
            val counts = plan.plannedSets.groupBy { it.exerciseIndex }.values.map { it.size }.sortedDescending()
            val repeats = order.zipWithNext().count { (a, b) -> a[0] == b[0] }
            assertTrue(repeats in (counts[0] - counts[1] - 1).coerceAtLeast(0)..(counts[0] - counts[1]))
        }
    }

    // --- Progress for the screens -----------------------------------------------------------------------------------

    @Test fun `progress names the round, the place and what comes next`() {
        val plan = plan("A3", "B1", "d1")
        val first = assertNotNull(SupersetPlanner.progress(plan))
        assertEquals(listOf("A", 1, 1, "B1", false), listOf(first.letter, first.round, first.rounds, first.after.next?.setId, first.individual))
        val resting = assertNotNull(SupersetPlanner.progress(plan.done()))
        assertEquals("B" to "B1", resting.letter to resting.set.setId)
        val alone = assertNotNull(SupersetPlanner.progress(plan.step().step()))
        assertTrue(alone.individual); assertEquals("A2", alone.set.setId)
        assertNull(SupersetPlanner.progress(plan.jump(2)))
    }

    // --- Grouping in the middle of a workout ------------------------------------------------------------------------

    @Test fun `grouping mid-workout starts with the current exercise's next set`() {
        val working = plan("c1", "a4", "d2", "b2").jump(1).step() // A1 done, A2 being done
        val exercises = working.supersetExercises()
        val edit = assertNotNull(Supersets.group(exercises, listOf(1, 3), "g", current = SupersetPlanner.current(working)))
        assertEquals(listOf(0, 1, 3, 2), edit.order)
        val byId = working.plannedSets.groupBy { it.exerciseIndex }
        val sets = edit.order.flatMapIndexed { index, old -> byId.getValue(old).mapIndexed { i, set -> set.copy(exerciseIndex = index, superset = edit.links[index][i]) } }
        val grouped = working.copy(plannedSets = sets, exerciseIndex = edit.newIndexOf(1))
        assertEquals("A2>N61 A3>T10 B1>R63 A4>T10 B2>N63 D1>N62 D2>N62", grouped.run().joinToString(" "))
        assertEquals("2라운드", Supersets.summary(grouped.supersetExercises(), "g").text())
        assertNull(SupersetPlanner.progress(grouped)) // the set under way is still an ordinary one
    }

    // --- Storage ----------------------------------------------------------------------------------------------------

    @Test fun `a save from today's app reads back ungrouped and is written back byte for byte`() {
        val restored = WorkoutSnapshotCodec.decode(SAVED_BY_SCHEMA_10)
        assertEquals(listOf("s0", "s1"), restored.plannedSets.map { it.setId })
        assertEquals("시티드 로우", restored.plannedSets.first().exerciseName)
        assertTrue(restored.plannedSets.all { it.superset == null })
        assertEquals(SAVED_BY_SCHEMA_10, WorkoutSnapshotCodec.encode(restored))
    }

    @Test fun `links survive storage and an unreadable one only loses the grouping`() {
        val plan = plan("A2", "d1", transition = 25)
        assertEquals(plan, WorkoutSnapshotCodec.decode(WorkoutSnapshotCodec.encode(plan)))
        assertEquals(SupersetLink("g", 25), SupersetLink.decode("g,25"))
        assertEquals(SupersetLink("g", 30), SupersetLink.decode("g,900"))
        assertEquals(SupersetLink("g", 10), SupersetLink.decode("g"))
        listOf(null, "", ",5", "not an id,5").forEach { assertNull(SupersetLink.decode(it)) }
    }

    private companion object {
        /** Written by WorkoutSnapshotCodec before groups existed (schema 10). */
        const val SAVED_BY_SCHEMA_10 = "S0NTMQAAAAoAAAAHcGhvbmUtMQAAAARiYWNrAAAAAQAAAAAAAAACAAAAAAAAAApzZWF0ZWRfcm93AAAAAAAAAAoBQEQAAAAAAAABAAAABldBUk1VUAAAABDsi5zti7Drk5wg66Gc7JqwAAAALQAAAFoBAAAALQEAAAAKAAAABVdBVENIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAG64W466mAAAAAAAJzMAAAAAJhMAEAAAAAAAAAAAAAAAAAAAAAAAAAAP____________________8AAAAAAAAAAAAAAApSRVNJU1RBTkNF__________8AAAABAAAABXBsYW5rAAAAAAAAAAEAAAAAAAZOT1JNQUwAAAAJ7ZSM656t7YGsAAAAWgAAAFoAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAbrhbjrqYAAAAAAAnMxAAAAAmExAQAAAAAAAAAAAAAAAAAAAAAAAAAA_____________________wAAAAAAAAAAAAAABEhPTEQAAAAe_____wAAAAEAAAAKc2VhdGVkX3JvdwAAAAoAAAABAAAAAAAAw1AAAAAAAAAAAAAAAAAAAAAD6AAAAAAAAAAAAAAAAAAAAfQAAAAAAAAABwEAAAANcGhvbmUtMTpzMDphMAAAAAAAAAAD65OxAAAAAAAAAAQAAAAAAAAAAg"
    }
}
