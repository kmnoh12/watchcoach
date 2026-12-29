package dev.kyungmin.watchcoach.phone

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Looper
import dev.kyungmin.watchcoach.phone.ui.KPalette
import dev.kyungmin.watchcoach.phone.ui.KTheme
import dev.kyungmin.watchcoach.phone.ui.OverlayState
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** A backup is still being written or restored while its screen turns, changes, or is left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR")
class BackupScreenChangeTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var screen: ActivityController<SettingsActivity>
    private lateinit var backup: UserBackup.Contents

    @Before fun open() {
        AppTheme.choose(app, ThemeChoice.LIGHT)
        AppLanguage.choose(app, AppLanguageChoice.DE)
        val file = ByteArrayOutputStream().also { UserBackup(app).export(it) }.toByteArray()
        backup = UserBackup(app).read(ByteArrayInputStream(file))
        AppTheme.choose(app, ThemeChoice.DARK)
        AppLanguage.choose(app, AppLanguageChoice.KO)
        screen = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        ShadowToast.reset()
        while (shadowOf(app).nextStartedActivity != null) Unit
    }

    @After fun close() {
        AppTheme.choose(app, ThemeChoice.DARK)
        // Compose keeps one main-thread dispatcher for every test here: leave nothing queued on it.
        runCatching { screen.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
    }

    private fun configured(change: Configuration.() -> Unit) = Configuration(app.resources.configuration).apply(change)

    private fun restoreWhile(change: () -> Unit) {
        // The data stays locked, so the screen changes before the restore can finish.
        synchronized(WorkoutRuntimeLock.monitor) {
            BackupWork.restore(app, backup)
            shadowOf(Looper.getMainLooper()).idle()
            change()
        }
        waitForToast()
    }

    private fun waitForToast() {
        val until = System.nanoTime() + 5_000_000_000L
        while (ShadowToast.shownToastCount() == 0 && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertApplied() {
        assertEquals(1, ShadowToast.shownToastCount())
        assertSame(KPalette.Light, KTheme.palette)
        assertEquals(AppLanguageChoice.DE, AppLanguage.choice(app))
    }

    private fun opened() = shadowOf(app).nextStartedActivity?.component?.className

    @Test fun turningThePhone() {
        restoreWhile { screen.configurationChange(configured { orientation = Configuration.ORIENTATION_LANDSCAPE }) }
        assertApplied(); assertEquals(MainActivity::class.java.name, opened())
    }

    @Test fun switchingToDarkMode() {
        restoreWhile { screen.configurationChange(configured { uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL }) }
        assertApplied(); assertEquals(MainActivity::class.java.name, opened())
    }

    @Test fun aNewFontSizeRebuildsTheScreen() {
        restoreWhile { screen.configurationChange(configured { fontScale = 1.5f }) }
        assertApplied(); assertEquals(MainActivity::class.java.name, opened())
    }

    @Test fun leavingSettingsWithBack() {
        restoreWhile {
            screen.pause().stop().destroy()
            screen = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        }
        assertApplied(); assertEquals(MainActivity::class.java.name, opened())
    }

    @Test fun leavingTheAppAndComingBack() {
        restoreWhile { screen.pause().stop() }
        assertApplied()
        assertNull("Android ignores a screen opened from the background", opened())
        screen.start().resume()
        assertEquals(MainActivity::class.java.name, opened())
        screen.pause().resume()
        assertNull("only once", opened())
    }

    @Test fun aSavedBackupIsReportedAfterTheScreenIsGone() {
        val file = Uri.parse("content://documents/backup.zip")
        val output = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(file, output)
        synchronized(WorkoutRuntimeLock.monitor) {
            save(file)
            shadowOf(Looper.getMainLooper()).idle()
            screen.configurationChange(configured { fontScale = 1.5f })
        }
        waitForToast()
        assertEquals(1, ShadowToast.shownToastCount())
        UserBackup(app).read(ByteArrayInputStream(output.toByteArray()))
    }

    /** What the system file picker answers to "export". */
    private fun save(file: Uri) {
        val field = SettingsActivity::class.java.getDeclaredField("saveBackup").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(screen.get()) as androidx.activity.result.ActivityResultLauncher<String>).launch("backup.zip")
        val asked = shadowOf(screen.get()).nextStartedActivityForResult
        shadowOf(screen.get()).receiveResult(asked.intent, android.app.Activity.RESULT_OK, android.content.Intent().setData(file))
    }

    private fun <T> field(name: String): T {
        val field = SettingsActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return field.get(screen.get()) as T
    }

    /** What the system file picker answers. */
    private fun <I> pick(launcher: String, input: I, file: Uri) {
        field<androidx.activity.result.ActivityResultLauncher<I>>(launcher).launch(input)
        val asked = shadowOf(screen.get()).nextStartedActivityForResult
        shadowOf(screen.get()).receiveResult(asked.intent, android.app.Activity.RESULT_OK, android.content.Intent().setData(file))
    }

    private fun asking() = field<OverlayState>("overlays").current != null

    private fun settle(until: () -> Boolean = { false }) {
        val end = System.nanoTime() + 2_000_000_000L
        do { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(10) }
        while (!until() && System.nanoTime() < end)
    }

    private fun chooseBackup() {
        val file = Uri.parse("content://documents/chosen.zip")
        val bytes = ByteArrayOutputStream().also { UserBackup(app).export(it) }.toByteArray()
        shadowOf(app.contentResolver).registerInputStream(file, ByteArrayInputStream(bytes))
        pick("openBackup", arrayOf("*/*"), file)
    }

    @Test fun theReplaceQuestionComesBackOnARebuiltScreen() {
        chooseBackup()
        settle(::asking)
        assertTrue(asking())
        val before = screen.get()
        screen.configurationChange(configured { fontScale = 1.5f })
        assertNotSame(before, screen.get())
        screen.visible() // the rebuilt window composes only once it is shown
        settle(::asking)
        assertTrue(asking())
    }

    @Test fun aClosedReplaceQuestionStaysClosed() {
        chooseBackup()
        settle(::asking)
        field<OverlayState>("overlays").dismiss()
        settle()
        screen.configurationChange(configured { fontScale = 1.5f })
        screen.visible()
        settle()
        assertFalse(asking())
    }

    private fun exportAndLeave(launcher: String): Uri {
        val file = Uri.parse("content://documents/$launcher.zip")
        shadowOf(app.contentResolver).registerOutputStream(file, ByteArrayOutputStream())
        pick(launcher, "$launcher.zip", file)
        screen.pause().stop().destroy()
        waitForToast()
        return file
    }

    @Test fun savedErrorRecordsAreReportedAfterTheScreenIsGone() {
        exportAndLeave("saveDiagnostics")
        assertEquals(AppLanguage.wrap(app).getString(R.string.settings_error_saved), ShadowToast.getTextOfLatestToast())
    }

    @Test fun savedSensorRecordsAreReportedAfterTheScreenIsGone() {
        exportAndLeave("saveSensorLogs")
        assertEquals(AppLanguage.wrap(app).countText(R.plurals.settings_sensor_saved, 0), ShadowToast.getTextOfLatestToast())
    }
}
