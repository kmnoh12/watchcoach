package dev.kyungmin.watchcoach.phone

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Every listed exercise has our own rendered preview, with no orphaned previews or legacy imported pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExercisePicturesTest {
    @Test fun everyExerciseHasItsOwnPreview() {
        val app: Context = RuntimeEnvironment.getApplication()
        assertEquals(emptyList<String>(), WorkoutData.catalog.map { it.id }.filterNot { ExercisePreviews.has(app, it) })
    }

    @Test fun noOrphanedPreviewsOrLegacyImportedDrawables() {
        val app: Context = RuntimeEnvironment.getApplication()
        val catalogIds = WorkoutData.catalog.map { it.id }.toSet()
        val previewIds = app.assets.list("previews").orEmpty()
            .filter { it.endsWith(".webp") }
            .map { it.removeSuffix(".webp") }
            .toSet()
        assertEquals("Orphaned preview assets outside WorkoutData.catalog", emptySet<String>(), previewIds - catalogIds)

        val phoneDir = findPhoneModuleDir()
        val legacyDrawables = phoneDir.resolve("src/main/res").listFiles()
            .orEmpty()
            .filter { it.isDirectory && it.name.startsWith("drawable") }
            .flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.isFile && it.name.startsWith("exercise_") }
            .map { it.relativeTo(phoneDir).invariantSeparatorsPath }
            .sorted()
        assertEquals("Legacy imported exercise drawables must not reappear", emptyList<String>(), legacyDrawables)
    }

    private fun findPhoneModuleDir(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            if (File(dir, "src/main/AndroidManifest.xml").isFile && dir.name == "phone") return dir
            val child = File(dir, "phone")
            if (File(child, "src/main/AndroidManifest.xml").isFile) return child
            dir = dir.parentFile
        }
        error("Could not locate phone module directory from ${System.getProperty("user.dir")}")
    }
}
