package com.enve.hearth.library

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryShelfModelTest {
    private val wide = ShelfMetrics(rowWidth = 10_000f, bookHeight = 152f, gap = 2f, thicknessScale = 1f)
    private val phone = shelfMetrics(contentWidth = 296f, fontScale = 1f)

    private fun book(
        id: String,
        title: String = "Book $id",
        author: String? = "Author $id",
        cover: String? = "https://example.test/$id.jpg",
        mediaType: AppMediaType = AppMediaType.AUDIOBOOK,
        lastReadTime: Long = 0L,
        readProgress: Float = 0f,
        isFinished: Boolean = false,
    ) = Book(
        id = id,
        title = title,
        author = author,
        coverUrl = cover,
        mediaType = mediaType,
        lastReadTime = lastReadTime,
        readProgress = readProgress,
        isFinished = isFinished,
    )

    private fun rowWidth(row: ShelfRow, metrics: ShelfMetrics): Float =
        row.books.sumOf { book ->
            val width = if (book.uniqueKey == row.faceOutKey) faceOutWidth(book, metrics) else spineThickness(book, metrics) * row.spineScale
            width.toDouble()
        }.toFloat() + (row.books.size - 1) * metrics.gap

    @Test
    fun missingOrDamagedPreferencesKeepTheGridDefault() {
        val defaults = LibraryShelfPrefs(LibraryLayout.GRID, ShelfStyle.MIXED, emptyList())
        assertEquals(defaults, decodeLibraryShelfPrefs(""))
        assertEquals(defaults, decodeLibraryShelfPrefs("{not json"))
        assertEquals(defaults, decodeLibraryShelfPrefs("""{"layout":"CAROUSEL","style":"STACKS","later":true}"""))
    }

    @Test
    fun preferencesSurviveARoundTrip() {
        val saved = LibraryShelfPrefs(LibraryLayout.BOOKSHELF, ShelfStyle.SPINES, listOf("c1:a", "LOCAL:b"))
        assertEquals(saved, decodeLibraryShelfPrefs(encodeLibraryShelfPrefs(saved)))
    }

    @Test
    fun featuringTogglesAndDropsTheOldestBeyondTheCap() {
        val featured = LibraryShelfPrefs().togglingFeatured("a").togglingFeatured("b")
        assertEquals(listOf("a", "b"), featured.featured)
        assertEquals(listOf("b"), featured.togglingFeatured("a").featured)
        val full = (1..500).fold(LibraryShelfPrefs()) { prefs, index -> prefs.togglingFeatured("k$index") }
        val overflowed = full.togglingFeatured("new")
        assertEquals(500, overflowed.featured.size)
        assertEquals("k2", overflowed.featured.first())
        assertEquals("new", overflowed.featured.last())
    }

    @Test
    fun finishedBooksIgnoreStoredPositions() {
        val progress = shelfProgress(book("a", readProgress = 0.4f, isFinished = true))
        assertEquals(ShelfProgress(ShelfProgressKind.FINISHED), progress)
        assertEquals("Finished", progress.label)
    }

    @Test
    fun completedAudioPreservesUnfinishedText() {
        val paired = book("pair", isFinished = true).copy(hasEbook = true, epubProgress = 0.4f)
        assertEquals(ShelfProgress(ShelfProgressKind.READING, readFraction = 0.4f), shelfProgress(paired))
    }

    @Test
    fun ebookProgressIsReading() {
        val progress = shelfProgress(book("a", mediaType = AppMediaType.EBOOK).copy(epubProgress = 0.42f))
        assertEquals(ShelfProgressKind.READING, progress.kind)
        assertEquals(42, progress.readPercent)
        assertNull(progress.listenPercent)
        assertEquals("Reading, 42 percent read", progress.label)
    }

    @Test
    fun audiobookPositionIsListening() {
        val progress = shelfProgress(book("a").copy(duration = 1_000L, currentTime = 300L))
        assertEquals(ShelfProgressKind.LISTENING, progress.kind)
        assertEquals(30, progress.listenPercent)
        assertEquals("Listening, 30 percent heard", progress.label)
    }

    @Test
    fun bothMediumsReportBothPercentages() {
        val audiobook = book("a").copy(duration = 1_000L, currentTime = 300L, hasEbook = true, epubProgress = 0.42f)
        val ebook = book("b", mediaType = AppMediaType.EBOOK)
            .copy(epubProgress = 0.42f, hasAudio = true, duration = 1_000L, currentTime = 300L)
        listOf(audiobook, ebook).forEach { both ->
            val progress = shelfProgress(both)
            assertEquals(ShelfProgressKind.BOTH, progress.kind)
            assertEquals("Reading and listening, 42 percent read, 30 percent heard", progress.label)
        }
    }

    @Test
    fun startedStatusWithoutAPositionStillShowsItsMedium() {
        val reading = shelfProgress(book("a", mediaType = AppMediaType.EBOOK).copy(readStatus = ReadStatus.IN_PROGRESS))
        assertEquals(ShelfProgress(ShelfProgressKind.READING), reading)
        assertEquals("Reading", reading.label)
        assertEquals(ShelfProgressKind.LISTENING, shelfProgress(book("b").copy(readStatus = ReadStatus.IN_PROGRESS)).kind)
        assertEquals(ShelfProgress(ShelfProgressKind.NONE), shelfProgress(book("c")))
        assertNull(shelfProgress(book("c")).label)
    }

    @Test
    fun accessibleLabelCarriesTitleAuthorProgressAndFeature() {
        val dune = book("a", title = "Dune", author = "Frank Herbert", mediaType = AppMediaType.EBOOK).copy(epubProgress = 0.42f)
        assertEquals(
            "Dune, by Frank Herbert, Reading, 42 percent read, Featured on shelf",
            shelfBookLabel(dune, shelfProgress(dune), featured = true),
        )
        assertEquals("Untitled", shelfBookLabel(book("b", title = "Untitled", author = " "), ShelfProgress(ShelfProgressKind.NONE), false))
    }

    @Test
    fun spinesShowASurnameWhenItFits() {
        assertEquals("Herbert", spineAuthorLabel("Frank Herbert"))
        assertEquals("Le Guin", spineAuthorLabel("Ursula K. Le Guin"))
        assertEquals("Tolkien", spineAuthorLabel("Tolkien, J. R. R."))
        assertEquals("King", spineAuthorLabel("Martin Luther King Jr."))
        assertEquals("Sanderson", spineAuthorLabel("Brandon Sanderson, Robert Jordan"))
        assertEquals("Gaiman", spineAuthorLabel("Neil Gaiman & Terry Pratchett"))
        assertEquals("Homer", spineAuthorLabel("Homer"))
    }

    @Test
    fun spinesFallBackToInitialsForLongSurnames() {
        assertEquals("AS", spineAuthorLabel("Aleksandr Solzhenitsyn"))
        assertEquals("CNA", spineAuthorLabel("Chimamanda Ngozi Adichie", maxChars = 6))
        assertEquals("JRRT", spineAuthorLabel("Tolkien, J. R. R.", maxChars = 4))
        assertNull(spineAuthorLabel(null))
        assertNull(spineAuthorLabel("  "))
    }

    @Test
    fun clothIsStablePerTitleAndStaysLegible() {
        val first = book("a", title = "Middlemarch", author = "George Eliot")
        assertEquals(spineCloth(first), spineCloth(first.copy(id = "other", connectionId = "c2")))
        (1..300).map { spineCloth(book("$it", title = "Title $it")) }.forEach { cloth ->
            assertTrue(cloth.hue in 0f..360f)
            assertTrue(if (cloth.pale) cloth.lightness >= 0.7f else cloth.lightness <= 0.36f)
        }
    }

    @Test
    fun metricsGrowWithWidthAndClampLargeType() {
        assertEquals(152f, shelfMetrics(296f, 1f).bookHeight)
        assertEquals(184f, shelfMetrics(600f, 1f).bookHeight)
        assertEquals(212f, shelfMetrics(900f, 1f).bookHeight)
        val large = shelfMetrics(296f, 1.3f)
        assertTrue(large.bookHeight > 152f && large.thicknessScale > 1f)
        assertEquals(large, shelfMetrics(296f, 2f))
    }

    @Test
    fun rowsKeepEveryBookInOrderWithinTheShelfWidth() {
        val books = (1..60).map { book("b$it", mediaType = if (it % 3 == 0) AppMediaType.EBOOK else AppMediaType.AUDIOBOOK) }
        ShelfStyle.entries.forEach { style ->
            val rows = shelfRows(books, phone, style, emptyList())
            assertEquals(books, rows.flatMap(ShelfRow::books))
            assertTrue(rows.size > 1)
            assertEquals(rows.size, rows.map(ShelfRow::key).distinct().size)
            rows.forEach { row ->
                assertTrue(rowWidth(row, phone) <= phone.rowWidth + 0.01f)
                assertTrue(row.spineScale in 1f..1.18f)
                assertEquals(style == ShelfStyle.MIXED, row.faceOutKey != null)
            }
            assertEquals(rows, shelfRows(books, phone, style, emptyList()))
        }
    }

    @Test
    fun spinesOnlyNeverTurnsACoverOut() {
        val books = listOf(book("a", lastReadTime = 9L, readProgress = 0.5f), book("b"))
        assertNull(shelfRows(books, wide, ShelfStyle.SPINES, listOf(books[1].uniqueKey)).single().faceOutKey)
    }

    @Test
    fun featuredBookBeatsRecentActivity() {
        val recent = book("a", lastReadTime = 900L, readProgress = 0.5f)
        val featured = book("b", cover = null)
        val row = shelfRows(listOf(recent, featured, book("c")), wide, ShelfStyle.MIXED, listOf(featured.uniqueKey)).single()
        assertEquals(featured.uniqueKey, row.faceOutKey)
    }

    @Test
    fun latestFeaturedBookWinsWithinARow() {
        val books = listOf(book("a"), book("b"), book("c"))
        val row = shelfRows(books, wide, ShelfStyle.MIXED, listOf(books[2].uniqueKey, books[0].uniqueKey)).single()
        assertEquals(books[0].uniqueKey, row.faceOutKey)
    }

    @Test
    fun mostRecentUnfinishedBookIsTurnedOutNext() {
        val older = book("a", lastReadTime = 100L, readProgress = 0.2f)
        val newer = book("b", lastReadTime = 200L, readProgress = 0.6f)
        val finished = book("c", lastReadTime = 999L, readProgress = 1f, isFinished = true)
        val untouched = book("d", lastReadTime = 500L)
        val row = shelfRows(listOf(older, finished, untouched, newer), wide, ShelfStyle.MIXED, emptyList()).single()
        assertEquals(newer.uniqueKey, row.faceOutKey)
    }

    @Test
    fun fallbackPrefersArtworkThenUsesAGeneratedJacket() {
        val books = listOf(book("a", cover = null), book("b"), book("c", cover = " "), book("d"))
        val chosen = shelfRows(books, wide, ShelfStyle.MIXED, emptyList()).single().faceOutKey
        assertTrue(chosen == books[1].uniqueKey || chosen == books[3].uniqueKey)
        assertEquals(chosen, shelfRows(books.reversed(), wide, ShelfStyle.MIXED, emptyList()).single().faceOutKey)
        assertTrue(shelfRows(listOf(books[0], books[2]), wide, ShelfStyle.MIXED, emptyList()).single().faceOutKey != null)
    }

    @Test
    fun anchorFollowsTheBookToItsRow() {
        val books = (1..60).map { book("b$it") }
        val rows = shelfRows(books, phone, ShelfStyle.MIXED, emptyList())
        val target = rows[2].books.last()
        assertEquals(rows[2].key, shelfAnchorRowKey(rows, bookGridKey(target)))
        assertFalse(rows[2].key == rows[1].key)
        assertNull(shelfAnchorRowKey(rows, "missing"))
        assertNull(shelfAnchorRowKey(rows, null))
    }
}
