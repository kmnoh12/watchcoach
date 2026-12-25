package dev.kyungmin.watchcoach.phone

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.compose.ui.graphics.toArgb
import dev.kyungmin.watchcoach.phone.ui.KColors

/**
 * Manages the reusable 3D WebView instances ([workoutViewer], [detailViewer], [statsFigureView])
 * for [MainActivity] along with their trim-memory and destroy lifecycles.
 */
internal class ExerciseViewerPool(
    private val context: Context,
) {
    /** The workout screen's one 3D viewer; it morphs into the next exercise instead of being rebuilt per page. */
    private var workoutViewer: Exercise3DView? = null

    /**
     * The exercise record and info screens' one 3D viewer. Hopping record -> info -> record (or reopening the same
     * exercise) reuses the running page; another exercise reloads it in place. Off screen it is paused and, after
     * [DETAIL_VIEWER_IDLE_MS], torn down, so a warm WebView never lingers.
     */
    private var detailViewer: Exercise3DView? = null

    private var statsFigureView: Exercise3DView? = null

    /** One body-figure WebView for the whole activity: tab switches only move it, so fast switching builds nothing. */
    fun statsFigure(): Exercise3DView =
        statsFigureView ?: Exercise3DView(context, "", "human_stats.html", keepAlive = true).also { statsFigureView = it }

    /** ActiveWorkoutScreen creates its shared viewer once and forwards exercise changes in place. */
    fun workoutViewer(exercise: ExerciseDefinition, loadKg: Double?): View =
        exerciseAnimationView(exercise, 190, keepAlive = true, loadKg = loadKg).also { view ->
            if (view is Exercise3DView) workoutViewer = view
        }

    fun exerciseAnimationView(
        exercise: ExerciseDefinition,
        heightDp: Int,
        compact: Boolean = false,
        loadKg: Double? = null,
        keepAlive: Boolean = false,
    ): View {
        // Lists only ever get the light preview; a live 3D view per row is what made scrolling break.
        if (compact && ExercisePreviews.has(context, exercise.id)) return ExercisePreviewView(context, exercise.id)
        if (!compact && Exercise3DView.has(context, exercise.id)) {
            val radiusDp = if (compact) 12 else 10 // same as the sticky viewer clip (KShape.Panel, 10dp)
            val view = if (keepAlive) Exercise3DView(context, exercise.id, keepAlive = true, initialLoadKg = loadKg)
            else detailViewer(exercise.id)
            return view.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp))
                background = rounded(KColors.Viewer.toArgb(), radiusDp)
                outlineProvider = ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                contentDescription = context.getString(R.string.cd_exercise_3d, DisplayLabels.exerciseName(context, exercise))
                if (keepAlive) onAbandoned = { if (workoutViewer === it) workoutViewer = null }
            }
        }
        return anatomyPlaceholder(heightDp)
    }

    fun onTrimMemory(level: Int) {
        // Hidden or short of memory: a parked detail viewer and the inflated viewer assets are only a speed-up.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            detailViewer?.takeIf { !it.isAttachedToWindow }?.let {
                it.destroyNow()
                if (it.isDestroyed) detailViewer = null
            }
            Exercise3DView.trimAssetCache()
        }
    }

    fun destroy() {
        statsFigureView?.destroyNow()
        statsFigureView = null
        workoutViewer?.destroyNow()
        workoutViewer = null
        detailViewer?.destroyNow()
        detailViewer = null
    }

    /** The kept detail viewer showing [exerciseId], taken from the screen that last held it. */
    private fun detailViewer(exerciseId: String): Exercise3DView {
        val kept = detailViewer?.takeIf { !it.isDestroyed && !it.isAttachedToWindow }
        // Still on screen (two detail screens at once) or gone: this screen gets its own viewer, as before.
        if (kept == null && detailViewer?.isAttachedToWindow == true) return Exercise3DView(context, exerciseId)
        val view = kept ?: Exercise3DView(
            context,
            exerciseId,
            keepAlive = true,
            releaseWhenDetachedMs = DETAIL_VIEWER_IDLE_MS,
        ).also { created ->
            detailViewer = created
            created.onAbandoned = { if (detailViewer === it) detailViewer = null }
        }
        if (view.exerciseId != exerciseId) view.reload(exerciseId)
        (view.parent as? ViewGroup)?.removeView(view)
        return view
    }

    private fun anatomyPlaceholder(heightDp: Int): View = FrameLayout(context).apply {
        minimumHeight = dp(heightDp)
        background = rounded(KColors.Viewer.toArgb(), 20)
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    companion object {
        /** How long the parked detail viewer waits off screen before it is torn down. */
        private const val DETAIL_VIEWER_IDLE_MS = 30_000L
    }
}
