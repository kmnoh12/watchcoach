package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
import java.io.File
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WorkoutVitalsCardioTraceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val session = "a15d4bc9-ce67-4292-a985-761ec476f2da"
    private val start = 1_700_000_000_000L
    private val end = start + 20_000
    private val heartFile get() = File(app.filesDir, "workout-heart-rate/$session.bin")

    @Test fun migratedCardioResultRecoversHeartPointsAndKeepsItsAverage() {
        val row = CardioRecord(session, start, 20_000, CardioSettings(CardioMachine.INCLINE), 80, 3, 128)
        assertTrue(app.getSharedPreferences("cardio-history", 0).edit().putString(session, row.encode()).commit())
        CardioHistory(app).migrate()
        writeTrace("""
            a,0,0,0,9.8
            h,0,20
            h,2500,19
            h,3000,oops
            h,4000,120,extra
            h,nope,150
            h,-1,120
            h,5000,240
            h,10000,241
            h,15000,140
        """.trimIndent())

        val points = listOf(
            WorkoutHeartPoint(start, 20, "WORKING"),
            WorkoutHeartPoint(start + 5_000, 240, "WORKING"),
            WorkoutHeartPoint(start + 15_000, 140, "WORKING"),
        )
        assertEquals(points, summary().points)
        val result = loadResultPresentation(app, session)
        assertEquals(points.map { it.receivedAtMs to it.bpm }, result.heartPoints)
        assertEquals("128", result.avgHeart)
    }

    @Test fun aSecondReadUsesSavedPointsEvenWhenTheTraceIsGone() {
        val trace = writeTrace("h,0,112\nh,5000,128\n")
        val first = WorkoutVitalsStore(app).summary(session, start, start + 1_000)
        assertEquals(listOf(112), first.points.map { it.bpm })
        assertTrue(trace.delete())

        assertEquals(listOf(112, 128), summary().points.map { it.bpm })
    }

    @Test fun aCorruptTraceDoesNotKeepPartialHeartPoints() {
        val trace = writeTrace("h,0,112\nh,5000,128\n")
        trace.writeBytes(trace.readBytes().dropLast(4).toByteArray())

        assertTrue(summary().points.isEmpty())
        assertFalse(heartFile.exists())
        writeTrace("h,0,112\n")
        assertEquals(listOf(112), summary().points.map { it.bpm })
    }

    @Test fun absentTraceAndTraceWithoutHeartPointsStayEmpty() {
        assertTrue(summary().points.isEmpty())
        writeTrace("a,0,0,0,9.8\ns,5000\n")
        assertTrue(summary().points.isEmpty())
        assertFalse(heartFile.exists())
    }

    @Test fun aDeletedCardioRecordDoesNotRecoverHeartPoints() {
        val finished = FinishedWorkoutStore(app)
        val row = CardioRecord(session, start, 20_000, CardioSettings(CardioMachine.INCLINE), 80, 3, 128)
        assertTrue(finished.importCardio(row, false))
        assertTrue(finished.delete(session, withData = false))
        writeTrace("h,5000,128\n")

        assertTrue(summary().points.isEmpty())
        assertFalse(heartFile.exists())
    }

    @Test fun existingHeartFileTakesPriorityOverTheTrace() {
        WorkoutVitalsStore(app).receive("1|$session|1000|135|0|3|RESTING", start + 5_000)
        val existing = heartFile.readBytes()
        writeTrace("h,5000,155\n")

        assertEquals(listOf(WorkoutHeartPoint(start + 5_000, 135, "RESTING")), summary().points)
        assertArrayEquals(existing, heartFile.readBytes())
    }

    @Test fun legacySavedPointsTakePriorityOverTheTrace() {
        val legacy = """{"points":[{"at":${start + 5_000},"bpm":135,"phase":"RESTING"}],"last_source_ns":1000}"""
        assertTrue(app.getSharedPreferences("workout-vitals", 0).edit().putString(session, legacy).commit())
        writeTrace("h,5000,155\n")

        assertEquals(listOf(WorkoutHeartPoint(start + 5_000, 135, "RESTING")), summary().points)
        assertFalse(heartFile.exists())
    }

    private fun summary() = WorkoutVitalsStore(app).summary(session, start, end)

    private fun writeTrace(text: String): File = File(app.filesDir, "cardio-traces/$session.csv.gz").apply {
        parentFile!!.mkdirs()
        outputStream().use { file -> GZIPOutputStream(file).use { it.write(text.toByteArray()) } }
    }
}
