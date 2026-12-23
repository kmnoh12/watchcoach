package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.ExerciseKind
import dev.kyungmin.watchcoach.core.UnilateralExercises
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExerciseDescriptionTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun `topic particle follows the final consonant and skips a closing parenthesis`() {
        val expected = mapOf("바벨 로우" to "바벨 로우는", "플랭크" to "플랭크는", "랫풀다운" to "랫풀다운은", "해머 컬" to "해머 컬은",
            "케이블 플라이(하이)" to "케이블 플라이(하이)는", "머신 풀다운(핀식)" to "머신 풀다운(핀식)은",
            "체스트 프레스(핀식)" to "체스트 프레스(핀식)는", "My Row" to "My Row은(는)", "" to "은(는)")
        for ((name, text) in expected) assertEquals(text, withTopicParticle(name))
    }

    @Test
    fun `every catalogue exercise but the pull-up has its own complete text`() {
        val catalog = WorkoutData.catalog.filter { it.id != "pull_up" }
        assertEquals(catalog.map { "${it.id}.txt" }.sorted(), app.assets.list("descriptions").orEmpty().filter { it.endsWith(".txt") && '/' !in it }.sorted())
        for (exercise in catalog) {
            val text = exerciseDescription(app, exercise)
            val hold = exercise.kind == ExerciseKind.HOLD
            val headings = listOf("● 팁", "● 설명", "- 준비", if (hold) "- 유지" else "- 움직임", "- 호흡법", "● 주의사항")
            assertEquals(exercise.id, headings, text.lines().filter { it.startsWith("● ") || it.startsWith("- ") })
            for ((heading, count) in mapOf(headings[2] to 2, headings[3] to 3, headings[5] to 3))
                assertEquals("${exercise.id} $heading", (1..count).map { "$it" }, body(text, heading).map { it.substringBefore(". ") })
            for (heading in headings - "● 설명") for (line in body(text, heading))
                assertTrue("${exercise.id} $line", line.length > 12 && line.endsWith("다."))
        }
    }

    @Test
    fun `texts fit the kind of exercise`() {
        for (exercise in WorkoutData.catalog.filter { it.id != "pull_up" }) {
            val text = exerciseDescription(app, exercise)
            val bare = exercise.name.replace(Regex("\\(.*"), "")
            assertTrue(exercise.id, withTopicParticle(bare.substringAfterLast(' ')) in text.lines()[2] && bare.split(' ').all { it in text.lines()[2] })
            val banned = buildList {
                if (exercise.equipment == "맨몸") addAll(listOf("중량", "덤벨", "바벨", "원판", "핀으로", "무게를"))
                if (exercise.kind == ExerciseKind.HOLD) addAll(listOf("반복", "횟수"))
            }
            for (word in banned) assertFalse("${exercise.id}: $word", word in text)
            if (exercise.id in UnilateralExercises.ids) assertTrue(exercise.id, Regex("반대|교대|다른 팔").containsMatchIn(text))
        }
    }

    @Test
    fun `particles agree and no sentence is shared between exercises`() {
        val texts = WorkoutData.catalog.filter { it.id != "pull_up" }.associate { it.id to exerciseDescription(app, it) }
        val nouns = "덤벨|바벨|케이블|원판|손잡이|핸들|로프|레버|발판|패드|벤치|팔꿈치|무릎|허리|엉덩이|어깨|가슴|복부|둔근|햄스트링|손목|상체|몸통|골반|운동|수축|긴장|자극|무게|궤적|균형"
        val noun = Regex("($nouns)(를|을|은|가|이|와|과|로|으로)(?=[ ,])")
        for ((id, text) in texts) for (match in noun.findAll(text)) {
            val (word, particle) = match.destructured
            val final = (word.last() - '가') % 28
            val right = when (particle) {
                "를", "가", "와" -> final == 0
                "로" -> final == 0 || final == 8
                "으로" -> final != 0 && final != 8
                else -> final != 0
            }
            assertTrue("$id: ${match.value}", right)
        }
        val shared = "관절에 통증이 느껴지면 즉시 중단합니다."
        val repeated = texts.values.flatMap { it.lines() }.map { it.replace(Regex("^\\d\\. "), "") }
            .filter { it.endsWith("다.") && it != shared }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        assertEquals(emptySet<String>(), repeated)
    }

    @Test
    fun `pull-ups keep their text and custom exercises get the generic one`() {
        val pullUp = WorkoutData.catalog.single { it.id == "pull_up" }
        assertEquals(genericDescription(app, pullUp), exerciseDescription(app, pullUp))
        assertTrue("풀업은 등, 어깨, 팔 근육을 동시에 강화하는 운동입니다." in exerciseDescription(app, pullUp))
        fun custom(equipment: String, kind: ExerciseKind = ExerciseKind.RESISTANCE) =
            exerciseDescription(app, ExerciseDefinition("custom_1", "내 로우", "등", "등", equipment, kind = kind))
        assertTrue("내 로우는 등 근육을 사용하는 운동입니다." in custom("바벨") && "무게를 올립니다" in custom("바벨"))
        assertFalse("무게" in custom("맨몸"))
        val hold = custom("기타", ExerciseKind.HOLD)
        assertTrue("시간을 늘립니다" in hold)
        for (word in listOf("반복", "들어 올리", "횟수", "무게")) assertFalse(word, word in hold)
    }

    private fun body(text: String, heading: String) = text.substringAfter("$heading\n\n").lines()
        .takeWhile { !it.startsWith("● ") && !it.startsWith("- ") }.filter { it.isNotBlank() }
}
