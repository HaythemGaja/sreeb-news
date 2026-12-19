package com.mizan.sreebnews

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

/**
 * Live TV the Fanous way, on its own screen (v1.8 order; v1.6/v1.7
 * embedded it in the crowded one screen).
 * Fanous .141 contract: categories + channel list (number/logo/name)
 * + preview pane; preview starts on OK, never on focus; second OK on
 * the previewing channel goes full screen; browsing never stops the
 * preview; Up/Down zaps full-screen; MENU favorites; clean info
 * overlay auto-hides; Back: full screen -> Live screen -> Home.
 *
 * Engine = Fanous's: libVLC 3.6.5 primary (VlcLive.java method:
 * --network-caching=800, surface attach/detach, error failover),
 * ExoPlayer fallback if VLC cannot start or errors through every
 * alternate stream. One engine instance serves preview and full
 * screen, so audio never double-plays.
 */
class LiveController(private val ctx: Context) {
    var preview by mutableStateOf<LiveChannel?>(null)
    var lastChannel by mutableStateOf<LiveChannel?>(null)
    var focusedChannel by mutableStateOf<LiveChannel?>(null)
    var urlMemory: (String) -> String? = { null }
    var onUrlWorked: (String, String) -> Unit = { _, _ -> }
    private var activeUrls: List<String> = emptyList()
    var maximized by mutableStateOf(false)
    var showOverlay by mutableStateOf(true)
    var engineName by mutableStateOf("none")
    var qualityLabel by mutableStateOf("")
    var isPlaying by mutableStateOf(false)
    private var attempt: Logic.LiveAttempt? = null
    private var generation = 0L
    private var timeout: Runnable? = null
    private var ready = false
    private var vlc: LibVLC? = null
    private var vlcPlayer: MediaPlayer? = null
    private var vlcActive by mutableStateOf(false)
    private var exo by mutableStateOf<ExoPlayer?>(null)
    private var surface: SurfaceView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    var onErrorMessage: (String) -> Unit = {}
    /** v1.11: called when a channel exhausts streams+engines; screen zaps next. */
    var onChannelFailed: (LiveChannel) -> Unit = {}
    /** v1.11 one-audio: called when live starts audible playback. */
    var onPlayStart: () -> Unit = {}
    var onUserTune: () -> Unit = {}
    var paused by mutableStateOf(false)
    var muted by mutableStateOf(false)
    var volume by mutableIntStateOf(100)

    private fun ensureVlc(): Boolean {
        if (vlcPlayer != null) {
            vlcActive = true
            return true
        }
        return try {
            val engine = LibVLC(ctx.applicationContext,
                arrayListOf("--network-caching=800"))
            val mp = MediaPlayer(engine)
            vlc = engine; vlcPlayer = mp; vlcActive = true; engineName = "libVLC"
            Log.i("SreebLive", "libVLC engine started")
            true
        } catch (t: Throwable) {
            Log.w("SreebLive", "libVLC unavailable: ${t.message}")
            vlcActive = false
            false
        }
    }

    private fun ensureExo(): ExoPlayer {
        exo?.let {
            engineName = "ExoPlayer"
            return it
        }
        val p = ExoPlayer.Builder(ctx).build().apply { playWhenReady = true }
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && p.currentMediaItem?.mediaId == generation.toString()) {
                    reportReady(generation, Logic.LiveEngine.EXO)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (p.currentMediaItem?.mediaId == generation.toString()) {
                    onStreamError(generation, Logic.LiveEngine.EXO)
                }
            }
        })
        exo = p; engineName = "ExoPlayer"
        Log.i("SreebLive", "ExoPlayer fallback engine started")
        return p
    }

    /** Actual reported stream resolution/bitrate; blank if unknown. */
    fun refreshQuality() {
        qualityLabel = runCatching {
            val exoSize = exo?.videoSize
            if (exoSize != null && exoSize.width > 0)
                V128.liveQualityLabel(exoSize.width, exoSize.height)
            else {
                val media = vlcPlayer?.media
                val track = if (media == null) null else
                    (0 until media.trackCount).firstNotNullOfOrNull {
                        media.getTrack(it) as?
                            org.videolan.libvlc.interfaces.IMedia.VideoTrack
                    }
                if (track == null) "" else V128.liveQualityLabel(
                    track.width, track.height,
                    if (track.bitrate > 0) track.bitrate / 1000 else 0)
            }
        }.getOrDefault("")
    }

    fun updateSurfaceSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        try {
            vlcPlayer?.let { mp ->
                mp.vlcVout.setWindowSize(w, h)
                mp.aspectRatio = null
                mp.scale = 0f
            }
        } catch (_: Throwable) { }
    }

    fun attachSurface(view: SurfaceView) {
        if (!view.holder.surface.isValid) return
        if (surface === view) return
        try { vlcPlayer?.vlcVout?.detachViews() } catch (_: Throwable) { }
        surface = view
        try {
            vlcPlayer?.let { mp ->
                mp.vlcVout.setVideoView(view)
                mp.vlcVout.attachViews()
                if (view.width > 0 && view.height > 0) {
                    mp.vlcVout.setWindowSize(view.width, view.height)
                    mp.aspectRatio = null
                    mp.scale = 0f
                }
            }
        } catch (_: Throwable) { }
    }

    fun detachSurface(view: SurfaceView? = null) {
        if (view != null && surface !== view) return
        try { vlcPlayer?.vlcVout?.detachViews() } catch (_: Throwable) { }
        surface = null
    }

    fun play(ch: LiveChannel, afterFailure: Boolean = false) {
        if (!afterFailure) onUserTune()
        val prev = preview
        if (prev != null && prev.normalizedName != ch.normalizedName) {
            lastChannel = prev
        }
        preview = ch
        activeUrls = Logic.orderedLiveUrls(ch.urls.filter { Logic.isHttpResource(it) }, urlMemory(ch.normalizedName))
        if (activeUrls.isEmpty()) {
            stop()
            mainHandler.post { if (preview == ch && !isPlaying) onChannelFailed(ch) }
            return
        }
        paused = false
        onPlayStart()
        startAttempt(Logic.LiveAttempt(Logic.LiveEngine.VLC, 0))
    }

    private fun cancelTimeout() {
        timeout?.let(mainHandler::removeCallbacks)
        timeout = null
    }

    private fun startAttempt(next: Logic.LiveAttempt) {
        val url = activeUrls.getOrNull(next.urlIndex) ?: return
        cancelTimeout()
        val id = ++generation
        attempt = next
        ready = false
        isPlaying = true
        Log.i("SreebLive", "tune ${preview?.name} attempt=${next.engine}/${next.urlIndex}")
        timeout = Runnable { onStreamError(id, next.engine) }.also { mainHandler.postDelayed(it, 15_000) }
        try {
            when (next.engine) {
                Logic.LiveEngine.VLC -> {
                    exo?.stop()
                    if (!ensureVlc()) {
                        startAttempt(Logic.LiveAttempt(Logic.LiveEngine.EXO, 0))
                        return
                    }
                    val mp = requireNotNull(vlcPlayer)
                    // v1.27 ANR fix: assigning new media stops the old
                    // stream natively; explicit mp.stop() here blocked
                    // the main thread for seconds on zap (input-dispatch
                    // ANRs on the owner's TV).
                    mp.setEventListener { event ->
                        when (event.type) {
                            MediaPlayer.Event.Playing -> mainHandler.post { reportReady(id, next.engine) }
                            MediaPlayer.Event.EncounteredError, MediaPlayer.Event.EndReached ->
                                mainHandler.post { onStreamError(id, next.engine) }
                        }
                    }
                    val media = Media(vlc, Uri.parse(url))
                    try { mp.media = media } finally { media.release() }
                    mp.volume = if (muted) 0 else volume
                    surface?.let { updateSurfaceSize(it.width, it.height) }
                    mp.play()
                    engineName = "libVLC"
                }
                Logic.LiveEngine.EXO -> {
                    releaseVlc()
                    val p = ensureExo()
                    p.volume = if (muted) 0f else volume / 100f
                    p.setMediaItem(MediaItem.Builder().setUri(url).setMediaId(id.toString()).build())
                    p.prepare(); p.play()
                }
            }
        } catch (t: Exception) {
            Log.w("SreebLive", "engine startup failed: ${t.javaClass.simpleName}")
            mainHandler.post { onStreamError(id, next.engine) }
        }
    }

    private fun reportReady(id: Long, engine: Logic.LiveEngine) {
        if (id != generation || !isPlaying || attempt?.engine != engine || ready) return
        ready = true
        cancelTimeout()
        val channel = preview ?: return
        activeUrls.getOrNull(attempt?.urlIndex ?: -1)?.let { url ->
            onUrlWorked(channel.normalizedName, url)
        }
    }

    fun togglePause() {
        val ch = preview ?: return
        if (!isPlaying) { play(ch); return }
        paused = !paused
        if (paused) cancelTimeout() else if (!ready) {
            val current = attempt ?: return
            val id = generation
            timeout = Runnable { onStreamError(id, current.engine) }.also { mainHandler.postDelayed(it, 15_000) }
        }
        if (vlcActive) {
            try { if (paused) vlcPlayer?.pause() else vlcPlayer?.play() } catch (_: Exception) { }
        } else {
            if (paused) exo?.pause() else exo?.play()
        }
        showOverlay = true
    }

    fun applyVolume(v: Int) {
        volume = v.coerceIn(0, 100)
        if (volume > 0) muted = false
        try { vlcPlayer?.volume = if (muted) 0 else volume } catch (_: Throwable) { }
        try { exo?.volume = if (muted) 0f else volume / 100f } catch (_: Throwable) { }
        showOverlay = true
    }

    fun toggleMute() {
        muted = !muted
        try { vlcPlayer?.volume = if (muted) 0 else volume } catch (_: Exception) { }
        try { exo?.volume = if (muted) 0f else volume / 100f } catch (_: Exception) { }
        showOverlay = true
    }

    private fun onStreamError(id: Long, engine: Logic.LiveEngine) {
        val current = attempt ?: return
        if (!isPlaying || id != generation || current.engine != engine) return
        val channel = preview ?: return
        val next = Logic.nextLiveAttempt(current, activeUrls.size)
        Log.w("SreebLive", "failed ${channel.name} attempt=$current next=$next")
        if (paused) {
            stop()
        } else if (next != null) {
            onErrorMessage(if (next.engine != engine) "Trying alternate player…" else "Trying alternate feed…")
            startAttempt(next)
        } else {
            stop()
            onChannelFailed(channel)
        }
    }

    fun toggleLast() {
        val target = lastChannel ?: run {
            Toast.makeText(ctx, "No previous channel yet",
                Toast.LENGTH_SHORT).show()
            return
        }
        focusedChannel = target
        Toast.makeText(ctx, "Last channel · ${target.name}", Toast.LENGTH_SHORT).show()
        showOverlay = true
        play(target)
    }

    private var pendingZap: Runnable? = null
    fun zap(delta: Int, list: List<LiveChannel>) {
        if (list.isEmpty()) return
        val curName = preview?.normalizedName ?: ""
        val cur = list.indexOfFirst { it.normalizedName == curName }
        val nextIdx = Logic.zapStep(list.size, cur, delta)
        if (nextIdx < 0) return
        val next = list[nextIdx]
        focusedChannel = next
        showOverlay = true
        // v1.27 ANR fix: coalesce rapid zaps — update selection now,
        // start the stream once the remote settles (250ms), so holding
        // CH+/- cannot stack synchronous libVLC tunes on the main thread.
        pendingZap?.let(mainHandler::removeCallbacks)
        preview = next
        pendingZap = Runnable { play(next) }.also { mainHandler.postDelayed(it, 250) }
    }

    private fun releaseVlc() {
        vlcActive = false
        val mp = vlcPlayer; val engine = vlc
        vlcPlayer = null; vlc = null
        detachSurface()
        // v1.27 ANR fix: libVLC stop/release can block for seconds;
        // never on the main thread.
        if (mp != null || engine != null) Thread {
            try { mp?.setEventListener(null); mp?.stop() } catch (_: Throwable) { }
            try { mp?.release() } catch (_: Throwable) { }
            try { engine?.release() } catch (_: Throwable) { }
        }.start()
    }

    /** Stop playback but keep the preview selection: leaving the
     *  Live screen must never leave live audio over Home (the hero
     *  preview is muted; double audio is the failure to avoid).
     *  Returning to Live, OK on the channel resumes it. */
    fun stop() {
        ++generation
        pendingZap?.let(mainHandler::removeCallbacks); pendingZap = null
        cancelTimeout()
        attempt = null
        ready = false
        isPlaying = false
        try { vlcPlayer?.stop() } catch (_: Throwable) { }
        try { exo?.stop() } catch (_: Throwable) { }
        if (preview != null)
            Log.i("SreebLive", "stopped ${preview?.name} (left Live screen)")
    }

    fun release() {
        stop()
        releaseVlc()
        try { exo?.release() } catch (_: Throwable) { }
        exo = null
    }

    val exoPlayer: ExoPlayer? get() = exo
    val usingVlc: Boolean get() = vlcActive
}

@Composable
fun LiveSurface(controller: LiveController) {
    if (controller.usingVlc || controller.exoPlayer == null) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                SurfaceView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    isFocusable = false
                    addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                        controller.updateSurfaceSize(right - left, bottom - top)
                    }
                    holder.addCallback(object : android.view.SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                            controller.attachSurface(this@apply)
                            controller.updateSurfaceSize(width, height)
                        }
                        override fun surfaceChanged(
                            holder: android.view.SurfaceHolder,
                            format: Int,
                            width: Int,
                            height: Int,
                        ) {
                            controller.updateSurfaceSize(width, height)
                        }
                        override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                            controller.detachSurface(this@apply)
                        }
                    })
                    if (holder.surface.isValid) controller.attachSurface(this)
                }
            },
            update = { view ->
                if (view.holder.surface.isValid) controller.attachSurface(view)
            },
            onRelease = { view -> controller.detachSurface(view) },
        )
    } else {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                PlayerView(context).apply {
                    player = controller.exoPlayer
                    useController = false
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
            },
            update = { it.player = controller.exoPlayer },
            onRelease = { it.player = null },
        )
    }
}

/**
 * v1.8 separate Live screen at Fanous proportions. Full-screen is
 * rendered by [LiveFullscreen] when controller.maximized; Back
 * un-maximizes first, then returns Home. */
@Composable
fun LiveScreen(
    channels: List<LiveChannel>, prefs: UserPrefs, loading: Boolean,
    controller: LiveController, onPrefsChanged: () -> Unit,
    weather: Repository.Weather?, onTab: (Screen) -> Unit,
    onBackHome: () -> Unit,
) {
    val ctx = LocalContext.current
    var favBump by remember { mutableIntStateOf(0) }
    // v1.9: grouping + name normalization off Main, precomputed
    // maps for rows. v1.8 normalized names (5 Regex compiles each)
    // per row per recomposition + indexOfFirst O(n^2) in
    // composition -> tab-to-Live ANR.
    var groups by remember {
        mutableStateOf<List<Pair<String, List<LiveChannel>>>>(emptyList()) }
    var normByName by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var numberByName by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    LaunchedEffect(channels, favBump) {
        val computed = withContext(Dispatchers.Default) {
            val t0 = System.currentTimeMillis()
            val g = Logic.liveGroups(channels, prefs)
            val norms = channels.associate {
                it.name to Logic.normalizeLiveName(it.name) }
            val numbers = channels.withIndex().associate { (i, ch) ->
                ch.name to i + 1 }
            Perf.log("live-groups", System.currentTimeMillis() - t0,
                "channels=${channels.size} groups=${g.size}")
            Triple(g, norms, numbers)
        }
        groups = computed.first
        normByName = computed.second
        numberByName = computed.third
    }
    var groupIdx by remember { mutableIntStateOf(0) }
    LaunchedEffect(groups.size) {
        if (groups.isNotEmpty() && groupIdx >= groups.size) groupIdx = 0
    }
    val groupChannels = groups.getOrNull(groupIdx)?.second ?: channels

    fun toggleFavorite(ch: LiveChannel?) {
        if (ch == null) return
        val key = Logic.normalizeLiveName(ch.name)
        if (key in prefs.favLive) {
            prefs.favLive.remove(key)
            Toast.makeText(ctx, "Removed ${ch.name} from Favorites",
                Toast.LENGTH_SHORT).show()
        } else {
            prefs.favLive.add(key)
            Toast.makeText(ctx, "★ ${ch.name} in Favorites",
                Toast.LENGTH_SHORT).show()
        }
        favBump++
        onPrefsChanged()
    }
    val toggleState by rememberUpdatedState(::toggleFavorite)
    val groupState by rememberUpdatedState(groupChannels)
    val backState by rememberUpdatedState(onBackHome)
    val tabFocus = remember { TopTabFocus() }
    val groupRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val attachedGroups = remember { mutableStateMapOf<Int, Boolean>() }
    var focusedGroupIdx by remember { mutableIntStateOf(0) }
    val channelRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val attachedChannels = remember { mutableStateMapOf<String, Boolean>() }
    var focusedChannelKey by remember { mutableStateOf<String?>(null) }

    fun channelKey(idx: Int, ch: LiveChannel) = "${idx}_${ch.name}"

    fun resolveGroupFocus(): FocusRequester {
        if (attachedGroups[focusedGroupIdx] == true)
            return groupRequesters[focusedGroupIdx] ?: FocusRequester.Default
        if (attachedGroups[groupIdx] == true)
            return groupRequesters[groupIdx] ?: FocusRequester.Default
        val firstIdx = groups.indices.firstOrNull { attachedGroups[it] == true }
            ?: return FocusRequester.Default
        return groupRequesters[firstIdx] ?: FocusRequester.Default
    }

    fun resolveChannelFocus(): FocusRequester {
        focusedChannelKey?.let { k ->
            if (attachedChannels[k] == true)
                return channelRequesters[k] ?: FocusRequester.Default
        }
        // Restore the channel focus left on (tab switch / return
        // from full-screen), then the previewing channel, then first.
        controller.focusedChannel?.let { fc ->
            val idx = groupChannels.indexOfFirst { it.name == fc.name }
            if (idx >= 0) {
                val k = channelKey(idx, groupChannels[idx])
                if (attachedChannels[k] == true)
                    return channelRequesters[k] ?: FocusRequester.Default
            }
        }
        val previewNorm = controller.preview?.let { normByName[it.name] }
        if (previewNorm != null) {
            val idx = groupChannels.indexOfFirst { normByName[it.name] == previewNorm }
            if (idx >= 0) {
                val k = channelKey(idx, groupChannels[idx])
                if (attachedChannels[k] == true)
                    return channelRequesters[k] ?: FocusRequester.Default
            }
        }
        for (i in groupChannels.indices) {
            val k = channelKey(i, groupChannels[i])
            if (attachedChannels[k] == true)
                return channelRequesters[k] ?: FocusRequester.Default
        }
        return FocusRequester.Default
    }

    // Fanous opens Live with focus on the channels column (or Live tab if empty).
    var liveFocusSeen by remember { mutableStateOf(false) }
    LaunchedEffect(channels.isNotEmpty(), groups.isNotEmpty()) {
        // Fanous: initial focus = channels column; retry until the
        // lazy rows attach, never steal once user has moved.
        repeat(8) {
            if (liveFocusSeen) return@LaunchedEffect
            delay(120)
            try {
                if (channels.isNotEmpty()) resolveChannelFocus().requestFocus()
                else tabFocus.live.requestFocus()
            } catch (_: Exception) { }
        }
    }
    DisposableEffect(Unit) {
        KeyBus.handler = { code ->
            if (code == KeyEvent.KEYCODE_BACK) {
                when {
                    controller.maximized && controller.showOverlay ->
                        controller.showOverlay = false
                    controller.maximized -> {
                        controller.maximized = false
                        controller.showOverlay = true
                    }
                    else -> backState()
                }
                true
            } else false
        }
        onDispose { KeyBus.handler = null }
    }

    val liveFail = remember { Logic.FailTracker() }
    DisposableEffect(Unit) {
        controller.urlMemory = { key -> prefs.liveUrlMemory[key] }
        controller.onUrlWorked = { key, url ->
            if (prefs.liveUrlMemory[key] != url) {
                prefs.liveUrlMemory[key] = url
                onPrefsChanged()
            }
        }
        controller.onErrorMessage = { msg ->
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
        controller.onChannelFailed = { failedCh ->
            val list = groupState
            val cur = list.indexOfFirst {
                Logic.normalizeLiveName(it.name) ==
                    Logic.normalizeLiveName(failedCh.name) }
            val nextIdx = liveFail.nextAfterFailure(
                list.map { Logic.normalizeLiveName(it.name) },
                cur, Logic.normalizeLiveName(failedCh.name), -1)
            if (nextIdx < 0) {
                controller.stop()
                Toast.makeText(ctx,
                    "No live channels playable right now", Toast.LENGTH_LONG).show()
            } else {
                val next = list[nextIdx]
                controller.focusedChannel = next
                controller.showOverlay = true
                controller.play(next, afterFailure = true)
            }
        }
        KeyBus.liveHandler = { code ->
            // Fanous LiveRemote: bare picture arrows zap/change, OK/INFO
            // raise transport, Back dismisses transport first; with
            // transport up, arrows walk its pills (focus handles).
            when (code) {
                KeyEvent.KEYCODE_MENU -> {
                    toggleState(if (controller.maximized) controller.preview
                        else controller.focusedChannel); true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    controller.applyVolume(controller.volume + 10); true }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    controller.applyVolume(controller.volume - 10); true }
                KeyEvent.KEYCODE_VOLUME_MUTE -> {
                    controller.toggleMute(); true }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (controller.preview != null) controller.togglePause(); true }
                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    controller.zap(1, groupState); true }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    controller.zap(-1, groupState); true }
                KeyEvent.KEYCODE_DPAD_UP ->
                    if (controller.maximized && !controller.showOverlay) {
                        controller.zap(-1, groupState); true
                    } else false
                KeyEvent.KEYCODE_DPAD_DOWN ->
                    if (controller.maximized && !controller.showOverlay) {
                        controller.zap(1, groupState); true
                    } else false
                KeyEvent.KEYCODE_DPAD_LEFT ->
                    if (controller.maximized && !controller.showOverlay) {
                        controller.zap(-1, groupState); true
                    } else false
                KeyEvent.KEYCODE_DPAD_RIGHT ->
                    if (controller.maximized && !controller.showOverlay) {
                        controller.zap(1, groupState); true
                    } else false
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_INFO ->
                    if (controller.maximized && !controller.showOverlay) {
                        controller.showOverlay = true; true
                    } else false
                else -> false
            }
        }
        onDispose { KeyBus.liveHandler = null }
    }

    if (controller.maximized) {
        LiveFullscreen(groupChannels, prefs, controller, onChannels = { controller.maximized = false; controller.showOverlay = true }, onToggleFavorite = { toggleFavorite(controller.preview) })
        return
    }
    Column(Modifier.fillMaxSize().background(Noir.Ink)
        .padding(horizontal = Noir.Margin, vertical = 10.dp)) {
        TopBar(prefs, weather)
        Spacer(Modifier.height(6.dp))
        TopTabs(Screen.LIVE, tabFocus = tabFocus,
            downTarget = {
                if (channels.isNotEmpty()) resolveChannelFocus()
                else resolveGroupFocus()
            },
            onTab = onTab)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeading("Live now")
            Spacer(Modifier.width(14.dp))
            Text("◀ categories · ▲▼ channels · ▶ preview/full screen · OK same · MENU ★ · Back = Home",
                color = Noir.Muted, fontSize = 13.sp)
            if (controller.engineName != "none") {
                Spacer(Modifier.width(10.dp))
                Text(controller.engineName, color = Noir.Caption,
                    fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        when {
            channels.isEmpty() && loading -> Text("Loading live channels…",
                color = Noir.Muted, fontSize = 15.sp,
                modifier = Modifier.weight(1f))
            channels.isEmpty() -> Text(
                "No live channels for " +
                    "${Countries.byCode(prefs.country).nameEn} right now — " +
                    "Refresh to retry.",
                color = Noir.Muted, fontSize = 15.sp,
                modifier = Modifier.weight(1f))
            else -> Row(Modifier.fillMaxWidth().weight(1f)) {
                // Categories
                LazyColumn(Modifier.width(184.dp).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(groups) { idx, (name, list) ->
                        val req = groupRequesters.getOrPut(idx) { FocusRequester() }
                        DisposableEffect(idx) {
                            attachedGroups[idx] = true
                            onDispose { attachedGroups.remove(idx) }
                        }
                        LiveRow(
                            modifier = Modifier
                                .focusRequester(req)
                                .focusProperties {
                                    if (idx == 0) up = tabFocus.live
                                    if (idx == groups.lastIndex) down = req
                                    left = req
                                    right = resolveChannelFocus()
                                },
                            focusName = "live-group-$idx",
                            title = name,
                            subtitle = "${list.size} channels",
                            selected = idx == groupIdx,
                            onFocus = {
                                focusedGroupIdx = idx
                                liveFocusSeen = true
                            },
                        ) { groupIdx = idx }
                    }
                }
                Spacer(Modifier.width(12.dp))
                // Channels
                LazyColumn(Modifier.width(336.dp).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(groupChannels) { idx, ch ->
                        val previewNorm = controller.preview?.let {
                            normByName[it.name] }
                        val isPreview = previewNorm != null &&
                            previewNorm == normByName[ch.name]
                        val number = numberByName[ch.name] ?: 0
                        val rowKey = channelKey(idx, ch)
                        val req = channelRequesters.getOrPut(rowKey) { FocusRequester() }
                        DisposableEffect(rowKey) {
                            attachedChannels[rowKey] = true
                            onDispose { attachedChannels.remove(rowKey) }
                        }
                        LiveChannelRow(
                            modifier = Modifier
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown &&
                                        ev.key == Key.DirectionRight) {
                                        if (isPreview && controller.isPlaying) {
                                            controller.maximized = true
                                            controller.showOverlay = true
                                        } else controller.play(ch)
                                        true
                                    } else false
                                }
                                .focusRequester(req)
                                .focusProperties {
                                    if (idx == 0) up = tabFocus.live
                                    if (idx == groupChannels.lastIndex) down = req
                                    left = resolveGroupFocus()
                                    right = req
                                },
                            focusName = "live-channel-$idx",
                            number = number, channel = ch,
                            playing = isPreview,
                            favorite = (normByName[ch.name] ?: "") in
                                prefs.favLive,
                            onFocus = {
                                controller.focusedChannel = ch
                                focusedChannelKey = rowKey
                                liveFocusSeen = true
                            },
                        ) {
                            if (isPreview && controller.isPlaying) {
                                controller.maximized = true
                                controller.showOverlay = true
                            } else controller.play(ch)
                        }
                    }
                }
                Spacer(Modifier.width(14.dp))
                // Preview pane
                Column(Modifier.weight(1f)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        .border(2.dp, Noir.Gold,
                            RoundedCornerShape(Noir.CardRadius + 3.dp))
                        .padding(4.dp)
                        .clip(RoundedCornerShape(Noir.CardRadius))
                        .background(Color.Black),
                        contentAlignment = Alignment.Center) {
                        if (controller.preview != null)
                            LiveSurface(controller)
                        else Text("OK on a channel to preview",
                            color = Noir.Muted, fontSize = 16.sp)
                    }
                    controller.preview?.let { ch ->
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ChannelLogo(ch.name, ch.logo,
                                Modifier.size(44.dp))
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(ch.name, fontFamily = Noir.Serif,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Noir.Ivory, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text(Logic.livePreviewHint(ch.name,
                                    controller.focusedChannel?.name,
                                    controller.isPlaying),
                                    color = Noir.GoldLight, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Full-screen live excursion; Back returns to the Live screen.
 *  v1.11 Fanous LiveControls transport: bottom scrim deepening to
 *  the edge, logo + gold caption + serif title, Now/Next lines,
 *  pill row Prev / Pause / Next / ★ Favorite / Channels / Mute with
 *  gold double-frame focus, auto-hide while playing (stays while
 *  paused). No EPG in free sources: Now = this channel live,
 *  Next = zap-next channel, labeled as such. */
@Composable
fun LiveFullscreen(
    channels: List<LiveChannel>, prefs: UserPrefs,
    controller: LiveController,
    onChannels: () -> Unit = {},
    onToggleFavorite: () -> Unit = {},
    favoriteRevision: Int = 0,
) {
    LaunchedEffect(controller.maximized, controller.preview,
        controller.showOverlay, controller.paused) {
        if (controller.maximized && controller.showOverlay && !controller.paused) {
            delay(4500); controller.showOverlay = false
        }
    }
    val transportFocus = remember {
        Logic.liveTransport.associateWith { FocusRequester() } }
    val pauseFocus = transportFocus.getValue("live-pause")
    fun pill(id: String): Modifier = Modifier
        .focusRequester(transportFocus.getValue(id))
        .focusProperties {
            left = transportFocus.getValue(Logic.transportNeighbor(id, -1))
            right = transportFocus.getValue(Logic.transportNeighbor(id, 1))
            up = transportFocus.getValue(id)
            down = transportFocus.getValue(id)
        }
    LaunchedEffect(controller.showOverlay) {
        if (controller.showOverlay) {
            // Initial transport focus = Pause, retried until attached.
            repeat(4) {
                delay(80)
                try { pauseFocus.requestFocus() } catch (_: Exception) { }
            }
        } else Log.i("SreebNav", "focus=live-bare")
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        LiveSurface(controller)
        if (controller.showOverlay) {
            controller.preview?.let { ch ->
                val number = remember(channels, ch.name) {
                    val target = Logic.normalizeLiveName(ch.name)
                    channels.indexOfFirst {
                        Logic.normalizeLiveName(it.name) == target
                    } + 1
                }
                val nextCh = remember(channels, ch.name) {
                    val target = Logic.normalizeLiveName(ch.name)
                    val cur = channels.indexOfFirst {
                        Logic.normalizeLiveName(it.name) == target }
                    channels.getOrNull(Logic.zapStep(channels.size, cur, 1))
                }
                val isFav = remember(ch.name, favoriteRevision) {
                    Logic.normalizeLiveName(ch.name) in prefs.favLive
                }
                Column(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth().zIndex(10f)
                        .background(Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xF20E0C0B))))
                        .padding(horizontal = Noir.Margin, vertical = 20.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChannelLogo(ch.name, ch.logo, Modifier.size(56.dp),
                            initialSize = 24.sp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("● LIVE  ·  CH $number" +
                                (if (controller.paused) "  ·  ❚❚ Paused" else "") +
                                (if (controller.muted) "  ·  Muted"
                                else "  ·  Vol ${controller.volume}"),
                                color = Noir.GoldLight, fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 2.sp)
                            Text(ch.name, fontFamily = Noir.Serif, fontSize = 28.sp,
                                fontWeight = FontWeight.SemiBold, color = Noir.Ivory,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Now: ${ch.name} live" +
                                controller.qualityLabel.let {
                                    if (it.isBlank()) "" else "   ·   $it" } +
                                (nextCh?.let { "   ·   Next channel: ${it.name}" } ?: ""),
                                color = Noir.IvorySoft, fontSize = 14.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FanousButton("⏮ Prev", compact = true,
                            focusName = "live-prev",
                            modifier = pill("live-prev")) {
                            controller.zap(-1, channels) }
                        FanousButton(
                            if (controller.paused || !controller.isPlaying) "▶ Play" else "❚❚ Pause",
                            primary = true, compact = true,
                            focusName = "live-pause",
                            modifier = pill("live-pause")) {
                            controller.togglePause() }
                        FanousButton("Next ⏭", compact = true,
                            focusName = "live-next",
                            modifier = pill("live-next")) {
                            controller.zap(1, channels) }
                        FanousButton("↶ Last", compact = true,
                            focusName = "live-last",
                            modifier = pill("live-last")) {
                            controller.toggleLast() }
                        FanousButton(if (isFav) "★ Favorited" else "☆ Favorite",
                            compact = true, focusName = "live-favorite",
                            modifier = pill("live-favorite")) { onToggleFavorite() }
                        FanousButton("Channels", compact = true,
                            focusName = "live-channels",
                            modifier = pill("live-channels")) { onChannels() }
                        FanousButton(if (controller.muted) "Unmute" else "Mute",
                            compact = true, focusName = "live-mute",
                            modifier = pill("live-mute")) { controller.toggleMute() }
                    }
                    Text("Arrows walk controls · OK press · Back hides controls · " +
                        "bare picture: Up/Down/Left/Right zap · MENU ★",
                        color = Noir.Muted, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun LiveRow(
    modifier: Modifier = Modifier,
    title: String, subtitle: String, selected: Boolean,
    onFocus: () -> Unit = {}, focusName: String = "",
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Noir.ButtonRadius)
    Column(
        modifier.fillMaxWidth()
            .fanousFocus(focused, Noir.ButtonRadius)
            .frostSurface(
                radius = Noir.ButtonRadius,
                focused = focused,
                baseColor = when {
                    selected -> Noir.Gold.copy(alpha = 0.20f)
                    else -> Noir.GlassSmoke
                },
            )
            .border(1.dp, when {
                selected -> Noir.Gold
                else -> Color.Transparent
            }, shape)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    onFocus()
                    if (focusName.isNotBlank())
                        Log.i("SreebNav", "focus=$focusName")
                }
            }
            .clickable(interactionSource = remember { MutableInteractionSource() },
                indication = null) { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(title, color = if (focused || selected) Noir.GoldLight
            else Noir.Ivory,
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        Text(subtitle, color = Noir.Muted, fontSize = 12.sp)
    }
}

@Composable
private fun LiveChannelRow(
    modifier: Modifier = Modifier,
    number: Int, channel: LiveChannel, playing: Boolean, favorite: Boolean,
    onFocus: () -> Unit, focusName: String = "", onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Noir.ButtonRadius)
    Row(
        modifier.fillMaxWidth()
            .fanousFocus(focused, Noir.ButtonRadius)
            .frostSurface(
                radius = Noir.ButtonRadius,
                focused = focused,
                baseColor = when {
                    playing -> Noir.Gold.copy(alpha = 0.20f)
                    else -> Noir.GlassSmoke
                },
            )
            .border(1.dp, when {
                playing -> Noir.Gold
                else -> Color.Transparent
            }, shape)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    onFocus()
                    if (focusName.isNotBlank())
                        Log.i("SreebNav", "focus=$focusName")
                }
            }
            .clickable(interactionSource = remember { MutableInteractionSource() },
                indication = null) { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$number", color = Noir.Caption, fontSize = 12.sp,
            modifier = Modifier.width(28.dp))
        ChannelLogo(channel.name, channel.logo, Modifier.size(40.dp),
            initialSize = 18.sp)
        Spacer(Modifier.width(10.dp))
        Text(channel.name, color = Noir.Ivory, fontSize = 16.sp,
            fontWeight = if (playing) FontWeight.SemiBold
                else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f))
        if (favorite) Text("★", color = Noir.Gold, fontSize = 14.sp)
        if (playing) {
            Spacer(Modifier.width(6.dp))
            Text("▶ Playing", color = Noir.GoldLight, fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(6.dp))
            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp))
                .background(Color(0xFFFF5A6E)))
        }
    }
}
