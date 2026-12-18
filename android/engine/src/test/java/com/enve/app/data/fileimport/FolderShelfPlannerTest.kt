package com.enve.app.data.fileimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class FolderShelfPlannerTest {
    private val root = ImportFolder("tree:root", "Books")
    private val fantasy = ImportFolder("tree:fantasy", "Fantasy")
    private val tolkien = ImportFolder("tree:tolkien", "Tolkien")

    private fun file(name: String, vararg folders: ImportFolder, size: Long = 1L, identity: String = "${folders.lastOrNull()?.key}/$name") =
        FolderImportFile(ImportFile(name, size, identity, folders.lastOrNull()) { ByteArrayInputStream(ByteArray(0)) }, folders.toList())

    private fun plan(vararg files: FolderImportFile, grouping: AudioGrouping = AudioGrouping.AUTOMATIC) =
        FolderShelfPlanner.plan(files.toList(), grouping)

    @Test
    fun nestedFoldersBecomeShelvesNamedFromTheChosenFolder() {
        val result = plan(
            file("Loose.epub", root),
            file("Dragons.epub", root, fantasy),
            file("Hobbit.pdf", root, fantasy, tolkien),
        )

        assertEquals(listOf("Books", "Fantasy", "Fantasy / Tolkien"), result.shelves.map { it.name })
        assertEquals(listOf("Hobbit"), result.shelves.last().books.map { it.item.title })
    }

    @Test
    fun audiobookFolderIsTheBookNotAShelf() {
        val dune = ImportFolder("tree:dune", "Dune")
        val result = plan(file("01 Intro.mp3", root, fantasy, dune), file("02 Next.mp3", root, fantasy, dune))

        val shelf = result.shelves.single()
        assertEquals("Fantasy", shelf.name)
        assertEquals("Dune", shelf.books.single().item.title)
        assertFalse(shelf.books.single().titleChanged)
    }

    @Test
    fun pickingTheBookFolderItselfLeavesItOffShelves() {
        val dune = ImportFolder("tree:dune", "Dune")
        val result = plan(file("01 Intro.mp3", dune), file("02 Next.mp3", dune))

        assertNull(result.shelves.single().name)
    }

    @Test
    fun discFoldersMergeIntoOneAudiobookInDiscOrder() {
        val book = ImportFolder("tree:book", "The Long Way")
        val disc1 = ImportFolder("tree:d1", "Disc 1")
        val disc2 = ImportFolder("tree:d2", "Disc 2")
        val disc10 = ImportFolder("tree:d10", "CD10")
        val result = plan(
            file("02.mp3", root, book, disc2),
            file("01.mp3", root, book, disc10),
            file("02.mp3", root, book, disc1),
            file("01.mp3", root, book, disc1),
            file("01.mp3", root, book, disc2),
        )

        val shelf = result.shelves.single()
        val audiobook = shelf.books.single()
        assertEquals("Books", shelf.name)
        assertEquals("The Long Way", audiobook.item.title)
        assertEquals(3, audiobook.discCount)
        assertEquals(
            listOf("tree:d1/01.mp3", "tree:d1/02.mp3", "tree:d2/01.mp3", "tree:d2/02.mp3", "tree:d10/01.mp3"),
            audiobook.item.files.map { it.identity },
        )
    }

    @Test
    fun titledDiscFoldersGroupByTitleAndReportTheRename() {
        val dune1 = ImportFolder("tree:dune1", "Dune - CD1")
        val dune2 = ImportFolder("tree:dune2", "Dune - CD2")
        val hobbit = ImportFolder("tree:hobbit1", "Hobbit (Disc 1 of 2)")
        val result = plan(
            file("a.mp3", root, fantasy, dune1),
            file("a.mp3", root, fantasy, dune2),
            file("a.mp3", root, fantasy, hobbit),
        )

        val books = result.shelves.single { it.name == "Fantasy" }.books
        assertEquals(listOf("Dune", "Hobbit"), books.map { it.item.title })
        assertEquals(listOf(2, 1), books.map { it.discCount })
        assertTrue(books.all { it.titleChanged })
        assertEquals("Dune - CD1", books.first().originalName)
    }

    @Test
    fun separateGroupingKeepsDiscTracksApart() {
        val book = ImportFolder("tree:book", "Book")
        val disc1 = ImportFolder("tree:d1", "Disc 1")
        val result = plan(file("01.mp3", root, book, disc1), file("02.mp3", root, book, disc1), grouping = AudioGrouping.SEPARATE)

        assertEquals(2, result.books.size)
        assertTrue(result.books.all { it.discCount == 0 })
    }

    @Test
    fun wordsContainingCdAreNotDiscs() {
        val abcd = ImportFolder("tree:abcd", "ABCD1")
        val result = plan(file("01 Intro.mp3", root, abcd), file("02 Next.mp3", root, abcd))

        assertEquals(0, result.books.single().discCount)
        assertEquals("ABCD1", result.books.single().item.title)
    }

    @Test
    fun reportsUnsupportedAndDuplicateCopies() {
        val result = plan(
            file("Dune.epub", root, size = 10L),
            file("Dune.epub", root, fantasy, size = 10L),
            file("Dune.epub", root, tolkien, size = 11L),
            file("notes.txt", root, fantasy),
        )

        assertEquals(2, result.books.size)
        assertEquals(
            listOf(
                SkippedImportFile("Dune.epub", "Books / Fantasy", SkipReason.DUPLICATE),
                SkippedImportFile("notes.txt", "Books / Fantasy", SkipReason.UNSUPPORTED),
            ),
            result.skipped,
        )
    }

    @Test
    fun trackNamesShowTheirInferredTitleChange() {
        val result = plan(
            file("Book Chapter 2.mp3", root),
            file("Book Chapter 1.mp3", root),
            file("Other.m4b", root),
        )

        val book = result.books.single { it.item.title == "Book" }
        assertEquals("Book Chapter 1", book.originalName)
        assertTrue(book.titleChanged)
        assertFalse(result.books.single { it.item.title == "Other" }.titleChanged)
    }

    @Test
    fun skipsFilesBeyondTheImportLimit() {
        val files = List(ImportPlanner.MAX_FILES + 2) { file("$it.epub", root) }

        val result = FolderShelfPlanner.plan(files, AudioGrouping.AUTOMATIC)

        assertEquals(ImportPlanner.MAX_FILES, result.books.size)
        assertEquals(List(2) { SkipReason.OVER_LIMIT }, result.skipped.map { it.reason })
    }
}
