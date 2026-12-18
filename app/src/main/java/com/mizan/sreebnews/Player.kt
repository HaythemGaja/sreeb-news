package com.mizan.sreebnews

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.view.KeyEvent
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay


/** S3: origin-restricted JS bridge. addJavascriptInterface injects
 *  into every frame, including the YouTube iframe; a WebMessage
 *  listener is only injected into frames whose origin is in the
 *  allowlist — here only the app's own generated page. Messages are
 *  JSON {m: method, a: [args]}. Falls back to the legacy interface
 *  only on WebViews too old for WEB_MESSAGE_LISTENER. */
internal fun installEmbedBridge(web: WebView, handler: (String, List<Any?>) -> Unit) {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        WebViewCompat.addWebMessageListener(
            web, "Android", setOf(YOUTUBE_APP_ORIGIN),
        ) { _, message, _, _, _ ->
            val data = message.data ?: return@addWebMessageListener
            try {
                val o = JSONObject(data)
                val arr = o.optJSONArray("a")
                val args = if (arr == null) emptyList()
                    else List(arr.length()) { arr.opt(it) }
                handler(o.optString("m"), args)
            } catch (_: Exception) { }
        }
    } else {
        @Suppress("DEPRECATION")
        web.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface
            fun postMessage(data: String) {
                try {
                    val o = JSONObject(data)
                    val arr = o.optJSONArray("a")
                    val args = if (arr == null) emptyList()
                        else List(arr.length()) { arr.opt(it) }
                    handler(o.optString("m"), args)
                } catch (_: Exception) { }
            }
        }, "Android")
    }
}

private fun List<Any?>.intAt(i: Int): Int =
    (getOrNull(i) as? Number)?.toInt() ?: 0
private fun List<Any?>.doubleAt(i: Int): Double =
    (getOrNull(i) as? Number)?.toDouble() ?: 0.0
private fun List<Any?>.stringAt(i: Int): String =
    getOrNull(i)?.toString() ?: ""

/**
 * My Newscast — official YouTube embed only (locked decision).
 *
 * v1.2 on-TV verdict: audio played, picture black. v1.2 embed was
 * youtube-nocookie host + base URL, default WebChromeClient (no
 * onShowCustomView), no explicit hardware layer, and a brand-new WebView
 * destroyed/recreated for every clip.
 *
 * v1.3 changes, ranked by likelihood of fixing the black picture:
 *  1. Fullscreen custom-view handling (onShowCustomView/onHideCustomView):
 *     the YouTube player asks the WebChromeClient for a fullscreen surface
 *     for its video; with the default client that request goes nowhere and
 *     the classic symptom is exactly audio-over-black.
 *  2. Explicit hardware acceleration everywhere: manifest application +
 *     activity flags, WebView LAYER_TYPE_HARDWARE, opaque black background
 *     (no alpha compositing over the video surface).
 *  3. Embed variant B (youtube-nocookie) is the v1.4 default: on the
 *     Onn 2026-12-17 variant A (youtube.com host + origin playerVar set
 *     to youtube.com itself) fired onError on EVERY clip and raced
 *     through the queue, while B played. A remains selectable with
 *     the origin playerVar removed (origin must name the embedding
 *     page, not YouTube).
 *  4. One WebView reused for the whole queue (loadVideoById between
 *     clips) instead of destroy/recreate per clip — the video surface
 *     is created once and kept.
 *  5. WebView settings completed: mixed-content allowed, wide viewport,
 *     images on, cache on, onResume + focus + keep-screen-on.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun NewscastScreen(
    queue: List<Clip>, prefs: UserPrefs, note: String = "",
    startIndex: Int = 0, category: String = "all",
    appActive: Boolean = true, startSeconds: Double = 0.0,
    onExit: (Int, Double) -> Unit,
    onWatched: (Clip, Long, Boolean) -> Unit,
    /** Continuous: append more clips to [queue]; true if appended. */
    onNeedMore: () -> Boolean,
    onIndexChange: (Int) -> Unit = {},
) {
    val ctx = LocalContext.current
    var index by remember {
        mutableIntStateOf(startIndex.coerceIn(0,
            (queue.size - 1).coerceAtLeast(0)))
    }
    var paused by remember { mutableStateOf(false) }
    var showOverlay by remember { mutableStateOf(true) }
    var durationSec by remember { mutableDoubleStateOf(0.0) }
    var watchedSeconds by remember { mutableDoubleStateOf(0.0) }
    val webRef = remember { mutableStateOf<WebView?>(null) }
    val loadedIdRef = remember { mutableStateOf<String?>(null) }
    val clip = queue.getOrNull(index)
    val variant = prefs.playerVariant
    val guard = remember { Logic.FailTracker() }
    var stopped by remember { mutableStateOf(false) }
    var played by remember { mutableStateOf(false) }
    var stopMessage by remember { mutableStateOf("") }
    var positionSec by remember { mutableDoubleStateOf(startSeconds) }
    var skippedNote by remember { mutableStateOf("") }
    var diagTick by remember { mutableIntStateOf(0) }

    fun advance(finished: Boolean, markWatched: Boolean = true) {
        val c = queue.getOrNull(index) ?: return
        // Errored clips are never marked watched (v1.3 Player A race
        // marked all 60 watched without playing any of them).
        if (markWatched && played) onWatched(c, watchedSeconds.toLong(), finished)
        // v1.7 CONTINUOUS: never an end-of-queue stop. Near the end
        // the parent refills (fresh clips, then oldest-watched
        // recycle); if refill appends nothing, wrap to the start.
        if (index + 2 >= queue.size) {
            val appended = try { onNeedMore() } catch (_: Exception) { false }
            Log.i("SreebPlayer", "continuous refill category=$category " +
                "index=$index queue=${queue.size} appended=$appended")
        }
        index = if (index + 1 < queue.size) index + 1 else 0
        onIndexChange(index)
        paused = false; showOverlay = true; skippedNote = ""
        positionSec = 0.0
        durationSec = 0.0; played = false
        watchedSeconds = 0.0
    }

    fun seekBy(deltaSec: Double) {
        val target = Logic.seekTarget(positionSec, durationSec, deltaSec)
        positionSec = target
        webRef.value?.evaluateJavascript(
            "if(window.player&&player.seekTo)player.seekTo($target,true);", null)
        showOverlay = true
        Log.i("SreebPlayer", "seek ${if (deltaSec >= 0) "+" else ""}${deltaSec}s " +
            "to=${Logic.formatClock(target)}/${Logic.formatClock(durationSec)} index=$index")
    }

    fun jumpTo(nextIdx: Int) {
        if (nextIdx < 0 || queue.isEmpty()) return
        index = nextIdx
        onIndexChange(index)
        paused = false; showOverlay = true
        positionSec = 0.0; durationSec = 0.0
        watchedSeconds = 0.0
    }

    fun onPlayerError(code: Int) {
        val c = queue.getOrNull(index)
        // v1.11: fail -> next automatically. Never marked watched.
        // Bound: stops only when every distinct queue clip has failed
        // since the last successful play (FailTracker).
        val reason = if (code == -1) MiniFailure.START else MiniFailure.fromYouTubeCode(code)
        if (!reason.skippable) {
            stopped = true; showOverlay = true; stopMessage = reason.message
            Log.w("SreebPlayer", "fullscreen failure=$reason code=$code")
            return
        }
        val nextIdx = guard.nextAfterFailure(
            queue.map { it.videoId }, index, c?.videoId ?: "", code)
        Log.w("SreebPlayer",
            "error code=$code variant=$variant videoId=${c?.videoId} " +
                "index=$index failed=${guard.failedCount} next=$nextIdx")
        diagTick++
        if (nextIdx < 0) {
            stopped = true; showOverlay = true; stopMessage = MiniFailure.EMPTY_QUEUE.message
            Log.w("SreebPlayer", "all ${queue.size} clips failed, stopping")
        } else {
            skippedNote = "Skipped a clip that would not play"
            jumpTo(nextIdx)
        }
    }

    fun previous() {
        index = Logic.zapStep(queue.size, index, -1).coerceAtLeast(0)
        onIndexChange(index)
        paused = false; showOverlay = true; skippedNote = ""
        positionSec = 0.0
        durationSec = 0.0; played = false
        watchedSeconds = 0.0
    }

    // Bridge callbacks always act on the current clip.
    val advanceState by rememberUpdatedState(::advance)
    val errorState by rememberUpdatedState(::onPlayerError)
    val currentVideoId by rememberUpdatedState(clip?.videoId?.let(::safeYtId))
    val playingInForeground by rememberUpdatedState(appActive && !paused && !stopped)

    val handleRemote by rememberUpdatedState { code: Int ->
        if (stopped && code != KeyEvent.KEYCODE_BACK) true else {
            val repeat = KeyBus.repeatCount
            when (code) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    // v1.24: hold repeats seek only, never next clip.
                    if (!stopped) seekBy(10.0)
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    seekBy(-10.0)
                    true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(10.0); true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10.0); true }
                KeyEvent.KEYCODE_CHANNEL_UP -> { advance(false); true }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> { previous(); true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    showOverlay = true; true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (repeat == 0) {
                        paused = !paused
                        webRef.value?.evaluateJavascript(
                            if (paused) "if(window.player&&player.pauseVideo)player.pauseVideo()"
                            else "if(window.player&&player.playVideo)player.playVideo()",
                            null)
                        showOverlay = true
                    }
                    true
                }
                // Back returns to the integrated Home stage at this position.
                KeyEvent.KEYCODE_BACK -> { onExit(index, positionSec); true }
                else -> false
            }
        }
    }

    DisposableEffect(Unit) {
        val activity = ctx as? android.app.Activity
        activity?.window?.addFlags(
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Log.i("SreebNav", "focus=newscast")
        KeyBus.handler = { handleRemote(it) }
        onDispose {
            KeyBus.handler = null
            activity?.window?.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(webRef.value, appActive, paused, stopped) {
        val w = webRef.value ?: return@LaunchedEffect
        if (appActive) w.onResume()
        w.evaluateJavascript("if(window.setLegacyPlayback)setLegacyPlayback(${appActive && !paused && !stopped});", null)
        if (!appActive) w.onPause()
    }

    LaunchedEffect(index, showOverlay, paused) {
        // v1.6: our overlay stays 8s (v1.5 test: YouTube's own chrome
        // was what he saw; ours had already auto-hidden).
        if (showOverlay && !paused) { delay(8000); showOverlay = false }
    }
    // Some WebViews miss ENDED. Only use actual player position as the fallback;
    // wall-clock time counts buffering/background time and can skip an unwatched clip.
    val atEnd = played && durationSec > 5.0 && positionSec >= durationSec - 0.35
    LaunchedEffect(index, atEnd, paused, appActive, stopped) {
        if (atEnd && appActive && !paused && !stopped) {
            delay(1800)
            advance(true)
        }
    }
    LaunchedEffect(index, appActive, paused, stopped, played) {
        if (appActive && !paused && !stopped && !played) {
            delay(30_000)
            onPlayerError(-1)
        }
    }

    // Clip change on the SAME WebView/surface: loadVideoById, no recreate.
    LaunchedEffect(clip?.videoId) {
        val w = webRef.value ?: return@LaunchedEffect
        val id = clip?.videoId?.let(::safeYtId) ?: return@LaunchedEffect
        if (id == loadedIdRef.value) return@LaunchedEffect
        loadedIdRef.value = id
        w.evaluateJavascript(
            "if(window.ready&&player.loadVideoById){player.loadVideoById('$id');}" +
                "else{window.pendingId='$id';}", null)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (clip == null) {
            Text("No clips in queue.", Modifier.align(Alignment.Center),
                color = Noir.Ivory, fontSize = 20.sp)
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    // Container owns the WebView AND the fullscreen
                    // custom view, so the Compose overlay (drawn after,
                    // zIndex above) is never covered by the video
                    // surface — v1.3 added the custom view to the
                    // WebView's parent and it hid the overlay.
                    val container = FrameLayout(context)
                    val web = WebView(context).apply {
                        webRef.value = this
                        setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        setBackgroundColor(AndroidColor.BLACK)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        settings.javaScriptEnabled = true
                        YouTubeSession.prepareEmbed(this)
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.loadsImagesAutomatically = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(false)
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                                request.isForMainFrame
                        }
                        webChromeClient = FullscreenChromeClient(this)
                        installEmbedBridge(this) { method, a ->
                            when (method) {
                                "onEnded" -> post {
                                    val videoId = a.stringAt(0)
                                    if (playingInForeground && played && videoId == currentVideoId) {
                                        Log.i("SreebPlayer", "fullscreen ended index=$index")
                                        advanceState(true, true)
                                    }
                                }
                                "onError" -> post { errorState(a.intAt(0)) }
                                "onState" -> {
                                    val state = a.intAt(0)
                                    Log.i("SreebPlayer", "state=$state " +
                                        "variant=$variant index=$index")
                                    post {
                                        guard.onState(state)
                                        if (state == 1) played = true
                                        diagTick++
                                    }
                                }
                                "onDuration" -> post {
                                    val d = a.doubleAt(0)
                                    if (d > 0) durationSec = d
                                }
                                "onPosition" -> post {
                                    val pos = a.doubleAt(0); val dur = a.doubleAt(1)
                                    if (pos.isFinite() && pos >= 0) {
                                        val elapsed = pos - positionSec
                                        if (playingInForeground && played && elapsed in 0.01..3.0)
                                            watchedSeconds += elapsed
                                        positionSec = pos
                                    }
                                    if (dur.isFinite() && dur > 0) durationSec = dur
                                }
                            }
                        }
                        val host = if (variant == 0)
                            "https://www.youtube.com"
                        else "https://www.youtube-nocookie.com"
                        loadedIdRef.value = safeYtId(clip.videoId)
                        loadDataWithBaseURL(
                            YOUTUBE_APP_ORIGIN, embedHtml(clip.videoId, host, muted = true, unmuteOnPlay = true, startSeconds = if (index == startIndex) startSeconds else 0.0,
                                initiallyActive = appActive && !paused && !stopped),
                            "text/html", "utf-8", null)
                        onResume()
                        requestFocus()
                    }
                    container.addView(web, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT))
                    (web.webChromeClient as? FullscreenChromeClient)
                        ?.container = container
                    Log.i("SreebPlayer", "start variant=$variant " +
                        "videoId=${clip.videoId} queue=${queue.size} " +
                        "category=$category continuous=true")
                    container
                },
                onRelease = { container ->
                    webRef.value?.let { w ->
                        w.evaluateJavascript("if(window.player&&player.stopVideo)player.stopVideo();", null)
                        w.stopLoading(); w.loadUrl("about:blank")
                        (w.parent as? ViewGroup)?.removeView(w) // B6: detach first
                        w.destroy()
                    }
                    webRef.value = null
                },
            )
            if (showOverlay || paused || stopped) {
                Column(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .zIndex(10f)
                        .background(Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xE60E0C0B))))
                        .padding(horizontal = Noir.Margin, vertical = 22.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(22.dp).height(2.dp)
                            .background(Noir.Gold))
                        Spacer(Modifier.width(10.dp))
                        Text("${Logic.categoryLabel(category).uppercase()} ∞  ·  " +
                            "${clip.sourceName.uppercase()}  ·  " +
                            "${index + 1} of ${queue.size}" +
                            if (paused) "  ·  ❚❚ Paused" else "",
                            color = Noir.GoldLight, fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                    }
                    Text(clip.title, fontFamily = Noir.Serif, fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold, color = Noir.Ivory,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp))
                    if (note.isNotBlank() && index == 0)
                        Text(note, color = Noir.GoldLight, fontSize = 14.sp,
                            modifier = Modifier.padding(top = 4.dp))
                    if (skippedNote.isNotBlank()) Text(skippedNote,
                        color = Noir.GoldLight, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 4.dp))
                    // Fanous VodControls timeline: elapsed, gold track, total.
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(Logic.formatClock(positionSec), color = Noir.Ivory,
                            fontSize = 13.sp)
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.weight(1f).height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0xFF4D4753))) {
                            val frac = if (durationSec > 0)
                                (positionSec / durationSec).toFloat().coerceIn(0f, 1f)
                                else 0f
                            Box(Modifier.fillMaxWidth(frac).fillMaxHeight()
                                .background(Noir.Gold))
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(Logic.formatClock(durationSec), color = Noir.Muted,
                            fontSize = 13.sp)
                    }
                    if (stopped) Text(
                        "$stopMessage. Back returns to the Home player.",
                        color = Noir.GoldLight, fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 8.dp))
                    Text("Left/Right seek 10s (hold repeats seek) · Channel +/- prev/next clip · OK pause · " +
                        "Back = Home player · Player ${if (variant == 0) "A" else "B"}" +
                        " · state ${guard.lastState} · err " +
                        "${guard.lastErrorCode} · events ${guard.stateChanges}",
                        color = Noir.Muted, fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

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

/** The active Concept 01 home-stage player. The former floating mini view isn't mounted. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HomePlayer(
    clip: Clip, prefs: UserPrefs, modifier: Modifier = Modifier,
    appActive: Boolean = true, startSeconds: Double = 0.0,
    playbackRate: Float = 1f, ccEnabled: Boolean = false,
    seekRequest: Pair<Int, Double>? = null,
    retry: Int = 0,
    onPosition: (Double, Double) -> Unit = { _, _ -> },
    onWatched: (Clip) -> Unit = {},
    onStatus: (String, Boolean) -> Unit,
    onAdvance: (Boolean) -> Boolean,
) {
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
    val watched by rememberUpdatedState(onWatched)
    val progress by rememberUpdatedState(onPosition)

    fun fail(reason: MiniFailure, code: Int = 0) {
        if (terminal) return
        terminal = true
        web?.evaluateJavascript("if(window.setNativePlayback)setNativePlayback($token,false);", null)
        Log.w("SreebPlayer", "home failure=$reason code=$code id=${clip.videoId} api=$apiLoaded ready=$ready")
        if (foreground && reason.skippable && advance(true)) return
        reportStatus(reason.message + " · OK to retry", true)
    }
    val eventHandler by rememberUpdatedState { eventToken: Int, event: String, value: Int ->
        if (web?.tag == eventToken && eventToken == token && !terminal) {
            Log.i("SreebPlayer", "home event=$event value=$value token=$token id=${clip.videoId}")
            when (event) {
                "api" -> apiLoaded = true
                "ready" -> {
                    ready = true
                    web?.evaluateJavascript("setPlayerOptions($token,$rate,${if (captions) 1 else 0});" +
                        "setNativePlayback($token,$foreground);", null)
                }
                "api-error" -> fail(MiniFailure.API)
                "viewport" -> fail(MiniFailure.VIEWPORT)
                "blocked" -> if (foreground) fail(MiniFailure.AUTOPLAY)
                "error" -> fail(MiniFailure.fromYouTubeCode(value), value)
                "state" -> when (value) {
                    1 -> { played = true; reportStatus("", false) }
                    3 -> if (!played) reportStatus("Buffering…", false)
                    0 -> if (played && foreground) {
                        watched(clip)
                        // End is different from a clip error: restart a one-item queue.
                        terminal = true
                        advance(false)
                    }
                }
            }
        }
    }
    val progressHandler by rememberUpdatedState { eventToken: Int, pos: Double, dur: Double ->
        if (web?.tag == eventToken && eventToken == token && played && !terminal &&
            pos.isFinite() && dur.isFinite()) progress(pos, dur)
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
                    ccEnabled = captions, initialRate = rate), "text/html", "utf-8", null)
        }
    }
    LaunchedEffect(web, token, appActive, terminal) {
        val view = web ?: return@LaunchedEffect
        if (appActive) view.onResume()
        view.evaluateJavascript("if(window.setNativePlayback)setNativePlayback($token,${appActive && !terminal});", null)
        if (!appActive) view.onPause()
    }
    LaunchedEffect(web, token, ready, captions, rate) {
        if (ready) web?.evaluateJavascript("setPlayerOptions($token,$rate,${if (captions) 1 else 0});", null)
    }
    LaunchedEffect(web, token, ready, seekRequest) {
        val target = seekRequest?.second?.takeIf { it.isFinite() && it >= 0 } ?: return@LaunchedEffect
        if (ready && !terminal) web?.evaluateJavascript("if(window.token===$token&&window.ready)player.seekTo($target,true);", null)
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
