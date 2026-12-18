package com.enve.app.webimport

import com.enve.app.data.fileimport.OpenEbookGuard
import com.enve.core.data.model.BookSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.util.UUID

internal data class StoryStorageItem(
    val story: PortableStory,
    val bookId: String?,
    val bytes: Long,
    val keeper: PortableStory?,
    val reclaimable: Boolean,
    val archived: Boolean,
)

internal class StoryManagementStorage(private val transfer: StoryTransfer) {
    private val component = transfer.component
    private val locations = component.storageLocations()
    private val storage = component.comicStorage()
    private val identities = StoryIdentityStore(File(locations.filesDirectory, "story-transfer/books.json"))
    private val recovery = File(locations.filesDirectory, "story-transfer/previous.json")
    private val workDir = File(locations.cacheDirectory, "story-management")

    suspend fun library(): List<StoryStorageItem> {
        val archive = StoryArchiveCodec.decode(transfer.export())
        val books = identities.all().associate { it.portableId to it.bookId }
        val archived = transfer.archivedIDs()
        val keepers = archive.books.groupBy(StoryVolumes::contentKey).values.filter { it.size > 1 }
            .flatMap { group ->
                val keeper = group.maxWith(compareBy<PortableStory>({ it.marks.size }, { it.follow != null }, { it.modified }))
                group.filter { it.id != keeper.id }.map { it.id to keeper }
            }.toMap()
        return withContext(Dispatchers.IO) {
            archive.books.map { story ->
                val bookId = books[story.id]
                val keeper = keepers[story.id]
                StoryStorageItem(
                    story = story,
                    bookId = bookId,
                    bytes = bookId?.let(storage::getDownloadedFile)?.parentFile?.walkBottomUp()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L,
                    keeper = keeper,
                    reclaimable = bookId != null && keeper != null && StoryVolumes.covers(keeper, story),
                    archived = story.id in archived,
                )
            }.sortedByDescending { it.bytes }
        }
    }

    suspend fun create(stories: List<PortableStory>): String {
        transfer.restore(StoryArchiveCodec.encode(StoryArchive("enve-stories", 1, transfer.device, stories, emptyList())))
        return if (stories.size == 1) "Created ${stories.single().title}. The original was kept."
        else "Created ${stories.size} new books. The originals were kept."
    }

    suspend fun setArchived(archived: Boolean, story: PortableStory): String {
        transfer.setArchived(archived, story.id)
        return if (archived) "Archived ${story.title}. Bring it back any time from Archived."
        else "Moved ${story.title} back to Active."
    }

    suspend fun reclaim(storyId: String): String {
        val item = library().firstOrNull { it.story.id == storyId } ?: error("That story is no longer in this library.")
        val keeper = checkNotNull(item.keeper?.takeIf { item.reclaimable }) {
            "This copy has reading data that isn't in the other copy, so it was kept."
        }
        val bookId = checkNotNull(item.bookId)
        check(!OpenEbookGuard.isOpen(locations, bookId)) { "Close ${item.story.title} before removing it." }
        val book = withContext(Dispatchers.IO) {
            storage.listManifests().firstOrNull { it.id == bookId && it.source == BookSource.LOCAL }
        } ?: error("That copy was already removed.")
        component.library().removeDownload(book)
        return "Removed the duplicate copy. Its reading data is also in ${keeper.title}."
    }

    suspend fun checkArticle(story: PortableStory): WebArticleRefresh {
        val url = checkNotNull(WebArticleRefresh.source(story)) { "${story.title} has no web address to check." }
        val page = WebStoryImporter().previewPage(url)
        return WebArticleRefresh.compare(story, WebArticleRefresh.text(page.page))
    }

    suspend fun appendArticle(plan: WebArticleRefresh.Append): String {
        transfer.replace(plan.story, plan.updated)
        val noun = if (plan.paragraphs == 1) "paragraph" else "paragraphs"
        return "Added ${plan.paragraphs} new $noun to ${plan.story.title} as a new chapter."
    }

    suspend fun recoveryCopy(): ByteArray? = withContext(Dispatchers.IO) {
        recovery.takeIf { it.isFile }?.inputStream()?.use { it.readLimited(StoryArchiveCodec.LIMIT.toLong()) }
    }

    suspend fun recover(data: ByteArray): String = transfer.restore(data)

    suspend fun epub(story: PortableStory, output: OutputStream) = withContext(Dispatchers.IO) {
        check(workDir.isDirectory || workDir.mkdirs())
        val file = File(workDir, "${UUID.randomUUID()}.epub")
        try {
            WebStoryEpubWriter(file, MAX_BOOK_BYTES, StoryBookIds.packageId(story.id) ?: UUID.randomUUID().toString()).use { writer ->
                StoryVolumes.coverImage(story.cover)?.let { (format, bytes) -> writer.addCover(format, bytes.inputStream(), bytes.size.toLong()) }
                story.chapters.forEach { chapter ->
                    writer.addChapter(
                        title = chapter.title.trim(),
                        bodyXhtml = StoryBookText.xhtml(chapter.text),
                        language = LANGUAGE,
                        source = chapter.url?.toHttpUrlOrNull(),
                    )
                }
                val modified = Instant.ofEpochMilli(story.modified.takeIf { it > 0L } ?: System.currentTimeMillis())
                writer.finishDocument(story.title.trim(), story.author.trim().ifEmpty { null }, LANGUAGE, modified)
            }
            file.inputStream().use { it.copyTo(output) }
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val LANGUAGE = "und"
        const val MAX_BOOK_BYTES = 512L * 1024 * 1024
    }
}
