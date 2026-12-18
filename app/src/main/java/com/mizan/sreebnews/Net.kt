package com.mizan.sreebnews

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Stage timing with thread name, so an on-TV logcat proves no
 *  startup stage ran on the main thread (v1.4 ANR). */
object Perf {
    /** Work stage: must never report thread=main (v1.8 ANR audit). */
    fun log(stage: String, ms: Long, extra: String = "") {
        Log.i("SreebPerf", "$stage ${ms}ms thread=" +
            Thread.currentThread().name + if (extra.isEmpty()) "" else " $extra")
    }
    /** Elapsed-time summary only; the work ran on IO/Default. */
    fun summary(stage: String, ms: Long, extra: String = "") {
        Log.i("SreebPerf", "summary $stage ${ms}ms" +
            if (extra.isEmpty()) "" else " $extra")
    }
}

object Net {
    private val cacheNameRegex = Regex("[^A-Za-z0-9_.-]")
    suspend fun fetch(url: String, timeoutMs: Int = 12000): String? =
        withContext(Dispatchers.IO) {
            var c: HttpURLConnection? = null
            try {
                c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = minOf(timeoutMs, 5000)
                c.readTimeout = timeoutMs
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "SreebNews/1.5 (Android TV)")
                c.setRequestProperty("Accept", "*/*")
                if (c.responseCode !in 200..299) return@withContext null
                c.inputStream.bufferedReader(Charsets.UTF_8).readText()
            } catch (_: Exception) { null }
            finally { try { c?.disconnect() } catch (_: Exception) { } }
        }

    private fun cacheFile(ctx: Context, name: String) =
        File(ctx.cacheDir, name.replace(cacheNameRegex, "_"))

    fun readCache(ctx: Context, name: String): String? = try {
        val f = cacheFile(ctx, name)
        if (f.exists()) f.readText() else null
    } catch (_: Exception) { null }

    fun writeCache(ctx: Context, name: String, text: String) {
        try { cacheFile(ctx, name).writeText(text) } catch (_: Exception) { }
    }

    fun cacheAgeMs(ctx: Context, name: String): Long {
        val f = cacheFile(ctx, name)
        return if (f.exists()) System.currentTimeMillis() - f.lastModified()
        else Long.MAX_VALUE
    }

    /** Fresh-enough cache is served with no network at all (speed);
     *  otherwise fetch, falling back to last-good cache. */
    suspend fun fetchCachedTtl(
        ctx: Context, url: String, cacheName: String, ttlMs: Long,
        force: Boolean = false, timeoutMs: Int = 12000,
    ): Pair<String?, Boolean> = withContext(Dispatchers.IO) {
        // v1.5: cache stat+read inside IO. v1.4 ran readCache (up to
        // ~12MB of iptv JSON) on the caller thread; refresh() runs on
        // Main, so first launch blocked Main >5s -> ANR.
        if (!force && Logic.cacheFresh(cacheAgeMs(ctx, cacheName), ttlMs)) {
            readCache(ctx, cacheName)?.let { return@withContext it to true }
        }
        fetchCached(ctx, url, cacheName, timeoutMs)
    }

    /** Fetch with last-good cache fallback. Returns (text, fromCache). */
    suspend fun fetchCached(
        ctx: Context, url: String, cacheName: String, timeoutMs: Int = 12000,
    ): Pair<String?, Boolean> = withContext(Dispatchers.IO) {
        // writeCache/readCache here too: v1.4 wrote multi-MB cache files
        // on Main after fetch() returned to the Main context.
        val fresh = fetch(url, timeoutMs)
        if (fresh != null && fresh.isNotBlank()) {
            writeCache(ctx, cacheName, fresh)
            return@withContext fresh to false
        }
        readCache(ctx, cacheName) to true
    }
}

data class FetchReport(
    var clipsSourcesOk: Int = 0,
    var clipsTotal: Int = 0,
    var headlines: Int = 0,
    var liveChannels: Int = 0,
    var lastFetchMs: Long = 0,
    var fromCache: Boolean = false,
    var error: String = "",
    var cacheMs: Long = -1,
    var clipsMs: Long = -1,
    var headlinesMs: Long = -1,
    var liveMs: Long = -1,
)

object Repository {

    /** Sources that can actually queue for this user. */
    fun activeSources(prefs: UserPrefs): List<Source> = Catalog.sources.filter {
        it.id in prefs.enabledSources && it.id !in prefs.hiddenSources &&
            it.language in prefs.languages && Logic.isRelevant(it, prefs)
    }

    private const val FEED_TIMEOUT_MS = 5500

    private suspend fun clipsForSource(
        ctx: Context, src: Source, force: Boolean,
    ): Pair<List<Clip>, Boolean> {
        val cacheName = "feed_${src.id}.xml"
        if (!force && Logic.cacheFresh(Net.cacheAgeMs(ctx, cacheName), FEED_TTL_MS)) {
            Net.readCache(ctx, cacheName)?.let { cached ->
                val clips = Logic.parseYouTubeFeed(cached, src)
                if (clips.isNotEmpty()) return clips to true
            }
        }
        for (url in Logic.feedUrls(src.channelId)) {
            val text = Net.fetch(url, FEED_TIMEOUT_MS)
            if (text != null && text.isNotBlank()) {
                val clips = Logic.parseYouTubeFeed(text, src)
                if (clips.isNotEmpty()) {
                    Net.writeCache(ctx, cacheName, text)
                    return clips to false
                }
            }
        }
        Net.readCache(ctx, cacheName)?.let { fallback ->
            val clips = Logic.parseYouTubeFeed(fallback, src)
            if (clips.isNotEmpty()) return clips to true
        }
        return emptyList<Clip>() to false
    }

    /** One source's clips on demand (headline OK -> play). */
    suspend fun loadSourceClips(ctx: Context, src: Source): List<Clip> =
        withContext(Dispatchers.IO) { clipsForSource(ctx, src, force = false).first }

    suspend fun loadClips(
        ctx: Context, prefs: UserPrefs, report: FetchReport, force: Boolean = false,
    ): Map<String, List<Clip>> = coroutineScope {
        val t0 = System.currentTimeMillis()
        val active = activeSources(prefs)
        // Bounded concurrency: leaves bandwidth for the Hero WebView + RSS.
        val gate = Semaphore(6)
        val results = active.map { src ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val (clips, cached) = clipsForSource(ctx, src, force)
                    Triple(src.id, clips, cached)
                }
            }
        }.awaitAll()
        val map = LinkedHashMap<String, List<Clip>>()
        for ((id, clips, cached) in results) {
            if (clips.isNotEmpty()) {
                map[id] = clips
                report.clipsSourcesOk++
                report.clipsTotal += clips.size
                if (cached) report.fromCache = true
            }
        }
        report.clipsMs = System.currentTimeMillis() - t0
        Perf.summary("clips", report.clipsMs, "sources=${map.size}")
        map
    }

    /** Cache-only clips: no network, for instant home render. */
    suspend fun cachedClips(ctx: Context, prefs: UserPrefs):
        Map<String, List<Clip>> = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val map = LinkedHashMap<String, List<Clip>>()
        for (src in activeSources(prefs)) {
            val text = Net.readCache(ctx, "feed_${src.id}.xml") ?: continue
            val clips = Logic.parseYouTubeFeed(text, src)
            if (clips.isNotEmpty()) map[src.id] = clips
        }
        Perf.log("cachedClips", System.currentTimeMillis() - t0,
            "sources=${map.size}")
        map
    }

    private fun gnewsSpecs(prefs: UserPrefs): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        list.add("${prefs.country}_geo_${prefs.city}_${prefs.region}" to
            Logic.googleGeoUrl(prefs.city, prefs.region, prefs.country))
        list.add("${prefs.country}_national" to
            Logic.googleNationalUrl(prefs.country))
        for (t in prefs.topics) {
            Logic.googleTopicUrl(t, prefs.country)?.let {
                list.add("${prefs.country}_topic_$t" to it)
            }
        }
        for (code in prefs.followCountries) {
            if (code == prefs.country) continue
            val c = Countries.byCode(code)
            list.add("follow_$code" to Logic.googleSearchUrl(c.nameEn, "en", code))
            if ("ar" in prefs.languages && c.nameAr.isNotBlank())
                list.add("follow_${code}_ar" to Logic.googleSearchUrl(c.nameAr, "ar", code))
        }
        return list
    }

    suspend fun loadHeadlines(ctx: Context, prefs: UserPrefs, report: FetchReport, force: Boolean = false):
        List<Headline> = coroutineScope {
        val t0 = System.currentTimeMillis()
        val gate = Semaphore(6)
        val jobs = mutableListOf<kotlinx.coroutines.Deferred<Pair<List<Headline>, Boolean>>>()
        // Publisher RSS (language-filtered)
        for ((name, url, lang) in RssFeeds.publisher) {
            if (lang !in prefs.languages) continue
            jobs.add(async(Dispatchers.IO) {
                gate.withPermit {
                    val (text, cached) = Net.fetchCachedTtl(
                        ctx, url, "rss_$name.xml", FEED_TTL_MS, force, FEED_TIMEOUT_MS)
                    (text?.let { Logic.parseRss(it, name) } ?: emptyList()) to cached
                }
            })
        }
        // Google News: local geo + national top stories + topics in the
        // selected country's edition + followed countries (layered, never sole)
        for ((key, url) in gnewsSpecs(prefs)) {
            jobs.add(async(Dispatchers.IO) {
                gate.withPermit {
                    val (text, cached) = Net.fetchCachedTtl(
                        ctx, url, "gnews_$key.xml", FEED_TTL_MS, force, FEED_TIMEOUT_MS)
                    (text?.let { Logic.parseRss(it, "Google News") } ?: emptyList()) to cached
                }
            })
        }
        val fetched = jobs.awaitAll()
        if (fetched.any { it.second }) report.fromCache = true
        val all = fetched.flatMap { it.first }
        val out = withContext(Dispatchers.Default) {
            val dedup = LinkedHashMap<String, Headline>()
            for (h in all.sortedByDescending { it.publishedMs }) {
                val k = h.title.lowercase().take(80)
                if (k.isNotBlank() && k !in dedup) dedup[k] = h
            }
            dedup.values.take(60)
        }
        report.headlines = out.size
        report.headlinesMs = System.currentTimeMillis() - t0
        Perf.summary("headlines", report.headlinesMs, "n=${out.size}")
        out
    }

    /** Cache-only headlines: no network, for instant home render. */
    suspend fun cachedHeadlines(ctx: Context, prefs: UserPrefs):
        List<Headline> = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val all = mutableListOf<Headline>()
        for ((name, _, lang) in RssFeeds.publisher) {
            if (lang !in prefs.languages) continue
            Net.readCache(ctx, "rss_$name.xml")?.let { all += Logic.parseRss(it, name) }
        }
        for ((key, _) in gnewsSpecs(prefs)) {
            Net.readCache(ctx, "gnews_$key.xml")?.let {
                all += Logic.parseRss(it, "Google News")
            }
        }
        val dedup = LinkedHashMap<String, Headline>()
        for (h in all.sortedByDescending { it.publishedMs }) {
            val k = h.title.lowercase().take(80)
            if (k.isNotBlank() && k !in dedup) dedup[k] = h
        }
        val out = dedup.values.take(60)
        Perf.log("cachedHeadlines", System.currentTimeMillis() - t0,
            "n=${out.size}")
        out
    }

    /** Cache-only live list: trimmed derived cache only. v1.4 also ran
     *  the full iptv JSON join here AND in loadLive — two 12MB+ parses
     *  competing on a 32-bit Onn. loadLive owns the one full parse. */
    suspend fun cachedLive(ctx: Context, prefs: UserPrefs):
        List<LiveChannel> = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val out = readTrimmedLive(ctx, prefs) ?: emptyList()
        Perf.log("cachedLive", System.currentTimeMillis() - t0, "n=${out.size}")
        out
    }

    private fun trimmedKey(prefs: UserPrefs) =
        Logic.trimmedLiveKey(prefs.country, prefs.languages, prefs.region)

    /** Trimmed live list persisted after a full join; valid for the
     *  iptv TTL and only for the same country/languages/region. */
    private fun readTrimmedLive(ctx: Context, prefs: UserPrefs): List<LiveChannel>? {
        val meta = Net.readCache(ctx, "iptv_trimmed.meta") ?: return null
        val age = Net.cacheAgeMs(ctx, "iptv_trimmed.tsv")
        if (!Logic.trimmedLiveValid(meta, trimmedKey(prefs), age, IPTV_TTL_MS))
            return null
        val text = Net.readCache(ctx, "iptv_trimmed.tsv") ?: return null
        return Logic.decodeLive(text).ifEmpty { null }
    }

    private fun writeTrimmedLive(ctx: Context, prefs: UserPrefs,
                                 items: List<LiveChannel>) {
        if (items.isEmpty()) return
        Net.writeCache(ctx, "iptv_trimmed.tsv", Logic.encodeLive(items))
        Net.writeCache(ctx, "iptv_trimmed.meta", trimmedKey(prefs))
    }

    suspend fun loadLive(
        ctx: Context, prefs: UserPrefs, report: FetchReport, force: Boolean = false,
    ): List<LiveChannel> {
        val t0 = System.currentTimeMillis()
        if (!force) {
            val trimmed = withContext(Dispatchers.IO) {
                readTrimmedLive(ctx, prefs)
            }
            if (trimmed != null) {
                report.fromCache = true
                report.liveChannels = trimmed.size
                report.liveMs = System.currentTimeMillis() - t0
                Perf.summary("live-trimmed", report.liveMs, "n=${trimmed.size}")
                return trimmed
            }
        }
        // The iptv-org directory is megabytes; serve the cached copy for
        // 6 hours instead of re-downloading and re-parsing it every launch.
        // channels.json has no logo field; logos.json is the logo source.
        val fetched = coroutineScope {
            val chJob = async(Dispatchers.IO) { Net.fetchCachedTtl(
                ctx, "https://iptv-org.github.io/api/channels.json",
                "iptv_channels.json", IPTV_TTL_MS, force) }
            val stJob = async(Dispatchers.IO) { Net.fetchCachedTtl(
                ctx, "https://iptv-org.github.io/api/streams.json",
                "iptv_streams.json", IPTV_TTL_MS, force) }
            val lgJob = async(Dispatchers.IO) { Net.fetchCachedTtl(
                ctx, "https://iptv-org.github.io/api/logos.json",
                "iptv_logos.json", IPTV_TTL_MS, force) }
            Triple(chJob.await(), stJob.await(), lgJob.await())
        }
        val (channels, c1) = fetched.first
        val (streams, c2) = fetched.second
        val logos = fetched.third.first ?: ""
        if (c1 || c2) report.fromCache = true
        if (channels == null || streams == null) {
            report.error = "Live directory unreachable"
            report.liveMs = System.currentTimeMillis() - t0
            return emptyList()
        }
        val out = withContext(Dispatchers.Default) {
            val tJoin = System.currentTimeMillis()
            val joined = Logic.joinIptv(channels, streams, prefs.country,
                prefs.languages, cap = 60, region = prefs.region,
                logosJson = logos)
            Perf.log("live-join", System.currentTimeMillis() - tJoin,
                "n=${joined.size}")
            joined
        }
        withContext(Dispatchers.IO) { writeTrimmedLive(ctx, prefs, out) }
        report.liveChannels = out.size
        report.liveMs = System.currentTimeMillis() - t0
        Perf.summary("live", report.liveMs, "n=${out.size}")
        return out
    }

    const val FEED_TTL_MS = 10 * 60 * 1000L
    const val IPTV_TTL_MS = 6 * 60 * 60 * 1000L

    data class Geo(val city: String, val region: String, val country: String,
                   val lat: Double, val lon: Double)

    suspend fun detectLocation(): Geo? = withContext(Dispatchers.IO) {
        val text = Net.fetch("https://ipapi.co/json/", 8000)
            ?: return@withContext null
        val m = Logic.parseJson(text) as? Map<*, *> ?: return@withContext null
        val city = m["city"] as? String ?: return@withContext null
        Geo(
            city,
            m["region"] as? String ?: "",
            m["country_code"] as? String ?: "US",
            (m["latitude"] as? Double) ?: 39.1653,
            (m["longitude"] as? Double) ?: -86.5264,
        )
    }

    data class Weather(val tempC: Double, val code: Int)

    suspend fun weather(lat: Double, lon: Double): Weather? =
        withContext(Dispatchers.IO) {
            val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code"
            val text = Net.fetch(url, 8000) ?: return@withContext null
            val root = Logic.parseJson(text) as? Map<*, *>
                ?: return@withContext null
            val cur = root["current"] as? Map<*, *> ?: return@withContext null
            val temp = cur["temperature_2m"] as? Double
                ?: return@withContext null
            val code = (cur["weather_code"] as? Double)?.toInt() ?: 0
            Weather(temp, code)
        }
}


/** Derived home snapshot: queue/headlines/live as small TSV files in
 *  filesDir. Startup renders from this in <1s; the expensive feed and
 *  iptv-org parsing happens only in the background refresh, which
 *  rewrites the snapshot. (v1.3 re-parsed everything on the startup
 *  path: 33s "cache" stage on the Onn.) */
object SnapshotStore {
    private fun file(ctx: Context, name: String) = File(ctx.filesDir, name)

    suspend fun load(ctx: Context):
        Triple<List<Clip>, List<Headline>, List<LiveChannel>> =
        withContext(Dispatchers.IO) {
            fun read(name: String): String = try {
                val f = file(ctx, name)
                if (f.exists()) f.readText() else ""
            } catch (_: Exception) { "" }
            val t0 = System.currentTimeMillis()
            // v1.6: three snapshot files decode in parallel and the
            // result is applied to UI immediately on return (v1.5
            // relaunch sat on "Fetching…" ~6s before snapshot showed).
            val out = coroutineScope {
                val q = async(Dispatchers.Default) {
                    Logic.decodeClips(read("snap_queue.tsv")) }
                val h = async(Dispatchers.Default) {
                    Logic.decodeHeadlines(read("snap_headlines.tsv")) }
                val l = async(Dispatchers.Default) {
                    Logic.decodeLive(read("snap_live.tsv")) }
                Triple(q.await(), h.await(), l.await())
            }
            Perf.log("snapshot-load", System.currentTimeMillis() - t0,
                "queue=${out.first.size} headlines=${out.second.size} " +
                    "live=${out.third.size}")
            out
        }

    /** v1.7: queue snapshot alone, applied first so the hero
     *  preview starts without waiting for headlines/live decode. */
    suspend fun loadQueue(ctx: Context): List<Clip> =
        withContext(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val f = file(ctx, "snap_queue.tsv")
            val text = try { if (f.exists()) f.readText() else "" }
                catch (_: Exception) { "" }
            val out = withContext(Dispatchers.Default) {
                Logic.decodeClips(text) }
            Perf.log("snapshot-queue", System.currentTimeMillis() - t0,
                "queue=${out.size}")
            out
        }

    /** Load full clip pool + headlines + live without re-decoding snap_queue.tsv. */
    suspend fun loadPoolHeadlinesLive(ctx: Context):
        Triple<List<Clip>, List<Headline>, List<LiveChannel>> =
        withContext(Dispatchers.IO) {
            fun read(name: String): String = try {
                val f = file(ctx, name)
                if (f.exists()) f.readText() else ""
            } catch (_: Exception) { "" }
            val t0 = System.currentTimeMillis()
            val out = coroutineScope {
                val p = async(Dispatchers.Default) {
                    Logic.decodeClips(read("snap_pool.tsv")) }
                val h = async(Dispatchers.Default) {
                    Logic.decodeHeadlines(read("snap_headlines.tsv")) }
                val l = async(Dispatchers.Default) {
                    Logic.decodeLive(read("snap_live.tsv")) }
                Triple(p.await(), h.await(), l.await())
            }
            Perf.log("snapshot-rest", System.currentTimeMillis() - t0,
                "pool=${out.first.size} headlines=${out.second.size} " +
                    "live=${out.third.size}")
            out
        }

    // v1.5: saves are suspend+IO. v1.4 wrote them synchronously on
    // Main (small TSVs, but part of the startup block audit).
    suspend fun savePool(ctx: Context, pool: List<Clip>) =
        withContext(Dispatchers.IO) {
            try { file(ctx, "snap_pool.tsv").writeText(Logic.encodeClips(pool)) }
            catch (_: Exception) { }
        }

    suspend fun saveQueue(ctx: Context, queue: List<Clip>) =
        withContext(Dispatchers.IO) {
            try { file(ctx, "snap_queue.tsv").writeText(Logic.encodeClips(queue)) }
            catch (_: Exception) { }
        }

    suspend fun saveHeadlines(ctx: Context, items: List<Headline>) =
        withContext(Dispatchers.IO) {
            try {
                file(ctx, "snap_headlines.tsv")
                    .writeText(Logic.encodeHeadlines(items))
            } catch (_: Exception) { }
        }

    suspend fun saveLive(ctx: Context, items: List<LiveChannel>) =
        withContext(Dispatchers.IO) {
            try { file(ctx, "snap_live.tsv").writeText(Logic.encodeLive(items)) }
            catch (_: Exception) { }
        }

    /** Partial snapshot guarantee: after any refresh attempt, all
     *  snapshot files exist (empty if that stage never landed), so the
     *  next launch takes the snapshot path instead of re-running the
     *  first-launch fill. Never overwrites existing content. */
    suspend fun ensureFiles(ctx: Context) = withContext(Dispatchers.IO) {
        for (name in listOf("snap_queue.tsv", "snap_pool.tsv",
                            "snap_headlines.tsv", "snap_live.tsv")) {
            try {
                val f = file(ctx, name)
                if (!f.exists()) f.writeText("")
            } catch (_: Exception) { }
        }
        Perf.log("snapshot-ensure", 0)
    }
}

/** On-device preferences. Nothing leaves the TV. */
object PrefsStore {
    private const val NAME = "sreeb_news"

    fun load(ctx: Context): UserPrefs {
        val sp = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val p = UserPrefs()
        p.setupDone = sp.getBoolean("setupDone", false)
        p.setupSkipped = sp.getBoolean("setupSkipped", false)
        p.city = sp.getString("city", p.city) ?: p.city
        p.region = sp.getString("region", p.region) ?: p.region
        p.country = sp.getString("country", p.country) ?: p.country
        p.lat = sp.getString("lat", null)?.toDoubleOrNull() ?: p.lat
        p.lon = sp.getString("lon", null)?.toDoubleOrNull() ?: p.lon
        val savedFollow = sp.getStringSet("followCountries", null)
        if (savedFollow != null) p.followCountries = savedFollow.toMutableSet()
        else sp.getStringSet("followPlaces", null)?.let { old ->
            // v1.0 place names -> ISO country codes
            p.followCountries = old.mapNotNull {
                mapOf("libya" to "LY", "us" to "US", "indiana" to "US")[it]
            }.toMutableSet()
        }
        if (p.country.isBlank()) p.country = "US"
        sp.getStringSet("languages", null)?.let { p.languages = it.toMutableSet() }
        sp.getStringSet("topics", null)?.let { p.topics = it.toMutableSet() }
        sp.getStringSet("enabledSources", null)?.let { p.enabledSources = it.toMutableSet() }
        sp.getStringSet("starredSources", null)?.let { p.starredSources = it.toMutableSet() }
        sp.getStringSet("hiddenSources", null)?.let { p.hiddenSources = it.toMutableSet() }
        p.balance = sp.getInt("balance", 2)
        p.placeConfirmed = sp.getBoolean("placeConfirmed", false) || p.setupDone
        p.playerVariantChosen = sp.getBoolean("playerVariantChosen", false)
        p.playerVariant = Logic.migratePlayerVariant(
            if (sp.contains("playerVariant")) sp.getInt("playerVariant", 1)
            else null,
            p.playerVariantChosen)
        sp.getStringSet("favLive", null)?.let { p.favLive = it.toMutableSet() }
        sp.getStringSet("watched", null)?.let { p.watched = it.toMutableSet() }
        p.category = sp.getString("category", "all") ?: "all"
        sp.getString("watchedOrder", null)?.let { s ->
            p.watchedOrder = s.split(",").filter { it.isNotBlank() }
                .toMutableList()
        }
        sp.getString("scores", null)?.split(";")?.forEach { kv ->
            val parts = kv.split("=")
            if (parts.size == 2) parts[1].toDoubleOrNull()?.let { p.scores[parts[0]] = it }
        }
        p.liveGroup = sp.getString("liveGroup", "") ?: ""
        p.liveChannel = sp.getString("liveChannel", "") ?: ""
        sp.getString("liveUrlMemory", null)?.lineSequence()?.forEach { line ->
            val parts = line.split("\t", limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank())
                p.liveUrlMemory[parts[0]] = parts[1]
        }
        sp.getString("headlinePos", null)?.lineSequence()?.forEach { line ->
            val parts = line.split("\t", limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank())
                p.headlinePos[parts[0]] = parts[1]
        }
        p.playbackSpeed = sp.getFloat("playbackSpeed", 1f).takeIf { it > 0f } ?: 1f
        p.ccEnabled = sp.getBoolean("ccEnabled", false)
        // First v1.1 load over v1.0 data: enable new relevant sources.
        if (!sp.getBoolean("v11", false) && sp.contains("enabledSources"))
            Logic.migrateEnabled(p)
        return p
    }

    @Synchronized
    fun save(ctx: Context, p: UserPrefs) {
        val watchedOrderCapped = p.watchedOrder.takeLast(800)
        val watchedSet = if (p.watched.size > 800 && watchedOrderCapped.isNotEmpty()) {
            val recent = watchedOrderCapped.toHashSet()
            p.watched.filterTo(HashSet()) { it in recent }
                .ifEmpty { p.watched.toList().takeLast(800).toHashSet() }
        } else if (p.watched.size > 800) {
            p.watched.toList().takeLast(800).toHashSet()
        } else {
            HashSet(p.watched)
        }
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("setupDone", p.setupDone)
            .putBoolean("setupSkipped", p.setupSkipped)
            .putString("city", p.city).putString("region", p.region)
            .putString("country", p.country)
            .putString("lat", p.lat.toString()).putString("lon", p.lon.toString())
            .putStringSet("followCountries", HashSet(p.followCountries))
            .putBoolean("v11", true)
            .putStringSet("languages", HashSet(p.languages))
            .putStringSet("topics", HashSet(p.topics))
            .putStringSet("enabledSources", HashSet(p.enabledSources))
            .putStringSet("starredSources", HashSet(p.starredSources))
            .putStringSet("hiddenSources", HashSet(p.hiddenSources))
            .putInt("balance", p.balance)
            .putBoolean("placeConfirmed", p.placeConfirmed)
            .putInt("playerVariant", p.playerVariant)
            .putBoolean("playerVariantChosen", p.playerVariantChosen)
            .putStringSet("favLive", HashSet(p.favLive))
            .putStringSet("watched", watchedSet)
            .putString("category", p.category)
            .putString("watchedOrder", watchedOrderCapped.joinToString(","))
            .putString("scores", p.scores.entries.joinToString(";") { "${it.key}=${it.value}" })
            .putString("liveGroup", p.liveGroup)
            .putString("liveChannel", p.liveChannel)
            .putString("liveUrlMemory",
                p.liveUrlMemory.entries.toList().takeLast(120)
                    .joinToString("\n") { "${it.key}\t${it.value}" })
            .putString("headlinePos",
                p.headlinePos.entries.joinToString("\n") { "${it.key}\t${it.value}" })
            .putFloat("playbackSpeed", p.playbackSpeed)
            .putBoolean("ccEnabled", p.ccEnabled)
            .apply()
    }
}
