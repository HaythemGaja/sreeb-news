package com.mizan.sreebnews

import org.junit.Assert.*
import org.junit.Test

class V128Test {
    @Test fun idleDueRules() {
        assertTrue(V128.idleDue(1_000, 61_000, 60, true))
        assertFalse(V128.idleDue(1_000, 60_999, 60, true))
        assertFalse(V128.idleDue(1_000, 999_000, 0, true))
        assertFalse(V128.idleDue(1_000, 999_000, 60, false))
        assertFalse(V128.idleDue(0, 999_000, 60, true))
    }

    @Test fun publishedLabelHonest() {
        assertEquals("time unknown", V128.publishedLabel(0, 1_000_000))
        val now = 1_765_000_000_000L
        val label = V128.publishedLabel(now - 2 * 3_600_000L, now)
        assertTrue(label.startsWith("2h ago · "))
    }

    @Test fun qualityLabels() {
        assertEquals("4K", V128.qualityLabel("hd2160"))
        assertEquals("1080p HD", V128.qualityLabel("hd1080"))
        assertEquals("480p", V128.qualityLabel("large"))
        assertEquals("Auto", V128.qualityLabel("auto"))
        assertEquals("", V128.qualityLabel("bogus"))
        assertEquals("1080p HD · 1920×1080 · 5000 kbps",
            V128.liveQualityLabel(1920, 1080, 5000))
        assertEquals("", V128.liveQualityLabel(0, 0))
    }

    @Test fun channelInputParsing() {
        val id = "UC" + "a".repeat(22)
        assertEquals(id, V128.parseChannelInput(id)?.channelId)
        assertEquals(id, V128.parseChannelInput(
            "https://www.youtube.com/channel/$id")?.channelId)
        assertEquals("@SomeChannel", V128.parseChannelInput("@SomeChannel")?.handle)
        assertEquals("@SomeChannel", V128.parseChannelInput(
            "https://www.youtube.com/@SomeChannel/videos")?.handle)
        assertEquals("@legacy", V128.parseChannelInput(
            "https://www.youtube.com/c/legacy")?.handle)
        assertNull(V128.parseChannelInput("not a channel"))
        assertNull(V128.parseChannelInput(""))
    }

    @Test fun extractChannelFromPage() {
        val id = "UC" + "b".repeat(22)
        assertEquals(id, V128.extractChannelId("""{"channelId":"$id"}"""))
        assertEquals("Name", V128.extractOg(
            """<meta property="og:title" content="Name">""", "og:title"))
    }

    @Test fun customSourceCodecAndRelevance() {
        val src = Source("custom_UCx", "My\tChannel", "UC" + "c".repeat(22),
            "ar", "LY", Level.NATIONAL, "", listOf("national"))
        val round = V128.decodeCustomSources(V128.encodeCustomSources(listOf(src)))
        assertEquals(listOf(src), round)
        val prefs = UserPrefs(customSources = round)
        assertTrue(Logic.isRelevant(src, prefs))
        assertEquals(src, V128.sourceById(prefs, src.id))
        assertTrue(Logic.groupedSources(prefs).any { it.first == "Your sources" })
    }

    @Test fun weatherBothUnits() {
        assertEquals("34°F / 1°C", V128.tempBoth(1.0, true))
        assertEquals("1°C / 34°F", V128.tempBoth(1.0, false))
    }
}
