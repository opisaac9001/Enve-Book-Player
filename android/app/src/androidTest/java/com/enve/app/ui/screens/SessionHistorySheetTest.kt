package com.enve.app.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import com.enve.app.MainActivity
import com.enve.engine.sessionhistory.ServerHistoryStatus
import com.enve.engine.sessionhistory.SessionHistory
import com.enve.engine.sessionhistory.SessionHistoryEntry
import com.enve.engine.sessionhistory.SessionHistoryFacade
import com.enve.engine.sessionhistory.SessionHistoryKind
import com.enve.hearth.design.HearthTheme
import com.enve.hearth.player.history.PlayerSessionHistorySheet
import com.enve.hearth.player.history.SessionHistoryViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SessionHistorySheetTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun canReturnToEitherEndOfASessionAndLocalPositions() {
        val session = SessionHistoryEntry("session", "book", SessionHistoryKind.SERVER_SESSION,
            positionMs = 95_000, recordedAtMs = 1_000, sessionStartMs = 300_000, device = "Tablet")
        val pause = session.copy(id = "pause", kind = SessionHistoryKind.PAUSE, sessionStartMs = null)
        val jumps = mutableListOf<SessionHistoryEntry>()
        val facade = object : SessionHistoryFacade {
            override val history = MutableStateFlow(SessionHistory("book", listOf(session, pause), ServerHistoryStatus.LOADED))
            override fun refreshServerSessions() = Unit
            override fun jumpTo(entry: SessionHistoryEntry) = jumps.add(entry)
        }
        val vm = SessionHistoryViewModel(facade)
        var dismissed = 0
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    HearthTheme { Column { PlayerSessionHistorySheet({ dismissed++ }, vm) } }
                }
            }
            compose.onNodeWithText("Session start").performClick()
            compose.onNodeWithText("Session end").performClick()
            compose.onNodeWithText("Paused").performClick()
            assertEquals(listOf(session.copy(positionMs = 300_000), session, pause), jumps)
            assertEquals(3, dismissed)
            facade.history.value = SessionHistory("book", listOf(session.copy(sessionStartMs = 94_000)))
            compose.onNodeWithText("Session start").assertDoesNotExist()
            compose.onNodeWithText("Audiobookshelf session").performClick()
            assertEquals(95_000L, jumps.last().positionMs)
        }
    }
}
