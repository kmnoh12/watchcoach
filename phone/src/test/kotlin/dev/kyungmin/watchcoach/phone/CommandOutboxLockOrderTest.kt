package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.WearSync
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** Ending a workout while a watch message is being answered must not leave both threads waiting for each other. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommandOutboxLockOrderTest {
    @Test fun endingAWorkoutWhileARestCommandIsQueuedDoesNotFreeze() {
        val app = RuntimeEnvironment.getApplication()
        val holdsWorkout = CountDownLatch(1)
        lateinit var listener: Thread
        val ending = thread(start = false, isDaemon = true) {
            synchronized(WorkoutRuntimeLock.monitor) { // as WorkoutTermination does
                holdsWorkout.countDown()
                while (listener.state != Thread.State.BLOCKED && listener.state != Thread.State.TERMINATED) Thread.sleep(5)
                PhoneCommandOutbox(app).enqueue(WearSync.command("STOP", "s", "", 0, 0))
            }
        }
        listener = thread(start = false, isDaemon = true) {
            holdsWorkout.await()
            PhoneCommandOutbox(app).enqueue(WearSync.richCommand("REST", "s", "", "", 0, 0, null, 60, 1))
        }
        ending.start(); listener.start()
        ending.join(5_000); listener.join(5_000)
        assertFalse("ending the workout is stuck", ending.isAlive)
        assertFalse("the watch message is stuck", listener.isAlive)
    }
}
