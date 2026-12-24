package dev.kyungmin.watchcoach.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The order and the rests of a grouped workout, played through the real reducer. */
class SupersetPlannerTest {
    /** "A3" = exercise A with 3 grouped sets; lower case "d2" = ungrouped. [types] overrides set types per exercise. */
    private fun plan(vararg exercises: String, types: Map<Char, List<String>> = emptyMap()): WorkoutSnapshot =
        snapshot(exercises.flatMapIndexed { index, text ->
            val name = text[0].uppercaseChar()
            List(text.drop(1).toInt()) { i ->
                PlannedSetSnapshot(index, "ex_$name", i, 10, 20.0, false, setType = types[name]?.get(i) ?: "NORMAL",
                    exerciseName = name.toString(), restSeconds = 60 + index, setId = "$name${i + 1}", attemptId = "try-$name${i + 1}",
                    identityRequired = true, superset = "g".takeIf { text[0].isUpperCase() })
            }
        })

    private fun snapshot(sets: List<PlannedSetSnapshot>) = WorkoutSnapshot(sessionId = "s", routineId = "r", exerciseIndex = 0,
        setIndex = 0, plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0,
        pausedRestRemainingMs = 0, paused = false, startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = null, captureStates = emptyMap())

    private fun WorkoutSnapshot.next() = WorkoutSessionReducer.nextPendingSet(this)?.setId
    private fun WorkoutSnapshot.done(): WorkoutSnapshot = WorkoutSessionReducer.nextPendingSet(this)!!.let { set ->
        (WorkoutSessionReducer.completeSet(this, SetCompletionEvent("s", set.exerciseId, set.setIndex, 8, 5_000, 0,
            setId = set.setId, attemptId = set.attemptId)) as SetCompletionResult.Applied).snapshot
    }
    private fun WorkoutSnapshot.started() = WorkoutSessionReducer.advanceAfterRest(this, 5_000)!!
    private fun WorkoutSnapshot.step() = done().started()
    private fun WorkoutSnapshot.jump(exercise: Int, set: Int = 0) = copy(exerciseIndex = exercise, setIndex = set, phase = WorkoutPhase.WORKING, restEndAtMs = 0)
    private fun WorkoutSnapshot.undo(id: String, exercise: Int, set: Int) = copy(lastCompletedSetKey = null,
        plannedSets = plannedSets.map { if (it.setId == id) it.copy(completed = false, attemptId = "again") else it }).jump(exercise, set)

    /** Each step as "set>rest", saved and restored in the middle of every rest. */
    private fun WorkoutSnapshot.run(): String {
        val log = mutableListOf<String>()
        var now = if (phase == WorkoutPhase.RESTING) started() else this
        while (true) {
            val set = WorkoutSessionReducer.nextPendingSet(now) ?: return log.joinToString(" ")
            val rest = Supersets.restSeconds(now, set)
            log += "${set.setId}>$rest"
            val resting = now.done()
            assertEquals(rest, Supersets.restSeconds(resting, Supersets.restingSet(resting)!!), "same answer during the rest")
            val restored = WorkoutSnapshotCodec.decode(WorkoutSnapshotCodec.encode(resting))
            assertEquals(resting, restored)
            now = restored.started()
            assertEquals(resting.next(), now.next())
            check(log.size <= plannedSets.size) { "endless: $log" }
        }
    }

    private fun WorkoutSnapshot.order() = run().split(" ").joinToString(" ") { it.substringBefore('>') }

    @Test fun `a pair alternates with a short move inside a round and the last exercise's rest after it`() {
        assertEquals("A1>10 B1>61 A2>10 B2>61", plan("A2", "B2").run())
    }

    @Test fun `leftover sets run alone with their own rest`() {
        assertEquals("A1>10 B1>61 A2>10 B2>61 A3>60 A4>60", plan("A4", "B2").run())
        assertEquals("A1 B1 B2 B3", plan("A1", "B3").order())
    }

    @Test fun `three unequal exercises drop out one by one`() {
        assertEquals("A1 B1 C1 A2 B2 C2 A3 B3 A4", plan("A4", "B3", "C2").order())
        assertEquals("A1>10 B1>10 C1>62 B2>10 C2>62 C3>62", plan("A1", "B2", "C3").run())
    }

    @Test fun `ungrouped neighbours and a second group keep their places`() {
        val sets = plan("d2", "A2", "B2", "e1", "C1", "F1").plannedSets
            .map { if (it.exerciseIndex >= 4) it.copy(superset = "other") else it }
        assertEquals("D1>60 D2>60 A1>10 B1>62 A2>10 B2>62 E1>63 C1>10 F1>65", snapshot(sets).run())
    }

    @Test fun `warm-ups come first and a drop set stays with its work set`() {
        val types = mapOf('A' to listOf("WARMUP", "NORMAL", "DROP", "NORMAL"), 'B' to listOf("NORMAL", "NORMAL"))
        assertEquals("A1>60 A2>60 A3>10 B1>61 A4>10 B2>61", plan("A4", "B2", types = types).run())
        assertEquals("A1 B1 A2 B2 A3 B3", plan("A3", "B3", types = mapOf('A' to listOf("WARMUP", "NORMAL", "NORMAL"),
            'B' to listOf("WARMUP", "NORMAL", "NORMAL"))).order())
    }

    @Test fun `any mix of set counts finishes every set exactly once in round order`() {
        repeat(300) { seed ->
            val random = Random(seed)
            val plan = plan(*Array(random.nextInt(2, 5)) { "${'A' + it}${random.nextInt(1, 6)}" })
            val order = plan.order().split(" ")
            assertEquals(plan.plannedSets.map { it.setId }.sorted(), order.sorted())
            val rounds = order.map { it.drop(1).toInt() }
            assertEquals(rounds.sorted(), rounds)
        }
    }

    // --- Without groups ---------------------------------------------------------------------------------------------

    /** The ungrouped rule written out: forward from the cursor, then back to the first set passed over. */
    private fun before(s: WorkoutSnapshot) = s.plannedSets.firstOrNull {
        !it.completed && (it.exerciseIndex > s.exerciseIndex || (it.exerciseIndex == s.exerciseIndex && it.setIndex >= s.setIndex))
    } ?: s.plannedSets.firstOrNull { !it.completed }

    @Test fun `an ungrouped workout is step for step what the app did before`() {
        repeat(400) { seed ->
            val random = Random(seed)
            var today = plan(*Array(random.nextInt(1, 6)) { "${'a' + it}${random.nextInt(1, 6)}" })
            repeat(60) {
                val expected = before(today)
                assertEquals(expected, WorkoutSessionReducer.nextPendingSet(today))
                assertEquals(expected, Supersets.groupedNext(today)) // the grouping rule itself, without the shortcut
                if (expected == null) return@repeat
                assertEquals(expected.restSeconds, Supersets.restSeconds(today, expected))
                val resting = today.done()
                assertEquals(before(resting), Supersets.groupedNext(resting))
                val advanced = resting.started()
                today = when (random.nextInt(8)) {
                    0 -> advanced.jump(random.nextInt(advanced.plannedSets.maxOf { it.exerciseIndex } + 1))
                    1 -> advanced.plannedSets.filter { it.completed }.random(random).let { advanced.undo(it.setId, it.exerciseIndex, it.setIndex) }
                    else -> advanced
                }
            }
        }
    }

    // --- Changes during a group -------------------------------------------------------------------------------------

    @Test fun `opening another exercise does it now and the round is caught up afterwards`() {
        assertEquals("B1>10 A1>10 C1>62 A2>10 B2>10 C2>62", plan("A2", "B2", "C2").jump(1).run())
        // B's machine is taken: A2 is done early, then B catches up.
        assertEquals("A2>10 B1>61 B2>61 A3>10 B3>61", plan("A3", "B3").step().jump(0).run())
        // Opening a page whose first sets are done starts at that exercise's next open set.
        assertEquals("B2", plan("A3", "B3").step().step().jump(1).next())
    }

    @Test fun `undoing a set repeats exactly that set and then resumes the round`() {
        val inRound2 = plan("A3", "B3").step().step().step()
        assertEquals("B2", inRound2.next())
        assertEquals("A1 B2 A3 B3", inRound2.undo("A1", 0, 0).order())
        // Undoing the last set of a finished group returns there once, then moves on.
        assertEquals("A1 D1", plan("A1", "B1", "d1").step().step().undo("A1", 0, 0).order())
    }

    @Test fun `adding and removing sets only changes the rounds that are left`() {
        val resting = plan("A2", "B2").done()
        val sets = resting.plannedSets
        val added = sets.first { it.setId == "A2" }.copy(setIndex = 2, setId = "A3", attemptId = "x")
        assertEquals("B1 A2 B2 A3", resting.copy(plannedSets = sets.take(2) + added + sets.drop(2)).order())
        assertEquals("B1 A2", resting.copy(plannedSets = sets.dropLast(1)).order())
        assertEquals("B1 B2", resting.copy(plannedSets = sets.filter { it.setId != "A2" }).order())
    }

    @Test fun `a deleted partner falls back to the ordinary order`() {
        val resting = plan("A3", "B2", "d1").done()
        val alone = resting.copy(plannedSets = resting.plannedSets.filter { it.exerciseIndex != 1 }
            .map { it.copy(exerciseIndex = it.exerciseIndex.coerceAtMost(1)) }).withRepairedSupersets()
        assertTrue(alone.plannedSets.all { it.superset == null })
        assertEquals("A2>60 A3>60 D1>62", alone.run())
    }

    @Test fun `a paused rest keeps its next set`() {
        val paused = plan("A2", "B2").done().copy(phase = WorkoutPhase.PAUSED, paused = true, restEndAtMs = 0, pausedRestRemainingMs = 4_000)
        assertEquals("B1", paused.next())
        assertEquals("B1", WorkoutSessionReducer.advanceAfterRest(paused, 9_000, skip = true)!!.next())
    }

    @Test fun `the end of the workout rests as usual and then points past the last exercise`() {
        val last = plan("A1", "B1").step().done()
        assertNull(last.next())
        assertEquals(61, Supersets.restSeconds(last, Supersets.restingSet(last)!!))
        assertEquals(2 to 0, last.started().let { it.exerciseIndex to it.setIndex })
        assertNull(Supersets.restingSet(plan("A1", "B1")))
    }

    // --- One-sided and timed exercises -------------------------------------------------------------------------------

    @Test fun `a one-arm exercise finishes both sides before the group moves on`() {
        val plan = plan("A1", "B1").let { p -> p.copy(plannedSets = p.plannedSets.map {
            if (it.setId == "A1") it.copy(exerciseId = "one_arm_lat_pull_down", unilateral = UnilateralExercises.initial("one_arm_lat_pull_down")) else it }) }
        val firstSide = plan.done()
        assertEquals(WorkoutPhase.WORKING to "A1", firstSide.phase to firstSide.next())
        val other = (UnilateralSetReducer.apply(firstSide, "s", "A1", "try-A1", UnilateralAction.START_OTHER_SIDE, 1_000) as SetCompletionResult.Applied).snapshot
        assertEquals("A1", other.next())
        val both = (UnilateralSetReducer.apply(other, "s", "A1", "try-A1", UnilateralAction.COMPLETE_OTHER_SIDE, 20_000, 8) as SetCompletionResult.Applied).snapshot
        assertEquals("B1", both.next())
        assertEquals(30_000L, both.restEndAtMs) // a move, not this exercise's 60 s
    }

    @Test fun `a hold is timed to its end even though only a short move follows`() {
        val plan = plan("A1", "B1").let { p -> p.copy(plannedSets = p.plannedSets.map {
            if (it.setId == "A1") it.copy(exerciseKind = ExerciseKind.HOLD, targetDurationSeconds = 30, workingStartedAtMs = 1_000) else it }) }
        // Without an explicit time the end is worked out from the rest deadline, which must use the same rest.
        val done = (WorkoutSessionReducer.completeSet(plan, SetCompletionEvent("s", "ex_A", 0, 0, 46_000, 0, setId = "A1", attemptId = "try-A1"))
            as SetCompletionResult.Applied).snapshot
        assertEquals(35, done.plannedSets.first().durationSeconds)
        assertEquals("B1", done.next())
    }

    // --- Storage ----------------------------------------------------------------------------------------------------

    @Test fun `a save from the app before groups reads back ungrouped and is written back byte for byte`() {
        val restored = WorkoutSnapshotCodec.decode(SAVED_BY_SCHEMA_10)
        assertEquals(listOf("s0", "s1"), restored.plannedSets.map { it.setId })
        assertTrue(restored.plannedSets.all { it.superset == null })
        assertEquals(SAVED_BY_SCHEMA_10, WorkoutSnapshotCodec.encode(restored))
    }

    @Test fun `groups survive storage and an unreadable id only loses the grouping`() {
        val plan = plan("A2", "B1", "d1")
        assertEquals(plan, WorkoutSnapshotCodec.decode(WorkoutSnapshotCodec.encode(plan)))
        assertEquals("s1", Supersets.readId("s1"))
        listOf(null, "", "not an id", "x".repeat(65)).forEach { assertNull(Supersets.readId(it)) }
    }

    private companion object {
        /** Written by WorkoutSnapshotCodec before groups existed (schema 10). */
        const val SAVED_BY_SCHEMA_10 = "S0NTMQAAAAoAAAAHcGhvbmUtMQAAAARiYWNrAAAAAQAAAAAAAAACAAAAAAAAAApzZWF0ZWRfcm93AAAAAAAAAAoBQEQAAAAAAAABAAAABldBUk1VUAAAABDsi5zti7Drk5wg66Gc7JqwAAAALQAAAFoBAAAALQEAAAAKAAAABVdBVENIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAG64W466mAAAAAAAJzMAAAAAJhMAEAAAAAAAAAAAAAAAAAAAAAAAAAAP____________________8AAAAAAAAAAAAAAApSRVNJU1RBTkNF__________8AAAABAAAABXBsYW5rAAAAAAAAAAEAAAAAAAZOT1JNQUwAAAAJ7ZSM656t7YGsAAAAWgAAAFoAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAbrhbjrqYAAAAAAAnMxAAAAAmExAQAAAAAAAAAAAAAAAAAAAAAAAAAA_____________________wAAAAAAAAAAAAAABEhPTEQAAAAe_____wAAAAEAAAAKc2VhdGVkX3JvdwAAAAoAAAABAAAAAAAAw1AAAAAAAAAAAAAAAAAAAAAD6AAAAAAAAAAAAAAAAAAAAfQAAAAAAAAABwEAAAANcGhvbmUtMTpzMDphMAAAAAAAAAAD65OxAAAAAAAAAAQAAAAAAAAAAg"
    }
}
