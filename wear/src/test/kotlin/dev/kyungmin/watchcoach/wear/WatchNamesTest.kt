package dev.kyungmin.watchcoach.wear

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchNamesTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test @Config(qualifiers = "de-rDE")
    fun `a built-in exercise reads in the watch language and a custom one keeps its words`() {
        assertEquals("Latziehen", watchExerciseName(app, "lat_pull_down", "랫풀다운"))
        assertEquals("내 로우", watchExerciseName(app, "custom_1", "내 로우"))
    }

    @Test
    fun `korean keeps the name the phone sent`() {
        assertEquals("랫풀다운", watchExerciseName(app, "lat_pull_down", "랫풀다운"))
    }
}
