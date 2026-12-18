package com.mizan.sreebnews

import org.junit.Assert.*
import org.junit.Test

class YouTubeEmbedTest {
    @Test fun appOriginIsSeparateFromBothEmbedHosts() {
        for (host in listOf("https://www.youtube.com", "https://www.youtube-nocookie.com")) {
            val html = embedHtml("M7lc1UVf-VE", host)
            assertTrue(html.contains("frame.src = '$host/embed/'"))
            assertTrue(html.contains("encodeURIComponent('https://com.mizan.sreebnews')"))
            assertTrue(html.contains("strict-origin-when-cross-origin"))
            assertTrue(html.indexOf("function onYouTubeIframeAPIReady") < html.indexOf("document.head.appendChild(script)"))
        }
    }

    @Test fun miniWaitsForNativePlaybackAndKeepsTransferPosition() {
        val html = embedHtml("M7lc1UVf-VE", "https://www.youtube.com",
            muted = true, startSeconds = 18.7, unmuteOnPlay = true, miniToken = 42)
        assertTrue(html.contains("mini = true, token = 42"))
        assertTrue(html.contains("var wantsPlayback = !mini && true"))
        assertTrue(html.contains("expectedToken !== token"))
        assertTrue(html.contains("autoplay=0"))
        assertTrue(html.contains("'&start=18'"))
        assertTrue(html.contains("window.innerHeight < 200"))
        assertTrue(html.contains("bridge('onMiniPosition', [token, pos, dur])"))
    }

    @Test fun serviceFailuresDoNotSkipTheQueue() {
        listOf(2, 100, 101, 150).forEach { assertTrue(MiniFailure.fromYouTubeCode(it).skippable) }
        listOf(5, 153, 0).forEach { assertFalse(MiniFailure.fromYouTubeCode(it).skippable) }
        assertEquals(MiniFailure.CONFIG, MiniFailure.fromYouTubeCode(153))
        assertEquals(MiniFailure.API, MiniFailure.timeout(false, false))
        assertEquals(MiniFailure.INIT, MiniFailure.timeout(true, false))
        assertEquals(MiniFailure.START, MiniFailure.timeout(true, true))
        assertFalse(MiniFailure.AUTOPLAY.skippable)
    }
}
