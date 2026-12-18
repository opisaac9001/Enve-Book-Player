package com.enve.app.webimport

import com.enve.app.data.fileimport.ReaderMark
import com.enve.app.data.fileimport.ReaderMarkMove
import com.enve.app.data.fileimport.WebStoryFeedPost
import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal class WebStoryUpdateService(
    private val store: WebStoryFollowStore,
    private val bookFile: suspend (String) -> File?,
    private val replaceBook: suspend (String, File) -> Unit,
    private val workDir: File,
    private val updater: WebStoryUpdater = WebStoryUpdater(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val retired: () -> Boolean = { false },
    private val findCopies: suspend (WebStoryPreview.Serial, Set<String>) -> List<StoryCopy> = { _, _ -> emptyList() },
    private val readerMarks: suspend (String) -> List<ReaderMark> = { emptyList() },
    private val reviseBook: suspend (String, File, List<ReaderMarkMove>) -> Unit = { id, file, _ -> replaceBook(id, file) },
    private val backupDir: File = File(workDir.absoluteFile.parentFile, "web-story-backups"),
    private val history: WebStoryHistory = WebStoryHistory(File(workDir.absoluteFile.parentFile, "web-story-history")),
    private val previewDir: File = File(workDir.absoluteFile.parentFile, "web-story-previews"),
    val background: WebStoryBackground? = null,
    private val archive: StoryArchiveLookup? = null,
) {
    sealed interface PreviewResult {
        data object Current : PreviewResult
        data class Ready(val preview: WebStoryEditPreview) : PreviewResult
        data class Failed(val message: String) : PreviewResult
    }

    private class PendingEdit(
        val preview: WebStoryEditPreview,
        val follow: WebStoryFollow,
        val marks: List<ReaderMark>,
        val bookDigest: ByteArray,
        val outcome: WebStoryUpdater.Outcome.Updated,
        val createdAt: Long,
    )

    private var pending: PendingEdit? = null

    sealed interface CheckResult {
        data object Current : CheckResult
        data class Updated(
            val added: Int,
            val revised: Int = 0,
            val kept: List<String> = emptyList(),
            val summary: String? = null,
        ) : CheckResult
        data class Failed(val message: String) : CheckResult
    }

    val follows: StateFlow<List<WebStoryFollow>> = store.follows

    suspend fun load(): List<WebStoryFollow> {
        archive?.refresh()
        val follows = store.all()
        for (follow in follows) {
            if (follow.newChapters > 0 && follow.unreadHrefs.isEmpty()) migrateUnread(follow)
        }
        return store.all()
    }

    suspend fun validateTextRestore(bookId: String, chapterCount: Int) {
        check(store.get(bookId) == null && readerMarks(bookId).all {
            val path = WebStoryRevision.locatorHref(it.locatorJson) ?: return@all false
            (WebStoryPackage.chapterNumber(path) ?: 0) in 1..chapterCount
        }) { MISSING_MARK }
    }

    suspend fun savedStories(preview: WebStoryPreview.Serial) =
        findCopies(preview, store.all().mapTo(mutableSetOf()) { it.bookId })

    suspend fun follow(bookId: String, seed: WebStoryFollowSeed) {
        val follow = WebStoryFollow(
            bookId = bookId,
            kind = seed.kind,
            title = seed.title,
            sourceUrl = seed.sourceUrl.toString(),
            feedUrl = seed.feedUrl?.toString(),
            chapterCount = seed.chapterCount,
            locked = seed.locked,
        )
        store.put(WebStoryCheckSchedule.succeeded(follow, clock(), WebStoryCheckSchedule.pace(seed.publishedAt)))
    }

    suspend fun checkDue(onUpdated: (WebStoryFollow, CheckResult.Updated) -> Unit = { _, _ -> }): Int {
        if (!store.checkLock.tryLock()) return 0
        try {
            var updated = 0
            archive?.refresh()
            val due = store.all().filter { WebStoryCheckSchedule.isDue(it, clock()) }.sortedBy { it.nextAt ?: 0L }
            for (follow in due) {
                if (retired()) break
                if (archive != null && follow.bookId in archive.archived.value) continue
                val result = run(follow) { updater.check(follow, it, operationDir(), thorough = false) }
                if (result is CheckResult.Updated) {
                    updated++
                    onUpdated(follow, result)
                }
            }
            return updated
        } finally {
            store.checkLock.unlock()
        }
    }

    suspend fun checkNow(bookId: String, thorough: Boolean): CheckResult = store.checkLock.withLock {
        val follow = store.get(bookId) ?: return@withLock CheckResult.Failed(NOT_FOLLOWED)
        run(follow) { updater.check(follow, it, operationDir(), thorough) }
    }

    suspend fun deepCheck(bookId: String): CheckResult = when (val preview = previewEdits(bookId)) {
        PreviewResult.Current -> CheckResult.Current
        is PreviewResult.Failed -> CheckResult.Failed(preview.message)
        is PreviewResult.Ready -> applyEdits(preview.preview.token)
    }

    suspend fun previewEdits(bookId: String): PreviewResult = store.checkLock.withLock {
        discardPending()
        val follow = store.get(bookId) ?: return@withLock PreviewResult.Failed(NOT_FOLLOWED)
        val book = bookFile(bookId) ?: return@withLock PreviewResult.Failed(BOOK_MISSING)
        try {
            val marks = readerMarks(bookId)
            val bookDigest = digest(book)
            when (val outcome = updater.deepCheck(follow, book, operationDir(), marks)) {
                is WebStoryUpdater.Outcome.Current -> {
                    store.update(bookId) { merge(follow, outcome.follow, it) }
                    PreviewResult.Current
                }
                is WebStoryUpdater.Outcome.Updated -> {
                    val revision = checkNotNull(outcome.revision) { UPDATE_FAILED }
                    val details = checkNotNull(outcome.details) { UPDATE_FAILED }
                    val staged = withContext(Dispatchers.IO) {
                        check(previewDir.isDirectory || previewDir.mkdirs()) { UPDATE_FAILED }
                        File(previewDir, "${UUID.randomUUID()}.epub").also { outcome.file.copyTo(it) }
                    }
                    val preview = WebStoryEditPreview(
                        token = UUID.randomUUID().toString(),
                        bookId = bookId,
                        title = follow.title,
                        summary = revision.summary(),
                        order = details.order,
                        changes = details.changes,
                        kept = revision.kept,
                    )
                    pending = PendingEdit(preview, follow, marks, bookDigest, outcome.copy(file = staged), clock())
                    PreviewResult.Ready(preview)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: WebStoryImportException) {
            PreviewResult.Failed(e.displayMessage)
        } catch (e: IllegalStateException) {
            PreviewResult.Failed(e.message ?: UPDATE_FAILED)
        } catch (_: IOException) {
            PreviewResult.Failed(UPDATE_FAILED)
        } finally {
            clearWork()
        }
    }

    suspend fun applyEdits(token: String): CheckResult = store.checkLock.withLock {
        val edit = pending?.takeIf { it.preview.token == token } ?: return@withLock CheckResult.Failed(PREVIEW_STALE)
        pending = null
        try {
            apply(edit)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { edit.outcome.file.delete() }
        }
    }

    suspend fun discardEdits() = store.checkLock.withLock { discardPending() }

    suspend fun revisions(bookId: String): List<WebStoryChapterRevision> = history.revisions(bookId)

    private suspend fun apply(edit: PendingEdit): CheckResult {
        val bookId = edit.preview.bookId
        if (clock() - edit.createdAt > PREVIEW_TTL_MS) return CheckResult.Failed(PREVIEW_STALE)
        val current = store.get(bookId) ?: return CheckResult.Failed(NOT_FOLLOWED)
        val book = bookFile(bookId) ?: return CheckResult.Failed(BOOK_MISSING)
        val outcome = edit.outcome
        val revision = checkNotNull(outcome.revision)
        return try {
            val unchanged = current.chapterCount == edit.follow.chapterCount &&
                current.updatedAt == edit.follow.updatedAt &&
                current.revisedAt == edit.follow.revisedAt &&
                digest(book).contentEquals(edit.bookDigest) &&
                readerMarks(bookId) == edit.marks
            if (!unchanged) return CheckResult.Failed(PREVIEW_STALE)
            if (retired()) return CheckResult.Failed(PROFILE_CLOSED)
            backup(edit.follow, book, edit.marks, revision.moves)
            history.record(bookId, outcome.details?.previous.orEmpty())
            reviseBook(bookId, outcome.file, revision.moves)
            withContext(NonCancellable) { store.update(bookId) { merge(edit.follow, outcome.follow, it, outcome.newHrefs) } }
            CheckResult.Updated(outcome.added, revision.revised, revision.kept, revision.summary())
        } catch (e: CancellationException) {
            throw e
        } catch (e: WebStoryImportException) {
            CheckResult.Failed(e.displayMessage)
        } catch (e: IllegalStateException) {
            CheckResult.Failed(e.message ?: UPDATE_FAILED)
        } catch (_: IOException) {
            CheckResult.Failed(UPDATE_FAILED)
        }
    }

    private suspend fun discardPending() {
        pending = null
        withContext(NonCancellable + Dispatchers.IO) { previewDir.listFiles()?.forEach { it.deleteRecursively() } }
    }

    private suspend fun digest(file: File): ByteArray = withContext(Dispatchers.IO) {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DIGEST_BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                sha.update(buffer, 0, read)
            }
        }
        sha.digest()
    }

    private fun clearWork() {
        workDir.listFiles()?.filter { it.isDirectory }?.forEach { it.deleteRecursively() }
    }

    suspend fun appendText(bookId: String, chapters: List<Pair<String, String>>): CheckResult = store.checkLock.withLock {
        val follow = store.get(bookId) ?: return@withLock CheckResult.Failed(NOT_FOLLOWED)
        run(follow, schedule = false, manualAppend = true) { updater.appendText(follow, it, chapters, operationDir()) }
    }

    fun hasBackup(bookId: String): Boolean {
        val directory = backupFolder(bookId) ?: return false
        return File(directory, BACKUP_BOOK).isFile && File(directory, BACKUP_STATE).isFile
    }

    suspend fun restoreBackup(bookId: String): CheckResult = store.checkLock.withLock {
        store.get(bookId) ?: return@withLock CheckResult.Failed(NOT_FOLLOWED)
        val directory = backupFolder(bookId)?.takeIf { hasBackup(bookId) } ?: return@withLock CheckResult.Failed(NO_BACKUP)
        val current = bookFile(bookId) ?: return@withLock CheckResult.Failed(BOOK_MISSING)
        try {
            val saved = File(directory, BACKUP_BOOK)
            val currentMarks = readerMarks(bookId)
            val (backup, hrefs, moves) = withContext(Dispatchers.IO) {
                val decoded = backupJson.decodeFromString(BackupState.serializer(), File(directory, BACKUP_STATE).readText())
                check(decoded.follow.bookId == bookId) { BACKUP_INVALID }
                WebStoryPackage.open(saved, MAX_RESTORE_CHAPTERS).use { previous ->
                    WebStoryPackage.open(current, MAX_RESTORE_CHAPTERS).use { live ->
                        check(live.manifest.packageId == previous.manifest.packageId) { BACKUP_INVALID }
                        val old = previous.manifest.chapters.associateBy { it.href }
                        val existing = live.manifest.chapters.associateBy { it.href }
                        val originals = decoded.marks.associateBy { it.key }
                        val relocated = currentMarks.mapNotNull { mark ->
                            val path = WebStoryRevision.locatorHref(mark.locatorJson) ?: error(MISSING_MARK)
                            val prior = old[path] ?: error(MISSING_MARK)
                            val chapter = existing[path] ?: error(MISSING_MARK)
                            check(prior.id == chapter.id) { BACKUP_INVALID }
                            val original = originals[mark.key]
                            when {
                                original != null && (mark.locatorJson == original.applied || mark.locatorJson == original.locatorJson) ->
                                    ReaderMarkMove(mark.key, original.locatorJson, original.progression)
                                live.fingerprint(chapter) == previous.fingerprint(prior) -> WebStoryRevision.withoutBookPosition(mark)
                                else -> WebStoryRevision.relocate(mark, WebStoryRevision.text(previous.chapterText(prior))) ?: error(MISSING_MARK)
                            }
                        }
                        Triple(decoded, old.keys, relocated)
                    }
                }
            }
            if (retired()) return@withLock CheckResult.Failed(PROFILE_CLOSED)
            check(readerMarks(bookId) == currentMarks) { MISSING_MARK }
            reviseBook(bookId, saved, moves)
            withContext(NonCancellable) {
                store.update(bookId) { now ->
                    val unread = now.unreadHrefs.filter { it in hrefs }
                    backup.follow.copy(
                        autoCheck = now.autoCheck,
                        filter = now.filter,
                        etag = null,
                        unreadHrefs = unread,
                        newChapters = unread.size,
                        pendingPosts = now.pendingPosts,
                        seenPosts = now.seenPosts,
                        nextAt = now.nextAt,
                        checkedAt = now.checkedAt,
                        revisionSummary = RESTORED,
                        revisedAt = clock(),
                    )
                }
                withContext(Dispatchers.IO) { directory.deleteRecursively() }
            }
            CheckResult.Updated(added = 0, summary = RESTORED)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SerializationException) {
            CheckResult.Failed(BACKUP_INVALID)
        } catch (e: WebStoryImportException) {
            CheckResult.Failed(e.displayMessage)
        } catch (e: IllegalStateException) {
            CheckResult.Failed(e.message ?: UPDATE_FAILED)
        } catch (_: IOException) {
            CheckResult.Failed(UPDATE_FAILED)
        }
    }

    suspend fun review(post: WebStoryFeedPost): WebStoryPreview.Page = updater.review(post)

    suspend fun saveSeparately(
        bookId: String, post: WebStoryFeedPost, page: WebStoryPage, commit: suspend (File) -> String,
    ) = store.checkLock.withLock {
        val directory = operationDir()
        try {
            val preview = WebStoryPreview.Page(WebStoryMetadata(post.title, null, null, "und", page.url), page)
            val result = WebStoryImporter().import(preview, WebStoryScope.THIS_CHAPTER, directory) {}
            check(!retired()) { PROFILE_CLOSED }
            commit(result.file)
            dismiss(bookId, post.key)
        } finally {
            directory.deleteRecursively()
        }
    }

    suspend fun append(bookId: String, post: WebStoryFeedPost, page: WebStoryPage): CheckResult = store.checkLock.withLock {
        val follow = store.get(bookId) ?: return@withLock CheckResult.Failed(NOT_FOLLOWED)
        run(follow) { updater.append(follow, it, post, page, operationDir()) }
    }

    suspend fun dismiss(bookId: String, key: String) {
        store.update(bookId) { follow -> follow.copy(pendingPosts = follow.pendingPosts.filterNot { it.key == key }) }
    }

    suspend fun setAutoCheck(bookId: String, enabled: Boolean) {
        store.update(bookId) { it.copy(autoCheck = enabled) }
    }

    suspend fun setFilter(bookId: String, filter: String) {
        store.update(bookId) { follow ->
            val wanted = filter.trim()
            follow.copy(
                filter = wanted,
                etag = null,
                pendingPosts = follow.pendingPosts.filter { wanted.isEmpty() || it.title.contains(wanted, ignoreCase = true) },
            )
        }
    }

    suspend fun markSeen(bookId: String) = store.markSeen(bookId)

    suspend fun markChapterRead(bookId: String, href: String) {
        val follow = store.get(bookId) ?: return
        if (follow.unreadHrefs.isEmpty() && follow.newChapters > 0) {
            migrateUnread(follow)
        }
        store.markChapterRead(bookId, href)
    }

    private suspend fun migrateUnread(follow: WebStoryFollow) {
        val bookId = follow.bookId
        val book = bookFile(bookId) ?: return
        val unread = try {
            withContext(Dispatchers.IO) { updater.unreadFor(follow, book) }
        } catch (_: WebStoryImportException) {
            return
        } catch (_: IOException) {
            return
        }
        store.update(bookId) { current ->
            if (current.unreadHrefs.isEmpty() && current.newChapters == follow.newChapters) current.copy(unreadHrefs = unread) else current
        }
    }

    suspend fun unfollow(bookId: String) = store.remove(bookId)

    private fun operationDir(): File = File(workDir, UUID.randomUUID().toString())

    private fun backupFolder(bookId: String): File? = bookId.takeIf(SAFE_ID::matches)?.let { File(backupDir, it) }

    private suspend fun run(
        follow: WebStoryFollow,
        schedule: Boolean = true,
        manualAppend: Boolean = false,
        check: suspend (File) -> WebStoryUpdater.Outcome,
    ): CheckResult {
        val book = bookFile(follow.bookId) ?: return failed(follow, BOOK_MISSING, disable = schedule, schedule = schedule)
        return try {
            when (val outcome = check(book)) {
                is WebStoryUpdater.Outcome.Current -> {
                    store.update(follow.bookId) { merge(follow, outcome.follow, it) }
                    CheckResult.Current
                }
                is WebStoryUpdater.Outcome.Updated -> {
                    if (retired()) return CheckResult.Failed(PROFILE_CLOSED)
                    if (store.get(follow.bookId) == null) return CheckResult.Failed(NOT_FOLLOWED)
                    if (manualAppend) backup(follow, book, readerMarks(follow.bookId), emptyList())
                    replaceBook(follow.bookId, outcome.file)
                    withContext(NonCancellable) { store.update(follow.bookId) { merge(follow, outcome.follow, it, outcome.newHrefs) } }
                    CheckResult.Updated(outcome.added)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: WebStoryImportException) {
            failed(follow, e.displayMessage, schedule = schedule)
        } catch (e: IllegalStateException) {
            failed(follow, e.message ?: UPDATE_FAILED, schedule = schedule)
        } catch (_: IOException) {
            failed(follow, UPDATE_FAILED, schedule = schedule)
        } finally {
            clearWork()
        }
    }

    private suspend fun backup(follow: WebStoryFollow, book: File, marks: List<ReaderMark>, moves: List<ReaderMarkMove>) = withContext(Dispatchers.IO) {
        val target = checkNotNull(backupFolder(follow.bookId)) { UPDATE_FAILED }
        check(backupDir.isDirectory || backupDir.mkdirs()) { UPDATE_FAILED }
        val staging = File(backupDir, "${follow.bookId}.staging").apply { deleteRecursively() }
        val retiring = File(backupDir, "${follow.bookId}.old").apply { deleteRecursively() }
        try {
            check(staging.mkdirs()) { UPDATE_FAILED }
            check(backupDir.usableSpace - BACKUP_RESERVE_BYTES >= book.length()) { NO_SPACE }
            durable(File(staging, BACKUP_BOOK)) { output -> book.inputStream().use { it.copyTo(output) } }
            val applied = moves.associate { it.key to it.locatorJson }
            val state = BackupState(follow, clock(), marks.map { BackupMark(it.key, it.locatorJson, it.progression, applied[it.key]) })
            durable(File(staging, BACKUP_STATE)) { it.write(backupJson.encodeToString(BackupState.serializer(), state).toByteArray()) }
            check(File(staging, BACKUP_BOOK).length() == book.length()) { UPDATE_FAILED }
            if (target.exists()) Files.move(target.toPath(), retiring.toPath(), StandardCopyOption.ATOMIC_MOVE)
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            retiring.deleteRecursively()
        } catch (e: Throwable) {
            staging.deleteRecursively()
            if (!target.exists() && retiring.exists()) Files.move(retiring.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            throw e
        }
    }

    private inline fun durable(file: File, write: (FileOutputStream) -> Unit) {
        FileOutputStream(file).use { output ->
            write(output)
            output.fd.sync()
        }
    }

    private suspend fun failed(
        follow: WebStoryFollow,
        message: String,
        disable: Boolean = false,
        schedule: Boolean = true,
    ): CheckResult {
        if (schedule) {
            store.update(follow.bookId) { current ->
                WebStoryCheckSchedule.failed(current, message, clock()).let { if (disable) it.copy(autoCheck = false) else it }
            }
        }
        return CheckResult.Failed(message)
    }

    private fun merge(before: WebStoryFollow, after: WebStoryFollow, current: WebStoryFollow, fresh: List<String> = emptyList()): WebStoryFollow {
        val previouslyPending = before.pendingPosts.mapTo(HashSet()) { it.key }
        val stillPending = current.pendingPosts.mapTo(HashSet()) { it.key }
        val readMeanwhile = before.unreadHrefs.toSet() - current.unreadHrefs.toSet()
        val clearedMeanwhile = before.newChapters > 0 && current.newChapters == 0
        val unread = after.unreadHrefs.filter { if (clearedMeanwhile) it in fresh else it !in readMeanwhile }
        val legacyCount = (current.newChapters + after.newChapters - before.newChapters).coerceAtLeast(0)
        return after.copy(
            autoCheck = current.autoCheck,
            filter = current.filter,
            unreadHrefs = unread,
            newChapters = if (after.unreadHrefs.isEmpty()) legacyCount else unread.size,
            pendingPosts = after.pendingPosts.filter { it.key !in previouslyPending || it.key in stillPending },
        )
    }

    @Serializable
    private data class BackupMark(val key: String, val locatorJson: String, val progression: Double? = null, val applied: String? = null)

    @Serializable
    private data class BackupState(val follow: WebStoryFollow, val createdAt: Long, val marks: List<BackupMark>)

    private companion object {
        const val NOT_FOLLOWED = "This book isn't followed for updates."
        const val PROFILE_CLOSED = "The profile closed before the update was saved."
        const val BOOK_MISSING = "The book is no longer in the library, so automatic checks were turned off."
        const val UPDATE_FAILED = "Enve couldn't save the update. Check the available storage and try again."
        const val NO_SPACE = "There isn't enough free space to keep a copy of the book before updating it."
        const val NO_BACKUP = "There's no saved copy from before the last full update."
        const val MISSING_MARK = "A saved passage cannot be matched safely. Your current book was kept."
        const val BACKUP_INVALID = "The saved copy from before the last full update can't be used."
        const val RESTORED = "Restored the copy saved before the last full update."
        const val PREVIEW_STALE = "The book or its saved passages changed after the preview. Check for edits again before applying."
        const val PREVIEW_TTL_MS = 30L * 60L * 1_000L
        const val DIGEST_BUFFER = 64 * 1_024
        const val BACKUP_BOOK = "book.epub"
        const val BACKUP_STATE = "state.json"
        const val BACKUP_RESERVE_BYTES = 64L * 1_024L * 1_024L
        const val MAX_RESTORE_CHAPTERS = 100_000
        val SAFE_ID = Regex("[A-Za-z0-9_-]{1,255}")
        val backupJson = Json { ignoreUnknownKeys = true }
    }
}
