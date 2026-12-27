package com.enve.app.webimport

import com.enve.app.data.fileimport.OpenEbookGuard
import com.enve.app.profiles.ProfileRuntimeComponent
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class StoryTransfer(
    internal val component: ProfileRuntimeComponent,
    private val retired: () -> Boolean,
) {
    private val locations = component.storageLocations()
    private val directory = File(locations.filesDirectory, "story-transfer")
    private val books = StoryBookTransfer(component, retired)
    private val reader = StoryReaderTransfer(component)
    private val identities = StoryIdentityStore(File(directory, "books.json"))
    private val store = StorySyncStore(File(directory, "sync-review.json"))
    private val lock = locks.getOrPut(directory.absolutePath) { Mutex() }

    val device: String by lazy {
        val identity = File(directory, "device")
        synchronized(lock) {
            if (identity.isFile) UUID.fromString(identity.readText()).toString() else {
                check(directory.isDirectory || directory.mkdirs())
                val staged = File(directory, "device.tmp")
                UUID.randomUUID().toString().also {
                    staged.writeText(it)
                    check(staged.renameTo(identity))
                }
            }
        }
    }

    suspend fun export(): ByteArray = exclusive { StoryArchiveCodec.encode(snapshot()) }

    suspend fun restore(data: ByteArray): String = exclusive {
        val incoming = StoryArchiveCodec.decode(data)
        val local = snapshot()
        val merged = StoryLibraryMerge.merge(local, incoming)
        StoryArchiveCodec.encode(merged)
        val count = apply(local, merged).first
        when {
            count == 0 -> "Your stories are up to date."
            count == 1 && incoming.books.size == 1 -> "Restored one story and merged its reading data."
            else -> "Restored $count of ${incoming.books.size} stories. Existing reading data was merged."
        }
    }

    suspend fun replace(expected: PortableStory, updated: PortableStory): Int = exclusive {
        check(updated.id == expected.id)
        val local = snapshot()
        check(local.books.singleOrNull { it.id == expected.id } == expected) { "${expected.title} changed while Enve was checking it. Try again." }
        val merged = StoryLibraryMerge.merge(local, local.copy(books = listOf(updated)), base = local)
        StoryArchiveCodec.validate(merged)
        apply(local, merged).first
    }

    suspend fun archivedIDs(): Set<String> = store.read().shelf.filterValues { it.archived }.keys

    suspend fun setArchived(archived: Boolean, id: String) = exclusive {
        val state = store.read()
        val stamp = maxOf(System.currentTimeMillis(), (state.shelf[id]?.modified ?: 0) + 1)
        store.write(state.copy(shelf = state.shelf + (id to StoryShelfChange(archived, stamp))))
    }

    suspend fun sync(snapshots: List<ByteArray>): ByteArray = exclusive {
        val files = snapshots.map(StoryArchiveCodec::decode)
        val base = files.firstOrNull { it.device == device }
        val local = snapshot()
        val now = System.currentTimeMillis()
        val localMarks = local.books.associate { book -> book.id to book.marks.mapTo(hashSetOf()) { it.id } }
        val vanished = base?.books.orEmpty().flatMap { book -> book.marks.map { it.id }.filter { it !in localMarks[book.id].orEmpty() } }
        val own = StorySyncDeletions.detect(local, base, reader.deletedAt(vanished.filter { it != PROGRESS_MARK }.toSet()), now)
        val peers = files.filter { it.device != device }.sortedBy { it.device }
        val conflicts = mutableListOf<StoryConflict>()
        var merged = local
        for (peer in peers) {
            merged = StoryLibraryMerge.merge(merged, peer, base, conflicts)
        }
        val deletions = own + peers.flatMap { it.deletions }.filter { now - it.modified <= StorySyncDeletions.RETENTION_MS }
        val known = identities.all().associate { it.portableId to it.bookId }
        val result = StorySyncDeletions.apply(merged, deletions, own, base, conflicts) { book, mark ->
            mark.id in localMarks[book.id].orEmpty() && known[book.id].let { it == null || OpenEbookGuard.isOpen(locations, it) }
        }
        val shelf = store.read().shelf.toMutableMap()
        for (file in files) for ((id, change) in file.shelf) {
            shelf.merge(id, change, StoryShelfChange::newer)
        }
        val ids = result.archive.books.mapTo(hashSetOf()) { it.id }
        val archive = result.archive.copy(
            deletions = StorySyncDeletions.retain(deletions, result.archive, now),
            shelf = shelf.filterKeys { it in ids },
        )
        check(archive.books.isNotEmpty() || archive.rules.isNotEmpty()) { "Add a story or select a folder containing a story library first." }
        val data = StoryArchiveCodec.encode(archive)
        val removed = apply(local, archive, result.removed.filter { (book, mark) -> mark.id in localMarks[book.id].orEmpty() }).second
        store.record(conflicts, removed, result.held, shelf)
        data
    }

    suspend fun review(): StorySyncState = store.read()

    suspend fun dismiss(key: String) = exclusive {
        val state = store.read()
        store.write(state.copy(conflicts = state.conflicts.filterNot { it.id == key }, removed = state.removed.filterNot { it.key == key }))
    }

    suspend fun recover(key: String): String = exclusive {
        val state = store.read()
        val removal = state.removed.firstOrNull { it.key == key } ?: return@exclusive "That item was already restored."
        check(!OpenEbookGuard.isOpen(locations, removal.bookId)) { "Close ${removal.title} before restoring." }
        val restored = reader.restore(removal.bookId, removal.annotation)
        store.write(state.copy(removed = state.removed - removal))
        if (restored) "Restored to ${removal.title}. It will sync to your other devices next time."
        else "That ${removal.mark.kind} is no longer available to restore."
    }

    private suspend fun snapshot() = StoryArchive("enve-stories", 1, device, books.books(), reader.rules(null)).also(StoryArchiveCodec::validate)

    private suspend fun apply(
        local: StoryArchive,
        merged: StoryArchive,
        removals: List<Pair<PortableStory, StoryMark>> = emptyList(),
    ): Pair<Int, List<StoryRemoval>> {
        val dropped = removals.groupBy({ it.first.id }, { it.second })
        val original = local.books.associateBy { it.id }
        val changes = merged.books.filter { story ->
            val gone = dropped[story.id].orEmpty().mapTo(hashSetOf()) { it.id }
            original[story.id]?.let { book -> book.copy(marks = book.marks.filterNot { it.id in gone }) } != story
        }.map(books::validate)
        if (changes.isEmpty() && removals.isEmpty() && merged.rules == local.rules) return 0 to emptyList()
        check(snapshot() == local) { "Your story library changed during the transfer. Try again." }
        if (local.books.isNotEmpty() || local.rules.isNotEmpty()) {
            val staged = File(directory, "previous.tmp")
            staged.writeBytes(StoryArchiveCodec.encode(local))
            check(staged.renameTo(File(directory, "previous.json"))) { "Enve couldn't save a recovery copy." }
        }
        for (story in changes) {
            check(!retired()) { "This profile is no longer open." }
            books.apply(story)
        }
        check(!retired()) { "This profile is no longer open." }
        if (merged.rules != local.rules) reader.saveRules(merged.rules, null)
        val known = identities.all().associate { it.portableId to it.bookId }
        val now = System.currentTimeMillis()
        val removed = removals.groupBy { it.first.id }.values.flatMap { group ->
            check(!retired()) { "This profile is no longer open." }
            val book = group.first().first
            val bookId = known[book.id]?.takeUnless { OpenEbookGuard.isOpen(locations, it) } ?: return@flatMap emptyList()
            val annotations = reader.remove(bookId, group.associate { it.second.id to it.second.modified })
            group.mapNotNull { (_, mark) -> annotations[mark.id]?.let { StoryRemoval(book.id, bookId, it, book.title, mark, now) } }
        }
        return changes.size to removed
    }

    private suspend fun <T> exclusive(action: suspend () -> T): T = withContext(Dispatchers.IO) {
        check(lock.tryLock()) { "A story transfer is already running." }
        try {
            check(!retired()) { "This profile is no longer open." }
            val result = books.checkLock.withLock {
                check(!retired()) { "This profile is no longer open." }
                action()
            }
            ensureActive()
            check(!retired()) { "This profile is no longer open." }
            result
        } finally {
            lock.unlock()
        }
    }

    companion object {
        private val locks = ConcurrentHashMap<String, Mutex>()

        fun preview(data: ByteArray): String {
            val archive = StoryArchiveCodec.decode(data)
            val count = archive.books.size
            val marks = archive.books.sumOf { it.marks.size }
            val rules = archive.books.sumOf { it.rules.size } + archive.rules.size
            val followed = archive.books.count { it.follow != null }
            val details = if (archive.device == "still-reader") " Only matched subscriptions from the optional watch data can reconnect automatically." else ""
            val stories = if (count == 1) "1 story" else "$count stories"
            val locations = if (marks == 1) "1 reading location" else "$marks reading locations"
            val pronunciations = if (rules == 1) "1 pronunciation rule" else "$rules pronunciation rules"
            val subscriptions = if (followed == 1) "1 subscription" else "$followed subscriptions"
            return "$stories, $locations, $pronunciations and $subscriptions.$details"
        }
    }
}
