package com.mizan.sreebnews

import org.junit.Assert.*
import org.junit.Test

class LogicTest {

    private val src = Source("wthr", "WTHR", "UCSFLs1nwzqSC3Tq6cXhJkLg", "en", "US", Level.LOCAL, "Indiana", listOf("local"))

    private val ytFeed = """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns:yt="http://www.youtube.com/xml/schemas/2015"
              xmlns:media="http://search.yahoo.com/mrss/"
              xmlns="http://www.w3.org/2005/Atom">
          <entry>
            <yt:videoId>abc123XYZ_-</yt:videoId>
            <title>Storm hits &amp; Bloomington</title>
            <published>2026-12-17T10:00:00+00:00</published>
            <media:group><media:thumbnail url="https://i.ytimg.com/vi/abc123XYZ_-/hqdefault.jpg"/></media:group>
          </entry>
          <entry>
            <yt:videoId>live0000001</yt:videoId>
            <title>LIVE: Press conference</title>
            <published>2026-12-17T11:00:00+00:00</published>
          </entry>
          <entry>
            <yt:videoId>def456XYZ_-</yt:videoId>
            <title>Second story</title>
            <published>2026-12-17T09:00:00+00:00</published>
          </entry>
        </feed>
    """.trimIndent()

    @Test fun youtubeFeedParsesAndDropsLive() {
        val clips = Logic.parseYouTubeFeed(ytFeed, src)
        assertEquals(2, clips.size)
        assertEquals("abc123XYZ_-", clips[0].videoId)
        assertEquals("Storm hits & Bloomington", clips[0].title)
        assertTrue(clips[0].publishedMs > 0)
        assertEquals("WTHR", clips[0].sourceName)
    }

    @Test fun feedUrlsUulfFirst() {
        val urls = Logic.feedUrls("UCSFLs1nwzqSC3Tq6cXhJkLg")
        assertTrue(urls[0].contains("playlist_id=UULFSFLs1nwzqSC3Tq6cXhJkLg"))
        assertTrue(urls[1].contains("channel_id=UCSFLs1nwzqSC3Tq6cXhJkLg"))
    }

    @Test fun liveTitleDetection() {
        assertTrue(Logic.isLiveTitle("LIVE: hearing"))
        assertTrue(Logic.isLiveTitle("Watch Live: storm"))
        assertTrue(Logic.isLiveTitle("218TV Live Stream"))
        assertFalse(Logic.isLiveTitle("Live music returns to town"))
    }

    private val rss = """
        <rss><channel>
          <item><title>Big story - BBC News</title><link>https://example.com/1</link>
            <description>&lt;p&gt;Summary &amp;amp; more&lt;/p&gt;</description>
            <pubDate>Thu, 17 Dec 2026 10:00:00 GMT</pubDate></item>
          <item><title>Plain headline</title><link>https://example.com/2</link>
            <description>Text</description>
            <pubDate>Thu, 17 Dec 2026 09:00:00 GMT</pubDate></item>
        </channel></rss>
    """.trimIndent()

    @Test fun rssParses() {
        val h = Logic.parseRss(rss, "BBC")
        assertEquals(2, h.size)
        assertEquals("Big story - BBC News", h[0].title)
        assertEquals("Summary & more", h[0].summary)
        assertTrue(h[0].publishedMs > h[1].publishedMs)
    }

    @Test fun googleNewsPublisherExtracted() {
        val h = Logic.parseRss(rss, "Google News")
        assertEquals("Big story", h[0].title)
        assertEquals("BBC News", h[0].source)
    }

    @Test fun googleUrlsBuilt() {
        assertTrue(Logic.googleGeoUrl("Bloomington", "Indiana").contains("Bloomington"))
        assertTrue(Logic.googleTopicUrl("tech")!!.contains("TECHNOLOGY"))
        assertNull(Logic.googleTopicUrl("local"))
        assertTrue(Logic.googleSearchUrl("ليبيا", "ar").contains("hl=ar"))
    }

    @Test fun googleUrlsPerCountry() {
        val eg = Logic.googleNationalUrl("EG")
        assertTrue(eg.contains("gl=EG")); assertTrue(eg.contains("ceid=EG:ar"))
        val de = Logic.googleTopicUrl("world", "DE")!!
        assertTrue(de.contains("gl=DE")); assertTrue(de.contains("hl=de"))
        val geo = Logic.googleGeoUrl("Cairo", "Cairo", "EG")
        assertTrue(geo.contains("gl=EG"))
        val ly = Logic.googleSearchUrl("ليبيا", "ar", "LY")
        assertTrue(ly.contains("gl=LY")); assertTrue(ly.contains("ceid=LY:ar"))
        // unknown country falls back to US edition, never crashes
        assertTrue(Logic.googleNationalUrl("XX").contains("gl=US"))
    }

    @Test fun jsonParserHandlesNestingAndEscapes() {
        val v = Logic.parseJson("""{"a":[1,2.5,"x\"y",true,null],"b":{"c":"ليبيا"}}""")
        val m = v as Map<*, *>
        val a = m["a"] as List<*>
        assertEquals(5, a.size)
        assertEquals("x\"y", a[2])
        assertEquals(true, a[3])
        assertEquals("ليبيا", (m["b"] as Map<*, *>)["c"])
        assertNull(Logic.parseJson("not json"))
    }

    private val channelsJson = """
        [
         {"id":"ABCNewsLive.us","name":"ABC News Live","country":"US","languages":["eng"],
          "categories":["news"],"logo":"https://x/logo.png","is_nsfw":false},
         {"id":"Music.us","name":"Music TV","country":"US","languages":["eng"],
          "categories":["music"],"logo":"","is_nsfw":false},
         {"id":"AJ.qa","name":"Al Jazeera","country":"QA","languages":["ara"],
          "categories":["news"],"logo":"","is_nsfw":false},
         {"id":"NoStream.us","name":"Ghost News","country":"US","languages":["eng"],
          "categories":["news"],"logo":"","is_nsfw":false},
         {"id":"Dup.us","name":"ABC News Live","country":"US","languages":["eng"],
          "categories":["news"],"logo":"","is_nsfw":false}
        ]
    """.trimIndent()

    private val streamsJson = """
        [
         {"channel":"ABCNewsLive.us","url":"http://insecure.example/abc.m3u8"},
         {"channel":"ABCNewsLive.us","url":"https://secure.example/abc.m3u8"},
         {"channel":"Music.us","url":"https://x/music.m3u8"},
         {"channel":"AJ.qa","url":"https://x/aj.m3u8"},
         {"channel":"Dup.us","url":"https://x/dup.m3u8"}
        ]
    """.trimIndent()

    @Test fun iptvJoinFiltersAndRanks() {
        val out = Logic.joinIptv(channelsJson, streamsJson, "US", setOf("en", "ar"))
        assertEquals(2, out.size) // music, no-stream, duplicate dropped
        assertEquals("ABC News Live", out[0].name) // known + country first
        assertEquals("https://secure.example/abc.m3u8", out[0].urls.first()) // HTTPS preferred
        assertEquals(3, out[0].urls.size) // duplicate entry merged as failover (v1.3)
        assertEquals("Al Jazeera", out[1].name)
    }

    @Test fun iptvJoinLanguageGate() {
        val out = Logic.joinIptv(channelsJson, streamsJson, "US", setOf("en"))
        // Al Jazeera is a known network, kept even without Arabic selected.
        assertTrue(out.any { it.name == "Al Jazeera" })
        assertTrue(out.none { it.name == "Music TV" })
    }

    private fun clip(id: String, srcId: String, ageH: Long, now: Long) =
        Clip(id, "t$id", srcId, srcId, now - ageH * 3_600_000, "")

    @Test fun queueExcludesWatchedHiddenDisabledWrongLanguage() {
        val now = 1_800_000_000_000L
        val prefs = UserPrefs()
        prefs.watched = mutableSetOf("v1")
        prefs.hiddenSources = mutableSetOf("cbs")
        prefs.enabledSources.remove("nbc")
        prefs.languages = mutableSetOf("en")
        val map = mapOf(
            "wthr" to listOf(clip("v1", "wthr", 1, now), clip("v2", "wthr", 1, now)),
            "cbs" to listOf(clip("v3", "cbs", 1, now)),
            "nbc" to listOf(clip("v4", "nbc", 1, now)),
            "aja" to listOf(clip("v5", "aja", 1, now)),
        )
        val q = Logic.buildQueue(map, prefs, now)
        assertEquals(listOf("v2"), q.map { it.videoId })
    }

    @Test fun queueBalanceShiftsLocalVsWorld() {
        val now = 1_800_000_000_000L
        val map = mapOf(
            "wthr" to (1..6).map { clip("L$it", "wthr", 2, now) },
            "bbc" to (1..6).map { clip("W$it", "bbc", 2, now) },
        )
        val localPrefs = UserPrefs().apply { balance = 0; languages = mutableSetOf("en") }
        val worldPrefs = UserPrefs().apply { balance = 4; languages = mutableSetOf("en") }
        val localFirst = Logic.buildQueue(map, localPrefs, now).first().videoId
        val worldFirst = Logic.buildQueue(map, worldPrefs, now).first().videoId
        assertTrue(localFirst.startsWith("L"))
        assertTrue(worldFirst.startsWith("W"))
    }

    @Test fun queueInterleavesSourcesAndDedups() {
        val now = 1_800_000_000_000L
        val prefs = UserPrefs().apply { languages = mutableSetOf("en") }
        val map = mapOf(
            "wthr" to (1..5).map { clip("a$it", "wthr", 1, now) },
            "abc" to listOf(clip("b1", "abc", 1, now), clip("a1", "abc", 1, now)),
        )
        val q = Logic.buildQueue(map, prefs, now)
        assertEquals(q.size, q.map { it.videoId }.toSet().size)
        // second item comes from the other source (round-robin), not wthr flood
        assertEquals("abc", q[1].sourceId)
    }

    @Test fun starredWeighsMost() {
        val now = 1_800_000_000_000L
        val prefs = UserPrefs().apply {
            languages = mutableSetOf("en"); balance = 2
            starredSources = mutableSetOf("bbc")
        }
        val map = mapOf(
            "wthr" to listOf(clip("L1", "wthr", 2, now)),
            "bbc" to listOf(clip("W1", "bbc", 2, now)),
        )
        assertEquals("W1", Logic.buildQueue(map, prefs, now).first().videoId)
    }

    @Test fun scoreUpdates() {
        assertEquals(0.30, Logic.updateScore(0.0, 120, true), 0.001)
        assertEquals(-0.20, Logic.updateScore(0.0, 3, false), 0.001)
        assertEquals(0.15, Logic.updateScore(0.0, 90, false), 0.001)
        assertEquals(3.0, Logic.updateScore(2.9, 120, true), 0.001) // clamped
        assertEquals(-1.0, Logic.updateScore(-0.95, 2, false), 0.001)
    }

    @Test fun weatherLabels() {
        assertEquals("Clear", Logic.weatherLabel(0))
        assertEquals("Rain", Logic.weatherLabel(63))
        assertEquals("Snow", Logic.weatherLabel(73))
        assertEquals("Thunderstorm", Logic.weatherLabel(95))
    }

    @Test fun catalogIntegrity() {
        assertTrue(Catalog.sources.size >= 80)
        assertEquals(Catalog.sources.size, Catalog.sources.map { it.id }.toSet().size)
        assertEquals(Catalog.sources.size, Catalog.sources.map { it.channelId }.toSet().size)
        for (s in Catalog.sources) {
            assertTrue(s.channelId.startsWith("UC"))
            assertTrue(s.language in LanguageNames.keys)
            assertTrue(s.country.length == 2)
            if (s.level == Level.LOCAL) assertTrue(s.region.isNotBlank())
        }
        // every preset country has national sources; US + CA have local
        for (c in Countries.all) {
            assertTrue("no national for ${c.code}",
                Catalog.sources.any { it.country == c.code && it.level == Level.NATIONAL })
        }
        assertTrue(Catalog.sources.count { it.country == "US" && it.level == Level.LOCAL } >= 15)
        assertTrue(Catalog.sources.any { it.country == "LY" && it.level == Level.NATIONAL })
        assertTrue(Catalog.sources.any { it.level == Level.WORLD && it.language == "ar" })
    }

    @Test fun groupingByCountryAndLevel() {
        val prefs = UserPrefs() // US, Indiana, follows LY, en+ar
        val groups = Logic.groupedSources(prefs)
        val headers = groups.map { it.first }
        assertTrue(headers.any { it == "Local — Indiana" })
        assertTrue(headers.any { it.startsWith("Local — other") })
        assertTrue(headers.any { it == "National — United States" })
        assertTrue(headers.any { it == "Places you follow — Libya" })
        assertEquals("World", headers.last())
        val national = groups.first { it.first.startsWith("National") }.second
        assertTrue(national.any { it.id == "cnn" })
        assertTrue(national.all { it.level == Level.NATIONAL && it.country == "US" })
        val localHere = groups.first { it.first == "Local — Indiana" }.second
        assertTrue(localHere.all { it.region == "Indiana" })
        // Egypt sources are not relevant for a US user not following Egypt
        assertTrue(groups.flatMap { it.second }.none { it.country == "EG" })
    }

    @Test fun groupingForEgyptUser() {
        val prefs = UserPrefs().apply {
            country = "EG"; region = "Cairo"; city = "Cairo"
            followCountries = mutableSetOf("LY"); languages = mutableSetOf("ar")
        }
        val groups = Logic.groupedSources(prefs)
        assertTrue(groups.any { it.first == "National — Egypt" })
        val eg = groups.first { it.first == "National — Egypt" }.second
        assertTrue(eg.size >= 3 && eg.all { it.language == "ar" })
        assertTrue(groups.flatMap { it.second }.none { it.country == "US" })
    }

    @Test fun queueNationalCountsAsLocalSide() {
        val now = 1_800_000_000_000L
        val map = mapOf(
            "cnn" to (1..6).map { clip("N$it", "cnn", 2, now) },
            "bbc" to (1..6).map { clip("W$it", "bbc", 2, now) },
        )
        val localPrefs = UserPrefs().apply { balance = 0; languages = mutableSetOf("en") }
        val worldPrefs = UserPrefs().apply { balance = 4; languages = mutableSetOf("en") }
        assertTrue(Logic.buildQueue(map, localPrefs, now).first().videoId.startsWith("N"))
        assertTrue(Logic.buildQueue(map, worldPrefs, now).first().videoId.startsWith("W"))
        // irrelevant-country clips never enter the queue
        val egMap = mapOf("extraeg" to listOf(clip("E1", "extraeg", 1, now)))
        assertTrue(Logic.buildQueue(egMap, localPrefs, now).isEmpty())
    }

    @Test fun countryChangePreservesStarsAndHidden() {
        val prefs = UserPrefs().apply {
            starredSources = mutableSetOf("wthr", "ahrar")
            hiddenSources = mutableSetOf("foxnews")
            enabledSources.remove("cnn")
            languages = mutableSetOf("en")
        }
        Logic.applyCountry(prefs, "EG")
        assertEquals("EG", prefs.country)
        assertTrue("wthr" in prefs.starredSources && "ahrar" in prefs.starredSources)
        assertTrue("foxnews" in prefs.hiddenSources)
        assertTrue("ar" in prefs.languages) // primary language added
        // Egypt national auto-enabled, hidden stays out
        assertTrue("extraeg" in prefs.enabledSources)
        assertTrue("foxnews" !in prefs.enabledSources || "foxnews" in prefs.hiddenSources)
        // switching back re-enables US national incl. previously-off CNN
        Logic.applyCountry(prefs, "US")
        assertTrue("cnn" in prefs.enabledSources)
        assertTrue("wthr" in prefs.starredSources)
    }

    @Test fun migrationEnablesNewRelevantOnly() {
        // Simulate v1.0 prefs: only v1.0 ids enabled, CNN-era sources absent,
        // one v1.0 source deliberately turned off.
        val prefs = UserPrefs().apply {
            enabledSources = Catalog.v10Ids.toMutableSet()
            enabledSources.remove("cbs")
            hiddenSources = mutableSetOf("nbc")
        }
        Logic.migrateEnabled(prefs)
        assertTrue("cnn" in prefs.enabledSources)       // new US national on
        assertTrue("wgn" in prefs.enabledSources)       // new US local on
        assertTrue("libya24" in prefs.enabledSources)   // followed Libya on
        assertTrue("extraeg" !in prefs.enabledSources)  // irrelevant stays off
        assertTrue("cbs" !in prefs.enabledSources)      // user-off preserved
    }

    @Test fun iptvCountryFirst() {
        val channels = """
        [
         {"id":"AJ.qa","name":"Al Jazeera","country":"QA","languages":["ara"],
          "categories":["news"],"logo":"","is_nsfw":false},
         {"id":"Local.ly","name":"Libya Local TV","country":"LY","languages":["ara"],
          "categories":["news"],"logo":"","is_nsfw":false,"subdivision":"Tripoli"}
        ]""".trimIndent()
        val streams = """
        [
         {"channel":"AJ.qa","url":"https://x/aj.m3u8"},
         {"channel":"Local.ly","url":"https://x/ly.m3u8"}
        ]""".trimIndent()
        val out = Logic.joinIptv(channels, streams, "LY", setOf("ar"), region = "Tripoli")
        assertEquals("Libya Local TV", out[0].name) // country beats known world
        assertEquals("Al Jazeera", out[1].name)
    }

    @Test fun setupNavNextBackFinish() {
        var nav = Logic.SetupNav(0)
        assertEquals(null, nav.back()) // step 1 Back exits, selections kept
        repeat(6) { nav = nav.next()!! }
        assertEquals(6, nav.step)
        assertTrue(nav.isLast)
        assertEquals(null, nav.next()) // last Next finishes
        assertEquals(5, nav.back()!!.step)
        assertEquals(0, Logic.SetupNav(1).back()!!.step)
    }

    @Test fun setupNavSingleStepAndJump() {
        val single = Logic.SetupNav(5, singleStep = true)
        assertTrue(single.isLast)
        assertEquals(null, single.next()) // Done returns to Settings
        assertEquals(null, single.back()) // Back returns to Settings
        assertEquals(3, Logic.SetupNav(0).jumpTo(3).step)
        assertEquals(6, Logic.SetupNav(0).jumpTo(99).step)
        assertEquals(0, Logic.SetupNav(0).jumpTo(-2).step)
    }

    @Test fun diagnosticsReflectRealCounts() {
        val line = Logic.diagnosticsLine(12, 60, 30, 40, 0L, false, true)
        assertTrue(line.contains("12 clip sources"))
        assertTrue(line.contains("60 clips"))
        assertTrue(line.contains("30 headlines"))
        assertTrue(line.contains("40 live"))
        assertTrue(line.contains("last fetch not yet"))
        assertTrue(line.contains("fetching"))
        val done = Logic.diagnosticsLine(1, 2, 3, 4, 1700000000000L, true, false)
        assertTrue(done.contains("cache used"))
        assertFalse(done.contains("never"))
    }

    @Test fun summaryCleaningDropsUrlsAndDuplicates() {
        // The exact v1.0 photo case: Google News URL as body text.
        assertEquals("", Logic.cleanSummary(
            "https://news.google.com/rss/articles/CBMiXYZ?oc=5",
            "WFP Libya Country Brief, November 2026"))
        assertEquals("", Logic.cleanSummary(
            "WFP Libya Country Brief, November 2026 ReliefWeb",
            "WFP Libya Country Brief, November 2026"))
        assertEquals("Aid reaches the city &amp; towns".replace("&amp;", "&"),
            Logic.cleanSummary("<p>Aid reaches the <b>city</b> &amp; towns</p> " +
                "https://example.com/story", "Other title"))
        assertEquals("", Logic.cleanSummary("", "T"))
        assertEquals("", Logic.cleanSummary("   ", "T"))
    }

    @Test fun rssThumbAndCleanSummaryParsed() {
        val xml = "<rss><channel><item><title>Story one</title>" +
            "<link>https://example.com/1</link>" +
            "<description>Real summary here https://example.com/1</description>" +
            "<media:thumbnail url=\"https://img.example.com/a.jpg\"/>" +
            "<pubDate>Thu, 17 Dec 2026 10:00:00 GMT</pubDate>" +
            "</item></channel></rss>"
        val out = Logic.parseRss(xml, "BBC")
        assertEquals(1, out.size)
        assertEquals("https://img.example.com/a.jpg", out[0].thumb)
        assertEquals("Real summary here", out[0].summary)
    }

    // ---------- v1.3 on-TV fixes ----------

    @Test fun liveNameNormalizationDedupesVariants() {
        val a = Logic.normalizeLiveName("ABC News Live")
        assertEquals(a, Logic.normalizeLiveName("ABC News Live 1"))
        assertEquals(a, Logic.normalizeLiveName("ABC News Live 10"))
        assertEquals(a, Logic.normalizeLiveName("ABC News Live HD"))
        assertEquals(a, Logic.normalizeLiveName("US: ABC News Live (720p)"))
        // real numbers in names survive
        assertEquals("france 24", Logic.normalizeLiveName("France 24"))
        assertEquals("channel 4 news", Logic.normalizeLiveName("Channel 4 News"))
        assertNotEquals(Logic.normalizeLiveName("France 24"),
            Logic.normalizeLiveName("France 24 Arabic"))
    }

    @Test fun iptvDedupeMergesVariantStreams() {
        val channels = """
        [
         {"id":"A1.us","name":"ABC News Live 1","country":"US","languages":["eng"],
          "categories":["news"],"logo":"","is_nsfw":false},
         {"id":"A10.us","name":"ABC News Live 10","country":"US","languages":["eng"],
          "categories":["news"],"logo":"https://x/abc.png","is_nsfw":false},
         {"id":"A2.us","name":"ABC News Live 2","country":"US","languages":["eng"],
          "categories":["news"],"logo":"","is_nsfw":false}
        ]""".trimIndent()
        val streams = """
        [
         {"channel":"A1.us","url":"https://x/1.m3u8"},
         {"channel":"A10.us","url":"https://x/10.m3u8"},
         {"channel":"A2.us","url":"http://x/2.m3u8"}
        ]""".trimIndent()
        val out = Logic.joinIptv(channels, streams, "US", setOf("en"))
        assertEquals(1, out.size) // one channel, not four
        assertEquals(3, out[0].urls.size) // variants become failover
        assertEquals("https://x/abc.png", out[0].logo) // real logo kept
        assertTrue(out[0].urls.first().startsWith("https://"))
    }

    @Test fun heroStartsLocalAtBalanced() {
        val now = 1_800_000_000_000L
        // Fresh France 24 Arabic vs 10-hour-old WTHR: local still leads.
        val map = mapOf(
            "wthr" to listOf(clip("L1", "wthr", 10, now)),
            "f24ar" to listOf(clip("W1", "f24ar", 0, now)),
            "cnn" to listOf(clip("N1", "cnn", 5, now)),
            "ahrar" to listOf(clip("F1", "ahrar", 1, now)),
        )
        val prefs = UserPrefs().apply { balance = 2 } // en+ar, follows LY
        val q = Logic.buildQueue(map, prefs, now)
        assertEquals("L1", q.first().videoId)
        // tier order local > national > followed > world in weights
        val w = { id: String -> Logic.sourceWeight(Catalog.byId(id)!!, prefs) }
        assertTrue(w("wthr") > w("cnn"))
        assertTrue(w("cnn") > w("ahrar"))
        assertTrue(w("ahrar") > w("f24ar"))
    }

    @Test fun headlineMatchesClipFromSameSource() {
        val now = 1_800_000_000_000L
        val clips = listOf(
            Clip("u1", "Uganda arrests former army chief Muntu",
                "f24en", "FRANCE 24 English", now, ""),
            Clip("u2", "Weather forecast for Paris this weekend",
                "f24en", "FRANCE 24 English", now, ""),
            Clip("u3", "Uganda arrests opposition leader",
                "bbc", "BBC News", now, ""),
        )
        val h = Headline("Uganda arrests ex-army chief and opposition leader Muntu, army says",
            "", "France 24", "", now)
        val m = Logic.matchHeadlineClip(h, clips)!!
        assertEquals("u1", m.clip.videoId)
        assertTrue(m.exact)
        // no title match -> same source's latest, flagged not exact
        val h2 = Headline("Completely different story about markets",
            "", "France 24", "", now)
        val m2 = Logic.matchHeadlineClip(h2, clips)!!
        assertEquals("f24en", m2.clip.sourceId)
        assertFalse(m2.exact)
        // unknown publisher, no similar clip -> null (summary fallback)
        val h3 = Headline("Obscure local council meeting minutes",
            "", "ReliefWeb", "", now)
        assertNull(Logic.matchHeadlineClip(h3, clips))
        assertEquals(listOf("f24en", "f24ar"), Logic.headlineSourceIds("France 24"))
    }

    @Test fun confirmedPlaceNeverOverwrittenByDetect() {
        val prefs = UserPrefs()
        // unconfirmed: detect applies (Indianapolis)
        assertTrue(Logic.applyDetectedPlace(prefs, "Indianapolis", "Indiana",
            "US", 39.77, -86.16))
        assertEquals("Indianapolis", prefs.city)
        // user confirms Bloomington: detect can never move it again
        Logic.confirmPlace(prefs, "Bloomington", "Indiana", 39.1653, -86.5264)
        assertFalse(Logic.applyDetectedPlace(prefs, "Indianapolis", "Indiana",
            "US", 39.77, -86.16))
        assertEquals("Bloomington", prefs.city)
        assertTrue(prefs.placeConfirmed)
        // finished setup also locks the place
        val done = UserPrefs().apply { setupDone = true }
        assertFalse(Logic.applyDetectedPlace(done, "Chicago", "Illinois",
            "US", 41.87, -87.62))
        assertEquals("Bloomington", done.city)
    }

    @Test fun cacheFreshnessTtl() {
        assertTrue(Logic.cacheFresh(0, 1000))
        assertTrue(Logic.cacheFresh(999, 1000))
        assertFalse(Logic.cacheFresh(1001, 1000))
        assertFalse(Logic.cacheFresh(Long.MAX_VALUE, 1000))
    }

    @Test fun liveGroupsFanousCategories() {
        val prefs = UserPrefs() // US Indiana, follows LY
        prefs.favLive = mutableSetOf(Logic.normalizeLiveName("ABC News Live"))
        val channels = listOf(
            LiveChannel("ABC News Live", "logo", listOf("https://x/a"), "US",
                listOf("eng")),
            LiveChannel("WTHR Live", "", listOf("https://x/w"), "US",
                listOf("eng"), subdivision = "Indiana"),
            LiveChannel("Libya TV", "", listOf("https://x/l"), "LY", listOf("ara")),
            LiveChannel("Al Jazeera", "", listOf("https://x/j"), "QA", listOf("ara")),
        )
        val groups = Logic.liveGroups(channels, prefs)
        val names = groups.map { it.first }
        assertEquals("All channels", names[0])
        assertTrue("Favorites" in names)
        assertTrue(names.any { it.startsWith("Local") })
        assertTrue(names.any { it.startsWith("National") })
        assertTrue("Places you follow" in names)
        assertEquals("World", names.last())
        assertEquals(1, groups.first { it.first == "Favorites" }.second.size)
    }

    // ---------- v1.4 on-TV fixes ----------

    @Test fun errorGuardStopsAfterThreeConsecutive() {
        val g = Logic.ErrorGuard()
        assertFalse(g.onError(150)) // skip 1
        assertFalse(g.onError(150)) // skip 2
        assertTrue(g.onError(153))  // 3rd in a row: STOP, no race
        assertEquals(3, g.consecutiveErrors)
        assertEquals(153, g.lastErrorCode)
    }

    @Test fun errorGuardResetsWhenClipPlays() {
        val g = Logic.ErrorGuard()
        g.onError(150); g.onError(150)
        g.onState(1) // PLAYING resets the streak
        assertEquals(0, g.consecutiveErrors)
        assertFalse(g.onError(150))
        assertFalse(g.onError(150))
        g.onState(3) // BUFFERING does not reset
        assertTrue(g.onError(150))
        g.reset()
        assertEquals(0, g.consecutiveErrors)
        assertTrue(g.stateChanges >= 2)
    }

    @Test fun playerVariantDefaultsToWorkingB() {
        assertEquals(1, UserPrefs().playerVariant) // fresh install: B
        assertEquals(1, Logic.migratePlayerVariant(null, false))
        assertEquals(1, Logic.migratePlayerVariant(0, false)) // v1.3 default A -> B
        assertEquals(1, Logic.migratePlayerVariant(1, false)) // his TV stays B
        assertEquals(0, Logic.migratePlayerVariant(0, true))  // explicit choice kept
        assertEquals(1, Logic.migratePlayerVariant(1, true))
    }

    @Test fun snapshotCodecRoundTrips() {
        val clips = listOf(
            Clip("abc", "Title\twith\ttabs\nand newline \\ back",
                "wthr", "WTHR", 123456789L, "https://i.ytimg.com/x.jpg"),
            Clip("def", "ليبيا خبر", "ahrar", "ليبيا الأحرار", 987L, ""),
        )
        assertEquals(clips, Logic.decodeClips(Logic.encodeClips(clips)))
        val heads = listOf(Headline("H\tt", "S\nn", "BBC",
            "https://example.com/1", 42L, "https://img/x.jpg"))
        assertEquals(heads, Logic.decodeHeadlines(Logic.encodeHeadlines(heads)))
        val live = listOf(LiveChannel("ABC News Live",
            "https://upload.wikimedia.org/abc.png",
            listOf("https://x/a.m3u8", "http://x/b.m3u8"), "US",
            listOf("eng"), "Indiana"))
        assertEquals(live, Logic.decodeLive(Logic.encodeLive(live)))
        // corrupt/empty snapshot decodes to empty, never crashes
        assertTrue(Logic.decodeClips("").isEmpty())
        assertTrue(Logic.decodeClips("garbage line").isEmpty())
        assertTrue(Logic.decodeLive("").isEmpty())
    }

    @Test fun iptvLogosComeFromLogosJson() {
        // Real iptv-org shape: channels.json has NO logo field.
        val channels = """
        [
         {"id":"ABCNewsLive.us","name":"ABC News Live","country":"US",
          "categories":["news"],"is_nsfw":false},
         {"id":"NoLogo.us","name":"No Logo News","country":"US",
          "categories":["news"],"is_nsfw":false}
        ]""".trimIndent()
        val streams = """
        [
         {"channel":"ABCNewsLive.us","url":"https://x/abc.m3u8"},
         {"channel":"NoLogo.us","url":"https://x/nl.m3u8"}
        ]""".trimIndent()
        val logos = """
        [
         {"channel":"ABCNewsLive.us","in_use":true,"width":960,"height":144,
          "format":"PNG","url":"https://upload.wikimedia.org/abc.png"},
         {"channel":"ABCNewsLive.us","in_use":true,"width":576,"height":288,
          "format":"SVG","url":"https://x/abc.svg"},
         {"channel":"NoLogo.us","in_use":false,"width":100,"height":100,
          "format":"PNG","url":"https://x/unused.png"}
        ]""".trimIndent()
        val out = Logic.joinIptv(channels, streams, "US", setOf("en"),
            logosJson = logos)
        assertEquals("https://upload.wikimedia.org/abc.png",
            out.first { it.name == "ABC News Live" }.logo) // raster, not SVG
        assertEquals("", out.first { it.name == "No Logo News" }.logo)
        // without logos.json the old behaviour (initials) still works
        val bare = Logic.joinIptv(channels, streams, "US", setOf("en"))
        assertEquals("", bare.first { it.name == "ABC News Live" }.logo)
    }

    @Test fun trimmedLiveKeyAndValidity() {
        val key = Logic.trimmedLiveKey("us", setOf("en", "ar"), "Indiana")
        assertEquals("US|ar,en|indiana", key)
        // same key regardless of set order / case
        assertEquals(key, Logic.trimmedLiveKey("US", setOf("AR", "EN"), "INDIANA"))
        val ttl = 6 * 60 * 60 * 1000L
        assertTrue(Logic.trimmedLiveValid(key, key, 1000, ttl))
        assertTrue(Logic.trimmedLiveValid(" $key\n", key, ttl - 1, ttl))
        assertFalse(Logic.trimmedLiveValid(key, key, ttl, ttl)) // expired
        assertFalse(Logic.trimmedLiveValid(key, key, Long.MAX_VALUE, ttl))
        assertFalse(Logic.trimmedLiveValid(
            Logic.trimmedLiveKey("LY", setOf("ar"), ""), key, 1000, ttl))
        assertFalse(Logic.trimmedLiveValid("", key, 1000, ttl))
    }

    @Test fun trimmedLiveRoundTripsThroughLiveCodec() {
        val items = listOf(
            LiveChannel("ABC News Live", "https://x/abc.png",
                listOf("https://x/1.m3u8", "http://x/2.m3u8"),
                "US", listOf("eng"), "Indiana"),
            LiveChannel("France 24", "", listOf("https://x/f.m3u8"),
                "FR", listOf("fra", "eng"), ""),
        )
        assertEquals(items, Logic.decodeLive(Logic.encodeLive(items)))
        assertEquals(emptyList<LiveChannel>(), Logic.decodeLive(""))
    }

    @Test fun heroTurnMirrorsFanousSpotlight() {
        // Turns on interval when idle; pauses inside resume window,
        // on hero action buttons, and when not live (Fanous rules).
        assertTrue(Logic.heroShouldTurn(true, false,
            Logic.HERO_RESUME_AFTER_MS, Logic.HERO_TURN_MS))
        assertFalse(Logic.heroShouldTurn(true, false,
            Logic.HERO_RESUME_AFTER_MS - 1, Logic.HERO_TURN_MS * 2))
        assertFalse(Logic.heroShouldTurn(true, true,
            Logic.HERO_RESUME_AFTER_MS * 2, Logic.HERO_TURN_MS * 2))
        assertFalse(Logic.heroShouldTurn(false, false,
            Logic.HERO_RESUME_AFTER_MS * 2, Logic.HERO_TURN_MS * 2))
        assertFalse(Logic.heroShouldTurn(true, false,
            Logic.HERO_RESUME_AFTER_MS, Logic.HERO_TURN_MS - 1))
    }

    @Test fun heroNextIndexWraps() {
        assertEquals(1, Logic.heroNextIndex(0, 60))
        assertEquals(0, Logic.heroNextIndex(59, 60))
        assertEquals(-1, Logic.heroNextIndex(0, 0))
    }

    // ---------- v1.7 continuous categorized newscast ----------
    private fun catClip(id: String, srcId: String, title: String,
                        publishedMs: Long = 1_700_000_000_000L) =
        Clip(id, title, srcId, srcId, publishedMs, "")

    @Test fun classifierEnglishCategories() {
        val prefs = UserPrefs()
        assertTrue("weather" in Logic.classify(
            catClip("a", "wthr", "Winter storm brings snow to Indiana"), prefs))
        assertTrue("science" in Logic.classify(
            catClip("b", "abc", "NASA rocket launches astronauts to space"), prefs))
        assertTrue("tech" in Logic.classify(
            catClip("c", "abc", "New iPhone and artificial intelligence features"), prefs))
        assertTrue("politics" in Logic.classify(
            catClip("d", "abc", "President campaigns ahead of election vote"), prefs))
        assertTrue("business" in Logic.classify(
            catClip("e", "abc", "Stocks rally as market shrugs off inflation"), prefs))
        assertTrue("sports" in Logic.classify(
            catClip("f", "abc", "Team wins championship game in overtime"), prefs))
        assertTrue("health" in Logic.classify(
            catClip("g", "abc", "Hospital doctors report flu vaccine results"), prefs))
        assertTrue("culture" in Logic.classify(
            catClip("h", "abc", "Film festival celebrates music and art"), prefs))
    }

    @Test fun classifierArabicAndLevels() {
        val prefs = UserPrefs() // US/Indiana, follows LY, en+ar
        val ar = Logic.classify(
            catClip("a", "ahrar", "عاصفة ثلجية تضرب المدينة والطقس بارد"), prefs)
        assertTrue("weather" in ar)
        assertTrue("world" in ar) // followed country -> world bucket
        assertTrue("local" in Logic.classify(
            catClip("b", "wthr", "Road work downtown"), prefs))
        assertTrue("national" in Logic.classify(
            catClip("c", "abc", "Road work downtown"), prefs))
        assertTrue("world" in Logic.classify(
            catClip("d", "bbc", "Road work downtown"), prefs))
        // Unclassified: All only.
        assertEquals(setOf("all", "national"), Logic.classify(
            catClip("e", "abc", "Man finds old coin in garden shed"), prefs))
        // Specialized source carries its category without keywords.
        assertTrue("business" in Logic.classify(
            catClip("f", "bloomberg", "Morning briefing"), prefs))
    }

    @Test fun categoryQueueFiltersAndCounts() {
        val prefs = UserPrefs().apply { languages = mutableSetOf("en") }
        val now = 1_700_000_000_000L
        val pool = listOf(
            catClip("w1", "wthr", "Snow storm forecast", now),
            catClip("s1", "abc", "NASA space telescope discovery", now),
            catClip("p1", "abc", "Election campaign heats up", now),
            catClip("u1", "abc", "Man finds old coin in garden shed", now),
        )
        assertEquals(listOf("w1"),
            Logic.categoryQueue(pool, prefs, "weather", now).map { it.videoId })
        assertEquals(4, Logic.categoryQueue(pool, prefs, "all", now).size)
        val counts = Logic.categoryCounts(pool, prefs)
        assertEquals(4, counts["all"])
        assertEquals(1, counts["weather"])
        assertEquals(1, counts["science"])
        assertEquals(0, counts["health"])
        // Watched History: most-recently-watched first, count matches.
        prefs.watched = mutableSetOf("w1", "p1")
        prefs.watchedOrder = mutableListOf("p1", "w1")
        assertEquals(listOf("w1", "p1"),
            Logic.categoryQueue(pool, prefs, "watched", now).map { it.videoId })
        assertEquals(2, Logic.categoryCounts(pool, prefs)["watched"])
    }

    @Test fun watchedNeverReloadsOutsideWatchedHistory() {
        val prefs = UserPrefs().apply { languages = mutableSetOf("en") }
        val now = 1_700_000_000_000L
        val pool = listOf(
            catClip("old", "abc", "Storm one", now - 3000),
            catClip("mid", "abc", "Storm two", now - 2000),
            catClip("new", "abc", "Storm three", now - 1000),
        )
        prefs.watched = mutableSetOf("old", "mid", "new")
        prefs.watchedOrder = mutableListOf("mid", "old", "new")
        // All watched: queue empty (all caught up), never recycle.
        assertTrue(Logic.categoryQueue(pool, prefs, "weather", now).isEmpty())
        assertTrue(Logic.categoryQueue(pool, prefs, "recent", now).isEmpty())
        assertEquals(0, Logic.categoryCounts(pool, prefs)["all"])
        assertEquals(3, Logic.categoryCounts(pool, prefs)["watched"])
        // Only unwatched loads; refill excludes queued + watched.
        prefs.watched = mutableSetOf("old", "mid")
        assertEquals(listOf("new"),
            Logic.categoryQueue(pool, prefs, "weather", now).map { it.videoId })
        assertTrue(Logic.categoryQueue(pool, prefs, "weather", now,
            excludeIds = setOf("new")).isEmpty())
        // Watched History still replays, most-recent first.
        assertEquals(listOf("old", "mid"),
            Logic.categoryQueue(pool, prefs, "watched", now).map { it.videoId })
        // Advance skips watched, -1 when none left.
        assertEquals(2, Logic.nextUnwatchedIndex(pool, prefs.watched, 0, 1))
        assertEquals(-1, Logic.nextUnwatchedIndex(pool,
            setOf("old", "mid", "new"), 0, 1))
    }

    @Test fun headlineRailExactVideoOnlyArticlesRemoved() {
        val prefs = UserPrefs().apply { languages = mutableSetOf("en") }
        val now = 1_700_000_000_000L
        val clips = listOf(
            Clip("v1", "Uganda arrests former army chief Muntu",
                "f24en", "FRANCE 24 English", now, ""),
            Clip("v2", "Storm forecast brings snow", "abc", "ABC", now, ""),
            Clip("v3", "Senate election vote count", "abc", "ABC", now, ""),
        )
        val items = listOf(
            Headline("Obscure council minutes published", "", "ReliefWeb", "a1", now),
            Headline("Uganda arrests ex-army chief Muntu, army says",
                "", "France 24", "a2", now),
            Headline("Storm forecast brings snow to coast", "", "ABC", "a3", now),
        )
        val (entries, _) = Logic.headlineRailEntries(items, clips, prefs, "all")
        // v1.24: ONLY exact-video headlines; articles removed.
        assertTrue(entries.all { it.match.exact })
        assertTrue(entries.none { it.headline.link == "a1" })
        assertEquals("a2", entries.first().headline.link)
        // Watched clip: its headline drops from the rail.
        prefs.watched = mutableSetOf("v1")
        val (after, _) = Logic.headlineRailEntries(items, clips, prefs, "all")
        assertTrue(after.none { it.match.clip.videoId == "v1" })
        assertTrue(after.none { it.headline.link == "a2" })
    }

    @Test fun headlineRailZeroExactCategoryFallsBackLabeled() {
        val prefs = UserPrefs().apply { languages = mutableSetOf("en") }
        val now = 1_700_000_000_000L
        val clips = listOf(Clip("v2", "Storm forecast brings snow",
            "abc", "ABC", now, ""))
        val items = listOf(
            Headline("Storm forecast brings snow to coast", "", "ABC", "a3", now),
            Headline("Obscure council minutes published", "", "ReliefWeb", "a1", now))
        val (entries, rail) = Logic.headlineRailEntries(
            items, clips, prefs, "culture")
        assertTrue(rail.fallback)
        assertTrue(rail.notice.contains("Culture"))
        assertTrue(entries.isNotEmpty() && entries.all { it.match.exact })
    }

    @Test fun seekHoldNeverAdvancesClip() {
        // v1.24: hold Left/Right repeats seek; target clamps in-clip.
        var pos = 50.0
        repeat(10) { pos = Logic.seekTarget(pos, 120.0, 10.0) }
        assertEquals(119.0, pos, 0.001)
        repeat(20) { pos = Logic.seekTarget(pos, 120.0, -10.0) }
        assertEquals(0.0, pos, 0.001)
    }

    @Test fun navigationBackLadderAndTabs() {
        // v1.8: Home / Live / Settings tabs; Back lands Home.
        assertEquals(0, Logic.tabIndex(Screen.HOME))
        assertEquals(1, Logic.tabIndex(Screen.LIVE))
        assertEquals(2, Logic.tabIndex(Screen.SETTINGS))
        assertEquals(-1, Logic.tabIndex(Screen.NEWSCAST))
        assertEquals(Screen.HOME, Logic.backDestination(Screen.LIVE))
        assertEquals(Screen.HOME, Logic.backDestination(Screen.SETTINGS))
        assertEquals(Screen.HOME, Logic.backDestination(Screen.NEWSCAST))
        assertEquals(Screen.HOME, Logic.backDestination(Screen.HEADLINE))
        assertEquals(null, Logic.backDestination(Screen.HOME))
    }

    @Test fun classifyCacheConsistentAndFastOnBigPool() {
        // v1.9 ANR regression: classify must not recompile keyword
        // regexes per clip; counts+queue over a 694-sized pool must
        // be cheap and cache-consistent across calls.
        val prefs = UserPrefs().apply { languages = mutableSetOf("en", "ar") }
        val now = 1_700_000_000_000L
        val titles = listOf("Storm hits coast", "NASA rocket launch",
            "Election president vote", "Stock market bank",
            "طقس عاصفة ثلج", "Local team game championship")
        val pool = (0 until 694).map { i ->
            catClip("v$i", "abc", titles[i % titles.size] + " $i", now - i)
        }
        val t0 = System.currentTimeMillis()
        val counts1 = Logic.categoryCounts(pool, prefs)
        val counts2 = Logic.categoryCounts(pool, prefs)
        val q = Logic.categoryQueue(pool, prefs, "weather", now)
        val ms = System.currentTimeMillis() - t0
        assertEquals(counts1, counts2)
        assertEquals(694, counts1["all"])
        assertTrue((counts1["weather"] ?: 0) > 0)
        assertTrue(q.isNotEmpty())
        assertTrue("counts+queue over 694 took ${ms}ms", ms < 5000)
    }

    @Test fun scienceClassifierCatchesEnAndArWithoutFalsePositives() {
        val prefs = UserPrefs().apply { languages = mutableSetOf("en", "ar") }
        val enScience = listOf(
            "James Webb spots distant exoplanet atmosphere",
            "Physicists achieve nuclear fusion milestone at laboratory",
            "Dinosaur fossil unearthed by paleontologists in Argentina",
            "Quantum computing breakthrough wins Nobel Prize in physics",
            "Glacier melt accelerates global warming sea level rise",
            "Genome sequencing reveals new deep-sea species",
            "Artemis spacecraft enters lunar orbit around the Moon",
            "Archaeology team uncovers ancient temple ruins",
        )
        for (title in enScience) {
            assertTrue("expected science for: $title",
                "science" in Logic.classify(catClip("s_${title.hashCode()}", "abc", title), prefs))
        }
        val arScience = listOf(
            "اكتشاف أثري جديد في مصر يعود لآلاف السنين",
            "تلسكوب جيمس ويب يرصد مجرة بعيدة وثقب أسود",
            "كسوف كلي للشمس يشهده ملايين المتابعين",
            "رواد الفضاء في محطة الفضاء الدولية يجرون تجارب جديدة",
            "تحذيرات من الاحتباس الحراري وذوبان الجليد في القطب",
            "دراسة حول الجينات والحمض النووي وفوز عالم بجائزة نوبل",
        )
        for (title in arScience) {
            assertTrue("expected science for AR: $title",
                "science" in Logic.classify(catClip("sa_${title.hashCode()}", "aja", title), prefs))
        }
        val nonScience = listOf(
            "Parliament issues statement on election vote and tariff",
            "President launches new economic trade campaign",
            "Study shows voters favor central bank rate cut",
            "Aurora city council approves downtown budget",
            "Meteorological? No, meteoric rise for basketball team",
            "قصف صاروخي يستهدف مواقع في المنطقة",
            "المنتخب يفوز على المجر في بطولة كرة القدم",
            "أحياء سكنية جديدة ومساعدات عاجلة للاجئين",
        )
        for (title in nonScience) {
            assertFalse("false positive science for: $title",
                "science" in Logic.classify(catClip("ns_${title.hashCode()}", "abc", title), prefs))
        }
    }

    @Test fun diagnosticsReflectFullPoolWhenCategoryFiltered() {
        val allPool = (0 until 694).map { i ->
            val src = if (i % 2 == 0) "wthr" else "abc"
            catClip("p$i", src, if (i < 23) "Winter storm snow $i" else "Top story $i")
        }
        val weatherQueue = allPool.take(23)
        assertEquals(694, Logic.diagnosticsClipCount(allPool, weatherQueue, 23))
        assertEquals(2, Logic.diagnosticsSourceCount(allPool, weatherQueue, 1))
        assertEquals(23, Logic.diagnosticsClipCount(emptyList(), weatherQueue, 23))
        assertEquals(42, Logic.diagnosticsClipCount(emptyList(), emptyList(), 42))
    }

    @Test fun categoryCountsMatchesQueueSourceEligibility() {
        val prefs = UserPrefs().apply {
            languages = mutableSetOf("en")
            hiddenSources = mutableSetOf("cbs")
            enabledSources.remove("nbc")
        }
        val pool = listOf(
            catClip("v1", "abc", "NASA space mission"),
            catClip("v2", "cbs", "NASA hidden clip"),
            catClip("v3", "nbc", "NASA disabled clip"),
            catClip("v4", "aja", "ناسا والفضاء"),
            catClip("v5", "extraeg", "Egypt unrelated country"),
        )
        val counts = Logic.categoryCounts(pool, prefs)
        assertEquals(1, counts["all"])
        assertEquals(1, counts["science"])
    }

    @Test fun zapStepHandlesMissingCurrentAndEmpty() {
        assertEquals(4, Logic.zapStep(5, -1, -1))
        assertEquals(0, Logic.zapStep(5, -1, 1))
        assertEquals(-1, Logic.zapStep(0, -1, 1))
    }

    @Test fun headlineSourceIdsHandlesBlankAndEuronews() {
        assertTrue(Logic.headlineSourceIds("").isEmpty())
        assertTrue(Logic.headlineSourceIds("   ").isEmpty())
        assertEquals(listOf("euronews"), Logic.headlineSourceIds("Euronews"))
    }

    @Test fun userPrefsSnapshotIsolatesMutableState() {
        val prefs = UserPrefs().apply {
            watched.add("v1")
            watchedOrder.add("v1")
            scores["abc"] = 0.5
        }
        val snap = prefs.snapshot()
        prefs.watched.add("v2")
        prefs.watchedOrder.add("v2")
        prefs.scores["abc"] = 1.5
        prefs.enabledSources.remove("abc")
        assertEquals(setOf("v1"), snap.watched)
        assertEquals(listOf("v1"), snap.watchedOrder)
        assertEquals(0.5, snap.scores["abc"]!!, 0.001)
        assertTrue("abc" in snap.enabledSources)
    }

    @Test fun seekTargetClampsAndClockFormats() {
        assertEquals(30.0, Logic.seekTarget(20.0, 120.0, 10.0), 0.001)
        assertEquals(0.0, Logic.seekTarget(5.0, 120.0, -10.0), 0.001)
        assertEquals(119.0, Logic.seekTarget(115.0, 120.0, 10.0), 0.001)
        assertEquals(50.0, Logic.seekTarget(40.0, 0.0, 10.0), 0.001)
        assertEquals("1:05", Logic.formatClock(65.0))
        assertEquals("1:02:03", Logic.formatClock(3723.0))
        assertEquals("0:00", Logic.formatClock(-1.0))
    }

    @Test fun failTrackerMovesNextAndBoundsFullCycle() {
        val t = Logic.FailTracker()
        val ids = listOf("a", "b", "c")
        assertEquals(1, t.nextAfterFailure(ids, 0, "a", 150))
        assertEquals(2, t.nextAfterFailure(ids, 1, "b", 150))
        assertEquals(-1, t.nextAfterFailure(ids, 2, "c", 150))
        // Playing resets: failures can cycle again.
        t.onState(1)
        assertEquals(0, t.failedCount)
        assertEquals(1, t.nextAfterFailure(ids, 0, "a", 150))
        // Duplicates do not inflate the bound.
        val t2 = Logic.FailTracker()
        assertEquals(2, t2.nextAfterFailure(listOf("a", "a", "b"), 0, "a", 1))
        assertEquals(-1, Logic.FailTracker().nextAfterFailure(emptyList(), 0, "x", 1))
    }

    @Test fun headlineFilterFollowsCategory() {
        val prefs = UserPrefs()
        val items = listOf(
            Headline("NASA rocket launch to the moon", "", "BBC", "l1", 0),
            Headline("Storm forecast brings snow", "", "BBC", "l2", 0),
            Headline("Local council meets", "", "WTHR", "l3", 0),
        )
        assertEquals(3, Logic.filterHeadlines(items, prefs, "all").size)
        assertEquals(listOf("l1"),
            Logic.filterHeadlines(items, prefs, "science").map { it.link })
        assertEquals(listOf("l2"),
            Logic.filterHeadlines(items, prefs, "weather").map { it.link })
    }

    @Test fun headlineRailNeverBlank() {
        val prefs = UserPrefs()
        val items = listOf(
            Headline("Netflix film wins award as actor sings song", "", "BBC", "c1", 0),
            Headline("Storm forecast brings snow", "", "BBC", "w1", 0),
            Headline("Senate election vote", "", "BBC", "p1", 0),
        )
        // Culture classifier now catches film/actor/song headlines.
        val culture = Logic.headlineRail(items, prefs, "culture")
        assertEquals(listOf("c1"), culture.items.map { it.link })
        assertEquals(false, culture.fallback)
        // Category with zero matches falls back to All, labeled.
        val health = Logic.headlineRail(items, prefs, "health")
        assertEquals(3, health.items.size)
        assertEquals(0, health.matched)
        assertEquals(true, health.fallback)
        assertEquals("No Health headlines \u2014 showing All", health.notice)
        // Empty pool: honest empty notice, no crash.
        val empty = Logic.headlineRail(emptyList(), prefs, "culture")
        assertEquals(0, empty.items.size)
        assertEquals(true, empty.notice.isNotBlank())
        // Counts audit covers every category.
        val counts = Logic.headlineCategoryCounts(items, prefs)
        assertEquals(Logic.categories.size, counts.size)
        assertEquals(3, counts["all"])
        assertEquals(1, counts["culture"])
    }

    @Test fun headlinePositionMemoryRestoresByKeyThenIndex() {
        val items = (0..4).map { Headline("T$it", "", "BBC", "link$it", 0) }
        val stored = Logic.encodeHeadlinePos(Logic.headlineKey(items[3]), 3)
        assertEquals(3, Logic.headlineRestoreIndex(items, stored))
        // Key gone after refresh: fall back to clamped index.
        assertEquals(2, Logic.headlineRestoreIndex(items, "gone\t2"))
        assertEquals(4, Logic.headlineRestoreIndex(items, "gone\t99"))
        assertEquals(0, Logic.headlineRestoreIndex(items, null))
        assertEquals(0, Logic.headlineRestoreIndex(emptyList(), stored))
    }

    @Test fun audioOwnerIsExactlyOne() {
        assertEquals(Logic.AudioOwner.CLIP, Logic.audioOwner(true, true))
        assertEquals(Logic.AudioOwner.CLIP, Logic.audioOwner(true, false))
        assertEquals(Logic.AudioOwner.LIVE, Logic.audioOwner(false, true))
        assertEquals(Logic.AudioOwner.NONE, Logic.audioOwner(false, false))
    }

    @Test fun headlinePosSnapshotIsolated() {
        val prefs = UserPrefs()
        prefs.headlinePos["weather"] = "k\t2"
        val snap = prefs.snapshot()
        prefs.headlinePos["weather"] = "other\t0"
        assertEquals("k\t2", snap.headlinePos["weather"])
    }

    @Test fun homeButtonGraphMatchesSinglePlayerOrder() {
        assertEquals("home-next", Logic.homeButtonNeighbor("home-play", 1, false))
        // CC and Speed sit between Next and Refresh in news mode.
        assertEquals("home-cc", Logic.homeButtonNeighbor("home-next", 1, false))
        assertEquals("home-speed", Logic.homeButtonNeighbor("home-cc", 1, false))
        assertEquals("home-refresh", Logic.homeButtonNeighbor("home-speed", 1, false))
        assertEquals("home-speed", Logic.homeButtonNeighbor("home-refresh", -1, false))
        // Live mode hides CC/Speed: Next <-> Refresh directly.
        assertEquals("home-refresh", Logic.homeButtonNeighbor("home-next", 1, false, liveMode = true))
        assertEquals("home-next", Logic.homeButtonNeighbor("home-refresh", -1, false, liveMode = true))
        // Ends clamp, never wrap or fall off the row.
        assertEquals("home-play", Logic.homeButtonNeighbor("home-play", -1, false))
        assertEquals("home-refresh", Logic.homeButtonNeighbor("home-refresh", 1, false))
        // Extra button (Finish setup / Confirm place) joins the row.
        assertEquals("home-extra", Logic.homeButtonNeighbor("home-refresh", 1, true))
        assertEquals("home-refresh", Logic.homeButtonNeighbor("home-extra", -1, true))
        assertEquals("home-extra", Logic.homeButtonNeighbor("home-extra", 1, true))
    }

    @Test fun focusNeighborClampsEnds() {
        assertEquals(0, Logic.focusNeighbor(0, 5, -1))
        assertEquals(4, Logic.focusNeighbor(4, 5, 1))
        assertEquals(2, Logic.focusNeighbor(1, 5, 1))
        assertEquals(-1, Logic.focusNeighbor(0, 0, 1))
    }

    @Test fun liveTransportGraphOrderAndClamp() {
        assertEquals("live-pause", Logic.transportNeighbor("live-prev", 1))
        assertEquals("live-next", Logic.transportNeighbor("live-pause", 1))
        assertEquals("live-last", Logic.transportNeighbor("live-next", 1))
        assertEquals("live-favorite", Logic.transportNeighbor("live-last", 1))
        assertEquals("live-mute", Logic.transportNeighbor("live-channels", 1))
        assertEquals("live-mute", Logic.transportNeighbor("live-mute", 1))
        assertEquals("live-prev", Logic.transportNeighbor("live-prev", -1))
        assertEquals("live-pause", Logic.transportNeighbor("bogus", 1))
    }

    @Test fun singlePlayerOwnerExactlyOne() {
        // Hero only on Home with no mini.
        assertEquals(Logic.PlayerOwner.HERO, Logic.playerOwner(Screen.HOME, false))
        // Mini owns Home/Settings/Headline; hero becomes art.
        assertEquals(Logic.PlayerOwner.MINI, Logic.playerOwner(Screen.HOME, true))
        assertEquals(Logic.PlayerOwner.MINI, Logic.playerOwner(Screen.SETTINGS, true))
        assertEquals(Logic.PlayerOwner.MINI, Logic.playerOwner(Screen.HEADLINE, true))
        // Full-screen and Live always win over mini (no double player).
        assertEquals(Logic.PlayerOwner.FULL, Logic.playerOwner(Screen.NEWSCAST, true))
        assertEquals(Logic.PlayerOwner.LIVE, Logic.playerOwner(Screen.LIVE, true))
        assertEquals(Logic.PlayerOwner.LIVE, Logic.playerOwner(Screen.LIVE, false))
        // Setup/settings without mini: no player.
        assertEquals(Logic.PlayerOwner.NONE, Logic.playerOwner(Screen.SETUP, true))
        assertEquals(Logic.PlayerOwner.NONE, Logic.playerOwner(Screen.SETTINGS, false))
    }

    @Test fun backLadderNeverExitsUnexpectedly() {
        // Home exits only at root focus with no mini controls.
        assertEquals(false, Logic.backConsumed(Screen.HOME, "home-play", false))
        assertEquals(true, Logic.backConsumed(Screen.HOME, "headline-3", false))
        assertEquals(true, Logic.backConsumed(Screen.HOME, "tab-live", false))
        assertEquals(true, Logic.backConsumed(Screen.HOME, "home-play", true))
        for (sc in listOf(Screen.LIVE, Screen.SETTINGS, Screen.NEWSCAST,
                Screen.HEADLINE, Screen.SETUP))
            assertEquals(true, Logic.backConsumed(sc, "anything", false))
    }
}
