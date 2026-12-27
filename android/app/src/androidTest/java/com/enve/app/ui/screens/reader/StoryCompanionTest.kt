package com.enve.app.ui.screens.reader

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.librarian.StorySnapshot
import com.enve.hearth.design.HearthTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoryCompanionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun opensEncyclopediaFromLastPassage() {
        val text = "Mara met Otto at the store on Monday while buying bread. Otto waved. Mara rescued Otto from the river."
        val story = StorySnapshot(listOf("The river" to text), "The river", "Otto waved.", text)
        compose.setContent { HearthTheme { StoryCompanionSheet(story, null) {} } }
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        compose.onNodeWithText("Where was I?").assertIsDisplayed()
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Explore people, places and terms").performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("Mara")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Mara").performClick()
        compose.onNodeWithText("All entries").assertIsDisplayed()
        compose.onNodeWithText("When they met").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mara met Otto at the store on Monday while buying bread.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mara rescued Otto").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Otto").performScrollTo().performClick()
        compose.onNodeWithText("Otto").assertIsDisplayed()
    }
}
