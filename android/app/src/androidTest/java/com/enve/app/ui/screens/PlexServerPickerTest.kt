package com.enve.app.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.enve.app.ui.auth.AuthState
import com.enve.app.ui.auth.PlexServerChoice
import com.enve.core.data.model.BookSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlexServerPickerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun manualRetryStaysWithChosenServerAndChangingServersClearsAddress() {
        val state = mutableStateOf(
            AuthState(
                selectedSource = BookSource.PLEX,
                plexServers = listOf(
                    PlexServerChoice("one", "First", "Your server"),
                    PlexServerChoice("two", "Second", "Shared with you"),
                ),
            ),
        )
        val attempts = mutableListOf<Pair<String, String?>>()
        var cancelled = false
        compose.setContent {
            ServiceLoginScreen(
                source = BookSource.PLEX,
                authState = state.value,
                onConnectPlexServer = { id, address ->
                    attempts.add(id to address)
                    state.value = state.value.copy(selectedPlexServerId = id, error = "Unreachable")
                },
                onCancelPlexOAuth = { cancelled = true },
            )
        }
        compose.onNodeWithText("Choose a Plex server").assertExists()
        assertTrue(attempts.isEmpty())
        compose.onNodeWithText("Second").performScrollTo().performClick()
        val address = "https://books.invalid/plex"
        compose.onNode(hasSetTextAction()).performTextReplacement(address)
        compose.onNodeWithText("Connect to this address").performScrollTo().performClick()
        compose.onNodeWithText("First").performScrollTo().performClick()
        compose.onNodeWithText(address).assertDoesNotExist()
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(cancelled)
            assertEquals(listOf("two" to null, "two" to address, "one" to null), attempts)
        }
    }
}
