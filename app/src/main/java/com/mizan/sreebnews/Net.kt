package com.mizan.sreebnews

import android.content.Context
import android.util.Log
import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URI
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

internal object NetLimits {
    fun text(reader: Reader, maxChars: Int): String? {
        val out = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val n = reader.read(buffer)
            if (n < 0) return out.toString()
            if (n > maxChars - out.length) return null
            out.append(buffer, 0, n)
        }
    }

    fun bytes(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            if (n > maxBytes - out.size()) return null
            out.write(buffer, 0, n)
        }
    }
}

/** Follow a bounded number of redirects without ever making a cleartext request. */
internal fun openHttpsResponse(url: String, timeout: Int, userAgent: String): HttpURLConnection? {
    var current = url
    repeat(6) {
        if (!Logic.isHttpResource(current, secureOnly = true)) return null
        val connection = URL(current).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = minOf(timeout, 5000)
            connection.readTimeout = timeout
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", userAgent)
            when (connection.responseCode) {
                in 200..299 -> return connection
                301, 302, 303, 307, 308 -> {
                    val location = connection.getHeaderField("Location") ?: return null.also { connection.disconnect() }
                    current = URI(current).resolve(location).toString()
                }
                else -> return null.also { connection.disconnect() }
            }
        } catch (e: Exception) {
            connection.disconnect()
            throw e
        }
        connection.disconnect()
    }
    return null
}

object Net {
    private const val TEXT_LIMIT = 2 * 1024 * 1024
    private const val DIRECTORY_LIMIT = 12 * 1024 * 1024
    private val cacheWriteLock = Any()
    suspend fun fetch(url: String, timeoutMs: Int = 12000, maxChars: Int = TEXT_LIMIT): String? =
        withContext(Dispatchers.IO) {
            var c: HttpURLConnection? = null
            try {
                c = openHttpsResponse(url, timeoutMs, "SreebNews/1.26 (Android TV)") ?: return@withContext null
                c.inputStream.bufferedReader(Charsets.UTF_8).use { NetLimits.text(it, maxChars) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            finally { try { c?.disconnect() } catch (_: Exception) { } }
        }

    private fun cacheFile(ctx: Context, name: String) =
        File(ctx.cacheDir, Logic.safeCacheName(name))

    fun readCache(ctx: Context, name: String): String? = synchronized(cacheWriteLock) {
        try {
            AtomicFile(cacheFile(ctx, name)).openRead().bufferedReader(Charsets.UTF_8).use {
                NetLimits.text(it, if (name.startsWith("iptv_")) DIRECTORY_LIMIT else TEXT_LIMIT)
            }
        } catch (_: Exception) { null }
    }

    fun writeCache(ctx: Context, name: String, text: String) {
        synchronized(cacheWriteLock) {
            val file = AtomicFile(cacheFile(ctx, name))
            val stream = try { file.startWrite() } catch (_: Exception) { return }
            try {
                stream.write(text.toByteArray(Charsets.UTF_8))
                file.finishWrite(stream)
            } catch (_: Exception) { file.failWrite(stream) }
        }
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
        val fresh = fetch(url, timeoutMs, if (cacheName.startsWith("iptv_")) DIRECTORY_LIMIT else TEXT_LIMIT)
        val bodyStart = fresh?.trimStart()?.firstOrNull()
        val plausible = when {
            cacheName.endsWith(".json") -> bodyStart == '['
            cacheName.endsWith(".xml") -> fresh != null && bodyStart == '<' &&
                (fresh.contains("<rss", ignoreCase = true) || fresh.contains("<rdf:RDF", ignoreCase = true))
            else -> fresh != null && fresh.isNotBlank()
        }
        if (fresh != null && plausible) {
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
    fun activeSources(prefs: UserPrefs): List<Source> = V128.allSources(prefs).filter {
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

    data class ResolvedChannel(val channelId: String, val name: String,
        val avatar: String, val clipCount: Int, val latestTitle: String)

    /** Resolve ID/@handle/URL without an API key: public channel page
     *  for handles, then validate the public feed has videos. */
    suspend fun resolveChannel(raw: String): Result<ResolvedChannel> =
        withContext(Dispatchers.IO) {
            val input = V128.parseChannelInput(raw)
                ?: return@withContext Result.failure(IllegalArgumentException(
                    "Enter a channel ID (UC…), @handle, or channel URL"))
            var channelId = input.channelId
            var name = ""; var avatar = ""
            if (channelId == null) {
                val handle = input.handle!!
                val html = Net.fetch("https://www.youtube.com/$handle", 12000)
                    ?: return@withContext Result.failure(
                        IllegalStateException("Could not reach YouTube for $handle"))
                channelId = V128.extractChannelId(html)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException("No channel found for $handle"))
                name = V128.extractOg(html, "og:title").removeSuffix(" - YouTube")
                avatar = V128.extractOg(html, "og:image")
            }
            val probe = Source(V128.customSourceId(channelId),
                name.ifBlank { "Channel" }, channelId, "en", "US", Level.WORLD)
            var clips = emptyList<Clip>()
            for (url in Logic.feedUrls(channelId)) {
                val text = Net.fetch(url, FEED_TIMEOUT_MS) ?: continue
                clips = Logic.parseYouTubeFeed(text, probe)
                if (clips.isNotEmpty()) {
                    if (name.isBlank()) name = Regex("<author>\\s*<name>([^<]+)</name>")
                        .find(text)?.groupValues?.get(1)?.let { Logic.unescape(it) } ?: ""
                    break
                }
            }
            if (clips.isEmpty()) return@withContext Result.failure(
                IllegalArgumentException(
                    "Channel found, but its feed has no playable videos"))
            Result.success(ResolvedChannel(channelId,
                name.ifBlank { clips.first().sourceName }, avatar,
                clips.size, clips.first().title))
        }

    /** One source's clips on demand (headline OK -> play). */
    suspend fun loadSourceClips(ctx: Context, src: Source): List<Clip> =
        withContext(Dispatchers.IO) { clipsForSource(ctx, src, force = false).first }

    suspend fun loadClips(
        ctx: Context, prefs: UserPrefs, report: FetchReport, force: Boolean = false,
        onFirstBatch: suspend (List<Clip>) -> Unit = {},
    ): Map<String, List<Clip>> = coroutineScope {
        val t0 = System.currentTimeMillis()
        val active = activeSources(prefs)
        // Bounded concurrency: leaves bandwidth for the Hero WebView + RSS.
        val gate = Semaphore(6)
        // Publish the first usable feeds without waiting for slow broadcasters.
        val first = kotlinx.coroutines.channels.Channel<List<Clip>>(active.size.coerceAtLeast(1))
        val requests = active.map { src ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val (clips, cached) = clipsForSource(ctx, src, force)
                    first.send(clips)
                    Triple(src.id, clips, cached)
                }
            }
        }
        val partial = mutableListOf<Clip>()
        for (i in active.indices) {
            partial.addAll(first.receive())
            if (partial.isNotEmpty() && (i >= 1 || active.size == 1)) {
                onFirstBatch(partial.toList())
                break
            }
        }
        val results = requests.awaitAll()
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
            // No coordinates = no weather; never substitute another
            // city's coordinates (validCoordinates rejects NaN).
            (m["latitude"] as? Double) ?: Double.NaN,
            (m["longitude"] as? Double) ?: Double.NaN,
        )
    }

    data class Weather(val tempC: Double, val code: Int)

    suspend fun weather(lat: Double, lon: Double): Weather? =
        withContext(Dispatchers.IO) {
            if (!Logic.validCoordinates(lat, lon)) return@withContext null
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

    // B7: atomic snapshot writes (TVs get unplugged mid-write) and
    // one lock so concurrent saves of a file cannot interleave.
    private val snapshotLock = Any()
    private fun writeAtomic(ctx: Context, name: String, text: String) {
        synchronized(snapshotLock) {
            val af = AtomicFile(file(ctx, name))
            val out = af.startWrite()
            try {
                out.write(text.toByteArray(Charsets.UTF_8))
                af.finishWrite(out)
            } catch (e: Exception) {
                af.failWrite(out); throw e
            }
        }
    }

    // v1.5: saves are suspend+IO. v1.4 wrote them synchronously on
    // Main (small TSVs, but part of the startup block audit).
    suspend fun savePool(ctx: Context, pool: List<Clip>) =
        withContext(Dispatchers.IO) {
            try { writeAtomic(ctx, "snap_pool.tsv", Logic.encodeClips(pool)) }
            catch (_: Exception) { }
        }

    suspend fun saveQueue(ctx: Context, queue: List<Clip>) =
        withContext(Dispatchers.IO) {
            try { writeAtomic(ctx, "snap_queue.tsv", Logic.encodeClips(queue)) }
            catch (_: Exception) { }
        }

    suspend fun saveHeadlines(ctx: Context, items: List<Headline>) =
        withContext(Dispatchers.IO) {
            try {
writeAtomic(ctx, "snap_headlines.tsv", Logic.encodeHeadlines(items))
            } catch (_: Exception) { }
        }

    suspend fun saveLive(ctx: Context, items: List<LiveChannel>) =
        withContext(Dispatchers.IO) {
            try { writeAtomic(ctx, "snap_live.tsv", Logic.encodeLive(items)) }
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
                if (!f.exists()) writeAtomic(ctx, name, "")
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
        p.placeConfirmed = sp.getBoolean("placeConfirmed", p.setupDone) && p.city.isNotBlank()
        p.playerVariantChosen = sp.getBoolean("playerVariantChosen", false)
        p.playerVariant = Logic.migratePlayerVariant(
            if (sp.contains("playerVariant")) sp.getInt("playerVariant", 1)
            else null,
            p.playerVariantChosen)
        sp.getStringSet("favLive", null)?.let { p.favLive = it.toMutableSet() }
        sp.getStringSet("watched", null)?.let { p.watched = it.toMutableSet() }
        p.category = sp.getString("category", "all") ?: "all"
        Logic.decodeClips(sp.getString("watchedClips", "").orEmpty()).associateByTo(p.watchedClips) { it.videoId }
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
        p.idleFullscreenSec = sp.getInt("idleFullscreenSec", 60)
            .takeIf { it in setOf(0, 30, 60, 120, 300) } ?: 60
        p.defaultQuality = sp.getString("defaultQuality", "auto")
            ?.takeIf { q -> V128.qualityOptions.any { it.first == q } } ?: "auto"
        p.customSources = V128.decodeCustomSources(sp.getString("customSources", "").orEmpty())
        p.weatherPrimaryF = sp.getBoolean("weatherPrimaryF", true)
        // First v1.1 load over v1.0 data: enable new relevant sources.
        if (!sp.getBoolean("v11", false) && sp.contains("enabledSources"))
            Logic.migrateEnabled(p)
        // First v1.30 load: enable new Libya sources for Libya users.
        if (!sp.getBoolean("v130", false) && sp.contains("enabledSources"))
            Logic.migrateV130(p)
        return p
    }

    @Synchronized
    fun save(ctx: Context, p: UserPrefs) {
        val watchedOrder = p.watchedOrder
        // Only the ordering hint is bounded. Pruning membership would put
        // previously watched videos back into search and the newscast.
        val watchedSet = p.watchedMembership()
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("setupDone", p.setupDone)
            .putBoolean("setupSkipped", p.setupSkipped)
            .putString("city", p.city).putString("region", p.region)
            .putString("country", p.country)
            .putString("lat", p.lat.toString()).putString("lon", p.lon.toString())
            .putStringSet("followCountries", HashSet(p.followCountries))
            .putBoolean("v11", true)
            .putBoolean("v130", true)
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
            .putString("watchedClips", Logic.encodeClips(p.watchedClips.values.toList()))
            .putString("watchedOrder", watchedOrder.joinToString(","))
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
            .putInt("idleFullscreenSec", p.idleFullscreenSec)
            .putString("defaultQuality", p.defaultQuality)
            .putString("customSources", V128.encodeCustomSources(p.customSources))
            .putBoolean("weatherPrimaryF", p.weatherPrimaryF)
            .apply()
    }
}
