package dev.kyungmin.watchcoach.phone

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WorkoutVitalsMigrationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val legacy get() = app.getSharedPreferences("workout-vitals", 0)
    // SharedPreferences entry written by p0.2.54-w0.2.40.
    private val released = """{"points":[{"at":10000,"bpm":100,"phase":"WORKING"},{"at":15000,"bpm":120,"phase":"RESTING"}],"last_source_ns":2000,"revision":2}"""

    @Test fun legacyStatisticsAndDeduplicationSurviveRestartMidMigration() {
        assertTrue(legacy.edit().putString("first", released).putString("second", released).commit())
        val store = WorkoutVitalsStore(app)
        val before = store.summary("first", 10_000, 20_000)
        assertEquals(100.0, before.average!!, 0.0)
        // A live write can reach the destination before the batch clears legacy preferences.
        store.receive("1|first|3000|136|0|3|WORKING", 20_000)
        assertTrue(legacy.contains("first"))
        val restarted = WorkoutVitalsStore(app)
        restarted.migrate()
        restarted.migrate()
        assertTrue(legacy.all.isEmpty())
        restarted.receive("1|first|3000|138|0|3|WORKING", 25_000)
        val after = restarted.summary("first", 10_000, 25_000)
        assertEquals(listOf(100, 120, 136), after.points.map { it.bpm })
        assertEquals(110.0, after.average!!, 0.0)
        assertEquals(136, after.maximum)
        assertFalse(after.hasGaps)
        assertEquals(before, restarted.summary("second", 10_000, 20_000))
        restarted.discard(setOf("first"))
        assertTrue(restarted.summary("first", 10_000, 25_000).points.isEmpty())
        assertEquals(before, restarted.summary("second", 10_000, 20_000))
    }

    @Test fun partialAppendKeepsEarlierPointsAndDoesNotRewriteOtherWorkouts() {
        val store = WorkoutVitalsStore(app)
        store.receive("1|first|1000|120|0|3|WORKING", 10_000)
        store.receive("1|other|1000|99|0|3|WORKING", 10_000)
        val file = File(app.filesDir, "workout-heart-rate/first.bin")
        val other = File(app.filesDir, "workout-heart-rate/other.bin")
        val old = file.readBytes()
        val originalOther = other.readBytes()
        file.appendBytes(byteArrayOf(1, 2, 3))
        val restarted = WorkoutVitalsStore(app)
        assertEquals(1, restarted.summary("first", 10_000, 20_000).points.size)
        restarted.receive("1|first|2000|129|0|3|PAUSED", 15_000)
        assertEquals(old.size * 2, file.length().toInt())
        assertArrayEquals(old, file.readBytes().copyOf(old.size))
        assertArrayEquals(originalOther, other.readBytes())
        assertEquals(listOf(120, 129), restarted.summary("first", 10_000, 20_000).points.map { it.bpm })
    }

    @Test fun aCrashWhileImportingNeverCostsTheOriginal() {
        assertTrue(legacy.edit().putString("first", released).commit())
        val file = File(app.filesDir, "workout-heart-rate/first.bin")
        val part = File(file.path + ".part").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        val store = WorkoutVitalsStore(app)
        assertEquals(2, store.summary("first", 10_000, 20_000).points.size)
        store.migrate()
        assertTrue(legacy.all.isEmpty())
        assertFalse(part.exists())
        assertEquals(listOf(100, 120), store.summary("first", 10_000, 20_000).points.map { it.bpm })
        part.writeBytes(byteArrayOf(1))
        store.discard(setOf("first"))
        assertFalse(file.exists() || part.exists())
    }
}
