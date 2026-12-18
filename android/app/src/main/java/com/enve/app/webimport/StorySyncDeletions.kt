package com.enve.app.webimport

internal data class StoryDeletionResult(
    val archive: StoryArchive,
    val removed: List<Pair<PortableStory, StoryMark>>,
    val held: Int,
)

internal object StorySyncDeletions {
    const val LIMIT = 20_000
    const val RETENTION_MS = 120L * 24 * 60 * 60 * 1000

    fun detect(local: StoryArchive, base: StoryArchive?, deletedAt: Map<String, Long>, now: Long): List<StoryDeletion> {
        base ?: return emptyList()
        val current = local.books.associateBy { it.id }
        val fresh = base.books.flatMap { previous ->
            val book = current[previous.id] ?: return@flatMap emptyList()
            val present = book.marks.mapTo(hashSetOf()) { it.id }
            previous.marks.filter { it.kind != PROGRESS_MARK && it.id !in present }
                .map { StoryDeletion(previous.id, it.id, maxOf(deletedAt[it.id] ?: now, it.modified)) }
        }
        return retain(base.deletions + fresh, local, now)
    }

    fun apply(
        merged: StoryArchive,
        deletions: List<StoryDeletion>,
        own: List<StoryDeletion>,
        base: StoryArchive?,
        conflicts: MutableList<StoryConflict>,
        hold: (PortableStory, StoryMark) -> Boolean = { _, _ -> false },
    ): StoryDeletionResult {
        val ownKeys = own.mapTo(hashSetOf()) { it.book to it.mark }
        val synced = base?.books.orEmpty().associate { book -> book.id to book.marks.mapTo(hashSetOf()) { it.id } }
        val byBook = combine(deletions).groupBy { it.book }
        val removed = mutableListOf<Pair<PortableStory, StoryMark>>()
        var held = 0
        val books = merged.books.map { book ->
            val pending = byBook[book.id]?.associateBy { it.mark } ?: return@map book
            val kept = book.marks.filter { mark ->
                val deletion = pending[mark.id] ?: return@filter true
                if (mark.kind == PROGRESS_MARK) return@filter true
                if ((book.id to mark.id) !in ownKeys && mark.id !in synced[book.id].orEmpty()) return@filter true
                if (mark.modified > deletion.modified) {
                    conflicts += StoryConflict.of(book, mark.id, "A ${mark.kind} removed on another device was edited here, so it was kept.", mark.modified)
                    return@filter true
                }
                if (hold(book, mark)) {
                    held++
                    return@filter true
                }
                removed += book to mark
                false
            }
            if (kept.size == book.marks.size) book else book.copy(marks = kept)
        }
        return StoryDeletionResult(merged.copy(books = books), removed, held)
    }

    fun retain(deletions: List<StoryDeletion>, archive: StoryArchive, now: Long): List<StoryDeletion> {
        val books = archive.books.associate { book -> book.id to book.marks.associateBy { it.id } }
        return combine(deletions)
            .filter { deletion ->
                val marks = books[deletion.book] ?: return@filter false
                now - deletion.modified <= RETENTION_MS && (marks[deletion.mark]?.let { it.modified <= deletion.modified } ?: true)
            }
            .sortedByDescending { it.modified }
            .take(LIMIT)
            .sortedWith(compareBy({ it.book }, { it.mark }))
    }

    private fun combine(deletions: List<StoryDeletion>): List<StoryDeletion> =
        deletions.groupBy { it.book to it.mark }.values.map { group -> group.maxBy { it.modified } }
}
