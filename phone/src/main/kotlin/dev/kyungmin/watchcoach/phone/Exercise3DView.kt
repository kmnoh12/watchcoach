package dev.kyungmin.watchcoach.phone

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Rect
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONObject
import kotlin.math.abs

/**
 * Plays the machine-viewer 3D rep for one exercise from the bundled assets/viewer3d page (three.js,
 * no network); [page] shows another bundled page instead, such as the statistics body figure. One finger drag turns the camera; a mostly vertical drag is left to the page scroll.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class Exercise3DView(
    context: Context,
    private val initialExerciseId: String,
    private val page: String? = null,
    background: Int = Color.rgb(52, 50, 46),
    /** A kept view is reused by its owner across screens: leaving the window only pauses it, [destroyNow] ends it. */
    private val keepAlive: Boolean = false,
    initialLoadKg: Double? = null,
) : FrameLayout(context) {
    private val web = WebView(context)
    private var fatigueJson: String? = null
    private var currentExerciseId = initialExerciseId
    // The id the page's URL carries and starts from; after a refusal a morph back to it needs a real call.
    private var pageExerciseId = initialExerciseId
    private var loadKg = validLoad(initialLoadKg)
    private var pageReady = false
    private var destroyed = false
    private var paused = false

    val exerciseId: String get() = currentExerciseId

    /** Keep the latest value even when Compose updates before the page finishes loading. */
    fun setFatigue(fatigue: Map<String, Double>) {
        val json = JSONObject(fatigue).toString()
        if (fatigueJson == json) return
        fatigueJson = json
        paintFatigue()
    }

    private fun paintFatigue() {
        if (pageReady && !destroyed) fatigueJson?.let { web.evaluateJavascript("window.setFatigue && window.setFatigue($it)", null) }
    }

    fun setLoad(kg: Double?, animate: Boolean = true) {
        val load = validLoad(kg)
        if (loadKg == load) return
        loadKg = load
        paintLoad(animate = animate && viewerVisible())
    }

    /**
     * Morphs the shared workout viewer to [exerciseId] at the end of the current rep.
     * Rapid calls keep only the latest target; calls before the page finishes loading wait until ready.
     */
    fun transitionTo(exerciseId: String) {
        if (page != null || destroyed) return
        // The page's own exercise is reached by not morphing, unless a refused morph left it elsewhere.
        if (exerciseId == currentExerciseId && exerciseId != pageExerciseId) return
        currentExerciseId = exerciseId
        paintTransition()
    }

    /** Told when the page refuses to morph into an id, so the owner can replace this viewer instead. */
    var onMorphRejected: ((exerciseId: String) -> Unit)? = null

    /**
     * Updates the shared workout viewer's exercise and load together without a spurious plate tick on switch,
     * and tells the owner when the page cannot morph into [exerciseId] so it can be replaced after the morph.
     */
    fun showExercise(exerciseId: String, kg: Double?, onCannotTransition: () -> Unit = {}) {
        if (page != null || destroyed) return
        if (exerciseId != currentExerciseId) {
            if (!Exercise3DView.has(context, exerciseId)) { onCannotTransition(); return }
            setLoad(kg, animate = false)
            transitionTo(exerciseId)
        } else {
            setLoad(kg)
        }
    }

    fun setPaused(paused: Boolean) {
        if (destroyed || this.paused == paused) return
        this.paused = paused
        if (paused) {
            web.onPause()
        } else {
            web.onResume()
            // A move made while the screen was paused still has to show when the app comes back.
            if (currentExerciseId != pageExerciseId) paintTransition()
            paintLoad(animate = false)
        }
    }

    private val visibleRect = Rect()
    private fun viewerVisible() = !destroyed && web.isShown && web.windowVisibility == VISIBLE &&
        web.hasWindowFocus() && web.getGlobalVisibleRect(visibleRect)

    private fun paintLoad(animate: Boolean = viewerVisible()) {
        if (pageReady && !destroyed && page == null) {
            web.evaluateJavascript("window.setLoad && window.setLoad($loadKg, $animate)", null)
        }
    }

    private fun paintTransition() {
        if (pageReady && !destroyed && page == null) {
            web.evaluateJavascript(transitionScript(currentExerciseId)) { settled ->
                // The page could not morph (no human clip): the owner then swaps in a fresh viewer.
                // Back to the page's own exercise the page keeps drawing it, so there is nothing to fix.
                if (settled == "false" && currentExerciseId != pageExerciseId) {
                    web.post { onMorphRejected?.invoke(currentExerciseId) }
                }
            }
        }
    }

    private var downX = 0f
    private var downY = 0f

    init {
        web.setBackgroundColor(background)
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
        }
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        if (page == null) web.addJavascriptInterface(object {
            @JavascriptInterface fun tick() {
                web.post { if (viewerVisible()) web.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            }
        }, "WatchCoachHaptics")
        web.webViewClient = object : WebViewClient() {
            // The bridged page is an offline viewer, never a navigation surface.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = page == null

            override fun onPageFinished(view: WebView, url: String) {
                if (destroyed) return
                pageReady = true
                paintFatigue()
                paintLoad(animate = false)
                if (currentExerciseId != pageExerciseId) paintTransition()
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.url.host != HOST) return null
                val path = request.url.path.orEmpty().trimStart('/')
                return runCatching {
                    WebResourceResponse(mimeOf(path), null, context.assets.open("viewer3d/$path"))
                }.getOrElse { WebResourceResponse("text/plain", null, 404, "Not Found", emptyMap(), "".byteInputStream()) }
            }
        }
        web.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y }
                MotionEvent.ACTION_MOVE -> if (abs(e.x - downX) > abs(e.y - downY)) v.parent?.requestDisallowInterceptTouchEvent(true)
            }
            false
        }
        addView(web, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val loadQuery = loadKg?.let { "&kg=$it" }.orEmpty()
        web.loadUrl(if (page != null) "https://$HOST/$page" else "https://$HOST/index.html?ex=$initialExerciseId$loadQuery")
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (keepAlive && !destroyed && !paused) {
            web.onResume()
            if (currentExerciseId != initialExerciseId) paintTransition() // A move made while detached still shows.
            paintLoad(animate = false) // A resumed preview must not replay a hidden edit or tick.
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (keepAlive) {
            if (!destroyed) web.onPause()
            return
        }
        // A page that left its place as another takes over is still attached in the new place by the next layout
        // pass; destroying it right here makes Android detach its WebView again and that throws in the app.
        post {
            if (isAttachedToWindow) return@post
            destroyNow()
            onAbandoned?.invoke(this)
        }
    }

    /** Called after an ownerless view finally tore itself down, so its owner can forget it. */
    internal var onAbandoned: ((Exercise3DView) -> Unit)? = null

    /**
     * Tears the page down once. Rapid tab switching used to create and destroy a WebView several times a second, and a
     * destroy that raced a page still loading (or a callback arriving after it) could take the whole app down.
     */
    fun destroyNow() {
        if (destroyed) return
        if (activityDestroyed(context)) return
        destroyed = true
        if (page == null) web.removeJavascriptInterface("WatchCoachHaptics")
        web.stopLoading()
        web.webViewClient = WebViewClient()
        web.setOnTouchListener(null)
        removeView(web)
        web.destroy()
    }

    companion object {
        private const val HOST = "app3d.local"

        private fun validLoad(kg: Double?) = kg?.takeIf { it.isFinite() && it >= 0.0 }

        private fun activityDestroyed(context: Context): Boolean = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .any { it is Activity && it.isDestroyed }

        /**
         * A JS string literal for [exerciseId], escaped the way JSON does but written here so a plain unit test
         * can check it without the Android runtime. Non-ASCII stays as is.
         */
        internal fun quoteForScript(text: String): String = buildString {
            append('"')
            for (c in text) {
                when {
                    c == '"' || c == '\\' -> append('\\').append(c)
                    c == '\n' -> append("\\n")
                    c == '\r' -> append("\\r")
                    c == '\t' -> append("\\t")
                    c == '\b' -> append("\\b")
                    c == '\u000C' -> append("\\f")
                    c < ' ' || c == '<' || c == '>' || c == '&' || c == '\'' || c == '\u2028' || c == '\u2029' ->
                        append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    else -> append(c)
                }
            }
            append('"')
        }

        internal fun transitionScript(exerciseId: String): String {
            val quoted = quoteForScript(exerciseId)
            return "(function(id){" +
                "if(window.__ready&&window.transitionTo){return window.transitionTo(id);}" +
                "window.__pendingTransition=id;" +
                "if(!window.__pendingTransitionPoll){" +
                "window.__pendingTransitionPoll=setInterval(function(){" +
                "if(window.__ready&&window.transitionTo){" +
                "clearInterval(window.__pendingTransitionPoll);window.__pendingTransitionPoll=0;" +
                "var next=window.__pendingTransition;window.__pendingTransition=null;" +
                "if(next)return window.transitionTo(next);" +
                "}},50);}" +
                "})($quoted)"
        }

        private fun mimeOf(path: String) = when (path.substringAfterLast('.', "")) {
            "html" -> "text/html"
            "js" -> "text/javascript"
            "json" -> "application/json"
            "jpg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "application/octet-stream"
        }

        private var ids: Set<String>? = null

        /** Exercises that have a bundled 3D model. */
        fun has(context: Context, exerciseId: String): Boolean {
            val known = ids ?: runCatching {
                JSONObject(context.assets.open("viewer3d/exercise_models.json").bufferedReader().use { it.readText() })
                    .keys().asSequence().toSet()
            }.getOrDefault(emptySet()).also { ids = it }
            return exerciseId in known
        }
    }
}
