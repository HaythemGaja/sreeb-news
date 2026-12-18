package com.mizan.sreebnews

import org.junit.Assert.*
import org.junit.Test

class PlaybackPolicyTest {
    private fun clip(id: String, title: String = "Lake effect snow forecast") =
        Clip(id, title, "abc", "ABC", 1L, "")
    private fun headline(title: String = "Lake effect snow forecast") =
        Headline(title, "", "ABC", "link-$title", 1L)

    @Test fun finishingOnlyClipDrainsHomeButHistoryKeepsIt() {
        val items = listOf(clip("only"))
        for (cat in listOf("all", "weather", "recent"))
            assertEquals(QueueCursor(emptyList(), 0), afterCompletion(items, "only", setOf("only"), cat))
        assertEquals(QueueCursor(items, 0), afterCompletion(items, "only", setOf("only"), "watched"))
    }

    @Test fun completingMidQueueKeepsCorrectSuccessorAfterFiltering() {
        val items = listOf("a", "b", "c", "d", "e").map { clip(it) }
        val result = afterCompletion(items, "c", setOf("a", "c", "d"), "all")
        assertEquals(listOf("b","e"), result.clips.map { it.videoId })
        assertEquals("e", result.clips[result.index].videoId)
        assertEquals(0, afterCompletion(result.clips, "e", setOf("e"), "recent").index)
    }

    @Test fun aLateRefreshCannotPutCompletedItemsBack() {
        val old = listOf(clip("a"), clip("b"))
        assertEquals(listOf(clip("b")), old.playableFor("science", setOf("a")))
        assertEquals(listOf(clip("a")), old.playableFor("watched", setOf("a")))
    }

    @Test fun failuresSkipWatchedAndContinuePastThreeUntilAllUnavailable() {
        val guard = Logic.FailTracker()
        val ids = listOf("old", "a", "b", "old2", "c", "d", "e")
        val old = setOf("old", "old2")
        var i = 1
        for (expected in listOf(2, 4, 5, 6, -1)) {
            i = guard.nextAfterFailure(ids, i, ids[i], 150, old)
            assertEquals(expected, i)
        }
        guard.onState(1)
        assertEquals(1, guard.nextAfterFailure(ids, 6, "e", 101, old))
    }

    @Test fun emptyFallbackNeverClaimsToShowAll() {
        val (items, rail) = Logic.headlineRailEntries(listOf(headline()), emptyList(), UserPrefs(), "culture")
        assertTrue(items.isEmpty())
        assertFalse(rail.fallback)
        assertFalse(rail.notice.contains("showing", true))
        assertTrue(rail.notice.isNotBlank())
    }

    @Test fun countsOnlyIncludeDistinctPlayableVideosNotArticleTotals() {
        val index = VideoHeadlines(listOf(headline(), headline("Lake effect snow forecast today"),
            headline("Snow festival in Europe")), listOf(clip("a")), UserPrefs(), false)
        assertEquals(1, index.counts()["all"])
        assertEquals(1, index.counts()["weather"])
        assertEquals(0, index.counts()["culture"])
        assertEquals(0, index.rail("culture").second.matched)
        assertTrue(index.rail("culture").second.fallback)
    }

    @Test fun hiddenSourcesAndSingleWordCollisionsCannotEnterRail() {
        val prefs = UserPrefs()
        val clips = listOf(clip("a"))
        assertTrue(VideoHeadlines(listOf(headline("Snow festival")), clips, prefs, false)
            .rail("all").first.isEmpty())
        prefs.hiddenSources.add("abc")
        assertTrue(VideoHeadlines(listOf(headline()), clips, prefs, false).rail("all").first.isEmpty())
    }

    @Test fun historyHeadlinesOnlyLinkToWatchedVideos() {
        val p = UserPrefs().apply { watched.add("a") }
        val clips = listOf(clip("a"), clip("b", "Space telescope launch"))
        val items = listOf(headline(), headline("Space telescope launch"))
        assertEquals("a", VideoHeadlines(items, clips, p, true).rail("watched").first.single().match.clip.videoId)
        assertEquals("b", VideoHeadlines(items, clips, p, false).rail("all").first.single().match.clip.videoId)
    }

    @Test fun olderWatchedIdsSurviveBeyondEightHundredEvenWithoutSortHints() {
        val prefs = UserPrefs()
        repeat(905) { prefs.watched.add("v$it") }
        val saved = prefs.watchedMembership()
        prefs.watched.clear()
        assertEquals(905, saved.size)
        assertTrue(listOf(clip("v0"), clip("v904")).playableFor("all", saved).isEmpty())
    }

    @Test fun suggestBloomingtonOnlyBeforePlaceConfirmationInIndiana() {
        val p = UserPrefs(city = "Indianapolis", region = "Indiana", placeConfirmed = false)
        val offer = requireNotNull(bloomingtonSuggestion(p))
        assertEquals("Bloomington", offer.first)
        Logic.confirmPlace(p, offer.first, offer.second, offer.third.first, offer.third.second)
        assertNull(bloomingtonSuggestion(p))
        assertNull(bloomingtonSuggestion(p.copy(city = "Chicago", region = "Illinois", placeConfirmed = false)))
    }
}
