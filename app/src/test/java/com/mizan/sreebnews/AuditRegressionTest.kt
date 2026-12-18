package com.mizan.sreebnews

import java.io.ByteArrayInputStream
import java.io.StringReader
import org.junit.Assert.*
import org.junit.Test

class AuditRegressionTest {
    @Test fun triesEachEngineInOrderAndStops() {
        var attempt: Logic.LiveAttempt? = Logic.LiveAttempt(Logic.LiveEngine.VLC, 0)
        val seen = mutableListOf<Logic.LiveAttempt>()
        while (attempt != null && seen.size < 8) {
            seen.add(attempt)
            attempt = Logic.nextLiveAttempt(attempt, 2)
        }
        assertEquals(listOf(Logic.LiveEngine.VLC, Logic.LiveEngine.VLC,
            Logic.LiveEngine.EXO, Logic.LiveEngine.EXO), seen.map { it.engine })
        assertEquals(listOf(0, 1, 0, 1), seen.map { it.urlIndex })
        assertNull(attempt)
        assertNull(Logic.nextLiveAttempt(Logic.LiveAttempt(Logic.LiveEngine.VLC, 0), 0))
    }

    @Test fun networkLimitsRejectOversizeInsteadOfParsingPartialBodies() {
        assertEquals("1234", NetLimits.text(StringReader("1234"), 4))
        assertNull(NetLimits.text(StringReader("12345"), 4))
        assertArrayEquals(byteArrayOf(1, 2), NetLimits.bytes(ByteArrayInputStream(byteArrayOf(1, 2)), 2))
        assertNull(NetLimits.bytes(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 2))
    }

    @Test fun rejectsMalformedOrExcessivelyNestedDirectoryJson() {
        assertNull(Logic.parseJson("[1,2"))
        assertNull(Logic.parseJson("[1,]"))
        assertNull(Logic.parseJson("[] trailing"))
        assertNull(Logic.parseJson("[".repeat(70) + "0" + "]".repeat(70)))
        assertEquals(listOf(1.0, 2.0), Logic.parseJson("[1,2]"))
    }

    @Test fun feedsAndArtworkRequireHttpsWhileLiveCanKeepHttpCompatibility() {
        assertTrue(Logic.isHttpResource("https://example.com/image.png", secureOnly = true))
        assertTrue(Logic.isHttpResource("http://example.com/live.m3u8"))
        assertFalse(Logic.isHttpResource("http://example.com/image.png", secureOnly = true))
        assertFalse(Logic.isHttpResource("file:///tmp/sample.m3u8"))
        assertFalse(Logic.isHttpResource("https://name:pass@example.com/live.m3u8"))
        assertFalse(Logic.isHttpResource("https:///missing-host"))
    }
    @Test fun changedPlaceNeverKeepsAnotherCitysWeatherCoordinates() {
        val prefs = UserPrefs()
        Logic.confirmPlace(prefs, "Demo City", "Demo State")
        assertFalse(Logic.validCoordinates(prefs.lat, prefs.lon))
        Logic.confirmPlace(prefs, "Chicago", "Illinois", 41.88, -87.63)
        Logic.confirmPlace(prefs, "Chicago", "Illinois")
        assertTrue(Logic.validCoordinates(prefs.lat, prefs.lon))
        Logic.applyCountry(prefs, "LY")
        assertFalse(prefs.placeConfirmed)
        assertFalse(Logic.validCoordinates(prefs.lat, prefs.lon))
    }
}
