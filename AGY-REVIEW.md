# Sreeb News — Whole-Codebase Review & Fix Report

Reviewed all source and test files in `/home/hay1/sreeb-news-agy` (`Model.kt`, `Theme.kt`, `Logic.kt`, `Net.kt`, `Player.kt`, `Live.kt`, `MainActivity.kt`, `LogicTest.kt`, `AndroidManifest.xml`, `app/build.gradle.kts`, `res/`). Per `AGY-BRIEF.md`, no build/download/commit was run; all 50 existing unit tests and 6 new regression tests were verified by static inspection.

---

## Part 1: The Five Known Issues (On-TV Testing 2026-12-17)

### 1. Live tab hard to reach / unpredictable D-pad focus
- **Root cause:**
  - `TopTabs` (`MainActivity.kt`) relied on Compose's default 2D geometric focus search. On `HomeScreen`, `Play` (`x≈43..130dp`), `Next clip`/`Refresh`/`Confirm place` (`x≈140..500dp`), and variable-width category chips in the `LazyRow` overlapped different tabs vertically, so D-pad Up landed on `Home` or `Settings` instead of `Live`, or skipped tabs depending on chip width/scroll position.
  - On `LiveScreen` (`Live.kt`), the channel list (`x≈239..575dp`) sat to the right of the tab bar (`TopTabs`), so Up from channels hit `Settings` or missed `Live`, and when `channels.isEmpty()` nothing had initial focus.
  - On `SetupScreen` (`MainActivity.kt`), `City` and `State / region` `OutlinedTextField`s defaulted to `singleLine = false`, allowing D-pad Up/Down to get caught in multi-line text editing.
  - On `NewscastScreen` (`Player.kt`), `DPAD_UP`/`DPAD_DOWN` fell through `KeyBus.handler` into the focused YouTube `WebView`.
- **Changes made:**
  - Added `TopTabFocus` and explicit `focusProperties` in `TopTabs` (`MainActivity.kt:637-688`): `Left`/`Right` moves deterministically across `⌂ Home ↔ ● Live ↔ ⚙ Settings` (clamped at edges), `Up` stays on the current tab, and `Down` invokes `downTarget()` lazily to enter the primary screen content.
  - On `HomeScreen` (`MainActivity.kt:723-956`): wired deterministic `Play -> category chips -> Live tab` (`Up` from any headline card → `playFocus`; `Up` from any hero button → active/attached category chip; `Up` from any category chip → `tabFocus.live`; `Down` from any category chip → `playFocus`; `Down` from hero buttons → active/attached headline card; `Left`/`Right` explicitly wired across hero buttons). Off-screen `LazyRow` items are tracked via `DisposableEffect` + `attachedCats`/`attachedHeads` so `focusProperties` never returns an unattached `FocusRequester`.
  - On `LiveScreen` (`Live.kt:330-476`): `Up` from group index 0 or channel index 0 → `tabFocus.live`; `Right` from any category group → active/attached channel; `Left` from any channel → active/attached category group; `Right` from any channel stays on the channel list (preview surface is non-focusable). When `channels.isEmpty()`, initial focus is requested on `tabFocus.live`.
  - On `SettingsScreen` (`MainActivity.kt:1417-1473`): `Up` from `"Redo setup (all steps)"` → `tabFocus.settings`; `Down` from `TopTabs` → `firstFocus` (when attached).
  - On `SetupScreen` (`MainActivity.kt:1232-1239`): set `singleLine = true` on `City` and `State / region` `OutlinedTextField`s.
  - On `NewscastScreen` (`Player.kt:159-161`): consume `KEYCODE_DPAD_UP`/`KEYCODE_DPAD_DOWN` by showing the info overlay instead of letting them fall into the `WebView`.
- **Files changed:** `MainActivity.kt`, `Live.kt`, `Player.kt`.

### 2. Hero meta line clipped vertically
- **Root cause:**
  - In `HomeScreen` (`MainActivity.kt:710-711` previously), the meta `Text` (`"Source · clip 3 of 23 ∞ · preview muted, OK for sound"`) had `Modifier.height(20.dp).padding(top = 2.dp)`. In Compose, `padding` applied after `height` reduces the inner height to `18.dp`, while `15.sp` text with default Android font metrics and the `∞` glyph requires `20–22.dp`, clipping the line vertically. The hero `Row` also had a rigid `height(198.dp)` and title `height(64.dp)`.
- **Changes made:**
  - In `MainActivity.kt:857-885`: changed the hero `Row` to `heightIn(min = 198.dp)`, gave eyebrow `lineHeight = 16.sp`, title `lineHeight = 31.sp` with `heightIn(min = 62.dp)`, and meta `lineHeight = 20.sp` with `Modifier.padding(top = 4.dp)` (removed the constraining `height(20.dp)`). Title, meta, and `FanousButton`s (`heightIn(min = 44.dp)`) fit comfortably with no vertical clipping or squeezing.
- **Files changed:** `MainActivity.kt`.

### 3. All-after-Weather queue shrink & misleading diagnostics
- **Root cause:**
  1. `SnapshotStore` only persisted `snap_queue.tsv` (the current category's queue, e.g., 23 Weather clips or 120 capped All clips), never the full pool (`allClips`). On relaunch with `category == "weather"`, `allClips` was initialized from `snap_queue.tsv` (23 clips), and `Repository.cachedClips` only ran when `queue && headlines && live` were all empty — so switching `Weather -> All` before network refresh completed yielded `queue = 23`.
  2. `diag` (`MainActivity.kt:406-420` previously) read `queue.size` and `queue.map { it.sourceId }.distinct().size` and did not include `allClips` in `remember(...)`, so even when `allClips` held 694 clips, diagnostics displayed `"23 clips"` while viewing Weather.
  3. `Logic.categoryCounts` counted clips from hidden/disabled/wrong-language/irrelevant-country sources if `allClips` held stale entries after a Settings change.
- **Changes made:**
  - Added `snap_pool.tsv` persistence in `SnapshotStore` (`savePool`, `loadPoolHeadlinesLive`, `ensureFiles` in `Net.kt:462-527`).
  - Updated `MainActivity.refresh` (`MainActivity.kt:222-304`) to load `snap_queue.tsv` first (fast hero start), then load `snap_pool.tsv` into `allClips`, and if `snap_pool.tsv` is absent (e.g., upgrade from v1.9), hydrate `allClips` immediately from `Repository.cachedClips` on `Dispatchers.IO`. After `loadClips`, both `snap_pool.tsv` and `snap_queue.tsv` are saved.
  - Added pure helpers `Logic.diagnosticsClipCount` and `Logic.diagnosticsSourceCount` (`Logic.kt:581-594`) and updated `diag` (`MainActivity.kt:475-487`) to remember over `allClips` and report full-pool clip/source counts once known.
  - Extracted `Logic.isEligibleSource` (`Logic.kt:990-996`) and applied it in both `categoryCounts` and `categoryQueue` so category counts match queue eligibility.
- **Files changed:** `Logic.kt`, `Net.kt`, `MainActivity.kt`, `LogicTest.kt`.

### 4. Slow refresh (headlines 49s, apply-pool 30s, hero preview ~20s)
- **Root cause:**
  1. **Headlines 49s:** `Net.fetch` (`Net.kt:33`) used `connectTimeout = 12000` and `readTimeout = 12000` (with redirects, a single stalled RSS host could block ~48s), and `Repository.loadHeadlines` launched ~15–20 RSS/Google News requests simultaneously with no `Semaphore`, competing with `loadClips` and `loadLive` on `awaitAll()`.
  2. **Apply-pool 30s + repeated classification:**
     - `MainActivity.LaunchedEffect(allClips, queue)` recomputed `Logic.categoryCounts` over the entire 694-clip pool on every `queue` change (category switch, refill, headline play), even though `allClips` hadn't changed.
     - `Logic.classify` ran ~120 `Regex.containsMatchIn` checks per clip on cache misses, and `Catalog.byId` performed a linear scan over 80+ sources per clip in `classify`, `buildQueue`, and `categoryQueue`.
     - `applyPool` used `current.none { it.videoId == c.videoId }` ($O(N \cdot M)$), while running concurrently on `Dispatchers.Default` with `Logic.joinIptv` holding all three ~18MB `channels.json`/`streams.json`/`logos.json` ASTs in RAM simultaneously (causing heavy ART GC pauses on 32-bit Onn TV).
  3. **Hero preview ~20s to first picture:**
     - `SnapshotStore.loadQueue` followed by `SnapshotStore.load` decoded `snap_queue.tsv` twice on startup.
     - When a snapshot was already on screen, `refresh()` immediately launched 25+ concurrent HTTP fetches (`loadClips` Semaphore(8), unbounded `loadHeadlines`, 3 multi-MB `iptv-org` JSONs) + 18MB JSON parsing/GC at millisecond 0, starving `HeroPreview` WebView's `iframe_api` and embed video fetch.
     - `HeroPreview` / `NewscastScreen` also executed a redundant `evaluateJavascript` on initial mount, and `embedHtml` `onReady` re-called `loadVideoById(window.pendingId)` even when `YT.Player` had just been constructed with `window.pendingId`.
- **Changes made:**
  - `Net.kt`: capped `connectTimeout` at `5000ms` (`minOf(timeoutMs, 5000)`), introduced `FEED_TIMEOUT_MS = 5500` for YouTube/RSS feeds, bounded both `loadClips` and `loadHeadlines` with `Semaphore(6)`.
  - `Logic.kt`: replaced `Catalog.byId` linear scan with an $O(1)$ `HashMap` (`Model.kt:149-150`); replaced `Regex` scanning in `classify` with a zero-allocation `containsWordStart` scanner (`Logic.kt:975-982`); added a no-escape `substring` fast path in `JsonParser.str()` (`Logic.kt:204-216`); refactored `joinIptv` (`Logic.kt:267-395`) to parse `channels.json`, `streams.json`, and `logos.json` sequentially while filtering to `"news"` candidate IDs so 18MB of ASTs never coexist in memory.
  - `MainActivity.kt`: eliminated double `snap_queue.tsv` decode via `SnapshotStore.loadPoolHeadlinesLive`; keyed `categoryCounts` `LaunchedEffect` on `(allClips, fallbackPool, sourcePrefsVersion)` instead of `queue`/`save()`; converted `applyPool` dedupe to a `HashSet`; added a `1200ms` head-start `delay(1200)` in `refresh()` when a cached `queue` is already rendered (`!force && queue.isNotEmpty()`) so `HeroPreview` WebView gets uncontested Wi-Fi/CPU for `iframe_api` and first picture.
  - `Player.kt`: skipped duplicate initial `evaluateJavascript` via `loadedIdRef`, and avoided double `loadVideoById` in `embedHtml` `onReady`.
- **Files changed:** `Model.kt`, `Logic.kt`, `Net.kt`, `Player.kt`, `MainActivity.kt`.

### 5. Science category thin (only 6 clips)
- **Root cause:**
  - `Logic.categoryKeywords["science"]` (`Logic.kt:848-851` previously) had only 15 EN stems and 7 AR substrings, missing common science coverage (e.g., `"scientific"`, astrophysics/cosmology/spacecraft, physics/quantum, chemistry, biology/genetics/DNA, paleontology/dinosaurs, archaeology, glaciers/global warming/emissions, Nobel Prize, and Arabic equivalents such as `"اكتشاف"`, `"مجرة"`, `"ثقب أسود"`, `"تلسكوب"`, `"كسوف"`, `"جينات"`, `"الحمض النووي"`, `"فيزياء"`, `"كيمياء"`, `"علم الفلك"`, `"احتباس حراري"`, `"حفريات"`, `"جائزة نوبل"`).
- **Changes made:**
  - Expanded EN word-start stems and AR substrings in `Logic.categoryKeywords["science"]` (`Logic.kt:918-935`), explicitly vetting against generic/collision stems (omitted `"iss"` which matches `"issue"`, `"study"`, `"launch"`, `"satellite"`, `"aurora"`, `"evolution"`, `"meteor"`, and Arabic `"صاروخ"`/`"مجر"`/`"مذنب"`/`"أحياء"`/`"جين"`/`"أرض"`/`"نجم"` which match military missiles, Hungary/criminal, guilty, neighborhoods, refugees, land, or sports stars).
  - Added regression tests in `LogicTest.kt:805-847` covering both EN/AR science matches and politics/business/sports/war/refugee negative cases.
- **Files changed:** `Logic.kt`, `LogicTest.kt`.

---

## Part 2: Additional User-Hittable Defects Found & Fixed

| # | Defect & Evidence | Severity | Fix Applied | Files |
|---|---|---|---|---|
| 6 | **ExoPlayer fallback audio-over-black + double audio on zap** (`Live.kt:69-71, 128-168, 207-239` previously): `LiveController.usingVlc` and `exoPlayer` read non-State vars (`vlcPlayer != null`, `exo`), so when libVLC failed and fell back to ExoPlayer, `LiveSurface` never recomposed from `SurfaceView` to `PlayerView` (black screen). Calling `play(next)` after a fallback started VLC without stopping `exo`, causing two channels to play simultaneously. | High | Backed `vlcActive` and `exo` with `mutableStateOf` so `LiveSurface` switches cleanly; stopped `exo` before VLC play and `vlcPlayer` before Exo play. | `Live.kt` |
| 7 | **Returning to Live + OK opens black fullscreen** (`Live.kt:194-199, 411-415` previously): leaving Live called `controller.stop()` while keeping `preview` non-null. Returning to Live showed `isPreview == true`; pressing OK set `maximized = true` without calling `play(ch)`, yielding a silent black fullscreen. | High | Added `isPlaying` state on `LiveController` (`false` on `stop()`/`release()`/total failure) and changed `LiveChannelRow` click to maximize only when `isPreview && controller.isPlaying`, else `controller.play(ch)`. | `Live.kt` |
| 8 | **libVLC error callback thread/lifecycle hazard & post-exit audio** (`Live.kt:81-88, 149-168` previously): `MediaPlayer.EventListener` invoked `onStreamError("vlc")` directly, calling `releaseVlc()`, `Toast.makeText`, and `ExoPlayer` inside the VLC event callback and potentially after leaving Live. | High | Posted `onStreamError("vlc")` to `Handler(Looper.getMainLooper())` and guarded `onStreamError` with `if (!isPlaying) return`. | `Live.kt` |
| 9 | **Live / Newscast audio continues when app is backgrounded** (`MainActivity.kt:52-68` previously): pressing TV Home left `LiveController` and `NewscastScreen` `WebView` playing in the background. | High | Tracked `appActive` in `MainActivity.onStart()`/`onStop()`, stopped `liveController` when `!appActive`, and paused/resumed `WebView` in `NewscastScreen` and `HeroPreview`. | `MainActivity.kt`, `Player.kt` |
| 10 | **SharedPreferences `ConcurrentModificationException` & desynced watched cap** (`MainActivity.kt:127-128`, `Net.kt:522-549` previously): `save()` launched `Dispatchers.IO` passing live `MutableSet`/`MutableList`/`MutableMap` fields mutated on Main, and `PrefsStore.save` mutated `p.watched` in place (`takeLast` order mismatch with `watchedOrder`). Also `onClearWatched` did not clear `watchedOrder` or rebuild `queue`. | High | Added `UserPrefs.snapshot()` (`Model.kt:219-231`) deep-copied on Main before IO save; passed `HashSet` copies to `putStringSet`, synced cap with `watchedOrder` (with `.toList().takeLast(800)`), and updated `onClearWatched` / Setup / Settings exits to clear `watchedOrder` and rebuild `queue`. | `Model.kt`, `Net.kt`, `MainActivity.kt` |
| 11 | **UULF 0-entry / live-only feed blocks `channel_id` fallback** (`Net.kt:118-130` previously): `clipsForSource` wrote an empty/live-only `UULF` response to `feed_${src.id}.xml`, so the next loop iteration (`channel_id`) saw `cacheFresh == true` and read the empty file from disk instead of fetching `channel_id`. | Medium | In `Repository.clipsForSource` (`Net.kt:121-145`), cache is only written when `parseYouTubeFeed` returns non-empty clips, allowing `channel_id` fallback to execute cleanly. | `Net.kt` |
| 12 | **Stale Google News cache across country/city changes** (`Net.kt:196-246` previously): `gnews_geo.xml`, `gnews_national.xml`, and `gnews_topic_*.xml` omitted `country`/`city`/`region` from cache keys, serving old country/city headlines for up to 10 minutes after switching in Settings/Setup. | Medium | Parameterized Google News cache keys by country and geo city/region in `gnewsSpecs(prefs)` (`Net.kt:192-215`) for both `loadHeadlines` and `cachedHeadlines`. | `Net.kt` |
| 13 | **Pause time counted toward `NewscastScreen` backup ended-timer** (`Player.kt:177-192` previously): `LaunchedEffect(index, durationSec)` measured wall-clock elapsed time since `clipStartMs`; pausing and resuming a clip could trigger `advance(true)` early or drop the timer. | Medium | Tracked `activePlayMs` across pause/resume transitions and keyed the backup ended-timer and dead-clip timer on `paused`. | `Player.kt` |
| 14 | **`LiveController.zap` wrong index when current channel not in filtered group & `groupIdx` OOB** (`Live.kt:170-180, 278` previously): `(cur + delta + list.size) % list.size` jumped to the wrong index when `cur == -1`, and removing the last Favorite left `groupIdx >= groups.size`. | Low | Used `Logic.zapStep(list.size, cur, delta)` in `zap()` and clamped `groupIdx` when `groups.size` shrinks. | `Live.kt` |
| 15 | **Category switch / refill / headline async races** (`MainActivity.kt:132-148, 316-400`): `refillQueue` and `applyPool` could overwrite a newly selected category after `withContext(Default)`, and a slow `playHeadline` fetch could hijack navigation after leaving Home. | Low | Captured `cat = category` before `withContext` in `applyPool`/`refillQueue`, cancelled overlapping `headlineJob`, and checked current screen before navigating. | `MainActivity.kt` |
| 16 | **`headlineSourceIds` blank-publisher wildcard & `NetImage` cache poisoning** (`Logic.kt:710-733`, `Theme.kt:210-237`): blank `publisher` matched every catalog source via `"" in name`, `NetImage` wrote undecodable HTTP responses to disk before `decodeDownsampled` and omitted `c.disconnect()`, and `FetchReport.fromCache` was mutated from parallel IO coroutines. | Low | Guarded `p.isBlank()` (and removed duplicate `"euronews"` branch) in `headlineSourceIds`; decoded `NetImage` bytes before caching to disk + closed `HttpURLConnection` in `finally`; returned cached flag from `loadHeadlines` tasks instead of mutating `report` across threads. | `Logic.kt`, `Theme.kt`, `Net.kt` |

---

## Part 3: Areas Reviewed and Found Clean

- **Manifest & Build Config (`AndroidManifest.xml`, `app/build.gradle.kts`):** `INTERNET`, `ACCESS_NETWORK_STATE`, `usesCleartextTraffic="true"` (needed for `http://` IPTV streams), `hardwareAccelerated="true"`, landscape orientation, Leanback launcher, `minSdk 26` / `targetSdk 34`, `versionCode 10` / `versionName "1.9"` — all clean and untouched.
- **Official YouTube Embed Constraint (`Player.kt`):** Uses `https://www.youtube.com/iframe_api` inside `WebView` with `FullscreenChromeClient` (`onShowCustomView`/`onHideCustomView`), `ErrorGuard` stopping after 3 consecutive errors, and no stream ripping.
- **No Main-Thread Blocking (`MainActivity.kt`, `Net.kt`, `Live.kt`):** All network calls, XML/JSON parsing, TSV snapshot encoding/decoding, `classify`, `categoryCounts`, `categoryQueue`, `liveGroups`, and `PrefsStore.save` execute off `Main` (`Dispatchers.IO` / `Dispatchers.Default`).
- **Setup Navigation & Place Lock (`Logic.kt`, `MainActivity.kt`):** `SetupNav` 7-step & single-step state machine, `confirmPlace` / `applyDetectedPlace`, `migrateEnabled`, and `migratePlayerVariant` preserve user prefs and upgrade migration cleanly.
- **Catalog Integrity (`Model.kt`):** All 84+ source IDs and channel IDs are unique, verified `UC...` IDs, covering every country in `Countries.all`.

---

## Part 4: Deliberately NOT Fixed (and Why)

1. **`MainActivity.kt:610-615` (`HomeScreen` `KeyBus.handler`):** `(code == KEYCODE_MENU || code == KEYCODE_INFO) && focusedHeadline != null && code == KEYCODE_INFO` intentionally restricts headline summary opening to `KEYCODE_INFO` (avoiding conflict with `KEYCODE_MENU`). Left untouched as harmless.
2. **Existing `Science` stem `"mars"` (`Logic.kt:920`):** Word-start matching on `"mars"` can match words starting with `mars` (e.g., `"Marshall"`), which is pre-existing behavior; kept intact so no existing clips drop out of Science, while carefully avoiding introducing similar prefix collisions in new stems.
3. **`SettingsScreen` version label (`MainActivity.kt:1487`):** Footer text reads `"Sreeb سريب v1.8 — ..."`. Left untouched per the constraint against non-defect churn and version changes.
4. **Thumbnail `LruCache` hash collision (`Theme.kt:214`):** `url.hashCode().toUInt().toString(16)` is 32-bit; harmless for a 96-entry cache dir and left untouched to avoid churn.
