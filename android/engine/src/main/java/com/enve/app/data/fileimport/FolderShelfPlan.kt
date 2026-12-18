package com.enve.app.data.fileimport

import com.enve.core.data.importing.AudiobookFileGrouping

class FolderImportFile(val file: ImportFile, val folders: List<ImportFolder>)

enum class SkipReason { UNSUPPORTED, DUPLICATE, OVER_LIMIT }

data class SkippedImportFile(val name: String, val location: String, val reason: SkipReason)

class ShelfBook(val item: ImportItem, val originalName: String, val discCount: Int) {
    val titleChanged: Boolean get() = originalName != item.title
}

class PlannedShelf(val name: String?, val books: List<ShelfBook>)

class FolderShelfPlan(val shelves: List<PlannedShelf>, val skipped: List<SkippedImportFile>) {
    val books: List<ShelfBook> get() = shelves.flatMap { it.books }
}

object FolderShelfPlanner {
    private val discPattern = Regex(
        """^(.*?)[\s._\-(\[]*\b(?:disc|disk|cd)\s*[-_.#]?\s*(\d{1,3})(?:\s*(?:of|/)\s*\d{1,3})?[)\]]?\s*$""",
        RegexOption.IGNORE_CASE,
    )

    fun plan(files: List<FolderImportFile>, grouping: AudioGrouping): FolderShelfPlan {
        val skipped = mutableListOf<SkippedImportFile>()
        val accepted = mutableListOf<FolderImportFile>()
        val identities = HashSet<String>()
        val copies = HashSet<String>()
        for (candidate in files) {
            val file = candidate.file
            val reason = when {
                file.kind == null -> SkipReason.UNSUPPORTED
                file.identity?.let(identities::add) == false -> SkipReason.DUPLICATE
                isStandalone(file) && file.sizeBytes > 0L && !copies.add("${file.name.lowercase()}\n${file.sizeBytes}") -> SkipReason.DUPLICATE
                accepted.size >= ImportPlanner.MAX_FILES -> SkipReason.OVER_LIMIT
                else -> null
            }
            if (reason == null) accepted += candidate else skipped += SkippedImportFile(file.name, location(candidate.folders), reason)
        }

        val discMembers = if (grouping == AudioGrouping.SEPARATE) emptyList() else accepted.filter { candidate ->
            candidate.file.kind == ImportedFileKind.AUDIO && candidate.folders.size >= 2 && disc(candidate.folders.last().name) != null
        }
        val placements = discMembers
            .groupBy { candidate ->
                candidate.folders[candidate.folders.size - 2].key to disc(candidate.folders.last().name)?.title?.lowercase()
            }
            .values
            .map(::discPlacement)
            .toMutableList()

        val remaining = accepted - discMembers.toSet()
        val byFile = remaining.associateBy { it.file }
        ImportPlanner.plan(remaining.map { it.file }, grouping).forEach { item ->
            val folders = byFile.getValue(item.files.first()).folders
            val ownFolder = folders.lastOrNull()?.name?.trim()?.equals(item.title.trim(), ignoreCase = true) == true
            val originalName = when {
                item.files.size == 1 -> ImportableFormats.stem(item.files.single().name)
                ownFolder -> item.title
                else -> ImportableFormats.stem(item.files.first().name)
            }
            placements += Placement(ShelfBook(item, originalName, discCount = 0), if (ownFolder) folders.dropLast(1) else folders)
        }

        val shelves = placements
            .groupBy { shelfName(it.shelfPath) }
            .map { (name, books) -> PlannedShelf(name, books.map { it.book }.sortedBy { it.item.title.lowercase() }) }
            .sortedWith(compareBy<PlannedShelf> { it.name == null }.thenBy { it.name?.lowercase() })
        return FolderShelfPlan(shelves, skipped)
    }

    private fun discPlacement(members: List<FolderImportFile>): Placement {
        val discFolders = members.groupBy { it.folders.last().key }.values
            .sortedWith(compareBy({ disc(it.first().folders.last().name)?.number }, { it.first().folders.last().name.lowercase() }))
        val first = discFolders.first().first()
        val parentPath = first.folders.dropLast(1)
        val prefix = disc(first.folders.last().name)?.title
        val tracks = discFolders.flatMap { folder -> AudiobookFileGrouping.sorted(folder.map { it.file }, ImportFile::name) }
        val item = ImportItem.Audiobook(prefix ?: parentPath.last().name, tracks)
        return Placement(
            book = ShelfBook(item, originalName = prefix?.let { first.folders.last().name } ?: item.title, discCount = discFolders.size),
            shelfPath = if (prefix == null) parentPath.dropLast(1) else parentPath,
        )
    }

    private fun isStandalone(file: ImportFile): Boolean =
        file.kind == ImportedFileKind.EBOOK || file.extension == "m4b"

    private fun disc(folderName: String): Disc? {
        val match = discPattern.matchEntire(folderName.trim()) ?: return null
        val title = match.groupValues[1].trim().trimEnd('-', '_', '.', ',', ':').trim().takeIf { it.isNotEmpty() }
        return Disc(match.groupValues[2].toInt(), title)
    }

    private fun shelfName(path: List<ImportFolder>): String? {
        val names = path.map { it.name.trim() }.filter { it.isNotEmpty() }
        return when (names.size) {
            0 -> null
            1 -> names.single()
            else -> names.drop(1).joinToString(" / ")
        }
    }

    private fun location(folders: List<ImportFolder>): String = folders.joinToString(" / ") { it.name }

    private class Disc(val number: Int, val title: String?)

    private class Placement(val book: ShelfBook, val shelfPath: List<ImportFolder>)
}
