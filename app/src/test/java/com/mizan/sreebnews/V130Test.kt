package com.mizan.sreebnews

import org.junit.Assert.*
import org.junit.Test

class V130Test {
    @Test fun libyaSourcesAddedUnique() {
        val ids = Catalog.sources.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val channelIds = Catalog.sources.map { it.channelId }
        assertEquals(channelIds.size, channelIds.toSet().size)
        for (id in Catalog.v130Ids) {
            val src = Catalog.byId(id)
            assertNotNull("missing $id", src); src!!
            assertEquals("LY", src.country)
            assertEquals("ar", src.language)
            assertEquals(Level.NATIONAL, src.level)
            assertTrue(src.channelId.startsWith("UC"))
        }
        // 4 pre-existing Libya + 15 new.
        assertEquals(19, Catalog.sources.count { it.country == "LY" })
    }

    @Test fun migrateV130EnablesForLibyaFollowersOnly() {
        val follower = UserPrefs().apply {
            enabledSources = mutableSetOf("abc")
            followCountries = mutableSetOf("LY")
            hiddenSources = mutableSetOf("wasat")
        }
        Logic.migrateV130(follower)
        assertTrue("almasar" in follower.enabledSources)
        assertTrue("zaink" in follower.enabledSources)
        assertFalse("wasat" in follower.enabledSources) // hidden stays off

        val other = UserPrefs().apply {
            enabledSources = mutableSetOf("abc")
            country = "US"
            followCountries = mutableSetOf()
        }
        Logic.migrateV130(other)
        assertFalse("almasar" in other.enabledSources)
        // Following Libya later enables them (applyFollow path).
        Logic.applyFollow(other, "LY", true)
        assertTrue("almasar" in other.enabledSources)
    }

    @Test fun libyaTopicClassification() {
        val prefs = UserPrefs()
        fun cats(srcId: String) = Logic.classify(
            Clip("v-$srcId", "حلقة جديدة", srcId, srcId, 0L, ""), prefs)
        assertTrue("culture" in cats("kinggta"))
        assertTrue("culture" in cats("rahalista"))
        assertTrue("culture" in cats("zaink"))
        assertTrue("science" in cats("nourmath"))
        assertTrue("tech" in cats("gaddtech"))
        assertTrue("tech" in cats("elsenussi"))
        // Libya followed by default -> world tier category for news.
        assertTrue("world" in cats("almasar"))
    }

    @Test fun voicePickAndLangs() {
        assertEquals("ليبيا", V130.pickQuery(listOf("  ", " ليبيا ", "libya")))
        assertNull(V130.pickQuery(emptyList()))
        assertNull(V130.pickQuery(null))
        assertEquals("ar" to "en", V130.voiceLangs("ar-LY", "en-US"))
        assertEquals("en" to "ar", V130.voiceLangs("en-US", "ar"))
        assertEquals("ar" to "en", V130.voiceLangs("", "ar-LY"))
        assertEquals("en" to "ar", V130.voiceLangs("", "en-US"))
    }

    @Test fun voiceFallbackReasons() {
        val ok = V130.voiceOutcome(true, listOf("tripoli"))
        assertEquals(V130.VoiceOutcome.Query("tripoli"), ok)
        val empty = V130.voiceOutcome(true, emptyList())
        assertTrue(empty is V130.VoiceOutcome.Fallback)
        assertTrue((empty as V130.VoiceOutcome.Fallback).reason.contains("type"))
        val cancelled = V130.voiceOutcome(false, listOf("tripoli"))
        assertTrue(cancelled is V130.VoiceOutcome.Fallback)
        assertTrue(V130.UNAVAILABLE.contains("not available"))
        assertTrue(V130.noMatchesReason("x").contains("keyboard"))
    }
}
