package com.mizan.sreebnews

import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Pure logic: no Android dependencies, unit-tested. */
object Logic {

    // v1.9: every Regex precompiled once. v1.8 classify() compiled
    // ~120 keyword Regexes PER CLIP; categoryCounts/categoryQueue
    // over the 694-clip pool on Main = ~83k compilations per
    // recompute -> interaction ANR (Weather select, tab switch).
    // Decimal (&#8217;) and hex (&#x2019;) character references.
    private val numericEntityRegex = Regex("&#(?:[xX]([0-9A-Fa-f]+)|([0-9]+));")
    private val tagStripRegex = Regex("<[^>]+>")
    private val whitespaceRegex = Regex("\\s+")
    private val urlRegex = Regex("""https?://\S+""")
    private val wwwRegex = Regex("""www\.\S+""")
    private val nonAlnumRegex = Regex("[^a-z0-9 ]")
    private val tokenRegex = Regex("[^a-z0-9\u0600-\u06FF ]")
    private val bracketRegex = Regex("""\[[^\]]*\]""")
    private val parenRegex = Regex("""\([^)]*\)""")
    private val prefixRegex = Regex("""^[a-z]{2,3}\s*[:|]\s*""")
    private val tagRegexCache = HashMap<String, Regex>()

    // ---------- XML helpers ----------
    fun unescape(s: String): String {
        var r = s.replace("<![CDATA[", "").replace("]]>", "")
        r = r.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&#39;", "'").replace("&nbsp;", " ")
        // Decode to full code points: Int.toChar() truncated anything above
        // U+FFFF (emoji) and hex references were left undecoded.
        r = numericEntityRegex.replace(r) { m ->
            val cp = m.groups[1]?.value?.toIntOrNull(16)
                ?: m.groups[2]?.value?.toIntOrNull()
            if (cp != null && cp in 1..0x10FFFF && cp !in 0xD800..0xDFFF)
                String(Character.toChars(cp)) else ""
        }
        return r.replace("&amp;", "&").trim()
    }

    fun stripTags(s: String): String = unescape(s.replace(tagStripRegex, " "))
        .replace(whitespaceRegex, " ").trim()

    private fun tag(block: String, name: String): String? {
        val rx = synchronized(tagRegexCache) {
            tagRegexCache.getOrPut(name) {
                Regex("<$name(?:\\s[^>]*)?>(.*?)</$name>",
                    RegexOption.DOT_MATCHES_ALL) } }
        val m = rx.find(block) ?: return null
        return unescape(m.groupValues[1])
    }

    fun parseIsoMs(s: String?): Long {
        if (s.isNullOrBlank()) return 0L
        val fmts = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'", "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss zzz",
        )
        for (f in fmts) {
            try {
                val df = SimpleDateFormat(f, Locale.US)
                df.timeZone = TimeZone.getTimeZone("UTC")
                return df.parse(s.trim())?.time ?: continue
            } catch (_: Exception) { }
        }
        return 0L
    }

    private val entryRegex = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
    private val thumbRegex = Regex("""<media:thumbnail[^>]*url="([^"]+)""")
    private val itemRegex = Regex("<item(?:\\s[^>]*)?>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
    private val mediaThumbRegex =
        Regex("""<media:(?:thumbnail|content)[^>]*url="([^"]+)""")
    private val enclosureRegex = Regex(
        """<enclosure[^>]*url="([^"]+\.(?:jpg|jpeg|png|webp)[^"]*)""",
        RegexOption.IGNORE_CASE)
    private val imgRegex = Regex("""<img[^>]*src="([^"]+)""")

    // ---------- YouTube Atom feed ----------
    fun parseYouTubeFeed(xml: String, source: Source): List<Clip> {
        val out = mutableListOf<Clip>()
        for (m in entryRegex.findAll(xml)) {
            val b = m.groupValues[1]
            val vid = tag(b, "yt:videoId") ?: continue
            val title = tag(b, "title") ?: continue
            if (isLiveTitle(title)) continue
            val thumb = thumbRegex.find(b)?.groupValues?.get(1)
                ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
            out.add(
                Clip(vid, title, source.id, source.name,
                    parseIsoMs(tag(b, "published")), thumb)
            )
        }
        return out
    }

    fun isLiveTitle(title: String): Boolean {
        val t = title.trim().lowercase(Locale.US)
        return t.startsWith("live:") || t.startsWith("live |") || t.startsWith("watch live") ||
            t.contains("live stream") || t.startsWith("\uD83D\uDD34")
    }

    fun feedUrls(channelId: String): List<String> = listOf(
        "https://www.youtube.com/feeds/videos.xml?playlist_id=UULF${channelId.removePrefix("UC")}",
        "https://www.youtube.com/feeds/videos.xml?channel_id=$channelId",
    )

    // ---------- RSS ----------
    fun parseRss(xml: String, sourceName: String): List<Headline> {
        val out = mutableListOf<Headline>()
        for (m in itemRegex.findAll(xml)) {
            val b = m.groupValues[1]
            val title = tag(b, "title") ?: continue
            val link = tag(b, "link") ?: ""
            val desc = cleanSummary(tag(b, "description") ?: "", title)
            val thumb = mediaThumbRegex.find(b)?.groupValues?.get(1)
                ?: enclosureRegex.find(b)?.groupValues?.get(1)
                ?: imgRegex.find(tag(b, "description") ?: "")?.groupValues?.get(1)
                ?: ""
            // Google News appends " - Publisher" to titles; keep publisher as source.
            var src = sourceName
            var ttl = title
            if (sourceName == "Google News") {
                val idx = title.lastIndexOf(" - ")
                if (idx > 5) { src = title.substring(idx + 3).trim(); ttl = title.substring(0, idx).trim() }
            }
            out.add(Headline(ttl, desc, src, link,
                parseIsoMs(tag(b, "pubDate") ?: tag(b, "dc:date")), thumb))
        }
        return out
    }

    fun googleGeoUrl(city: String, region: String, countryCode: String = "US"): String {
        val c = Countries.byCode(countryCode)
        val q = URLEncoder.encode("$city $region", "UTF-8")
        return "https://news.google.com/rss/search?q=$q&hl=${c.googleHl}&gl=${c.code}&ceid=${c.code}:${c.googleCeidLang}"
    }

    /** National top-stories feed for the selected country. */
    fun googleNationalUrl(countryCode: String): String {
        val c = Countries.byCode(countryCode)
        return "https://news.google.com/rss?hl=${c.googleHl}&gl=${c.code}&ceid=${c.code}:${c.googleCeidLang}"
    }

    fun googleTopicUrl(topic: String, countryCode: String = "US"): String? {
        val t = when (topic) {
            "world" -> "WORLD"; "business" -> "BUSINESS"; "tech" -> "TECHNOLOGY"
            "sports" -> "SPORTS"; "entertainment" -> "ENTERTAINMENT"; "national" -> "NATION"
            else -> return null
        }
        val c = Countries.byCode(countryCode)
        return "https://news.google.com/rss/headlines/section/topic/$t?hl=${c.googleHl}&gl=${c.code}&ceid=${c.code}:${c.googleCeidLang}"
    }

    fun googleSearchUrl(query: String, lang: String, countryCode: String? = null): String {
        val q = URLEncoder.encode(query, "UTF-8")
        val c = countryCode?.let { Countries.byCode(it) }
        return if (c != null)
            "https://news.google.com/rss/search?q=$q&hl=${c.googleHl}&gl=${c.code}&ceid=${c.code}:${c.googleCeidLang}"
        else if (lang == "ar")
            "https://news.google.com/rss/search?q=$q&hl=ar&gl=LY&ceid=LY:ar"
        else "https://news.google.com/rss/search?q=$q&hl=en-US&gl=US&ceid=US:en"
    }

    // ---------- Minimal JSON parser (objects/arrays/strings/numbers/bools/null) ----------
    fun parseJson(text: String): Any? {
        val p = JsonParser(text)
        return try { p.document() } catch (_: IllegalArgumentException) { null }
            catch (_: IndexOutOfBoundsException) { null }
    }

    private class JsonParser(private val s: String) {
        private var i = 0
        private fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun document(): Any? {
            val root = value(0)
            ws(); require(i == s.length)
            return root
        }
        private fun value(depth: Int): Any? {
            ws(); require(depth <= 64 && i < s.length)
            return when (s[i]) {
                '{' -> obj(depth); '[' -> arr(depth); '"' -> str()
                't' -> { lit("true"); true }; 'f' -> { lit("false"); false }
                'n' -> { lit("null"); null }; else -> num()
            }
        }
        private fun lit(w: String) { require(s.startsWith(w, i)); i += w.length }
        private fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>(); i++; ws()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                ws(); val k = str(); ws(); require(i < s.length && s[i] == ':'); i++
                m[k] = value(depth + 1); ws()
                if (i < s.length && s[i] == ',') { i++; continue }
                require(i < s.length && s[i] == '}'); i++; break
            }
            return m
        }
        private fun arr(depth: Int): List<Any?> {
            val l = mutableListOf<Any?>(); i++; ws()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                l.add(value(depth + 1)); ws()
                if (i < s.length && s[i] == ',') { i++; continue }
                require(i < s.length && s[i] == ']'); i++; break
            }
            return l
        }
        private fun str(): String {
            require(s[i] == '"'); i++
            val start = i
            while (i < s.length) {
                val c = s[i]
                if (c == '"') {
                    val res = s.substring(start, i)
                    i++
                    return res
                }
                if (c == '\\') break
                require(c >= ' ')
                i++
            }
            require(i < s.length)
            val sb = StringBuilder(s.substring(start, i))
            while (i < s.length) {
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' && i < s.length -> when (s[i++]) {
                        '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'u' -> {
                            require(i + 4 <= s.length)
                            sb.append(requireNotNull(s.substring(i, i + 4).toIntOrNull(16)).toChar())
                            i += 4
                        }
                        else -> throw IllegalArgumentException("Invalid JSON escape")
                    }
                    else -> { require(c >= ' '); sb.append(c) }
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }
        private fun num(): Double {
            val start = i
            while (i < s.length && s[i] in "-+0123456789.eE") i++
            val token = s.substring(start, i)
            require(token.isNotEmpty() && token[0] in "-0123456789")
            return requireNotNull(token.toDoubleOrNull()?.takeIf { it.isFinite() })
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun asMap(v: Any?) = v as? Map<String, Any?>
    @Suppress("UNCHECKED_CAST")
    private fun asList(v: Any?) = v as? List<Any?> ?: emptyList()
    private fun asStr(v: Any?) = v as? String ?: ""

    // ---------- iptv-org join ----------
    val knownNetworks = listOf(
        "ABC News", "CBS News", "NBC News", "LiveNOW", "Scripps", "Bloomberg",
        "Al Jazeera", "France 24", "DW", "Euronews", "Sky News", "TRT World",
        "WeatherNation", "Newsmax", "Cheddar", "Reuters", "Associated Press",
    )

    private data class IptvCandidate(
        val id: String,
        val name: String,
        val chCountry: String,
        val langs: List<String>,
        val subdivName: String,
        val legacyLogo: String,
        val rankBase: Int,
    )

    private fun extractIptvCandidates(
        channelsJson: String,
        country: String,
        languages: Set<String>,
        region: String,
    ): Pair<List<IptvCandidate>, HashSet<String>> {
        val langCodes = mapOf(
            "eng" to "en", "ara" to "ar", "deu" to "de", "fra" to "fr",
            "tur" to "tr", "hin" to "hi", "urd" to "ur",
        )
        val candidates = mutableListOf<IptvCandidate>()
        val wantedIds = HashSet<String>()
        for (c in asList(parseJson(channelsJson))) {
            val m = asMap(c) ?: continue
            if (m["is_nsfw"] == true) continue
            val cats = asList(m["categories"]).map { asStr(it) }
            if ("news" !in cats) continue
            val id = asStr(m["id"]); val name = asStr(m["name"])
            if (id.isEmpty() || name.isEmpty()) continue
            val chCountry = asStr(m["country"])
            val langs = asList(m["languages"]).map { asStr(it) }
            val langMatch = langs.any { l -> langCodes[l] in languages }
            val knownIdx = knownNetworks.indexOfFirst {
                name.contains(it, ignoreCase = true)
            }
            if (chCountry != country && !langMatch && knownIdx < 0) continue
            var rank = 1000
            if (chCountry == country) rank -= 600
            val subdiv = asStr(m["subdivision"])
            if (region.isNotBlank() && subdiv.isNotBlank() &&
                (subdiv.contains(region, ignoreCase = true) ||
                    region.contains(subdiv, ignoreCase = true))) rank -= 100
            if (knownIdx >= 0) rank -= (knownNetworks.size - knownIdx) * 4
            if (langMatch) rank -= 40
            candidates.add(IptvCandidate(id, name, chCountry, langs, subdiv, asStr(m["logo"]), rank))
            wantedIds.add(id)
        }
        return candidates to wantedIds
    }

    fun isHttpResource(url: String, secureOnly: Boolean = false): Boolean = try {
        val parsed = URI(url)
        val scheme = parsed.scheme?.lowercase(Locale.ROOT)
        // URI.host is null for hosts containing '_' (legal in the wild,
        // e.g. cdn_edge.example.com); fall back to the raw authority.
        val host = parsed.host ?: parsed.authority
            ?.substringAfter('@')?.substringBefore(':')
            ?.takeIf { it.isNotBlank() && it.all { c ->
                c.isLetterOrDigit() || c in "._-" } }
        !host.isNullOrBlank() && parsed.userInfo == null &&
            (scheme == "https" || (!secureOnly && scheme == "http"))
    } catch (_: Exception) { false }

    private fun buildIptvStreamMap(
        streamsJson: String,
        wantedIds: Set<String>,
    ): HashMap<String, List<String>> {
        val raw = HashMap<String, MutableList<String>>()
        for (s in asList(parseJson(streamsJson))) {
            val m = asMap(s) ?: continue
            val ch = asStr(m["channel"]); val url = asStr(m["url"])
            if (ch !in wantedIds || !isHttpResource(url)) continue
            raw.getOrPut(ch) { mutableListOf() }.add(url)
        }
        val out = HashMap<String, List<String>>(raw.size)
        for ((ch, list) in raw) {
            out[ch] = list.distinct().sortedByDescending { it.startsWith("https://") }
        }
        return out
    }

    private fun buildIptvLogoMap(
        logosJson: String,
        wantedIds: Set<String>,
    ): HashMap<String, String> {
        val logoByChannel = HashMap<String, String>()
        if (logosJson.isBlank()) return logoByChannel
        for (l in asList(parseJson(logosJson))) {
            val m = asMap(l) ?: continue
            if (m["in_use"] == false) continue
            val fmt = asStr(m["format"]).uppercase(Locale.US)
            if (fmt !in setOf("PNG", "JPG", "JPEG", "WEBP", "GIF")) continue
            val ch = asStr(m["channel"]); val url = asStr(m["url"])
            if (ch.isEmpty() || url.isEmpty() || ch !in wantedIds) continue
            val w = (m["width"] as? Double)?.toInt() ?: 0
            val prev = logoByChannel[ch]
            if (prev == null || (w in 100..1200 && prev.isNotEmpty()))
                logoByChannel[ch] = url
        }
        return logoByChannel
    }

    fun joinIptv(
        channelsJson: String, streamsJson: String,
        country: String, languages: Set<String>, cap: Int = 40,
        region: String = "", logosJson: String = "",
    ): List<LiveChannel> {
        // Parse each multi-MB JSON sequentially so their ASTs never coexist in RAM.
        val (candidates, wantedIds) = extractIptvCandidates(channelsJson, country, languages, region)
        if (candidates.isEmpty()) return emptyList()
        val urlsByChannel = buildIptvStreamMap(streamsJson, wantedIds)
        val logoByChannel = buildIptvLogoMap(logosJson, wantedIds)
        data class Scored(var ch: LiveChannel, var rank: Int)
        val out = mutableListOf<Scored>()
        val byNorm = HashMap<String, Scored>()
        for (c in candidates) {
            val urls = urlsByChannel[c.id] ?: continue
            if (urls.isEmpty()) continue
            val key = normalizeLiveName(c.name)
            var rank = c.rankBase
            if (urls.first().startsWith("https://")) rank -= 5
            val existing = byNorm[key]
            if (existing == null) {
                val sc = Scored(
                    LiveChannel(c.name, logoByChannel[c.id] ?: c.legacyLogo, urls, c.chCountry, c.langs, c.subdivName),
                    rank)
                byNorm[key] = sc; out.add(sc)
            } else {
                // Same channel, variant entry ("ABC News Live 10"): fold its
                // streams in as failover alternates, keep the canonical
                // (shortest) name, a real logo, and the best rank.
                val mergedUrls = (existing.ch.urls + urls).distinct()
                    .sortedByDescending { it.startsWith("https://") }
                existing.ch = existing.ch.copy(
                    name = if (c.name.length < existing.ch.name.length) c.name
                        else existing.ch.name,
                    logo = existing.ch.logo.ifBlank { logoByChannel[c.id] ?: c.legacyLogo },
                    urls = mergedUrls,
                    subdivision = existing.ch.subdivision.ifBlank { c.subdivName },
                )
                if (rank < existing.rank) existing.rank = rank
            }
        }
        return out.sortedBy { it.rank }.take(cap).map { it.ch }
    }

    // ---------- Queue mixing ----------
    /** A source joins the user's newscast when it is world, from the
     *  selected country (local or national), or from a followed country. */
    fun isRelevant(src: Source, prefs: UserPrefs): Boolean =
        V128.isCustom(src) || src.level == Level.WORLD ||
            src.country == prefs.country || src.country in prefs.followCountries

    /** Queue tier: 0 local (your region), 1 local (your country),
     *  2 national, 3 followed country, 4 world. */
    fun sourceTier(src: Source, prefs: UserPrefs): Int = when {
        src.country == prefs.country && src.level == Level.LOCAL &&
            src.region.equals(prefs.region, ignoreCase = true) -> 0
        src.country == prefs.country && src.level == Level.LOCAL -> 1
        src.country == prefs.country && src.level == Level.NATIONAL -> 2
        src.country in prefs.followCountries && src.level != Level.WORLD -> 3
        else -> 4
    }

    fun sourceWeight(src: Source, prefs: UserPrefs): Double {
        // balance 0 = mostly local, 4 = mostly world. Tier dominates at
        // balanced (hero starts local/national even against a fresher
        // world clip); the balance factor only overturns it at the ends.
        val b = prefs.balance.coerceIn(0, 4)
        val tierW = doubleArrayOf(3.0, 2.2, 1.8, 1.2, 1.0)[sourceTier(src, prefs)]
        val localFactor = doubleArrayOf(2.0, 1.5, 1.15, 0.8, 0.55)[b]
        val worldFactor = doubleArrayOf(0.55, 0.8, 1.0, 1.4, 2.0)[b]
        val factor = if (sourceTier(src, prefs) <= 2) localFactor else worldFactor
        return tierW * factor
    }

    /** Grouped sources for the sources step: Local, National, followed, World.
     *  Language-filtered like v1.0. Headers are display-only. */
    fun groupedSources(prefs: UserPrefs): List<Pair<String, List<Source>>> {
        val visible = V128.allSources(prefs).filter {
            it.language in prefs.languages && isRelevant(it, prefs)
        }
        val groups = mutableListOf<Pair<String, List<Source>>>()
        val local = visible.filter { it.country == prefs.country && it.level == Level.LOCAL }
        val localHere = local.filter { it.region.equals(prefs.region, ignoreCase = true) }
        val localElse = local.filter { it !in localHere }
        if (localHere.isNotEmpty())
            groups.add("Local — ${prefs.region.ifBlank { prefs.city }}" to localHere)
        if (localElse.isNotEmpty()) {
            val label = if (localHere.isEmpty())
                "Local — ${Countries.byCode(prefs.country).nameEn}"
            else "Local — other ${Countries.byCode(prefs.country).nameEn} cities"
            groups.add(label to localElse)
        }
        val national = visible.filter { it.country == prefs.country && it.level == Level.NATIONAL }
        if (national.isNotEmpty())
            groups.add("National — ${Countries.byCode(prefs.country).nameEn}" to national)
        for (code in prefs.followCountries.sorted()) {
            if (code == prefs.country) continue
            val followed = visible.filter { it.country == code && it.level != Level.WORLD }
            if (followed.isNotEmpty())
                groups.add("Places you follow — ${Countries.byCode(code).nameEn}" to followed)
        }
        val world = visible.filter { it.level == Level.WORLD && !V128.isCustom(it) }
        if (world.isNotEmpty()) groups.add("World" to world)
        val custom = visible.filter { V128.isCustom(it) }
        if (custom.isNotEmpty()) groups.add("Your sources" to custom)
        return groups
    }

    /** Switch country: keep stars/hidden/scores/watched, auto-enable the new
     *  country's local+national sources, add its primary language. */
    fun applyCountry(prefs: UserPrefs, code: String) {
        val next = code.uppercase(Locale.ROOT)
        if (prefs.country != next) {
            prefs.city = ""; prefs.region = ""
            prefs.lat = Double.NaN; prefs.lon = Double.NaN
            prefs.placeConfirmed = false
        }
        prefs.country = next
        prefs.languages.add(Countries.byCode(code).primaryLang)
        for (src in Catalog.sources) {
            if (src.country == prefs.country && src.level != Level.WORLD &&
                src.id !in prefs.hiddenSources) prefs.enabledSources.add(src.id)
        }
    }

    fun applyFollow(prefs: UserPrefs, code: String, follow: Boolean) {
        if (follow) {
            prefs.followCountries.add(code.uppercase())
            prefs.languages.add(Countries.byCode(code).primaryLang)
            for (src in Catalog.sources) {
                if (src.country == code.uppercase() && src.level != Level.WORLD &&
                    src.id !in prefs.hiddenSources) prefs.enabledSources.add(src.id)
            }
        } else prefs.followCountries.remove(code.uppercase())
    }

    /** v1.0 -> v1.1 upgrade: enable newly added relevant sources without
     *  resurrecting anything the user had turned off in v1.0. */
    fun migrateEnabled(prefs: UserPrefs) {
        for (src in Catalog.sources) {
            if (src.id !in Catalog.v10Ids && isRelevant(src, prefs) &&
                src.id !in prefs.hiddenSources) prefs.enabledSources.add(src.id)
        }
    }

    /** v1.29 -> v1.30 upgrade: enable the new Libya sources for users
     *  in/following Libya, without resurrecting hidden sources. Users
     *  not following Libya get them enabled later by applyFollow. */
    fun migrateV130(prefs: UserPrefs) {
        for (src in Catalog.sources) {
            if (src.id in Catalog.v130Ids && isRelevant(src, prefs) &&
                src.id !in prefs.hiddenSources) prefs.enabledSources.add(src.id)
        }
    }

    fun buildQueue(
        clipsBySource: Map<String, List<Clip>>,
        prefs: UserPrefs,
        nowMs: Long,
        limit: Int = 60,
    ): List<Clip> {
        data class Scored(val clip: Clip, val score: Double)
        val scored = mutableListOf<Scored>()
        for ((srcId, clips) in clipsBySource) {
            val src = V128.sourceById(prefs, srcId) ?: continue
            if (srcId in prefs.hiddenSources) continue
            if (srcId !in prefs.enabledSources) continue
            if (src.language !in prefs.languages) continue
            if (!isRelevant(src, prefs)) continue
            val w = sourceWeight(src, prefs) *
                (1.0 + (prefs.scores[srcId] ?: 0.0).coerceIn(-0.8, 3.0)) *
                (if (srcId in prefs.starredSources) 4.0 else 1.0)
            for (clip in clips) {
                if (clip.videoId in prefs.watched) continue
                val ageH = ((nowMs - clip.publishedMs).coerceAtLeast(0)) / 3_600_000.0
                val freshness = 0.35 + 0.65 / (1.0 + ageH / 12.0)
                scored.add(Scored(clip, w * freshness))
            }
        }
        // Round-robin by source in score order so one prolific source
        // doesn't flood the newscast: sort, then interleave.
        val sorted = scored.sortedByDescending { it.score }.map { it.clip }
        val bySource = LinkedHashMap<String, ArrayDeque<Clip>>()
        for (c in sorted) bySource.getOrPut(c.sourceId) { ArrayDeque() }.add(c)
        val out = mutableListOf<Clip>()
        val seen = HashSet<String>()
        var added = true
        while (added && out.size < limit) {
            added = false
            for ((_, q) in bySource) {
                if (out.size >= limit) break
                val c = q.removeFirstOrNull() ?: continue
                if (seen.add(c.videoId)) { out.add(c); added = true }
            }
        }
        return out
    }

    // ---------- Personalization scores ----------
    fun updateScore(current: Double, watchedSeconds: Long, finished: Boolean): Double {
        val delta = when {
            finished -> 0.30
            watchedSeconds >= 60 -> 0.15
            watchedSeconds >= 20 -> 0.05
            watchedSeconds < 8 -> -0.20
            else -> 0.0
        }
        return (current + delta).coerceIn(-1.0, 3.0)
    }

    // ---------- Headline summary cleaning ----------
    /** Clean display summary: strip HTML/entities, drop raw URLs and
     *  URL-only or title-duplicate text. Never returns a bare link. */
    fun cleanSummary(raw: String, title: String = ""): String {
        var s = stripTags(raw)
        s = s.replace(urlRegex, " ")
            .replace(wwwRegex, " ")
            .replace(whitespaceRegex, " ").trim()
            .trim('-', '–', '|', '·', ' ')
        if (s.isBlank()) return ""
        // Google News descriptions are often just "Title Publisher" again.
        val norm = { x: String -> x.lowercase(Locale.US).replace(nonAlnumRegex, " ")
            .replace(whitespaceRegex, " ").trim() }
        if (title.isNotBlank() && norm(s).startsWith(norm(title))) {
            val rest = s.substring(title.length.coerceAtMost(s.length)).trim('-', ' ', '|')
            // Remainder is usually only the publisher name; not a summary.
            if (rest.split(" ").size <= 4) return ""
            s = rest
        }
        return s
    }

    // ---------- Setup navigation state machine ----------
    /** Pure setup flow: 7 steps. Back from step 0 exits; Next on the last
     *  step finishes; single-step mode (from Settings) finishes on Next
     *  and exits on Back. */
    data class SetupNav(val step: Int, val singleStep: Boolean = false) {
        companion object { const val STEP_COUNT = 7 }
        val isLast: Boolean get() = singleStep || step >= STEP_COUNT - 1
        fun next(): SetupNav? = when {
            isLast -> null // caller finishes
            else -> copy(step = step + 1)
        }
        fun back(): SetupNav? = when {
            singleStep -> null // caller exits to Settings
            step <= 0 -> null // caller exits to Home, selections kept
            else -> copy(step = step - 1)
        }
        fun jumpTo(target: Int): SetupNav =
            copy(step = target.coerceIn(0, STEP_COUNT - 1), singleStep = false)
    }

    // ---------- Diagnostics ----------
    fun diagnosticsClipCount(
        pool: List<Clip>, queue: List<Clip>, reportClipsTotal: Int,
    ): Int {
        val activePool = pool.ifEmpty { queue }
        return if (activePool.isNotEmpty()) activePool.size else reportClipsTotal
    }

    fun diagnosticsSourceCount(
        pool: List<Clip>, queue: List<Clip>, reportSourcesOk: Int,
    ): Int {
        val activePool = pool.ifEmpty { queue }
        return activePool.map { it.sourceId }.distinct().size
            .coerceAtLeast(reportSourcesOk)
    }

    /** Counts come from what is actually on screen, never a stale report. */
    fun diagnosticsLine(
        clipSources: Int, clips: Int, headlines: Int, live: Int,
        lastFetchMs: Long, fromCache: Boolean, loading: Boolean,
    ): String {
        val last = if (lastFetchMs > 0)
            SimpleDateFormat("HH:mm:ss", Locale.US).format(java.util.Date(lastFetchMs))
        else "not yet"
        return "Diagnostics: $clipSources clip sources • $clips clips • " +
            "$headlines headlines • $live live • last fetch $last" +
            (if (fromCache) " • cache used" else "") +
            (if (loading) " • fetching…" else "")
    }

    // ---------- Live channel name normalization / dedupe ----------
    /** "ABC News Live 1", "ABC News Live 10", "ABC News Live HD" are one
     *  channel. Strip quality tags, bracketed notes and a trailing variant
     *  number after live/news/tv/channel — but keep real numbers that are
     *  part of the name ("France 24", "Channel 4 News", "WTHR 13"). */
    fun normalizeLiveName(name: String): String {
        var n = name.lowercase(Locale.US)
            .replace(bracketRegex, " ")
            .replace(parenRegex, " ")
            .replace(prefixRegex, "")
            .replace(tokenRegex, " ")
            .replace(whitespaceRegex, " ").trim()
        val quality = setOf("hd", "sd", "fhd", "uhd", "4k", "720p", "1080p",
            "480p", "360p", "hq")
        var tokens = n.split(" ").filter { it.isNotBlank() && it !in quality }
        // trailing variant number: "... live 10", "... news 2", "... tv 3"
        while (tokens.size >= 3 && tokens.last().all { it.isDigit() } &&
            tokens[tokens.size - 2] in setOf("live", "news", "tv", "channel")) {
            tokens = tokens.dropLast(1)
        }
        n = tokens.joinToString(" ")
        return n.ifBlank { name.lowercase(Locale.US).trim() }
    }

    /** Fanous-style live categories for our channels. */
    fun liveGroups(
        channels: List<LiveChannel>, prefs: UserPrefs,
    ): List<Pair<String, List<LiveChannel>>> {
        val fav = channels.filter { normalizeLiveName(it.name) in prefs.favLive }
        val local = channels.filter {
            it.country == prefs.country && it.subdivision.isNotBlank() &&
                (it.subdivision.contains(prefs.region, ignoreCase = true) ||
                    prefs.region.contains(it.subdivision, ignoreCase = true))
        }
        val national = channels.filter { it.country == prefs.country && it !in local }
        val followed = channels.filter {
            it.country in prefs.followCountries && it.country != prefs.country
        }
        val world = channels.filter {
            it !in local && it !in national && it !in followed
        }
        val groups = mutableListOf<Pair<String, List<LiveChannel>>>()
        groups.add("All channels" to channels)
        if (fav.isNotEmpty()) groups.add("Favorites" to fav)
        if (local.isNotEmpty()) groups.add("Local — ${prefs.region}" to local)
        if (national.isNotEmpty())
            groups.add("National — ${Countries.byCode(prefs.country).nameEn}" to national)
        if (followed.isNotEmpty()) groups.add("Places you follow" to followed)
        if (world.isNotEmpty()) groups.add("World" to world)
        return groups
    }

    // ---------- Location persistence ----------
    /** Apply an IP-detected place only when the user has never confirmed
     *  a place and setup is unfinished. A confirmed city (Bloomington)
     *  is never overwritten by re-detect (Indianapolis). Returns true if
     *  the detected place was applied. */
    fun applyDetectedPlace(
        prefs: UserPrefs, city: String, region: String, country: String,
        lat: Double, lon: Double,
    ): Boolean {
        if (prefs.placeConfirmed || prefs.setupDone) return false
        if (city.isBlank()) return false
        if (Countries.isKnown(country)) applyCountry(prefs, country)
        prefs.city = city; prefs.region = region
        prefs.lat = lat; prefs.lon = lon
        return true
    }

    /** Confirm the place the user picked/typed: sticks forever after. */
    fun confirmPlace(prefs: UserPrefs, city: String, region: String,
                     lat: Double? = null, lon: Double? = null) {
        val normalizedCity = city.trim().ifBlank { prefs.city }
        val normalizedRegion = region.trim().ifBlank { prefs.region }
        val placeChanged = normalizedCity != prefs.city || normalizedRegion != prefs.region
        prefs.city = normalizedCity
        prefs.region = normalizedRegion
        if (lat != null && lon != null && validCoordinates(lat, lon)) {
            prefs.lat = lat; prefs.lon = lon
        } else if (placeChanged) {
            prefs.lat = Double.NaN; prefs.lon = Double.NaN
        }
        prefs.placeConfirmed = prefs.city.isNotBlank()
    }

    fun validCoordinates(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    // ---------- Headline -> clip matching ----------
    private val stopWords = setOf(
        "the", "a", "an", "and", "or", "of", "to", "in", "on", "for",
        "with", "as", "at", "by", "from", "is", "are", "was", "were",
        "says", "say", "after", "over", "new", "live", "video", "watch",
    )

    fun titleTokens(title: String): Set<String> =
        title.lowercase(Locale.US)
            .replace(tokenRegex, " ")
            .split(" ").filter { it.length > 2 && it !in stopWords }.toSet()

    /** 0..1 title similarity (overlap coefficient). */
    fun titleSimilarity(a: String, b: String): Double {
        val ta = titleTokens(a); val tb = titleTokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        return ta.intersect(tb).size.toDouble() / minOf(ta.size, tb.size)
    }

    /** Publisher name (RSS/Google) -> catalog source ids that may carry
     *  the same story as a clip. */
    fun headlineSourceIds(publisher: String): List<String> {
        val p = publisher.lowercase(Locale.US).trim()
        if (p.isBlank()) return emptyList()
        return when {
            "france 24" in p -> listOf("f24en", "f24ar")
            "bbc" in p -> listOf("bbc")
            "al jazeera" in p || "الجزيرة" in p -> listOf("aje", "aja", "ajmubasher")
            p == "dw" || "deutsche welle" in p -> listOf("dw", "dwar")
            "npr" in p -> listOf("npr")
            "reuters" in p -> listOf("reuters")
            "associated press" in p || p == "ap" -> listOf("ap")
            "abc" in p -> listOf("abc")
            "cbs" in p -> listOf("cbs")
            "nbc" in p -> listOf("nbc")
            "cnn" in p -> listOf("cnn")
            "fox" in p -> listOf("foxnews", "livenow")
            "sky news" in p -> listOf("sky", "skyar")
            "euronews" in p -> listOf("euronews")
            "bloomberg" in p -> listOf("bloomberg")
            "libya" in p || "ليبيا" in p -> listOf("ahrar", "alwasat", "tv218", "libya24",
                "almasar", "salamly", "wasat", "alhadath", "mostakbal", "tanasuh", "libyachannel")
            else -> Catalog.sources.filter {
                it.name.lowercase(Locale.US) in p || p in it.name.lowercase(Locale.US)
            }.map { it.id }
        }
    }

    data class HeadlineMatch(val clip: Clip, val exact: Boolean)

    /** Best clip for a headline: same-source title match first (exact),
     *  else that source's newest clip (not exact), else best title match
     *  from any clip on hand. Null only when there are no clips at all. */
    fun matchHeadlineClip(headline: Headline, clips: List<Clip>): HeadlineMatch? {
        if (clips.isEmpty()) return null
        val ids = headlineSourceIds(headline.source).toSet()
        val sameSource = clips.filter { it.sourceId in ids }
        val scored = sameSource.map { it to titleSimilarity(headline.title, it.title) }
            .sortedByDescending { it.second }
        val best = scored.firstOrNull()
        if (best != null && best.second >= 0.45) return HeadlineMatch(best.first, true)
        if (sameSource.isNotEmpty())
            return HeadlineMatch(sameSource.maxByOrNull { it.publishedMs }!!, false)
        val anyBest = clips.map { it to titleSimilarity(headline.title, it.title) }
            .maxByOrNull { it.second }
        if (anyBest != null && anyBest.second >= 0.6)
            return HeadlineMatch(anyBest.first, true)
        return null
    }

    // ---------- Cache freshness (speed) ----------
    /** A cached payload younger than its TTL is served without network. */
    fun cacheFresh(ageMs: Long, ttlMs: Long): Boolean =
        ageMs in 0..ttlMs

    private val unsafeCacheChars = Regex("[^A-Za-z0-9_.-]")

    /** Cache file name. Already-safe names are returned unchanged (existing
     *  caches stay valid). Otherwise unsafe characters become '_' and a short
     *  hash of the ORIGINAL is appended, so distinct inputs never share a file
     *  (two Arabic city names used to both sanitise to the same underscores)
     *  and very long names stay under filesystem limits. */
    fun safeCacheName(name: String): String {
        val cleaned = name.replace(unsafeCacheChars, "_")
        if (cleaned == name && name.length <= 120) return name
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(name.toByteArray(Charsets.UTF_8))
        val tag = digest.take(4).joinToString("") { "%02x".format(it) }
        val dot = cleaned.lastIndexOf('.')
        val hasExt = dot > 0 && cleaned.length - dot <= 6
        val stem = if (hasExt) cleaned.substring(0, dot) else cleaned
        val ext = if (hasExt) cleaned.substring(dot) else ""
        return stem.take(100) + "-" + tag + ext
    }

    fun weatherLabel(code: Int): String = when (code) {
        0 -> "Clear"; 1, 2 -> "Partly cloudy"; 3 -> "Overcast"
        45, 48 -> "Fog"; 51, 53, 55 -> "Drizzle"
        61, 63, 65 -> "Rain"; 66, 67 -> "Freezing rain"
        71, 73, 75, 77 -> "Snow"; 80, 81, 82 -> "Showers"
        85, 86 -> "Snow showers"; 95 -> "Thunderstorm"
        96, 99 -> "Thunderstorm, hail"; else -> "—"
    }

    // ---------- v1.4: player error guard ----------
    /** Stops the error-skip race seen on the Onn with Player A: every
     *  clip errored, the queue raced 8->29 in seconds and all 60 were
     *  marked watched. After [maxConsecutive] errors in a row the
     *  player stops with a message instead of skipping forever.
     *  A clip that actually plays (state PLAYING) resets the count. */
    class ErrorGuard(private val maxConsecutive: Int = 3) {
        var consecutiveErrors = 0
            private set
        var lastErrorCode = 0
            private set
        var stateChanges = 0
            private set
        var lastState = -99
            private set

        /** Returns true when the player must stop (not skip). */
        fun onError(code: Int): Boolean {
            lastErrorCode = code
            consecutiveErrors++
            return consecutiveErrors >= maxConsecutive
        }

        fun onState(state: Int) {
            stateChanges++
            lastState = state
            if (state == 1) consecutiveErrors = 0 // YT.PlayerState.PLAYING
        }

        fun reset() { consecutiveErrors = 0 }
    }

    /** v1.4 migration: B (nocookie) is the working default. A stored
     *  variant only survives if the user explicitly chose it in
     *  Settings; the v1.3 default (A, never chosen) becomes B. */
    fun migratePlayerVariant(stored: Int?, chosen: Boolean): Int =
        if (chosen && stored != null) stored.coerceIn(0, 1) else 1

    // ---------- v1.4: home snapshot codec ----------
    // Derived home state (queue/headlines/live) persisted as escaped
    // TSV so startup renders in <1s without re-parsing 49 feeds and
    // ~18MB of iptv-org JSON (the 33s "cache" stage on the Onn).
    private fun esc(s: String): String = s
        .replace("\\", "\\\\").replace("\t", "\\t")
        .replace("\n", "\\n").replace("\r", "\\r")

    private fun unesc(s: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> sb.append('\t'); 'n' -> sb.append('\n')
                    'r' -> sb.append('\r'); else -> sb.append(s[i + 1])
                }
                i += 2
            } else { sb.append(s[i]); i++ }
        }
        return sb.toString()
    }

    fun encodeClips(clips: List<Clip>): String = clips.joinToString("\n") {
        listOf(it.videoId, it.title, it.sourceId, it.sourceName,
            it.publishedMs.toString(), it.thumb).joinToString("\t") { f -> esc(f) }
    }

    fun decodeClips(text: String): List<Clip> =
        text.lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
            val f = line.split("\t").map { unesc(it) }
            if (f.size < 6) null
            else Clip(f[0], f[1], f[2], f[3], f[4].toLongOrNull() ?: 0L, f[5])
        }.toList()

    fun encodeHeadlines(items: List<Headline>): String =
        items.joinToString("\n") {
            listOf(it.title, it.summary, it.source, it.link,
                it.publishedMs.toString(), it.thumb)
                .joinToString("\t") { f -> esc(f) }
        }

    fun decodeHeadlines(text: String): List<Headline> =
        text.lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
            val f = line.split("\t").map { unesc(it) }
            if (f.size < 6) null
            else Headline(f[0], f[1], f[2], f[3], f[4].toLongOrNull() ?: 0L, f[5])
        }.toList()

    fun encodeLive(items: List<LiveChannel>): String =
        items.joinToString("\n") {
            listOf(it.name, it.logo, it.urls.joinToString(" "),
                it.country, it.languages.joinToString(","), it.subdivision)
                .joinToString("\t") { f -> esc(f) }
        }

    fun decodeLive(text: String): List<LiveChannel> =
        text.lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
            val f = line.split("\t").map { unesc(it) }
            if (f.size < 6) null
            else LiveChannel(f[0], f[1],
                f[2].split(" ").filter { u -> u.isNotBlank() }, f[3],
                f[4].split(",").filter { l -> l.isNotBlank() }, f[5])
        }.toList()

    // ---------- v1.5: trimmed live cache ----------
    // The full iptv-org join (channels+streams+logos, ~18MB JSON) runs
    // at most once per TTL in the background; its 60-channel result is
    // persisted as TSV and reused while country/languages/region and
    // TTL still match.
    fun trimmedLiveKey(country: String, languages: Set<String>,
                       region: String): String =
        country.uppercase() + "|" +
            languages.map { it.lowercase() }.sorted().joinToString(",") +
            "|" + region.lowercase()

    fun trimmedLiveValid(meta: String, key: String, ageMs: Long,
                         ttlMs: Long): Boolean =
        meta.trim() == key && ageMs in 0 until ttlMs


    // ---------- v1.7: continuous categorized newscast ----------
    /** Category row in the highlight. Local/National/World come from
     *  source level/country; the rest from on-device title+source
     *  keyword classification (EN+AR). A clip is in All plus every
     *  category it matches; unclassified clips are in All only. */
    val categories = listOf(
        "all" to "All", "recent" to "Recently Added", "watched" to "Watched History", "local" to "Local", "national" to "National",
        "world" to "World", "politics" to "Politics",
        "science" to "Science", "tech" to "Tech",
        "weather" to "Weather", "business" to "Business",
        "sports" to "Sports", "health" to "Health",
        "culture" to "Culture",
    )

    fun categoryLabel(id: String): String =
        categories.firstOrNull { it.first == id }?.second ?: "All"

    // Keyword stems, matched on word starts (EN) / substrings (AR,
    // where prefixes attach). Title-based: honest limit, some clips
    // land in All only.
    private val categoryKeywords: Map<String, List<String>> = mapOf(
        "politics" to listOf("politic", "election", "president", "senate",
            "congress", "parliament", "minister", "government", "vote",
            "voter", "campaign", "democrat", "republican", "white house",
            "سياس", "انتخاب", "رئيس", "حكوم", "برلمان", "وزير", "تصويت"),
        "science" to listOf("science", "scienc", "scientif", "scientist", "nasa",
            "space", "astron", "astrophys", "rocket", " mars ", "martian", "moon", "lunar",
            "planet", "exoplanet", "climate", "research", "discovery", "eclipse",
            "telescope", "fossil", "dinosaur", "physics", "physicist", "quantum",
            "chemist", "biolog", "genetic", "genome", "dna", "neuroscien",
            "paleontolog", "archaeolog", "archeolog", "geolog", "asteroid",
            "comet", "meteorite", "meteor shower", "galaxy", "galaxies", "cosmos",
            "cosmic", "black hole", "supernova", "nebula", "spacewalk",
            "spacecraft", "spacex", "starship", "artemis", "james webb", "hubble",
            "international space station", "observatory", "orbit", "solar system",
            "solar flare", "solar storm", "aurora borealis", "northern lights",
            "glacier", "antarctic", "ecosystem", "biodiversity",
            "endangered species", "new species", "extinction", "global warming",
            "greenhouse gas", "carbon emission", "laboratory", "nobel prize",
            "nuclear fusion", "cern", "microscop", "evolutionary",
            "علم", "فضاء", "ناسا", "كوكب", "قمر", "مناخ", "بحث",
            "اكتشاف", "مجرة", "مجرات", "كويكب", "ثقب أسود", "كسوف", "خسوف",
            "تلسكوب", "مركبة فضائ", "رائد فضاء", "رواد فضاء", "رواد الفضاء",
            "محطة الفضاء", "قمر صناعي", "أقمار صناعية", "احتباس حراري",
            "البيئة", "انبعاثات", "ذوبان الجليد", "جينات", "الحمض النووي",
            "حفريات", "ديناصور", "علم الآثار", "اكتشاف أثري", "مختبر",
            "فيزياء", "كيمياء", "علم الأحياء", "علم الفلك", "فلكي", "جائزة نوبل"),
        "tech" to listOf("tech", "technology", "artificial intelligence",
            " ai ", "iphone", "android", "google", "apple", "microsoft",
            "chatgpt", "robot", "software", "app ", "gadget", "chip",
            "تقني", "ذكاء اصطناعي", "هاتف", "روبوت", "تطبيق"),
        "weather" to listOf("weather", "storm", " snow ", "snowfall",
            "snowstorm", "snowy", " rain ", "rainfall", "rainy", "tornado",
            "hurricane", "flood", "heat wave", "forecast", "winter storm",
            "thunderstorm", "cold snap", "heat wave", "طقس", "عاصف", "ثلج", "مطر", "فيضان", "إعصار"),
        "business" to listOf("business", "market", "stock", "economy",
            "inflation", "jobs report", "unemployment", "oil price",
            "trade", "bank", "wall street", "earnings", "tariff", "housing", "mortgage", "rent", "gas price", "cost of living",
            "اقتصاد", "بورص", "أسهم", "سوق", "نفط", "تجارة", "بنك"),
        "sports" to listOf("sport", "game", "team", "football", "soccer",
            "basketball", "baseball", "nfl", "nba", "olympic", "championship",
            "coach", "player", "tournament", "medal", "goal", "score", "رياض", "مباراة", "فريق",
            "كرة", "بطولة", "لاعب"),
        "health" to listOf("health", "doctor", "hospital", "vaccine",
            "disease", "cancer", "virus", " flu ", "influenza", "medical", "patient", "mental health", "covid", "fda", "drug",
            "صحة", "طبيب", "مستشفى", "لقاح", "مرض", "سرطان"),
        "culture" to listOf("culture", "film", "movie", "music", "arts",
            "artist", "artwork", "festival", "museum", "theater", "theatre",
            "celebrity", "actor", "actress", "singer", "song", "album",
            "concert", "award", "oscar", "grammy", "emmy", "netflix",
            "disney", "hollywood", "broadway", "opera", "ballet",
            "painting", "author", "novel", "poetry", "poet", "comedy",
            "comedian", "fashion", "entertainment", "tv show", "series",
            "documentary", "exhibition", "gallery", "dance", "dancer",
            "ثقاف", "فيلم", "موسيقى", "فن", "مهرجان", "متحف", "كتاب",
            "ممثل", "مغني", "أغنية", "مسلسل", "سينما", "مسرح", "رواية"),
    )

    // Specialized sources: their clips belong to that category even
    // when the title carries no keyword.
    private val sourceCategory = mapOf(
        "bloomberg" to "business", "bein" to "sports",
        "tv218" to "culture",
        // v1.30 Libya non-news channels classify by their topic even
        // when the title carries no keyword.
        "kinggta" to "culture", "omarattar" to "culture",
        "rahalista" to "culture", "waseem" to "culture",
        "tanasuh" to "culture", "zaink" to "culture",
        "nourmath" to "science",
        "elsenussi" to "tech", "gaddtech" to "tech",
    )

    private class CategoryMatchers(
        val wordStarts: List<String>,   // EN stems matched at a word start
        val boundaryPhrases: List<String>, // authored with edge spaces (" ai ", "app "): kept untrimmed
        val arabic: List<String>,       // AR substrings (prefixes attach)
    )

    // Precompiled once. Stems the author padded with a space (" ai ",
    // "app ") are whole-word / word-end markers; trimming them turned
    // "ai" into a prefix match for airstrike, airport, aid, appeal...
    private val categoryStems: Map<String, CategoryMatchers> =
        categoryKeywords.mapValues { (_, words) ->
            val en = words.filter { w -> w.none { it in '\u0600'..'\u06FF' } }
            CategoryMatchers(
                wordStarts = en.filter { it == it.trim() },
                boundaryPhrases = en.filter { it != it.trim() },
                arabic = words.filter { w -> w.any { it in '\u0600'..'\u06FF' } },
            )
        }

    private fun containsWordStart(paddedLower: String, stem: String): Boolean {
        var from = 0
        while (true) {
            val idx = paddedLower.indexOf(stem, from)
            if (idx < 0) return false
            if (idx == 0 || paddedLower[idx - 1] !in 'a'..'z') return true
            from = idx + 1
        }
    }

    private val classifyCache =
        object : LinkedHashMap<String, Set<String>>(512, 0.75f, true) {
            override fun removeEldestEntry(
                e: MutableMap.MutableEntry<String, Set<String>>) = size > 3000
        }

    fun isEligibleSource(sourceId: String, prefs: UserPrefs): Boolean {
        if (sourceId in prefs.hiddenSources || sourceId !in prefs.enabledSources)
            return false
        val src = V128.sourceById(prefs, sourceId) ?: return false
        return src.language in prefs.languages && isRelevant(src, prefs)
    }

    fun classify(clip: Clip, prefs: UserPrefs): Set<String> {
        val key = clip.videoId + "|" + clip.sourceId + "|" +
            clip.title.hashCode() + "|" + prefs.country + "|" +
            prefs.followCountries.sorted().joinToString(",")
        synchronized(classifyCache) { classifyCache[key]?.let { return it } }
        val out = mutableSetOf("all")
        val src = V128.sourceById(prefs, clip.sourceId)
        if (src != null) {
            when {
                src.country == prefs.country && src.level == Level.LOCAL ->
                    out.add("local")
                src.country == prefs.country && src.level == Level.NATIONAL ->
                    out.add("national")
                src.level == Level.WORLD -> out.add("world")
                src.country in prefs.followCountries -> out.add("world")
            }
            sourceCategory[src.id]?.let { out.add(it) }
        }
        val lower = clip.title.lowercase(Locale.US)
        val title = " $lower "
        // Punctuation becomes a space so "Is AI taking jobs?" still has
        // " ai " as a standalone word for the boundary phrases.
        val boundary = buildString(lower.length + 2) {
            append(' ')
            for (ch in lower) append(if (ch.isLetterOrDigit()) ch else ' ')
            append(' ')
        }
        for ((cat, m) in categoryStems) {
            if (m.arabic.any { it in title } ||
                m.wordStarts.any { containsWordStart(title, it) } ||
                m.boundaryPhrases.any { it in boundary }) out.add(cat)
        }
        synchronized(classifyCache) { classifyCache[key] = out }
        return out
    }

    fun inCategory(clip: Clip, prefs: UserPrefs, category: String): Boolean =
        category == "all" || category in classify(clip, prefs)

    /** Counts per category over a clip pool (for the category row). */
    fun categoryCounts(pool: List<Clip>, prefs: UserPrefs):
        Map<String, Int> {
        val counts = categories.associate { it.first to 0 }.toMutableMap()
        for (clip in pool.distinctBy { it.videoId }) {
            if (clip.videoId in prefs.watched) continue
            if (!isEligibleSource(clip.sourceId, prefs)) continue
            for (cat in classify(clip, prefs))
                counts[cat] = (counts[cat] ?: 0) + 1
        }
        counts["recent"] = counts["all"] ?: 0
        // v1.27: watched history persists clip metadata, so count it
        // from prefs — the pool no longer contains watched clips.
        counts["watched"] = prefs.watched.size
        return counts
    }

    /** Continuous queue for a category from the full clip pool:
     *  same local-first scoring/interleave as buildQueue. Watched
     *  clips are excluded entirely (only Watched History replays). */
    fun categoryQueue(
        pool: List<Clip>, prefs: UserPrefs, category: String,
        nowMs: Long, limit: Int = Int.MAX_VALUE,
        excludeIds: Set<String> = emptySet(),
    ): List<Clip> {
        if (category == "recent") {
            return newsWindow(pool.distinctBy { it.videoId }
                .filter { it.videoId !in prefs.watched && isEligibleSource(it.sourceId, prefs) }, nowMs)
                .filterNot { it.videoId in excludeIds }
                .take(limit)
        }
        if (category == "watched") {
            val recentOrder = prefs.watchedOrder.asReversed().withIndex()
                .associate { it.value to it.index }
            val known = pool.associateBy { it.videoId } + prefs.watchedClips
            return prefs.watched.filterNot { it in excludeIds }.map { id ->
                known[id] ?: Clip(id, "YouTube video · $id", "", "YouTube", 0L, "")
            }
                .sortedWith(
                    compareBy<Clip> { recentOrder[it.videoId] ?: Int.MAX_VALUE }
                        .thenByDescending { it.publishedMs }
                )
                .take(limit)
        }
        val eligible = pool.distinctBy { it.videoId }.filter { clip ->
            isEligibleSource(clip.sourceId, prefs) &&
                inCategory(clip, prefs, category)
        }
        // v1.23: watched videos never load again outside Watched
        // History. No recycle: an exhausted category queue stays
        // empty until fresh clips arrive (stage says all caught up).
        val unwatched = eligible.filter { it.videoId !in prefs.watched }
        return buildQueue(newsWindow(unwatched, nowMs).filterNot { it.videoId in excludeIds }.groupBy { it.sourceId }, prefs, nowMs, limit)
    }

    // ---------- v1.6: Fanous highlight hero turn ----------
    // Mirrors fanous .141 Spotlight.shouldTurn: the hero turns on its
    // interval wherever focus sits (including the hero row), pauses
    // for a remote press inside the resume window, and never turns
    // while an overlay/full-screen player is up or the hero action
    // buttons are focused. Sreeb's hero is a playing clip preview,
    // so its interval is longer than Fanous's 8s poster turn.
    const val HERO_TURN_MS = 25_000L
    const val HERO_RESUME_AFTER_MS = 15_000L

    fun heroShouldTurn(live: Boolean, onActions: Boolean,
                       sinceInputMs: Long, sinceTurnMs: Long): Boolean {
        if (!live || onActions) return false
        if (sinceInputMs < HERO_RESUME_AFTER_MS) return false
        return sinceTurnMs >= HERO_TURN_MS
    }

    /** Next hero index, wrapping; -1 when the queue is empty. */
    fun heroNextIndex(current: Int, queueSize: Int): Int =
        zapStep(queueSize, current, 1)

    /** Fanous ChannelZap.step mirror (.141): one step in a list,
     *  wrapping at both ends; a position outside the list steps in
     *  from the nearest end; -1 when empty. Used for continuous
     *  newscast next/previous exactly as Fanous zaps channels. */
    fun zapStep(size: Int, current: Int, direction: Int): Int {
        if (size <= 0) return -1
        if (current < 0 || current >= size)
            return if (direction < 0) size - 1 else 0
        val next = (current + direction) % size
        return if (next < 0) next + size else next
    }

    // ---------- v1.8: Home / Live / Settings navigation ----------
    /** Back ladder: full-screen excursions and tab screens land on
     *  Home; Home itself exits (null). Live full-screen is handled
     *  inside the Live screen (un-maximize) before this applies. */
    fun backDestination(current: Screen): Screen? = when (current) {
        Screen.HOME -> null
        Screen.LIVE, Screen.SETTINGS, Screen.NEWSCAST,
        Screen.HEADLINE, Screen.SETUP -> Screen.HOME
    }

    /** Top-tab index for a screen, -1 when no tab is current. */
    // ---------- v1.12 deterministic focus graph ----------
    /** Clamped neighbor in a focus row/column: ends stay put
     *  (Fanous), never wrap or fall off into another row. */
    fun focusNeighbor(current: Int, size: Int, delta: Int): Int {
        if (size <= 0) return -1
        return (current + delta).coerceIn(0, size - 1)
    }

    /** Home hero button order. v1.11 inserted Mini in the row but
     *  left Next.right=Refresh / Refresh.left=Next, so D-pad
     *  skipped Mini entirely. This is the single source of truth. */
    val homeButtons = listOf("home-play", "home-next", "home-cc",
        "home-speed", "home-refresh", "home-extra")

    fun homeButtonNeighbor(id: String, delta: Int, hasExtra: Boolean,
                           liveMode: Boolean = false): String {
        val row = buildList {
            add("home-play"); add("home-next")
            if (!liveMode) { add("home-cc"); add("home-speed") }
            add("home-refresh")
            if (hasExtra) add("home-extra")
        }
        val i = row.indexOf(id)
        if (i < 0) return row.first()
        return row[focusNeighbor(i, row.size, delta)]
    }

    /** Live transport pill order (Fanous LiveControls). */
    val liveTransport = listOf("live-prev", "live-pause", "live-next",
        "live-last", "live-favorite", "live-channels", "live-mute")

    fun transportNeighbor(id: String, delta: Int): String {
        val i = liveTransport.indexOf(id)
        if (i < 0) return "live-pause"
        return liveTransport[focusNeighbor(i, liveTransport.size, delta)]
    }

    /** Back ladder: true = consume Back (never exit), false = exit.
     *  Home exits only from its root focus (Play, no mini controls). */
    fun backConsumed(screen: Screen, focusId: String,
                     miniControls: Boolean): Boolean = when (screen) {
        Screen.HOME -> miniControls || focusId != "home-play"
        else -> true
    }

    fun tabIndex(current: Screen): Int = when (current) {
        Screen.HOME -> 0
        Screen.LIVE -> 1
        Screen.SETTINGS -> 2
        else -> -1
    }

    // ---------- Fanous TV parity helpers ----------

    /** Mirrors Fanous NoirKit.joinsScript: Arabic-script glyphs break when letterSpacing > 0. */
    fun joinsScript(text: String?): Boolean {
        if (text == null) return false
        for (i in text.indices) {
            val c = text[i]
            if (c in '\u0600'..'\u06FF' || c in '\u0700'..'\u074F' ||
                c in '\u0750'..'\u077F' || c in '\u07C0'..'\u07FF' ||
                c in '\u08A0'..'\u08FF' || c in '\uFB50'..'\uFDFF' ||
                c in '\uFE70'..'\uFEFF') return true
        }
        return false
    }

    /** Letter spacing to apply: [spacing] for Latin, 0f when the text contains joining script. */
    fun spacedFor(text: String?, spacing: Float): Float =
        if (joinsScript(text)) 0f else spacing

    /** Mirrors Fanous Failover.order: remembered working URL first (if still in list), then others. */
    enum class LiveEngine { VLC, EXO }
    data class LiveAttempt(val engine: LiveEngine, val urlIndex: Int)

    /** VLC exhausts its URLs, then Exo exhausts its own; never bounce between engines. */
    fun nextLiveAttempt(current: LiveAttempt, urlCount: Int): LiveAttempt? = when {
        current.urlIndex + 1 in 0 until urlCount -> current.copy(urlIndex = current.urlIndex + 1)
        urlCount > 0 && current.engine == LiveEngine.VLC -> LiveAttempt(LiveEngine.EXO, 0)
        else -> null
    }

    fun orderedLiveUrls(urls: List<String>, rememberedUrl: String?): List<String> {
        if (urls.isEmpty()) return emptyList()
        if (rememberedUrl.isNullOrBlank() || rememberedUrl !in urls) return urls.distinct()
        val out = ArrayList<String>(urls.size)
        out.add(rememberedUrl)
        for (u in urls) if (u != rememberedUrl && u !in out) out.add(u)
        return out
    }

    /** Mirrors Fanous LiveTvActivity PreviewRule hint for the preview pane footer. */
    fun livePreviewHint(
        previewName: String?,
        focusedName: String?,
        isPlaying: Boolean,
    ): String {
        if (previewName.isNullOrBlank()) return "OK on a channel to preview · MENU ★"
        val same = !focusedName.isNullOrBlank() &&
            normalizeLiveName(previewName) == normalizeLiveName(focusedName)
        return when {
            same && isPlaying -> "● LIVE · OK again for full screen · MENU ★"
            same -> "OK to resume preview · MENU ★"
            else -> "OK to preview · Playing: $previewName · MENU ★"
        }
    }

    /** Honest relative age for hero metadata ("2h ago", "3d ago", or "" when unknown). */
    fun relativeAge(publishedMs: Long, nowMs: Long): String {
        if (publishedMs <= 0L || nowMs < publishedMs) return ""
        val min = (nowMs - publishedMs) / 60_000L
        return when {
            min < 2 -> "just now"
            min < 60 -> "${min}m ago"
            min < 48 * 60 -> "${min / 60}h ago"
            else -> "${min / (24 * 60)}d ago"
        }
    }

    // ---------- v1.11: seek / fail-next / headlines / mini ----------
    /** Seek target clamped to [0, duration-1]; unknown duration only floors at 0. */
    fun seekTarget(positionSec: Double, durationSec: Double, deltaSec: Double): Double {
        val t = positionSec + deltaSec
        if (t < 0) return 0.0
        if (durationSec > 1 && t > durationSec - 1) return durationSec - 1
        return t
    }

    fun formatClock(sec: Double): String {
        if (sec.isNaN() || sec < 0) return "0:00"
        val s = sec.toInt()
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }

    /**
     * v1.11 fail -> next, replacing stop-after-3: keep moving through
     * the queue, remembering failed ids so a full cycle of failures
     * terminates instead of looping forever. Bound = number of
     * distinct ids in the queue; once every id has failed since the
     * last successful play, [nextAfterFailure] returns -1 and the
     * player shows one honest message. A playing state resets.
     */
    class FailTracker {
        private val failed = mutableSetOf<String>()
        var lastErrorCode = 0; private set
        var stateChanges = 0; private set
        var lastState = -99; private set
        val failedCount: Int get() = failed.size
        fun onState(state: Int) {
            stateChanges++; lastState = state
            if (state == 1) failed.clear()
        }
        fun reset() { failed.clear() }
        /** Index to move to after [failedId] failed at [current], or -1 if all failed. */
        fun nextAfterFailure(ids: List<String>, current: Int, failedId: String, code: Int,
                             watched: Set<String> = emptySet()): Int {
            lastErrorCode = code
            if (ids.isEmpty()) return -1
            failed.add(failedId)
            if (ids.distinct().all { it in failed }) return -1
            for (step in 1..ids.size) {
                val idx = (current + step).mod(ids.size)
                if (ids[idx] !in failed && ids[idx] !in watched) return idx
            }
            return -1
        }
    }

    /** Stable headline identity for position memory/highlight. */
    fun headlineKey(h: Headline): String =
        (h.link.ifBlank { h.source + "|" + h.title }).trim()

    fun encodeHeadlinePos(key: String, index: Int): String = "$key\t$index"

    /** Restore index in [list] for a stored "key\tindex"; key wins, index clamps. */
    fun headlineRestoreIndex(list: List<Headline>, stored: String?): Int {
        if (list.isEmpty() || stored.isNullOrBlank()) return 0
        val parts = stored.split("\t")
        val byKey = list.indexOfFirst { headlineKey(it) == parts[0] }
        if (byKey >= 0) return byKey
        val idx = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return idx.coerceIn(0, list.size - 1)
    }

    /** Categories a headline belongs to: source level/country via its
     *  mapped catalog source (when known) + title keywords, same
     *  classifier as clips. */
    fun classifyHeadline(h: Headline, prefs: UserPrefs): Set<String> {
        val srcId = headlineSourceIds(h.source).firstOrNull() ?: ""
        return classify(Clip("h-" + headlineKey(h).hashCode(), h.title,
            srcId, h.source, h.publishedMs, h.thumb), prefs)
    }

    fun filterHeadlines(headlines: List<Headline>, prefs: UserPrefs,
                        category: String): List<Headline> =
        if (category == "all") headlines
        else headlines.filter { category in classifyHeadline(it, prefs) }

    /** v1.24: rail ONLY headlines with an exact matching playable
     *  video. Article/related entries are removed entirely.
     *  Watched clips never match outside Watched History. */
    data class HeadlineRailEntry(val headline: Headline,
                                 val match: HeadlineMatch)

    fun matchHeadlineForRail(h: Headline, clips: List<Clip>,
                             prefs: UserPrefs, category: String): HeadlineMatch? {
        val pool = if (category == "watched") clips
            else clips.filter { it.videoId !in prefs.watched }
        if (pool.isEmpty()) return null
        val m = matchHeadlineClip(h, pool)
        return if (m != null && m.exact) m else null
    }

    fun headlineRailEntries(headlines: List<Headline>, clips: List<Clip>,
                            prefs: UserPrefs, category: String) =
        VideoHeadlines(headlines, clips, prefs, category == "watched").rail(category)

    /** Next unwatched index stepping [direction] from [current]
     *  (wrap); -1 when every queued clip is watched. */
    fun nextUnwatchedIndex(queue: List<Clip>, watched: Set<String>,
                           current: Int, direction: Int): Int {
        if (queue.isEmpty()) return -1
        for (step in 1..queue.size) {
            val idx = (current + direction * step).mod(queue.size)
            if (queue[idx].videoId !in watched) return idx
        }
        return -1
    }

    /** v1.20: right rail must never be blank. When a category matches
     *  no headlines in the current pool, fall back to All headlines
     *  and label it, instead of showing an empty rail. */
    data class HeadlineRail(val items: List<Headline>, val matched: Int,
                            val fallback: Boolean, val notice: String)

    fun headlineRail(headlines: List<Headline>, prefs: UserPrefs,
                     category: String): HeadlineRail {
        if (headlines.isEmpty()) return HeadlineRail(
            emptyList(), 0, false, "No headlines yet — Refresh to load.")
        val matched = filterHeadlines(headlines, prefs, category)
        if (matched.isNotEmpty() || category == "all")
            return HeadlineRail(matched, matched.size, false, "")
        return HeadlineRail(headlines, 0, true,
            "No ${categoryLabel(category)} headlines — showing All")
    }

    /** Per-category headline counts over the current pool (audit/log). */
    fun headlineCategoryCounts(headlines: List<Headline>,
                               prefs: UserPrefs): Map<String, Int> =
        categories.associate { (id, _) ->
            id to filterHeadlines(headlines, prefs, id).size }

    enum class AudioOwner { NONE, CLIP, LIVE }

    /** v1.13 single-player rule: exactly one active embed/engine.
     *  Priority full-screen > live > mini > hero preview. Hero is
     *  art-only whenever any other owner is active; mini never
     *  overlays the Live screen. */
    enum class PlayerOwner { NONE, HERO, MINI, FULL, LIVE }
    fun playerOwner(screen: Screen, miniActive: Boolean): PlayerOwner = when {
        screen == Screen.NEWSCAST -> PlayerOwner.FULL
        screen == Screen.LIVE -> PlayerOwner.LIVE
        miniActive && screen != Screen.SETUP -> PlayerOwner.MINI
        screen == Screen.HOME -> PlayerOwner.HERO
        else -> PlayerOwner.NONE
    }
    /** One-audio rule: audible clip (mini/full) XOR live; hero is muted. */
    fun audioOwner(clipAudible: Boolean, liveAudible: Boolean): AudioOwner =
        when {
            clipAudible -> AudioOwner.CLIP
            liveAudible -> AudioOwner.LIVE
            else -> AudioOwner.NONE
        }
}
