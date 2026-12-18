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

private fun HomeState.remote(code: Int, a: HomeArgs): Boolean {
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
        onDispose { KeyBus.handler = null }
    }
    LaunchedEffect(s.interaction, s.currentFocus, s.fullscreen, s.paused, s.playerStatus, a.liveMode, s.searchMode) {
        s.awake = true
        if (!a.liveMode && !s.paused && !s.searchMode && s.playerStatus.isBlank() &&
            (s.fullscreen || s.currentFocus == "home-play" || s.currentFocus == "home-stage")) {
            delay(5000)
            s.awake = false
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
