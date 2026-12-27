package com.enve.app.ui.screens

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.packs.ReadingPacks
import com.enve.app.ui.screens.reader.BilingualSession
import com.enve.app.ui.screens.reader.LanguagePacks
import com.enve.hearth.design.HearthTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BilingualSessionTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.cacheDir, "bilingual-" + System.nanoTime() + ".preferences_pb")
    private val store = PreferenceDataStoreFactory.create(scope = scope) { file }
    private val session = BilingualSession(context, store)

    @After
    fun close() {
        scope.cancel()
        file.delete()
    }

    @Test
    fun usesBookLanguageOrIdentifiesOriginalOnDevice() = runBlocking {
        assertEquals("es", session.detectSource("es-MX", listOf("Text")))
        val sample = listOf("Les enfants regardent les bateaux partir au loin sur la mer bleue.")
        assertEquals("fr", session.detectSource(null, sample))
        session.rememberTarget("de")
        assertEquals("de", BilingualSession(context, store).preferredTarget())
        assertTrue("en" in session.installed())
    }

    @Test
    fun packSearchShowsBuiltInLanguageWithoutDeleteAction() {
        val english = session.languages.single { it.code == "en" }
        compose.setContent { HearthTheme { LanguagePacks(session, close = {}) } }
        compose.onNodeWithContentDescription("Search languages").performTextInput(english.name)
        compose.waitUntil(10000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("Built in")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Remove").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear search").performClick()
    }

    @Test
    fun wordFrequenciesAreAvailableForEachSupportedBookLanguage() = runBlocking {
        val samples = mapOf("en" to "the", "es" to "el", "fr" to "le", "de" to "der", "sv" to "och", "fi" to "ja")
        for ((language, word) in samples) {
            val lexicon = ReadingPacks.lexicon(context, language)
            assertTrue(language, (lexicon.zipf(word) ?: 0.0) > 4.0)
        }
        assertEquals(null, ReadingPacks.lexicon(context, "und").zipf("the"))
    }

    @Test
    fun installedSpanishWorksAfterRestart() = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("spanishPack")
        assumeTrue(phase == "prepare" || phase == "offline")
        if (phase == "prepare") withTimeout(180_000) { session.download("es", wifiOnly = true) }
        assertTrue("es" in session.installed())
        var translated = ""
        session.translate("en", "es", listOf("Thank you.")) { _, result -> translated = result }
        assertTrue(translated, translated.contains("gracias", ignoreCase = true))
    }

    @Test
    fun downloadTranslateAndRemove() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("downloadPacks") == "true")
        val present = "es" in session.installed()
        try {
            withTimeout(120_000) { session.download("es", wifiOnly = true) }
            assertTrue("es" in session.installed())
            val translations = mutableListOf<String>()
            val text = listOf("Good morning.", "Thank you.", "Good morning.")
            session.translate("en", "es", text) { index, value ->
                assertEquals(translations.size, index)
                translations.add(value)
            }
            assertEquals(3, translations.size)
            assertEquals(translations[0], translations[2])
            assertTrue(translations[1].contains("gracias", ignoreCase = true))
        } finally {
            if (!present && "es" in session.installed()) {
                session.remove("es")
                assertFalse("es" in session.installed())
            }
        }
    }
}
