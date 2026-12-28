package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.RecordTier
import dev.kyungmin.watchcoach.phone.ui.hasGrowth
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR")
class ResultChangeSummaryPresentationTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clear() {
        listOf(
            "finished-workouts",
            "workout-units",
            "exercise-history",
            "workout-log",
            "progression-plans",
            "progression-settings",
            "progression-increments",
        ).forEach {
            context.getSharedPreferences(it, 0).edit().clear().commit()
        }
    }

    private fun set(
        exerciseIndex: Int,
        id: String,
        setIndex: Int,
        weightKg: Double?,
        reps: Int,
        targetReps: Int = reps,
        equipment: String = "",
        pattern: String = "",
        name: String = id,
        kind: ExerciseKind = ExerciseKind.RESISTANCE,
        durationSeconds: Int? = null,
        targetDurationSeconds: Int? = null,
    ): PlannedSetSnapshot {
        val def = WorkoutData.catalog.firstOrNull { it.id == id }
        return PlannedSetSnapshot(
            exerciseIndex = exerciseIndex,
            exerciseId = id,
            setIndex = setIndex,
            targetReps = targetReps,
            weightKg = weightKg,
            completed = true,
            setType = "NORMAL",
            performedReps = if (kind == ExerciseKind.HOLD) null else reps,
            equipment = equipment.ifBlank { def?.equipment.orEmpty() },
            pattern = pattern.ifBlank { def?.pattern.orEmpty() },
            bodyCategory = def?.bodyCategory.orEmpty(),
            family = "flat",
            gripType = "노멀",
            exerciseName = name.ifBlank { def?.name ?: id },
            repSource = SetRepSource.MANUAL,
            exerciseKind = kind,
            durationSeconds = durationSeconds,
            targetDurationSeconds = targetDurationSeconds,
        )
    }

    private fun finish(id: String, startedAtMs: Long, sets: List<PlannedSetSnapshot>, routineId: String = "back", usePounds: Boolean = false) {
        val snapshot = WorkoutSnapshot(
            sessionId = id,
            routineId = routineId,
            exerciseIndex = 0,
            setIndex = 0,
            plannedSets = sets.mapIndexed { i, s -> s.copy(setId = "$id-$i", attemptId = "a") },
            performedReps = emptyMap(),
            phase = WorkoutPhase.WORKING,
            restEndAtMs = 0,
            pausedRestRemainingMs = 0,
            paused = false,
            startedAtMs = startedAtMs,
            pausedSinceMs = 0,
            totalPausedMs = 0,
            lastSequence = 0,
            lastCompletedSetKey = null,
            captureStates = emptyMap(),
        )
        FinishedWorkoutStore(context).finish(snapshot, "등·이두", 45, usePounds)
    }

    @Test
    fun mixedUnitsSurviveTheNextWorkout() {
        val units = WorkoutUnitStore(context)
        units.save("mixed", setOf("lat_pull_down"))
        finish("mixed", 1_000_000L, listOf(
            set(0, "lat_pull_down", 0, 20.0, 10),
            set(1, "seated_row", 0, 30.0, 10),
        ), usePounds = true)
        val original = loadResultPresentation(context, "mixed").exercises.map { it.best }
        assertEquals(listOf("44.1lb × 10회", "30kg × 10회"), original)

        units.save("next", setOf("seated_row"))
        assertEquals(original, loadResultPresentation(context, "mixed").exercises.map { it.best })
    }

    @Test
    fun prDeltaAndNextGoalsBundleOnProgressSession() {
        finish(
            "before",
            1_000_000L,
            listOf(
                set(0, "lat_pull_down", 0, 50.0, reps = 8, targetReps = 8, name = "랫풀다운"),
                set(0, "lat_pull_down", 1, 50.0, reps = 8, targetReps = 8, name = "랫풀다운"),
                set(1, "seated_row", 0, 50.0, reps = 10, targetReps = 10, name = "시티드 로우"),
            ),
        )
        finish(
            "today",
            2_000_000L,
            listOf(
                set(0, "lat_pull_down", 0, 55.0, reps = 8, targetReps = 8, name = "랫풀다운"),
                set(0, "lat_pull_down", 1, 55.0, reps = 8, targetReps = 8, name = "랫풀다운"),
                set(1, "seated_row", 0, 50.0, reps = 11, targetReps = 10, name = "시티드 로우"),
            ),
        )

        val result = loadResultPresentation(context, "today")

        // PRs sorted by tier (MAX_WEIGHT before REPS)
        assertEquals(2, result.records.size)
        assertEquals(RecordTier.MAX_WEIGHT, result.records[0].tier)
        assertEquals("55kg", result.records[0].headline)
        assertEquals("이전 50kg · +5kg", result.records[0].detail)
        assertEquals(RecordTier.REPS, result.records[1].tier)
        assertEquals("50kg 11회", result.records[1].headline)

        // Session delta: prev volume = 800 + 500 = 1300, curr = 880 + 550 = 1430 (+130kg, +10.0%), reps 26 -> 27 (+1회)
        val delta = requireNotNull(result.sessionDelta)
        assertEquals("+130kg", delta.volumeDelta)
        assertEquals("+10.0%", delta.volumePercent)
        assertEquals(1, delta.volumeDirection)
        assertEquals("+1회", delta.repsDelta)
        assertEquals(1, delta.repsDirection)

        // Next goal: lat_pull_down hit 8/8 (< upper 10) -> steps up to 55kg x 9 (+1회)
        val latGoal = result.nextGoals.firstOrNull { it.exerciseId == "lat_pull_down" }
        assertNotNull(latGoal)
        assertEquals("55kg × 9회", latGoal!!.target)
        assertEquals("+1회", latGoal.delta)
        assertTrue(latGoal.steppedUp)
    }

    @Test
    fun missedTopSetShowsOneMoreThanActualEvenWhenAnotherTopSetHitItsGoal() {
        finish("row", 1_000_000L, listOf(
            set(0, "seated_row", 0, 40.0, reps = 8),
            set(0, "seated_row", 1, 50.0, reps = 10),
            set(0, "seated_row", 2, 50.0, reps = 6, targetReps = 10),
        ))
        val goal = loadResultPresentation(context, "row").nextGoals.single()
        assertEquals("50kg × 7회", goal.target)
        assertEquals("+1회", goal.delta)
    }

    @Test
    fun mixedUnitsUseEachExercisesOwnStepForNextGoals() {
        val sets = listOf(
            set(0, "lat_pull_down", 0, WeightUnit.LB.toKg(135.0), 10),
            set(1, "seated_row", 0, 55.0, 10),
            set(2, "assisted_pull_up", 0, WeightUnit.LB.toKg(80.0), 10, equipment = "머신", pattern = "vertical_pull"),
        )
        finish("s1", 1_000_000L, sets)
        WorkoutUnitStore(context).save("s2", setOf("lat_pull_down", "assisted_pull_up"))
        finish("s2", 2_000_000L, sets, usePounds = true)
        val goals = loadResultPresentation(context, "s2").nextGoals.associateBy { it.exerciseId }
        assertEquals("+10lb", goals.getValue("lat_pull_down").delta)
        assertTrue(goals.getValue("lat_pull_down").target.startsWith("145lb × "))
        assertEquals("+5kg", goals.getValue("seated_row").delta)
        assertEquals("−10lb", goals.getValue("assisted_pull_up").delta)
        assertTrue(goals.getValue("assisted_pull_up").target.startsWith("70lb × "))
    }

    @Test
    fun weightIncreaseNextGoalAppearsAfterConfirmationStreak() {
        val sets = listOf(
            set(0, "lat_pull_down", 0, 55.0, reps = 10, targetReps = 10, name = "랫풀다운"),
            set(0, "lat_pull_down", 1, 55.0, reps = 10, targetReps = 10, name = "랫풀다운"),
        )
        finish("s1", 1_000_000L, sets)
        finish("s2", 2_000_000L, sets)

        val result = loadResultPresentation(context, "s2")
        val goal = result.nextGoals.single { it.exerciseId == "lat_pull_down" }
        assertEquals("+5kg", goal.delta)
        assertTrue(goal.target.startsWith("60kg × "))
        assertTrue(goal.steppedUp)
    }

    @Test
    fun holdExerciseNextGoalAddsFiveSecondsWhenTargetMet() {
        finish(
            "hold",
            1_000_000L,
            listOf(
                set(
                    0, "plank", 0, null, reps = 0, name = "플랭크",
                    kind = ExerciseKind.HOLD, durationSeconds = 60, targetDurationSeconds = 60,
                ),
            ),
        )
        val result = loadResultPresentation(context, "hold")
        val goal = result.nextGoals.single { it.exerciseId == "plank" }
        assertEquals("65초", goal.target)
        assertEquals("+5초", goal.delta)
        assertTrue(goal.steppedUp)
        // Hold-only workout has no bogus reps delta
        assertNull(result.sessionDelta)
    }

    @Test
    fun nextGoalsRespectDisabledProgressionSetting() {
        ProgressionSettingsStore(context).save(ProgressionSettings(enabled = false)).getOrThrow()
        finish("s1", 1_000_000L, listOf(set(0, "lat_pull_down", 0, 55.0, reps = 8, targetReps = 8)))
        assertTrue(loadResultPresentation(context, "s1").nextGoals.isEmpty())
    }

    @Test
    fun growthLinesShowOnlyWhenSetsOrIntensityIncreasedAndPreserveUnchangedSetCountFormat() {
        // 1) First workout: nothing increased vs previous -> muscleLines empty
        finish(
            "first",
            1_000_000L,
            listOf(
                set(0, "machine_fly", 0, 20.0, reps = 8),
                set(0, "machine_fly", 1, 20.0, reps = 8),
            ),
            routineId = "chest",
        )
        assertTrue(loadResultPresentation(context, "first").muscleLines.isEmpty())

        // 2) Exact repeat (2->2, 0%): nothing increased -> muscleLines empty
        finish(
            "same",
            2_000_000L,
            listOf(
                set(0, "machine_fly", 0, 20.0, reps = 8),
                set(0, "machine_fly", 1, 20.0, reps = 8),
            ),
            routineId = "chest",
        )
        assertTrue(loadResultPresentation(context, "same").muscleLines.isEmpty())

        // 3) Same set count (2->2) but intensity increased (+10%): shown, and keeps "2→2" format intact
        finish(
            "stronger",
            3_000_000L,
            listOf(
                set(0, "machine_fly", 0, 22.0, reps = 8),
                set(0, "machine_fly", 1, 22.0, reps = 8),
            ),
            routineId = "chest",
        )
        assertEquals(listOf("가슴 세트 2→2 · 강도 +10%"), loadResultPresentation(context, "stronger").muscleLines)

        // 4) Decreased sets and intensity: hidden
        finish(
            "weaker",
            4_000_000L,
            listOf(set(0, "machine_fly", 0, 18.0, reps = 8)),
            routineId = "chest",
        )
        assertTrue(loadResultPresentation(context, "weaker").muscleLines.isEmpty())

        // Direct boundary checks on hasGrowth()
        assertFalse(MuscleProgressRow("가슴", 8.0, 8.0, first = false, intensityPercent = 0.04, compared = 1, exercises = 1, newExercises = 0).hasGrowth())
        assertTrue(MuscleProgressRow("가슴", 8.0, 8.0, first = false, intensityPercent = 0.1, compared = 1, exercises = 1, newExercises = 0).hasGrowth())
        assertTrue(MuscleProgressRow("가슴", 9.0, 8.0, first = false, intensityPercent = 0.0, compared = 1, exercises = 1, newExercises = 0).hasGrowth())
        assertFalse(MuscleProgressRow("가슴", 8.0, null, first = true, intensityPercent = null, compared = 0, exercises = 1, newExercises = 1).hasGrowth())
    }

    @Test
    fun sessionDeltaHandlesBodyweightOnlyDecreasedAndUnchangedSessions() {
        // Bodyweight-only (no kg volume, only reps delta)
        finish("bw1", 1_000_000L, listOf(set(0, "push_up", 0, null, reps = 10, equipment = "맨몸")), routineId = "bw")
        finish("bw2", 2_000_000L, listOf(set(0, "push_up", 0, null, reps = 14, equipment = "맨몸")), routineId = "bw")
        val bwDelta = requireNotNull(loadResultPresentation(context, "bw2").sessionDelta)
        assertNull(bwDelta.volumeDelta)
        assertEquals("+4회", bwDelta.repsDelta)
        assertEquals(1, bwDelta.repsDirection)

        // Decreased weighted session
        finish("w1", 3_000_000L, listOf(set(0, "lat_pull_down", 0, 60.0, reps = 10)), routineId = "w")
        finish("w2", 4_000_000L, listOf(set(0, "lat_pull_down", 0, 50.0, reps = 8)), routineId = "w")
        val down = requireNotNull(loadResultPresentation(context, "w2").sessionDelta)
        assertEquals("−200kg", down.volumeDelta)
        assertEquals("-33.3%", down.volumePercent)
        assertEquals(-1, down.volumeDirection)
        assertEquals("−2회", down.repsDelta)
        assertEquals(-1, down.repsDirection)

        // Unchanged session
        finish("w3", 5_000_000L, listOf(set(0, "lat_pull_down", 0, 50.0, reps = 8)), routineId = "w")
        val flat = requireNotNull(loadResultPresentation(context, "w3").sessionDelta)
        assertEquals("유지", flat.volumeDelta)
        assertNull(flat.volumePercent)
        assertEquals(0, flat.volumeDirection)
        assertEquals("유지", flat.repsDelta)
        assertEquals(0, flat.repsDirection)
    }

    @Test
    fun assistedWeightPrFormatsNegativeAssistanceDeltaCleanly() {
        finish("a1", 1_000_000L, listOf(set(0, "assisted_pull_up", 0, 35.0, reps = 8, equipment = "머신")), routineId = "a")
        finish("a2", 2_000_000L, listOf(set(0, "assisted_pull_up", 0, 30.0, reps = 8, equipment = "머신")), routineId = "a")
        val pr = loadResultPresentation(context, "a2").records.single()
        assertEquals("30kg", pr.headline)
        assertEquals("이전 35kg · −5kg", pr.detail)
        assertFalse(pr.detail.contains("+-"))
    }
}
