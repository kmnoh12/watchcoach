package dev.kyungmin.watchcoach.wear

import android.hardware.SensorManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WearHeartRateTrackerTest {
    private val tracker = WearHeartRateTracker()
    private var bpm = 0

    private fun sample(
        seconds: Long,
        reading: Float,
        accuracy: Int = SensorManager.SENSOR_STATUS_ACCURACY_HIGH,
        measuredAtSeconds: Long = seconds,
    ): WearHeartRateTracker.Outcome =
        tracker.processSample(bpm, HeartReading.android(reading, accuracy, measuredAtSeconds * 1_000_000_000L,
            seconds * 1_000_000_000L), "workout", "WORKING")
            .also { bpm = it.heartRate }

    @Test fun rejectedReadingsDoNotExtendTheLastValidReading() {
        assertEquals(120, sample(1, 120f).heartRate)
        assertEquals(120, sample(10, 60f).heartRate)
        assertEquals(120, sample(15, 60f).heartRate)

        val expired = sample(16, 60f)

        assertEquals(0, expired.heartRate)
        assertNull(tracker.lastHeartRateNs)
        assertNull(expired.phonePayload)
        assertEquals(118, sample(17, 118f).heartRate)
    }

    @Test fun rejectedReadingCannotBringBackHeartRateAfterLosingContact() {
        assertEquals(120, sample(1, 120f).heartRate)
        assertEquals(0, sample(3, 68f, SensorManager.SENSOR_STATUS_NO_CONTACT).heartRate)

        assertEquals(0, sample(4, 60f).heartRate)
        assertEquals(118, sample(5, 118f).heartRate)
    }

    @Test fun losingContactInterruptsTheSuspectRunBeforeRestartingTheSensor() {
        sample(1, 120f)
        sample(2, 60f)
        sample(5, 0f, SensorManager.SENSOR_STATUS_NO_CONTACT)

        val contactRestored = sample(10, 60f)
        assertEquals(0, contactRestored.heartRate)
        assertNull(contactRestored.restartRaw)
        assertNull(sample(17, 60f).restartRaw)
        assertEquals(60, sample(18, 60f).restartRaw)
    }

    @Test fun anOldNoContactEventCannotClearARecentReading() {
        assertEquals(120, sample(20, 120f).heartRate)
        val delayed = sample(21, 0f, SensorManager.SENSOR_STATUS_NO_CONTACT, measuredAtSeconds = 5)

        assertEquals(120, delayed.heartRate)
        assertNull(delayed.phonePayload)
    }
}
