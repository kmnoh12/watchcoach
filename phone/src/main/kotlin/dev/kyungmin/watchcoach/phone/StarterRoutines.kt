package dev.kyungmin.watchcoach.phone

import android.content.Context
import java.io.File

/** How many days a week's training is divided into. Each day's stored Korean name is translated by [DisplayLabels.title]. */
enum class RoutineSplit(val perWeek: String, val days: List<String>) {
    FULL("2~3", listOf("full_a", "full_b")),
    TWO("2~4", listOf("chest_back", "shoulders_legs")),
    THREE("3~6", listOf("back_biceps", "chest_triceps", "shoulders_legs")),
    FOUR("4", listOf("shoulders", "back_biceps", "chest_triceps", "arms_legs")),
    FIVE("5", listOf("chest", "back", "shoulders", "legs", "arms"));

    companion object {
        /** Preselected in the first-launch question; someone new, or who did not say, starts with the whole body. */
        fun recommended(experience: String): RoutineSplit = when (experience) {
            "NOVICE" -> TWO
            "INTERMEDIATE", "ADVANCED" -> FOUR
            else -> FULL
        }
    }
}

/**
 * Routines a new user can follow right away, for the split they picked, with common gym equipment and weights from
 * [ExerciseDefaults]. Every day goes from large muscles to small ones. Only a brand-new install is given them unasked.
 */
internal object StarterRoutines {
    /** [easy] replaces the exercise for someone new to the gym; null leaves it out for them. */
    private class Plan(val id: String, val working: Int, val reps: Int, val warmups: Int = 0, val easy: String? = id)
    private class Day(val name: String, val muscles: String, val plans: List<Plan>)

    private val days = mapOf(
        "full_a" to Day("전신 A", "하체, 가슴, 등, 어깨", listOf(
            Plan("barbell_squat", 3, 10, 1, easy = "leg_press"), Plan("seated_leg_curl", 3, 12),
            Plan("flat_bench", 3, 10, 1, easy = "chest_press"), Plan("lat_pull_down", 3, 10, 1),
            Plan("machine_shoulder_press", 3, 10), Plan("crunch", 3, 15),
        )),
        "full_b" to Day("전신 B", "하체, 등, 가슴, 어깨", listOf(
            Plan("leg_press", 3, 10, 1), Plan("leg_extension", 3, 12),
            Plan("seated_row", 3, 10, 1), Plan("incline_bench", 3, 10, 1, easy = "incline_machine_chest_press_pin"),
            Plan("dumbbell_lateral_raise", 3, 15), Plan("crunch", 3, 15),
        )),
        "chest_back" to Day("가슴·등", "가슴, 등", listOf(
            Plan("flat_bench", 4, 10, 1, easy = "chest_press"), Plan("lat_pull_down", 4, 10, 1),
            Plan("incline_bench", 3, 10, 1, easy = "incline_machine_chest_press_pin"),
            Plan("barbell_row", 3, 10, 1, easy = null), Plan("seated_row", 3, 10), Plan("machine_fly", 3, 12),
        )),
        "shoulders_legs" to Day("어깨·하체", "하체, 어깨", listOf(
            Plan("barbell_squat", 3, 10, 1, easy = null), Plan("leg_press", 3, 10, 1),
            Plan("seated_leg_curl", 3, 12), Plan("leg_extension", 3, 12),
            Plan("machine_shoulder_press", 3, 10, 1), Plan("dumbbell_lateral_raise", 4, 15),
            Plan("machine_reverse_fly", 3, 12, easy = null),
        )),
        "back_biceps" to Day("등·이두", "등, 이두", listOf(
            Plan("assisted_pull_up", 3, 10, 1, easy = null), Plan("lat_pull_down", 3, 10, 1),
            Plan("barbell_row", 3, 10, 1, easy = null), Plan("seated_row", 3, 10, 1),
            Plan("ez_biceps_curl", 3, 12, easy = "dumbbell_curl"), Plan("hammer_curl", 3, 12),
        )),
        "chest_triceps" to Day("가슴·삼두", "가슴, 삼두", listOf(
            Plan("flat_bench", 4, 10, 1, easy = "chest_press"),
            Plan("incline_bench", 3, 10, 1, easy = "incline_machine_chest_press_pin"), Plan("machine_fly", 4, 12),
            Plan("cable_pushdown", 3, 12), Plan("cable_overhead_extension", 3, 12, easy = null),
        )),
        "shoulders" to Day("어깨", "어깨", listOf(
            Plan("machine_shoulder_press", 4, 10, 1), Plan("dumbbell_shoulder_press", 3, 10, 1, easy = null),
            Plan("dumbbell_lateral_raise", 4, 15), Plan("one_arm_cable_lateral", 3, 15, easy = null),
            Plan("machine_reverse_fly", 4, 12), Plan("face_pull", 3, 15),
        )),
        "arms_legs" to Day("팔·하체", "하체, 이두, 삼두", listOf(
            Plan("leg_press", 4, 10, 1), Plan("seated_leg_curl", 3, 12), Plan("leg_extension", 3, 12),
            Plan("ez_biceps_curl", 3, 12, easy = "dumbbell_curl"), Plan("cable_pushdown", 3, 12),
            Plan("incline_hammer_curl", 3, 12, easy = null), Plan("cable_overhead_extension", 3, 12, easy = null),
        )),
        "chest" to Day("가슴", "가슴", listOf(
            Plan("flat_bench", 4, 10, 1, easy = "chest_press"),
            Plan("incline_bench", 4, 10, 1, easy = "incline_machine_chest_press_pin"),
            Plan("dumbbell_bench", 3, 10, easy = null), Plan("machine_fly", 4, 12),
        )),
        "back" to Day("등", "등", listOf(
            Plan("assisted_pull_up", 3, 10, 1), Plan("lat_pull_down", 4, 10, 1),
            Plan("barbell_row", 4, 10, 1, easy = null), Plan("seated_row", 4, 10, 1), Plan("dumbbell_pullover", 3, 12, easy = null),
        )),
        "legs" to Day("하체", "하체", listOf(
            Plan("barbell_squat", 4, 10, 1, easy = null), Plan("leg_press", 4, 10, 1),
            Plan("seated_leg_curl", 4, 12), Plan("leg_extension", 4, 12), Plan("standing_calf_raise", 4, 15),
        )),
        "arms" to Day("팔", "삼두, 이두", listOf(
            Plan("cable_pushdown", 4, 12, 1), Plan("ez_biceps_curl", 4, 12, 1, easy = "dumbbell_curl"),
            Plan("cable_overhead_extension", 3, 12), Plan("hammer_curl", 3, 12),
            Plan("rope_extension", 3, 15, easy = null), Plan("preacher_curl", 3, 12, easy = null),
        )),
    )

    /** The stored names of a split's days, in order. */
    fun dayNames(split: RoutineSplit): List<String> = split.days.map { days.getValue(it).name }

    fun routines(profile: WorkoutProfile? = null, split: RoutineSplit = RoutineSplit.FULL): MutableList<WorkoutRoutine> {
        val fresh = profile == null || profile.experience.isEmpty() || profile.experience == "NEW"
        return split.days.mapTo(mutableListOf()) { id ->
            val day = days.getValue(id)
            WorkoutRoutine(id, day.name, day.muscles, lastPerformed = "기록 없음",
                exercises = day.plans.filter { !fresh || it.easy != null }.mapTo(mutableListOf()) { plan ->
                    val exercise = WorkoutData.catalog.first { it.id == if (fresh) plan.easy else plan.id }
                    val weight = ExerciseDefaults.startingWeight(exercise, profile)
                    val warmups = List(plan.warmups) {
                        PlannedSet(ExerciseDefaults.warmupWeight(exercise, weight), if (plan.reps > 10) 15 else 12,
                            setType = SetType.WARMUP)
                    }
                    val working = List(if (fresh) minOf(plan.working, 3) else plan.working) { PlannedSet(weight, plan.reps) }
                    RoutineExercise(exercise, (warmups + working).toMutableList(), ExerciseDefaults.restSeconds(exercise))
                })
        }
    }

    private const val PREFS = "starter-routines"
    private const val PROFILE_PENDING = "profile-pending"
    private const val RELOAD = "reload"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Writes the starter routines on a brand-new install. Call before anything else writes app data: an updated app, a
     * restored backup or any earlier data means the person already saw the original routines, which stay untouched.
     */
    fun seedIfFreshInstall(context: Context) {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        // Zero means the system does not say when it was installed; treat that as an existing install.
        if (info.firstInstallTime <= 0 || info.firstInstallTime != info.lastUpdateTime || hasEarlierData(context)) return
        val store = RoutineLibraryStore(context)
        check(store.load().getOrThrow() == null)
        store.save(RoutineLibrary(routines(), emptyList())).getOrThrow()
        prefs(context).edit().putBoolean(PROFILE_PENDING, true).commit()
    }

    private fun hasEarlierData(context: Context): Boolean {
        val files = listOf("routine-library.json", "routine-library.json.bak", "device-profile/workout-profile.json")
            .map { File(context.filesDir, it) } +
            listOf("workout-profile.json", "ai-coach.json").map { File(context.noBackupFilesDir, it) } +
            listOf(PREFS, "exercise-history", "workout-log", "workout-session", "ui-settings", "finished-workouts")
                .map { File(context.applicationInfo.dataDir, "shared_prefs/$it.xml") }
        return files.any { it.exists() }
    }

    /** True until the first-launch profile step is saved or skipped. */
    fun profileStepPending(context: Context): Boolean = prefs(context).getBoolean(PROFILE_PENDING, false)

    /** The profile is already saved. A failed weight update must not leave the editor on its old revision. */
    fun finishProfileStep(context: Context, profile: WorkoutProfile?, split: RoutineSplit = RoutineSplit.FULL): Boolean {
        if (!profileStepPending(context)) return true
        val update = runCatching {
            if (profile == null) return@runCatching
            val store = RoutineLibraryStore(context)
            val saved = store.load().getOrThrow()
            if (saved != null && numbers(saved.routines) == numbers(routines()) &&
                ExerciseHistoryStore(context).load().all.isEmpty()
            ) {
                store.save(saved.copy(routines = routines(profile, split))).getOrThrow()
                check(prefs(context).edit().putBoolean(RELOAD, true).commit())
            }
        }
        val finished = prefs(context).edit().putBoolean(PROFILE_PENDING, false).commit()
        return update.isSuccess && finished
    }

    /** True once after [finishProfileStep] replaced the routines on disk. */
    fun consumeReload(context: Context): Boolean = prefs(context).getBoolean(RELOAD, false)
        .also { if (it) prefs(context).edit().remove(RELOAD).commit() }

    private fun numbers(routines: List<WorkoutRoutine>) = routines.map { routine ->
        routine.id to routine.exercises.map { item ->
            item.exercise.id to item.sets.map { Triple(it.weightKg, it.targetReps, it.setType) }
        }
    }
}
