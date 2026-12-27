package com.enve.app.ui.screens.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.enve.app.data.reader.ReaderChromeSettings
import com.enve.app.data.reader.ReaderDockAction
import com.enve.app.data.reader.ReaderDockAlignment
import com.enve.hearth.design.HearthTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReaderDockTest {
    @get:Rule val compose = createComposeRule()

    @Test fun readingControlsFitOnPhone() = verifyDock(355, 1f, ReaderDockAlignment.CENTER, speaking = false)

    @Test fun playbackControlsFitOnPhone() = verifyDock(355, 1f, ReaderDockAlignment.CENTER, speaking = true)

    @Test fun largeLabelsFitOnNarrowScreen() = verifyDock(264, 1.6f, ReaderDockAlignment.RIGHT, speaking = false)

    private fun verifyDock(width: Int, scale: Float, alignment: ReaderDockAlignment, speaking: Boolean) {
        val settings = ReaderChromeSettings(dockAlignment = alignment)
        val actions = settings.dockOrder(ReaderDockAction.entries).filterNot { speaking && it == ReaderDockAction.READ_ALOUD }
        compose.setContent {
            HearthTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Box(Modifier.width(width.dp)) {
                        ReaderDock(actions, alignment, readAlongSupported = false, onAction = {}, alternatives = { emptyList() })
                    }
                }
            }
        }
        for (action in actions) {
            val label = if (action == ReaderDockAction.READ_ALOUD) "Read back" else action.label
            compose.onNodeWithContentDescription(label)
                .assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            compose.onNodeWithContentDescription(label, useUnmergedTree = true)
                .assertWidthIsEqualTo(24.dp).assertHeightIsEqualTo(24.dp)
            compose.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { layout ->
                    val results = mutableListOf<TextLayoutResult>()
                    layout(results)
                    val text = results.single()
                    assertEquals(label, label.length, text.getLineEnd(0, visibleEnd = true))
                    assertTrue(label, text.getLineRight(0) <= text.size.width)
                }
        }
    }
}
