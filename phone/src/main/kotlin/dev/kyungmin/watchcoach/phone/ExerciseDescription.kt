package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.ExerciseKind

/**
 * [name] with the topic particle its last syllable takes: 은 after a final consonant, 는 without one. A closing
 * "(핀식)" is not read for the particle. A name that does not end in Hangul shows both forms, since its reading is unknown.
 */
internal fun withTopicParticle(name: String): String {
    val last = name.replace(Regex("(\\s*\\([^()]*\\))+\\s*$"), "").trimEnd().lastOrNull()
    return name + when {
        last == null || last !in '가'..'힣' -> "은(는)"
        (last - '가') % 28 != 0 -> "은"
        else -> "는"
    }
}

/** The how-to text shown on the info screen: assets/descriptions/<exerciseId>.txt, or [genericDescription] when an exercise has none. */
internal fun exerciseDescription(context: Context, exercise: ExerciseDefinition): String =
    runCatching { context.assets.open("descriptions/${exercise.id}.txt").bufferedReader().use { it.readText().trimEnd() } }
        .getOrElse { genericDescription(exercise) }

/** Pull-ups, then the fallback for custom exercises. Timed holds and bodyweight work get their own wording: no repetitions, no weights. */
internal fun genericDescription(exercise: ExerciseDefinition): String = when {
    exercise.id == "pull_up" ->
        "● 팁\n\n풀업은 등, 어깨, 팔 근육을 동시에 강화하는 운동입니다. 그립의 넓이와 손바닥 방향에 따라 자극되는 근육의 비중이 달라집니다. 처음부터 반복 수를 늘리기보다 매 반복의 시작과 끝 자세를 일정하게 유지합니다.\n\n● 설명\n\n- 준비\n\n1. 바를 어깨너비보다 약간 넓게 오버핸드 그립으로 잡습니다.\n2. 팔을 완전히 뻗은 상태에서 어깨를 귀에서 멀어지게 내리고, 복부와 둔근에 가볍게 힘을 줍니다.\n3. 다리를 앞뒤로 흔들지 말고 발목을 겹쳐 몸통을 하나의 단단한 덩어리처럼 유지합니다.\n\n- 움직임\n\n1. 가슴을 바 쪽으로 끌어올리면서 팔꿈치를 아래·뒤 방향으로 당깁니다.\n2. 턱만 내미는 대신 가슴이 올라가도록 움직이고, 어깨가 으쓱하지 않게 유지합니다.\n3. 위에서 잠깐 멈춘 뒤 팔꿈치를 천천히 펴며 시작 자세로 돌아갑니다. 내려가는 구간까지 통제해야 1회가 완성됩니다.\n\n- 호흡법\n\n몸을 끌어올릴 때 숨을 내쉬고, 내려오면서 숨을 들이마십니다. 반복 중 숨을 오래 참지 말고 일정한 호흡을 유지합니다.\n\n● 주의사항\n\n1. 어깨·팔꿈치·손목에 통증이 느껴지면 즉시 중단합니다.\n2. 반동으로 몸을 차거나 허리를 과하게 젖히지 않습니다.\n3. 가동범위가 무너지면 반복 수를 줄이거나 어시스티드 머신·밴드로 난도를 낮춥니다."
    exercise.kind == ExerciseKind.HOLD ->
        "● 팁\n\n${withTopicParticle(exercise.name)} ${exercise.muscles} 근육을 사용하는 버티기 운동입니다. 시간을 늘리는 것보다 몸통을 고정하고 처음 자세를 끝까지 유지하는 것이 우선입니다. 목표 근육에 힘이 들어오는지 느끼면서 호흡을 일정하게 맞춥니다.\n\n● 설명\n\n- 준비\n\n1. 손과 발 위치를 편하게 잡고 몸통을 안정시킵니다.\n2. 어깨를 으쓱하지 말고 관절이 편안한 위치를 찾습니다.\n3. 짧은 시간으로 1세트를 진행해 통증과 자세를 확인합니다.\n\n- 버티기\n\n1. 목표 근육에 힘을 주고 자세를 잡은 뒤 움직이지 않고 버팁니다.\n2. 몸통이 흔들리거나 자세가 무너지면 시간을 줄이고 자세를 다시 맞춥니다.\n3. 끝까지 같은 자세를 유지할 수 있을 때만 다음 세트의 시간을 늘립니다.\n\n- 호흡법\n\n숨을 참지 말고 짧고 고르게 쉬면서 복부 긴장을 유지합니다.\n\n● 주의사항\n\n1. 날카로운 통증, 저림 또는 관절 불편감이 느껴지면 즉시 중단합니다.\n2. 허리를 꺾거나 몸을 비틀어 시간을 억지로 채우지 않습니다.\n3. 자세가 무너지기 시작하면 세트를 끝내고 다음 세트는 시간을 조절합니다."
    exercise.equipment == "맨몸" ->
        "● 팁\n\n${withTopicParticle(exercise.name)} ${exercise.muscles} 근육을 사용하는 운동입니다. 횟수를 늘리는 것보다 몸통을 고정하고 매 반복의 시작·끝 자세를 일정하게 유지하는 것이 우선입니다. 목표 근육에 힘이 들어오는지 느끼면서 호흡과 속도를 일정하게 맞춥니다.\n\n● 설명\n\n- 준비\n\n1. 손과 발 위치를 편하게 잡고 발·골반·몸통을 안정시킵니다.\n2. 어깨를 으쓱하지 말고 관절이 자연스럽게 움직이는 위치를 찾습니다.\n3. 적은 횟수로 1세트를 진행해 통증과 가동범위를 확인합니다.\n\n- 움직임\n\n1. 목표 근육으로 힘을 보내며 1~2초에 걸쳐 움직입니다.\n2. 수축 지점에서 반동 없이 잠깐 멈추고, 힘을 풀지 않으며 천천히 돌아옵니다.\n3. 몸통이 흔들리거나 관절이 먼저 움직이면 반복 수를 낮추고 궤적을 다시 맞춥니다.\n4. 마지막 반복까지 같은 자세를 유지할 수 있을 때만 다음 세트의 횟수를 늘립니다.\n\n- 호흡법\n\n힘을 쓰는 구간에 숨을 내쉬고, 시작 위치로 돌아오며 들이마십니다. 힘들 때도 숨을 오래 참지 말고 복부 긴장과 호흡을 함께 유지합니다.\n\n● 주의사항\n\n1. 날카로운 통증, 저림 또는 관절 불편감이 느껴지면 즉시 중단합니다.\n2. 빠른 반동이나 허리 꺾기로 반복 수를 억지로 채우지 않습니다.\n3. 자세가 무너지기 시작하면 세트를 끝내고 다음 세트는 횟수나 범위를 조절합니다."
    else ->
        "● 팁\n\n${withTopicParticle(exercise.name)} ${exercise.muscles} 근육을 사용하는 운동입니다. 무게를 올리는 것보다 몸통을 고정하고 매 반복의 시작·끝 자세를 일정하게 유지하는 것이 우선입니다. 목표 근육에 힘이 들어오는지 느끼면서 호흡과 속도를 일정하게 맞춥니다.\n\n● 설명\n\n- 준비\n\n1. 기구와 그립을 편하게 잡고 발·골반·몸통을 안정시킵니다.\n2. 어깨를 으쓱하지 말고 관절이 자연스럽게 움직이는 위치를 찾습니다.\n3. 가벼운 무게로 1세트를 진행해 통증과 가동범위를 확인합니다.\n\n- 움직임\n\n1. 목표 근육으로 힘을 보내며 1~2초에 걸쳐 들어 올리거나 당깁니다.\n2. 수축 지점에서 반동 없이 잠깐 멈추고, 무게를 놓치지 않으며 천천히 돌아옵니다.\n3. 몸통이 흔들리거나 관절이 먼저 움직이면 무게와 반복 수를 낮추고 궤적을 다시 맞춥니다.\n4. 마지막 반복까지 같은 자세를 유지할 수 있을 때만 다음 세트의 무게를 올립니다.\n\n- 호흡법\n\n힘을 쓰는 구간에 숨을 내쉬고, 시작 위치로 돌아오며 들이마십니다. 무거울 때도 숨을 오래 참지 말고 복부 긴장과 호흡을 함께 유지합니다.\n\n● 주의사항\n\n1. 날카로운 통증, 저림 또는 관절 불편감이 느껴지면 즉시 중단합니다.\n2. 빠른 반동, 과한 무게, 허리 꺾기로 반복 수를 억지로 채우지 않습니다.\n3. 자세가 무너지기 시작하면 세트를 끝내고 다음 세트는 무게나 범위를 조절합니다."
}
