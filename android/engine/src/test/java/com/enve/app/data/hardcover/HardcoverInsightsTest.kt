package com.enve.app.data.hardcover

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class HardcoverInsightsTest {
    private val settings = HardcoverInsightsSettings(importGoals = true, friendPicks = true)

    @Test fun privateAndSocialImportsAreOptIn() {
        val defaults = HardcoverInsightsSettings()
        assertFalse(defaults.importReviews)
        assertFalse(defaults.friendPicks)
        assertFalse(defaults.importGoals)
        assertFalse(defaults.notifyAvailable)
    }

    private val key: (Book) -> String = { it.hardcoverLocalKey() }

    private fun local(id: String, title: String, type: AppMediaType = AppMediaType.EBOOK, series: String? = null, number: String? = null, author: String? = null) =
        Book(id = id, title = title, mediaType = type, source = BookSource.LOCAL, seriesName = series, seriesNumber = number, author = author)

    private fun match(book: Book, remoteId: Int?) =
        HardcoverCandidate(key = book.hardcoverLocalKey(), remoteId = remoteId, alternatives = emptyList(), reason = "test", confident = true)

    private fun read(id: Int, finished: String?) = HardcoverTransferRead(id = id, started = null, finished = finished)

    private fun report(
        remote: List<HardcoverTransferBook>,
        books: List<Book> = emptyList(),
        matches: List<HardcoverCandidate> = emptyList(),
        settings: HardcoverInsightsSettings = this.settings,
        previous: Set<Int>? = null,
    ) = HardcoverInsights.report(HardcoverInsights.history(remote, settings), books, matches, settings, previous, key)

    @Test
    fun countsRereadsYearsAndUnownedReads() {
        val remote = listOf(
            HardcoverTransferBook(id = 1, title = "Dune", status = 3, rating = 4.5, reads = listOf(read(1, "2025-03-02"), read(2, "2026-07-14T10:00:00Z"))),
            HardcoverTransferBook(id = 2, title = "Emma", status = 3, rating = 3.0, reads = listOf(read(3, "2026-07-01"))),
        )
        val dune = local("a", "Dune")
        val result = report(remote, listOf(dune), listOf(match(dune, 1)))

        assertEquals(2, result.totals.finished)
        assertEquals(1, result.totals.rereads)
        assertEquals(1, result.totals.readElsewhere)
        assertEquals(3.75, result.totals.averageRating!!, 0.001)
        assertEquals(listOf(2026, 2025), result.years.map { it.year })
        assertEquals(2, result.years.first().months[6])
        assertEquals(LocalDate.of(2026, 7, 14), result.recent.first().finishedDates.last())
    }

    @Test
    fun groupsMultipleFormatsUnderOneWork() {
        val ebook = local("e", "Piranesi")
        val audio = local("b", "Piranesi", AppMediaType.AUDIOBOOK)
        val result = report(
            listOf(HardcoverTransferBook(id = 9, title = "Piranesi", status = 1)),
            listOf(ebook, audio),
            listOf(match(ebook, 9), match(audio, 9)),
        )

        assertEquals(1, result.wantAvailable.size)
        assertEquals(2, result.wantAvailable.single().local.size)
        assertTrue(result.wishList.isEmpty())
    }

    @Test
    fun splitsWantIntoAvailableAndWishListAndHonoursAvailableOnly() {
        val owned = local("o", "Owned")
        val remote = listOf(
            HardcoverTransferBook(id = 1, title = "Owned", status = 1),
            HardcoverTransferBook(id = 2, title = "Wished", status = 1),
        )
        val all = report(remote, listOf(owned), listOf(match(owned, 1)))
        assertEquals(listOf("Owned"), all.wantAvailable.map { it.title })
        assertEquals(listOf("Wished"), all.wishList.map { it.title })

        val filtered = report(remote, listOf(owned), listOf(match(owned, 1)), settings.copy(availableOnly = true))
        assertTrue(filtered.wishList.isEmpty())
    }

    @Test
    fun reportsNewlyAvailableOnlyAgainstPreviousScan() {
        val owned = local("o", "Owned")
        val remote = listOf(
            HardcoverTransferBook(id = 1, title = "Owned", status = 1),
            HardcoverTransferBook(id = 2, title = "Listed", lists = listOf("Summer")),
        )
        val listed = local("l", "Listed")
        val matches = listOf(match(owned, 1), match(listed, 2))

        assertTrue(report(remote, listOf(owned, listed), matches, previous = null).newlyAvailable.isEmpty())
        assertEquals(listOf("Listed"), report(remote, listOf(owned, listed), matches, previous = setOf(1)).newlyAvailable.map { it.title })
        assertEquals(setOf(1, 2), report(remote, listOf(owned, listed), matches).availableIds)
    }

    @Test
    fun buildsCollectionsFromListsAndFiltersFinished() {
        val remote = listOf(
            HardcoverTransferBook(id = 1, title = "Done", status = 3, lists = listOf("Favourites")),
            HardcoverTransferBook(id = 2, title = "Later", lists = listOf("Favourites")),
        )
        val collection = report(remote, settings = settings.copy(hideFinished = true)).collections.single()

        assertEquals("Favourites", collection.name)
        assertEquals(listOf("Later"), collection.items.map { it.title })
        assertTrue(report(remote, settings = settings.copy(importLists = false)).collections.isEmpty())
    }

    @Test
    fun findsMissingVolumesAndNextUnreadInSeries() {
        val third = local("3", "Book Three", series = "Saga", number = "3")
        val remote = listOf(
            HardcoverTransferBook(id = 1, title = "Book One", series = "Saga", seriesNumber = 1.0, status = 3),
            HardcoverTransferBook(id = 4, title = "Book Four", series = "Saga", seriesNumber = 4.0, status = 1),
        )
        val series = report(remote, listOf(third)).series.single()

        assertEquals(listOf(2, 4), series.missing)
        assertEquals("Book Three", series.next?.title)
        assertTrue(series.next!!.available)
        assertFalse(series.complete)
    }

    @Test
    fun marksSeriesCompleteWhenEveryVolumeIsRead() {
        val remote = listOf(
            HardcoverTransferBook(id = 1, title = "One", series = "Duo", seriesNumber = 1.0, status = 3),
            HardcoverTransferBook(id = 2, title = "Two", series = "Duo", seriesNumber = 2.0, reads = listOf(read(1, "2024-01-01"))),
        )
        val series = report(remote).series.single()

        assertTrue(series.complete)
        assertNull(series.next)
    }

    @Test
    fun recommendsUnreadLocalBooksByHighlyRatedAuthors() {
        val unread = local("u", "New Book", author = "Le Guin, Ursula")
        val other = local("x", "Unrelated", author = "Someone Else")
        val result = report(
            listOf(HardcoverTransferBook(id = 1, title = "Earthsea", author = "Le Guin", status = 3, rating = 5.0)),
            listOf(unread, other),
        )

        assertEquals(listOf("New Book"), result.recommendations.map { it.title })
    }

    @Test
    fun recommendsUnreadLocalBooksRatedHighlyByFollowedUsers() {
        val shelved = local("s", "Shelved")
        val unshelved = local("u", "Unshelved")
        val finished = local("f", "Finished")
        val remote = listOf(
            HardcoverTransferBook(id = 1, title = "Shelved", status = 1),
            HardcoverTransferBook(id = 3, title = "Finished", status = 3),
        )
        val matches = listOf(match(shelved, 1), match(unshelved, 2), match(finished, 3))
        val ratings = listOf(
            HardcoverFriendRating(bookId = 1, userId = 7, username = "ana", rating = 4.0),
            HardcoverFriendRating(bookId = 2, userId = 7, username = "ana", rating = 4.5),
            HardcoverFriendRating(bookId = 2, userId = 9, username = "cy", rating = 5.0),
            HardcoverFriendRating(bookId = 3, userId = 9, username = "cy", rating = 5.0),
            HardcoverFriendRating(bookId = 4, userId = 9, username = "cy", rating = 5.0),
        )
        val history = HardcoverInsights.history(remote, settings)
        val result = HardcoverInsights.report(history, listOf(shelved, unshelved, finished), matches, settings, null, key, friendRatings = ratings)

        assertEquals(setOf(1, 2), HardcoverInsights.friendCandidates(history, matches))
        assertEquals(listOf("Unshelved", "Shelved"), result.friendPicks.map { it.item.title })
        assertEquals(listOf("cy", "ana"), result.friendPicks.first().friends)
        assertEquals(4.75, result.friendPicks.first().averageRating, 0.001)
        assertEquals(2, result.friendPicks.first().item.remoteId)
        assertTrue(result.friendPicks.all { it.item.available })

        val disabled = HardcoverInsights.report(history, listOf(shelved, unshelved), matches, settings.copy(friendPicks = false), null, key, friendRatings = ratings)
        assertTrue(disabled.friendPicks.isEmpty())
    }

    @Test
    fun includesGoalsOnlyWhenEnabled() {
        val goals = listOf(HardcoverGoalRecord(id = 1, year = 2025, target = 20, progress = 22, archived = true))
        val history = HardcoverInsights.history(emptyList(), settings)

        assertEquals(goals, HardcoverInsights.report(history, emptyList(), emptyList(), settings, null, key, goals = goals).goals)
        assertTrue(HardcoverInsights.report(history, emptyList(), emptyList(), settings.copy(importGoals = false), null, key, goals = goals).goals.isEmpty())
    }

    @Test
    fun respectsImportCategories() {
        val remote = listOf(HardcoverTransferBook(id = 1, title = "A", status = 3, rating = 4.0, reads = listOf(read(1, "2024-02-02"))))
        val entry = HardcoverInsights.history(remote, settings.copy(importHistory = false, importRatings = false)).single()

        assertNull(entry.status)
        assertNull(entry.rating)
        assertTrue(entry.reads.isEmpty())
        assertTrue(HardcoverInsights.history(listOf(HardcoverTransferBook(id = 2, title = "W", status = 1)), settings.copy(importWant = false)).isEmpty())
    }

    @Test
    fun importsReviewsWithoutOverwritingEditedNotes() {
        val remote = listOf(
            HardcoverTransferBook(id = 1, title = "A", review = "Updated"),
            HardcoverTransferBook(id = 2, title = "B", review = "Fresh"),
            HardcoverTransferBook(id = 3, title = "C", review = "Changed"),
        )
        val existing = mapOf(
            1 to HardcoverPrivateNote("Original", "Original", 1L),
            3 to HardcoverPrivateNote("My edit", "Old", 1L),
        )
        val notes = HardcoverInsights.notes(remote, existing, 5L)

        assertEquals("Updated", notes.getValue(1).text)
        assertEquals("Fresh", notes.getValue(2).text)
        assertEquals("My edit", notes.getValue(3).text)
        assertTrue(HardcoverInsights.reviewChanged(notes.getValue(3), "Changed"))
        assertFalse(HardcoverInsights.reviewChanged(notes.getValue(1), "Updated"))
    }

    @Test
    fun parsesDatesAndTimestamps() {
        assertEquals(LocalDate.of(2026, 1, 5), HardcoverInsights.date("2026-01-05T12:00:00+00:00"))
        assertNull(HardcoverInsights.date("2026"))
        assertNull(HardcoverInsights.date("not-a-date"))
    }
}
