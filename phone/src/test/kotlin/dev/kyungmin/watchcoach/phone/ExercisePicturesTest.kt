package dev.kyungmin.watchcoach.phone

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Every listed exercise has our own rendered preview, so no screen needs a picture from anywhere else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExercisePicturesTest {
    @Test fun everyExerciseHasItsOwnPreview() {
        val app: Context = RuntimeEnvironment.getApplication()
        assertEquals(emptyList<String>(), WorkoutData.catalog.map { it.id }.filterNot { ExercisePreviews.has(app, it) })
    }
}
