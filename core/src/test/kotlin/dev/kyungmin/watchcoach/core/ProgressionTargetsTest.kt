package dev.kyungmin.watchcoach.core

import kotlin.test.*

class ProgressionTargetsTest {
    private val engine = ProgressionEngine()
    private fun plan(vararg sets: Pair<Double?, Int>, pattern: String = "chest_press", upper: Int? = null, warmup: Boolean = false, load: ProgressionLoad = ProgressionLoad.EXTERNAL) =
        ProgressionPlan(ProgressionKey("a", "exercise", 0, "바벨"), sets.mapIndexed { i, s -> ProgressionSetTarget("s$i", s.first, s.second, warmup && i == 0, upper) }, pattern, load)
    private fun log(plan: ProgressionPlan, day: Long = 1, reps: List<Int> = plan.sets.map { it.targetReps }) =
        ExerciseLog(plan.key.exerciseId, day, plan.sets.mapIndexed { i, s -> LoggedSet(s.weightKg, reps[i], s.targetReps, s.isWarmup, positionKey = s.positionKey, upperReps = s.upperReps) },
            "session$day", day * 1000, plan.key.routineId, plan.key.exerciseIndex, plan.key.equipment)
    private fun next(plan: ProgressionPlan, vararg logs: ExerciseLog, speed: ProgressionSpeed = ProgressionSpeed.NORMAL, increment: IncrementCandidate = IncrementCandidate(5.0, false)) =
        engine.nextTargets(plan, logs.toList(), ProgressionSettings(speed = speed), increment)

    @Test fun poundStepsRespectEquipmentAndAssistance() {
        val lb = WeightUnit.LB
        for (equipment in listOf("바벨", "머신", "케이블", "핀 머신", "덤벨")) {
            val step = ProgressionDefaults.increment(equipment, unit = lb)
            val change = if (equipment == "덤벨") 5.0 else 10.0
            assertEquals(lb.toKg(135.0 + change), ProgressionDefaults.nextWeight(lb.toKg(135.0), step, false))
            assertEquals(lb.toKg(135.0 - change), ProgressionDefaults.nextWeight(lb.toKg(135.0), step, true))
            assertEquals(0.0, ProgressionDefaults.nextWeight(lb.toKg(5.0), step, true))
        }
        val confirmed = ProgressionDefaults.increment("머신", confirmedKg = 2.5, unit = lb)
        assertEquals(lb.toKg(50.0), ProgressionDefaults.nextWeight(20.0, confirmed, false))
    }

    @Test fun poundRaiseMovesOneSetThenCatchesUp() {
        val lb = WeightUnit.LB
        val p = plan(lb.toKg(135.0) to 10, lb.toKg(135.0) to 10)
        val step = ProgressionDefaults.increment("바벨", unit = lb)
        val raised = p.copy(sets = next(p, log(p), log(p, 2), increment = step)!!)
        assertEquals(listOf(lb.toKg(145.0), lb.toKg(135.0)), raised.sets.map { it.weightKg })
        val moved = next(raised, log(p), log(p, 2), log(raised, 3), increment = step)!!
        assertEquals(listOf(lb.toKg(145.0), lb.toKg(145.0)), moved.map { it.weightKg })
    }

    @Test fun ropeCurlRaisesOneSetFirstThenTheRest() {
        val base = plan(25.0 to 15, 25.0 to 15, 35.0 to 12, 35.0 to 12, pattern = "curl")
        val p = base.copy(key = base.key.copy(equipment = "케이블"))
        val history = arrayOf(log(p, 1), log(p, 2))
        val raised = p.copy(sets = next(p, *history)!!)
        assertEquals(listOf(25.0, 25.0, 35.0, 40.0), raised.sets.map { it.weightKg })
        assertEquals(listOf(15, 15, 12, 8), raised.sets.map { it.targetReps })

        // A miss at the new weight keeps the other set where it is, however often it succeeds.
        val missed = log(raised, 3, listOf(15, 15, 12, 7))
        val missedAgain = log(raised, 4, listOf(15, 15, 12, 7))
        val held = next(raised, *history, missed, missedAgain)!!.drop(2)
        assertEquals(listOf(35.0 to 12, 40.0 to 8), held.map { it.weightKg to it.targetReps })

        val moved = next(raised, *history, log(raised, 3))!!
        assertEquals(listOf(25.0, 25.0, 40.0, 40.0), moved.map { it.weightKg })
        assertEquals(listOf(15, 15, 8, 8), moved.map { it.targetReps })
    }
    @Test fun climbingSetsRaiseTheLastOneAndRoundTheNewReps() {
        val base = plan(30.0 to 20, 40.0 to 12, 40.0 to 12, 40.0 to 12, pattern = "rear_delt")
        val climbing = base.copy(key = base.key.copy(equipment = "머신"))
        assertEquals(listOf(30.0 to 20, 40.0 to 12, 40.0 to 12, 45.0 to 9),
            next(climbing, log(climbing, 1), log(climbing, 2))!!.map { it.weightKg to it.targetReps })
        // Straight sets and a heavy start still raise the first one.
        val straight = base.copy(sets = base.sets.drop(1))
        assertEquals(listOf(45.0, 40.0, 40.0), next(straight, log(straight, 1), log(straight, 2))!!.map { it.weightKg })
        val falling = base.copy(sets = base.sets.drop(1) + base.sets.first())
        assertEquals(listOf(45.0, 40.0, 40.0, 30.0), next(falling, log(falling, 1), log(falling, 2))!!.map { it.weightKg })
    }
    @Test fun remainingSetsNeed25BeforeFollowingAnEarlierDouble() {
        val base = plan(5.0 to 20, 5.0 to 20, 5.0 to 20, pattern = "curl")
        val original = base.copy(key = base.key.copy(equipment = "케이블"))
        val split = original.copy(sets = listOf(original.sets.first().copy(weightKg = 10.0, targetReps = 6)) + original.sets.drop(1))
        val previous = log(original)
        val waiting = next(split, previous, log(split, 2))!!
        assertEquals(listOf(10.0 to 6, 5.0 to 21, 5.0 to 20), waiting.map { it.weightKg to it.targetReps })
        val ready = next(split, previous, log(split, 2, listOf(6, 25, 20)))!!
        assertEquals(listOf(10.0 to 6, 10.0 to 6, 5.0 to 20), ready.map { it.weightKg to it.targetReps })
    }

    @Test fun aSetThatMissedTheOldWeightDoesNotFollowTheRaise() {
        val p = plan(70.0 to 10, 70.0 to 10, 70.0 to 10)
        val history = arrayOf(log(p, 1), log(p, 2))
        val raised = p.copy(sets = next(p, *history)!!)
        assertEquals(listOf(75.0 to 8, 70.0 to 10, 70.0 to 10), raised.sets.map { it.weightKg to it.targetReps })
        // The set that kept its target follows; the one that failed at 70 stays and retries from what was done.
        val split = log(raised, 3, listOf(8, 10, 6))
        val moved = raised.copy(sets = next(raised, *history, split)!!)
        assertEquals(listOf(75.0 to 8, 75.0 to 8, 70.0 to 6), moved.sets.map { it.weightKg to it.targetReps })
        val sixAgain = log(moved, 4)
        assertEquals(listOf(75.0 to 8, 75.0 to 8, 70.0 to 7), next(moved, *history, split, sixAgain)!!.map { it.weightKg to it.targetReps })
        val ready = log(moved, 4, listOf(8, 8, 8))
        assertEquals(listOf(75.0 to 8, 75.0 to 8, 75.0 to 6), next(moved, *history, split, ready)!!.map { it.weightKg to it.targetReps })
    }
    @Test fun followingTheRaiseNeverAsksForMoreRepsThanTheLighterWeightGot() {
        val p = plan(70.0 to 10, 70.0 to 10)
        val history = arrayOf(log(p, 1), log(p, 2))
        val raised = p.copy(sets = next(p, *history)!!)
        val moved = next(raised, *history, log(raised, 3, listOf(12, 10)))!!
        assertEquals(listOf(75.0 to 12, 75.0 to 8), moved.map { it.weightKg to it.targetReps })
    }
    @Test fun aPlannedRampIsNotPulledUpToTheTopSet() {
        val p = plan(30.0 to 12, 35.0 to 12, pattern = "curl")
        val result = next(p, log(p, 1), log(p, 2))!!
        assertEquals(listOf(30.0, 40.0), result.map { it.weightKg })
    }
    @Test fun benchIllustrationWithExplicitFiveToEightRange() {
        var p = plan(80.0 to 5, upper = 8).let { it.copy(sets = it.sets.map { set -> set.copy(lowerReps = 5) }) }
        for (r in 6..8) {
            p = p.copy(sets = next(p, log(p))!!)
            assertEquals(r, p.sets.single().targetReps)
        }
        val first = log(p, 1)
        assertEquals(p.sets, next(p, first))
        val raised = next(p, first, log(p, 2))!!.single()
        // Explicit example 5–8 has width 3; production defaults remain 6–10.
        assertEquals(85.0, raised.weightKg)
        assertEquals(6, raised.targetReps)
    }
    @Test fun defaultCompoundUsesSixToTen() {
        val p = plan(80.0 to 10)
        val result = next(p, log(p, 1), log(p, 2))!!.single()
        assertEquals(85.0, result.weightKg)
        assertEquals(8, result.targetReps)
    }
    @Test fun onlyCableLateralsAndRotationsStayOnABigStep() {
        fun on(equipment: String, pattern: String) = plan(5.0 to 20, 5.0 to 20, pattern = pattern).let { it.copy(key = it.key.copy(equipment = equipment)) }
        for ((equipment, pattern) in listOf("핀 머신" to "lateral_raise", "핀 머신" to "rear_delt", "케이블" to "rear_delt", "케이블" to "front_raise")) {
            // 5 -> 10 kg doubles the load, so 20 reps are not enough yet.
            val twenty = on(equipment, pattern)
            assertEquals(listOf(5.0 to 21, 5.0 to 20), next(twenty, log(twenty, 1), log(twenty, 2))!!.map { it.weightKg to it.targetReps }, "$equipment $pattern")
            val free = twenty.copy(sets = twenty.sets.map { it.copy(targetReps = 25) })
            assertEquals(listOf(10.0 to 13, 5.0 to 25), next(free, log(free, 1), log(free, 2))!!.map { it.weightKg to it.targetReps }, "$equipment $pattern")
            // 20 -> 25 kg is a quarter more: 20 reps still do.
            val quarter = twenty.copy(sets = twenty.sets.map { it.copy(weightKg = 20.0) })
            assertEquals(listOf(25.0 to 16, 20.0 to 20), next(quarter, log(quarter, 1), log(quarter, 2))!!.map { it.weightKg to it.targetReps }, "$equipment $pattern")
        }
        val lateral = on("케이블", "lateral_raise")
        assertEquals(listOf(5.0, 5.0), next(lateral, log(lateral, 1), log(lateral, 2))!!.map { it.weightKg })
        val p = on("케이블", "rotation")
        val held = next(p, log(p, 1), log(p, 2))!!
        assertEquals(listOf(5.0, 5.0), held.map { it.weightKg })
        assertEquals(listOf(20, 20), held.map { it.targetReps })
        val small = plan(40.0 to 12, pattern = "rear_delt")
        assertEquals(42.5, next(small, log(small, 1), log(small, 2), increment = IncrementCandidate(2.5, false))!!.single().weightKg)
    }
    @Test fun dumbbellShoulderKeepsTheNormalSmallStep() {
        val base = plan(20.0 to 12, pattern = "lateral_raise")
        val p = base.copy(key = base.key.copy(equipment = "덤벨"))
        val r = next(p, log(p, 1), log(p, 2), increment = IncrementCandidate(2.0, false))!!.single()
        assertEquals(22.0, r.weightKg)
        assertEquals(10, r.targetReps)
    }
    @Test fun curlWithSmallStepStillUsesTwelveToSix() {
        val p = plan(40.0 to 12, pattern = "curl")
        val result = next(p, log(p, 1), log(p, 2))!!.single()
        assertEquals(45.0, result.weightKg)
        assertEquals(9, result.targetReps)
    }
    @Test fun pyramidOnlyRaisesTheHeaviestGroupAndPreservesWarmup() {
        val p = plan(20.0 to 15, 60.0 to 12, 60.0 to 8, 70.0 to 10, 70.0 to 10, warmup = true)
        assertEquals(p.sets.map { it.weightKg }, next(p, log(p))!!.map { it.weightKg })
        val result = next(p, log(p, 1), log(p, 2))!!
        assertEquals(listOf(20.0, 60.0, 60.0, 70.0, 75.0), result.map { it.weightKg })
        assertEquals(listOf(15, 12, 8, 10, 8), result.map { it.targetReps })
    }
    @Test fun onlyFirstBelowUpperGainsOneRep() {
        var p = plan(70.0 to 8, 70.0 to 4, 70.0 to 10)
        p = p.copy(sets = next(p, log(p))!!)
        assertEquals(listOf(9, 4, 10), p.sets.map { it.targetReps })
        p = p.copy(sets = next(p, log(p))!!)
        assertEquals(listOf(10, 4, 10), p.sets.map { it.targetReps })
    }
    @Test fun changingBackoffSetsPreservesMainStreak() {
        val old = plan(70.0 to 10, 70.0 to 10, 60.0 to 8)
        val current = plan(70.0 to 10, 70.0 to 10, 50.0 to 7)
        val result = next(current, log(old, 1), log(current, 2))!!
        assertEquals(listOf(75.0, 70.0, 50.0), result.map { it.weightKg })
        assertEquals(listOf(8, 10, 7), result.map { it.targetReps })
    }
    @Test fun singleRemainingMainSetUsesAllHistoricalMainSets() {
        val old = plan(70.0 to 10, 70.0 to 10)
        val current = plan(70.0 to 10, 60.0 to 8)
        val result = next(current, log(old, 1), log(current, 2))!!
        assertEquals(listOf(75.0, 60.0), result.map { it.weightKg })
        assertEquals(listOf(8, 8), result.map { it.targetReps })
        val failed = log(old, 1, listOf(10, 9))
        assertEquals(listOf(70.0, 60.0), next(current, failed, log(current, 2))!!.map { it.weightKg })
    }
    @Test fun differentHistoricalMainWeightBreaksStreakEvenWhenCurrentWeightWasPresent() {
        val current = plan(70.0 to 10, 60.0 to 10)
        val differentMain = plan(70.0 to 10, 75.0 to 10)
        assertEquals(listOf(70.0, 60.0), next(current, log(current, 1), log(differentMain, 2), log(current, 3))!!.map { it.weightKg })
    }
    @Test fun assistanceMainIsLightestAndExcludesWarmup() {
        val old = plan(5.0 to 20, 20.0 to 20, 20.0 to 20, warmup = true, load = ProgressionLoad.ASSISTANCE)
        val current = plan(5.0 to 20, 20.0 to 20, 30.0 to 8, warmup = true, load = ProgressionLoad.ASSISTANCE)
        assertEquals(listOf(5.0, 15.0, 30.0), next(current, log(old, 1), log(current, 2))!!.map { it.weightKg })
        val differentMain = old.copy(sets = old.sets.mapIndexed { i, s -> if (i == 2) s.copy(weightKg = 15.0) else s })
        assertEquals(listOf(5.0, 20.0, 30.0), next(current, log(current, 1), log(differentMain, 2), log(current, 3))!!.map { it.weightKg })
    }
    @Test fun onlyMissedTopSetsRebuildFromActualReps() {
        val p = plan(70.0 to 8, 70.0 to 4, 70.0 to 10)
        assertEquals(listOf(8, 4, 7), next(p, log(p, reps = listOf(8, 3, 6)))!!.map { it.targetReps })
    }
    @Test fun heavierMissHoldsEvenASuccessfulBackoffGroup() {
        val p = plan(60.0 to 8, 70.0 to 8)
        assertEquals(listOf(8, 8), next(p, log(p, reps = listOf(8, 7)))!!.map { it.targetReps })
    }
    @Test fun rowMissBlocksLighterWeightRaiseAndClimbsAgainFromActualReps() {
        val p = plan(30.0 to 12, 40.0 to 12, 50.0 to 10, pattern = "row")
        val miss = log(p, 2, listOf(12, 12, 6))
        val retry = p.copy(sets = next(p, log(p, 1), miss)!!)
        assertEquals(listOf(30.0 to 12, 40.0 to 12, 50.0 to 7), retry.sets.map { it.weightKg to it.targetReps })
        val missedAgain = log(retry, 3, listOf(12, 12, 5))
        assertEquals(50.0 to 6, next(retry, miss, missedAgain)!!.last().let { it.weightKg to it.targetReps })
        assertEquals(listOf(12, 12, 10), next(retry, miss, log(retry, 3, listOf(12, 12, 9)))!!.map { it.targetReps })
        assertEquals(listOf(12, 12, 10), next(p, log(p, reps = listOf(12, 12, 9)))!!.map { it.targetReps })
        assertEquals(listOf(12, 12, 10), next(p, log(p))!!.map { it.targetReps })
        assertEquals(55.0, next(p, log(p, 1), log(p, 2))!!.last().weightKg)
    }
    @Test fun skippedTopSetKeepsItsPlanAndDoesNotAdvanceLighterSets() {
        val p = plan(40.0 to 8, 50.0 to 10)
        val old = log(p)
        val skipped = old.copy(sets = listOf(old.sets.first(), old.sets.last().copy(
            weightKg = 55.0, reps = 0, completed = false, repsEntered = false)))
        assertEquals(listOf(40.0 to 8, 50.0 to 10), next(p, skipped)!!.map { it.weightKg to it.targetReps })
        val missed = old.copy(sets = listOf(
            old.sets.first().copy(reps = 0, completed = false, repsEntered = false),
            old.sets.last().copy(reps = 6),
        ))
        assertEquals(listOf(8, 7), next(p, missed)!!.map { it.targetReps })
    }
    @Test fun previousWarmupDoesNotDisplaceWorkSetsWithTheSameIds() {
        val old = plan(40.0 to 12, 50.0 to 10, 68.0 to 7, 68.0 to 7, warmup = true)
        val current = old.copy(sets = old.sets.drop(1))
        val result = next(current, log(old))!!
        assertEquals(listOf(50.0 to 10, 68.0 to 8, 68.0 to 7), result.map { it.weightKg to it.targetReps })
    }
    @Test fun exceedingARepetitionGoalUsesActualRepsAcrossTheWholeRamp() {
        val p = plan(40.0 to 8, 50.0 to 7, 50.0 to 7)
        val result = next(p, log(p, reps = listOf(9, 9, 8)))!!
        assertEquals(listOf(9, 10, 8), result.map { it.targetReps })
    }
    @Test fun leastAssistanceIsTheTopSetOnAMiss() {
        val p = plan(40.0 to 8, 30.0 to 10, load = ProgressionLoad.ASSISTANCE)
        val result = next(p, log(p, reps = listOf(8, 6)))!!
        assertEquals(listOf(40.0 to 8, 30.0 to 7), result.map { it.weightKg to it.targetReps })
    }
    @Test fun missingRepsDoNotResetStreakOrCountAsSuccess() {
        val p = plan(70.0 to 10)
        val missing = log(p, 2).copy(sets = log(p).sets.map { it.copy(reps = 0, repsEntered = false, completed = false) })
        assertEquals(75.0, next(p, log(p, 1), missing, log(p, 3))!!.single().weightKg)
        assertEquals(70.0, next(p, missing, log(p, 3))!!.single().weightKg)
    }
    @Test fun confirmedCorrectionBreaksTheStreak() {
        val p = plan(70.0 to 10)
        assertEquals(70.0, next(p, log(p, 1), log(p, 2, listOf(9)), log(p, 3))!!.single().weightKg)
    }
    @Test fun speedOnlyChangesConfirmations() {
        val p = plan(70.0 to 10)
        assertEquals(75.0, next(p, log(p), speed = ProgressionSpeed.FAST)!!.single().weightKg)
        assertEquals(70.0, next(p, log(p, 1), log(p, 2), speed = ProgressionSpeed.SLOW)!!.single().weightKg)
        assertEquals(75.0, next(p, log(p, 1), log(p, 2), log(p, 3), speed = ProgressionSpeed.SLOW)!!.single().weightKg)
    }
    @Test fun layoutChangesAndDifferentEquipmentHaveNoInheritedHistory() {
        val p = plan(70.0 to 10, 70.0 to 10)
        val old = log(p)
        assertNull(next(p.copy(sets = p.sets.reversed()), old))
        // A set added to the routine since keeps its own plan; the others go on.
        assertEquals(List(3) { 70.0 to 10 }, next(p.copy(sets = p.sets + p.sets[0].copy(positionKey = "new")), old)!!.map { it.weightKg to it.targetReps })
        assertNull(next(p.copy(key = p.key.copy(equipment = "덤벨")), old))
        val changed = log(p, 2).copy(sets = old.sets.reversed())
        assertEquals(70.0, next(p, old, changed, log(p, 3))!!.first().weightKg)
    }
    @Test fun historyFollowsExerciseAcrossRoutinesPositionsAndRecreatedSetIds() {
        val old = plan(70.0 to 8, 60.0 to 7)
        val moved = old.copy(key = old.key.copy(routineId = "b", exerciseIndex = 3),
            sets = old.sets.mapIndexed { i, set -> set.copy(positionKey = "new$i", weightKg = 20.0, targetReps = 10) })
        val latest = log(old, 2)
        val unrelated = latest.copy(exerciseId = "other", epochDay = 3)
        val result = next(moved, log(old, 1), latest, unrelated)!!
        assertEquals(listOf(70.0, 60.0), result.map { it.weightKg })
        assertEquals(listOf(9, 7), result.map { it.targetReps })
        assertNull(next(moved.copy(key = moved.key.copy(exerciseId = "never")), latest))
    }

    @Test fun recreatedWorkingSetsCanContinueAfterWarmupsAreOmitted() {
        val old = plan(20.0 to 15, 70.0 to 8, warmup = true)
        val recreated = old.copy(sets = listOf(old.sets[1].copy(positionKey = "new")))
        assertEquals(9, next(recreated, log(old))!!.single().targetReps)
    }

    @Test fun sameSessionAtMultiplePositionsCountsAsOnlyOneConfirmation() {
        val p = plan(70.0 to 10)
        val first = log(p)
        val secondPosition = first.copy(exerciseIndex = 1)
        assertEquals(70.0, next(p, first, secondPosition)!!.single().weightKg)
        assertEquals(75.0, next(p, first, secondPosition, log(p, 2))!!.single().weightKg)
    }

    @Test fun recreatedNormalSetsInheritWorkingHistoryWithDifferentGripOrSetType() {
        val old = plan(70.0 to 8).let { p -> p.copy(sets = p.sets.map { it.copy(positionKey = "old:DROP:wide") }) }
        val recreated = old.copy(sets = old.sets.map { it.copy(positionKey = "new:NORMAL:normal") })
        assertEquals(9, next(recreated, log(old))!!.single().targetReps)
    }
    @Test fun firstDayDisabledAndTimeHaveNoSuggestion() {
        val p = plan(70.0 to 8)
        assertNull(next(p))
        assertNull(engine.nextTargets(p, listOf(log(p)), ProgressionSettings(false)))
        assertNull(next(p.copy(load = ProgressionLoad.TIME), log(p)))
    }
    @Test fun sameInputsAreIdempotentAndHigherRoutineGoalDoesNotMoveWithAutomaticReps() {
        val p = plan(70.0 to 14, upper = 14)
        val history = arrayOf(log(p, 1), log(p, 2))
        assertEquals(next(p, *history), next(p, *history))
        assertEquals(12, next(p, *history)!!.single().targetReps)
        val lower = plan(70.0 to 4)
        assertEquals(5, next(lower, log(lower))!!.single().targetReps)
    }
    @Test fun bodyweightAndAssistanceUseTheCorrectDirection() {
        val bw = plan(null to 8, load = ProgressionLoad.BODYWEIGHT)
        assertEquals(9, next(bw, log(bw))!!.single().targetReps)
        val assisted = plan(20.0 to 20, load = ProgressionLoad.ASSISTANCE)
        assertEquals(15.0, next(assisted, log(assisted), speed = ProgressionSpeed.FAST)!!.single().weightKg)
    }
    @Test fun pendingConfirmationBlocksAndLargeKnownStepExtendsReps() {
        val p = plan(20.0 to 12, pattern = "curl")
        assertEquals(20.0, next(p, log(p), speed = ProgressionSpeed.FAST, increment = IncrementCandidate(10.0, true))!!.single().weightKg)
        assertEquals(13, next(p, log(p), speed = ProgressionSpeed.FAST, increment = IncrementCandidate(10.0, false))!!.single().targetReps)
    }
    @Test fun machineDefaultsUseFiveAndConfirmedValueWins() {
        for (equipment in listOf("머신", "케이블", "핀 머신")) {
            val p = plan(20.0 to 20).let { it.copy(key = it.key.copy(equipment = equipment)) }
            for (weights in listOf(emptyList(), listOf(20.0, 20.0))) {
                val increment = ProgressionDefaults.increment(equipment, weights)
                assertEquals(IncrementCandidate(5.0, false), increment)
                assertEquals(25.0, next(p, log(p, 1), log(p, 2), increment = increment)!!.single().weightKg)
            }
            // Recorded gaps no longer change the step: one pin = 5 kg everywhere.
            val observed = ProgressionDefaults.increment(equipment, listOf(40.0, 20.0, 30.0, 32.5, 30.0))
            assertEquals(IncrementCandidate(5.0, false), observed)
            assertEquals(25.0, next(p, log(p, 1), log(p, 2), increment = observed)!!.single().weightKg)
            val confirmed = ProgressionDefaults.increment(equipment, listOf(20.0, 30.0), confirmedKg = 1.0)
            assertEquals(IncrementCandidate(1.0, false, confirmed = true), confirmed)
            assertEquals(21.0, next(p, log(p, 1), log(p, 2), increment = confirmed)!!.single().weightKg)
        }
        assertEquals(IncrementCandidate(null, true), ProgressionDefaults.increment("unknown", listOf(20.0, 30.0)))
    }
    @Test fun poundStackRecordsMoveToNearestFiveKgAndOtherEquipmentStays() {
        // 60..120 lb stacks land on distinct 5 kg numbers, so +5 kg is one pin.
        val lb = listOf(60, 70, 80, 90, 100, 110, 120).map { it * 0.45359237 }
        assertEquals(listOf(25.0, 30.0, 35.0, 40.0, 45.0, 50.0, 55.0), lb.map { ProgressionDefaults.unifiedRecordWeight(it, "머신") })
        assertEquals(25.0, ProgressionDefaults.unifiedRecordWeight(27.0, "머신"))
        assertEquals(55.0, ProgressionDefaults.unifiedRecordWeight(54.0, "케이블"))
        assertEquals(45.0, ProgressionDefaults.unifiedRecordWeight(47.0, "핀 머신"))
        assertEquals(5.0, ProgressionDefaults.unifiedRecordWeight(2.0, "케이블"))
        assertEquals(12.5, ProgressionDefaults.unifiedRecordWeight(12.5, "덤벨"))
        assertEquals(72.5, ProgressionDefaults.unifiedRecordWeight(72.5, "바벨"))
        assertEquals(30.0, ProgressionDefaults.nextWeight(25.0, ProgressionDefaults.increment("머신"), false))
        assertEquals(36.0, ProgressionDefaults.nextWeight(35.0,
            ProgressionDefaults.increment("머신", listOf(27.0, 35.0, 45.0, 54.0), 1.0), false))
        assertEquals(37.5, ProgressionDefaults.nextWeight(35.5,
            ProgressionDefaults.increment("덤벨", confirmedKg = 2.0), false))
    }
    @Test fun generatedWeightsSnapAndUniformAndConfirmedStepsRemainSupported() {
        assertEquals(65.0, ProgressionDefaults.roundWeight(63.2, "머신"))
        assertEquals(64.0, ProgressionDefaults.roundWeight(63.2, "덤벨"))
        assertEquals(IncrementCandidate(5.0, false), ProgressionDefaults.increment("바벨"))
        assertEquals(IncrementCandidate(5.0, false), ProgressionDefaults.increment("머신", listOf(20.0, 30.0, 40.0)))
        assertEquals(65.0, ProgressionDefaults.nextWeight(58.2, IncrementCandidate(5.0, false), false))
        assertEquals(0.0, ProgressionDefaults.nextWeight(2.0, IncrementCandidate(5.0, false), true))
        assertEquals(IncrementCandidate(5.0, false), ProgressionDefaults.increment("머신", listOf(Double.NaN, -1.0)))
    }
    @Test fun legacyAndExtendedCodecRoundTrip() {
        assertEquals(LoggedSet(60.0, 10), ExerciseHistoryCodec.decode("bench\t1\t60:10").single().sets.single())
        assertEquals(LoggedSet(null, 8), ExerciseHistoryCodec.decode("pullup\t1\t-:8\ts1\t1").single().sets.single())
        val p = plan(20.0 to 15, 70.0 to 10, warmup = true)
        val logs = listOf(log(p))
        assertEquals(logs, ExerciseHistoryCodec.decode(ExerciseHistoryCodec.encode(logs)))
    }
    @Test fun lowConfidenceHoldsWithoutBecomingAZeroRepMiss() {
        val p = plan(70.0 to 10)
        val low = log(p, 2).let { it.copy(sets = it.sets.map { set -> set.copy(progressionEligible = false) }) }
        assertEquals(70.0, next(p, log(p, 1), low)!!.single().weightKg)
        assertEquals(75.0, next(p, log(p, 1), low, log(p, 3))!!.single().weightKg)
    }
    @Test fun completedButMissingRepsAndNewWeightCannotInheritSuccesses() {
        val p = plan(70.0 to 10)
        val missing = log(p, 2).let { it.copy(sets = it.sets.map { set -> set.copy(reps = 0, repsEntered = false) }) }
        assertEquals(75.0, next(p, log(p, 1), missing, log(p, 3))!!.single().weightKg)
        val raised = p.copy(sets = p.sets.map { it.copy(weightKg = 75.0) })
        assertEquals(75.0, next(raised, log(p, 1), log(raised, 2))!!.single().weightKg)
    }
    @Test fun largeRelativeStepsExtendTheCeilingAndAdvanceOneRepAtATime() {
        for ((weight, reps) in listOf(5.0 to 12, 10.0 to 10, 10.0 to 12)) {
            val p = plan(weight to reps, pattern = "curl")
            val result = next(p, log(p, 1), log(p, 2))!!.single()
            assertEquals(weight, result.weightKg)
            assertEquals(reps + 1, result.targetReps)
            assertEquals(if (weight == 5.0) 25 else 20, result.upperReps)
        }
        val dumbbell = plan(4.0 to 12, pattern = "lateral_raise").let { it.copy(key = it.key.copy(equipment = "덤벨")) }
        assertEquals(13, next(dumbbell, log(dumbbell), increment = ProgressionDefaults.increment("덤벨"))!!.single().targetReps)
    }
    @Test fun theExtendedCeilingStillRequiresTheConfiguredStreakBeforeRaising() {
        val p = plan(5.0 to 25, pattern = "curl")
        assertEquals(5.0, next(p, log(p))!!.single().weightKg)
        assertEquals(10.0, next(p, log(p, 1), log(p, 2))!!.single().weightKg)
        assertEquals(5.0, next(p, log(p, 1, listOf(24)), log(p, 2))!!.single().weightKg)
        val assisted = p.copy(load = ProgressionLoad.ASSISTANCE)
        assertEquals(0.0, next(assisted, log(assisted, 1), log(assisted, 2))!!.single().weightKg)
    }
    @Test fun exactFifteenPercentAndHeavyCompoundKeepTheirOriginalCeilings() {
        for ((weight, step) in listOf(20.0 to 3.0, 60.0 to 5.0)) {
            val p = plan(weight to 10)
            val result = next(p, log(p, 1), log(p, 2), increment = IncrementCandidate(step, false, confirmed = true))!!.single()
            assertEquals(weight + step, result.weightKg)
            assertEquals(10, result.upperReps)
        }
        val p = plan(20.0 to 10)
        assertEquals(11, next(p, log(p), increment = IncrementCandidate(3.01, false, confirmed = true))!!.single().targetReps)
    }
    @Test fun explicitCeilingsAreOnlyExtendedAndConfirmedStepsUseTheSameRatio() {
        for (upper in listOf(8, 25)) {
            val p = plan(10.0 to 12, pattern = "curl", upper = upper)
            assertEquals(maxOf(upper, 20), next(p, log(p), increment = IncrementCandidate(5.0, false, confirmed = true))!!.single().upperReps)
        }
        val p = plan(10.0 to 12, pattern = "curl")
        assertEquals(11.0, next(p, log(p, 1), log(p, 2), increment = IncrementCandidate(1.0, false, confirmed = true))!!.single().weightKg)
        // Recorded gaps (1 kg here) no longer shrink the machine step; 10 -> 15 is a big jump, so reps rise first.
        val stages = ProgressionDefaults.increment("머신", listOf(9.0, 10.0, 15.0))
        assertEquals(IncrementCandidate(5.0, false), stages)
        assertEquals(13, next(p, log(p), increment = stages)!!.single().targetReps)
    }
    @Test fun bodyweightAndWarmupsDoNotAcquireAnExpandedCeiling() {
        val p = plan(4.0 to 10, load = ProgressionLoad.BODYWEIGHT)
        assertEquals(10, next(p, log(p))!!.single().upperReps)
        assertEquals(10, next(p, log(p))!!.single().targetReps)
        val warmup = plan(5.0 to 12, 10.0 to 12, pattern = "curl", warmup = true)
        assertEquals(listOf(12, 20), next(warmup, log(warmup))!!.map { it.upperReps })
        val zero = plan(0.0 to 10)
        assertEquals(5.0, next(zero, log(zero), speed = ProgressionSpeed.FAST)!!.single().weightKg)
    }
    @Test fun estimatesOnlyUseTwoToTen() {
        assertNull(EstimatedOneRepMax.epley(70.0, 1))
        assertNull(EstimatedOneRepMax.epley(70.0, 11))
        assertEquals(40.0, EstimatedOneRepMax.epley(30.0, 10))
    }

    @Test fun countChangesRetryOnlyIdentifiableTopSetsAndNeverMoveAnExtraSetIntoTheRoutine() {
        val p = plan(40.0 to 8, 50.0 to 10)
        val day = log(p, reps = listOf(9, 6))
        val extra = LoggedSet(30.0, 12, 12)
        val withDrop = day.copy(sets = day.sets + extra)
        val added = p.copy(sets = listOf(p.sets.first(), ProgressionSetTarget("extra", 45.0, 8), p.sets.last()))
        assertEquals(listOf(9, 8, 7), next(added, day)!!.map { it.targetReps })
        assertEquals(listOf(9, 7), next(p, withDrop)!!.map { it.targetReps })
        assertNull(next(p, withDrop.copy(sets = withDrop.sets.map { it.copy(positionKey = "") })))
        assertNull(next(p.copy(sets = p.sets.take(1)), day))
        assertEquals(listOf(9, 7), next(p, withDrop.copy(sets = day.sets + extra.copy(weightKg = 55.0)))!!.map { it.targetReps })
        // The heaviest set of the day failed and is not part of the routine: hold.
        assertNull(next(p, withDrop.copy(sets = day.sets + extra.copy(weightKg = 55.0, reps = 5))))
    }

    @Test fun hingesProgressLikeBigLiftsAndLoadedSmallMovesLikeIsolation() {
        val hinge = plan(100.0 to 8, pattern = "hinge")
        assertEquals(9, next(hinge, log(hinge))!!.single().targetReps)
        val top = plan(100.0 to 10, pattern = "hinge")
        assertEquals(105.0 to 9, next(top, log(top, 1), log(top, 2))!!.single().let { it.weightKg to it.targetReps })
        for (pattern in listOf("shrug", "calf", "forearm", "core_flexion", "core_stability", "core_rotation")) {
            val p = plan(50.0 to 12, pattern = pattern)
            assertEquals(55.0 to 10, next(p, log(p, 1), log(p, 2))!!.single().let { it.weightKg to it.targetReps }, pattern)
        }
        val base = plan(10.0 to 20, pattern = "front_raise")
        val front = base.copy(key = base.key.copy(equipment = "케이블"))
        assertEquals(15.0 to 12, next(front, log(front, 1), log(front, 2))!!.single().let { it.weightKg to it.targetReps })
    }
    @Test fun bodyweightPushUpsDipsPullUpsSquatsAndCoreKeepGainingRepsWithoutWeight() {
        for (pattern in listOf("push_up", "dip", "vertical_pull", "squat", "core_flexion", "core_stability", "core_rotation")) {
            val p = plan(null to 15, null to 15, pattern = pattern, load = ProgressionLoad.BODYWEIGHT)
            assertEquals(listOf(15, 15), next(p, log(p))!!.map { it.targetReps }, pattern)
            val first = p.copy(sets = next(p, log(p, 1), log(p, 2))!!)
            assertEquals(listOf(null to 16, null to 15), first.sets.map { it.weightKg to it.targetReps }, pattern)
            assertEquals(listOf(16, 16), next(first, log(p, 1), log(p, 2), log(first, 3))!!.map { it.targetReps }, pattern)
        }
    }
    @Test fun bodyweightRowsLegCurlsAndBridgesKeepGainingRepsWithoutWeight() {
        for (pattern in listOf("row", "leg_curl", "hip")) {
            val p = plan(null to 15, null to 15, pattern = pattern, load = ProgressionLoad.BODYWEIGHT)
            assertEquals(listOf(16, 15), next(p, log(p, 1), log(p, 2))!!.map { it.targetReps }, pattern)
        }
    }
    @Test fun carriesAndOlympicLiftsStayOutOfProgression() {
        val base = plan(20.0 to 10, pattern = "forearm")
        val carry = base.copy(key = base.key.copy(exerciseId = "farmers_carry"))
        assertNull(next(carry, log(carry)))
        val clean = plan(60.0 to 5, pattern = "full_body")
        assertNull(next(clean, log(clean)))
    }

    @Test fun aOneOffSetCountStillConfirmsThePlannedSets() {
        val p = plan(70.0 to 10, 70.0 to 10)
        fun more(day: Long) = log(p, day).let { it.copy(sets = it.sets + LoggedSet(70.0, 10, 10)) }
        assertEquals(listOf(75.0 to 8, 70.0 to 10), next(p, more(1), more(2))!!.map { it.weightKg to it.targetReps })
        assertEquals(listOf(75.0 to 8, 70.0 to 10), next(p, more(1), log(p, 2))!!.map { it.weightKg to it.targetReps })
        fun fewer(day: Long, reps: Int = 10) = log(p, day).let { it.copy(sets = listOf(it.sets[0].copy(reps = reps))) }
        assertEquals(listOf(75.0 to 8, 70.0 to 10), next(p, fewer(1), fewer(2))!!.map { it.weightKg to it.targetReps })
        // A shorter day neither confirms nor breaks the full ones, unless something was missed on it.
        assertEquals(75.0, next(p, log(p, 1), fewer(2), log(p, 3))!!.first().weightKg)
        assertEquals(70.0, next(p, log(p, 1), fewer(2, 8), log(p, 3))!!.first().weightKg)
    }
    @Test fun leavingOutTheHeaviestSetDoesNotAdvanceTheLighterOnes() {
        val p = plan(60.0 to 8, 70.0 to 8)
        val short = log(p).let { it.copy(sets = it.sets.take(1)) }
        assertEquals(listOf(60.0 to 8, 70.0 to 8), next(p, short)!!.map { it.weightKg to it.targetReps })
    }

    @Test fun repsAtOrOverTheCeilingConfirmARaiseAfterOneBigDay() {
        val p = plan(70.0 to 10, upper = 10)
        val big = log(p, 1, listOf(13))
        val after = p.copy(sets = next(p, big)!!)
        assertEquals(70.0 to 13, after.sets.single().let { it.weightKg to it.targetReps })
        val second = log(after, 2, listOf(12))
        assertEquals(75.0 to 10, next(after, big, second)!!.single().let { it.weightKg to it.targetReps })
        assertEquals(70.0 to 12, next(after, big, second, speed = ProgressionSpeed.SLOW)!!.single().let { it.weightKg to it.targetReps })
        // Below the ceiling it is still a miss, and a goal the routine set higher stays the ceiling.
        assertEquals(70.0 to 10, next(after, big, log(after, 2, listOf(9)))!!.single().let { it.weightKg to it.targetReps })
        val goal = plan(70.0 to 14, upper = 14)
        assertEquals(70.0 to 13, next(goal, log(goal, 1, listOf(12)), log(goal, 2, listOf(12)))!!.single().let { it.weightKg to it.targetReps })
    }
}
