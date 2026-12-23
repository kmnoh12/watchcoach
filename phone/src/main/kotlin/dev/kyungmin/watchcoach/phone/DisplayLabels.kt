package dev.kyungmin.watchcoach.phone

import android.content.Context

/**
 * Single presentation boundary translating internal Korean storage/calculation keys
 * (exercise ids, body categories, equipment, muscles, grips, set types, library group keys)
 * right before drawing. Storage, watch/phone wire payloads, and math never call this.
 */
object DisplayLabels {
    /** Built-in exercise display name by [exerciseId]; custom exercises keep [fallbackName] untouched. */
    fun exerciseName(context: Context, exerciseId: String, fallbackName: String): String {
        if (exerciseId !in WorkoutData.builtInExerciseIds) return fallbackName
        if (isKorean(context) && fallbackName.isNotBlank()) return fallbackName
        return lookupString(context, "ex_name_$exerciseId") ?: fallbackName.ifBlank { exerciseId }
    }

    fun exerciseName(context: Context, exercise: ExerciseDefinition): String =
        exerciseName(context, exercise.id, exercise.name)

    fun bodyPart(context: Context, key: String): String {
        val resKey = BODY_KEYS[key] ?: return key
        return lookupString(context, resKey) ?: key
    }

    fun equipment(context: Context, key: String): String {
        val resKey = EQUIPMENT_KEYS[key] ?: return key
        return lookupString(context, resKey) ?: key
    }

    fun muscle(context: Context, key: String): String {
        val resKey = MUSCLE_KEYS[key] ?: return key
        return lookupString(context, resKey) ?: key
    }

    /** Formats a single muscle name for the fatigue summary line under the 3D body figure. */
    fun fatigueMuscle(context: Context, key: String): String {
        val label = muscle(context, key)
        return if (isKorean(context)) label.replace("어깨", " 어깨") else label
    }

    /** Formats a comma-separated stored muscle list (e.g. "가슴, 삼두") for display. */
    fun muscleLine(context: Context, storedMuscles: String): String {
        if (storedMuscles.isBlank()) return storedMuscles
        return storedMuscles.split(",").joinToString(", ") { token ->
            val trimmed = token.trim()
            if (trimmed.isEmpty()) "" else muscle(context, trimmed)
        }
    }

    fun grip(context: Context, key: String): String {
        val resKey = GRIP_KEYS[key] ?: return key
        return lookupString(context, resKey) ?: key
    }

    fun setType(context: Context, type: SetType): String {
        val resKey = "set_type_${type.storageValue.lowercase()}"
        return lookupString(context, resKey) ?: type.displayName
    }

    fun libraryGroup(context: Context, key: String, fallback: String = key): String =
        lookupString(context, "lib_group_$key") ?: fallback

    fun taxonomySection(context: Context, key: String, fallback: String = key): String =
        lookupString(context, "tax_section_$key") ?: fallback

    /** True when the active resolved app resources are Korean (defaults to true before non-Korean packs exist). */
    fun isKorean(context: Context): Boolean =
        (lookupString(context, "i18n_active_lang") ?: "ko") == "ko"

    private fun lookupString(context: Context, resName: String): String? {
        val res = context.resources ?: return null
        val id = res.getIdentifier(resName, "string", context.packageName)
        return if (id != 0) res.getString(id) else null
    }

    internal val BODY_KEYS: Map<String, String> = mapOf(
        "가슴" to "body_chest",
        "등" to "body_back",
        "어깨" to "body_shoulders",
        "삼두" to "body_triceps",
        "이두" to "body_biceps",
        "하체" to "body_legs",
        "코어" to "body_core",
        "전완" to "body_forearms",
        "전신" to "body_full_body",
        "팔" to "body_arms",
        "전체" to "filter_all",
    )

    internal val EQUIPMENT_KEYS: Map<String, String> = mapOf(
        "맨몸" to "equip_bodyweight",
        "덤벨" to "equip_dumbbell",
        "바벨" to "equip_barbell",
        "머신" to "equip_machine",
        "케이블" to "equip_cable",
        "핀 머신" to "equip_pin_machine",
        "기타" to "equip_other",
        "전체" to "filter_all",
    )

    internal val MUSCLE_KEYS: Map<String, String> = mapOf(
        "가슴" to "muscle_chest",
        "광배근" to "muscle_lats",
        "대원근" to "muscle_teres_major",
        "중앙승모" to "muscle_middle_traps",
        "상부승모" to "muscle_upper_traps",
        "승모" to "muscle_traps",
        "기립근" to "muscle_erectors",
        "전면어깨" to "muscle_front_delts",
        "측면어깨" to "muscle_side_delts",
        "후면어깨" to "muscle_rear_delts",
        "어깨" to "muscle_shoulders",
        "이두" to "muscle_biceps",
        "삼두" to "muscle_triceps",
        "전완" to "muscle_forearms",
        "코어" to "muscle_core",
        "복사근" to "muscle_obliques",
        "대퇴사두" to "muscle_quads",
        "대퇴" to "muscle_quads",
        "햄스트링" to "muscle_hamstrings",
        "둔근" to "muscle_glutes",
        "내전근" to "muscle_adductors",
        "종아리" to "muscle_calves",
        "등" to "muscle_back",
        "하체" to "muscle_legs",
        "전신" to "muscle_full_body",
        "팔" to "muscle_arms",
    )

    internal val GRIP_KEYS: Map<String, String> = mapOf(
        "노멀" to "grip_normal",
        "오버핸드" to "grip_overhand",
        "언더핸드" to "grip_underhand",
        "뉴트럴" to "grip_neutral",
        "와이드" to "grip_wide",
        "클로즈" to "grip_close",
        "얼터네이트" to "grip_alternate",
    )
}
