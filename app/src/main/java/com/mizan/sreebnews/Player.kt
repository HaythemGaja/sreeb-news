package com.mizan.sreebnews

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebResourceRequest
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay


/** Only the app-owned top document may send player events. */
internal fun installEmbedBridge(web: WebView, handler: (String, List<Any?>) -> Unit) {
    WebViewCompat.addWebMessageListener(
        web, "Android", setOf(YOUTUBE_APP_ORIGIN),
    ) { _, message, _, mainFrame, _ ->
        if (!mainFrame) return@addWebMessageListener
        val data = message.data ?: return@addWebMessageListener
        try {
            val o = JSONObject(data)
            val arr = o.optJSONArray("a")
            val args = if (arr == null) emptyList()
                else List(arr.length()) { arr.opt(it) }
            handler(o.optString("m"), args)
        } catch (_: Exception) { }
    }
}

private fun List<Any?>.intAt(i: Int): Int =
    (getOrNull(i) as? Number)?.toInt() ?: 0
private fun List<Any?>.doubleAt(i: Int): Double =
    (getOrNull(i) as? Number)?.toDouble() ?: 0.0
private fun List<Any?>.stringAt(i: Int): String =
    getOrNull(i)?.toString() ?: ""

/** Gives the YouTube player its fullscreen video surface. Without this,
 *  the player can end up audio-only over a black page on TV WebViews. */
private class FullscreenChromeClient(
    private val webView: WebView,
) : WebChromeClient() {
    var container: FrameLayout? = null
    private var customView: View? = null
    private var callback: CustomViewCallback? = null

    override fun onShowCustomView(view: View, cb: CustomViewCallback) {
        if (customView != null) {
            cb.onCustomViewHidden()
            return
        }
        customView = view
        callback = cb
        view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        // Inside the player container only — never over the overlay.
        val parent = container ?: (webView.parent as? ViewGroup) ?: return
        parent.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT))
        webView.visibility = View.GONE
        Log.i("SreebPlayer", "fullscreen custom view shown")
    }

    override fun onHideCustomView() {
        val view = customView ?: return
        (view.parent as? ViewGroup)?.removeView(view)
        customView = null
        webView.visibility = View.VISIBLE
        callback?.onCustomViewHidden()
        callback = null
    }

    override fun getDefaultVideoPoster(): Bitmap? =
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
}

private val homeTokens = AtomicInteger()

/** Home and fullscreen share this one player and playback session. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HomePlayer(
    clip: Clip, prefs: UserPrefs, modifier: Modifier = Modifier,
    appActive: Boolean = true, startSeconds: Double = 0.0,
    playbackRate: Float = 1f, ccEnabled: Boolean = false,
    seekRequest: Pair<Int, Double>? = null,
    quality: String = "auto",
    onQuality: (String) -> Unit = {},
    retry: Int = 0,
    onPosition: (Double, Double) -> Unit = { _, _ -> },
    onStarted: (Clip) -> Unit = {},
    onWatched: (Clip) -> Unit = {},
    onStatus: (String, Boolean) -> Unit,
    onAdvance: (Boolean) -> Boolean,
) {
    // There is no unrestricted JS bridge on older TV WebViews.
    val supported = remember { runCatching {
        WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    }.getOrDefault(false) }
    if (!supported) {
        LaunchedEffect(clip.videoId, retry) {
            onStatus("Update Android System WebView to play clips. Live TV is still available.", true)
        }
        return
    }
    val token = remember(clip.videoId, prefs.playerVariant, retry) { homeTokens.incrementAndGet() }
    var web by remember { mutableStateOf<WebView?>(null) }
    var apiLoaded by remember(token) { mutableStateOf(false) }
    var ready by remember(token) { mutableStateOf(false) }
    var played by remember(token) { mutableStateOf(false) }
    var terminal by remember(token) { mutableStateOf(false) }
    val foreground by rememberUpdatedState(appActive)
    val rate by rememberUpdatedState(if (playbackRate.isFinite() && playbackRate > 0f) playbackRate else 1f)
    val captions by rememberUpdatedState(ccEnabled)
    val reportStatus by rememberUpdatedState(onStatus)
    val advance by rememberUpdatedState(onAdvance)
    val started by rememberUpdatedState(onStarted)
    val watched by rememberUpdatedState(onWatched)
    val progress by rememberUpdatedState(onPosition)
    val qualityNow by rememberUpdatedState(quality)
    val reportQuality by rememberUpdatedState(onQuality)

    fun fail(reason: MiniFailure, code: Int = 0) {
        if (terminal) return
        terminal = true
        web?.evaluateJavascript("if(window.setNativePlayback)setNativePlayback($token,false);", null)
        Log.w("SreebPlayer", "home failure=$reason code=$code id=${clip.videoId} api=$apiLoaded ready=$ready")
        if (foreground && reason.skippable && advance(true)) return
        reportStatus((if (reason.skippable) MiniFailure.EMPTY_QUEUE else reason).message + " · OK to retry", true)
    }
    val eventHandler by rememberUpdatedState { eventToken: Int, event: String, value: Int ->
        if (web?.tag == eventToken && eventToken == token && !terminal) {
            Log.i("SreebPlayer", "home event=$event value=$value token=$token id=${clip.videoId}")
            when (event) {
                "api" -> apiLoaded = true
                "ready" -> {
                    ready = true
                    web?.evaluateJavascript("setPlayerOptions($token,$rate,${if (captions) 1 else 0},'$qualityNow');" +
                        "setNativePlayback($token,$foreground);", null)
                }
                "api-error" -> fail(MiniFailure.API)
                "viewport" -> fail(MiniFailure.VIEWPORT)
                "blocked" -> if (foreground) fail(MiniFailure.AUTOPLAY)
                "error" -> fail(MiniFailure.fromYouTubeCode(value), value)
                "state" -> when (value) {
                    1 -> {
                        if (!played) started(clip)
                        played = true
                        reportStatus("", false)
                    }
                    3 -> if (!played) reportStatus("Buffering…", false)
                    0 -> if (played && foreground) {
                        watched(clip)
                        terminal = true
                        advance(false)
                    }
                }
            }
        }
    }
    var nearEnd by remember(token) { mutableStateOf(false) }
    val progressHandler by rememberUpdatedState { eventToken: Int, pos: Double, dur: Double ->
        if (web?.tag == eventToken && eventToken == token && played && !terminal &&
            pos.isFinite() && dur.isFinite()) {
            nearEnd = dur > 5.0 && pos >= dur - 0.35
            progress(pos, dur)
        }
    }
    LaunchedEffect(web, token) {
        reportStatus("Connecting to YouTube…", false)
        val view = web ?: return@LaunchedEffect
        view.tag = token
        view.doOnLayout {
            if (view.tag != token) return@doOnLayout
            val host = if (prefs.playerVariant == 0) "https://www.youtube.com"
                else "https://www.youtube-nocookie.com"
            view.loadDataWithBaseURL(YOUTUBE_APP_ORIGIN,
                embedHtml(clip.videoId, host, muted = true, unmuteOnPlay = true,
                    startSeconds = startSeconds, miniToken = token,
                    ccEnabled = captions, initialRate = rate, initialQuality = qualityNow), "text/html", "utf-8", null)
        }
    }
    LaunchedEffect(web, token, appActive, terminal) {
        val view = web ?: return@LaunchedEffect
        view.keepScreenOn = appActive && !terminal
        if (appActive) view.onResume()
        view.evaluateJavascript("if(window.setNativePlayback)setNativePlayback($token,${appActive && !terminal});", null)
        if (!appActive) view.onPause()
    }
    LaunchedEffect(web, token, ready, captions, rate, quality) {
        if (ready) web?.evaluateJavascript(
            "setPlayerOptions($token,$rate,${if (captions) 1 else 0},'$qualityNow');", null)
    }
    LaunchedEffect(web, token, ready, seekRequest) {
        val target = seekRequest?.second?.takeIf { it.isFinite() && it >= 0 } ?: return@LaunchedEffect
        if (ready && !terminal) nearEnd = false
        if (ready && !terminal) web?.evaluateJavascript("if(window.token===$token&&window.ready)player.seekTo($target,true);", null)
    }
    // Some TV WebViews drop ENDED. Only infer completion from actual
    // position with a fresh player event. Wall time never counts as viewing.
    LaunchedEffect(token, nearEnd, appActive, terminal) {
        if (nearEnd && appActive && played && !terminal) {
            delay(1800)
            if (foreground && !terminal && nearEnd) {
                terminal = true
                watched(clip)
                advance(false)
            }
        }
    }
    LaunchedEffect(web, token, played, appActive, terminal) {
        if (web != null && appActive && !played && !terminal) {
            delay(20_000)
            if (web?.tag == token && foreground && !played && !terminal) {
                fail(MiniFailure.timeout(apiLoaded, ready))
            }
        }
    }
    AndroidView(modifier = modifier.background(Color.Black),
        factory = { context ->
            val container = FrameLayout(context)
            val view = WebView(context).apply {
                setBackgroundColor(AndroidColor.BLACK)
                isFocusable = false
                isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                settings.javaScriptEnabled = true
                YouTubeSession.prepareEmbed(this)
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.setSupportZoom(false)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                        request.isForMainFrame
                }
                webChromeClient = FullscreenChromeClient(this).also { it.container = container }
                installEmbedBridge(this) { method, a ->
                    when (method) {
                        "onMiniEvent" -> post {
                            eventHandler(a.intAt(0), a.stringAt(1), a.intAt(2)) }
                        "onMiniPosition" -> post {
                            progressHandler(a.intAt(0), a.doubleAt(1), a.doubleAt(2)) }
                        "onQuality" -> post {
                            if (a.intAt(0) == token) reportQuality(a.stringAt(1)) }
                    }
                }
            }
            container.addView(view, FrameLayout.LayoutParams(-1, -1))
            web = view
            container
        },
        onRelease = { container ->
            (container.getChildAt(0) as? WebView)?.let { view ->
                view.tag = null
                view.stopLoading()
                (view.webChromeClient as? FullscreenChromeClient)?.onHideCustomView()
                container.removeView(view)
                view.destroy()
            }
            web = null
        },
    )
}
