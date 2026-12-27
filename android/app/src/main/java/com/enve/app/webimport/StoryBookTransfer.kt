package com.enve.app.webimport

import com.enve.app.cloud.completedFileImporter
import com.enve.app.data.fileimport.OpenEbookGuard
import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.data.fileimport.WebStoryFollowStore
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipFile

internal class StoryBookTransfer(
    private val component: ProfileRuntimeComponent,
    private val retired: () -> Boolean,
) {
    private val locations = component.storageLocations()
    private val storage = component.comicStorage()
    private val importer = component.completedFileImporter()
    private val follows = WebStoryFollowStore.of(locations)
    val checkLock get() = follows.checkLock
    private val identities = StoryIdentityStore(File(locations.filesDirectory, "story-transfer/books.json"))
    private val reader = StoryReaderTransfer(component)
    private val workDir = File(locations.cacheDirectory, "story-transfer")
    private val backups = File(locations.filesDirectory, "story-transfer-backups")

    private class LocalChapter(val href: String, val id: String, val title: String, val content: StoryBookText.Content, val url: String?, val local: Boolean) {
        val text get() = content.text
    }

    private class LocalStory(
        val book: Book,
        val file: File,
        val portableId: String,
        val packageId: String,
        val followable: Boolean,
        val language: String,
        val chapters: List<LocalChapter>,
        val follow: WebStoryFollow?,
        val articleUrl: String? = null,
    ) {
        val paths: Map<String, String> get() = chapters.associate { "OEBPS/${it.href}" to it.id }
        val digest: String get() = StoryBookText.digest(chapters.map { Triple(it.id, it.title, it.text) })
    }

    suspend fun books(): List<PortableStory> = lock.withLock {
        check(!retired())
        val saved = identities.all()
        val locals = scan(saved)
        val stories = locals.map { local ->
            check(!retired())
            val previous = saved.firstOrNull { it.bookId == local.book.id }
            val digest = local.digest
            val modified = when {
                previous != null && previous.digest == digest -> previous.modified
                else -> maxOf(local.follow?.updatedAt ?: local.file.lastModified(), (previous?.modified ?: -1L) + 1L)
            }
            val story = PortableStory(
                id = local.portableId,
                title = local.book.title,
                author = local.book.author.orEmpty(),
                chapters = local.chapters.map { StorySection(it.id, it.title, it.text, it.url, it.local, it.content.annotations) },
                follow = local.follow?.let { follow ->
                    val ids = local.chapters.associate { it.href to it.id }
                    StorySubscription(
                        kind = StoryBookIds.kindName(follow.kind),
                        url = follow.sourceUrl,
                        feed = follow.feedUrl,
                        automatic = follow.autoCheck,
                        filter = follow.filter,
                        unread = follow.unreadHrefs.mapNotNull(ids::get),
                    )
                },
                marks = reader.marks(local.book.id, local.paths),
                recentPlaces = reader.recentPlaces(local.book.id, local.paths),
                rules = reader.rules(local.book.id),
                modified = modified,
                cover = cover(local.file),
                source = local.follow?.sourceUrl ?: previous?.source ?: local.articleUrl ?: local.chapters.firstNotNullOfOrNull { it.url }?.takeIf { local.followable },
            )
            story to StoryIdentity(local.portableId, local.book.id, local.chapters.associate { it.href to it.id }, digest, modified, story.source)
        }
        identities.save(saved.filter { old -> stories.none { it.second.bookId == old.bookId || it.second.portableId == old.portableId } } + stories.map { it.second })
        stories.map { it.first }
    }

    suspend fun apply(story: PortableStory) = lock.withLock {
        check(!retired())
        val saved = identities.all()
        val existing = saved.firstOrNull { it.portableId == story.id }?.let { known ->
            val book = storage.listManifests().firstOrNull { it.id == known.bookId && it.source == BookSource.LOCAL }
            val file = book?.let { storage.getDownloadedFile(it.id) }
            if (book == null || file == null) null
            else checkNotNull(read(book, file, follows.get(book.id), known)) { "The saved story changed. Reopen the library and try again." }
        }
        val kind = story.follow?.let { checkNotNull(StoryBookIds.kind(it.kind)) }
        val sections = story.chapters.map { section ->
            val content = StoryBookText.normalized(section.text, section.annotations.orEmpty())
            section.copy(text = content.text, annotations = content.annotations)
        }
        val digest = StoryBookText.digest(sections.map { Triple(it.id, it.title, it.text) })
        val unchanged = existing != null && existing.digest == digest && (kind == null || existing.followable) &&
            sections.indices.all { sections[it].annotations == existing.chapters[it].content.annotations }
        val hrefs = if (unchanged) existing.chapters.map { it.href } else sections.indices.map(WebStoryPackage::chapterHref)
        val paths = hrefs.zip(sections).associate { (href, section) -> "OEBPS/$href" to section.id }
        val previousFollow = existing?.let { follows.get(it.book.id) }
        var backup: File? = null
        var created: Book? = null
        try {
            val bookId = if (existing != null) {
                check(!OpenEbookGuard.isOpen(locations, existing.book.id)) { "Close ${existing.book.title} before it is updated." }
                if (!unchanged) {
                    val staged = epub(story, sections, kind, existing.packageId, existing.language, existing.file)
                    try {
                        backup = backup(existing.book.id, existing.file)
                        importer.replaceEbook(existing.book.id, staged)
                    } finally {
                        staged.delete()
                    }
                }
                existing.book.id
            } else {
                val staged = epub(story, sections, kind, StoryBookIds.packageId(story.id) ?: UUID.randomUUID().toString(), "und")
                try {
                    importer.importFile(staged).also { created = it }.id
                } finally {
                    staged.delete()
                }
            }
            identities.save(
                saved.filterNot { it.portableId == story.id || it.bookId == bookId } +
                    StoryIdentity(story.id, bookId, hrefs.zip(sections).associate { (href, section) -> href to section.id }, digest, story.modified, story.source?.takeIf(StoryArchiveCodec::validUrl)),
            )
            story.follow?.let { subscription -> follows.put(subscribe(bookId, story, subscription, checkNotNull(kind), hrefs, sections, previousFollow)) }
            val oldRules = reader.rules(bookId)
            if (oldRules != story.rules) reader.saveRules(story.rules, bookId)
            try {
                reader.apply(story.marks, bookId, paths, story.recentPlaces)
            } catch (failure: Throwable) {
                if (oldRules != story.rules) withContext(NonCancellable) {
                    runCatching { reader.saveRules(oldRules, bookId) }.exceptionOrNull()?.let(failure::addSuppressed)
                }
                throw failure
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable) { rollback(existing, created, backup, previousFollow, saved) }
            throw failure
        } finally {
            backup?.delete()
        }
    }

    private suspend fun rollback(existing: LocalStory?, created: Book?, backup: File?, previousFollow: WebStoryFollow?, saved: List<StoryIdentity>) {
        val bookId = existing?.book?.id ?: created?.id ?: return
        runCatching {
            if (previousFollow != null) follows.put(previousFollow) else follows.remove(bookId)
        }
        runCatching { identities.save(saved) }
        if (backup != null && existing != null) runCatching { importer.replaceEbook(existing.book.id, backup) }
        if (created != null) runCatching { component.library().removeDownload(created) }
    }

    private fun subscribe(
        bookId: String,
        story: PortableStory,
        subscription: StorySubscription,
        kind: WebStoryFollowKind,
        hrefs: List<String>,
        sections: List<StorySection>,
        previous: WebStoryFollow?,
    ): WebStoryFollow {
        val byId = sections.map { it.id }.zip(hrefs).toMap()
        val unread = subscription.unread.mapNotNull(byId::get).distinct()
        val safe = subscription.automatic && subscription.url.toHttpUrl().isHttps &&
            (subscription.feed == null || subscription.feed.toHttpUrl().isHttps)
        val base = previous ?: WebStoryFollow(bookId = bookId, kind = kind, title = story.title, sourceUrl = subscription.url)
        return base.copy(
            bookId = bookId,
            kind = kind,
            title = story.title,
            sourceUrl = subscription.url,
            feedUrl = subscription.feed,
            autoCheck = safe,
            chapterCount = sections.size,
            newChapters = unread.size,
            unreadHrefs = unread,
            filter = subscription.filter,
            updatedAt = maxOf(previous?.updatedAt ?: 0L, story.modified).takeIf { it > 0L },
        )
    }

    private suspend fun epub(
        story: PortableStory,
        sections: List<StorySection>,
        kind: WebStoryFollowKind?,
        packageId: String,
        language: String,
        illustrationSource: File? = null,
    ): File = withContext(Dispatchers.IO) {
        check(workDir.isDirectory || workDir.mkdirs())
        val file = File(workDir, "${UUID.randomUUID()}.epub")
        try {
            WebStoryEpubWriter(file, MAX_BOOK_BYTES, packageId, illustrationSource).use { writer ->
                coverBytes(story.cover)?.let { (format, bytes) -> writer.addCover(format, bytes.inputStream(), bytes.size.toLong()) }
                val source = story.follow?.url?.toHttpUrl()
                sections.forEach { section ->
                    writer.addChapter(
                        title = section.title.trim(),
                        bodyXhtml = section.annotations?.let { StoryVisuals.xhtml(section.text, it) } ?: StoryBookText.xhtml(section.text),
                        language = language,
                        source = section.url?.toHttpUrlOrNull() ?: source,
                        sourceId = section.id.takeIf { kind != null },
                        local = kind != null && section.id.startsWith(WebStoryPackage.LOCAL_PREFIX),
                    )
                }
                val modified = Instant.ofEpochMilli(story.modified.takeIf { it > 0L } ?: System.currentTimeMillis())
                val author = story.author.trim().ifEmpty { null }
                val origin = source ?: story.source?.toHttpUrlOrNull()
                if (origin != null) {
                    writer.finish(WebStoryMetadata(story.title.trim(), author, null, language, origin), modified, kind)
                } else {
                    writer.finishDocument(story.title.trim(), author, language, modified)
                }
            }
            file
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }

    private suspend fun scan(saved: List<StoryIdentity>): List<LocalStory> = withContext(Dispatchers.IO) {
        val followed = follows.all().associateBy { it.bookId }
        storage.listManifests()
            .filter { it.source == BookSource.LOCAL && storage.isDownloaded(it.id) }
            .mapNotNull { book ->
                val file = storage.getDownloadedFile(book.id)?.takeIf { it.name == BOOK_FILE } ?: return@mapNotNull null
                read(book, file, followed[book.id], saved.firstOrNull { it.bookId == book.id })
            }
            .distinctBy { it.portableId }
    }

    private fun read(book: Book, file: File, follow: WebStoryFollow?, saved: StoryIdentity?): LocalStory? {
        val web = try {
            WebStoryPackage.open(file, MAX_CHAPTERS)
        } catch (_: WebStoryImportException) {
            null
        }
        if (web != null) return web.use { pkg ->
            val manifest = pkg.manifest
            val chapters = manifest.chapters.map { chapter ->
                LocalChapter(
                    href = chapter.href,
                    id = saved?.chapters?.get(chapter.href)?.takeIf { StoryBookIds.validSection(it, followed = true) } ?: chapter.id,
                    title = chapter.title,
                    content = StoryBookText.content(pkg.chapterText(chapter)),
                    url = chapter.url,
                    local = chapter.local,
                )
            }.takeIf { list -> list.map { it.id }.toSet().size == list.size } ?: return null
            val derived = follow?.let { StoryBookIds.followed(it.kind, it.sourceUrl, it.feedUrl) }
            LocalStory(
                book = book,
                file = file,
                portableId = saved?.portableId ?: derived ?: StoryBookIds.book(manifest.packageId),
                packageId = manifest.packageId,
                followable = true,
                language = manifest.language,
                chapters = chapters,
                follow = follow,
            )
        }
        val text = TextStoryAppender.inspect(file) ?: return null
        return try {
            ZipFile(file).use { zip ->
                val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).use { it.readBytes().toString(Charsets.UTF_8) }
                val packageId = packageIdPattern.find(opf)?.groupValues?.get(1) ?: return null
                val hrefs = (0 until text.chapterCount).map(WebStoryPackage::chapterHref)
                val ids = StoryBookIds.textSections(hrefs, saved?.chapters.orEmpty())
                val chapters = hrefs.mapIndexed { index, href ->
                    val entry = zip.getEntry("OEBPS/$href")
                    if (entry.size > WebStoryPackage.MAX_CHAPTER_BYTES) return null
                    val document = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    val title = Jsoup.parse(document).selectFirst("h1")?.text().orEmpty().ifEmpty { "Chapter ${index + 1}" }
                    LocalChapter(href, ids[index], title, StoryBookText.content(document), url = null, local = false)
                }
                LocalStory(
                    book = book,
                    file = file,
                    portableId = saved?.portableId ?: StoryBookIds.book(packageId),
                    packageId = packageId,
                    followable = false,
                    language = text.language,
                    chapters = chapters,
                    follow = null,
                    articleUrl = Jsoup.parse(opf, "", org.jsoup.parser.Parser.xmlParser())
                        .getElementsByTag("dc:source").first()?.text()?.takeIf(StoryArchiveCodec::validUrl),
                )
            }
        } catch (_: ZipException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun cover(file: File): String? {
        val cover = File(file.parentFile, "cover.img").takeIf { it.isFile && it.length() in 1..WebStoryPackage.MAX_COVER_BYTES } ?: return null
        val bytes = cover.readBytes()
        WebStoryImageFormat.detect(bytes.copyOf(WebStoryImageFormat.HEADER_LENGTH)) ?: return null
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun coverBytes(value: String?): Pair<WebStoryImageFormat, ByteArray>? {
        if (value == null || value.length > MAX_COVER_BASE64) return null
        val bytes = try {
            Base64.getMimeDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.isEmpty() || bytes.size > WebStoryPackage.MAX_COVER_BYTES) return null
        val format = WebStoryImageFormat.detect(bytes.copyOf(WebStoryImageFormat.HEADER_LENGTH)) ?: return null
        return format to bytes
    }

    private fun backup(bookId: String, current: File): File {
        val directory = File(backups, MessageDigest.getInstance("SHA-256").digest(bookId.toByteArray()).joinToString("") { "%02x".format(it) })
        check(directory.isDirectory || directory.mkdirs())
        val target = File(directory, BOOK_FILE)
        val partial = File(directory, "$BOOK_FILE.part")
        current.copyTo(partial, overwrite = true)
        check(partial.renameTo(target)) { "Enve couldn't back up the book." }
        return target
    }

    fun validate(story: PortableStory): PortableStory {
        require(StoryBookIds.valid(story.id)) { "The story has an invalid ID." }
        val title = story.title.replace(Regex("\\s+"), " ").trim().take(300)
        require(title.isNotEmpty()) { "The story has no title." }
        require(story.chapters.size in 1..MAX_CHAPTERS) { "The story has no chapters." }
        require(story.chapters.map { it.id }.toSet().size == story.chapters.size) { "The story repeats a chapter." }
        require(story.chapters.sumOf { it.text.length.toLong() } <= MAX_TEXT_CHARS) { "The story is too large." }
        val follow = story.follow
        if (follow != null) {
            val kind = requireNotNull(StoryBookIds.kind(follow.kind)) { "The story subscription is not supported." }
            val url = requireNotNull(WebStoryFollowStore.webAddress(follow.url)) { "The story address is invalid." }
            val feed = follow.feed?.let { requireNotNull(WebStoryFollowStore.webAddress(it)) { "The feed address is invalid." } }
            require(kind != WebStoryFollowKind.FEED || feed != null) { "The feed address is missing." }
            require(StoryBookIds.followed(kind, url, feed) == story.id) { "The story subscription doesn't match the story." }
            val origin = url.toHttpUrl()
            story.chapters.forEach { section ->
                val address = section.url?.let { requireNotNull(WebStoryFollowStore.webAddress(it)?.toHttpUrl()) { "A chapter address is invalid." } }
                require(address == null || kind == WebStoryFollowKind.FEED || WebStoryUrls.sameOrigin(address, origin)) { "A chapter address is invalid." }
                if (kind == WebStoryFollowKind.AO3 && !section.id.startsWith(WebStoryPackage.LOCAL_PREFIX)) {
                    val route = address?.let { AO3Source.route(it) }
                    require(route != null && "ao3:${route.workId}" == story.id &&
                        (route.chapterId ?: "0") == section.id
                    ) { "The chapter doesn't belong to this AO3 work." }
                }
            }
        }
        story.chapters.forEach { section ->
            require(StoryBookIds.validSection(section.id, followed = follow != null)) { "A chapter has an invalid ID." }
            require(section.title.isNotBlank() && section.title.length <= 300) { "A chapter has no title." }
        }
        return story.copy(
            title = title,
            author = story.author.trim().take(300),
            follow = follow?.let {
                it.copy(
                    url = checkNotNull(WebStoryFollowStore.webAddress(it.url)),
                    feed = it.feed?.let(WebStoryFollowStore::webAddress),
                    filter = it.filter.trim().take(100),
                    unread = it.unread.distinct().take(WebStoryFollowStore.MAX_UNREAD),
                )
            },
            chapters = story.chapters.map { section ->
                section.copy(
                    title = section.title.replace(Regex("\\s+"), " ").trim(),
                    url = section.url?.let(WebStoryFollowStore::webAddress),
                    local = section.id.startsWith(WebStoryPackage.LOCAL_PREFIX),
                )
            },
        )
    }

    private companion object {
        val lock = Mutex()
        val packageIdPattern = Regex("<dc:identifier id=\"book-id\">urn:uuid:([0-9a-f-]{36})</dc:identifier>")
        const val BOOK_FILE = "book.epub"
        const val MAX_CHAPTERS = 10_000
        const val MAX_TEXT_CHARS = 64L * 1024 * 1024
        const val MAX_BOOK_BYTES = 512L * 1024 * 1024
        const val MAX_COVER_BASE64 = 12 * 1024 * 1024
    }
}
