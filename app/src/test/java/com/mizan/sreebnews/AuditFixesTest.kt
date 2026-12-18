package com.mizan.sreebnews

import org.junit.Assert.*
import org.junit.Test

class AuditFixesTest {
    private fun cats(title: String) =
        Logic.classify(Clip("x", title, "abc", "ABC News", 0L, ""), UserPrefs())

    @Test fun shortAiAndAppStemsAreWholeWordMarkersNotPrefixes() {
        listOf(
            "Airstrikes hit northern Gaza overnight",
            "Airport delays leave travellers stranded",
            "Humanitarian aid convoy reaches border",
            "Senate to approve budget after appeal",
        ).forEach { assertFalse(it, "tech" in cats(it)) }
        listOf(
            "New AI model unveiled",
            "Is AI taking jobs?",
            "The new app launches today",
            "Apple unveils new iPhone",
        ).forEach { assertTrue(it, "tech" in cats(it)) }
    }

    @Test fun numericEntitiesDecodeToFullCodePoints() {
        assertEquals("\uD83D\uDE00", Logic.unescape("&#128512;"))
        assertEquals("\uD83D\uDE00", Logic.unescape("&#x1F600;"))
        assertEquals("it\u2019s", Logic.unescape("it&#8217;s"))
        assertEquals("it\u2019s", Logic.unescape("it&#x2019;s"))
        assertEquals("", Logic.unescape("&#0;"))
        assertEquals("", Logic.unescape("&#xD800;"))
        assertEquals("", Logic.unescape("&#99999999;"))
        assertEquals("&#38;", Logic.unescape("&amp;#38;")) // decoded once, not twice
    }

    @Test fun cacheNamesNeverCollideForDifferentInputs() {
        val tripoli = Logic.safeCacheName("gnews_LY_geo_\u0637\u0631\u0627\u0628\u0644\u0633_\u0637\u0631\u0627\u0628\u0644\u0633.xml")
        val benghazi = Logic.safeCacheName("gnews_LY_geo_\u0628\u0646\u063A\u0627\u0632\u064A_\u0628\u0646\u063A\u0627\u0632\u064A.xml")
        assertNotEquals(tripoli, benghazi)
        assertTrue(tripoli.endsWith(".xml"))
        assertTrue(tripoli.matches(Regex("[A-Za-z0-9_.-]+")))
        assertNotEquals(Logic.safeCacheName("x_M\u00FCnchen.xml"), Logic.safeCacheName("x_M_nchen.xml"))
    }

    @Test fun alreadySafeCacheNamesAreUnchangedSoExistingCachesStayValid() {
        assertEquals("rss_BBC.xml", Logic.safeCacheName("rss_BBC.xml"))
        assertEquals("feed_wthr.xml", Logic.safeCacheName("feed_wthr.xml"))
        assertEquals("iptv_channels.json", Logic.safeCacheName("iptv_channels.json"))
        assertEquals("gnews_US_geo_Bloomington_Indiana.xml",
            Logic.safeCacheName("gnews_US_geo_Bloomington_Indiana.xml"))
    }

    @Test fun veryLongCacheNamesAreBoundedAndStillDistinct() {
        val a = Logic.safeCacheName("gnews_" + "a".repeat(400) + "1.xml")
        val b = Logic.safeCacheName("gnews_" + "a".repeat(400) + "2.xml")
        assertTrue(a.length <= 113)
        assertNotEquals(a, b)
        assertTrue(a.endsWith(".xml"))
    }

    @Test fun underscoreStreamHostsAreAccepted() { // B4
        assertTrue(Logic.isHttpResource("http://cdn_edge.example.com/x.m3u8"))
        assertTrue(Logic.isHttpResource("https://cdn_edge.example.com:8443/x.m3u8"))
        assertFalse(Logic.isHttpResource("http://user:pass@cdn.example.com/x.m3u8"))
        assertFalse(Logic.isHttpResource("ftp://cdn.example.com/x.m3u8"))
        assertFalse(Logic.isHttpResource("http:///x.m3u8"))
    }

    @Test fun rainSnowFluMarsAreWholeWordMarkers() { // B5
        assertFalse("weather" in cats("Snowden speaks on surveillance"))
        assertFalse("weather" in cats("Rainbow festival draws crowds"))
        assertFalse("health" in cats("Fluid dynamics breakthrough"))
        assertFalse("science" in cats("Marshall wins mayoral race"))
        assertTrue("weather" in cats("Heavy rain expected tonight"))
        assertTrue("weather" in cats("Snowfall blankets the city"))
        assertTrue("weather" in cats("Snowstorm closes highways"))
        assertTrue("health" in cats("Flu season peaks early"))
        assertTrue("health" in cats("Influenza cases rise"))
        assertTrue("science" in cats("New Mars rover images released"))
        assertTrue("science" in cats("Martian soil sample studied"))
    }
}
