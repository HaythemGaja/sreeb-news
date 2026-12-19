package com.mizan.sreebnews

import android.view.KeyEvent

/** v1.29 pure helpers: idle exit + long-press Up. */
object V129 {
    const val LONG_UP_MS = 600L
    fun idleExitKey(code: Int): Boolean = code == KeyEvent.KEYCODE_BACK
    fun longUpDue(heldMs: Long): Boolean = heldMs >= LONG_UP_MS
}
