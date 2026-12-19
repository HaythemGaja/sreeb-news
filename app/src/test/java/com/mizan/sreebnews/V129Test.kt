package com.mizan.sreebnews

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class V129Test {
    @Test fun idleExitOnlyBack() {
        assertTrue(V129.idleExitKey(KeyEvent.KEYCODE_BACK))
        listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_MENU).forEach { assertFalse(V129.idleExitKey(it)) }
    }
    @Test fun longUpThreshold() {
        assertFalse(V129.longUpDue(0)); assertFalse(V129.longUpDue(599))
        assertTrue(V129.longUpDue(600)); assertTrue(V129.longUpDue(1500))
    }
}
