package com.enve.hearth.shell

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp

internal object HearthShelfPane {
    private val MinWindowWidth = 960.dp
    private val MinWindowHeight = 480.dp
    private val MinShelfWidth = 420.dp
    private val MaxShelfWidth = 560.dp
    private const val SHELF_FRACTION = 0.45f

    fun shelfWidth(windowWidth: Dp, windowHeight: Dp): Dp? =
        if (windowWidth < MinWindowWidth || windowHeight < MinWindowHeight || windowWidth <= windowHeight) {
            null
        } else {
            (windowWidth * SHELF_FRACTION).coerceIn(MinShelfWidth, MaxShelfWidth)
        }
}
