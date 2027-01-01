package dev.kyungmin.watchcoach.phone.ui

import android.app.NotificationManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The notification switch shows the phone's own state, sends a tap to the phone's page and re-reads it on return. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h780dp-xhdpi")
class NotificationSwitchTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun phoneAllows(on: Boolean) =
        shadowOf(compose.activity.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(on)

    private fun tapOpensPhonePage() {
        compose.onNodeWithContentDescription("알림").performClick()
        val opened = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, opened.action)
        assertEquals(compose.activity.packageName, opened.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test fun followsThePhoneAndOpensItsPage() {
        phoneAllows(true)
        compose.setContent { SettingsScreen(SettingsActions({})) }
        compose.onNodeWithContentDescription("알림").assertIsOn()
        compose.onRoot().captureRoboImage("build/outputs/notification-switch-on.png")
        tapOpensPhonePage()
        // Leaving for the phone's page alone changes nothing.
        compose.onNodeWithContentDescription("알림").assertIsOn()

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        phoneAllows(false)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithContentDescription("알림").assertIsOff()
        compose.onRoot().captureRoboImage("build/outputs/notification-switch-off.png")
        tapOpensPhonePage()
    }
}
