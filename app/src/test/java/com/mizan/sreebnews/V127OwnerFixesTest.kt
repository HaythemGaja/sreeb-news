package com.mizan.sreebnews

import org.junit.Assert.*
import org.junit.Test

/** v1.27 owner-reported defects: queue-mirroring list, recency,
 *  watched history persistence. */
class V127OwnerFixesTest {
    private val now = 1_800_000_000_000L
    private fun clip(id: String, ageHours: Long, title: String = "Story $id") =
        Clip(id, title, "abc", "ABC", now - ageHours * 3_600_000L, "")

    @Test fun queueListMirrorsFullQueueInOrder() {
        val queue = listOf(clip("a", 1), clip("b", 2), clip("c", 3))
        val entries = queueHeadlines(emptyList(), queue, UserPrefs(), "all")
        assertEquals(listOf("a", "b", "c"), entries.map { it.match.clip.videoId })
        assertEquals(queue.map { it.title }, entries.map { it.headline.title })
    }

    @Test fun queueListUsesMatchingHeadlineButKeepsQueueOrder() {
        val queue = listOf(clip("a", 1, "Storm hits coast"), clip("b", 2, "Markets rally"))
        val feed = listOf(Headline("Markets rally today", "", "ABC", "l1", now))
        val entries = queueHeadlines(feed, queue, UserPrefs(), "all")
        assertEquals(2, entries.size)
        assertEquals("a", entries[0].match.clip.videoId)
        assertEquals("b", entries[1].match.clip.videoId)
    }

    @Test fun recencyPrefers72hAndExcludesYearsOld() {
        val clips = listOf(clip("fresh", 5), clip("old", 24 * 365 * 2))
        assertEquals(listOf("fresh"), newsWindow(clips, now).map { it.videoId })
    }

    @Test fun recencyWidensGracefullyInsteadOfBlank() {
        val clips = listOf(clip("week", 24 * 6), clip("years", 24 * 365))
        assertEquals(listOf("week"), newsWindow(clips, now).map { it.videoId })
        assertTrue(newsWindow(listOf(clip("years", 24 * 365)), now).isEmpty())
    }

    @Test fun categoryQueueExcludesStaleClips() {
        val pool = listOf(clip("fresh", 3), clip("ancient", 24 * 400))
        val q = Logic.categoryQueue(pool, UserPrefs(), "recent", now)
        assertEquals(listOf("fresh"), q.map { it.videoId })
    }

    @Test fun watchedHistoryListsRecordedClipsAfterPoolRefresh() {
        val prefs = UserPrefs()
        prefs.recordPlayback(clip("w1", 2, "Watched one"))
        prefs.recordPlayback(clip("w2", 1, "Watched two"))
        // Pool no longer contains them (refresh moved on).
        val q = Logic.categoryQueue(emptyList(), prefs, "watched", now)
        assertEquals(listOf("w2", "w1"), q.map { it.videoId })
        assertEquals("Watched two", q[0].title)
        assertEquals(2, Logic.categoryCounts(emptyList(), prefs)["watched"])
    }

    @Test fun watchedClipsSurviveEncodeDecode() {
        val prefs = UserPrefs()
        prefs.recordPlayback(clip("w1", 2, "Title\twith\ttabs"))
        val restored = Logic.decodeClips(Logic.encodeClips(prefs.watchedClips.values.toList()))
        assertEquals(1, restored.size)
        assertEquals("w1", restored[0].videoId)
        assertEquals("Title\twith\ttabs", restored[0].title)
    }
}
