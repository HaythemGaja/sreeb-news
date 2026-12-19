package com.mizan.sreebnews

import android.util.Log
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val Ink = Color(0xFF06101D)
private val Mint = C01.FocusRing

internal fun bloomingtonSuggestion(prefs: UserPrefs) =
    if (!prefs.placeConfirmed && prefs.country == "US" &&
        prefs.region.equals("Indiana", true) &&
        (prefs.city.equals("Indianapolis", true) || prefs.city.equals("Bloomington", true)))
        cityPresets["US"]?.firstOrNull { it.first == "Bloomington" } else null

@Composable
internal fun CinematicHome(s: HomeState, a: HomeArgs) {
    // The video is a stable sibling of the chrome. Fullscreen changes only
    // the overlay. Avoid scaling or animating alpha on a TV video surface.
    val clip = s.hero
    if (!a.liveMode && clip != null) {
        HomePlayer(clip, a.prefs, Modifier.fillMaxSize(),
            appActive = a.appActive && !s.searchMode && !s.paused,
            startSeconds = s.retryStart?.takeIf { it.first == clip.videoId }?.second ?: 0.0,
            playbackRate = s.playbackSpeed, ccEnabled = s.ccEnabled,
            seekRequest = if (s.seekClip == clip.videoId) s.seekSeq to s.seekTarget else null,
            quality = s.quality,
            onQuality = { s.actualQuality = it },
            retry = s.retry,
            onPosition = { position, duration ->
                if (!s.isScrubbing && position >= 0) s.posSec = position
                if (duration > 0) s.durSec = duration
            },
            onStarted = a.onClipStarted,
            onWatched = a.onClipWatched,
            onStatus = { status, failed ->
                s.playerStatus = status
                s.playerFailed = failed
                if (status.isEmpty()) {
                    s.failures.reset()
                    s.retryStart = null
                }
            },
            onAdvance = { s.advancePlayer(it) },
        )
    }
    val fade = animateFloatAsState(if (s.fullscreen) 0f else 1f, tween(230), label = "home")
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }) {
        if (!a.liveMode) {
            Box(Modifier.fillMaxSize()
                .background(Brush.horizontalGradient(0f to Ink, 0.26f to Ink.copy(.90f),
                    0.54f to Ink.copy(.24f), 1f to Color.Transparent))
                .background(Brush.verticalGradient(0f to Ink.copy(.92f), .28f to Color.Transparent,
                    .48f to Color.Transparent, .86f to Ink.copy(.95f), 1f to Ink)))
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp)) {
            HomeSidebar(s, a)
            HomePills(s, a)
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                HomeRail(s, a)
                HomeStage(s, a)
            }
            LiveShortcuts(s, a)
        }
    }
    if (s.fullscreen && (s.awake || s.paused || s.playerFailed)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(
                listOf(Color.Transparent, Ink.copy(.96f)))).padding(32.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    HubClock(a)
                }
                StageCaption(s, a)
                Text("◀ ▶  Seek 10s      OK  " + (if (s.playerFailed) "Retry" else if (s.paused) "Play" else "Pause") +
                    "      CH + / −  Next / Previous      Back  Home", color = Color.White, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun HomeSidebar(s: HomeState, a: HomeArgs) {
    val nav = listOf(s.homeNavFocus, s.liveNavFocus, s.recentNavFocus, s.watchedNavFocus,
        s.searchNavFocus, s.settingsNavFocus, s.placeFocus)
    val labels = listOf("Home", "Live", "Recent", "Watched", "Search", "Settings")
    val names = listOf("nav-home", "tab-live", "nav-recent", "nav-watched", "nav-search", "tab-settings")
    val active = when {
        a.liveMode -> 1
        a.category == "recent" -> 2
        a.category == "watched" -> 3
        else -> 0
    }
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(25.dp)) {
            val w = size.width
            val points = listOf(Offset(w*.8f,w*.12f), Offset(w*.2f,w*.35f),
                Offset(w*.8f,w*.62f), Offset(w*.2f,w*.88f))
            points.zipWithNext().forEachIndexed { i, (from, to) ->
                drawLine(if (i == 1) Color(0xFF36BA95) else Mint, from, to, .23f*w, StrokeCap.Round)
            }
        }
        Text("Sreeb", Modifier.padding(start = 5.dp, end = 18.dp), color = Color.White,
            fontWeight = FontWeight.ExtraBold, fontSize = 22.sp)
        labels.forEachIndexed { i, label ->
            HubButton(label, names[i], s, active == i,
                Modifier.focusRequester(nav[i]).focusProperties {
                    left = nav[(i - 1).coerceAtLeast(0)]
                    right = nav[i + 1]
                    up = nav[i]
                    down = if (a.liveMode && i == 1) s.railFocus else s.resolveCatFocus()
                }) {
                when (i) {
                    1 -> a.onToggleLive(true)
                    4 -> s.searchMode = true
                    5 -> a.onTab(Screen.SETTINGS)
                    else -> {
                        if (a.liveMode) a.onToggleLive(false)
                        a.onCategory(when (i) { 2 -> "recent"; 3 -> "watched"; else -> "all" })
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        val place = when {
            a.prefs.placeConfirmed -> a.prefs.city
            bloomingtonSuggestion(a.prefs) != null -> "Use Bloomington"
            else -> "Set location"
        }
        HubButton(place, "nav-location", s, false,
            Modifier.widthIn(max = 165.dp).focusRequester(s.placeFocus).focusProperties {
                left = s.settingsNavFocus; down = s.resolveCatFocus(); right = s.placeFocus
            }, a.onConfirmPlace)
        HubClock(a)
    }
}

@Composable
private fun HubClock(a: HomeArgs? = null) {
    val format = remember { SimpleDateFormat("h:mm a", Locale.US) }
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) {
        while (true) { now = Date(); delay(60_000L - now.time % 60_000L) }
    }
    a?.weather?.let { w ->
        Text(V128.tempBoth(w.tempC, a.prefs.weatherPrimaryF) + " " +
            Logic.weatherLabel(w.code), Modifier.padding(start = 10.dp),
            fontSize = 13.sp, color = Mint, maxLines = 1)
    }
    Text(format.format(now), Modifier.padding(start = 8.dp), fontSize = 15.sp,
        color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
}

@Composable
private fun HubButton(label: String, id: String, s: HomeState, selected: Boolean,
                      modifier: Modifier, click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(7.dp)
    Box(modifier.height(32.dp).clip(shape)
        .background(if (focused) Mint.copy(.15f) else Color.Transparent)
        .border(2.dp, if (focused) Mint else Color.Transparent, shape)
        .onFocusChanged {
            focused = it.isFocused
            if (focused) { s.currentFocus = id; Log.i("SreebNav", "focus=$id") }
        }.clickable(remember { MutableInteractionSource() }, indication = null, onClick = click)
        .padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp,
            color = if (selected) Mint else Color.White,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
        if (selected) Box(Modifier.align(Alignment.BottomCenter).height(2.dp).width(24.dp).background(Mint))
    }
}

@Composable
private fun HomePills(s: HomeState, a: HomeArgs) {
    LazyRow(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        itemsIndexed(s.visibleCats, key = { _, cat -> cat.first }) { i, (id, label) ->
            val req = s.catRequesters.getOrPut(id) { FocusRequester() }
            DisposableEffect(id) {
                s.attachedCats[id] = true
                onDispose { s.attachedCats.remove(id) }
            }
            CategoryPill(label, !a.liveMode && a.category == id, "category-$id",
                Modifier.focusRequester(req).onFocusChanged {
                    if (it.isFocused) { s.currentFocus = "category-$id"; s.lastFocusedCat = id }
                }.focusProperties {
                    up = if (a.liveMode) s.liveNavFocus else s.homeNavFocus
                    down = if (i < 3) s.resolveHeadFocus() else s.stageFocus
                    if (i == 0) left = s.homeNavFocus
                }) {
                if (a.liveMode) a.onToggleLive(false)
                a.onCategory(id)
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(5.dp)) {
        if (a.loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp),
            color = Mint, trackColor = C01.Divider)
    }
    if (a.statusMsg.isNotBlank()) Text(a.statusMsg, fontSize = 11.sp,
        color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun RailTabs(s: HomeState, a: HomeArgs, primary: String, alternate: String) {
    val second = if (a.liveMode) s.liveFavOnly else s.rightRailTab == "upnext"
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        HubButton(primary, "rail-primary", s, !second, Modifier.focusRequester(s.railFocus)
            .focusProperties { up = s.resolveCatFocus(); right = s.alternateFocus; left = s.homeNavFocus }) {
            if (a.liveMode) s.liveFavOnly = false else s.rightRailTab = "headlines"
        }
        HubButton(alternate, "rail-secondary", s, second, Modifier.focusRequester(s.alternateFocus)
            .focusProperties { up = s.resolveCatFocus(); left = s.railFocus; right = s.stageFocus }) {
            if (a.liveMode) s.liveFavOnly = true else s.rightRailTab = "upnext"
        }
    }
}

@Composable
internal fun StoryRow(h: Headline, clip: Clip?, playing: Boolean) {
    Row(Modifier.fillMaxSize().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(93.dp).height(54.dp).clip(RoundedCornerShape(6.dp)).background(Ink)) {
            val thumb = clip?.thumb?.ifBlank { "https://i.ytimg.com/vi/${clip.videoId}/hqdefault.jpg" } ?: h.thumb
            if (thumb.isNotBlank()) NetImage(thumb, Modifier.fillMaxSize()) else InitialArt(h.source, Modifier.fillMaxSize())
            if (playing) Text("▶ Playing", Modifier.align(Alignment.BottomStart).background(Ink.copy(.9f)).padding(3.dp),
                color = Mint, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f).padding(start = 9.dp)) {
            Text(h.title, color = Color.White, fontSize = 13.sp, lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(listOf(h.source, V128.publishedLabel(clip?.publishedMs ?: h.publishedMs, System.currentTimeMillis())).filter { it.isNotBlank() }.joinToString(" · "), color = if (playing) Mint else C01.TextSecondary, maxLines = 1,
                fontSize = 10.sp, lineHeight = 12.sp, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RowScope.HomeStage(s: HomeState, a: HomeArgs) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val controls = animateFloatAsState(
        if (s.awake || s.hero == null || s.playerFailed || a.liveMode) 1f else 0f,
        tween(190), label = "transport")
    Box(Modifier.weight(1f).fillMaxHeight().clip(shape)
        .border(2.dp, if (focused && s.awake) Mint else Color.Transparent, shape)
        .focusRequester(s.stageFocus).onFocusChanged {
            focused = it.isFocused
            if (focused) { s.currentFocus = "home-stage"; Log.i("SreebNav", "focus=home-stage") }
        }.focusProperties {
            up = s.resolveCatFocus(); down = s.playFocus
            left = s.resolveHeadFocus(); right = s.stageFocus
        }.clickable(remember { MutableInteractionSource() }, indication = null) {
            if (a.liveMode) s.openLiveStage() else s.retryOrExpand()
        }) {
        if (a.liveMode && a.liveController != null && !a.liveController.maximized && a.liveController.isPlaying) {
            LiveSurface(a.liveController)
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .graphicsLayer { alpha = controls.value }
            .background(Brush.verticalGradient(listOf(Color.Transparent, Ink.copy(.90f))))
            .padding(start = 12.dp, top = 24.dp, end = 12.dp, bottom = 10.dp)) {
            StageCaption(s, a)
            HomeTransport(s, a)
        }
    }
}

@Composable
private fun StageCaption(s: HomeState, a: HomeArgs) {
    val c = s.hero
    val live = a.liveController
    val label = when {
        a.liveMode -> if (live?.isPlaying == true) "● LIVE   ·   ${live.engineName}" +
            live.qualityLabel.let { if (it.isBlank()) "" else "   ·   $it" } else "LIVE TV"
        c != null -> c.sourceName + "   ·   " + Logic.categoryLabel(a.category) +
            "   ·   " + V128.publishedLabel(c.publishedMs, System.currentTimeMillis()) +
            V128.qualityLabel(s.actualQuality).let {
                if (it.isBlank()) "" else "   ·   $it" }
        else -> Logic.categoryLabel(a.category)
    }
    val title = when {
        a.liveMode -> live?.preview?.name ?: if (a.loading) "Loading channels…" else "Choose a channel"
        c != null -> c.title
        a.loading -> "Checking for new clips…"
        a.category == "watched" -> "No watched clips available"
        a.prefs.watched.isNotEmpty() -> "All caught up"
        else -> "No clips available. Try Refresh."
    }
    Text(label, color = Mint, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
    Text(title, color = Color.White, fontSize = 29.sp, lineHeight = 32.sp,
        fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 3.dp, bottom = 8.dp))
    if (!a.liveMode && c != null) {
        if (s.playerStatus.isNotBlank()) Text(s.playerStatus, color = Color.White,
            fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        HomeSeekBar(s.position, s.duration, s.scrubbing, s.scrub) { target ->
            s.seekTarget = target
            s.seekClip = c.videoId
            s.seekSeq++
        }
    }
}

@Composable
private fun HomeTransport(s: HomeState, a: HomeArgs) {
    val downTarget = if (a.liveChannels.isEmpty()) s.stageFocus else s.shortcuts.first()
    val pause = if (a.liveMode) a.liveController?.paused == true else s.paused
    fun button(id: String, req: FocusRequester, before: FocusRequester, after: FocusRequester) =
        Modifier.focusRequester(req).onFocusChanged {
            if (it.isFocused) s.currentFocus = id
        }.focusProperties {
            up = s.stageFocus; down = downTarget; left = before; right = after
        }
    Row(Modifier.fillMaxWidth().padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OverlayIconButton("⏮", focusName = "home-prev",
            modifier = button("home-prev", s.prevFocus, s.resolveHeadFocus(), s.playFocus)) {
            if (a.liveMode) a.liveController?.zap(-1, a.liveChannels) else s.heroPrev()
        }
        val action = when {
            !a.liveMode && s.hero == null -> "Refresh"
            !a.liveMode && s.playerFailed -> "Retry"
            pause || (a.liveMode && a.liveController?.isPlaying != true) -> "▶"
            else -> "Ⅱ"
        }
        OverlayIconButton(action, focusName = "home-play",
            modifier = button("home-play", s.playFocus, s.prevFocus, s.nextFocus)) {
            s.togglePlayback(a)
        }
        OverlayIconButton("⏭", focusName = "home-next",
            modifier = button("home-next", s.nextFocus, s.playFocus, if (a.liveMode) s.refreshFocus else s.ccFocus)) {
            if (a.liveMode) a.liveController?.zap(1, a.liveChannels) else s.heroAdvance()
        }
        Spacer(Modifier.weight(1f))
        if (!a.liveMode) {
            OverlayIconButton("CC", s.ccEnabled, true, "home-cc",
                button("home-cc", s.ccFocus, s.nextFocus, s.speedFocus)) {
                s.ccEnabled = !s.ccEnabled
                a.prefs.ccEnabled = s.ccEnabled
                a.onSavePrefs()
            }
            OverlayIconButton(s.speedLabel(s.playbackSpeed), focusName = "home-speed",
                modifier = button("home-speed", s.speedFocus, s.ccFocus, s.qualityFocus)) {
                s.playbackSpeed = s.speedOptions[(s.speedOptions.indexOf(s.playbackSpeed) + 1) % s.speedOptions.size]
                a.prefs.playbackSpeed = s.playbackSpeed
                a.onSavePrefs()
            }
        }
        if (!a.liveMode) {
            val qLabel = V128.qualityLabel(s.actualQuality)
                .ifBlank { V128.qualityLabel(s.quality) }
            OverlayIconButton(qLabel, focusName = "home-quality",
                modifier = button("home-quality", s.qualityFocus, s.speedFocus, s.refreshFocus)) {
                val codes = V128.qualityOptions.map { it.first }
                s.quality = codes[(codes.indexOf(s.quality) + 1) % codes.size]
                s.actualQuality = ""
            }
        }
        OverlayIconButton("⟳", focusName = "home-refresh",
            modifier = button("home-refresh", s.refreshFocus,
                if (a.liveMode) s.nextFocus else s.qualityFocus, s.fullscreenFocus)) { a.onRefresh() }
        OverlayIconButton("⛶", focusName = "home-fullscreen",
            modifier = button("home-fullscreen", s.fullscreenFocus, s.refreshFocus, s.fullscreenFocus)) {
            if (a.liveMode) s.openLiveStage() else s.retryOrExpand()
        }
    }
}

@Composable
private fun LiveShortcuts(s: HomeState, a: HomeArgs) {
    val channels = a.liveChannels.take(s.shortcuts.size)
    Box(Modifier.fillMaxWidth().padding(top = 7.dp).height(1.dp).background(Color(0x55AFC7D9)))
    Row(Modifier.fillMaxWidth().height(49.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Live channels", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        if (channels.isEmpty()) Text(
            if (a.loading) "Loading channels…" else "No channels available. Try Refresh.",
            color = C01.TextSecondary, fontSize = 13.sp)
        channels.forEachIndexed { i, ch ->
            val id = "shortcut-$i"
            FeedCard(Modifier.weight(1f).height(35.dp).background(Color(0xB2203040), RoundedCornerShape(10.dp))
                .focusRequester(s.shortcuts[i]).focusProperties {
                    up = s.playFocus; down = s.shortcuts[i]
                    left = s.shortcuts[(i - 1).coerceAtLeast(0)]
                    right = s.shortcuts[(i + 1).coerceAtMost(channels.lastIndex)]
                }, active = a.liveMode && ch.name == a.liveController?.preview?.name,
                focusName = id, onFocus = { if (it) s.currentFocus = id },
                onClick = { a.onTune(ch); s.pendingFocus = s.stageFocus }) {
                Row(Modifier.fillMaxSize().padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("●", color = Color(0xFFFF5961), fontSize = 11.sp)
                    Text(ch.name, Modifier.padding(start = 7.dp), color = Color.White,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, fontSize = 13.sp,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
