package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.WearSync
import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class HeartRateLogTest {
    private val second = 1_000_000_000L
    private fun reading(at: Long, bpm: Float? = 120f, accuracy: Int = 3) = HeartReading.android(bpm, accuracy, at * second, at * second + 40_000_000L)
    private fun rows(log: HeartRateLog) = log.text("app=test").trim().lines().drop(2)

    @Test fun androidStatusBecomesSharedTrustAndKeepsItsOwnCode() {
        assertEquals(listOf(HeartTrust.NO_CONTACT, HeartTrust.UNRELIABLE, HeartTrust.OK, HeartTrust.OK),
            listOf(-1, 0, 1, 3).map { reading(1, accuracy = it).trust })
        assertEquals(-1, reading(1, accuracy = -1).status)
    }

    @Test fun trackerLogsEveryEventWithWhatItDecidedAndWhy() {
        val tracker = WearHeartRateTracker(); var bpm = 0
        fun feed(at: Long, value: Float, accuracy: Int = 3, measured: Long = at) {
            bpm = tracker.processSample(bpm, HeartReading.android(value, accuracy, measured * second, at * second), "w", "WORKING").heartRate
        }
        tracker.beginSet(0)
        feed(20, 120f, accuracy = 1); feed(21, 60f); feed(22, 110f, measured = 2); feed(23, 70f, 0); feed(24, 0f, -1)
        assertEquals(listOf(
            "0,,SET_START,,,,,,",
            "20000,20000,ACCEPTED,120,OK,1,120,WORKING,ANDROID",
            "21000,21000,SUSPECT,60,OK,3,120,WORKING,ANDROID",
            "22000,2000,STALE,110,OK,3,120,WORKING,ANDROID",
            "23000,23000,UNTRUSTED,70,UNRELIABLE,0,120,WORKING,ANDROID",
            "24000,24000,NO_VALUE,0,NO_CONTACT,-1,0,WORKING,ANDROID",
        ), rows(tracker.log))
    }

    @Test fun theOldestRowsLeaveButTheSensorSwitchBeforeThemStays() {
        val log = HeartRateLog()
        log.mark(HeartRateLog.Mark.SENSOR_ON, second)
        repeat(HeartRateLog.MAX_ROWS + 5) { log.add(reading(10L + it), HeartRateLog.Verdict.ACCEPTED, 120, "RESTING") }
        assertEquals(HeartRateLog.MAX_ROWS + 1, rows(log).size)
        assertEquals("1000,,SENSOR_ON,,,,,,", rows(log).first())
        assertTrue(log.text("app=test").lines().first().endsWith("dropped=6"))
        log.savedWith("capture-1")
        assertTrue(log.isEmpty); assertEquals("capture-1", log.lastCaptureId)
        log.add(reading(2_000), HeartRateLog.Verdict.ACCEPTED, 120, "RESTING")
        assertEquals(2, rows(log).size)
    }

    @Test fun aNewWorkoutTakesNothingFromThePreviousOne() {
        val tracker = WearHeartRateTracker()
        tracker.processSample(0, reading(5), "w", "RESTING")
        tracker.log.savedWith("capture-1"); tracker.processSample(0, reading(6), "w", "RESTING")
        tracker.resetSession()
        assertTrue(tracker.log.isEmpty); assertEquals("", tracker.log.lastCaptureId)
    }

    @Test fun aFullLogStaysFarBelowTheTransferLimit() {
        val random = Random(7)
        fun size(count: Int): Int {
            val log = HeartRateLog()
            repeat(count) {
                val measured = 86_400L * second + it * second + random.nextInt(900_000_000)
                log.add(HeartReading.android(60f + random.nextInt(120), random.nextInt(4), measured, measured + random.nextInt(400_000_000)),
                    HeartRateLog.Verdict.entries[random.nextInt(6)], 60 + random.nextInt(120), "WORKING")
            }
            return log.encode("app=test").size
        }
        println("heart log bytes: 180 rows=${size(180)} full=${size(HeartRateLog.MAX_ROWS)}")
        assertTrue(size(HeartRateLog.MAX_ROWS) <= WearSync.MAX_HEART_LOG_BYTES / 2)
    }
}
