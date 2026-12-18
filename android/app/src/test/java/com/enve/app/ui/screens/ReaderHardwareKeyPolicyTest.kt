package com.enve.app.ui.screens

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderHardwareKeyPolicyTest {
    @Test
    fun pageTurnOnlyFiresForInitialKeyDown() {
        assertEquals(true, ReaderHardwareKeyPolicy.shouldTriggerTurn(KeyEvent.ACTION_DOWN, 0))
        assertEquals(false, ReaderHardwareKeyPolicy.shouldTriggerTurn(KeyEvent.ACTION_DOWN, 1))
        assertEquals(false, ReaderHardwareKeyPolicy.shouldTriggerTurn(KeyEvent.ACTION_UP, 0))
    }

    @Test
    fun standardDevicesUseBluetoothKeyboardPageKeys() {
        assertEquals(
            ReaderPageKeyDirection.FORWARD,
            ReaderHardwareKeyPolicy.directionFor(
                keyCode = KeyEvent.KEYCODE_PAGE_DOWN,
                volumeButtonNavigation = false,
                audioActive = true,
            ),
        )

        assertEquals(
            ReaderPageKeyDirection.BACKWARD,
            ReaderHardwareKeyPolicy.directionFor(
                keyCode = KeyEvent.KEYCODE_DPAD_LEFT,
                volumeButtonNavigation = false,
                audioActive = true,
            ),
        )
    }

    @Test
    fun rtlReversesDirectionalKeysOnly() {
        fun direction(key: Int) = ReaderHardwareKeyPolicy.directionFor(
            key, volumeButtonNavigation = true, audioActive = false, rightToLeft = true,
        )
        assertEquals(ReaderPageKeyDirection.FORWARD, direction(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(ReaderPageKeyDirection.BACKWARD, direction(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(ReaderPageKeyDirection.FORWARD, direction(KeyEvent.KEYCODE_BUTTON_L1))
        assertEquals(ReaderPageKeyDirection.BACKWARD, direction(KeyEvent.KEYCODE_BUTTON_R2))
        assertEquals(ReaderPageKeyDirection.FORWARD, direction(KeyEvent.KEYCODE_PAGE_DOWN))
        assertEquals(ReaderPageKeyDirection.FORWARD, direction(KeyEvent.KEYCODE_VOLUME_DOWN))
    }

    @Test
    fun volumeKeysRequireOptInAndIdleAudio() {
        assertEquals(
            ReaderPageKeyDirection.FORWARD,
            ReaderHardwareKeyPolicy.directionFor(
                keyCode = KeyEvent.KEYCODE_VOLUME_DOWN,
                volumeButtonNavigation = true,
                audioActive = false,
            ),
        )

        assertEquals(
            ReaderPageKeyDirection.BACKWARD,
            ReaderHardwareKeyPolicy.directionFor(
                keyCode = KeyEvent.KEYCODE_VOLUME_UP,
                volumeButtonNavigation = true,
                audioActive = false,
            ),
        )

        assertNull(
            ReaderHardwareKeyPolicy.directionFor(
                keyCode = KeyEvent.KEYCODE_VOLUME_UP,
                volumeButtonNavigation = true,
                audioActive = true,
            ),
        )

        assertNull(
            ReaderHardwareKeyPolicy.directionFor(
                keyCode = KeyEvent.KEYCODE_VOLUME_UP,
                volumeButtonNavigation = false,
                audioActive = false,
            ),
        )
    }

    @Test
    fun gamepadPlaceButtonsMapToPlaceCommands() {
        assertEquals(ReaderPlaceKeyCommand.SAVE_PLACE, ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_BUTTON_X, false))
        assertEquals(ReaderPlaceKeyCommand.RETURN_TO_PLACE, ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_BUTTON_SELECT, false))
        assertEquals(ReaderPlaceKeyCommand.CATCH_UP_TO_AUDIO, ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_BUTTON_THUMBR, true))
        assertNull(ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_PAGE_DOWN, false))
    }

    @Test
    fun confirmAndCancelOnlyClaimButtonsWhileAPreviewIsShown() {
        assertNull(ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_BUTTON_A, false))
        assertNull(ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_BUTTON_B, false))
        assertNull(ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_ESCAPE, false))
        assertEquals(ReaderPlaceKeyCommand.CONFIRM, ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_BUTTON_A, true))
        assertEquals(ReaderPlaceKeyCommand.CANCEL, ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_BUTTON_B, true))
        assertEquals(ReaderPlaceKeyCommand.CANCEL, ReaderHardwareKeyPolicy.placeCommandFor(KeyEvent.KEYCODE_ESCAPE, true))
    }

    @Test
    fun mediaKeysDoNotStealActiveAudioControls() {
        assertEquals(
            ReaderPageKeyDirection.FORWARD,
            ReaderHardwareKeyPolicy.directionFor(
                keyCode = KeyEvent.KEYCODE_MEDIA_NEXT,
                volumeButtonNavigation = false,
                audioActive = false,
            ),
        )

        assertNull(
            ReaderHardwareKeyPolicy.directionFor(
                keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                volumeButtonNavigation = false,
                audioActive = true,
            ),
        )
    }
}
