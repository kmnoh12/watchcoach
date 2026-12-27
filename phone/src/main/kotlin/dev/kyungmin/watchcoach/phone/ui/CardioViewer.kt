package dev.kyungmin.watchcoach.phone.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.viewinterop.AndroidView
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.phone.Exercise3DView

private const val HOST = "app3d.local"

/** The machine in 3D (assets/cardio), moving at the pace of [settings]. A still picture while [playing] is false. */
@Composable
internal fun CardioViewer(settings: CardioSettings, playing: Boolean, modifier: Modifier = Modifier) {
    val dark = KColors.Bg.luminance() < 0.5f
    val first = if (settings.treadmill) settings.speedTenths / 10.0 else settings.level.toDouble()
    val second = if (settings.treadmill) settings.gradeHalves / 2.0 else settings.watts.toDouble()
    key(settings.machine, dark) {
        AndroidView(
            modifier = modifier,
            factory = { context -> cardioPage(context, cardioUrl(settings.machine, first, second, playing, dark)) },
            update = { it.evaluateJavascript(cardioScript(first, second, playing), null) },
            onRelease = { it.destroy() },
        )
    }
}

internal fun cardioUrl(machine: CardioMachine, first: Double, second: Double, playing: Boolean, dark: Boolean) =
    "https://$HOST/cardio/index.html?m=${machine.name.lowercase()}&a=$first&b=$second" +
        "&play=${if (playing) 1 else 0}&dark=${if (dark) 1 else 0}"

/** The page may still be loading, so the values wait in `pending` until it reads them. */
internal fun cardioScript(first: Double, second: Double, playing: Boolean) =
    "window.pending=[$first,$second,$playing];window.cardio&&window.cardio.apply()"

@SuppressLint("SetJavaScriptEnabled")
private fun cardioPage(context: Context, url: String): WebView = object : WebView(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) onResume() else onPause() // no rendering behind a locked screen
    }
}.apply {
    setBackgroundColor(Color.TRANSPARENT)
    settings.javaScriptEnabled = true
    isVerticalScrollBarEnabled = false
    isHorizontalScrollBarEnabled = false
    webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (request.url.host != HOST) return null
            val path = request.url.path.orEmpty().trimStart('/')
            val type = when (path.substringAfterLast('.')) {
                "html" -> "text/html"
                "js" -> "text/javascript"
                "json" -> "application/json"
                else -> "application/octet-stream"
            }
            return runCatching { WebResourceResponse(type, null, Exercise3DView.openAsset(context, path)) }
                .getOrElse { WebResourceResponse("text/plain", null, 404, "Not Found", emptyMap(), "".byteInputStream()) }
        }
    }
    loadUrl(url)
}
