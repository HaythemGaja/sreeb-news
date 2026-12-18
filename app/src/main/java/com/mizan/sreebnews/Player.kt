package com.mizan.sreebnews

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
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
import kotlinx.coroutines.delay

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
private fun safeYtId(id: String): String =
    id.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }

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
    var clipStartMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var activePlayMs by remember { mutableLongStateOf((startSeconds * 1000).toLong().coerceAtLeast(0L)) }
    var segmentStartMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var seekVersion by remember { mutableIntStateOf(0) }
    val webRef = remember { mutableStateOf<WebView?>(null) }
    val loadedIdRef = remember { mutableStateOf<String?>(null) }
    val clip = queue.getOrNull(index)
    val variant = prefs.playerVariant
    val guard = remember { Logic.FailTracker() }
    var stopped by remember { mutableStateOf(false) }
    var positionSec by remember { mutableDoubleStateOf(startSeconds) }
    var skippedNote by remember { mutableStateOf("") }
    var longPressFired by remember { mutableStateOf(false) }
    var diagTick by remember { mutableIntStateOf(0) }

    fun elapsedSec() = (System.currentTimeMillis() - clipStartMs) / 1000

    fun advance(finished: Boolean, markWatched: Boolean = true) {
        val c = queue.getOrNull(index) ?: return
        // Errored clips are never marked watched (v1.3 Player A race
        // marked all 60 watched without playing any of them).
        if (markWatched) onWatched(c, elapsedSec(), finished)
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
        durationSec = 0.0
        val now = System.currentTimeMillis()
        clipStartMs = now; activePlayMs = 0L; segmentStartMs = now
    }

    fun seekBy(deltaSec: Double) {
        val target = Logic.seekTarget(positionSec, durationSec, deltaSec)
        positionSec = target
        activePlayMs = (target * 1000).toLong().coerceAtLeast(0L)
        segmentStartMs = System.currentTimeMillis()
        seekVersion++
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
        val now = System.currentTimeMillis()
        clipStartMs = now; activePlayMs = 0L; segmentStartMs = now
    }

    fun onPlayerError(code: Int) {
        val c = queue.getOrNull(index)
        // v1.11: fail -> next automatically. Never marked watched.
        // Bound: stops only when every distinct queue clip has failed
        // since the last successful play (FailTracker).
        val nextIdx = guard.nextAfterFailure(
            queue.map { it.videoId }, index, c?.videoId ?: "", code)
        Log.w("SreebPlayer",
            "error code=$code variant=$variant videoId=${c?.videoId} " +
                "index=$index failed=${guard.failedCount} next=$nextIdx")
        diagTick++
        if (nextIdx < 0) {
            stopped = true; showOverlay = true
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
        durationSec = 0.0
        val now = System.currentTimeMillis()
        clipStartMs = now; activePlayMs = 0L; segmentStartMs = now
    }

    // Bridge callbacks always act on the current clip.
    val advanceState by rememberUpdatedState(::advance)
    val errorState by rememberUpdatedState(::onPlayerError)

    DisposableEffect(Unit) {
        val activity = ctx as? android.app.Activity
        activity?.window?.addFlags(
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Log.i("SreebNav", "focus=newscast")
        KeyBus.handler = { code ->
            val repeat = KeyBus.repeatCount
            when (code) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    when {
                        stopped -> { stopped = false; guard.reset(); advance(false, markWatched = false) }
                        repeat == 0 -> { longPressFired = false; seekBy(10.0) }
                        repeat >= 6 && !longPressFired -> {
                            longPressFired = true; advance(false) // long press = next clip
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    when {
                        repeat == 0 -> { longPressFired = false; seekBy(-10.0) }
                        repeat >= 6 && !longPressFired -> {
                            longPressFired = true; previous()
                        }
                    }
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
                // Back shrinks to the mini player (keeps playing, sound on).
                KeyEvent.KEYCODE_BACK -> { onExit(index, positionSec); true }
                else -> false
            }
        }
        onDispose {
            KeyBus.handler = null
            activity?.window?.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(appActive) {
        val w = webRef.value ?: return@LaunchedEffect
        if (!appActive) {
            w.evaluateJavascript("if(window.player&&player.pauseVideo)player.pauseVideo();", null)
            w.onPause()
        } else {
            w.onResume()
            if (!paused) {
                w.evaluateJavascript("if(window.player&&player.playVideo)player.playVideo();", null)
            }
        }
    }

    LaunchedEffect(index, showOverlay, paused) {
        // v1.6: our overlay stays 8s (v1.5 test: YouTube's own chrome
        // was what he saw; ours had already auto-hidden).
        if (showOverlay && !paused) { delay(8000); showOverlay = false }
    }
    LaunchedEffect(index, paused) {
        if (paused) {
            activePlayMs += (System.currentTimeMillis() - segmentStartMs).coerceAtLeast(0L)
        } else {
            segmentStartMs = System.currentTimeMillis()
        }
    }
    // Backup ended-timer from the player's own duration (feeds carry none;
    // some TV WebViews drop the ENDED state). Tracks active (unpaused) time.
    LaunchedEffect(index, durationSec, paused, seekVersion) {
        if (durationSec > 5 && !paused) {
            val elapsed = activePlayMs + (System.currentTimeMillis() - segmentStartMs).coerceAtLeast(0L)
            val waitMs = ((durationSec + 4) * 1000).toLong() - elapsed
            if (waitMs > 0) delay(waitMs)
            if (!paused) advance(true)
        }
    }
    LaunchedEffect(index, paused, stopped) {
        if (!paused && !stopped) {
            delay(90_000)
            if (durationSec == 0.0 && !paused && !stopped) {
                Log.w("SreebPlayer", "dead clip timeout videoId=" +
                    "${queue.getOrNull(index)?.videoId} variant=$variant")
                onPlayerError(-1)
            }
        }
    }

    // Clip change on the SAME WebView/surface: loadVideoById, no recreate.
    LaunchedEffect(clip?.videoId) {
        val w = webRef.value ?: return@LaunchedEffect
        val id = clip?.videoId?.let(::safeYtId) ?: return@LaunchedEffect
        if (id == loadedIdRef.value) return@LaunchedEffect
        loadedIdRef.value = id
        w.evaluateJavascript(
            "if(window.player&&player.loadVideoById){player.loadVideoById('$id');}" +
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
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.loadsImagesAutomatically = true
                        settings.mixedContentMode =
                            WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(false)
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(
                                view: WebView?, url: String?,
                            ) {
                                view?.evaluateJavascript(
                                    "if(window.player&&player.playVideo)" +
                                        "player.playVideo();", null)
                            }
                        }
                        webChromeClient = FullscreenChromeClient(this)
                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onEnded() {
                                Log.i("SreebPlayer", "ended index=$index")
                                post { advanceState(true, true) }
                            }
                            @JavascriptInterface
                            fun onError(code: Int) { post { errorState(code) } }
                            @JavascriptInterface
                            fun onState(state: Int) {
                                Log.i("SreebPlayer", "state=$state " +
                                    "variant=$variant index=$index")
                                post {
                                    guard.onState(state)
                                    diagTick++
                                }
                            }
                            @JavascriptInterface
                            fun onDuration(d: Double) {
                                post { if (d > 0) durationSec = d }
                            }
                            @JavascriptInterface
                            fun onPosition(pos: Double, dur: Double) {
                                post {
                                    if (pos >= 0) positionSec = pos
                                    if (dur > 0) durationSec = dur
                                }
                            }
                        }, "Android")
                        val host = if (variant == 0)
                            "https://www.youtube.com"
                        else "https://www.youtube-nocookie.com"
                        loadedIdRef.value = safeYtId(clip.videoId)
                        loadDataWithBaseURL(
                            host, embedHtml(clip.videoId, host, muted = true, unmuteOnPlay = true, startSeconds = if (index == startIndex) startSeconds else 0.0),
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
                    webRef.value?.evaluateJavascript("if(window.player&&player.stopVideo)player.stopVideo();", null)
                    webRef.value?.stopLoading(); webRef.value?.loadUrl("about:blank")
                    webRef.value?.destroy()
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
                        "Every clip in this queue failed to play (player error " +
                            "${guard.lastErrorCode}, Player " +
                            "${if (variant == 0) "A" else "B"}). " +
                            "Right = try next clip · Back = mini player. " +
                            "Settings → Newscast player switches player.",
                        color = Noir.GoldLight, fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 8.dp))
                    Text("Left/Right seek 10s · hold = prev/next clip · OK pause · " +
                        "Back = mini player · Player ${if (variant == 0) "A" else "B"}" +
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

fun embedHtml(videoId: String, host: String, muted: Boolean = false, startSeconds: Double = 0.0, unmuteOnPlay: Boolean = false, ccEnabled: Boolean = false): String {
    val safeId = safeYtId(videoId)
    return """
<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="preconnect" href="https://www.youtube.com">
<link rel="preconnect" href="https://www.youtube-nocookie.com">
<link rel="preconnect" href="https://i.ytimg.com">
<link rel="preconnect" href="https://s.ytimg.com">
<style>html,body{margin:0;padding:0;background:#000;height:100%;overflow:hidden}
#p{position:absolute;top:0;left:0;width:100%;height:100%}
iframe{width:100%;height:100%;border:0}</style>
<script src="https://www.youtube.com/iframe_api"></script></head>
<body><div id="p"></div><script>
var player; window.wantSound=${if (unmuteOnPlay) 1 else 0}; window.wantCc=${if (ccEnabled) 1 else 0};
function onYouTubeIframeAPIReady(){
  player = new YT.Player('p',{
    host:'$host',
    width:'100%', height:'100%',
    videoId: window.pendingId || '$safeId',
    playerVars:{autoplay:1,mute:${if (muted) 1 else 0},controls:0,rel:0,playsinline:1,fs:1,start:${startSeconds.toInt()},
      cc_load_policy:${if (ccEnabled) 1 else 0},modestbranding:1,iv_load_policy:3},
    events:{
      onReady:function(e){ ${if (muted) "e.target.mute();" else "e.target.unMute();e.target.setVolume(100);"} var cur=e.target.getVideoData?e.target.getVideoData().video_id:''; if(window.pendingId && window.pendingId!==cur){ e.target.loadVideoById(window.pendingId); } else { e.target.playVideo(); }
        setInterval(function(){ try{ Android.onDuration(player.getDuration()||0); if(Android.onPosition)Android.onPosition(player.getCurrentTime()||0,player.getDuration()||0); }catch(x){} },1000); },
      onStateChange:function(e){ Android.onState(e.data); if(e.data===1){ if(window.wantSound){ try{player.unMute();player.setVolume(100);}catch(x){} } if(window.desiredRate){ try{player.setPlaybackRate(window.desiredRate);}catch(x){} } try{ if(window.wantCc){player.loadModule('captions');}else{player.unloadModule('captions');} }catch(x){} } if(e.data===0){ Android.onEnded(); } },
      onError:function(e){ Android.onError(e.data); }
    }});
}
</script></body></html>
""".trimIndent()
}

/**
 * v1.6 Fanous-highlight hero preview: the current queue clip playing
 * MUTED in the hero card (official embed, Player B host by default).
 * Muted because autoplay-with-sound in a hero is unreliable and a
 * home screen must not blare; OK on the hero opens the full-screen
 * newscast with sound at this clip. Errors/ended advance the hero
 * rotation via [onAdvance] — never mark watched from a preview.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HomePlayer(clip: Clip, prefs: UserPrefs, modifier: Modifier = Modifier,
                appActive: Boolean = true, queueSize: Int = 1,
                muted: Boolean = false,
                playbackRate: Float = 1f,
                ccEnabled: Boolean = false,
                seekRequest: Pair<Int, Double>? = null,
                onPosition: (Double, Double) -> Unit = { _, _ -> },
                onWatched: (Clip) -> Unit = {},
                onAdvance: () -> Unit) {
    val webRef = remember { mutableStateOf<WebView?>(null) }
    val loadedIdRef = remember { mutableStateOf<String?>(null) }
    val advanceState by rememberUpdatedState(onAdvance)
    val watchedState by rememberUpdatedState(onWatched)
    val positionState by rememberUpdatedState(onPosition)
    val currentClip by rememberUpdatedState(clip)
    val variant = prefs.playerVariant
    // v1.11 fail -> next: advance on every preview error, bounded by
    // queue size consecutive failures (whole queue failed = stop).
    var heroFails by remember { mutableIntStateOf(0) }
    val hasStartedState = remember { mutableStateOf(false) }
    LaunchedEffect(appActive) {
        val w = webRef.value ?: return@LaunchedEffect
        if (!appActive) w.onPause() else w.onResume()
    }
    Box(modifier.background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                val container = FrameLayout(context)
                val web = WebView(context).apply {
                    webRef.value = this
                    // Use window's default hardware rendering without forcing a second WebView layer.
                    setBackgroundColor(AndroidColor.BLACK)
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability =
                        ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.loadsImagesAutomatically = true
                    settings.mixedContentMode =
                        WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.setSupportZoom(false)
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    webViewClient = WebViewClient()
                    webChromeClient = FullscreenChromeClient(this)
                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun onEnded() {
                            post {
                                watchedState(currentClip)
                                advanceState()
                            }
                        }
                        @JavascriptInterface
                        fun onError(code: Int) {
                            post {
                                heroFails++
                                val stop = heroFails >= queueSize.coerceAtLeast(1)
                                Log.w("SreebPlayer",
                                    "hero preview error code=$code " +
                                        "variant=$variant fails=$heroFails stop=$stop")
                                if (!stop) advanceState()
                            }
                        }
                        @JavascriptInterface
                        fun onState(state: Int) {
                            Log.i("SreebPlayer",
                                "hero state=$state variant=$variant")
                            if (state == 1 || state == 3) {
                                post {
                                    hasStartedState.value = true
                                    if (state == 1) heroFails = 0
                                }
                            }
                        }
                        @JavascriptInterface
                        fun onDuration(d: Double) { }
                        @JavascriptInterface
                        fun onPosition(pos: Double, dur: Double) {
                            post { positionState(pos, dur) }
                        }
                    }, "Android")
                    val host = if (variant == 0)
                        "https://www.youtube.com"
                    else "https://www.youtube-nocookie.com"
                    loadedIdRef.value = safeYtId(clip.videoId)
                    loadDataWithBaseURL(host,
                        embedHtml(clip.videoId, host, muted = muted, unmuteOnPlay = !muted, ccEnabled = ccEnabled),
                        "text/html", "utf-8", null)
                    onResume()
                }
                container.addView(web, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT))
                (web.webChromeClient as? FullscreenChromeClient)
                    ?.container = container
                Log.i("SreebPlayer", "hero preview start variant=$variant " +
                    "videoId=${clip.videoId}")
                container
            },
            onRelease = {
                webRef.value?.evaluateJavascript("if(window.player&&player.stopVideo)player.stopVideo();", null)
                webRef.value?.stopLoading(); webRef.value?.loadUrl("about:blank")
                webRef.value?.destroy()
                Log.i("SreebPlayer", "hero embed destroyed (single-player)")
                webRef.value = null
            },
        )
    }
    LaunchedEffect(clip.videoId) {
        val w = webRef.value ?: return@LaunchedEffect
        val id = safeYtId(clip.videoId)
        if (id == loadedIdRef.value) return@LaunchedEffect
        loadedIdRef.value = id
        val muteCmd = if (muted) "player.mute();" else "player.unMute();player.setVolume(100);"
        w.evaluateJavascript(
            "if(window.player&&player.loadVideoById){" +
                muteCmd + "player.loadVideoById('$id');}" +
                "else{window.pendingId='$id';}", null)
    }
    // Sync closed captions (CC) show/hide into the YouTube iframe player.
    LaunchedEffect(ccEnabled, clip.videoId) {
        val w = webRef.value ?: return@LaunchedEffect
        val flag = if (ccEnabled) 1 else 0
        val ccCmd = if (ccEnabled) "player.loadModule('captions');" else "player.unloadModule('captions');"
        w.evaluateJavascript(
            "window.wantCc=$flag;if(window.player){try{$ccCmd}catch(x){}}",
            null,
        )
    }
    // Sync playback speed into the YouTube iframe player.
    LaunchedEffect(playbackRate, clip.videoId) {
        val w = webRef.value ?: return@LaunchedEffect
        w.evaluateJavascript(
            "window.desiredRate=$playbackRate;if(window.player&&player.setPlaybackRate){try{player.setPlaybackRate($playbackRate);}catch(x){}}",
            null,
        )
    }
    // Seek request from the interactive progress bar.
    LaunchedEffect(seekRequest) {
        val req = seekRequest ?: return@LaunchedEffect
        val w = webRef.value ?: return@LaunchedEffect
        val target = req.second.coerceAtLeast(0.0)
        w.evaluateJavascript(
            "if(window.player&&player.seekTo){try{player.seekTo($target,true);}catch(x){}}",
            null,
        )
    }
    // If a clip fails to start playing/buffering within 12s, move to the next clip.
    LaunchedEffect(clip.videoId) {
        hasStartedState.value = false
        delay(12_000)
        if (!hasStartedState.value && appActive) {
            heroFails++
            val stop = heroFails >= queueSize.coerceAtLeast(1)
            Log.w("SreebPlayer",
                "hero stall timeout videoId=${clip.videoId} fails=$heroFails stop=$stop")
            if (!stop) advanceState()
        }
    }
    // Continuous hero: advance on ENDED (bridge) — but a very long
    // clip must not pin the highlight forever; cap preview at 240s.
    LaunchedEffect(clip.videoId) {
        delay(240_000)
        Log.i("SreebPlayer", "hero preview cap advance " +
            "videoId=${clip.videoId}")
        advanceState()
    }
}

/**
 * v1.11 mini player: current clip WITH SOUND in a corner card,
 * auto-plays next continuously (same category queue), browsing
 * Home/Live/Settings does not stop it. MENU toggles control focus:
 * Left/Right seek 10s (hold = prev/next), OK pause, Up expand
 * full-screen, Back release controls, Down close mini. Clicking the
 * card expands. One-audio rule is enforced by the parent (starting
 * live pauses mini; starting mini stops live; hero preview muted).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MiniPlayer(
    queue: List<Clip>, index: Int, prefs: UserPrefs, category: String,
    appActive: Boolean = true, startSeconds: Double = 0.0,
    controlsActive: Boolean,
    onIndexChange: (Int) -> Unit,
    onExpand: (Int, Double) -> Unit,
    onClose: () -> Unit,
    onWatched: (Clip, Long, Boolean) -> Unit,
    onNeedMore: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    val clip = queue.getOrNull(index) ?: return
    var paused by remember { mutableStateOf(false) }
    var positionSec by remember { mutableDoubleStateOf(startSeconds) }
    var durationSec by remember { mutableDoubleStateOf(0.0) }
    var skippedNote by remember { mutableStateOf("") }
    var longPressFired by remember { mutableStateOf(false) }
    val webRef = remember { mutableStateOf<WebView?>(null) }
    val loadedIdRef = remember { mutableStateOf<String?>(null) }
    val guard = remember { Logic.FailTracker() }
    val variant = prefs.playerVariant
    var clipStartMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var miniPlaying by remember { mutableStateOf(false) }
    var lastPosLogSec by remember { mutableDoubleStateOf(-1.0) }

    fun jumpTo(nextIdx: Int) {
        if (nextIdx < 0 || queue.isEmpty()) return
        onIndexChange(nextIdx)
        paused = false; positionSec = 0.0; durationSec = 0.0; miniPlaying = false
        clipStartMs = System.currentTimeMillis()
    }
    fun advance(finished: Boolean, markWatched: Boolean = true) {
        val c = queue.getOrNull(index) ?: return
        if (markWatched) onWatched(c,
            (System.currentTimeMillis() - clipStartMs) / 1000, finished)
        if (index + 2 >= queue.size) onNeedMore()
        skippedNote = ""
        jumpTo(if (index + 1 < queue.size) index + 1 else 0)
    }
    fun seekBy(delta: Double) {
        val target = Logic.seekTarget(positionSec, durationSec, delta)
        positionSec = target
        webRef.value?.evaluateJavascript(
            "if(window.player&&player.seekTo)player.seekTo($target,true);", null)
    }
    fun onError(code: Int) {
        val nextIdx = guard.nextAfterFailure(queue.map { it.videoId },
            index, clip.videoId, code)
        Log.w("SreebPlayer", "mini error code=$code videoId=${clip.videoId} next=$nextIdx")
        if (nextIdx < 0) { skippedNote = "No playable clips — closing mini"; onClose() }
        else { skippedNote = "Skipped a clip that would not play"; jumpTo(nextIdx) }
    }
    val advanceState by rememberUpdatedState(::advance)
    val errorState by rememberUpdatedState(::onError)

    DisposableEffect(controlsActive) {
        if (controlsActive) {
            Log.i("SreebNav", "focus=mini-controls")
            KeyBus.miniHandler = { code ->
                val repeat = KeyBus.repeatCount
                when (code) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (repeat == 0) { longPressFired = false; seekBy(10.0) }
                        else if (repeat >= 6 && !longPressFired) {
                            longPressFired = true; advance(false)
                        }; true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (repeat == 0) { longPressFired = false; seekBy(-10.0) }
                        else if (repeat >= 6 && !longPressFired) {
                            longPressFired = true
                            jumpTo(Logic.zapStep(queue.size, index, -1).coerceAtLeast(0))
                        }; true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (repeat == 0) {
                            paused = !paused
                            webRef.value?.evaluateJavascript(
                                if (paused) "if(window.player&&player.pauseVideo)player.pauseVideo()"
                                else "if(window.player&&player.playVideo)player.playVideo()", null)
                        }; true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> { onExpand(index, positionSec); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { onClose(); true }
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU -> {
                        KeyBus.miniControlsOff?.invoke(); true
                    }
                    else -> false
                }
            }
        }
        onDispose { if (controlsActive) KeyBus.miniHandler = null }
    }
    LaunchedEffect(appActive) {
        val w = webRef.value ?: return@LaunchedEffect
        if (!appActive) {
            w.evaluateJavascript("if(window.player&&player.pauseVideo)player.pauseVideo();", null)
            w.onPause()
        } else {
            w.onResume()
            if (!paused) w.evaluateJavascript(
                "if(window.player&&player.playVideo)player.playVideo();", null)
        }
    }
    LaunchedEffect(clip.videoId) {
        val w = webRef.value ?: return@LaunchedEffect
        val id = safeYtId(clip.videoId)
        if (id == loadedIdRef.value) return@LaunchedEffect
        loadedIdRef.value = id
        w.evaluateJavascript(
            "if(window.player&&player.loadVideoById){player.mute();player.loadVideoById('$id');}" +
                "else{window.pendingId='$id';}", null)
    }
    // v1.13 fail->next fuse: no PLAYING state within 20s (e.g.
    // unmuted-autoplay block, dead embed) = failed clip, move next.
    // Never sit black. Bound via FailTracker in onError.
    LaunchedEffect(clip.videoId, paused) {
        if (!paused) {
            delay(20_000)
            if (!miniPlaying && !paused) {
                Log.w("SreebPlayer", "mini no-playing fuse videoId=${clip.videoId}")
                errorState(-2)
            }
        }
    }

    Column(modifier.width(380.dp)
        .border(2.dp, Noir.Gold, RoundedCornerShape(Noir.CardRadius + 3.dp))
        .padding(4.dp)
        .clip(RoundedCornerShape(Noir.CardRadius))
        .background(Noir.Panel)
        .clickable { onExpand(index, positionSec) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    val container = FrameLayout(context)
                    val web = WebView(context).apply {
                        webRef.value = this
                        setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        setBackgroundColor(AndroidColor.BLACK)
                        isFocusable = false
                        isFocusableInTouchMode = false
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.loadsImagesAutomatically = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(false)
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        webViewClient = WebViewClient()
                        webChromeClient = FullscreenChromeClient(this)
                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onEnded() { post { advanceState(true, true) } }
                            @JavascriptInterface
                            fun onError(code: Int) { post { errorState(code) } }
                            @JavascriptInterface
                            fun onState(state: Int) {
                                Log.i("SreebPlayer", "mini state=$state index=$index")
                                post {
                                    guard.onState(state)
                                    if (state == 1) miniPlaying = true
                                }
                            }
                            @JavascriptInterface
                            fun onDuration(d: Double) { post { if (d > 0) durationSec = d } }
                            @JavascriptInterface
                            fun onPosition(pos: Double, dur: Double) {
                                post {
                                    if (pos >= 0) positionSec = pos
                                    if (dur > 0) durationSec = dur
                                    if (pos - lastPosLogSec >= 10.0) {
                                        lastPosLogSec = pos
                                        Log.i("SreebPlayer", "mini pos=" +
                                            "${Logic.formatClock(pos)}/" +
                                            Logic.formatClock(dur) + " index=$index")
                                    }
                                }
                            }
                        }, "Android")
                        val host = if (variant == 0) "https://www.youtube.com"
                            else "https://www.youtube-nocookie.com"
                        loadedIdRef.value = safeYtId(clip.videoId)
                        loadDataWithBaseURL(host,
                            embedHtml(clip.videoId, host, muted = true,
                                unmuteOnPlay = true,
                                startSeconds = startSeconds),
                            "text/html", "utf-8", null)
                        onResume()
                    }
                    container.addView(web, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT))
                    (web.webChromeClient as? FullscreenChromeClient)?.container = container
                    Log.i("SreebPlayer", "mini start videoId=${clip.videoId} " +
                        "category=$category index=$index")
                    container
                },
                onRelease = {
                    webRef.value?.evaluateJavascript("if(window.player&&player.stopVideo)player.stopVideo();", null)
                    webRef.value?.stopLoading(); webRef.value?.loadUrl("about:blank")
                    webRef.value?.destroy()
                    webRef.value = null
                },
            )
            Text("▶ PLAYING · ${Logic.categoryLabel(category).uppercase()} ∞",
                color = Noir.GoldLight, fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp,
                modifier = Modifier.align(Alignment.TopStart)
                    .background(Color(0xCC0E0C0B))
                    .padding(horizontal = 8.dp, vertical = 3.dp))
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(clip.title, color = Noir.Ivory, fontSize = 14.sp, lineHeight = 17.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${Logic.formatClock(positionSec)} / ${Logic.formatClock(durationSec)}" +
                    if (paused) "  ❚❚" else "",
                    color = Noir.Muted, fontSize = 12.sp)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f).height(3.dp)
                    .clip(RoundedCornerShape(2.dp)).background(Color(0xFF4D4753))) {
                    val frac = if (durationSec > 0)
                        (positionSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f
                    Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(Noir.Gold))
                }
            }
            Text(if (skippedNote.isNotBlank()) skippedNote
                else if (controlsActive)
                    "◀▶ seek · hold prev/next · OK pause · ▲ full · ▼ close · Back release"
                else "MENU = mini controls · OK on card = full screen",
                color = if (controlsActive) Noir.GoldLight else Noir.Caption,
                fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
