package com.enve.app.ui.screens.reader

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.librarian.StoryGuide
import com.enve.app.data.reader.SeriesContinuation
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.hearth.design.HearthTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator

@RunWith(AndroidJUnit4::class)
class ReaderDiscoveryUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun storyGuideOpensTheEarlierPassage() {
        val prior = StoryGuide.Mention("One", "first.xhtml", 0.2, "", "Mara", " left.", "Mara left.")
        val current = prior.copy(chapter = "Two", href = "second.xhtml").locator()
        var opened: Locator? = null
        compose.setContent {
            HearthTheme {
                StoryGuideSheet(current, { StoryGuide("Character", 1, listOf(prior), false) }, { opened = it }, {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Mara left.").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("first.xhtml", opened?.href?.toString()) }
    }

    @Test fun switchingServersAndDownloadingRequireConfirmation() {
        val current = Book("a", "One", source = BookSource.SILO, connectionId = "one", mediaType = AppMediaType.EBOOK)
        val next = current.copy(id = "b", title = "Three", source = BookSource.GRIMMORY, connectionId = "two")
        val plan = SeriesContinuation(current, next, gaps = listOf("2"), needsDownload = true)
        var opened: Book? = null
        compose.setContent { HearthTheme { SeriesContinuationPrompt(plan, { opened = it }, {}) } }
        compose.onNodeWithText("Book 2 is not in your library").assertIsDisplayed()
        compose.onNodeWithText("Downloads before opening").assertIsDisplayed()
        compose.runOnIdle { assertNull(opened) }
        compose.onNodeWithText(plan.continueLabel).performClick()
        compose.runOnIdle { assertEquals(next, opened) }
    }
}
