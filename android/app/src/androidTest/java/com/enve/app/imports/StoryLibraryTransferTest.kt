package com.enve.app.imports

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.MainActivity
import com.enve.app.cloud.WebStoryImportActivity
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.app.webimport.StorySyncFolder
import com.enve.app.webimport.StoryTransfer
import com.enve.app.webimport.StoryTransferScreen
import com.enve.hearth.design.HearthTheme
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoryLibraryTransferTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun activeProfile() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val coordinator = EntryPointAccessors.fromApplication(
            context, ProfileActivityBinding.DeviceEntryPoint::class.java,
        ).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            withTimeout(20_000) { coordinator.activeRuntime.filterNotNull().first() }
        }
    }

    @Test
    fun storyToolsRemainReachableWithLargeText() {
        val profile = activeProfile()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val transfer = StoryTransfer(profile.component) { false }
                val folder = StorySyncFolder(activity, profile.profileId)
                activity.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                        HearthTheme { StoryTransferScreen(transfer, folder, activity::finish) }
                    }
                }
            }
            for (tool in listOf("Share by QR code", "Manage stories", "Story index", "Notebook", "Sync review")) {
                compose.onNode(hasText(tool) and hasClickAction())
                    .performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            }
        }
    }

    @Test
    fun storyLibraryOpensFromImportScreenWithBackupAndSyncControls() {
        activeProfile()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<WebStoryImportActivity>(WebStoryImportActivity.createIntent(context)).use {
            compose.onNode(hasText("Story library") and hasClickAction()).performScrollTo().performClick()
            compose.waitForIdle()
            for (tool in listOf("Share by QR code", "Manage stories", "Story index", "Notebook", "Sync review")) {
                compose.onNode(hasText(tool) and hasClickAction())
                    .performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
                compose.waitForIdle()
                if (tool == "Share by QR code") {
                    compose.onNodeWithText("Send stories").assertExists()
                    compose.onNodeWithText("Receive stories").assertExists()
                } else {
                    compose.onNodeWithText(tool).assertExists()
                }
                if (tool == "Manage stories") {
                    compose.waitUntil(10_000) { compose.onAllNodesWithText("Archived (", substring = true).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("Archived (", substring = true).performScrollTo().performClick()
                    compose.onNodeWithText("Active (", substring = true).performScrollTo().performClick()
                }
                compose.onNodeWithText("Done").performClick()
                compose.waitForIdle()
            }
            compose.onNodeWithText("Export library").assertExists()
            compose.onNodeWithText("Restore library").assertExists()
            compose.onNodeWithText("Use a dedicated private folder", substring = true).assertExists()
            val connected = compose.onAllNodesWithText("Sync now").fetchSemanticsNodes().isNotEmpty()
            if (!connected) compose.onNodeWithText("Choose sync folder").assertExists()
            compose.onNodeWithText("Done").performClick()
            compose.waitForIdle()
            compose.onNode(hasText("Story library") and hasClickAction()).assertExists()
        }
    }
}
