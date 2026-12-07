package com.enve.hearth.home

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.KavitaShelfPage
import com.enve.engine.library.KavitaShelfUnsupportedException
import com.enve.engine.library.KavitaWantToReadSeries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KavitaShelfPagerTest {
    private fun pager(scope: CoroutineScope, load: suspend (String, Int) -> KavitaShelfPage<String>) =
        KavitaShelfPager(scope, failure = "failed", key = { it }, load = load)

    private suspend fun settle() = repeat(10) { yield() }

    @Test
    fun firstPageLoadsEveryConnectionAndLoadMoreFollowsOnlyOpenPages() = runBlocking {
        val calls = mutableListOf<Pair<String, Int>>()
        val pager = pager(this) { connection, page ->
            calls += connection to page
            when (connection to page) {
                "a" to 1 -> KavitaShelfPage(listOf("a1", "a2"), nextPage = 2)
                "a" to 2 -> KavitaShelfPage(listOf("a3"))
                else -> KavitaShelfPage(listOf("b1"))
            }
        }

        pager.submit(listOf("a", "b"))
        settle()
        assertEquals(listOf("a1", "a2", "b1"), pager.state.value.items)
        assertTrue(pager.state.value.hasMore)

        pager.loadMore()
        settle()
        assertEquals(listOf("a1", "a2", "b1", "a3"), pager.state.value.items)
        assertFalse(pager.state.value.hasMore)
        assertEquals(listOf("a" to 1, "b" to 1, "a" to 2), calls)

        pager.loadMore()
        settle()
        assertEquals(3, calls.size)
    }

    @Test
    fun aPageThatAddsNothingNewEndsPaging() = runBlocking {
        val pager = pager(this) { _, page -> KavitaShelfPage(listOf("same"), nextPage = page + 1) }

        pager.submit(listOf("a"))
        settle()
        assertTrue(pager.state.value.hasMore)

        pager.loadMore()
        settle()
        assertEquals(listOf("same"), pager.state.value.items)
        assertFalse(pager.state.value.hasMore)
    }

    @Test
    fun aFailedConnectionKeepsOtherResultsAndRetriesItsOwnPage() = runBlocking {
        var failing = true
        val calls = mutableListOf<Pair<String, Int>>()
        val pager = pager(this) { connection, page ->
            calls += connection to page
            if (connection == "b" && failing) error("offline")
            KavitaShelfPage(listOf("$connection$page"))
        }

        pager.submit(listOf("a", "b"))
        settle()
        assertEquals(listOf("a1"), pager.state.value.items)
        assertEquals("failed", pager.state.value.error)

        failing = false
        pager.retry()
        settle()
        assertEquals(listOf("a1", "b1"), pager.state.value.items)
        assertNull(pager.state.value.error)
        assertEquals(listOf("a" to 1, "b" to 1, "b" to 1), calls)
    }

    @Test
    fun aServerWithoutTheShelfIsHiddenInsteadOfReportedAsAnError() = runBlocking {
        val pager = pager(this) { _, _ -> throw KavitaShelfUnsupportedException() }

        pager.submit(listOf("a"))
        settle()

        assertNull(pager.state.value.error)
        assertFalse(pager.state.value.showsOnHome)
        assertFalse(pager.state.value.loading)
    }

    @Test
    fun removingEveryConnectionClearsTheShelf() = runBlocking {
        val pager = pager(this) { connection, _ -> KavitaShelfPage(listOf(connection)) }
        pager.submit(listOf("a"))
        settle()

        pager.submit(emptyList())
        settle()

        assertEquals(KavitaShelfState<String>(), pager.state.value)
    }

    @Test
    fun reusingAConnectionIdAfterAScopeChangeClearsItsOldItems() = runBlocking {
        var item = "old account"
        val pager = pager(this) { _, _ -> KavitaShelfPage(listOf(item)) }
        pager.submit(listOf("a"))
        settle()
        assertEquals(listOf("old account"), pager.state.value.items)

        item = "new account"
        pager.submit(listOf("a"), reloadIfUnchanged = true)
        assertTrue(pager.state.value.items.isEmpty())
        settle()
        assertEquals(listOf("new account"), pager.state.value.items)
    }

    @Test
    fun aSeriesOpensItsIssuesInTheGivenOrder() {
        val books = listOf("9", "2", "5").map { Book(id = it, title = "Issue $it", source = BookSource.KAVITA) }

        val entries = kavitaSeriesEntries(KavitaWantToReadSeries("c", 7, "Saga", null, books))

        assertEquals(books, entries.map { it.book })
        assertEquals(listOf("Issue 9", "Issue 2", "Issue 5"), entries.map { it.title })
    }
}
