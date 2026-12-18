package com.enve.app.ui.screens

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.local.ReaderDatabase
import com.enve.app.data.repository.VocabRepository
import com.enve.app.viewmodel.VocabViewModel
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.VocabEntry
import com.enve.hearth.design.HearthTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class VocabularyReviewTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, ReaderDatabase::class.java).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File(context.cacheDir, "vocab-${System.nanoTime()}.preferences_pb")

    @After
    fun close() {
        scope.cancel()
        db.close()
        file.delete()
    }

    @Test
    fun sentencePromptAndRetryKeepTheFirstGrade() {
        val store = PreferenceDataStoreFactory.create(scope = scope) { file }
        val prefs = PreferencesManager(store, CredentialVault.forProfile(context, "vocab-review-test"), scope)
        val repo = VocabRepository(db.vocabEntryDao())
        val practice = com.enve.core.data.local.VocabPracticeStore(store)
        val vm = VocabViewModel(repo, prefs, practice)
        runBlocking {
            prefs.setVocabShowSentenceFirst(true)
            repo.save(VocabEntry("one", "book", "ebb", "We watched the ebb of the tide.", definitionSnapshot = "A retreat"))
        }
        compose.setContent { HearthTheme { VocabStudyScreen(onBack = {}, viewModel = vm) } }
        compose.waitUntil(10000) { vm.session.value.current != null }
        compose.onNodeWithText("ebb").assertDoesNotExist()
        compose.onNodeWithText("We watched the ____ of the tide.", substring = true).performClick()
        compose.onNodeWithText("A retreat", substring = true).assertExists()
        compose.onNodeWithText("Again").performClick()
        compose.waitUntil(10000) { vm.session.value.finished }
        val graded = runBlocking { repo.getAll().single() }
        assertFalse(runBlocking { repo.updateDefinition(graded.id, "Late result", onlyIfMissing = true) })
        assertNotNull(graded.firstReviewedAt)
        assertEquals(1, graded.studyBox)
        assertFalse(runBlocking {
            repo.review(graded.copy(lastReviewedAt = null), com.enve.core.data.vocab.LeitnerScheduler.Action.MASTERED)
        })
        compose.onNodeWithText("Practice 1 missed word").performClick()
        compose.onNodeWithText("We watched the ____ of the tide.", substring = true).performClick()
        compose.onNodeWithText("Finish practice").performClick()
        compose.waitUntil(5000) { vm.session.value.finished }
        compose.onNodeWithText("Practice complete").assertExists()
        assertEquals(1, runBlocking { practice.dailyCount.first().attempts })
        assertEquals(graded, runBlocking { repo.getAll().single() })
    }
}
