package com.mizan.sreebnews

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.Window
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Player/setup screens register a key handler; Activity dispatches to it. */
object KeyBus {
    var handler: ((Int) -> Boolean)? = null
    /** Live section keys (MENU/zap) while on the one home screen. */
    var liveHandler: ((Int) -> Boolean)? = null
    /** v1.11 mini-player controls, active only in mini control mode. */
    /** Repeat count of the current ACTION_DOWN (long-press detection). */
    var repeatCount: Int = 0
    /** Last remote press, for the Fanous hero-turn pause. */
    var lastInputMs: Long = 0L
}

/** Only application-context preference writes should outlive the Activity. */
object AppScope {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val prefsWriteLock = Mutex()
    val saveGeneration = java.util.concurrent.atomic.AtomicLong()
}

class MainActivity : ComponentActivity() {
    private var appActive by mutableStateOf(true)
    private val handledKeys = mutableSetOf<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val base = window.callback
        window.callback = object : Window.Callback by base {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_UP && handledKeys.remove(event.keyCode)) return true
                if (event.action == KeyEvent.ACTION_DOWN && handleRemoteKey(event)) {
                    handledKeys.add(event.keyCode)
                    return true
                }
                return base.dispatchKeyEvent(event)
            }
        }
        setContent { SreebApp(appActive) }
    }

    override fun onStart() {
        super.onStart()
        appActive = true
    }

    override fun onStop() {
        handledKeys.clear()
        appActive = false
        super.onStop()
    }

    private fun handleRemoteKey(event: KeyEvent): Boolean {
        KeyBus.lastInputMs = System.currentTimeMillis()
        KeyBus.repeatCount = event.repeatCount
        val code = event.keyCode
        // Holding Back may not walk multiple screens; other controls retain key repeat.
        if (code == KeyEvent.KEYCODE_BACK && event.repeatCount > 0) return code in handledKeys
        return KeyBus.handler?.invoke(code) == true || KeyBus.liveHandler?.invoke(code) == true
    }
}

// v1.8: Home (categorized continuous newscast + headlines) and a
// separate Fanous Live screen, top tabs Home/Live/Settings.
// Excursions: full-screen players, Setup, headline summary.
enum class Screen { SETUP, HOME, LIVE, NEWSCAST, HEADLINE, SETTINGS }

val setupStepNames = listOf("Your country", "Where are you?", "Places you follow",
    "Languages", "Topics you want", "Your sources", "Local ↔ World balance")

@Composable
fun SreebApp(appActive: Boolean = true) {
    val ctx = LocalContext.current
    // This composition remains mounted across tabs and cancels work on Activity disposal.
    val scope = rememberCoroutineScope()
    var prefs by remember { mutableStateOf(PrefsStore.load(ctx)) }
    var sourcePrefsVersion by remember { mutableIntStateOf(0) }
    var screen by remember {
        mutableStateOf(if (prefs.setupDone || prefs.setupSkipped) Screen.HOME else Screen.SETUP)
    }
    var setupNav by remember { mutableStateOf(Logic.SetupNav(0)) }
    var queue by remember { mutableStateOf<List<Clip>>(emptyList()) }
    var headlines by remember { mutableStateOf<List<Headline>>(emptyList()) }
    var live by remember { mutableStateOf<List<LiveChannel>>(emptyList()) }
    var newscastStart by remember { mutableIntStateOf(0) }
    var selectedHeadline by remember { mutableStateOf<Headline?>(null) }
    var report by remember { mutableStateOf(FetchReport()) }
    var loading by remember { mutableStateOf(false) }
    var weather by remember { mutableStateOf<Repository.Weather?>(null) }
    var statusMsg by remember { mutableStateOf("") }
    var queueNote by remember { mutableStateOf("") }
    var allClips by remember { mutableStateOf<List<Clip>>(emptyList()) }
    var headlineJob by remember { mutableStateOf<Job?>(null) }
    // v1.7: continuous categorized newscast. Category persists;
    // hero and full-screen share queue + position.
    var category by remember { mutableStateOf(prefs.category) }
    var liveMode by remember { mutableStateOf(false) }
    var playLiveOnVisible by remember { mutableStateOf(true) }
    // v1.9: category counts computed on Default, never in
    // composition (v1.8 classified the 694 pool on Main).
    var counts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    val fallbackPool = if (allClips.isEmpty()) queue else emptyList()
    LaunchedEffect(allClips, fallbackPool, sourcePrefsVersion) {
        val pool = allClips.ifEmpty { fallbackPool }
        if (pool.isNotEmpty()) {
            val prefsSnap = prefs.snapshot()
            counts = withContext(Dispatchers.Default) {
                val t0 = System.currentTimeMillis()
                val c = Logic.categoryCounts(pool, prefsSnap)
                Perf.log("category-counts", System.currentTimeMillis() - t0,
                    "pool=${pool.size}")
                c
            }
        }
    }
    var heroIdx by remember { mutableIntStateOf(0) }
    // v1.11 mini player + playing highlight + headline memory.
    var homeResume by remember { mutableStateOf<Pair<String, Double>?>(null) }
    var newscastStartSec by remember { mutableDoubleStateOf(0.0) }
    var playingHeadlineKey by remember { mutableStateOf("") }
    var restoreHeadlineFocus by remember { mutableStateOf(false) }
    // Headlines filtered by selected category (off Main).
    var filteredHeadlines by remember { mutableStateOf<List<Headline>>(emptyList()) }
    var headlineMatches by remember {
        mutableStateOf<Map<String, Logic.HeadlineMatch?>>(emptyMap()) }
    var headlineNotice by remember { mutableStateOf("") }
    var watchedVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(headlines, category, prefs.country, allClips, queue, watchedVersion) {
        val rail = withContext(Dispatchers.Default) {
            val pool = allClips.ifEmpty { queue }
            val (entries, r) = Logic.headlineRailEntries(headlines, pool, prefs, category)
            headlineMatches = entries.associate {
                Logic.headlineKey(it.headline) to it.match }
            filteredHeadlines = entries.map { it.headline }
            val counts = Logic.headlineCategoryCounts(headlines, prefs)
            Log.i("SreebPlayer", "headline counts " +
                counts.entries.joinToString(" ") { "${it.key}=${it.value}" })
            r
        }
        headlineNotice = rail.notice
        Log.i("SreebPlayer", "headlines filter category=$category " +
            "shown=${rail.items.size} matched=${rail.matched} " +
            "fallback=${rail.fallback} total=${headlines.size}")
    }
    var lastRefillMs by remember { mutableLongStateOf(0L) }
    // The integrated Live panel lives on Screen.HOME. Treat actual visibility as
    // ownership, rather than assuming the old standalone Screen.LIVE is mounted.
    val liveController = remember { LiveController(ctx) }
    val liveFailures = remember { Logic.FailTracker() }
    val liveNow by rememberUpdatedState(live)
    val liveVisible = screen == Screen.HOME && liveMode && appActive
    fun save() {
        val snap = prefs.snapshot()
        val appContext = ctx.applicationContext
        val ticket = AppScope.saveGeneration.incrementAndGet()
        AppScope.scope.launch {
            AppScope.prefsWriteLock.withLock {
                if (ticket == AppScope.saveGeneration.get()) try { PrefsStore.save(appContext, snap) }
                catch (e: Exception) { Log.w("SreebPrefs", "Save failed: ${e.javaClass.simpleName}") }
            }
        }
    }
    val saveLatest by rememberUpdatedState(::save)
    DisposableEffect(liveController) {
        liveController.onUserTune = { liveFailures.reset() }
        liveController.urlMemory = { key -> prefs.liveUrlMemory[key] }
        liveController.onUrlWorked = { name, url ->
            liveFailures.reset()
            if (prefs.liveUrlMemory[name] != url) {
                prefs.liveUrlMemory[name] = url
                saveLatest()
            }
        }
        liveController.onChannelFailed = { failed ->
            val list = liveNow
            val key = Logic.normalizeLiveName(failed.name)
            val ids = list.map { Logic.normalizeLiveName(it.name) }
            val next = if (key !in ids) -1 else liveFailures.nextAfterFailure(ids, ids.indexOf(key), key, -1)
            if (next in list.indices && liveFailures.failedCount < 3) liveController.play(list[next], afterFailure = true)
            else {
                playLiveOnVisible = false
                liveController.maximized = false
                Toast.makeText(ctx, "No live channels playable right now", Toast.LENGTH_LONG).show()
            }
        }
        onDispose { liveController.release() }
    }
    LaunchedEffect(liveVisible, live.isNotEmpty()) {
        if (!liveVisible) {
            if (liveController.isPlaying) {
                playLiveOnVisible = !liveController.paused
                liveController.stop()
            }
        } else if (playLiveOnVisible && !liveController.isPlaying && live.isNotEmpty()) {
            val selected = live.firstOrNull { it.name == liveController.preview?.name } ?: live.first()
            liveController.play(selected)
        }
    }

    fun rebuildQueueFromPool() {
        sourcePrefsVersion++
        val pool = allClips
        if (pool.isEmpty()) return
        val cat = category
        val prefsSnap = prefs.snapshot()
        scope.launch {
            val rebuilt = withContext(Dispatchers.Default) {
                Logic.categoryQueue(pool, prefsSnap, cat, System.currentTimeMillis())
            }
            if (category == cat) {
                queue = rebuilt
                heroIdx = 0
            }
        }
    }

    /** Rebuild category queue from pool; if a queue is already
     *  playing, keep it (position continuity) and append new clips. */
    suspend fun applyPool(pool: List<Clip>) {
        if (pool.isEmpty()) return
        val cat = category
        val prefsSnap = prefs.snapshot()
        val fresh = withContext(Dispatchers.Default) {
            val t0 = System.currentTimeMillis()
            val f = Logic.categoryQueue(pool, prefsSnap, cat,
                System.currentTimeMillis())
            Perf.log("apply-pool", System.currentTimeMillis() - t0,
                "pool=${pool.size} fresh=${f.size}")
            f
        }
        // B9: merge against the CURRENT queue on Main, not a snapshot
        // taken before the suspend (refill/advance may have appended).
        withContext(Dispatchers.Main) {
            allClips = pool
            if (category == cat) {
                val current = queue
                queue = if (current.isEmpty()) fresh else {
                    val existingIds = current.mapTo(HashSet()) { it.videoId }
                    current + fresh.filter { it.videoId !in existingIds }
                }
            }
        }
        if (category != cat) {
            val activeCat = category
            val activeSnap = prefs.snapshot()
            val rebuilt = withContext(Dispatchers.Default) {
                Logic.categoryQueue(pool, activeSnap, activeCat, System.currentTimeMillis())
            }
            if (category == activeCat) queue = rebuilt
        }
    }

    fun selectCategory(id: String) {
        if (headlineJob?.isActive == true) { headlineJob?.cancel(); statusMsg = "" }
        category = id
        prefs.category = id
        save()
        val pool = allClips.ifEmpty { queue }
        val prefsSnap = prefs.snapshot()
        // v1.9: queue rebuild (classify+sort over full pool) on
        // Default; v1.8 ran it on Main in the click handler -> ANR.
        scope.launch {
            val rebuilt = withContext(Dispatchers.Default) {
                val t0 = System.currentTimeMillis()
                val q = Logic.categoryQueue(pool, prefsSnap, id,
                    System.currentTimeMillis())
                Perf.log("category-rebuild",
                    System.currentTimeMillis() - t0,
                    "category=$id pool=${pool.size} queue=${q.size}")
                q
            }
            if (category == id) { queue = rebuilt; heroIdx = 0 }
            android.util.Log.i("SreebPlayer",
                "category select=$id queue=${rebuilt.size} pool=${pool.size}")
        }
    }


    fun refresh(force: Boolean = false) {
        if (loading) return
        loading = true
        scope.launch {
            val rep = FetchReport()
            try {
                // 1) Instant home from the derived snapshot — small TSV
                // files, no feed/iptv parsing on the startup path.
                val tCache = System.currentTimeMillis()
                var needPoolHydrate = allClips.isEmpty()
                if (queue.isEmpty() && headlines.isEmpty() && live.isEmpty()) {
                    // v1.7: queue snapshot first, applied immediately
                    // so the hero preview starts before headlines/live decode.
                    val sq = SnapshotStore.loadQueue(ctx)
                    if (sq.isNotEmpty()) {
                        allClips = sq
                        queue = withContext(Dispatchers.Default) {
                            Logic.categoryQueue(sq, prefs, category,
                                System.currentTimeMillis()) }
                    }
                    val (sp, sh, sl) = SnapshotStore.loadPoolHeadlinesLive(ctx)
                    if (sp.isNotEmpty()) {
                        allClips = sp
                        needPoolHydrate = false
                        if (queue.isEmpty()) {
                            queue = withContext(Dispatchers.Default) {
                                Logic.categoryQueue(sp, prefs, category,
                                    System.currentTimeMillis()) }
                        }
                    }
                    headlines = sh
                    live = sl
                }
                rep.cacheMs = System.currentTimeMillis() - tCache
                if (queue.isNotEmpty() || headlines.isNotEmpty())
                    rep.fromCache = true
                report = rep.copy()
                Perf.summary("snapshot", rep.cacheMs,
                    "pool=${allClips.size} queue=${queue.size} " +
                    "headlines=${headlines.size} live=${live.size}")
                statusMsg = if (queue.isEmpty() && headlines.isEmpty())
                    "Loading clips · headlines · live…" else ""
                // Hydrate full clip pool from cached XML feeds when snap_pool.tsv
                // is absent (first launch or upgrade from v1.9) so All/counts
                // never stay shrunk to a category snapshot subset.
                if (needPoolHydrate || (queue.isEmpty() && headlines.isEmpty() && live.isEmpty())) {
                    scope.launch {
                      try {
                        val c = Repository.cachedClips(ctx, prefs)
                        if (c.isNotEmpty()) {
                            val pool = c.values.flatten()
                            applyPool(pool)
                            SnapshotStore.savePool(ctx, pool)
                            SnapshotStore.saveQueue(ctx, queue)
                        }
                      } catch (_: Exception) { }
                    }
                }
                if (queue.isEmpty() && headlines.isEmpty() && live.isEmpty()) {
                    scope.launch {
                      try {
                        val h = Repository.cachedHeadlines(ctx, prefs)
                        if (headlines.isEmpty() && h.isNotEmpty()) {
                            headlines = h
                            SnapshotStore.saveHeadlines(ctx, h)
                        }
                      } catch (_: Exception) { }
                    }
                    scope.launch {
                      try {
                        val l = Repository.cachedLive(ctx, prefs)
                        if (live.isEmpty() && l.isNotEmpty()) {
                            live = l
                            SnapshotStore.saveLive(ctx, l)
                        }
                      } catch (_: Exception) { }
                    }
                }
                // Give HeroPreview WebView a short uncontested window to fetch
                // YouTube iframe_api + first frame when snapshot is already on screen.
                if (!force && queue.isNotEmpty()) delay(1200)
                // 2) Network stages in parallel; each stage isolated.
                supervisorScope {
                    val clipsJob = async { // Main-confined state writes; heavy work suspends to IO/Default inside Repository
                        try {
                            val clips = Repository.loadClips(ctx, prefs, rep, force)
                            val pool = clips.values.flatten()
                            applyPool(pool)
                            if (pool.isNotEmpty()) SnapshotStore.savePool(ctx, pool)
                            if (queue.isNotEmpty()) SnapshotStore.saveQueue(ctx, queue)
                        } catch (e: Exception) {
                            Log.i("SreebPerf", "clips stage failed: ${e.message}")
                        }
                        rep.lastFetchMs = System.currentTimeMillis()
                        report = rep.copy()
                    }
                    val headlinesJob = async { // Main-confined state writes; heavy work suspends to IO/Default inside Repository
                        try {
                            val h = Repository.loadHeadlines(ctx, prefs, rep, force)
                            if (h.isNotEmpty()) {
                                headlines = h
                                SnapshotStore.saveHeadlines(ctx, h)
                            }
                        } catch (e: CancellationException) {
                            Log.i("SreebPerf", "headlines stage cancelled")
                        } catch (e: Exception) {
                            Log.i("SreebPerf", "headlines stage failed: ${e.message}")
                        }
                        rep.lastFetchMs = System.currentTimeMillis()
                        report = rep.copy()
                    }
                    val liveJob = async { // Main-confined state writes; heavy work suspends to IO/Default inside Repository
                        try {
                            val l = Repository.loadLive(ctx, prefs, rep, force)
                            if (l.isNotEmpty()) {
                                live = l
                                SnapshotStore.saveLive(ctx, l)
                            }
                        } catch (e: Exception) {
                            Log.i("SreebPerf", "live stage failed: ${e.message}")
                        }
                        rep.lastFetchMs = System.currentTimeMillis()
                        report = rep.copy()
                    }
                    val weatherJob = async { // Main-confined state writes; heavy work suspends to IO/Default inside Repository
                        try {
                            weather = if (prefs.placeConfirmed) Repository.weather(prefs.lat, prefs.lon) else null
                        } catch (_: Exception) { }
                    }
                    clipsJob.await(); headlinesJob.await()
                    liveJob.await(); weatherJob.await()
                }
                rep.lastFetchMs = System.currentTimeMillis()
                statusMsg = when {
                    queue.isEmpty() && headlines.isEmpty() ->
                        "No network and no cache yet — check connection, then Refresh."
                    else -> ""
                }
            } catch (e: Exception) {
                statusMsg = "Fetch problem: ${e.message ?: "unknown"} — showing what we have."
            }
            // Partial-snapshot guarantee even if every stage failed.
            try { SnapshotStore.ensureFiles(ctx) } catch (_: Exception) { }
            report = rep.copy()
            loading = false
            Log.i("SreebPerf", "summary refresh-done snap=${rep.cacheMs}ms " +
                "clips=${rep.clipsMs}ms headlines=${rep.headlinesMs}ms " +
                "live=${rep.liveMs}ms pool=${allClips.size} queue=${queue.size} " +
                "headlines=${headlines.size} live=${live.size}")
        }
    }

    /** Continuous refill: fresh category clips not already queued,
     *  then oldest-watched recycle (inside categoryQueue). Also
     *  kicks a TTL-cached background refresh at most every 10 min
     *  so new clips keep arriving without hammering feeds. */
    fun refillQueue(): Boolean {
        val pool = allClips.ifEmpty { queue }
        val current = queue
        val cat = category
        val prefsSnap = prefs.snapshot()
        // v1.9: refill classify/sort on Default (was Main, called
        // from player advance + hero advance key paths).
        scope.launch {
            val more = withContext(Dispatchers.Default) {
                val t0 = System.currentTimeMillis()
                val m = Logic.categoryQueue(pool, prefsSnap, cat,
                    System.currentTimeMillis(), limit = Int.MAX_VALUE,
                    excludeIds = current.map { it.videoId }.toSet())
                Perf.log("refill-rebuild",
                    System.currentTimeMillis() - t0,
                    "category=$cat added=${m.size}")
                m
            }
            if (category == cat && more.isNotEmpty()) {
                val existing = queue.mapTo(HashSet()) { it.videoId }
                val unique = more.filter { it.videoId !in existing }
                if (unique.isNotEmpty()) queue = queue + unique
            }
            android.util.Log.i("SreebPlayer",
                "refill category=$cat added=${more.size} " +
                    "queue=${queue.size}")
        }
        val now = System.currentTimeMillis()
        if (now - lastRefillMs > 10 * 60 * 1000L) {
            lastRefillMs = now
            refresh()
        }
        return pool.isNotEmpty()
    }

    fun goTab(target: Screen) {
        if (target == Screen.LIVE) {
            screen = Screen.HOME
            liveMode = true
            playLiveOnVisible = true
            return
        }
        if (target == screen && !liveMode) return
        if (target == Screen.HOME) {
            liveController.stop()
            liveMode = false
        }
        val t0 = System.currentTimeMillis()
        if (screen == Screen.SETTINGS) {
            save()
            rebuildQueueFromPool()
            refresh()
        }
        Log.i("SreebNav", "tab $screen -> $target")
        screen = target
        Perf.summary("tab-switch", System.currentTimeMillis() - t0,
            "to=$target")
    }



    /** Headline OK plays video: match a clip from that source's official
     *  channel (fetching its feed on demand if needed), then the normal
     *  queue continues after it. Never a dead-end text screen. */
    fun playHeadline(h: Headline) {
        // Remember last played headline for this category filter.
        val idx = filteredHeadlines.indexOfFirst {
            Logic.headlineKey(it) == Logic.headlineKey(h) }
        prefs.headlinePos[category] =
            Logic.encodeHeadlinePos(Logic.headlineKey(h), idx.coerceAtLeast(0))
        playingHeadlineKey = Logic.headlineKey(h)
        save()
        headlineJob?.cancel()
        headlineJob = scope.launch {
            statusMsg = "Finding the clip for this headline…"
            var pool = allClips.ifEmpty { queue }
                .filter { category == "watched" || it.videoId !in prefs.watched }
            var match = withContext(Dispatchers.Default) {
                Logic.matchHeadlineForRail(h, pool, prefs, category)
            }
            if (match == null || !match.exact) {
                val ids = Logic.headlineSourceIds(h.source)
                for (id in ids) {
                    val src = Catalog.byId(id) ?: continue
                    val fresh = Repository.loadSourceClips(ctx, src)
                    if (fresh.isNotEmpty()) {
                        pool = (pool + fresh).distinctBy { it.videoId }
                        val m = withContext(Dispatchers.Default) {
                            Logic.matchHeadlineForRail(h, pool, prefs, category)
                        }
                        if (m != null && (match == null || m.exact)) match = m
                        if (match?.exact == true) break
                    }
                }
            }
            statusMsg = ""
            if (screen != Screen.HOME && screen != Screen.HEADLINE) return@launch
            if (match == null) {
                Toast.makeText(ctx, "No clip found for this headline yet",
                    Toast.LENGTH_SHORT).show()
            } else {
                val rest = queue.filter {
                    it.videoId != match.clip.videoId &&
                        (category == "watched" || it.videoId !in prefs.watched) }
                queue = listOf(match.clip) + rest
                heroIdx = 0
                queueNote = if (match.exact)
                    "Clip for: ${h.title}"
                else "No exact clip — latest from ${match.clip.sourceName}: ${h.title}"
                newscastStart = 0; newscastStartSec = 0.0

                liveMode = false
                liveController.maximized = false
                liveController.stop()
                homeResume = null
                if (!match.exact) Toast.makeText(ctx,
                    "No exact match. Playing the latest clip from ${match.clip.sourceName}.",
                    Toast.LENGTH_LONG).show()
                // Play inside the integrated Home player instead of opening a separate screen.
                screen = Screen.HOME
            }
        }
    }

    // Persist prefs (category, watched history, scores, headline positions) when leaving the app.
    LaunchedEffect(appActive) {
        if (!appActive) {
            prefs.category = category
            save()
        }
    }

    LaunchedEffect(Unit) { refresh() }

    // Diagnostics always reflect the full known pool (never shrink to a category subset).
    val diag = remember(allClips, queue, headlines, live, report, loading) {
        Logic.diagnosticsLine(
        clipSources = Logic.diagnosticsSourceCount(allClips, queue, report.clipsSourcesOk),
        clips = Logic.diagnosticsClipCount(allClips, queue, report.clipsTotal),
        headlines = headlines.size, live = live.size,
        lastFetchMs = report.lastFetchMs, fromCache = report.fromCache,
        loading = loading,
        ) + listOf(
            "snap" to report.cacheMs, "clips" to report.clipsMs,
            "headlines" to report.headlinesMs, "live" to report.liveMs,
        ).filter { it.second >= 0 }
            .joinToString("") { " • ${it.first} ${it.second}ms" }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Noir.Ink, surface = Noir.Panel, primary = Noir.Gold,
            onBackground = Noir.Ivory, onSurface = Noir.Ivory,
        )
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = Noir.Ink) {
            when (screen) {
                Screen.SETUP -> SetupScreen(
                    prefs = prefs, nav = setupNav,
                    onNav = { setupNav = it; save() },
                    onFinish = {
                        val single = setupNav.singleStep
                        if (!single) prefs.setupDone = true
                        save()
                        rebuildQueueFromPool()
                        screen = if (single) Screen.SETTINGS else Screen.HOME
                        refresh()
                    },
                    onExit = {
                        save()
                        rebuildQueueFromPool()
                        screen = if (setupNav.singleStep) Screen.SETTINGS else Screen.HOME
                        refresh()
                    },
                    onSkip = {
                        // v1.12: Skip persists across launches;
                        // Finish setup button remains on Home.
                        prefs.setupSkipped = true
                        save()
                        rebuildQueueFromPool()
                        screen = Screen.HOME
                        refresh()
                        Log.i("SreebNav", "setup skipped (persisted)")
                    },
                )
                Screen.HOME -> HomeScreen(
                    prefs = prefs, queue = queue, counts = counts,
                    category = category, heroIdx = heroIdx,
                    appActive = appActive,
                    resumeClip = homeResume,
                    onResumeReceived = { homeResume = null },
                    onHeroIdx = { heroIdx = it },
                    onCategory = { selectCategory(it) },
                    onNeedMore = { refillQueue() },
                    headlines = filteredHeadlines,
                    headlineNotice = headlineNotice,
                    totalHeadlines = headlines.size,
                    playingHeadlineKey = playingHeadlineKey,
                    headlineMatches = headlineMatches,
                    headlineRestore = prefs.headlinePos[category],
                    restoreHeadlineFocus = restoreHeadlineFocus,
                    onHeadlineFocused = { h, idx ->
                        prefs.headlinePos[category] = Logic.encodeHeadlinePos(
                            Logic.headlineKey(h), idx); save()
                    },
                    weather = weather, diag = diag, loading = loading,
                    onTab = { goTab(it) },
                    statusMsg = statusMsg,
                    onPlayNewscast = { startIdx, position ->
                        queueNote = ""
                        if (queue.isEmpty()) {
                            Toast.makeText(ctx, "No clips yet — Refresh first",
                                Toast.LENGTH_SHORT).show()
                            refresh()
                        } else {
                            newscastStart = startIdx; newscastStartSec = position

                            liveController.stop()
                            screen = Screen.NEWSCAST
                        }
                    },
                    onHeadline = { playHeadline(it) },
                    onHeadlineInfo = { playHeadline(it) },
                    onRefresh = { refresh(force = true) },
                    onFinishSetup = {
                        setupNav = Logic.SetupNav(0); screen = Screen.SETUP
                    },
                    onConfirmPlace = {
                        setupNav = Logic.SetupNav(1, singleStep = true)
                        screen = Screen.SETUP
                    },
                    onClipWatched = { clip ->
                        if (prefs.watched.add(clip.videoId)) {
                            watchedVersion++
                            prefs.watchedOrder.remove(clip.videoId)
                            prefs.watchedOrder.add(clip.videoId)
                            save()
                        }
                    },
                    allClips = allClips,
                    onPlayClip = { clip ->
                        if (headlineJob?.isActive == true) { headlineJob?.cancel(); statusMsg = "" }
                        liveMode = false
                        liveController.maximized = false
                        liveController.stop()
                        val idx = queue.indexOfFirst { it.videoId == clip.videoId }
                        if (idx >= 0) {
                            heroIdx = idx
                        } else {
                            queue = listOf(clip) + queue
                            heroIdx = 0
                        }
                    },
                    liveChannels = live,
                    liveController = liveController,
                    liveMode = liveMode,
                    onToggleLive = { enable ->
                        liveMode = enable
                        if (enable) {

                            playLiveOnVisible = true
                            if (appActive && !liveController.isPlaying) {
                                (live.firstOrNull { it.name == liveController.preview?.name } ?: live.firstOrNull())
                                    ?.let(liveController::play)
                            }
                        } else {
                            liveController.maximized = false
                            liveController.stop()
                        }
                    },
                    onSavePrefs = { save() },
                )
                Screen.LIVE -> {
                    LaunchedEffect(Unit) {
                        liveMode = true
                        screen = Screen.HOME
                    }
                }
                Screen.NEWSCAST -> NewscastScreen(
                    queue = queue, prefs = prefs, note = queueNote,
                    startIndex = newscastStart, category = category,
                    appActive = appActive, startSeconds = newscastStartSec,
                    onExit = { idx, posSec ->
                        // Return straight to the single integrated Home player (no floating mini player).
                        heroIdx = idx
                        homeResume = queue.getOrNull(idx)?.videoId?.let { it to posSec }

                        restoreHeadlineFocus = playingHeadlineKey.isNotBlank()
                        save(); screen = Screen.HOME
                        Log.i("SreebPlayer", "return to home player index=$idx pos=$posSec")
                    },
                    onWatched = { clip, secs, finished ->
                        prefs.watched.add(clip.videoId)
                        prefs.watchedOrder.remove(clip.videoId)
                        prefs.watchedOrder.add(clip.videoId)
                        prefs.scores[clip.sourceId] = Logic.updateScore(
                            prefs.scores[clip.sourceId] ?: 0.0, secs, finished)
                        save()
                    },
                    onNeedMore = { refillQueue() },
                    onIndexChange = { heroIdx = it },
                )
                Screen.HEADLINE -> {
                    LaunchedEffect(Unit) { screen = Screen.HOME }
                }
                Screen.SETTINGS -> SettingsScreen(
                    prefs = prefs, diag = diag, weather = weather,
                    onTab = { goTab(it) },
                    onBack = { save(); rebuildQueueFromPool(); screen = Screen.HOME; refresh() },
                    onRedoSetup = {
                        setupNav = Logic.SetupNav(0); screen = Screen.SETUP
                    },
                    onSetupStep = { step ->
                        setupNav = Logic.SetupNav(step, singleStep = true)
                        screen = Screen.SETUP
                    },
                    onResetLearning = {
                        prefs.scores.clear(); save(); rebuildQueueFromPool()
                        Toast.makeText(ctx, "Learning reset", Toast.LENGTH_SHORT).show()
                    },
                    onClearWatched = {
                        prefs.watched.clear(); prefs.watchedOrder.clear()
                        save(); rebuildQueueFromPool(); refresh()
                        Toast.makeText(ctx, "Watched history cleared",
                            Toast.LENGTH_SHORT).show()
                    },
                    onSave = { save() },
                )
            }
        }
    }
}

// ---------------- shared bits ----------------

@Composable
fun ClockText() {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(20_000) } }
    Text(
        SimpleDateFormat("EEE d MMM  HH:mm", Locale.US).format(now),
        color = Noir.IvorySoft, fontFamily = Noir.Serif, fontSize = 19.sp,
    )
}

@Composable
fun TopBar(prefs: UserPrefs, weather: Repository.Weather?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Sreeb ", fontFamily = Noir.Serif, fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold, color = Noir.Ivory)
        Text("سريب", fontSize = 21.sp, fontWeight = FontWeight.SemiBold,
            color = Noir.Gold)
        Spacer(Modifier.width(20.dp))
        Text("${prefs.city}, ${prefs.region} · ${Countries.byCode(prefs.country).nameEn}",
            color = Noir.Muted, fontSize = 15.sp, letterSpacing = 1.sp)
        Spacer(Modifier.weight(1f))
        weather?.let {
            val f = it.tempC * 9 / 5 + 32
            Text("${f.toInt()}°F ${Logic.weatherLabel(it.code)}   ",
                color = Noir.GoldLight, fontSize = 16.sp)
        }
        ClockText()
    }
}

class TopTabFocus(
    val home: FocusRequester = FocusRequester(),
    val live: FocusRequester = FocusRequester(),
    val settings: FocusRequester = FocusRequester(),
)

/** Top tabs Home / Live / Settings (v1.8). Deterministic Left/Right
 *  across tabs and Up/Down to the active screen content. */
@Composable
fun TopTabs(
    current: Screen,
    tabFocus: TopTabFocus = remember { TopTabFocus() },
    downTarget: () -> FocusRequester = { FocusRequester.Default },
    onTab: (Screen) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FanousButton(
            "⌂ Home", focusName = "tab-home",
            primary = current == Screen.HOME,
            selected = current == Screen.HOME,
            modifier = Modifier
                .focusRequester(tabFocus.home)
                .focusProperties {
                    left = tabFocus.home
                    right = tabFocus.live
                    up = tabFocus.home
                    down = downTarget()
                },
        ) { onTab(Screen.HOME) }
        FanousButton(
            "● Live", focusName = "tab-live",
            primary = current == Screen.LIVE,
            selected = current == Screen.LIVE,
            modifier = Modifier
                .focusRequester(tabFocus.live)
                .focusProperties {
                    left = tabFocus.home
                    right = tabFocus.settings
                    up = tabFocus.live
                    down = downTarget()
                },
        ) { onTab(Screen.LIVE) }
        FanousButton(
            "⚙ Settings", focusName = "tab-settings",
            primary = current == Screen.SETTINGS,
            selected = current == Screen.SETTINGS,
            modifier = Modifier
                .focusRequester(tabFocus.settings)
                .focusProperties {
                    left = tabFocus.live
                    right = tabFocus.settings
                    up = tabFocus.settings
                    down = downTarget()
                },
        ) { onTab(Screen.SETTINGS) }
    }
}

// ---------------- Home: Fanous highlight newscast + headlines ----------------

/**
 * v1.8 HOME screen: category row + Fanous highlight hero = My
 * Newscast playing continuously, muted in the framed card, OK =
 * full-screen with sound; headlines, ticker, weather/clock,
 * diagnostics. Live moved to its own Fanous screen (top tabs).
 * Initial focus: Play. D-pad Up: headlines -> hero -> categories
 * -> tabs.
 */

/** v1.23: HomeScreen split for dex verifier (VerifyError copy1 v19<-v257
 *  on the monolithic composable). State + args holders let sidebar /
 *  pills / stage / rail / search live in small composables. */
class HomeArgs(
    val prefs: UserPrefs, val queue: List<Clip>, val counts: Map<String, Int>,
    val category: String, val heroIdx: Int, val appActive: Boolean,
    val onHeroIdx: (Int) -> Unit,
    val onCategory: (String) -> Unit, val onNeedMore: () -> Boolean,
    val headlines: List<Headline>,
    val headlineNotice: String,
    val totalHeadlines: Int,
    val playingHeadlineKey: String,
    val headlineMatches: Map<String, Logic.HeadlineMatch?>,
    val headlineRestore: String?,
    val restoreHeadlineFocus: Boolean,
    val onHeadlineFocused: (Headline, Int) -> Unit,
    val weather: Repository.Weather?,
    val diag: String, val loading: Boolean, val statusMsg: String,
    val onTab: (Screen) -> Unit,
    val onPlayNewscast: (Int, Double) -> Unit,
    val resumeClip: Pair<String, Double>?,
    val onResumeReceived: () -> Unit,
    val onHeadline: (Headline) -> Unit, val onHeadlineInfo: (Headline) -> Unit,
    val onRefresh: () -> Unit, val onFinishSetup: () -> Unit,
    val onConfirmPlace: () -> Unit,
    val onClipWatched: (Clip) -> Unit,
    val allClips: List<Clip>,
    val onPlayClip: (Clip) -> Unit,
    val liveChannels: List<LiveChannel>,
    val liveController: LiveController?,
    val liveMode: Boolean,
    val onToggleLive: (Boolean) -> Unit,
    val onSavePrefs: () -> Unit,
)

class HomeState(prefs: UserPrefs) {
    var focusedHeadline by mutableStateOf<Headline?>(null)
    var playbackSpeed by mutableFloatStateOf(prefs.playbackSpeed.takeIf { it > 0f } ?: 1f)
    var ccEnabled by mutableStateOf(prefs.ccEnabled)
    var searchMode by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var liveFavOnly by mutableStateOf(false)
    var favoriteVersion by mutableIntStateOf(0)
    var rightRailTab by mutableStateOf("headlines")
    val position = mutableDoubleStateOf(0.0)
    val duration = mutableDoubleStateOf(0.0)
    val scrubbing = mutableStateOf(false)
    val scrub = mutableFloatStateOf(0f)
    var seekClip by mutableStateOf<String?>(null)
    var retry by mutableIntStateOf(0)
    var retryStart by mutableStateOf<Pair<String, Double>?>(null)
    var playerStatus by mutableStateOf("")
    var playerFailed by mutableStateOf(false)
    var failures: Logic.FailTracker = Logic.FailTracker()
    var incomingResume by mutableStateOf<Pair<String, Double>?>(null)
    val searchFieldFocus = FocusRequester()
    var openLiveStage: () -> Unit = {}
    var stageStart: Double = 0.0
    var advancePlayer: (Boolean) -> Boolean = { false }
    var retryOrExpand: () -> Unit = {}
    var failCategory: String? = null
    var resumeInit: Boolean = false
    var posSec by position
    var durSec by duration
    var isScrubbing by scrubbing
    var scrubValue by scrub
    var seekSeq by mutableIntStateOf(0)
    var seekTarget by mutableDoubleStateOf(0.0)
    var lastHeadlineClickKey by mutableStateOf("")
    var lastHeadlineClickMs by mutableLongStateOf(0L)
    val speedOptions = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)
    fun speedLabel(sp: Float): String = when (sp) {
        1f -> "1×"; 1.25f -> "1.25×"; 1.5f -> "1.5×"; 2f -> "2×"; else -> "0.75×"
    }
    val playFocus = FocusRequester()
    val prevFocus = FocusRequester()
    val nextFocus = FocusRequester()
    val ccFocus = FocusRequester()
    val speedFocus = FocusRequester()
    val refreshFocus = FocusRequester()
    val fullscreenFocus = FocusRequester()
    val stageFocus = FocusRequester()
    val homeNavFocus = FocusRequester()
    val liveNavFocus = FocusRequester()
    val recentNavFocus = FocusRequester()
    val watchedNavFocus = FocusRequester()
    val searchNavFocus = FocusRequester()
    val settingsNavFocus = FocusRequester()
    var currentFocus by mutableStateOf("")
    val catRequesters = mutableMapOf<String, FocusRequester>()
    val attachedCats = mutableStateMapOf<String, Boolean>()
    var lastFocusedCat by mutableStateOf<String?>(null)
    val headRequesters = mutableMapOf<Int, FocusRequester>()
    val attachedHeads = mutableStateMapOf<Int, Boolean>()
    var lastFocusedHead by mutableIntStateOf(0)
    var visibleCats: List<Pair<String, String>> = emptyList()
    var visibleHeadlines: List<Headline> = emptyList()
    lateinit var headlineListState: androidx.compose.foundation.lazy.LazyListState
    lateinit var liveListState: androidx.compose.foundation.lazy.LazyListState
    lateinit var upNextListState: androidx.compose.foundation.lazy.LazyListState
    var restoreIdx: Int = 0
    var safeIdx: Int = 0
    var hero: Clip? = null
    var displayedLiveChannels: List<LiveChannel> = emptyList()
    var heroAdvance: () -> Unit = {}
    var heroPrev: () -> Unit = {}
    var resolveCatFocus: () -> FocusRequester = { FocusRequester.Default }
    var resolveHeadFocus: () -> FocusRequester = { FocusRequester.Default }
}

@Composable
fun HomeScreen(
    prefs: UserPrefs, queue: List<Clip>, counts: Map<String, Int>,
    category: String, heroIdx: Int, appActive: Boolean = true,
    onHeroIdx: (Int) -> Unit,
    onCategory: (String) -> Unit, onNeedMore: () -> Boolean,
    headlines: List<Headline>,
    headlineNotice: String = "",
    totalHeadlines: Int = headlines.size,
    playingHeadlineKey: String = "",
    headlineMatches: Map<String, Logic.HeadlineMatch?> = emptyMap(),
    headlineRestore: String? = null,
    restoreHeadlineFocus: Boolean = false,
    onHeadlineFocused: (Headline, Int) -> Unit = { _, _ -> },
    weather: Repository.Weather?,
    diag: String, loading: Boolean, statusMsg: String,
    onTab: (Screen) -> Unit,
    onPlayNewscast: (Int, Double) -> Unit,
    resumeClip: Pair<String, Double>? = null,
    onResumeReceived: () -> Unit = {},
    onHeadline: (Headline) -> Unit, onHeadlineInfo: (Headline) -> Unit,
    onRefresh: () -> Unit, onFinishSetup: () -> Unit,
    onConfirmPlace: () -> Unit,
    onClipWatched: (Clip) -> Unit = {},
    allClips: List<Clip> = emptyList(),
    onPlayClip: (Clip) -> Unit = {},
    liveChannels: List<LiveChannel> = emptyList(),
    liveController: LiveController? = null,
    liveMode: Boolean = false,
    onToggleLive: (Boolean) -> Unit = {},
    onSavePrefs: () -> Unit = {},
) {
    val s = remember { HomeState(prefs) }
    val a = HomeArgs(
        prefs, queue, counts, category, heroIdx, appActive, onHeroIdx,
        onCategory, onNeedMore, headlines, headlineNotice, totalHeadlines,
        playingHeadlineKey, headlineMatches, headlineRestore,
        restoreHeadlineFocus, onHeadlineFocused,
        weather, diag, loading, statusMsg, onTab, onPlayNewscast, resumeClip, onResumeReceived,
        onHeadline, onHeadlineInfo, onRefresh, onFinishSetup,
        onConfirmPlace, onClipWatched, allClips, onPlayClip, liveChannels,
        liveController, liveMode, onToggleLive, onSavePrefs,
    )
    if (s.failCategory != category) {
        s.failCategory = category
        s.failures = Logic.FailTracker()
    }
    if (!s.resumeInit) {
        s.resumeInit = true
        s.incomingResume = resumeClip
    }
    LaunchedEffect(Unit) { if (s.incomingResume != null) onResumeReceived() }
    LaunchedEffect(s.searchMode) {
        if (s.searchMode) {
            repeat(4) {
                delay(80)
                try { s.searchFieldFocus.requestFocus(); return@LaunchedEffect } catch (_: Exception) { }
            }
        }
    }
    val currentFocusState by rememberUpdatedState(s.currentFocus)
    val liveModeState by rememberUpdatedState(a.liveMode)
    val liveChannelsState by rememberUpdatedState(a.liveChannels)
    DisposableEffect(Unit) {
        KeyBus.handler = { code ->
            when {
                code == KeyEvent.KEYCODE_INFO && !liveModeState && s.focusedHeadline != null -> {
                    a.onHeadlineInfo(s.focusedHeadline!!); true
                }
                code == KeyEvent.KEYCODE_BACK && s.searchMode -> {
                    s.searchMode = false
                    runCatching { s.searchNavFocus.requestFocus() }
                    true
                }
                code == KeyEvent.KEYCODE_BACK && liveModeState && a.liveController?.maximized == true -> {
                    if (a.liveController.showOverlay) a.liveController.showOverlay = false
                    else a.liveController.maximized = false
                    true
                }
                liveModeState && a.liveController != null && (code == KeyEvent.KEYCODE_CHANNEL_UP ||
                    code == KeyEvent.KEYCODE_CHANNEL_DOWN) -> {
                    a.liveController.zap(if (code == KeyEvent.KEYCODE_CHANNEL_UP) 1 else -1, liveChannelsState)
                    true
                }
                liveModeState && a.liveController?.maximized == true && !a.liveController.showOverlay -> when (code) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT -> { a.liveController.zap(-1, liveChannelsState); true }
                    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> { a.liveController.zap(1, liveChannelsState); true }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO -> {
                        a.liveController.showOverlay = true; true
                    }
                    else -> false
                }
                code == KeyEvent.KEYCODE_BACK &&
                    Logic.backConsumed(Screen.HOME, currentFocusState, false) -> {
                    try { s.playFocus.requestFocus() } catch (_: Exception) { }
                    Log.i("SreebNav", "back home -> focus=home-play")
                    true
                }
                else -> false
            }
        }
        onDispose { KeyBus.handler = null }
    }
    s.visibleCats = remember(a.counts, a.category) {
        Logic.categories.filter { (id, _) ->
            id == "all" || id == "recent" || id == "watched" || (a.counts[id] ?: 0) > 0 || id == a.category
        }
    }
    s.visibleHeadlines = a.headlines
    s.headlineListState = rememberLazyListState()
    s.liveListState = rememberLazyListState()
    s.restoreIdx = remember(s.visibleHeadlines, a.headlineRestore) {
        Logic.headlineRestoreIndex(s.visibleHeadlines, a.headlineRestore)
    }

    s.resolveCatFocus = resolveCat@{
        s.lastFocusedCat?.let { id ->
            if (s.attachedCats[id] == true) return@resolveCat s.catRequesters[id] ?: FocusRequester.Default
        }
        if (s.attachedCats[a.category] == true)
            return@resolveCat s.catRequesters[a.category] ?: FocusRequester.Default
        val firstId = s.visibleCats.firstOrNull { s.attachedCats[it.first] == true }?.first
            ?: return@resolveCat s.homeNavFocus
        return@resolveCat s.catRequesters[firstId] ?: s.homeNavFocus
    }

    s.resolveHeadFocus = resolveHead@{
        if (s.attachedHeads[s.lastFocusedHead] == true)
            return@resolveHead s.headRequesters[s.lastFocusedHead] ?: FocusRequester.Default
        val firstIdx = s.visibleHeadlines.indices.firstOrNull { s.attachedHeads[it] == true }
        return@resolveHead if (firstIdx != null) s.headRequesters[firstIdx] ?: s.playFocus else s.playFocus
    }

    LaunchedEffect(s.visibleHeadlines.size, a.category) {
        if (s.visibleHeadlines.isNotEmpty() && s.restoreIdx > 0) {
            try { s.headlineListState.scrollToItem(s.restoreIdx) } catch (_: Exception) { }
        }
        if (a.restoreHeadlineFocus && s.visibleHeadlines.isNotEmpty()) {
            s.lastFocusedHead = s.restoreIdx
            delay(120)
            try { s.resolveHeadFocus().requestFocus() } catch (_: Exception) { }
        }
    }
    // v1.23 rail sync: highlight + auto-scroll to the headline whose
    // clip is playing (or the last clicked headline); never steal focus.
    LaunchedEffect(a.playingHeadlineKey, a.liveMode, s.hero?.videoId,
        a.headlineMatches, s.visibleHeadlines) {
        if (!a.liveMode && s.visibleHeadlines.isNotEmpty()) {
            val heroId = s.hero?.videoId
            val matchIdx = s.visibleHeadlines.indexOfFirst { h ->
                Logic.headlineKey(h) == a.playingHeadlineKey ||
                    (heroId != null &&
                        a.headlineMatches[Logic.headlineKey(h)]?.clip?.videoId == heroId)
            }
            if (matchIdx >= 0) {
                s.lastFocusedHead = matchIdx
                try { s.headlineListState.animateScrollToItem(matchIdx) }
                catch (_: Exception) { }
            }
        }
    }
    LaunchedEffect(a.liveMode, a.liveController?.preview?.name) {
        if (a.liveMode && a.liveChannels.isNotEmpty()) {
            val chIdx = a.liveChannels.indexOfFirst { it.name == a.liveController?.preview?.name }
            if (chIdx >= 0) {
                try { s.liveListState.scrollToItem(chIdx) } catch (_: Exception) { }
            }
        }
    }
    LaunchedEffect(Unit) {
        repeat(6) {
            if (s.currentFocus.isNotEmpty()) return@LaunchedEffect
            try { s.playFocus.requestFocus() } catch (_: Exception) { }
            delay(120)
        }
    }

    s.safeIdx = a.heroIdx.coerceIn(0, (a.queue.size - 1).coerceAtLeast(0))
    s.hero = a.queue.getOrNull(s.safeIdx)
    s.upNextListState = rememberLazyListState()
    s.displayedLiveChannels = remember(a.liveChannels, s.liveFavOnly, s.favoriteVersion) {
        if (s.liveFavOnly) a.liveChannels.filter { Logic.normalizeLiveName(it.name) in a.prefs.favLive }
        else a.liveChannels
    }
    s.stageStart = (s.retryStart ?: s.incomingResume)?.takeIf { it.first == s.hero?.videoId }
        ?.second?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    LaunchedEffect(s.hero?.videoId) {
        s.posSec = s.stageStart
        s.durSec = 0.0
        s.isScrubbing = false
        s.scrubValue = 0f
    }
    s.heroAdvance = advance@{
        if (a.queue.isEmpty()) return@advance
        if (s.safeIdx + 2 >= a.queue.size) a.onNeedMore()
        val next = if (a.category == "watched")
            Logic.heroNextIndex(s.safeIdx, a.queue.size)
        else Logic.nextUnwatchedIndex(a.queue, a.prefs.watched, s.safeIdx, 1)
        if (next >= 0) {
            a.onHeroIdx(next)
            Log.i("SreebPlayer", "continuous advance category=${a.category} index=$next queue=${a.queue.size}")
        }
    }
    s.advancePlayer = advancePlayer@{ failed ->
        if (!failed) {
            s.retryStart = null
            s.incomingResume = null
            if (a.queue.size == 1) s.retry++ else s.heroAdvance()
            return@advancePlayer true
        }
        val clip = s.hero ?: return@advancePlayer false
        val next = s.failures.nextAfterFailure(a.queue.map { it.videoId }, s.safeIdx, clip.videoId, -1)
        if (next < 0 || s.failures.failedCount >= 3) return@advancePlayer false
        a.onHeroIdx(next)
        return@advancePlayer true
    }
    s.retryOrExpand = retryOrExpand@{
        val clip = s.hero ?: return@retryOrExpand
        if (s.playerFailed) {
            s.failures.reset()
            s.retryStart = clip.videoId to s.posSec
            s.seekClip = null
            s.retry++
        } else a.onPlayNewscast(s.safeIdx, s.posSec)
    }
    s.openLiveStage = openLive@{
        val controller = a.liveController ?: return@openLive
        if (controller.isPlaying) {
            controller.maximized = true
            controller.showOverlay = true
        } else (controller.preview ?: a.liveChannels.firstOrNull())?.let { controller.play(it) }
    }
    s.heroPrev = prev@{
        if (a.queue.isEmpty()) return@prev
        val prev = if (a.category == "watched")
            (s.safeIdx - 1).mod(a.queue.size)
        else Logic.nextUnwatchedIndex(a.queue, a.prefs.watched, s.safeIdx, -1)
        if (prev < 0) return@prev
        a.onHeroIdx(prev)
    }
    LaunchedEffect(a.queue.size) {
        if (a.heroIdx >= a.queue.size && a.queue.isNotEmpty()) a.onHeroIdx(0)
    }
    Box(Modifier.fillMaxSize().background(C01.Canvas)) {
        Row(Modifier.fillMaxSize()) {
            HomeSidebar(s, a)
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                HomePills(s, a)
                Row(
                    Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    HomeRail(s, a)
                    HomeStage(s, a)
                }
            }
        }
        HomeSearch(s, a)
        if (a.liveMode && a.liveController != null && a.liveController.maximized) {
            LiveFullscreen(
                channels = a.liveChannels,
                prefs = a.prefs,
                controller = a.liveController,
                onChannels = { a.liveController.maximized = false },
                favoriteRevision = s.favoriteVersion,
                onToggleFavorite = {
                    val ch = a.liveController.preview ?: return@LiveFullscreen
                    val key = Logic.normalizeLiveName(ch.name)
                    if (key in a.prefs.favLive) a.prefs.favLive.remove(key)
                    else a.prefs.favLive.add(key)
                    s.favoriteVersion++
                    a.onSavePrefs()
                },
            )
        }
    }
}

@Composable
private fun HomeSidebar(s: HomeState, a: HomeArgs) {
        // ---------------- Left Slender Nav Rail (Concept 01) ----------------
        Column(
            Modifier.width(168.dp).fillMaxHeight()
                .background(C01.Sidebar)
                .padding(horizontal = 12.dp, vertical = 18.dp),
        ) {
            Box(
                Modifier.padding(start = 6.dp).size(36.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF252D38)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    a.prefs.city.firstOrNull()?.uppercase() ?: "S",
                    color = C01.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(28.dp))

            SidebarNavItem(
                icon = "⌂", label = "Home",
                selected = (!s.searchMode && !a.liveMode && a.category == "all"),
                focusName = "nav-home",
                modifier = Modifier
                    .focusRequester(s.homeNavFocus)
                    .onFocusChanged { if (it.isFocused) s.currentFocus = "nav-home" }
                    .focusProperties { right = s.resolveHeadFocus(); down = s.liveNavFocus },
            ) {
                s.searchMode = false
                if (a.liveMode) a.onToggleLive(false)
                a.onCategory("all")
            }
            Spacer(Modifier.height(4.dp))
            SidebarNavItem(
                icon = "▣", label = "Live TV",
                selected = (!s.searchMode && a.liveMode),
                focusName = "tab-live",
                modifier = Modifier
                    .focusRequester(s.liveNavFocus)
                    .onFocusChanged { if (it.isFocused) s.currentFocus = "tab-live" }
                    .focusProperties { up = s.homeNavFocus; right = s.resolveHeadFocus(); down = s.recentNavFocus },
            ) {
                s.searchMode = false
                a.onToggleLive(true)
            }
            Spacer(Modifier.height(4.dp))
            SidebarNavItem(
                icon = "▷", label = "Recent",
                selected = (!s.searchMode && !a.liveMode && a.category == "recent"),
                focusName = "nav-recent",
                modifier = Modifier
                    .focusRequester(s.recentNavFocus)
                    .onFocusChanged { if (it.isFocused) s.currentFocus = "nav-recent" }
                    .focusProperties { up = s.liveNavFocus; right = s.resolveHeadFocus(); down = s.watchedNavFocus },
            ) {
                s.searchMode = false
                if (a.liveMode) a.onToggleLive(false)
                a.onCategory("recent")
            }
            Spacer(Modifier.height(4.dp))
            SidebarNavItem(
                icon = "☰", label = "Watched",
                selected = (!s.searchMode && !a.liveMode && a.category == "watched"),
                focusName = "nav-watched",
                modifier = Modifier
                    .focusRequester(s.watchedNavFocus)
                    .onFocusChanged { if (it.isFocused) s.currentFocus = "nav-watched" }
                    .focusProperties { up = s.recentNavFocus; right = s.resolveHeadFocus(); down = s.searchNavFocus },
            ) {
                s.searchMode = false
                if (a.liveMode) a.onToggleLive(false)
                a.onCategory("watched")
            }
            Spacer(Modifier.height(4.dp))
            SidebarNavItem(
                icon = "⌕", label = "Search",
                selected = s.searchMode,
                focusName = "nav-search",
                modifier = Modifier
                    .focusRequester(s.searchNavFocus)
                    .onFocusChanged { if (it.isFocused) s.currentFocus = "nav-search" }
                    .focusProperties { up = s.watchedNavFocus; right = s.resolveHeadFocus(); down = s.settingsNavFocus },
            ) { s.searchMode = !s.searchMode }

            Spacer(Modifier.weight(1f))
            SidebarNavItem(
                icon = "⚙", label = "Settings",
                selected = false,
                focusName = "tab-settings",
                modifier = Modifier
                    .focusRequester(s.settingsNavFocus)
                    .onFocusChanged { if (it.isFocused) s.currentFocus = "tab-settings" }
                    .focusProperties { up = s.searchNavFocus; right = s.playFocus; down = s.settingsNavFocus },
            ) { a.onTab(Screen.SETTINGS) }
        }
        // Subtle vertical hairline divider (no 4-sided box around sidebar)
        Box(Modifier.width(1.dp).fillMaxHeight().background(C01.Divider))
}

@Composable
private fun HomePills(s: HomeState, a: HomeArgs) {
        // Top bar: capsule pills on left, city/weather/brand on right
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item(key = "pill-live-top") {
                    CategoryPill(
                        label = "Live TV",
                        selected = (!s.searchMode && a.liveMode),
                        focusName = "category-live-pill",
                        modifier = Modifier.focusProperties { left = s.homeNavFocus; down = s.resolveHeadFocus() },
                    ) {
                        s.searchMode = false
                        a.onToggleLive(true)
                    }
                }
                itemsIndexed(s.visibleCats, key = { _, it -> it.first }) { _, (id, label) ->
                    val catReq = s.catRequesters.getOrPut(id) { FocusRequester() }
                    DisposableEffect(id) {
                        s.attachedCats[id] = true
                        onDispose { s.attachedCats.remove(id) }
                    }
                    val isActive = !s.searchMode && !a.liveMode && id == a.category
                    val chipLabel = when (id) {
                        "all" -> "All"
                        "recent" -> "Recent"
                        "watched" -> "Watched History"
                        else -> label
                    }
                    CategoryPill(
                        label = chipLabel,
                        selected = isActive,
                        focusName = "category-$id",
                        modifier = Modifier
                            .focusRequester(catReq)
                            .onFocusChanged {
                                if (it.isFocused) {
                                    s.lastFocusedCat = id
                                    s.currentFocus = "category-$id"
                                }
                            }
                            .focusProperties { down = s.resolveHeadFocus() },
                    ) {
                        s.searchMode = false
                        if (a.liveMode) a.onToggleLive(false)
                        a.onCategory(id)
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            Text(
                a.prefs.city.ifBlank { "" },
                color = C01.TextSecondary, fontSize = 13.sp, maxLines = 1,
            )
            if (a.weather != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "☁ ${a.weather.tempC * 9 / 5 + 32}°F",
                    color = C01.TextPrimary, fontSize = 13.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1,
                )
            }
            Spacer(Modifier.width(14.dp))
            Text(
                "Sreeb",
                color = C01.TextPrimary,
                fontSize = 20.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
            )
        }

        if (a.loading) LinearProgressIndicator(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(2.dp),
            color = Color.White, trackColor = C01.Divider,
        )
        if (a.statusMsg.isNotEmpty()) Text(
            a.statusMsg, color = C01.TextSecondary, fontSize = 12.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )

        Spacer(Modifier.height(14.dp))
}

@Composable
private fun RowScope.HomeStage(s: HomeState, a: HomeArgs) {
        // -------- Center Immersive Video Stage (Overlay Scrim) --------
        var stageFocused by remember { mutableStateOf(false) }
        val stageShape = RoundedCornerShape(14.dp)
        Box(
            Modifier.weight(1f).fillMaxHeight()
                .clip(stageShape)
                .background(Color.Black)
                .border(
                    width = if (stageFocused) 1.5.dp else 1.dp,
                    color = if (stageFocused) C01.FocusRing else C01.Divider,
                    shape = stageShape,
                )
                .focusRequester(s.stageFocus)
                .onFocusChanged {
                    stageFocused = it.isFocused
                    if (it.isFocused) s.currentFocus = "home-stage"
                }
                .focusProperties {
                    up = s.resolveCatFocus()
                    down = s.playFocus
                    left = s.resolveHeadFocus()
                    right = s.stageFocus
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    if (a.liveMode) s.openLiveStage() else s.retryOrExpand()
                },
        ) {
            // Video fills the entire stage edge-to-edge
            if (a.liveMode && a.liveController != null) {
                if (a.liveController.preview != null && a.liveController.isPlaying && !a.liveController.maximized) {
                    LiveSurface(a.liveController)
                } else {
                    InitialArt("Live TV", Modifier.fillMaxSize())
                }
            } else if (s.hero != null) {
                HomePlayer(
                    s.hero!!, a.prefs, Modifier.fillMaxSize(),
                    appActive = a.appActive && !s.searchMode, startSeconds = s.stageStart,
                    playbackRate = s.playbackSpeed, ccEnabled = s.ccEnabled,
                    seekRequest = if (s.seekClip == s.hero!!.videoId) (s.seekSeq to s.seekTarget) else null,
                    retry = s.retry,
                    onPosition = { pSec, dSec ->
                        if (!s.isScrubbing && pSec >= 0.0) s.posSec = pSec
                        if (dSec > 0.0) s.durSec = dSec
                    },
                    onWatched = a.onClipWatched,
                    onStatus = { status, failed ->
                        s.playerStatus = status; s.playerFailed = failed
                        if (status.isEmpty()) {
                            s.failures.reset()
                            s.incomingResume = null
                        }
                    },
                    onAdvance = { s.advancePlayer(it) },
                )
            } else {
                InitialArt("Sreeb", Modifier.fillMaxSize())
            }

            // Subtle top-left status pill only when live or watched
            if (a.liveMode && a.liveController?.isPlaying == true) {
                Text(
                    "● LIVE",
                    color = Color.White, fontSize = 11.sp,
                    fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp,
                    modifier = Modifier.align(Alignment.TopStart)
                        .padding(14.dp)
                        .background(Color(0xCCE03E36), RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            } else if (!a.liveMode && s.hero != null && s.hero!!.videoId in a.prefs.watched) {
                Text(
                    "✓ Watched",
                    color = Color.White, fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.align(Alignment.TopStart)
                        .padding(14.dp)
                        .background(Color(0xAA0C1016), RoundedCornerShape(50))
                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }

            // Bottom cinematic gradient scrim with overlaid title, metadata, seek bar & controls
            Column(
                Modifier.align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color.Transparent,
                                0.35f to Color(0xA6080B10),
                                0.75f to Color(0xE0080B10),
                                1f to Color(0xF5080B10),
                            ),
                        ),
                    )
                    .padding(start = 22.dp, end = 22.dp, top = 46.dp, bottom = 14.dp),
            ) {
                Text(
                    if (a.liveMode) a.liveController?.preview?.name ?: "Select a live channel"
                    else s.hero?.title ?: if (a.loading) "Fetching your clips…" else if (a.prefs.watched.isNotEmpty()) "All caught up — watched clips are in Watched" else "No clips yet — press Refresh",
                    color = Color.White, fontSize = 22.sp, lineHeight = 27.sp,
                    fontWeight = FontWeight.Bold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (a.liveMode) {
                        val ch = a.liveController?.preview
                        if (ch != null) "Live  ·  ${ch.country.uppercase()}" +
                            (if (a.liveController.muted) "  ·  Muted" else "")
                        else "${a.liveChannels.size} channels available"
                    } else if (s.hero != null) {
                        val age = Logic.relativeAge(s.hero!!.publishedMs, System.currentTimeMillis())
                        s.hero!!.sourceName +
                            (if (age.isNotEmpty()) "  ·  $age" else "") +
                            "  ·  ${s.safeIdx + 1} / ${a.queue.size}"
                    } else a.diag,
                    color = Color(0xFFD0D7E2), fontSize = 12.5.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )

                if (!a.liveMode && s.hero != null) {
                    if (s.playerStatus.isNotBlank()) Text(s.playerStatus,
                        color = if (s.playerFailed) Noir.GoldLight else C01.TextSecondary,
                        fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 5.dp))
                    Spacer(Modifier.height(10.dp))
                    HomeSeekBar(s.position, s.duration, s.scrubbing, s.scrub) { target ->
                        s.seekTarget = target
                        s.seekClip = s.hero?.videoId
                        s.seekSeq++
                    }
                }

                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OverlayIconButton(
                            "⏮", focusName = "home-prev",
                            modifier = Modifier
                                .focusRequester(s.prevFocus)
                                .onFocusChanged { if (it.isFocused) s.currentFocus = "home-prev" }
                                .focusProperties {
                                    up = s.stageFocus; down = s.prevFocus
                                    left = s.resolveHeadFocus(); right = s.playFocus
                                },
                        ) {
                            if (a.liveMode && a.liveController != null && a.liveChannels.isNotEmpty()) {
                                val curIdx = a.liveChannels.indexOfFirst { it.name == a.liveController.preview?.name }
                                val prevIdx = (curIdx - 1).mod(a.liveChannels.size)
                                a.liveController.play(a.liveChannels[prevIdx])
                            } else s.heroPrev()
                        }
                        OverlayIconButton(
                            "▶",
                            focusName = "home-play",
                            modifier = Modifier
                                .focusRequester(s.playFocus)
                                .onFocusChanged { if (it.isFocused) s.currentFocus = "home-play" }
                                .focusProperties {
                                    up = s.stageFocus
                                    down = s.playFocus
                                    left = s.prevFocus
                                    right = s.nextFocus
                                },
                        ) {
                            if (a.liveMode) s.openLiveStage() else s.retryOrExpand()
                        }
                        OverlayIconButton(
                            "⏭",
                            focusName = "home-next",
                            modifier = Modifier
                                .focusRequester(s.nextFocus)
                                .onFocusChanged { if (it.isFocused) s.currentFocus = "home-next" }
                                .focusProperties {
                                    up = s.stageFocus
                                    left = s.playFocus
                                    right = if (a.liveMode) s.refreshFocus else s.ccFocus
                                },
                        ) {
                            if (a.liveMode && a.liveController != null && a.liveChannels.isNotEmpty()) {
                                val curIdx = a.liveChannels.indexOfFirst { it.name == a.liveController.preview?.name }
                                val nextIdx = (curIdx + 1).mod(a.liveChannels.size)
                                a.liveController.play(a.liveChannels[nextIdx])
                            } else s.heroAdvance()
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!a.liveMode) {
                            OverlayIconButton(
                                "CC",
                                selected = s.ccEnabled,
                                borderedBadge = true,
                                focusName = "home-cc",
                                modifier = Modifier
                                    .focusRequester(s.ccFocus)
                                    .onFocusChanged { if (it.isFocused) s.currentFocus = "home-cc" }
                                    .focusProperties {
                                        up = s.stageFocus; down = s.ccFocus
                                        left = s.nextFocus; right = s.speedFocus
                                    },
                            ) {
                                s.ccEnabled = !s.ccEnabled
                                a.prefs.ccEnabled = s.ccEnabled
                                a.onSavePrefs()
                            }
                            OverlayIconButton(
                                s.speedLabel(s.playbackSpeed),
                                focusName = "home-speed",
                                modifier = Modifier
                                    .focusRequester(s.speedFocus)
                                    .onFocusChanged { if (it.isFocused) s.currentFocus = "home-speed" }
                                    .focusProperties {
                                        up = s.stageFocus; down = s.speedFocus
                                        left = s.ccFocus; right = s.refreshFocus
                                    },
                            ) {
                                val nIdx = (s.speedOptions.indexOf(s.playbackSpeed) + 1) % s.speedOptions.size
                                s.playbackSpeed = s.speedOptions[nIdx]
                                a.prefs.playbackSpeed = s.playbackSpeed
                                a.onSavePrefs()
                            }
                        }
                        OverlayIconButton(
                            "⟳",
                            focusName = "home-refresh",
                            modifier = Modifier
                                .focusRequester(s.refreshFocus)
                                .onFocusChanged { if (it.isFocused) s.currentFocus = "home-refresh" }
                                .focusProperties {
                                    up = s.stageFocus; down = s.refreshFocus
                                    left = if (a.liveMode) s.nextFocus else s.speedFocus
                                    right = s.fullscreenFocus
                                },
                        ) { a.onRefresh() }
                        OverlayIconButton(
                            "⛶", focusName = "home-fullscreen",
                            modifier = Modifier
                                .focusRequester(s.fullscreenFocus)
                                .onFocusChanged { if (it.isFocused) s.currentFocus = "home-fullscreen" }
                                .focusProperties {
                                    up = s.stageFocus; down = s.fullscreenFocus
                                    left = s.refreshFocus; right = s.fullscreenFocus
                                },
                        ) {
                            if (a.liveMode) s.openLiveStage()
                            else if (s.hero != null) a.onPlayNewscast(s.safeIdx, s.posSec)
                        }
                    }
                }
            }
        }
}

@Composable
private fun HomeRail(s: HomeState, a: HomeArgs) {
        // -------- Right Vertical Headline / Up Next / Channel Card Rail --------
        if (a.liveMode) {
            Column(Modifier.width(262.dp).fillMaxHeight()) {
                val favCount = remember(a.liveChannels, a.prefs.favLive.size) {
                    a.liveChannels.count { Logic.normalizeLiveName(it.name) in a.prefs.favLive }
                }
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "All (${a.liveChannels.size})",
                        color = if (!s.liveFavOnly) C01.TextPrimary else C01.TextDim,
                        fontSize = 12.sp,
                        fontWeight = if (!s.liveFavOnly) FontWeight.SemiBold else FontWeight.Medium,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { s.liveFavOnly = false },
                    )
                    Text(
                        "★ Favorites ($favCount)",
                        color = if (s.liveFavOnly) C01.TextPrimary else C01.TextDim,
                        fontSize = 12.sp,
                        fontWeight = if (s.liveFavOnly) FontWeight.SemiBold else FontWeight.Medium,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { s.liveFavOnly = true },
                    )
                }
                if (s.liveFavOnly && s.displayedLiveChannels.isEmpty()) {
                    Box(
                        Modifier.weight(1f).fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(C01.Card)
                            .border(1.dp, C01.CardBorder, RoundedCornerShape(12.dp))
                            .padding(18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "No favorite channels yet.\nStar a channel in fullscreen Live TV.",
                            color = C01.TextSecondary, fontSize = 13.sp,
                        )
                    }
                } else {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        state = s.liveListState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(s.displayedLiveChannels, key = { i, ch -> "${ch.name}_$i" }) { chIdx, ch ->
                            val isActiveCh = a.liveController?.preview?.name == ch.name
                            val isFav = Logic.normalizeLiveName(ch.name) in a.prefs.favLive
                            FeedCard(
                                Modifier.fillMaxWidth().height(84.dp)
                                    .focusProperties {
                                        left = s.homeNavFocus; right = s.stageFocus
                                        if (chIdx == 0) up = s.resolveCatFocus()
                                    },
                                active = isActiveCh,
                                focusName = "live-ch-$chIdx",
                                onClick = { a.liveController?.play(ch) },
                            ) {
                                Row(
                                    Modifier.fillMaxSize().padding(9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f).fillMaxHeight().padding(end = 10.dp)) {
                                        Text(
                                            (if (isActiveCh) "● Live  ·  " else "") +
                                                (if (isFav) "★ " else "") + ch.country.uppercase(),
                                            color = if (isActiveCh) Color(0xFFFF6B63) else C01.TextSecondary,
                                            fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            ch.name, color = C01.TextPrimary, fontSize = 14.sp,
                                            lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.weight(1f))
                                        Text("CH ${chIdx + 1}", color = C01.TextDim, fontSize = 11.sp, maxLines = 1)
                                    }
                                    ChannelLogo(
                                        ch.name, ch.logo,
                                        Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)),
                                        initialSize = 18.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Column(Modifier.width(262.dp).fillMaxHeight()) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Headlines",
                        color = if (s.rightRailTab == "headlines") C01.TextPrimary else C01.TextDim,
                        fontSize = 12.sp,
                        fontWeight = if (s.rightRailTab == "headlines") FontWeight.SemiBold else FontWeight.Medium,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { s.rightRailTab = "headlines" },
                    )
                    Text(
                        "Up Next (${a.queue.size})",
                        color = if (s.rightRailTab == "upnext") C01.TextPrimary else C01.TextDim,
                        fontSize = 12.sp,
                        fontWeight = if (s.rightRailTab == "upnext") FontWeight.SemiBold else FontWeight.Medium,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { s.rightRailTab = "upnext" },
                    )
                }
                if (s.rightRailTab == "upnext") {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        state = s.upNextListState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(
                            a.queue.withIndex().filter { (i, c) ->
                                a.category == "watched" || i == s.safeIdx ||
                                    c.videoId !in a.prefs.watched
                            },
                            key = { _, iv -> "${iv.value.videoId}_${iv.index}" },
                        ) { _, iv ->
                            val idx = iv.index; val c = iv.value
                            val isCurrent = idx == s.safeIdx
                            val isWatched = c.videoId in a.prefs.watched
                            val age = Logic.relativeAge(c.publishedMs, System.currentTimeMillis())
                            FeedCard(
                                Modifier.fillMaxWidth().height(78.dp)
                                    .focusProperties {
                                        left = s.homeNavFocus; right = s.stageFocus
                                        if (idx == 0) up = s.resolveCatFocus()
                                    },
                                active = isCurrent,
                                focusName = "upnext-$idx",
                                onClick = { a.onHeroIdx(idx) },
                            ) {
                                Row(
                                    Modifier.fillMaxSize().padding(9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp)) {
                                        Text(
                                            (if (isCurrent) "▶ Playing  ·  " else if (isWatched) "✓ " else "") + c.sourceName,
                                            color = C01.TextSecondary,
                                            fontSize = 11.sp, fontWeight = FontWeight.Medium,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            c.title, color = C01.TextPrimary, fontSize = 11.5.sp,
                                            lineHeight = 14.5.sp, fontWeight = FontWeight.SemiBold,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.weight(1f))
                                        if (age.isNotEmpty()) {
                                            Text(age, color = C01.TextDim, fontSize = 11.sp, maxLines = 1)
                                        }
                                    }
                                    Box(
                                        Modifier.width(64.dp).height(52.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(C01.Canvas),
                                    ) {
                                        val thumb = c.thumb.ifBlank { "https://i.ytimg.com/vi/${c.videoId}/hqdefault.jpg" }
                                        NetImage(thumb, Modifier.fillMaxSize())
                                    }
                                }
                            }
                        }
                    }
                } else if (s.visibleHeadlines.isEmpty()) {
                    Box(
                        Modifier.weight(1f).fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(C01.Card)
                            .border(1.dp, C01.CardBorder, RoundedCornerShape(12.dp))
                            .padding(18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            a.headlineNotice.ifBlank {
                                "No headlines yet — Refresh to load." },
                            color = C01.TextSecondary, fontSize = 13.sp,
                        )
                    }
                } else {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        state = s.headlineListState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (a.headlineNotice.isNotBlank()) {
                            item(key = "headline-notice") {
                                Box(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(C01.Card)
                                        .border(1.dp, C01.CardBorder, RoundedCornerShape(12.dp))
                                        .padding(14.dp),
                                ) {
                                    Text(
                                        a.headlineNotice,
                                        color = C01.TextSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                        itemsIndexed(
                            s.visibleHeadlines,
                            key = { idx, h -> "${Logic.headlineKey(h)}_$idx" },
                        ) { idx, h ->
                            val headReq = s.headRequesters.getOrPut(idx) { FocusRequester() }
                            DisposableEffect(idx) {
                                s.attachedHeads[idx] = true
                                onDispose { s.attachedHeads.remove(idx) }
                            }
                            val isPlayingHeadline =
                                (a.playingHeadlineKey.isNotBlank() &&
                                    Logic.headlineKey(h) == a.playingHeadlineKey) ||
                                (s.hero != null &&
                                    a.headlineMatches[Logic.headlineKey(h)]?.clip?.videoId == s.hero!!.videoId)
                            val age = Logic.relativeAge(h.publishedMs, System.currentTimeMillis())
                            FeedCard(
                                Modifier.fillMaxWidth().height(78.dp)
                                    .focusRequester(headReq)
                                    .focusProperties {
                                        left = s.homeNavFocus; right = s.stageFocus
                                        if (idx == 0) up = s.resolveCatFocus()
                                    },
                                active = isPlayingHeadline,
                                focusName = "headline-$idx",
                                onFocus = { f ->
                                    if (f) {
                                        s.focusedHeadline = h
                                        s.lastFocusedHead = idx
                                        s.currentFocus = "headline-$idx"
                                        a.onHeadlineFocused(h, idx)
                                    }
                                },
                                onClick = {
                                    val key = Logic.headlineKey(h)
                                    val now = System.currentTimeMillis()
                                    val isDoubleClick = (key == s.lastHeadlineClickKey && now - s.lastHeadlineClickMs < 650L)
                                    s.lastHeadlineClickKey = key
                                    s.lastHeadlineClickMs = now
                                    if (isDoubleClick && s.hero != null) {
                                        a.onPlayNewscast(s.safeIdx, s.posSec)
                                    } else {
                                        a.onHeadline(h)
                                    }
                                },
                            ) {
                                Row(
                                    Modifier.fillMaxSize().padding(9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp)) {
                                        val hMatch = a.headlineMatches[Logic.headlineKey(h)]
                                        Text(
                                            (if (isPlayingHeadline) "▶ Playing  ·  "
                                             else "▶ Video  ·  ") + h.source,
                                            color = C01.TextSecondary,
                                            fontSize = 11.sp, fontWeight = FontWeight.Medium,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            h.title, color = C01.TextPrimary, fontSize = 11.5.sp,
                                            lineHeight = 14.5.sp, fontWeight = FontWeight.SemiBold,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.weight(1f))
                                        if (age.isNotEmpty()) {
                                            Text(age, color = C01.TextDim, fontSize = 11.sp, maxLines = 1)
                                        }
                                    }
                                    Box(
                                        Modifier.width(64.dp).height(52.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(C01.Canvas),
                                    ) {
                                        if (h.thumb.isNotBlank()) {
                                            NetImage(h.thumb, Modifier.fillMaxSize())
                                        } else {
                                            InitialArt(h.source, Modifier.fillMaxSize())
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
}

@Composable
private fun HomeSearch(s: HomeState, a: HomeArgs) {
        // ---------------- Search Overlay (Concept 01) ----------------
        if (s.searchMode) {
            val q = s.searchQuery.trim()
            val clipPool = a.allClips.ifEmpty { a.queue }
            val matches by produceState(HomeSearchResults(), q, a.liveChannels, clipPool, a.headlines) {
                if (q.isNotEmpty()) delay(120)
                value = withContext(Dispatchers.Default) {
                    HomeSearchResults(
                        a.liveChannels.asSequence().filter { q.isEmpty() ||
                            it.name.contains(q, true) || it.country.contains(q, true) }
                            .take(if (q.isEmpty()) 10 else 20).toList(),
                        clipPool.asSequence().filter {
                            it.videoId !in a.prefs.watched &&
                            (q.isEmpty() ||
                            it.title.contains(q, true) || it.sourceName.contains(q, true)) }
                            .take(if (q.isEmpty()) 12 else 30).toList(),
                        a.headlines.asSequence().filter { q.isEmpty() ||
                            it.title.contains(q, true) || it.source.contains(q, true) }
                            .take(if (q.isEmpty()) 12 else 30).toList(),
                        query = q,
                    )
                }
            }
            val (matchedChannels, matchedClips, matchedHeadlines) =
                matches.takeIf { it.query == q } ?: HomeSearchResults()
            Box(
                Modifier.fillMaxSize()
                    .padding(start = 169.dp)
                    .background(Color(0xF50C1016))
                    .padding(22.dp),
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = s.searchQuery,
                            onValueChange = { s.searchQuery = it },
                            placeholder = { Text("Search clips, headlines, or live channels…", color = C01.TextSecondary) },
                            singleLine = true,
                            shape = RoundedCornerShape(50),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = C01.TextPrimary,
                                unfocusedTextColor = C01.TextPrimary,
                                focusedBorderColor = C01.FocusRing,
                                unfocusedBorderColor = C01.PillBorder,
                                cursorColor = Color.White,
                                focusedContainerColor = C01.Card,
                                unfocusedContainerColor = C01.Card,
                            ),
                            modifier = Modifier.weight(1f).focusRequester(s.searchFieldFocus),
                        )
                        if (s.searchQuery.isNotEmpty()) {
                            CategoryPill("Clear", selected = false, focusName = "search-clear") {
                                s.searchQuery = ""
                            }
                        }
                        CategoryPill("✕ Close", selected = false, focusName = "search-close") {
                            s.searchMode = false
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (matchedChannels.isNotEmpty()) {
                            item(key = "hdr-live") {
                                Text(
                                    "LIVE CHANNELS (${matchedChannels.size})",
                                    color = C01.TextSecondary, fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                                )
                            }
                            itemsIndexed(matchedChannels, key = { i, ch -> "srch_ch_${ch.name}_$i" }) { _, ch ->
                                val isFav = Logic.normalizeLiveName(ch.name) in a.prefs.favLive
                                FeedCard(
                                    Modifier.fillMaxWidth().height(68.dp),
                                    onClick = {
                                        s.searchMode = false
                                        a.liveController?.play(ch)
                                        a.onToggleLive(true)
                                    },
                                ) {
                                    Row(
                                        Modifier.fillMaxSize().padding(horizontal = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ChannelLogo(ch.name, ch.logo, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)), initialSize = 14.sp)
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(ch.name, color = C01.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text((if (isFav) "★ Favorite  ·  " else "") + "Live  ·  ${ch.country.uppercase()}", color = C01.TextSecondary, fontSize = 11.5.sp, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                        if (matchedClips.isNotEmpty()) {
                            item(key = "hdr-clips") {
                                Text(
                                    "VIDEO CLIPS (${matchedClips.size})",
                                    color = C01.TextSecondary, fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                                )
                            }
                            itemsIndexed(matchedClips, key = { i, c -> "srch_c_${c.videoId}_$i" }) { _, c ->
                                FeedCard(
                                    Modifier.fillMaxWidth().height(72.dp),
                                    onClick = {
                                        s.searchMode = false
                                        a.onPlayClip(c)
                                    },
                                ) {
                                    Row(
                                        Modifier.fillMaxSize().padding(horizontal = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(Modifier.width(76.dp).height(48.dp).clip(RoundedCornerShape(6.dp)).background(C01.Canvas)) {
                                            val thumb = c.thumb.ifBlank { "https://i.ytimg.com/vi/${c.videoId}/hqdefault.jpg" }
                                            NetImage(thumb, Modifier.fillMaxSize())
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(c.title, color = C01.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(c.sourceName + (if (c.videoId in a.prefs.watched) "  ·  ✓ Watched" else ""), color = C01.TextSecondary, fontSize = 11.5.sp, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                        if (matchedHeadlines.isNotEmpty()) {
                            item(key = "hdr-heads") {
                                Text(
                                    "HEADLINES (${matchedHeadlines.size})",
                                    color = C01.TextSecondary, fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                                )
                            }
                            itemsIndexed(matchedHeadlines, key = { i, h -> "srch_h_${Logic.headlineKey(h)}_$i" }) { _, h ->
                                FeedCard(
                                    Modifier.fillMaxWidth().height(72.dp),
                                    onClick = {
                                        s.searchMode = false
                                        a.onHeadline(h)
                                    },
                                ) {
                                    Row(
                                        Modifier.fillMaxSize().padding(horizontal = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(Modifier.width(76.dp).height(48.dp).clip(RoundedCornerShape(6.dp)).background(C01.Canvas)) {
                                            if (h.thumb.isNotBlank()) NetImage(h.thumb, Modifier.fillMaxSize())
                                            else InitialArt(h.source, Modifier.fillMaxSize())
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(h.title, color = C01.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(h.source, color = C01.TextSecondary, fontSize = 11.5.sp, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                        if (matchedChannels.isEmpty() && matchedClips.isEmpty() && matchedHeadlines.isEmpty()) {
                            item(key = "empty-srch") {
                                Text(
                                    if (matches.query != q) "Searching…" else "No matches for \"$q\".",
                                    color = C01.TextSecondary, fontSize = 14.sp,
                                    modifier = Modifier.padding(top = 24.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
}

// ---------------- Setup: fixed bottom bar, Back walks steps ----------------

/** Preset places per country: city, region/state, lat/lon (weather). */
val cityPresets: Map<String, List<Triple<String, String, Pair<Double, Double>>>> = mapOf(
    "US" to listOf(
        Triple("Bloomington", "Indiana", 39.1653 to -86.5264),
        Triple("Indianapolis", "Indiana", 39.7684 to -86.1581),
        Triple("Chicago", "Illinois", 41.8781 to -87.6298),
        Triple("New York", "New York", 40.7128 to -74.0060),
        Triple("Los Angeles", "California", 34.0522 to -118.2437),
        Triple("Houston", "Texas", 29.7604 to -95.3698),
        Triple("Miami", "Florida", 25.7617 to -80.1918),
        Triple("Atlanta", "Georgia", 33.7490 to -84.3880),
        Triple("Seattle", "Washington", 47.6062 to -122.3321),
        Triple("Denver", "Colorado", 39.7392 to -104.9903),
        Triple("Phoenix", "Arizona", 33.4484 to -112.0740),
        Triple("Boston", "Massachusetts", 42.3601 to -71.0589),
    ),
    "LY" to listOf(
        Triple("Tripoli", "Tripoli", 32.8966 to 13.1913),
        Triple("Benghazi", "Benghazi", 32.1167 to 20.0667),
        Triple("Misrata", "Misrata", 32.3754 to 15.0925),
    ),
    "EG" to listOf(
        Triple("Cairo", "Cairo", 30.0444 to 31.2357),
        Triple("Alexandria", "Alexandria", 31.2001 to 29.9187),
    ),
    "SA" to listOf(
        Triple("Riyadh", "Riyadh", 24.7136 to 46.6753),
        Triple("Jeddah", "Makkah", 21.4858 to 39.1925),
    ),
    "AE" to listOf(
        Triple("Dubai", "Dubai", 25.2048 to 55.2708),
        Triple("Abu Dhabi", "Abu Dhabi", 24.4539 to 54.3773),
        Triple("Sharjah", "Sharjah", 25.3463 to 55.4209),
    ),
    "QA" to listOf(Triple("Doha", "Doha", 25.2854 to 51.5310)),
    "GB" to listOf(
        Triple("London", "London", 51.5074 to -0.1278),
        Triple("Manchester", "Greater Manchester", 53.4808 to -2.2426),
    ),
    "CA" to listOf(
        Triple("Toronto", "Ontario", 43.6532 to -79.3832),
        Triple("Vancouver", "British Columbia", 49.2827 to -123.1207),
        Triple("Montreal", "Quebec", 45.5017 to -73.5673),
    ),
    "DE" to listOf(
        Triple("Berlin", "Berlin", 52.5200 to 13.4050),
        Triple("Munich", "Bavaria", 48.1351 to 11.5820),
    ),
    "FR" to listOf(
        Triple("Paris", "Île-de-France", 48.8566 to 2.3522),
        Triple("Lyon", "Auvergne-Rhône-Alpes", 45.7640 to 4.8357),
    ),
    "TR" to listOf(
        Triple("Istanbul", "Istanbul", 41.0082 to 28.9784),
        Triple("Ankara", "Ankara", 39.9334 to 32.8597),
    ),
    "IN" to listOf(
        Triple("New Delhi", "Delhi", 28.6139 to 77.2090),
        Triple("Mumbai", "Maharashtra", 19.0760 to 72.8777),
    ),
    "PK" to listOf(
        Triple("Karachi", "Sindh", 24.8607 to 67.0011),
        Triple("Lahore", "Punjab", 31.5204 to 74.3587),
        Triple("Islamabad", "Islamabad", 33.7294 to 73.0931),
    ),
)

@Composable
fun SetupScreen(
    prefs: UserPrefs, nav: Logic.SetupNav,
    onNav: (Logic.SetupNav) -> Unit, onFinish: () -> Unit, onExit: () -> Unit,
    onSkip: () -> Unit = onExit,
) {
    val ctx = LocalContext.current
    var detected by remember { mutableStateOf<String?>(null) }
    var detectRequest by remember { mutableIntStateOf(0) }
    var handledDetectRequest by remember { mutableIntStateOf(0) }
    var bump by remember { mutableIntStateOf(0) }
    val nextFocus = remember { FocusRequester() }
    val exitFocus = remember { FocusRequester() }
    val skipFocus = remember { FocusRequester() }
    val step = nav.step

    fun goNext() {
        if (step == 1) Logic.confirmPlace(prefs, prefs.city, prefs.region)
        val n = nav.next()
        if (n == null) onFinish() else onNav(n)
    }
    fun goBack() {
        val b = nav.back()
        if (b == null) onExit() else onNav(b)
    }

    // Back key walks setup steps; step 1 Back exits, selections kept.
    DisposableEffect(nav) {
        KeyBus.handler = { code ->
            if (code == KeyEvent.KEYCODE_BACK) { goBack(); true } else false
        }
        onDispose { KeyBus.handler = null }
    }
    // Next/Done is focused on every step: always reachable, never off-screen.
    LaunchedEffect(step, nav.singleStep) {
        repeat(4) {
            try { nextFocus.requestFocus(); return@LaunchedEffect } catch (_: Exception) { }
            delay(100)
        }
    }

    LaunchedEffect(step, detectRequest) {
        if (step != 1 || detectRequest == handledDetectRequest) return@LaunchedEffect
        handledDetectRequest = detectRequest
        val before = bump
        detected = "Looking up approximate city…"
        val geo = Repository.detectLocation()
        if (geo != null && before == bump && (geo.country == prefs.country)) {
            detected = "Suggested: ${geo.city}, ${geo.region} (${geo.country})"
            if (!prefs.placeConfirmed && Logic.applyDetectedPlace(prefs, geo.city, geo.region,
                    geo.country, geo.lat, geo.lon)) bump++
        } else if (geo != null) {
            detected = "Suggested: ${geo.city}, ${geo.region} (${geo.country}). Your selection was kept."
        } else detected = "Could not detect a city. Pick a preset or type your place."
    }

    Column(Modifier.fillMaxSize().background(Noir.Ink)
        .padding(horizontal = Noir.Margin, vertical = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sreeb ", fontFamily = Noir.Serif, fontSize = 26.sp,
                fontWeight = FontWeight.SemiBold, color = Noir.Ivory)
            Text("سريب", fontSize = 23.sp, color = Noir.Gold,
                fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(18.dp))
            Text("SET UP YOUR NEWSCAST", color = Noir.Muted, fontSize = 13.sp,
                letterSpacing = 3.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(
                if (nav.singleStep) setupStepNames[step]
                else "Step ${step + 1} of ${setupStepNames.size} · ${setupStepNames[step]}",
                color = Noir.GoldLight, fontSize = 15.sp)
        }
        // Progress rule
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(2.dp).background(Noir.Line)) {
            Box(Modifier.fillMaxWidth((step + 1f) / setupStepNames.size)
                .height(2.dp).background(Noir.Gold))
        }
        Spacer(Modifier.height(14.dp))

        // Content takes the space between header and the fixed bottom bar;
        // long lists scroll inside it and can never push Next off-screen.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(bump, step) {
                when (step) {
                    0 -> Column(Modifier.fillMaxSize()) {
                        Text("Detected: ${detected ?: "detecting…"} — confirm below, " +
                            "or pick another country. Its local + national news " +
                            "joins your newscast.",
                            fontSize = 16.sp, color = Noir.IvorySoft)
                        Spacer(Modifier.height(12.dp))
                        LazyColumn(Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(Countries.all.chunked(3)) { row ->
                                Row(horizontalArrangement =
                                    Arrangement.spacedBy(10.dp)) {
                                    row.forEach { c ->
                                        FanousButton(
                                            "${c.flag} ${c.nameEn} ${c.nameAr}",
                                            selected = prefs.country == c.code,
                                        ) {
                                            Logic.applyCountry(prefs, c.code); bump++
                                        }
                                    }
                                }
                            }
                        }
                    }
                    1 -> Column(Modifier.fillMaxSize()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FanousButton("Detect approximate city", compact = true) { detectRequest++ }
                            Spacer(Modifier.width(10.dp))
                            Text(detected ?: "Optional: looks up your IP address with ipapi.co.",
                                fontSize = 13.sp, color = Noir.GoldLight,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Text("Your place: ${prefs.city}, ${prefs.region} " +
                            "(${Countries.byCode(prefs.country).nameEn})" +
                            (if (prefs.placeConfirmed)
                                " — confirmed, auto-detect will not change it."
                            else " — tap a city to confirm it, or type your own."),
                            fontSize = 17.sp, color = Noir.Ivory,
                            modifier = Modifier.padding(top = 4.dp))
                        Spacer(Modifier.height(12.dp))
                        val presets = cityPresets[prefs.country] ?: emptyList()
                        LazyRow(horizontalArrangement =
                            Arrangement.spacedBy(10.dp)) {
                            items(presets) { (c, r, ll) ->
                                FanousButton("$c, $r",
                                    selected = prefs.city == c &&
                                        prefs.region == r) {
                                    Logic.confirmPlace(prefs, c, r,
                                        ll.first, ll.second)
                                    bump++
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        var cityText by remember { mutableStateOf(prefs.city) }
                        var regionText by remember { mutableStateOf(prefs.region) }
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(cityText, { cityText = it },
                                label = { Text("City") },
                                singleLine = true,
                                modifier = Modifier.width(260.dp))
                            OutlinedTextField(regionText, { regionText = it },
                                label = { Text("State / region") },
                                singleLine = true,
                                modifier = Modifier.width(260.dp))
                            FanousButton("Use typed place") {
                                val coordinates = presets.firstOrNull { (city, region) ->
                                    city.equals(cityText.trim(), true) && region.equals(regionText.trim(), true)
                                }?.third
                                Logic.confirmPlace(prefs, cityText, regionText, coordinates?.first, coordinates?.second)
                                bump++
                                Toast.makeText(ctx,
                                    if (Logic.validCoordinates(prefs.lat, prefs.lon)) "Place set to ${prefs.city}, ${prefs.region}"
                                    else "Place saved for news. Pick a city preset for local weather.",
                                    Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    2 -> Column(Modifier.fillMaxSize()) {
                        Text("Separate from where you live — their national " +
                            "news joins your newscast.",
                            color = Noir.IvorySoft, fontSize = 16.sp)
                        Spacer(Modifier.height(12.dp))
                        LazyColumn(Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(Countries.all.filter { it.code != prefs.country }
                                .chunked(3)) { row ->
                                Row(horizontalArrangement =
                                    Arrangement.spacedBy(10.dp)) {
                                    row.forEach { c ->
                                        FanousButton(
                                            "${c.flag} ${c.nameEn} ${c.nameAr}",
                                            selected = c.code in prefs.followCountries,
                                        ) {
                                            Logic.applyFollow(prefs, c.code,
                                                c.code !in prefs.followCountries)
                                            bump++
                                        }
                                    }
                                }
                            }
                        }
                    }
                    3 -> Column(Modifier.fillMaxSize()) {
                        Text("Sources in these languages can join your newscast.",
                            color = Noir.IvorySoft, fontSize = 16.sp)
                        Spacer(Modifier.height(12.dp))
                        LazyRow(horizontalArrangement =
                            Arrangement.spacedBy(10.dp)) {
                            items(LanguageNames.entries.toList()) { (code, label) ->
                                FanousButton(label,
                                    selected = code in prefs.languages) {
                                    toggle(prefs.languages, code); bump++
                                }
                            }
                        }
                    }
                    4 -> Column(Modifier.fillMaxSize()) {
                        Text("What do you want more of?",
                            color = Noir.IvorySoft, fontSize = 16.sp)
                        Spacer(Modifier.height(12.dp))
                        val topics = listOf("local", "national", "world",
                            "business", "tech", "sports", "weather",
                            "entertainment")
                        LazyRow(horizontalArrangement =
                            Arrangement.spacedBy(10.dp)) {
                            items(topics) { t ->
                                FanousButton(
                                    t.replaceFirstChar { it.uppercase() },
                                    selected = t in prefs.topics) {
                                    toggle(prefs.topics, t); bump++
                                }
                            }
                        }
                    }
                    5 -> SourcesList(prefs, Modifier.fillMaxSize()) { bump++ }
                    6 -> Column(Modifier.fillMaxSize()) {
                        Text("How much local vs world in My Newscast?",
                            color = Noir.IvorySoft, fontSize = 16.sp)
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf("Mostly local", "More local", "Balanced",
                                "More world", "Mostly world")
                                .forEachIndexed { i, label ->
                                    FanousButton(label,
                                        selected = prefs.balance == i) {
                                        prefs.balance = i; bump++
                                    }
                                }
                        }
                        Text("Change anytime in Settings.",
                            color = Noir.Muted, fontSize = 14.sp,
                            modifier = Modifier.padding(top = 12.dp))
                    }
                }
            }
        }

        // FIXED bottom bar: always visible on every step.
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Noir.Line))
        Row(Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            FanousButton(
                if (nav.singleStep) "← Back to Settings"
                else if (step == 0) "← Exit setup" else "← Back",
                focusName = "setup-back",
                modifier = Modifier.focusRequester(exitFocus)
                    .focusProperties {
                        left = exitFocus
                        right = if (nav.singleStep) nextFocus else skipFocus
                    }) { goBack() }
            Spacer(Modifier.width(12.dp))
            if (!nav.singleStep)
                FanousButton("Skip for now", focusName = "setup-skip",
                    modifier = Modifier.focusRequester(skipFocus)
                        .focusProperties {
                            left = exitFocus; right = nextFocus
                        }) { onSkip() }
            Spacer(Modifier.weight(1f))
            Text(
                if (nav.singleStep) setupStepNames[step]
                else "Step ${step + 1} of ${setupStepNames.size} · ${setupStepNames[step]}",
                color = Noir.Muted, fontSize = 14.sp, letterSpacing = 1.sp)
            Spacer(Modifier.width(18.dp))
            FanousButton(
                if (nav.isLast) "Done — start watching" else "Next →",
                primary = true, focusName = "setup-next",
                modifier = Modifier.focusRequester(nextFocus)
                    .focusProperties {
                        right = nextFocus
                        left = if (nav.singleStep) exitFocus else skipFocus
                    }) { goNext() }
        }
    }
}

fun toggle(set: MutableSet<String>, v: String) {
    if (v in set) set.remove(v) else set.add(v)
}

@Composable
fun SourcesList(prefs: UserPrefs, modifier: Modifier = Modifier,
                onChanged: () -> Unit) {
    val groups = Logic.groupedSources(prefs)
    if (groups.isEmpty()) {
        Text("No sources for this country/language yet — go Back and add a " +
            "language or follow a country.",
            color = Noir.IvorySoft, fontSize = 16.sp)
        return
    }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((header, sources) in groups) {
            item(key = "h_$header") {
                SectionHeading(header,
                    Modifier.padding(top = 14.dp, bottom = 6.dp))
            }
            items(sources, key = { it.id }) { src ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .frostSurface(Noir.ButtonRadius)
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                ) {
                    Text(
                        src.name + if (src.region.isNotBlank())
                            "  (${src.region})" else "",
                        modifier = Modifier.weight(1f), fontSize = 16.sp,
                        color = if (src.id in prefs.hiddenSources)
                            Noir.Muted else Noir.Ivory,
                    )
                    FanousButton("On",
                        selected = src.id in prefs.enabledSources &&
                            src.id !in prefs.hiddenSources) {
                        if (src.id in prefs.enabledSources)
                            prefs.enabledSources.remove(src.id)
                        else {
                            prefs.enabledSources.add(src.id)
                            prefs.hiddenSources.remove(src.id)
                        }
                        onChanged()
                    }
                    Spacer(Modifier.width(8.dp))
                    FanousButton("★ Favorite",
                        selected = src.id in prefs.starredSources) {
                        toggle(prefs.starredSources, src.id); onChanged()
                    }
                    Spacer(Modifier.width(8.dp))
                    FanousButton("Hide",
                        selected = src.id in prefs.hiddenSources) {
                        toggle(prefs.hiddenSources, src.id); onChanged()
                    }
                }
            }
        }
    }
}

// ---------------- Settings ----------------

@Composable
fun SettingsScreen(
    prefs: UserPrefs, diag: String, weather: Repository.Weather?,
    onTab: (Screen) -> Unit, onBack: () -> Unit,
    onRedoSetup: () -> Unit, onSetupStep: (Int) -> Unit,
    onResetLearning: () -> Unit, onClearWatched: () -> Unit, onSave: () -> Unit,
) {
    var showYouTubeSignIn by remember { mutableStateOf(false) }
    var ytSignedIn by remember { mutableStateOf(YouTubeSession.isSignedIn()) }
    val signInOpen by rememberUpdatedState(showYouTubeSignIn)
    DisposableEffect(Unit) {
        KeyBus.handler = { code ->
            if (code == KeyEvent.KEYCODE_BACK) {
                if (signInOpen) {
                    showYouTubeSignIn = false
                    ytSignedIn = YouTubeSession.isSignedIn()
                } else onBack()
                true
            } else false
        }
        onDispose { KeyBus.handler = null }
    }
    if (showYouTubeSignIn) {
        YouTubeSignInScreen {
            showYouTubeSignIn = false
            ytSignedIn = YouTubeSession.isSignedIn()
        }
        return
    }
    val tabFocus = remember { TopTabFocus() }
    val firstFocus = remember { FocusRequester() }
    var firstAttached by remember { mutableStateOf(false) }
    var settingsFocusSeen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(6) {
            if (settingsFocusSeen) return@LaunchedEffect
            try { firstFocus.requestFocus() } catch (_: Exception) { }
            delay(120)
        }
    }
    Column(Modifier.fillMaxSize().background(Noir.Ink)
        .padding(horizontal = Noir.Margin, vertical = 10.dp)) {
        TopBar(prefs, weather)
        Spacer(Modifier.height(6.dp))
        TopTabs(
            Screen.SETTINGS,
            tabFocus = tabFocus,
            downTarget = { if (firstAttached) firstFocus else FocusRequester.Default },
            onTab = onTab,
        )
        Spacer(Modifier.height(10.dp))
        Text("Settings", fontFamily = Noir.Serif, fontSize = 30.sp,
            fontWeight = FontWeight.SemiBold, color = Noir.Ivory)
        Text("Place: ${prefs.city}, ${prefs.region} " +
            "(${Countries.byCode(prefs.country).nameEn}) · " +
            "Languages: ${prefs.languages.joinToString()} · " +
            "Watched clips remembered: ${prefs.watched.size}",
            color = Noir.Muted, fontSize = 14.sp,
            modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(16.dp))
        LazyColumn(Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                DisposableEffect("redoSetup") {
                    firstAttached = true
                    onDispose { firstAttached = false }
                }
                FanousButton("Redo setup (all steps)", primary = true,
                    focusName = "settings-redo",
                    modifier = Modifier
                        .focusRequester(firstFocus)
                        .onFocusChanged { if (it.isFocused) settingsFocusSeen = true }
                        .focusProperties {
                            up = tabFocus.settings
                            left = firstFocus; right = firstFocus
                        }) {
                    onRedoSetup()
                }
            }
            item {
                SectionHeading("Change one thing",
                    Modifier.padding(top = 10.dp, bottom = 2.dp))
            }
            itemsIndexed(setupStepNames) { idx, name ->
                Row(Modifier.fillMaxWidth()
                    .frostSurface(Noir.ButtonRadius)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(name, color = Noir.Ivory, fontSize = 16.sp,
                        modifier = Modifier.weight(1f))
                    FanousButton("Change", focusName = "settings-change-$idx") { onSetupStep(idx) }
                }
            }
            item {
                SectionHeading("Learning", Modifier.padding(top = 10.dp))
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FanousButton("Reset learning", focusName = "settings-reset") { onResetLearning() }
                    FanousButton("Clear watched history", focusName = "settings-clear") { onClearWatched() }
                }
            }
            item {
                SectionHeading("Newscast player",
                    Modifier.padding(top = 10.dp, bottom = 2.dp))
            }
            item {
                var variant by remember { mutableIntStateOf(prefs.playerVariant) }
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FanousButton("Player B — youtube-nocookie (default)",
                            focusName = "settings-player-b",
                            selected = variant == 1) {
                            variant = 1; prefs.playerVariant = 1
                            prefs.playerVariantChosen = true; onSave()
                        }
                        FanousButton("Player A — youtube.com",
                            focusName = "settings-player-a",
                            selected = variant == 0) {
                            variant = 0; prefs.playerVariant = 0
                            prefs.playerVariantChosen = true; onSave()
                        }
                    }
                    Text("Player B is the default — it plays on this TV. " +
                        "If My Newscast has sound but no picture, switch " +
                        "player and play again.",
                        color = Noir.Muted, fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp))
                }
            }
            item {
                SectionHeading("YouTube account (optional)",
                    Modifier.padding(top = 10.dp, bottom = 2.dp))
            }
            item {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FanousButton(
                            if (ytSignedIn) "YouTube: signed in ✓"
                            else "Sign in to YouTube",
                            focusName = "settings-youtube-signin",
                            selected = ytSignedIn) {
                            showYouTubeSignIn = true
                        }
                        if (ytSignedIn) FanousButton("Sign out",
                            focusName = "settings-youtube-signout") {
                            YouTubeSession.signOut {
                                ytSignedIn = YouTubeSession.isSignedIn()
                            }
                        }
                    }
                    Text("Optional. Signing in clears YouTube's " +
                        "\"confirm you're not a bot\" block. Google " +
                        "handles the login; Sreeb never sees your " +
                        "password and the session stays on this TV. " +
                        "The app works signed out too.",
                        color = Noir.Muted, fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp))
                }
            }
            item {
                Text(diag, color = Noir.Caption, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 14.dp))
                Text(
                    "Sreeb سريب v1.25 — clips play in YouTube's official player " +
                        "from official channels; live channels from the " +
                        "iptv-org public directory; headlines from publisher " +
                        "RSS. Account optional; session stays on this TV.",
                    color = Noir.Muted, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 6.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Noir.Line))
        Row(Modifier.padding(top = 12.dp)) {
            FanousButton("← Back to Home", primary = true, focusName = "settings-back") { onBack() }
        }
    }
}



private data class HomeSearchResults(
    val channels: List<LiveChannel> = emptyList(),
    val clips: List<Clip> = emptyList(),
    val headlines: List<Headline> = emptyList(),
    val query: String? = null,
)

@Composable
internal fun HomeSeekBar(position: MutableDoubleState, duration: DoubleState,
    scrubbing: MutableState<Boolean>, scrub: MutableFloatState, onSeek: (Double) -> Unit) {
    var posSec by position
    val durSec by duration
    var isScrubbing by scrubbing
    var scrubValue by scrub
    val maxDur = durSec.toFloat().coerceAtLeast(1f)
    val frac = ((if (isScrubbing) scrubValue else posSec.toFloat()) / maxDur).coerceIn(0f, 1f)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            Logic.formatClock(if (isScrubbing) scrubValue.toDouble() else posSec),
            color = Color(0xFFE0E6EE), fontSize = 11.sp,
            modifier = Modifier.width(38.dp),
        )
        Box(
            Modifier.weight(1f).height(20.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            // Slim custom white scrubber matching Concept 01
            Slider(
                value = (if (isScrubbing) scrubValue else posSec.toFloat()).coerceIn(0f, maxDur),
                onValueChange = { v ->
                    isScrubbing = true
                    scrubValue = v
                },
                onValueChangeFinished = {
                    val target = scrubValue.toDouble().coerceAtLeast(0.0)
                    posSec = target
                    isScrubbing = false
                    onSeek(target)
                },
                valueRange = 0f..maxDur,
                enabled = durSec > 0.0,
                colors = SliderDefaults.colors(
                    thumbColor = Color.Transparent,
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().height(20.dp),
            )
            Box(
                Modifier.fillMaxWidth().height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.28f)),
            ) {
                Box(
                    Modifier.fillMaxWidth(frac).fillMaxHeight()
                        .background(Color.White),
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (frac > 0.001f) Spacer(Modifier.weight(frac))
                Box(
                    Modifier.size(10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.White),
                )
                if (frac < 0.999f) Spacer(Modifier.weight(1f - frac))
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            if (durSec > 0.0) Logic.formatClock(durSec) else "--:--",
            color = Color(0xFFE0E6EE), fontSize = 11.sp,
        )
    }
}
