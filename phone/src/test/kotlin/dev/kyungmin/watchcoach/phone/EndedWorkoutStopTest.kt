package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.WearSync
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A watch still counting a workout the phone ended gets the stop again when it speaks up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EndedWorkoutStopTest {
    private val app = RuntimeEnvironment.getApplication()
    private fun live(session: String) {
        val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()
        while (shadowOf(app).nextStartedService != null) Unit
        PhoneWearListenerService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java).apply { isAccessible = true }
            .invoke(listener, WearSync.PATH_LIVE, WearSync.liveState(session, "leg_press", "leg_press", 0, 3, 12, 30.0, 100, "WORKING", true))
    }
    private fun retries() = generateSequence { shadowOf(app).nextStartedService }
        .count { it.component?.className == PhoneWorkoutService::class.java.name && it.extras?.keySet()?.size == 1 }

    @Test fun theStopIsSentAgainToTheWatchStillInThatWorkout() {
        PhoneCommandOutbox(app).enqueue(WearSync.command("STOP", "ended", "", 0, 0))
        live("ended")
        assertEquals(1, retries())
    }

    @Test fun aWatchAlreadyInANewerWorkoutIsLeftAlone() {
        PhoneCommandOutbox(app).enqueue(WearSync.command("STOP", "ended", "", 0, 0))
        live("newer")
        assertEquals(0, retries())
    }
}
