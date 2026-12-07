package com.enve.hearth.shell

import android.view.KeyEvent
import androidx.compose.runtime.staticCompositionLocalOf

class HearthPageKeys {
    private var handler: ((forward: Boolean) -> Unit)? = null

    fun dispatch(keyCode: Int, action: Int, repeatCount: Int): Boolean {
        val forward = when (keyCode) {
            KeyEvent.KEYCODE_PAGE_DOWN -> true
            KeyEvent.KEYCODE_PAGE_UP -> false
            else -> return false
        }
        val target = handler ?: return false
        if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) target(forward)
        return true
    }

    fun attach(target: (forward: Boolean) -> Unit): () -> Unit {
        handler = target
        return { if (handler === target) handler = null }
    }
}

val LocalHearthPageKeys = staticCompositionLocalOf<HearthPageKeys?> { null }

val LocalEinkPageTurnRefresh = staticCompositionLocalOf<() -> Unit> { {} }
