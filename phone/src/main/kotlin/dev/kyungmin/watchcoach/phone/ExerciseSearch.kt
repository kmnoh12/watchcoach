package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.res.Configuration
import java.text.Normalizer
import java.util.Locale

/**
 * Finds a built-in exercise by its name in the chosen language, its English name, or the other word a gym uses,
 * ignoring accents, character width and hiragana against katakana. The stored Korean name is matched by the caller.
 */
object ExerciseSearch {
    /** Words that gyms swap: a name containing the first is also found under the second. */
    private val swaps = listOf(
        "サイドレイズ" to "ラテラルレイズ", "ラテラルレイズ" to "サイドレイズ",
        "Latziehen" to "Latzug", "Voador" to "Peck Deck", "Pec Deck" to "Peck Deck",
        "Smith" to "Multipower", "tumbado" to "acostado", "gemelos" to "pantorrillas",
        "绳索" to "龙门架", "绳索" to "拉索", "反向飞鸟" to "反向蝴蝶机", "俯卧撑" to "掌上压", "腿举" to "倒蹬",
        "纜繩" to "滑輪", "纜繩" to "繩索", "伏地挺身" to "掌上壓", "硬舉" to "硬拉", "腿推" to "腿舉",
        "史密斯" to "史密夫", "健腹轮" to "滚轮", "健腹輪" to "滾輪",
    )
    private val combining = Regex("[\\p{Mn}&&[^\u3099\u309A]]")

    @Volatile private var tag: String? = null
    @Volatile private var names: Map<String, List<String>> = emptyMap()

    fun fold(text: String): String {
        val plain = Normalizer.normalize(combining.replace(Normalizer.normalize(text, Normalizer.Form.NFKD), ""), Normalizer.Form.NFC)
        return buildString(plain.length) { for (c in plain.lowercase(Locale.ROOT)) append(if (c in 'ァ'..'ヶ') c - 0x60 else c) }
    }

    /** Reads the names once per language. */
    fun load(context: Context) {
        val current = AppLanguage.effectiveTag(context)
        if (current == tag) return
        val english = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }).resources
        names = WorkoutData.catalog.filter { it.id in WorkoutData.builtInExerciseIds }.associate { exercise ->
            val res = english.getIdentifier("ex_name_${exercise.id}", "string", context.packageName)
            val own = listOfNotNull(DisplayLabels.exerciseName(context, exercise), if (res != 0) english.getString(res) else null)
            exercise.id to (own + own.flatMap { name ->
                swaps.filter { name.contains(it.first, ignoreCase = true) }.map { name.replace(it.first, it.second, ignoreCase = true) }
            }).distinct().map(::fold)
        }
        tag = current
    }

    fun matches(id: String, query: String): Boolean {
        val folded = fold(query)
        return folded.isNotEmpty() && names[id].orEmpty().any { folded in it }
    }
}
