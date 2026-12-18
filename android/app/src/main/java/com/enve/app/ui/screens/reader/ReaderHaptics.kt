package com.enve.app.ui.screens.reader

import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

internal class ReaderHaptics(private val view: View) {
    private var lastLimitedAt = 0L

    fun tick() {
        view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK,
        )
    }

    fun confirm() {
        view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY,
        )
    }

    fun chapter() {
        limited(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun bookmark() {
        limited(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.LONG_PRESS)
    }

    private fun limited(feedback: Int) {
        val now = SystemClock.uptimeMillis()
        if (now - lastLimitedAt < LIMITED_FEEDBACK_GAP_MS) return
        lastLimitedAt = now
        view.performHapticFeedback(feedback)
    }
}

private const val LIMITED_FEEDBACK_GAP_MS = 60L

@Composable
internal fun rememberReaderHaptics(): ReaderHaptics {
    val view = LocalView.current
    return remember(view) { ReaderHaptics(view) }
}
