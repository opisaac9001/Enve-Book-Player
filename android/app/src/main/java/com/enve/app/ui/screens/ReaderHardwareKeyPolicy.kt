package com.enve.app.ui.screens

import android.view.KeyEvent

enum class ReaderPageKeyDirection {
    FORWARD,
    BACKWARD,
}

enum class ReaderPlaceKeyCommand {
    SAVE_PLACE,
    RETURN_TO_PLACE,
    CATCH_UP_TO_AUDIO,
    CONFIRM,
    CANCEL,
}

object ReaderHardwareKeyPolicy {
    fun shouldTriggerTurn(action: Int, repeatCount: Int): Boolean =
        action == KeyEvent.ACTION_DOWN && repeatCount == 0

    fun placeCommandFor(keyCode: Int, previewPending: Boolean): ReaderPlaceKeyCommand? = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_X -> ReaderPlaceKeyCommand.SAVE_PLACE
        KeyEvent.KEYCODE_BUTTON_SELECT -> ReaderPlaceKeyCommand.RETURN_TO_PLACE
        KeyEvent.KEYCODE_BUTTON_THUMBR -> ReaderPlaceKeyCommand.CATCH_UP_TO_AUDIO
        KeyEvent.KEYCODE_BUTTON_A -> if (previewPending) ReaderPlaceKeyCommand.CONFIRM else null
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE -> if (previewPending) ReaderPlaceKeyCommand.CANCEL else null
        else -> null
    }

    fun directionFor(
        keyCode: Int,
        volumeButtonNavigation: Boolean,
        audioActive: Boolean,
        rightToLeft: Boolean = false,
    ): ReaderPageKeyDirection? {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_R2 -> return if (rightToLeft) ReaderPageKeyDirection.BACKWARD else ReaderPageKeyDirection.FORWARD

            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_L2 -> return if (rightToLeft) ReaderPageKeyDirection.FORWARD else ReaderPageKeyDirection.BACKWARD

            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_BUTTON_Z,
            KeyEvent.KEYCODE_F2 -> return ReaderPageKeyDirection.FORWARD

            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_F1 -> return ReaderPageKeyDirection.BACKWARD

            KeyEvent.KEYCODE_MEDIA_NEXT -> if (!audioActive) return ReaderPageKeyDirection.FORWARD
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (!audioActive) return ReaderPageKeyDirection.BACKWARD
        }

        if (!volumeButtonNavigation || audioActive) return null
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> ReaderPageKeyDirection.FORWARD
            KeyEvent.KEYCODE_VOLUME_UP -> ReaderPageKeyDirection.BACKWARD
            else -> null
        }
    }
}
