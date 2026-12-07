package com.enve.hearth.shell

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HearthPageKeysTest {
    @Test
    fun pageKeysTurnOnePagePerPress() {
        val keys = HearthPageKeys()
        val turns = mutableListOf<Boolean>()
        keys.attach { turns += it }

        assertTrue(keys.dispatch(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.ACTION_DOWN, 0))
        assertTrue(keys.dispatch(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.ACTION_DOWN, 1))
        assertTrue(keys.dispatch(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.ACTION_UP, 0))
        assertTrue(keys.dispatch(KeyEvent.KEYCODE_PAGE_UP, KeyEvent.ACTION_DOWN, 0))
        assertTrue(keys.dispatch(KeyEvent.KEYCODE_PAGE_UP, KeyEvent.ACTION_UP, 0))

        assertEquals(listOf(true, false), turns)
    }

    @Test
    fun otherKeysAreNeverConsumed() {
        val keys = HearthPageKeys()
        var turns = 0
        keys.attach { turns += 1 }

        listOf(
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_BACK,
        ).forEach { key ->
            assertFalse(keys.dispatch(key, KeyEvent.ACTION_DOWN, 0))
            assertFalse(keys.dispatch(key, KeyEvent.ACTION_UP, 0))
        }

        assertEquals(0, turns)
    }

    @Test
    fun pageKeysPassThroughWhenNoListIsAttached() {
        val keys = HearthPageKeys()
        var turns = 0
        val detach = keys.attach { turns += 1 }
        detach()

        assertFalse(keys.dispatch(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.ACTION_DOWN, 0))
        assertEquals(0, turns)
    }

    @Test
    fun aStaleDetachDoesNotRemoveANewerList() {
        val keys = HearthPageKeys()
        var turns = 0
        val detachOld = keys.attach { }
        keys.attach { turns += 1 }
        detachOld()

        assertTrue(keys.dispatch(KeyEvent.KEYCODE_PAGE_UP, KeyEvent.ACTION_DOWN, 0))
        assertEquals(1, turns)
    }
}
