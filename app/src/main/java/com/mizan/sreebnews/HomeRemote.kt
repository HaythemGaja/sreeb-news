package com.mizan.sreebnews

import android.util.Log
import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.delay

private fun HomeState.seek(seconds: Double) {
    val id = hero?.videoId ?: return
    seekTarget = Logic.seekTarget(posSec, durSec, seconds)
    posSec = seekTarget
    seekClip = id
    seekSeq++
}

internal fun HomeState.togglePlayback(a: HomeArgs) {
    when {
        a.liveMode -> if (a.liveController?.isPlaying == true) a.liveController.togglePause() else openLiveStage()
        hero == null || playerFailed -> retryOrExpand()
        else -> paused = !paused
    }
}

private fun HomeState.clipRemote(code: Int, a: HomeArgs): Boolean {
    when (code) {
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> heroAdvance()
        KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> heroPrev()
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seek(10.0)
        KeyEvent.KEYCODE_MEDIA_REWIND -> seek(-10.0)
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (KeyBus.repeatCount == 0) togglePlayback(a)
        KeyEvent.KEYCODE_MEDIA_PLAY -> paused = false
        KeyEvent.KEYCODE_MEDIA_PAUSE -> paused = true
        else -> {
            if (!fullscreen) return false
            when (code) {
                KeyEvent.KEYCODE_BACK -> fullscreen = false
                KeyEvent.KEYCODE_DPAD_RIGHT -> seek(10.0)
                KeyEvent.KEYCODE_DPAD_LEFT -> seek(-10.0)
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
                    if (KeyBus.repeatCount == 0) togglePlayback(a)
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_INFO -> Unit
                else -> return false
            }
        }
    }
    return true
}

private fun HomeState.liveRemote(code: Int, a: HomeArgs): Boolean {
    val c = a.liveController ?: return false
    val channels = displayedLiveChannels.ifEmpty { a.liveChannels }
    when {
        code == KeyEvent.KEYCODE_CHANNEL_UP -> c.zap(1, channels)
        code == KeyEvent.KEYCODE_CHANNEL_DOWN -> c.zap(-1, channels)
        code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> c.togglePause()
        code == KeyEvent.KEYCODE_BACK && c.maximized -> {
            if (c.showOverlay) c.showOverlay = false
            else { c.maximized = false; pendingFocus = stageFocus }
        }
        c.maximized && !c.showOverlay -> when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT -> c.zap(-1, channels)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> c.zap(1, channels)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO -> c.showOverlay = true
            else -> return false
        }
        c.maximized -> return false
        code == KeyEvent.KEYCODE_DPAD_RIGHT && currentFocus.startsWith("live-ch-") -> {
            c.focusedChannel?.let { if (it != c.preview || !c.isPlaying) a.onTune(it) }
            pendingFocus = stageFocus
        }
        code == KeyEvent.KEYCODE_DPAD_RIGHT && currentFocus == "home-stage" -> openLiveStage()
        code == KeyEvent.KEYCODE_BACK -> {
            a.onToggleLive(false)
            pendingFocus = homeNavFocus
        }
        else -> return false
    }
    return true
}

private fun HomeState.focusFor(id: String): FocusRequester = when (id) {
    "home-stage" -> stageFocus
    "home-prev" -> prevFocus
    "home-next" -> nextFocus
    "home-cc" -> ccFocus
    "home-speed" -> speedFocus
    "home-quality" -> qualityFocus
    "home-refresh" -> refreshFocus
    "home-fullscreen" -> fullscreenFocus
    "nav-home" -> homeNavFocus
    "tab-live" -> liveNavFocus
    "nav-recent" -> recentNavFocus
    "nav-watched" -> watchedNavFocus
    "nav-search" -> searchNavFocus
    "tab-settings" -> settingsNavFocus
    "nav-location" -> placeFocus
    "rail-primary" -> railFocus
    "rail-secondary" -> alternateFocus
    else -> when {
        id.startsWith("category-") ->
            catRequesters[id.removePrefix("category-")] ?: playFocus
        id.startsWith("headline-") ->
            headRequesters[id.removePrefix("headline-").toIntOrNull() ?: 0]
                ?: resolveHeadFocus()
        else -> playFocus
    }
}

private fun HomeState.remote(code: Int, a: HomeArgs): Boolean {
    // v1.29: long-press Up anywhere on Home = fullscreen. First press is
    // consumed (no focus jump); short press replays on release as normal Up.
    if (code == KeyEvent.KEYCODE_DPAD_UP && !searchMode && !fullscreen &&
        !(a.liveMode && a.liveController?.maximized == true)) {
        if (KeyBus.repeatCount == 0) { upPressActive = true; upHoldTriggered = false }
        if (upPressActive && !upHoldTriggered &&
            V129.longUpDue(KeyBus.eventTimeMs - KeyBus.downTimeMs)) {
            upHoldTriggered = true
            wake()
            if (a.liveMode) openLiveStage() else fullscreen = true
            Log.i("SreebNav", "long Up fullscreen live=${a.liveMode}")
        }
        return true
    }
    // v1.29: exit idle fullscreen ONLY by Back; other keys operate inside.
    if (idleFullscreen && code == KeyEvent.KEYCODE_BACK) {
        idleFullscreen = false
        if (a.liveMode) {
            a.liveController?.maximized = false
            a.liveController?.showOverlay = true
            pendingFocus = stageFocus
        } else {
            fullscreen = false
            pendingFocus = preIdleFocus ?: playFocus
        }
        preIdleFocus = null
        wake()
        Log.i("SreebNav", "idle fullscreen exit")
        return true
    }
    if (searchMode) {
        if (code != KeyEvent.KEYCODE_BACK) return false
        searchMode = false
        pendingFocus = searchNavFocus
        return true
    }
    wake()
    if (a.liveMode) return liveRemote(code, a)
    if (clipRemote(code, a)) return true
    if (code == KeyEvent.KEYCODE_INFO && currentFocus.startsWith("headline-")) {
        focusedHeadline?.let(a.onHeadlineInfo)
        return true
    }
    if (code == KeyEvent.KEYCODE_BACK && Logic.backConsumed(Screen.HOME, currentFocus, false)) {
        pendingFocus = playFocus
        return true
    }
    return false
}

@Composable
internal fun HomeRemote(s: HomeState, a: HomeArgs) {
    val latest by rememberUpdatedState(a)
    DisposableEffect(s) {
        KeyBus.handler = { s.remote(it, latest) }
        KeyBus.keyUpHandler = { code, _ ->
            if (code == KeyEvent.KEYCODE_DPAD_UP && s.upPressActive) {
                val replay = !s.upHoldTriggered
                s.upPressActive = false; s.upHoldTriggered = false
                if (replay) KeyBus.replayKey?.invoke(code)
                true
            } else false
        }
        onDispose { KeyBus.handler = null; KeyBus.keyUpHandler = null }
    }
    LaunchedEffect(s.interaction, s.currentFocus, s.fullscreen, s.paused, s.playerStatus, a.liveMode, s.searchMode) {
        s.awake = true
        if (!a.liveMode && !s.paused && !s.searchMode && s.playerStatus.isBlank() &&
            (s.fullscreen || s.currentFocus == "home-play" || s.currentFocus == "home-stage")) {
            delay(5000)
            s.awake = false
        }
    }
    // v1.28: idle -> fullscreen while watching Home/Live only.
    // Settings/Search/setup/sign-in are other screens/modes, excluded.
    LaunchedEffect(s, a.prefs.idleFullscreenSec) {
        if (KeyBus.lastInputMs == 0L) KeyBus.lastInputMs = System.currentTimeMillis()
        while (true) {
            delay(1000)
            val args = latest
            val live = args.liveController
            if (args.liveMode && live?.isPlaying == true) live.refreshQuality()
            val eligible = args.appActive && !s.searchMode && !s.idleFullscreen &&
                if (args.liveMode) live?.isPlaying == true && !live.maximized &&
                    !live.paused
                else s.hero != null && !s.fullscreen && !s.paused && !s.playerFailed
            if (V128.idleDue(KeyBus.lastInputMs, System.currentTimeMillis(),
                    args.prefs.idleFullscreenSec, eligible)) {
                s.preIdleFocus = s.focusFor(s.currentFocus)
                s.idleFullscreen = true
                if (args.liveMode) {
                    live?.maximized = true
                    live?.showOverlay = false
                } else s.fullscreen = true
                Log.i("SreebNav", "idle fullscreen enter live=${args.liveMode}")
            }
        }
    }
    LaunchedEffect(s.pendingFocus, s.searchMode, a.liveMode) {
        val target: FocusRequester = s.pendingFocus ?: return@LaunchedEffect
        if (!s.searchMode) {
            withFrameNanos { }
            runCatching { target.requestFocus() }
                .onFailure { Log.w("SreebNav", "Focus target unavailable") }
            s.pendingFocus = null
        }
    }
}
