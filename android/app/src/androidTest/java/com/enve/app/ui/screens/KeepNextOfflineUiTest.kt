package com.enve.app.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.data.NetworkStateProvider
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.viewmodel.DownloadsHubState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeepNextOfflineUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun networkObservationReflectsTheCurrentDownloadPolicyAndCanBeRestarted() = runBlocking {
        val network = NetworkStateProvider(InstrumentationRegistry.getInstrumentation().targetContext)
        for (cellular in listOf(false, true, false)) {
            val allowed = withTimeout(5000) { network.downloadAvailability(cellular).first() }
            assertEquals(network.canDownload(cellular), allowed)
        }
    }

    @Test
    fun ebookOptionFollowsSeriesAutomationWithoutLosingTheChoice() {
        val enabled = mutableStateOf(false)
        val ebooks = mutableStateOf(false)
        compose.setContent {
            EnveTheme(dynamicBackgroundEnabled = false) {
                DownloadsHubScreen(
                    state = DownloadsHubState(),
                    onRefresh = {},
                    onBack = {},
                    keepNextOfflineEnabled = enabled.value,
                    keepNextOfflineEbookCompanions = ebooks.value,
                    onKeepNextOfflineEnabledChange = { enabled.value = it },
                    onKeepNextOfflineEbookCompanionsChange = { ebooks.value = it },
                )
            }
        }
        val automation = compose.onNodeWithContentDescription("Keep next items offline")
        val companions = compose.onNodeWithContentDescription("Include ebooks in keep next offline")
        companions.assertDoesNotExist()
        automation.performClick()
        companions.assertIsOff().performClick().assertIsOn()
        automation.performClick()
        companions.assertDoesNotExist()
        automation.performClick()
        companions.assertIsOn()
    }
}
