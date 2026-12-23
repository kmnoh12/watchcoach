package dev.kyungmin.watchcoach.phone

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import dev.kyungmin.watchcoach.phone.ui.KColors
import dev.kyungmin.watchcoach.phone.ui.KPalette
import dev.kyungmin.watchcoach.phone.ui.KTheme

/** 설정 > 화면 테마. A new install starts with the phone's own setting; whoever used the app before it had themes stays dark. */
enum class ThemeChoice(val label: String) { SYSTEM("시스템"), LIGHT("라이트"), DARK("다크") }

/**
 * Applies the chosen theme to every open screen in place: Compose repaints from [KTheme], windows and WebViews are
 * told here. Nothing is recreated, so a running workout, its count and its rest timer are not touched.
 */
internal object AppTheme {
    private const val KEY = "theme"
    private val activities = mutableSetOf<Activity>()
    private val listeners = mutableSetOf<() -> Unit>()
    private var systemDark = true
    private var resumed: Activity? = null
    private const val FADE_MS = 260L

    fun choice(context: Context): ThemeChoice =
        context.getSharedPreferences("ui-settings", Context.MODE_PRIVATE).getString(KEY, null)
            ?.let { saved -> ThemeChoice.entries.firstOrNull { it.name == saved } } ?: ThemeChoice.DARK

    fun choose(context: Context, choice: ThemeChoice): Boolean {
        val saved = context.getSharedPreferences("ui-settings", Context.MODE_PRIVATE).edit().putString(KEY, choice.name).commit()
        if (saved) refresh(context)
        return saved
    }

    fun install(app: Application) {
        systemDark = isDark(app.resources.configuration)
        val settings = app.getSharedPreferences("ui-settings", Context.MODE_PRIVATE)
        if (!settings.contains(KEY)) {
            val info = app.packageManager.getPackageInfo(app.packageName, 0)
            settings.edit().putString(KEY, firstChoice(info.firstInstallTime, info.lastUpdateTime).name).apply()
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                // The video review tools are fixed dark View screens with system dialogs.
                if (activity is ProbeActivity || activity is CalibrationReviewActivity || activity is PatternCandidatesActivity ||
                    activity is StartDirectionReviewActivity) return
                activities += activity
                paint(activity)
            }
            override fun onActivityDestroyed(activity: Activity) { activities -= activity }
            // The phone may have switched while the app was away.
            override fun onActivityStarted(activity: Activity) = onSystemChanged(activity, activity.resources.configuration)
            override fun onActivityResumed(activity: Activity) { resumed = activity }
            override fun onActivityPaused(activity: Activity) { if (resumed === activity) resumed = null }
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
        refresh(app)
    }

    /** Decided once, on the first start: an app that was never updated is a new install. */
    internal fun firstChoice(installedAtMs: Long, updatedAtMs: Long) =
        if (installedAtMs > 0 && installedAtMs == updatedAtMs) ThemeChoice.SYSTEM else ThemeChoice.DARK

    /** The phone's own dark mode was switched. */
    fun onSystemChanged(context: Context, configuration: Configuration) {
        systemDark = isDark(configuration)
        refresh(context)
    }

    /** Calls [listener] after every change until [removeListener]. */
    fun addListener(listener: () -> Unit) { listeners += listener }
    fun removeListener(listener: () -> Unit) { listeners -= listener }

    private fun refresh(context: Context) {
        val dark = when (choice(context)) {
            ThemeChoice.SYSTEM -> systemDark
            ThemeChoice.LIGHT -> false
            ThemeChoice.DARK -> true
        }
        val next = if (dark) KPalette.Dark else KPalette.Light
        val changed = KTheme.palette !== next
        if (changed) resumed?.takeIf { it in activities }?.let(::fadeFromNow)
        if (!dark) KTheme.viewerFollows = Exercise3DView.followsTheme(context)
        KTheme.palette = next
        activities.forEach { if (changed) paint(it) else paintSplash(it) }
        if (changed) listeners.toList().forEach { it() }
    }

    /** Keeps a picture of the old colours on top and fades it out, so the switch is a soft change and not a flash. */
    private fun fadeFromNow(activity: Activity) {
        val root = activity.window.decorView as? ViewGroup ?: return
        if (!ValueAnimator.areAnimatorsEnabled() || !root.isLaidOut || root.width == 0 || root.height == 0) return
        // Only a nicety: if this screen cannot be drawn into a picture, the theme simply switches at once.
        val before = runCatching {
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }.getOrNull() ?: return
        val cover = BitmapDrawable(activity.resources, before).apply { setBounds(0, 0, root.width, root.height) }
        root.overlay.add(cover)
        ValueAnimator.ofInt(255, 0).apply {
            duration = FADE_MS
            addUpdateListener { cover.alpha = it.animatedValue as Int }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { root.overlay.remove(cover) }
            })
            start()
        }
    }

    private fun paint(activity: Activity) {
        val window = activity.window
        val background = KColors.Bg.toArgb()
        window.setBackgroundDrawable(ColorDrawable(background))
        @Suppress("DEPRECATION")
        window.statusBarColor = background
        @Suppress("DEPRECATION")
        window.navigationBarColor = background
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !KTheme.palette.isDark
            isAppearanceLightNavigationBars = !KTheme.palette.isDark
        }
        paintSplash(activity)
    }

    /** Android remembers this for the next cold start, so the first frame already matches. */
    private fun paintSplash(activity: Activity) {
        if (Build.VERSION.SDK_INT < 31) return
        activity.splashScreen.setSplashScreenTheme(when (choice(activity)) {
            ThemeChoice.SYSTEM -> R.style.SplashSystem
            ThemeChoice.LIGHT -> R.style.SplashLight
            ThemeChoice.DARK -> R.style.AppTheme
        })
    }

    private fun isDark(configuration: Configuration) =
        configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
}
