package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.phone.ui.KTheme
import dev.kyungmin.watchcoach.phone.ui.KColors
import androidx.compose.ui.graphics.toArgb
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.InputStream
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
    /** A kept view is reused by its owner across screens: leaving the window only pauses it, [destroyNow] ends it. */
    private val keepAlive: Boolean = false,
    initialLoadKg: Double? = null,
    /** A kept view left off screen this long tears itself down (0 = never), so a warm viewer cannot linger. */
    private val releaseWhenDetachedMs: Long = 0,
    /** The two numbers of a `cardio_*` exercise: speed and incline, or level and watts. */
    private var cardio: Pair<Double, Double>? = null,
) : FrameLayout(context) {
    private var web: WebView? = null
    private var lastRendererDeath: Long? = null
    private var rendererDisabled = false
    private val still = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = GONE }
    // Hides the previous exercise's last frame while [reload] brings up the next page in the same WebView.
    private val cover = View(context).apply { visibility = GONE }
    private val handler = Handler(Looper.getMainLooper())
    private val release = Runnable {
        if (isAttachedToWindow || destroyed) return@Runnable
        destroyNow()
        if (destroyed) onAbandoned?.invoke(this)
    }
    private var fatigueJson: String? = null
    private var currentExerciseId = initialExerciseId
    // The exercise loaded by this page, which may differ from what the renderer currently shows.
    private var pageExerciseId = initialExerciseId
    private var transitionRequest = 0
    private var loadKg = validLoad(initialLoadKg)
    private var pageReady = false
    private var pageFailed = false
    private var navigation = 0
    private var destroyed = false
    private var paused = false

    val exerciseId: String get() = currentExerciseId
    val isDestroyed: Boolean get() = destroyed

    /**
     * Shows [exerciseId] from a fresh page in this same WebView: the same cold open as a new viewer (no morph),
     * minus building a WebView. Meant for a kept viewer reused across detail screens.
     */
    fun reload(exerciseId: String) {
        if (page != null || destroyed) return
        currentExerciseId = exerciseId
        if (rendererDisabled) showStill() else web?.let(::loadPage)
    }

    private fun loadPage(view: WebView) {
        if (navigation != 0) transitionRequest++
        navigation++
        pageExerciseId = currentExerciseId
        pageReady = false
        pageFailed = false
        cover.visibility = VISIBLE
        view.visibility = VISIBLE
        view.loadUrl(viewerUrl(currentExerciseId))
    }

    private fun viewerUrl(exerciseId: String): String {
        val loadQuery = loadKg?.let { "&kg=$it" }.orEmpty()
        val light = if (KTheme.viewerPalette.isDark) "" else "bg=${hex(backdrop())}"
        // The pages only write text when something fails; Korean needs no parameter.
        val tag = AppLanguage.effectiveTag(context)
        val query = listOf(light, if (tag == "ko") "" else "lang=$tag").filter { it.isNotEmpty() }.joinToString("&")
        val navQuery = "nav=$navigation" + if (paused) "&paused=1" else ""
        val fps = if (LIMIT_REP_FPS) "&fps=60" else "" // capped at 60 fps on every phone, including 90/120 Hz
        val cardioQuery = cardio?.let { "&a=${it.first}&b=${it.second}" }.orEmpty()
        val url = if (page != null) "https://$HOST/$page?$navQuery"
            else "https://$HOST/index.html?$navQuery$fps&ex=$exerciseId&muscles=1$loadQuery$cardioQuery"
        return url + if (query.isEmpty()) "" else "&$query"
    }

    private fun backdrop() = (if (page == null) KColors.Viewer else KColors.StatsFigure).toArgb()
    private fun hex(color: Int) = "%06x".format(color and 0xFFFFFF)

    /** The theme changed, here or while this view was off screen: repaint the page's backdrop without reloading it. */
    private val themeListener: () -> Unit = { paintBackdrop() }
    private var paintedBackdrop: Int? = null
    private fun paintBackdrop() {
        val color = backdrop()
        if (destroyed || paintedBackdrop == color) return
        paintedBackdrop = color
        web?.setBackgroundColor(color)
        still.setBackgroundColor(color)
        cover.setBackgroundColor(color)
        (background as? GradientDrawable)?.setColor(color)
        sendBackdrop()
    }
    private fun sendBackdrop() {
        if (pageReady && !destroyed) web?.evaluateJavascript("window.setBackdrop && window.setBackdrop('${hex(backdrop())}')", null)
    }

    /** Keep the latest value even when Compose updates before the page finishes loading. */
    fun setFatigue(fatigue: Map<String, Double>) {
        val json = JSONObject(fatigue).toString()
        if (fatigueJson == json) return
        fatigueJson = json
        paintFatigue()
    }

    private fun paintFatigue() {
        if (pageReady && !destroyed) fatigueJson?.let { web?.evaluateJavascript("window.setFatigue && window.setFatigue($it)", null) }
    }

    /** A cardio machine's pace changed; the page keeps moving at the new one. */
    fun setCardio(settings: dev.kyungmin.watchcoach.core.CardioSettings) {
        val values = if (settings.treadmill) settings.speedTenths / 10.0 to settings.gradeHalves / 2.0
            else settings.level.toDouble() to settings.watts.toDouble()
        if (cardio == values) return
        cardio = values
        paintCardio()
    }

    private var stairs: dev.kyungmin.watchcoach.core.LiveStairs? = null

    /** The real stairs walked so far; null shows the endless ones again. */
    fun setStairs(live: dev.kyungmin.watchcoach.core.LiveStairs?) {
        if (stairs == live) return
        val restart = live == null || stairs?.attemptId != live.attemptId
        stairs = live
        paintStairs(restart)
    }

    private fun paintStairs(restart: Boolean) {
        if (pageReady && !destroyed) web?.evaluateJavascript(
            "window.setStairs && window.setStairs(${stairs?.let { "${it.total}, '${it.tail}', $restart" } ?: "null"})", null)
    }

    private fun paintCardio() {
        if (pageReady && !destroyed) cardio?.let { web?.evaluateJavascript("window.setCardio && window.setCardio(${it.first}, ${it.second})", null) }
    }

    fun setLoad(kg: Double?, animate: Boolean = true) {
        val load = validLoad(kg)
        if (loadKg == load) return
        loadKg = load
        paintLoad(animate = animate && viewerVisible())
    }

    /**
     * Sends [exerciseId] to the shared viewer immediately. The page starts a new two-second morph from the
     * displayed frame as soon as the target is ready, even during another morph.
     */
    fun transitionTo(exerciseId: String) {
        if (page != null || destroyed) return
        if (exerciseId == currentExerciseId) return
        currentExerciseId = exerciseId
        when {
            rendererDisabled -> showStill()
            pageFailed -> web?.let(::loadPage)
            else -> paintTransition()
        }
    }

    /**
     * Updates the shared workout viewer's exercise and load together without a spurious plate tick on switch,
     * and tells the owner when [exerciseId] has no bundled model.
     */
    fun showExercise(exerciseId: String, kg: Double?, onCannotTransition: () -> Unit = {}) {
        if (page != null || destroyed) return
        if (exerciseId != currentExerciseId) {
            if (!Exercise3DView.has(context, exerciseId)) { onCannotTransition(); return }
            // The visible machine still owns its current load until the morph starts.
            loadKg = validLoad(kg)
            if (dev.kyungmin.watchcoach.core.CardioMachine.fromId(currentExerciseId) != null ||
                dev.kyungmin.watchcoach.core.CardioMachine.fromId(exerciseId) != null) {
                cardio = null
                reload(exerciseId)
            } else transitionTo(exerciseId)
        } else {
            setLoad(kg)
        }
    }

    fun setPaused(paused: Boolean) {
        if (destroyed || this.paused == paused) return
        this.paused = paused
        paintPause()
        if (paused) {
            web?.onPause()
        } else {
            if (isAttachedToWindow) web?.onResume()
            // A move made while the screen was paused still has to show when the app comes back.
            if (currentExerciseId != pageExerciseId) paintTransition()
            paintLoad(animate = false)
        }
    }

    private fun paintPause(value: Boolean = paused) {
        if (pageReady && page == null) web?.evaluateJavascript("window.setPaused && window.setPaused($value)", null)
    }

    private fun failPage(view: WebView, nav: Int) {
        if (web !== view || nav != navigation || destroyed || pageFailed) return
        pageFailed = true
        pageReady = false
        transitionRequest++
        if (currentExerciseId != pageExerciseId) loadPage(view)
        else showStill()
    }

    private val visibleRect = Rect()
    private fun viewerVisible() = web?.let {
        !destroyed && !paused && it.isShown && it.windowVisibility == VISIBLE &&
            it.hasWindowFocus() && it.getGlobalVisibleRect(visibleRect)
    } == true

    private fun paintLoad(animate: Boolean = viewerVisible()) {
        if (pageReady && !destroyed && page == null) {
            web?.evaluateJavascript("window.setLoad && window.setLoad($loadKg, $animate)", null)
        }
    }

    private fun paintTransition() {
        if (pageReady && !destroyed && page == null) {
            web?.evaluateJavascript(transitionScript(currentExerciseId, ++transitionRequest, loadKg), null)
        }
    }

    private val transitionBridge = object {
        @JavascriptInterface fun rejected(request: Int) {
            handler.post {
                // A superseded Promise also resolves false. Only the latest request can reload the page.
                if (request == transitionRequest) reload(currentExerciseId)
            }
        }
    }

    private var downX = 0f
    private var downY = 0f

    init {
        addView(still, fillViewer())
        addView(cover, fillViewer())
        paintBackdrop()
        openWeb()
    }

    private fun fillViewer() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun showStill() {
        web?.visibility = INVISIBLE
        if (page == null) still.setImageBitmap(ExercisePreviews.firstFrame(context, currentExerciseId))
        else still.setImageResource(R.drawable.stats_viewer_still)
        still.visibility = VISIBLE
        cover.visibility = GONE
    }

    private fun openWeb() {
        if (destroyed || rendererDisabled || web != null || activityDestroyed(context)) return
        val web = WebView(context)
        this.web = web
        pageReady = false
        pageExerciseId = currentExerciseId
        web.setBackgroundColor(backdrop())
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
        }
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.addJavascriptInterface(object {
            @JavascriptInterface fun failed(nav: Int) {
                handler.post { failPage(web, nav) }
            }

            @JavascriptInterface fun firstFrame(nav: Int) {
                handler.post {
                    if (this@Exercise3DView.web !== web || nav != navigation || destroyed || pageFailed) return@post
                    web.postVisualStateCallback(nav.toLong(), object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            if (this@Exercise3DView.web !== web || requestId != navigation.toLong() || destroyed || pageFailed) return
                            still.visibility = GONE
                            cover.visibility = GONE
                        }
                    })
                }
            }
        }, "WatchCoachViewer")
        if (page == null) web.addJavascriptInterface(transitionBridge, "WatchCoachTransitions")
        if (page == null) web.addJavascriptInterface(object {
            @JavascriptInterface fun tick() {
                handler.post {
                    if (this@Exercise3DView.web === web && viewerVisible()) {
                        web.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
            }
        }, "WatchCoachHaptics")
        web.webViewClient = object : WebViewClient() {
            // The bridged page is an offline viewer, never a navigation surface.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = page == null

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // A renderer can back several WebViews. Retire only the view named by Android.
                if (this@Exercise3DView.web !== view) return true
                this@Exercise3DView.web = null
                pageReady = false
                transitionRequest++
                removeView(view)
                view.destroy()
                val now = SystemClock.elapsedRealtime()
                rendererDisabled = lastRendererDeath?.let { now - it < RENDERER_RETRY_WINDOW_MS } == true
                lastRendererDeath = now
                showStill()
                if (!rendererDisabled) handler.post { if (isAttachedToWindow) openWeb() }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (destroyed || this@Exercise3DView.web !== view || pageFailed ||
                    android.net.Uri.parse(url).getQueryParameter("nav") != navigation.toString()
                ) return
                web.clearHistory() // reloads never build a back stack of old viewer pages
                pageReady = true
                paintPause(paused || !isAttachedToWindow)
                sendBackdrop() // the theme may have changed while the page was loading
                paintCardio()
                if (stairs != null) paintStairs(restart = true)
                paintFatigue()
                if (currentExerciseId != pageExerciseId) paintTransition()
                else paintLoad(animate = false)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame) request.url.getQueryParameter("nav")?.toIntOrNull()?.let { failPage(view, it) }
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.url.host != HOST) return null
                val path = request.url.path.orEmpty().trimStart('/')
                return runCatching {
                    WebResourceResponse(mimeOf(path), null, openAsset(context, "viewer3d/$path"))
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
        addView(web, 0, fillViewer())
        loadPage(web)
        if (paused) web.onPause()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.removeCallbacks(release)
        AppTheme.addListener(themeListener)
        paintBackdrop()
        openWeb()
        if (keepAlive && !destroyed && !paused) {
            web?.onResume()
            paintPause()
            if (currentExerciseId != pageExerciseId) paintTransition() // A move made while detached still shows.
            paintLoad(animate = false) // A resumed preview must not replay a hidden edit or tick.
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        AppTheme.removeListener(themeListener)
        if (keepAlive) {
            if (!destroyed) {
                paintPause(true)
                web?.onPause()
            }
            if (releaseWhenDetachedMs > 0 && !destroyed) handler.postDelayed(release, releaseWhenDetachedMs)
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
        handler.removeCallbacks(release)
        destroyed = true
        val web = web ?: return
        this.web = null
        if (page == null) {
            web.removeJavascriptInterface("WatchCoachTransitions")
            web.removeJavascriptInterface("WatchCoachHaptics")
        }
        web.removeJavascriptInterface("WatchCoachViewer")
        web.stopLoading()
        web.webViewClient = WebViewClient()
        web.setOnTouchListener(null)
        removeView(web)
        web.destroy()
    }

    companion object {
        // The 3D viewer draws at most 60 fps on 90/120 Hz phones; touch starts immediately.
        private const val LIMIT_REP_FPS = true
        private const val RENDERER_RETRY_WINDOW_MS = 60_000L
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

        internal fun transitionScript(exerciseId: String, request: Int, kg: Double?): String {
            val quoted = quoteForScript(exerciseId)
            return """
                (function(id, request) {
                    function send() {
                        function rejected() { window.WatchCoachTransitions.rejected(request); }
                        window.transitionTo(id, send.kg).then(function(ok) { if (!ok) rejected(); }, rejected);
                    }
                    send.kg = ${validLoad(kg)};
                    if (window.__ready) send();
                    else window.__pendingTransition = send;
                })($quoted, $request)
            """.trimIndent()
        }

        /** Largest asset kept in memory, and the whole cache's budget (inflated bytes). */
        private const val CACHE_ENTRY_MAX = 4L shl 20
        private const val CACHE_BUDGET = 12L shl 20
        private val assetCache = object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {}
        private var assetCacheBytes = 0L

        /**
         * Bundled viewer assets, kept inflated in memory (LRU, [CACHE_BUDGET]) so the next viewer page skips re-reading
         * and re-inflating three.js, the manifests and parts.bin from the APK. Assets only change with an app update,
         * which restarts the process, so this cache can never serve a stale file. Bigger files stream as before.
         */
        internal fun openAsset(context: Context, path: String): InputStream {
            synchronized(assetCache) { assetCache[path] }?.let { return ByteArrayInputStream(it) }
            val stream = context.assets.open(path)
            // AssetInputStream.available() is the inflated size left, so a big file is never read into memory.
            if (stream.available() > CACHE_ENTRY_MAX) return stream
            val bytes = stream.use { it.readBytes() }
            synchronized(assetCache) {
                assetCacheBytes += bytes.size - (assetCache.put(path, bytes)?.size ?: 0)
                val eldest = assetCache.entries.iterator()
                while (assetCacheBytes > CACHE_BUDGET && eldest.hasNext()) {
                    val entry = eldest.next()
                    if (entry.key == path) continue
                    assetCacheBytes -= entry.value.size
                    eldest.remove()
                }
            }
            return ByteArrayInputStream(bytes)
        }

        internal var follows: Boolean? = null

        /** Whether the bundled page can take the app's backdrop; a bundle made before the light theme always draws a dark one. */
        fun followsTheme(context: Context): Boolean = follows ?: runCatching {
            openAsset(context, "viewer3d/index.html").use { followsTheme(it.reader().readText()) }
        }.getOrDefault(true).also { follows = it }

        internal fun followsTheme(page: String): Boolean = "window.setBackdrop" in page

        /** Drops the in-memory assets (memory pressure); the next page reads them from the APK again. */
        fun trimAssetCache() = synchronized(assetCache) {
            assetCache.clear()
            assetCacheBytes = 0
        }

        internal fun assetCacheSize(): Long = synchronized(assetCache) { assetCacheBytes }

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
            return exerciseId in known || dev.kyungmin.watchcoach.core.CardioMachine.fromId(exerciseId) != null
        }
    }
}
