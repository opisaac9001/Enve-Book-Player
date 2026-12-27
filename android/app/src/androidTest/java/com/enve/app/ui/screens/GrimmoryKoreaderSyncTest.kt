package com.enve.app.ui.screens

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.enve.app.data.sync.KOReaderHubXPointerConverter
import com.enve.app.data.sync.PartialMd5
import com.enve.app.data.sync.md5Hash
import com.enve.app.document.ReaderCachedSource
import com.enve.app.profiles.ProfileRuntimeRegistry
import com.enve.app.profiles.ProfileViewModelFactory
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.viewmodel.SyncCenterViewModel
import com.enve.core.auth.CredentialVault
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.UrlScheme
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

class GrimmoryKoreaderSyncTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun sourceAloneSyncsTheReadersCopyAndAnIdenticalHubDoesNotDuplicateIt() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profiles = ProfileRuntimeRegistry(context)
        val id = UUID.randomUUID().toString()
        val component = profiles.open(id)
        val factory = ProfileViewModelFactory(component)
        val locations = component.storageLocations()
        try {
            MockWebServer().use { server ->
                val url = server.url("/grimmory").toString()
                val first = ProviderConnection("first", BookSource.GRIMMORY, "First", url, "a", urlScheme = UrlScheme.HTTP)
                val second = first.copy(id = "second", name = "Second", username = "b")
                component.connections().upsert(first)
                component.connections().upsert(second)
                component.serverSync().setEnabled(true)
                val vm = factory.create(SyncCenterViewModel::class.java)
                compose.setContent {
                    EnveTheme(dynamicBackgroundEnabled = false) {
                        SyncCenterScreen(
                            vm.state.collectAsState().value, {}, {}, {}, {},
                            vm::setKoreaderUsername, vm::setKoreaderPassword, vm::saveKoreaderCredentials,
                            vm::selectKoreaderSource, vm::clearKoreaderCredentials, {}, {}, {},
                        )
                    }
                }
                compose.waitUntil(5000) { vm.state.value.koreaderSourceId != null }
                compose.onNode(hasText("Second") and hasClickAction()).performScrollTo().performClick()
                val password = " ${UUID.randomUUID()} "
                val fields = compose.onAllNodes(hasSetTextAction())
                fields[0].performScrollTo().performTextReplacement("reader")
                fields[1].performScrollTo().performTextReplacement(password)
                server.enqueue(MockResponse().setResponseCode(204))
                compose.onNodeWithText("Verify and save").performScrollTo().performClick()
                compose.waitUntil(5000) { vm.state.value.koreaderTestResult != null }
                val auth = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS))
                check(auth.path == "/grimmory/api/koreader/users/auth")
                check(auth.getHeader("x-auth-key") == md5Hash(password))
                val source = component.bookloreKoreaderSink()
                check(source.savedUsername(first.id) == null)
                check(source.savedUsername(second.id) == "reader")
                check(vm.state.value.koreaderPassword.isEmpty())
                server.enqueue(MockResponse().setResponseCode(401))
                check(!source.verifyAndSave(second.id, url, "replacement", "invalid"))
                server.takeRequest(2, TimeUnit.SECONDS)
                check(source.savedUsername(second.id) == "reader")

                val book = Book(id = "42", title = "Test", source = BookSource.GRIMMORY,
                    connectionId = second.id, mediaType = AppMediaType.EBOOK)
                val hub = component.koReaderHubService()
                check(!hub.config.isConfigured)
                val dir = ReaderCachedSource.directory(locations.cacheDirectory, book.source, book.connectionId)
                dir.mkdirs()
                val file = File(dir, "42.75.epub")
                writeBook(file)
                val hash = PartialMd5.compute(file)
                check(hub.resolveEbookFile(book.copy(connectionId = first.id)) == null)
                val pointer = "/body/DocFragment[1]/body/p[1]/text()[1].5"
                repeat(2) { attempt ->
                    val position = pointer.dropLast(1) + (5 + attempt)
                    val locator = checkNotNull(KOReaderHubXPointerConverter.locatorJson(position, 0.25, file))
                    if (attempt == 1) hub.updateConfig("$url/api/koreader/", "reader", password, true)
                    server.enqueue(MockResponse().setResponseCode(204))
                    server.enqueue(MockResponse().setBody(JSONObject().put("document", hash).put("percentage", 0.25)
                        .put("progress", position).put("timestamp", 1750000000L).toString()))
                    hub.pushIfConfigured(book, 0.25f, locator)
                    hub.pushIfConfigured(book, 0.25f, locator)
                    val put = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS))
                    check(put.method == "PUT" && put.path == "/grimmory/api/koreader/syncs/progress")
                    check(put.getHeader("x-auth-key") == md5Hash(password))
                    val body = JSONObject(put.body.readUtf8())
                    check(body.getString("document") == hash && body.getString("progress") == position)
                    check(body.getDouble("percentage") == 0.25)
                    val snapshot = hub.snapshotsFor(book).single()
                    check(snapshot.updatedAt == 1750000000000L && snapshot.percentage == 0.25f)
                    check(!snapshot.epubCfi.isNullOrEmpty() && !snapshot.href.isNullOrEmpty())
                    check(KOReaderHubXPointerConverter.xpointer(checkNotNull(snapshot.locatorJson), file) == position)
                    check(server.takeRequest(2, TimeUnit.SECONDS)?.path == "/grimmory/api/koreader/syncs/progress/$hash")
                    check(server.requestCount == 4 + 2 * attempt)
                }
                hub.clearConfig()
                val locator = checkNotNull(KOReaderHubXPointerConverter.locatorJson(pointer, 0.25, file))
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(MockResponse().setResponseCode(204))
                repeat(2) { hub.pushIfConfigured(book, 0.25f, locator) }
                check(server.requestCount == 8)
                component.serverSync().setEnabled(false)
                hub.pushIfConfigured(book, 0.5f, locator)
                check(hub.snapshotsFor(book).isEmpty() && server.requestCount == 8)
                compose.onNodeWithText("Clear").performScrollTo().performClick()
                check(source.savedUsername(second.id) == null)
            }
        } finally {
            factory.retire()
            profiles.close(id)
            CredentialVault.deleteForProfile(context, id)
            context.deleteSharedPreferences("profile_server_sync_$id")
            locations.filesDirectory.deleteRecursively()
            locations.cacheDirectory.deleteRecursively()
            locations.readerDatabaseFile.parentFile?.deleteRecursively()
        }
    }

    private fun writeBook(file: File) {
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray())
                zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""")
            entry("book.opf", """<package><manifest><item id="one" href="one.xhtml"/></manifest><spine><itemref idref="one"/></spine></package>""")
            entry("one.xhtml", "<html><head/><body><p>Chapter one</p></body></html>")
        }
    }
}
