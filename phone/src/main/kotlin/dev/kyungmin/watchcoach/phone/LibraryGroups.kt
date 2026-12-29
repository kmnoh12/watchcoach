package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.AssistedExercise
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

        fun from(
            history: ExerciseHistory, today: Long,
            unit: dev.kyungmin.watchcoach.core.WeightUnit = dev.kyungmin.watchcoach.core.WeightUnit.KG,
            repsLabel: (Int) -> String = { "${it}회" },
        ): LibraryHistory {
            fun done(set: LoggedSet) = set.completed && !set.isWarmup && if (set.durationSeconds != null) set.durationSeconds!! > 0 else set.repsEntered && set.reps > 0
            val logs = history.all.filter { log -> log.epochDay <= today && log.sets.any(::done) }.groupBy { it.exerciseId }
            val newest = logs.mapValues { (_, list) -> list.maxWith(compareBy({ it.epochDay }, { it.startedAtMs })) }
            val habit = logs.mapValues { (_, list) -> list.map { it.epochDay }.toSet() }.filterValues { it.size >= HABIT_SESSIONS }
                .mapValues { (_, days) -> ExerciseSubstitutes.recentSessions(days, today) }
            return LibraryHistory(
                newest.mapValues { (_, log) ->
                    val best = if (AssistedExercise.matches(log)) log.sets.filter(::done)
                        .minWithOrNull(compareBy({ AssistedExercise.helpKg(it.weightKg) }, { -(it.durationSeconds ?: it.reps) }))!!
                    else log.sets.filter(::done).maxWith(compareBy({ it.weightKg ?: 0.0 }, { it.durationSeconds ?: it.reps }))
                    val amount = best.durationSeconds?.let(HoldExercise::time)
                    val weight = best.weightKg?.takeIf { it > 0 }?.let { unit.text(it) + unit.label }
                    if (weight != null) "$weight × ${amount ?: best.reps}" else amount ?: repsLabel(best.reps)
                },
                newest.entries.sortedWith(compareByDescending<Map.Entry<String, dev.kyungmin.watchcoach.core.ExerciseLog>> { it.value.epochDay }
                    .thenByDescending { it.value.startedAtMs }.thenByDescending { it.value.exerciseIndex }).map { it.key }.take(MAX_LISTED),
                habit.entries.sortedByDescending { it.value }.map { it.key }.take(MAX_LISTED),
            )
        }
    }
}

/** One titled row of picture tiles on the add-exercise screen, keyed by a stable ASCII code key. */
data class LibraryGroup(
    val title: String,
    val members: List<ExerciseDefinition>,
    val key: String = LibraryGroups.keyForTitle(title),
    val isOthers: Boolean = title == LibraryGroups.OTHERS,
    val singleExerciseId: String? = null,
)

object LibraryGroups {
    const val OTHERS = "그 외"
    const val KEY_OTHERS = "others"

    /** Stable ASCII code keys for every built-in library group and taxonomy section title. */
    internal val TITLE_KEYS: Map<String, String> = mapOf(
        DisplayLabels.CARDIO_CATEGORY to "cardio",
        "고블릿 스쿼트" to "goblet_squat",
        "그 외" to KEY_OTHERS,
        "글루트 킥백" to "glute_kickback",
        "기타" to "misc",
        "덤벨 로우" to "dumbbell_row",
        "덤벨 벤치 프레스" to "dumbbell_bench_press",
        "덤벨 숄더 프레스" to "dumbbell_shoulder_press",
        "덤벨 컬" to "dumbbell_curl",
        "데드리프트" to "deadlift",
        "드래그 컬" to "drag_curl",
        "딥스" to "dips",
        "랜드마인 프레스" to "landmine_press",
        "랫풀다운" to "lat_pulldown",
        "런지·스텝업" to "lunge_step_up",
        "레그 컬" to "leg_curl",
        "레그 컬·익스텐션" to "leg_curl_extension",
        "레그 프레스" to "leg_press",
        "레그레이즈" to "leg_raise",
        "레터럴 레이즈" to "lateral_raise",
        "루마니안 데드리프트" to "romanian_deadlift",
        "리버스 플라이" to "reverse_fly",
        "머신 벤치 프레스" to "machine_bench_press",
        "머신 숄더 프레스" to "machine_shoulder_press",
        "머신 스쿼트" to "machine_squat",
        "머신 시티드 로우" to "machine_seated_row",
        "머신 풀다운" to "machine_pulldown",
        "머신 프론트 풀다운" to "machine_front_pulldown",
        "머신 하이 로우" to "machine_high_row",
        "몸통 굽힘" to "core_flexion",
        "바벨 로우" to "barbell_row",
        "바벨 벤치 프레스" to "barbell_bench_press",
        "바벨 스쿼트 변형" to "barbell_squat_variations",
        "바벨 오버헤드 프레스" to "barbell_overhead_press",
        "바벨·EZ바 컬" to "barbell_ez_curl",
        "바벨·맨몸 로우" to "barbell_bodyweight_row",
        "사이드 레이즈" to "side_raise",
        "수직 당기기" to "vertical_pull",
        "수평 당기기" to "horizontal_pull",
        "슈러그" to "shrug",
        "스미스 벤치 프레스" to "smith_bench_press",
        "스컬크러셔" to "skullcrusher",
        "스컬크러셔·익스텐션" to "skullcrusher_extension",
        "스쿼트" to "squat",
        "스플릿·측면 스쿼트" to "split_lateral_squat",
        "싯업" to "sit_up",
        "업라이트 로우" to "upright_row",
        "오버헤드 익스텐션" to "overhead_extension",
        "외회전" to "external_rotation",
        "원암 로우" to "one_arm_row",
        "익스텐션" to "extension",
        "인클라인 컬" to "incline_curl",
        "전신 운동" to "full_body_moves",
        "전완 운동" to "forearm_moves",
        "체스트 프레스" to "chest_press",
        "카프" to "calf",
        "카프 레이즈" to "calf_raise",
        "컬" to "curl",
        "케이블 로우" to "cable_row",
        "케이블 컬" to "cable_curl",
        "코어 안정" to "core_stability",
        "코어 회전" to "core_rotation",
        "크런치·싯업" to "crunch_sit_up",
        "클로즈그립 프레스" to "close_grip_press",
        "클린·스내치" to "clean_snatch",
        "클린·스내치·스윙" to "clean_snatch_swing",
        "킥백" to "kickback",
        "토르소 로테이션" to "torso_rotation",
        "트라이셉 푸시다운" to "triceps_pushdown",
        "티바 로우" to "tbar_row",
        "푸시다운" to "pushdown",
        "푸시업" to "push_up",
        "풀업" to "pull_up",
        "풀오버" to "pullover",
        "프레스" to "press",
        "프론트 레이즈" to "front_raise",
        "프리처 컬" to "preacher_curl",
        "플라이" to "fly",
        "플랭크·홀드" to "plank_hold",
        "허리 펴기" to "back_extension",
        "허리·힌지" to "back_hinge",
        "회전" to "rotation",
        "후면 어깨" to "rear_delt",
        "힌지" to "hinge",
        "힌지·스윙" to "hinge_swing",
        "힙" to "hip",
        "힙 운동" to "hip_moves",
    )

    fun keyForTitle(title: String): String = TITLE_KEYS[title] ?: title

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
        val grouped = rows.map { (title, members) ->
            LibraryGroup(title = title, members = members, key = keyForTitle(title), isOthers = false)
        }
        val tail = when {
            alone.isEmpty() -> emptyList()
            rows.isEmpty() && alone.size == 1 -> {
                val solo = alone.single()
                listOf(LibraryGroup(title = solo.name, members = alone, key = "solo_${solo.id}", isOthers = false, singleExerciseId = solo.id))
            }
            else -> listOf(LibraryGroup(title = OTHERS, members = alone, key = KEY_OTHERS, isOthers = true))
        }
        return grouped + tail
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

    /**
     * Tile caption under a group row. Korean splits out words already in the row title ("인클라인 핀식" under "체스트 프레스");
     * other languages keep the full localized exercise name because word order and compounds differ by language.
     */
    fun shortName(
        title: String,
        e: ExerciseDefinition,
        localizedName: String = e.name,
        isKorean: Boolean = true,
    ): String {
        if (!isKorean) return localizedName
        if (title == OTHERS) return e.name
        shortNames[e.id]?.let { return it }
        val words = title.split(' ', '·').filter { it.isNotBlank() }.map(::plain)
        val said = words.indices.flatMap { from -> (from until words.size).map { words.subList(from, it + 1).joinToString("") } }.toSet() + setOf("바이셉", "트라이셉", "리어델트", "익스터널", "로테이션")
        val rest = e.name.replace('(', ' ').replace(")", "").split(' ').filter { it.isNotBlank() && plain(it) !in said }
        return rest.joinToString(" ").ifEmpty { if ("프레스" in title && e.bodyCategory == "가슴") "플랫" else "기본" }
    }

    private fun plain(word: String) = word.replace("푸쉬업", "푸시업").replace("트라이셉스", "트라이셉")
}
