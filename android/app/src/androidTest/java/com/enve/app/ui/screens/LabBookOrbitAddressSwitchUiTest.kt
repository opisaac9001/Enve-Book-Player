package com.enve.app.ui.screens

import android.content.Context
import android.net.Uri
import android.view.View
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.MainActivity
import com.enve.app.profiles.ProfileSwitchCoordinator
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.core.data.local.FamilyProfileRole
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ServerAddresses
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.reader.ReaderEngineKind
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LabBookOrbitAddressSwitchUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun chooseLibrariesThenSwitchAddressesAndReopenAtTheSamePage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pipe = File(context.filesDir, "bookOrbitAddressLabPipe")
        assumeTrue("Requires the BookOrbit address lab", pipe.exists())
        val config = JSONObject(pipe.bufferedReader().use { it.readLine() })
        val pair = checkNotNull(ServerAddresses.create(config.getString("home"), config.getString("remote")))
        var stage = "profile"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var profiles: ProfileSwitchCoordinator
            scenario.onActivity { profiles = it.profiles }
            compose.waitUntil(30_000) { profiles.activeRuntime.value != null }
            val owner = profiles.activeRuntime.value!!
            val enabled = profiles.state.value.enabled
            val ownerName = profiles.state.value.profiles.first { it.id == owner.profileId }.name
            var profileId: String? = null
            try {
                runBlocking {
                    if (!enabled) profiles.setupOwner(ownerName, null, null)
                    profileId = profiles.addProfile("BookOrbit switch lab", FamilyProfileRole.ADULT).id
                    profiles.switchProfile(profileId)
                }
                compose.waitUntil(30_000) { profiles.activeRuntime.value?.profileId == profileId && !profiles.state.value.switching }
                if (compose.onAllNodesWithText("Maybe later").fetchSemanticsNodes().isNotEmpty()) {
                    compose.onNodeWithText("Maybe later").performClick()
                }
                stage = "connect"
                click("Connect a server")
                click("Set up manually")
                click("BookOrbit")
                compose.onNodeWithText("HTTP", useUnmergedTree = true).performClick()
                val fields = compose.onAllNodes(hasSetTextAction())
                fields[0].performTextReplacement(Uri.parse(pair.home).authority!!)
                fields[1].performTextReplacement(config.getString("username"))
                fields[2].performTextReplacement(config.getString("password"))
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNodeWithText("Connect BookOrbit").performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick) { it() }
                stage = "library picker"
                val component = profiles.activeRuntime.value!!.component
                compose.waitUntil(25_000) { compose.onAllNodesWithText("Choose libraries").fetchSemanticsNodes().isNotEmpty() }
                val connection = component.connections().getConnectionsSync().single { it.source == BookSource.BOOKORBIT }
                check(connection.awaitingLibrarySelection && !connection.catalogEnabled)
                for (name in listOf("Enve Ebooks", "Enve Comics", "Enve Issue 60 Verification")) {
                    click(name)
                }
                compose.onNodeWithTag("onboard-confirm-libraries").performClick()
                compose.waitUntil(10_000) {
                    component.connections().getConnectionsSync().single().selectedLibraryIds == setOf("2", "4")
                }
                runBlocking {
                    check(component.aggregator().getLibraries().getOrThrow().map { it.name }.toSet() ==
                        setOf("Enve Audiobooks", "Enve BookOrbit Regression"))
                    component.serverSync().setEnabled(true)
                    val source = component.connections().getConnectionsSync().single()
                    component.sources().update(source.copy(serverAddresses = pair))
                }
                Log.i("BookOrbitAddresses", "picker loaded five live libraries and imported only the two selected")
                stage = "home reader"
                val repository = component.bookOrbitRepository()
                val (book, audio, listening) = runBlocking {
                    withContext(ConnectionScope.asContextElement(connection.id)) {
                        val ebook = repository.getBook("796", "4").getOrThrow().copy(connectionId = connection.id)
                        val audiobook = repository.getBook("14", "2").getOrThrow().copy(connectionId = connection.id)
                        val position = checkNotNull(repository.fetchAudiobookProgress(audiobook).getOrThrow()?.positionMs)
                        Triple(ebook, audiobook, position)
                    }
                }
                fun reader() = EbookReaderActivity.createIntent(
                    context, book.id, book.source, connection.id, book.title, book.author.orEmpty(),
                    "KEPUB", null, 0f, readerEngine = ReaderEngineKind.FOLIATE,
                )
                val checkpoint = ActivityScenario.launch<EbookReaderActivity>(reader()).use { reading ->
                    val vm = awaitReader(reading)
                    val initial = vm.currentReadingProgress()
                    val target = if (initial > 0.27 && initial < 0.39) 0.54f else 0.31f
                    reading.onActivity { vm.seekToProgress(target) }
                    compose.waitUntil(15_000) { kotlin.math.abs(vm.currentReadingProgress() - target) < 0.04 }
                    val before = vm.currentReadingProgress()
                    reading.onActivity { activity ->
                        val page = activity.findViewById<View>(com.enve.app.R.id.epub_container)
                        val actions = page.createAccessibilityNodeInfo().actionList.associate { it.label?.toString() to it.id }
                        check("Previous page" in actions && "Show reader controls" in actions)
                        check(page.performAccessibilityAction(checkNotNull(actions["Next page"]), null))
                    }
                    compose.waitUntil(10_000) { vm.currentReadingProgress() > before }
                    vm.currentReadingProgress().toFloat()
                }
                stage = "home server checkpoint"
                runBlocking {
                    withTimeout(20_000) {
                        withContext(ConnectionScope.asContextElement(connection.id)) {
                            while (true) {
                                val progress = repository.fetchEbookProgress(book).getOrNull()
                                if (progress != null && kotlin.math.abs(progress.percentage - checkpoint) < 0.012f &&
                                    progress.locatorJson != null) break
                                delay(400)
                            }
                        }
                    }
                    val live = component.connections().getConnectionsSync().single()
                    component.sources().update(live.copy(serverUrl = pair.remote))
                    val away = component.connections().getConnectionsSync().single()
                    check(away.id == connection.id && away.selectedLibraryIds == setOf("2", "4"))
                    withContext(ConnectionScope.asContextElement(away.id)) {
                        val progress = checkNotNull(repository.fetchEbookProgress(book).getOrThrow())
                        check(kotlin.math.abs(progress.percentage - checkpoint) < 0.012f && progress.locatorJson != null)
                        check(repository.fetchAudiobookProgress(audio).getOrThrow()?.positionMs == listening)
                    }
                }
                stage = "away reader"
                ActivityScenario.launch<EbookReaderActivity>(reader()).use { reading ->
                    val vm = awaitReader(reading)
                    check(kotlin.math.abs(vm.currentReadingProgress() - checkpoint) < 0.015)
                }
                Log.i("BookOrbitAddresses", "real EPUB reopened at the saved passage through the remote address; accessibility page action advanced and synced")
                stage = "back at home"
                runBlocking {
                    val away = component.connections().getConnectionsSync().single()
                    component.sources().update(away.copy(serverUrl = pair.home))
                    withContext(ConnectionScope.asContextElement(away.id)) {
                        check(repository.getBook("14", "2").getOrThrow().title.contains("Alice"))
                        check(kotlin.math.abs(checkNotNull(repository.fetchEbookProgress(book).getOrThrow()).percentage - checkpoint) < 0.012f)
                    }
                }
                Log.i("BookOrbitAddresses", "ebook and audiobook checkpoints matched across both addresses")
            } catch (error: Throwable) {
                Log.i("BookOrbitAddresses", "failed stage=$stage type=${error.javaClass.simpleName}")
                throw AssertionError("Lab failed at $stage", error)
            } finally {
                runBlocking {
                    profiles.switchProfile(owner.profileId)
                    profileId?.let { profiles.removeProfile(it) }
                    if (!enabled) profiles.disableProfiles()
                }
            }
        }
    }

    private fun click(label: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun awaitReader(scenario: ActivityScenario<EbookReaderActivity>): ReaderViewModel {
        lateinit var vm: ReaderViewModel
        scenario.onActivity { vm = ViewModelProvider(it)[ReaderViewModel::class.java] }
        compose.waitUntil(30_000) { vm.state.value.tocEntries.isNotEmpty() && vm.openRestoreSettled }
        return vm
    }
}
