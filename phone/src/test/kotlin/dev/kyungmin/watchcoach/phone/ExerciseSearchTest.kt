package dev.kyungmin.watchcoach.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExerciseSearchTest {
    private fun found(id: String, query: String): Boolean {
        ExerciseSearch.load(RuntimeEnvironment.getApplication())
        return WorkoutData.catalog.single { it.id == id }.matchesSearch(query)
    }

    @Test @Config(qualifiers = "ja-rJP")
    fun `japanese finds either kana, either width, the other word, English and Korean`() {
        for (query in listOf("サイドレイズ", "さいどれいず", "ｻｲﾄﾞﾚｲｽﾞ", "ラテラルレイズ", "lateral raise", "레터럴"))
            assertTrue(query, found("dumbbell_lateral_raise", query))
        assertFalse(found("dumbbell_lateral_raise", "サイトレイス"))
    }

    @Test @Config(qualifiers = "de-rDE")
    fun `german finds Latzug`() {
        for (query in listOf("Latzug", "latziehen", "Lat Pulldown")) assertTrue(query, found("lat_pull_down", query))
    }

    @Test @Config(qualifiers = "pt-rBR")
    fun `portuguese finds peck deck and ignores accents`() {
        assertTrue(found("machine_fly", "peck deck"))
        assertTrue(found("cable_fly_mid", "media"))
    }
}
