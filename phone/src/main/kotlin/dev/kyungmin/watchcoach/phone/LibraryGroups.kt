package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.ExerciseHistory
import dev.kyungmin.watchcoach.core.ExerciseSubstitutes
import dev.kyungmin.watchcoach.core.ExerciseTaxonomy
import dev.kyungmin.watchcoach.core.HoldExercise
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.cleanWeightText

/** What the user really did, as the add-exercise screen needs it: the last best set per exercise, and ids by recency and by habit. */
class LibraryHistory(val last: Map<String, String> = emptyMap(), val recent: List<String> = emptyList(), val frequent: List<String> = emptyList()) {
    companion object {
        private const val MAX_LISTED = 24
        /** One session is a try, not a habit. */
        private const val HABIT_SESSIONS = 2

        fun from(history: ExerciseHistory, today: Long): LibraryHistory {
            fun done(set: LoggedSet) = set.completed && !set.isWarmup && if (set.durationSeconds != null) set.durationSeconds!! > 0 else set.repsEntered && set.reps > 0
            val logs = history.all.filter { log -> log.epochDay <= today && log.sets.any(::done) }.groupBy { it.exerciseId }
            val newest = logs.mapValues { (_, list) -> list.maxWith(compareBy({ it.epochDay }, { it.startedAtMs })) }
            val habit = logs.mapValues { (_, list) -> list.map { it.epochDay }.toSet() }.filterValues { it.size >= HABIT_SESSIONS }
                .mapValues { (_, days) -> ExerciseSubstitutes.recentSessions(days, today) }
            return LibraryHistory(
                newest.mapValues { (_, log) ->
                    val best = log.sets.filter(::done).maxWith(compareBy({ it.weightKg ?: 0.0 }, { it.durationSeconds ?: it.reps }))
                    val amount = best.durationSeconds?.let(HoldExercise::time)
                    val weight = best.weightKg?.takeIf { it > 0 }?.let { cleanWeightText(it) + "kg" }
                    if (weight != null) "$weight × ${amount ?: best.reps}" else amount ?: "${best.reps}회"
                },
                newest.entries.sortedWith(compareByDescending<Map.Entry<String, dev.kyungmin.watchcoach.core.ExerciseLog>> { it.value.epochDay }
                    .thenByDescending { it.value.startedAtMs }.thenByDescending { it.value.exerciseIndex }).map { it.key }.take(MAX_LISTED),
                habit.entries.sortedByDescending { it.value }.map { it.key }.take(MAX_LISTED),
            )
        }
    }
}

/** One titled row of picture tiles on the add-exercise screen. */
data class LibraryGroup(val title: String, val members: List<ExerciseDefinition>)

object LibraryGroups {
    const val OTHERS = "그 외"

    /**
     * Exercises shown with a family they are not stored under. The stored family is part of what makes two workouts
     * comparable, so it stays as it is.
     */
    private val shownWith = mapOf(
        "dumbbell_lateral_raise" to "레터럴 레이즈", "machine_reverse_fly" to "리버스 플라이", "external_rotation" to "외회전",
        "cable_overhead_extension" to "오버헤드 익스텐션", "rope_overhead_extension" to "오버헤드 익스텐션", "dumbbell_triceps_extension" to "오버헤드 익스텐션",
        "leg_press" to "레그 프레스", "seated_leg_curl" to "레그 컬", "sit_up" to "크런치·싯업", "one_arm_cable_row" to "케이블 로우",
        "cable_seated_row" to "케이블 로우", "single_arm_cable_seated_row" to "케이블 로우", "seated_cable_row_close" to "케이블 로우",
        "landmine_press" to "랜드마인 프레스", "single_arm_landmine_press" to "랜드마인 프레스", "landmine_shoulder_press" to "랜드마인 프레스",
        "close_grip_bench_press" to "클로즈그립 프레스", "smith_close_grip_bench_press" to "클로즈그립 프레스",
        "smith_decline_close_grip_bench_press" to "클로즈그립 프레스", "jm_press" to "클로즈그립 프레스", "smith_jm_press" to "클로즈그립 프레스",
        "machine_torso_rotation" to "코어 회전", "pallof_press" to "코어 회전", "ab_wheel_rollout" to "플랭크·홀드",
        "dumbbell_reverse_curl" to "덤벨 컬", "concentration_curl" to "덤벨 컬", "single_arm_incline_bench_curl" to "프리처 컬",
        "tate_press" to "스컬크러셔", "rolling_triceps_extension" to "스컬크러셔", "machine_triceps_extension" to "스컬크러셔",
        "hyperextension" to "허리·힌지", "good_morning" to "허리·힌지", "rack_pull" to "허리·힌지",
        "hip_adduction" to "힙 운동", "hip_abduction" to "힙 운동", "thruster" to "클린·스내치", "kettlebell_swing" to "클린·스내치",
        "viking_press" to "머신 숄더 프레스", "cuban_press" to "덤벨 숄더 프레스", "straight_arm_pulldown" to "풀오버", "inverted_row" to "바벨 로우",
        "leg_extension" to "레그 컬", "face_pull" to "리버스 플라이",
    )

    /** Titles that must also cover what [shownWith] adds. */
    private val titles = mapOf("레그 컬" to "레그 컬·익스텐션", "스컬크러셔" to "스컬크러셔·익스텐션", "클린·스내치" to "클린·스내치·스윙",
        "바벨 로우" to "바벨·맨몸 로우")

    private fun family(e: ExerciseDefinition) = shownWith[e.id] ?: e.family

    /**
     * The rows of one body part, in the catalogue's section order. A family is a row; exercises on their own share the row of
     * their section ("스쿼트"), and what is still alone ends up in one last row instead of a row each.
     */
    fun of(entries: List<Pair<ExerciseDefinition, Int>>, sectionTitle: (ExerciseDefinition) -> String): List<LibraryGroup> {
        val sorted = entries.sortedBy { it.second }.map { it.first }
        val families = sorted.groupBy(::family).filterKeys { it.isNotEmpty() }.filterValues { it.size >= 2 }
        val single = sorted.filter { family(it) !in families }
        val sections = single.groupBy(sectionTitle).filterValues { it.size >= 2 }.filterKeys { it != ExerciseTaxonomy.OTHER_TITLE }
        val rows = LinkedHashMap<String, List<ExerciseDefinition>>()
        val alone = mutableListOf<ExerciseDefinition>()
        for (e in sorted) {
            val family = family(e); val section = sectionTitle(e)
            when {
                family in families -> rows.putIfAbsent(titles[family] ?: family, families.getValue(family))
                section in sections -> rows.putIfAbsent(section, sections.getValue(section))
                else -> alone += e
            }
        }
        return rows.map { (title, members) -> LibraryGroup(title, members) } +
            if (alone.isEmpty()) emptyList() else listOf(LibraryGroup(if (rows.isEmpty() && alone.size == 1) alone.single().name else OTHERS, alone))
    }

    /** Names that would say too little, or repeat each other, after the title's words are taken out. */
    private val shortNames = mapOf(
        "barbell_biceps_curl" to "바벨", "ez_biceps_curl" to "이지바", "dumbbell_curl" to "양손", "wide_pulldown_machine" to "와이드 머신",
        "crunch" to "크런치", "sit_up" to "싯업", "decline_sit_up" to "디클라인 싯업",
        "leg_extension" to "레그 익스텐션", "step_up" to "스텝업", "snatch" to "스내치", "plank" to "플랭크", "squat" to "맨몸",
        "bent_over_dumbbell_row" to "양손", "high_row_machine" to "양손", "cable_curl" to "양손", "landmine_press" to "양손",
        "close_grip_bench_press" to "바벨", "smith_close_grip_bench_press" to "스미스", "smith_decline_close_grip_bench_press" to "스미스 디클라인",
        "straight_arm_pulldown" to "스트레이트 암", "assisted_pull_up" to "어시스티드", "assisted_chin_up" to "어시스티드 친업",
        "hip_adduction" to "이너 타이", "hip_abduction" to "아웃 타이",
    )

    /** The exercise without the words its row title already says: "인클라인 핀식" under "체스트 프레스". */
    fun shortName(title: String, e: ExerciseDefinition): String {
        if (title == OTHERS) return e.name
        shortNames[e.id]?.let { return it }
        val words = title.split(' ', '·').filter { it.isNotBlank() }.map(::plain)
        val said = words.indices.flatMap { from -> (from until words.size).map { words.subList(from, it + 1).joinToString("") } }.toSet() + setOf("바이셉", "트라이셉", "리어델트", "익스터널", "로테이션")
        val rest = e.name.replace('(', ' ').replace(")", "").split(' ').filter { it.isNotBlank() && plain(it) !in said }
        return rest.joinToString(" ").ifEmpty { if ("프레스" in title && e.bodyCategory == "가슴") "플랫" else "기본" }
    }

    private fun plain(word: String) = word.replace("푸쉬업", "푸시업").replace("트라이셉스", "트라이셉")
}
