package com.enve.app.webimport

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import com.enve.app.cloud.completedFileImporter
import com.enve.app.viewmodel.ReaderLibrarySearch
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.reader.search.EbookSavedPlace
import java.time.Instant
import okhttp3.HttpUrl.Companion.toHttpUrl
import com.enve.app.data.local.ProfileSwitchLifetimeTest.SwitchTestContext
import com.enve.app.profiles.ProfileRuntimeRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoryRoundTripTest {
    @Test
    fun searchSurvivesChangingBooksOnlyWithinTheActiveProfile() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        WorkManager.getInstance(base)
        val context = SwitchTestContext(base)
        val runtimes = ProfileRuntimeRegistry(context)
        val profile = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        try {
            val first = runtimes.open(profile)
            val second = runtimes.open(other)
            val search = ReaderLibrarySearch(this, first.librarySearchService(), first.readerSearchPreferences())
            search.updateQuery("willow")
            search.updateHideUnread(true)
            search.rememberScroll(6, 34)
            search.rememberOpenedHit("book|ch2", switchingBooks = true)
            search.close()
            val unrelated = ReaderLibrarySearch(this, second.librarySearchService(), second.readerSearchPreferences())
            assertTrue(unrelated.state.value.query.isEmpty())
            val reopened = ReaderLibrarySearch(this, first.librarySearchService(), first.readerSearchPreferences())
            assertEquals(search.state.value, reopened.state.value)
        } finally {
            runtimes.close(other)
            runtimes.close(profile)
            context.clear()
        }
    }

    @Test
    fun editedStoryRetainsReaderDataAcrossDevices() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        WorkManager.getInstance(base)
        val context = SwitchTestContext(base)
        val runtimes = ProfileRuntimeRegistry(context)
        val profile = UUID.randomUUID().toString()
        try {
            val component = runtimes.open(profile)
            val transfer = StoryTransfer(component) { false }
            val prefs = base.getSharedPreferences("story_folder_sync_$profile", Context.MODE_PRIVATE)
            try {
                prefs.edit().putString("folder", "content://com.enve.unavailable/tree/fixture").apply()
                val missing = StorySyncFolder(base, profile)
                assertTrue(runCatching { missing.sync(transfer) }.isFailure)
                val reopened = StorySyncFolder(base, profile)
                assertTrue(reopened.status.first().pending)
                reopened.disconnect()
                assertTrue(!reopened.status.first().pending)
            } finally {
                prefs.edit().clear().apply()
            }
            val exchange = File(base.cacheDir, "story-transfer-test")
            val input = File(exchange, "ios.json")
            val data = if (input.isFile) input.readBytes() else {
                val library = StoryArchiveCodec.decode(fixture.toByteArray())
                StoryArchiveCodec.encode(library.copy(books = library.books.map { book ->
                    val position = book.marks.single { it.kind == "progress" }
                    val id = StoryArchiveCodec.stableID("recent:" + position.modified + ":" + position.chapter)
                    book.copy(recentPlaces = listOf(position.copy(id = id, kind = "recent", title = "Two")))
                }))
            }
            if (input.isFile) {
                val state = File(exchange, "ios-state.json").readBytes()
                val received = StoryCheckpoint.restore(state, data)
                transfer.sync(listOf(received))
                assertTrue("royalroad:42" in transfer.archivedIDs())
            }
            transfer.restore(data)
            transfer.restore(data)
            val exported = transfer.export()
            val initial = StoryArchiveCodec.decode(exported)
            if (input.isFile) {
                assertEquals(3, initial.books.size)
                assertEquals(1, initial.rules.size)
                val still = initial.books.single { it.id == "still:fox" }
                assertEquals(1, still.rules.size)
                assertEquals(2, still.marks.size)
            }
            val serial = initial.books.single { it.id == "royalroad:42" }
            assertEquals(4, serial.marks.size)
            assertEquals("202", serial.recentPlaces.single().chapter)
            val order = serial.chapters.reversed().toMutableList()
            order[0] = order[0].copy(text = "At sunset. " + order[0].text)
            order.add(1, StorySection("303", "Middle", "A new chapter.", "https://www.royalroad.com/fiction/42/lantern/chapter/303/middle", false))
            val changed = serial.copy(chapters = order, modified = serial.modified + 500,
                marks = emptyList(), recentPlaces = emptyList(), follow = serial.follow?.copy(unread = listOf("303")))
            val peer = StoryArchiveCodec.encode(initial.copy(device = "author", books = listOf(changed)))
            val first = transfer.sync(listOf(exported, peer))
            transfer.sync(listOf(first, peer))
            val out = transfer.export()
            val restored = StoryArchiveCodec.decode(out).books.single { it.id == serial.id }
            assertEquals(listOf("202", "303", "101"), restored.chapters.map { it.id })
            assertEquals(listOf("303"), restored.follow?.unread)
            val place = restored.recentPlaces.single()
            assertEquals("202", place.chapter)
            assertEquals("the willow bridge", place.quote)
            assertTrue(place.fraction > 0.25 && place.percent < 0.25)
            assertEquals(serial.recentPlaces.single().modified, place.modified)
            assertEquals(4, restored.marks.size)
            assertTrue(restored.marks.all { it.chapter == "202" && it.quote == "the willow bridge" })
            assertEquals("Kept across devices", restored.marks.single { it.kind == "note" }.note)
            assertEquals("Go back", restored.marks.single { it.kind == "bookmark" }.note)
            assertTrue(restored.marks.single { it.kind == "progress" }.fraction > 0.25)
            assertTrue(restored.marks.all { it.percent < 0.25 })
            assertTrue(restored.marks.any { it.kind == "highlight" })
            transfer.setArchived(true, serial.id)
            val synced = transfer.sync(listOf(out))
            val checkpoint = checkNotNull(StoryCheckpoint.make(synced, out))
            assertTrue(!checkpoint.decodeToString().contains("\"chapters\""))
            assertTrue(StoryCheckpoint.make(out, exported) == null)
            assertTrue(runCatching { StoryCheckpoint.restore(checkpoint, exported) }.isFailure)
            val restoredState = StoryArchiveCodec.decode(StoryCheckpoint.restore(checkpoint, out))
            assertEquals(true, restoredState.shelf[serial.id]?.archived)
            assertEquals(restored, restoredState.books.single { it.id == serial.id })
            if (exchange.isDirectory) {
                File(exchange, "android.json").writeBytes(out)
                File(exchange, "android-state.json").writeBytes(checkpoint)
            }
            transfer.setArchived(false, serial.id)
            transfer.sync(listOf(synced))
            assertTrue(serial.id !in transfer.archivedIDs())

            val note = restored.marks.single { it.kind == "note" }
            val removed = restored.copy(marks = restored.marks - note)
            val deletion = StoryDeletion(restored.id, note.id, System.currentTimeMillis())
            val remote = initial.copy(device = "peer", books = listOf(removed), deletions = listOf(deletion))
            val published = transfer.sync(listOf(out, StoryArchiveCodec.encode(remote)))
            val after = StoryArchiveCodec.decode(transfer.export()).books.single { it.id == serial.id }
            assertEquals(setOf("progress", "bookmark", "highlight"), after.marks.map { it.kind }.toSet())
            assertEquals(deletion, StoryArchiveCodec.decode(published).deletions.single())
            transfer.recover(transfer.review().removed.single().key)
            val recovered = StoryArchiveCodec.decode(transfer.export()).books.single { it.id == serial.id }
            assertEquals(note.note, recovered.marks.single { it.id == note.id }.note)
            assertEquals(4, recovered.marks.size)
            val manager = StoryManagementStorage(transfer)
            val edited = StoryVolumes.edited(recovered, "Evening edition", "Enve", null)
            manager.create(listOf(edited))
            val books = manager.library().map { it.story }
            assertEquals(4, books.single { it.id == serial.id }.marks.size)
            val copy = books.single { it.id == edited.id }
            assertEquals("Evening edition", copy.title)
            assertEquals(4, copy.marks.size)
            assertEquals("the willow bridge", copy.recentPlaces.single().quote)
            assertTrue(copy.marks.all { it.quote == "the willow bridge" })
            val buffer = java.io.ByteArrayOutputStream()
            manager.epub(copy, buffer)
            assertEquals("PK", buffer.toByteArray().copyOf(2).decodeToString())

            val different = recovered.copy(chapters = recovered.chapters.map {
                if (it.id == "202") it.copy(text = "Different edition. " + it.text) else it
            })
            val conflict = StoryArchiveCodec.encode(initial.copy(device = "offline", books = listOf(different)))
            val saved = transfer.sync(listOf(conflict))
            transfer.sync(listOf(saved, conflict))
            val versions = StoryArchiveCodec.decode(transfer.export()).books
            val other = versions.single { it.title.startsWith("Recovered · ") }
            assertTrue(other.chapters.first().text.startsWith("Different edition."))
            assertEquals(recovered.marks.map { it.kind }.toSet(), other.marks.map { it.kind }.toSet())
            assertEquals(4, versions.single { it.id == recovered.id }.marks.size)

            val url = "https://example.com/post".toHttpUrl()
            val file = File(component.storageLocations().cacheDirectory, "post.epub")
            file.parentFile!!.mkdirs()
            WebStoryEpubWriter(file, 1_048_576, UUID.randomUUID().toString()).use { writer ->
                writer.addChapter("Lantern", "<p>First paragraph.</p>", "en", url)
                writer.finish(WebStoryMetadata("Lantern", null, null, "en", url), Instant.now())
            }
            val imported = component.completedFileImporter().importFile(file)
            val article = manager.library().single { it.story.title == "Lantern" }.story
            assertEquals(url, WebArticleRefresh.source(article))
            val text = "First paragraph.\n\nAdded paragraph."
            val addition = WebArticleRefresh.compare(article, text) as WebArticleRefresh.Append
            manager.appendArticle(addition)
            val again = manager.library().single { it.story.id == article.id }.story
            assertEquals(2, again.chapters.size)
            assertEquals(url, WebArticleRefresh.source(again))
            assertEquals(WebArticleRefresh.Unchanged, WebArticleRefresh.compare(again, text))
            assertTrue(runCatching { manager.appendArticle(addition) }.isFailure)
            val matches = component.librarySearchService().search(
                "paragraph", false, 3, imported.offlineDownloadKey, EbookSavedPlace(href = "chapter-0002.xhtml", progression = 0.0),
            ).first { it.done }.groups.single { it.book.id == imported.id }
            assertEquals(1, matches.beforeMatches.size)
            assertEquals(1, matches.aheadMatches.size)
        } finally {
            runtimes.close(profile)
            context.clear()
        }
    }

    private val fixture = """{"format":"enve-stories","version":1,"device":"fixture","rules":[],"books":[{"id":"royalroad:42","title":"Lantern keeper","author":"Enve Tests","source":"https://www.royalroad.com/fiction/42/lantern","cover":null,"modified":1730000000000,"rules":[],"follow":{"kind":"royalRoad","url":"https://www.royalroad.com/fiction/42/lantern","feed":null,"automatic":false,"filter":"","unread":["202"]},"chapters":[{"id":"101","title":"One","text":"The first chapter starts at the gate.","local":false,"url":"https://www.royalroad.com/fiction/42/lantern/chapter/101/One"},{"id":"202","title":"Two","text":"Across the willow bridge stood a lantern.","local":false,"url":"https://www.royalroad.com/fiction/42/lantern/chapter/202/Two"}],"marks":[{"kind":"progress","id":"progress","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"","title":"Two","color":"","modified":1730000000000},{"kind":"bookmark","id":"b297bcab-2d71-4317-9375-1dd3f8973510","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"Go back","title":"Two","color":"","modified":1730000000000},{"kind":"highlight","id":"b297bcab-2d71-4317-9375-1dd3f8973511","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"","title":"Two","color":"#FFC107","modified":1730000000000},{"kind":"note","id":"b297bcab-2d71-4317-9375-1dd3f8973512","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"Kept across devices","title":"Two","color":"#FFC107","modified":1730000000000}]}]}"""
}
