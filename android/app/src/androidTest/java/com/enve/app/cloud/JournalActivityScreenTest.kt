package com.enve.app.cloud

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollToIndex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.core.data.local.ReadingGoalStore
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import com.enve.engine.annotations.AnnotationsFacade
import com.enve.engine.library.LibraryFacade
import com.enve.engine.prefs.PreferencesFacade
import com.enve.engine.servertools.ServerToolsFacade
import com.enve.hearth.design.HearthTheme
import com.enve.hearth.journal.HearthJournalScreen
import com.enve.hearth.journal.HearthJournalViewModel
import com.enve.hearth.journal.JournalPassageViewModel
import com.enve.hearth.journal.ReadingGoalViewModel
import com.enve.hearth.shell.LocalProfileViewModelFactory
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JournalActivityScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun olderActivityCanBeOpenedAndFilteredToOneDay() {
        compose.activityRule.scenario.onActivity { activity ->
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
        }
        val day = LocalDate.now().minusYears(2).minusDays(1)
        val earlier = day.minusDays(1)
        val reading = Book(id = "activity-reading", title = "A summer atlas", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK)
        val listening = Book(id = "activity-listening", title = "A winter passage", source = BookSource.LOCAL, mediaType = AppMediaType.AUDIOBOOK)
        val history = listOf(session("a", day, reading, 1), session("b", earlier, listening, 1), session("c", earlier, listening, 2))
        val library = fake<LibraryFacade> { method ->
            when (method) {
                "getAllBooks" -> flowOf(listOf(reading, listening))
                "getHistorySessions" -> flowOf(history)
                else -> error(method)
            }
        }
        val tools = fake<ServerToolsFacade> { method ->
            check(method == "getTargets")
            flowOf(emptyList<Nothing>())
        }
        val prefs = fake<PreferencesFacade> { method ->
            check(method == "getReadingEnabled")
            flowOf(false)
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T = modelClass.cast(
                when (modelClass) {
                    HearthJournalViewModel::class.java -> HearthJournalViewModel(library, tools)
                    ReadingGoalViewModel::class.java -> ReadingGoalViewModel(library, prefs, ReadingGoalStore(context))
                    JournalPassageViewModel::class.java -> JournalPassageViewModel(
                        library,
                        fake<AnnotationsFacade> { method -> error(method) },
                        ReadingGoalStore(context),
                    )
                    else -> error(modelClass.name)
                },
            )!!
        }
        compose.setContent {
            CompositionLocalProvider(LocalProfileViewModelFactory provides factory) {
                HearthTheme {
                    HearthJournalScreen(
                        onSelectBook = {}, onOpenCompletions = {}, onOpenInsights = {},
                        onOpenVocabulary = {}, onOpenRecaps = {}, onOpenStatsHub = {}, onOpenSleep = {},
                    )
                }
            }
        }
        val openActivity = hasText("Activity by day")
        compose.waitUntil(10_000) { compose.onAllNodes(openActivity).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(openActivity).performClick()
        val summary = hasText(reading.title)
        val activity = compose.onNodeWithTag("journal-activity")
        activity.performScrollToNode(summary)
        compose.onNode(summary).assertIsDisplayed()

        activity.performScrollToIndex(0)
        if (earlier.month != day.month) {
            compose.onNodeWithContentDescription("Previous month").performClick()
        } else {
            val label = earlier.format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.getDefault()))
            compose.onNodeWithContentDescription("$label, has activity").performClick()
        }
        activity.performScrollToNode(hasText(listening.title))
        compose.onNodeWithText(reading.title).assertDoesNotExist()
        compose.onNodeWithText(listening.title).performClick()
        val listeningSession = hasText(" · Listening", substring = true)
        activity.performScrollToNode(listeningSession)
        compose.onAllNodes(listeningSession)[0].assertIsDisplayed()
    }

    private fun session(id: String, day: LocalDate, book: Book, hour: Int): HistorySession {
        val end = day.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return HistorySession(
            id, book.id, book.uniqueKey, source = book.source, mediaType = book.mediaType,
            startTimeMs = end - 120_000L, endTimeMs = end, activeDurationSeconds = 120L,
        )
    }

    private inline fun <reified T> fake(crossinline valueFor: (String) -> Any): T =
        T::class.java.cast(Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            valueFor(method.name)
        })!!
}
