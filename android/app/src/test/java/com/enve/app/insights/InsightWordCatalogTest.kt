package com.enve.app.insights

import com.enve.core.data.model.VocabEntry
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class InsightWordCatalogTest {

    private val current = InsightWordSource(
        id = "a",
        title = "Alpha",
        words = 100,
        counts = mapOf("the" to 10, "dragon" to 5, "ember" to 3, "once" to 1),
        forms = mapOf("dragon" to listOf("Dragons", "dragon's")),
    )
    private val other = InsightWordSource(
        id = "b",
        title = "Beta",
        words = 1000,
        counts = mapOf("the" to 100, "dragon" to 1),
        forms = mapOf("dragon" to listOf("dragon", "Dragons")),
    )
    private val zipfs = mapOf("the" to 7.0, "dragon" to 3.5, "once" to 2.0)

    private fun catalog(vararg sources: InsightWordSource) = runBlocking {
        buildInsightWordCatalog("a", sources.toList(), zipfs::get) { it == "the" }
    }

    private fun InsightWordCatalog.words(query: InsightWordQuery) = select(query).map { it.word }

    @Test
    fun book_words_are_ranked_by_count() {
        val catalog = catalog(current, other)
        assertEquals(listOf("the", "dragon", "ember", "once"), catalog.bookWords.map { it.word })
        assertEquals(3, catalog.bookRank("ember"))
        assertEquals(500.0, catalog.bookStat("dragon")!!.perTenK, 1e-9)
    }

    @Test
    fun tabs_select_rare_once_distinctive_and_library_words() {
        val catalog = catalog(current, other)
        assertEquals(listOf("dragon", "once"), catalog.words(InsightWordQuery(tab = InsightWordTab.RARE)))
        assertEquals(listOf("once"), catalog.words(InsightWordQuery(tab = InsightWordTab.ONCE)))
        assertEquals(listOf("dragon", "ember"), catalog.words(InsightWordQuery(tab = InsightWordTab.DISTINCTIVE)))
        assertEquals(listOf("the", "dragon", "ember", "once"), catalog.words(InsightWordQuery(tab = InsightWordTab.LIBRARY)))
        assertEquals(110, catalog.libraryStat("the")!!.count)
        assertEquals(2, catalog.libraryStat("dragon")!!.books)
    }

    @Test
    fun lift_compares_against_other_books() {
        val catalog = catalog(current, other)
        assertEquals((5.0 / 100) / (1.5 / 1000), catalog.bookStat("dragon")!!.lift!!, 1e-9)
        assertTrue(catalog.bookStat("the")!!.lift!! < INSIGHT_DISTINCTIVE_LIFT)
        assertNull(catalog(current).bookStat("dragon")!!.lift)
    }

    @Test
    fun filters_hide_common_search_forms_and_dictionary() {
        val catalog = catalog(current, other)
        assertEquals(listOf("dragon", "ember", "once"), catalog.words(InsightWordQuery(hideCommon = true)))
        assertEquals(listOf("dragon"), catalog.words(InsightWordQuery(text = " DRAGONS ")))
        assertEquals(listOf("dragon"), catalog.words(InsightWordQuery(text = "'s")))
        assertEquals(listOf("the", "ember"), catalog.words(InsightWordQuery(dictionaryWords = setOf("ember", "the"))))
        assertEquals(listOf("Dragons", "dragon's", "dragon"), catalog.forms["dragon"])
    }

    @Test
    fun sorts_by_alphabet_frequency_and_lift() {
        val catalog = catalog(current, other)
        assertEquals(
            listOf("dragon", "ember", "once", "the"),
            catalog.words(InsightWordQuery(sort = InsightWordSort.ALPHABETICAL)),
        )
        assertEquals(
            listOf("the", "dragon", "once", "ember"),
            catalog.words(InsightWordQuery(sort = InsightWordSort.FREQUENCY)),
        )
        assertEquals("ember", catalog.words(InsightWordQuery(sort = InsightWordSort.LIFT)).first())
    }

    @Test
    fun usage_lists_every_book_using_the_word() {
        val catalog = catalog(current, other)
        assertEquals(listOf("a", "b"), catalog.usage("dragon", InsightUsageSort.USES).map { it.bookId })
        assertEquals(listOf("Alpha", "Beta"), catalog.usage("dragon", InsightUsageSort.TITLE).map { it.title })
        assertEquals(listOf(500.0, 10.0), catalog.usage("dragon", InsightUsageSort.RATE).map { it.perTenK })
        assertEquals(listOf("a"), catalog.usage("ember", InsightUsageSort.USES).map { it.bookId })
    }

    @Test
    fun curves_span_first_to_last_rank() {
        val catalog = catalog(current, other)
        assertEquals(1, catalog.bookCurve.first().rank)
        assertEquals(catalog.bookWords.size, catalog.bookCurve.last().rank)
        assertEquals(catalog.libraryWords.size, catalog.libraryCurve.last().rank)
    }

    @Test
    fun cloud_weights_by_log_count_in_alphabetical_order() {
        val catalog = catalog(current, other)
        val cloud = catalog.cloud(catalog.bookWords, 3)
        assertEquals(listOf("dragon", "ember", "the"), cloud.map { it.first.word })
        assertEquals(1f, cloud.first { it.first.word == "the" }.second, 1e-6f)
        assertEquals(0f, cloud.first { it.first.word == "ember" }.second, 1e-6f)
    }

    @Test(expected = CancellationException::class)
    fun build_stops_when_cancelled() {
        runBlocking {
            coroutineContext.cancel()
            buildInsightWordCatalog("a", listOf(current, other), zipfs::get) { false }
        }
    }

    @Test
    fun collections_group_by_language_book_and_rarity() {
        val entries = listOf(
            VocabEntry(id = "1", bookStableId = "a", word = "Dragon", sentence = "", studyBox = 5),
            VocabEntry(id = "2", bookStableId = "a", word = "the", sentence = ""),
            VocabEntry(id = "3", bookStableId = "x", word = "chat", sentence = "", sourceLanguage = "fr"),
        )
        val collections = insightStudyCollections(
            entries = entries,
            language = "en",
            titles = linkedMapOf("a" to "Alpha", "b" to "Beta"),
            zipf = zipfs::get,
            zipfSupported = true,
            now = 0L,
        )
        val languages = collections.filter { it.kind == InsightCollectionKind.LANGUAGE }
        assertEquals(listOf(insightLanguageName("en"), insightLanguageName("fr")), languages.map { it.title })
        assertEquals(setOf("1", "2"), languages.first().entryIds)
        assertEquals(1, languages.first().learned)

        val books = collections.filter { it.kind == InsightCollectionKind.BOOK }
        assertEquals(listOf("Alpha"), books.map { it.title })

        val rarity = collections.filter { it.kind == InsightCollectionKind.RARITY }
        assertEquals(listOf(setOf("1"), setOf("2")), rarity.map { it.entryIds })

        val unsupported = insightStudyCollections(entries, "en", mapOf("a" to "Alpha"), zipfs::get, false, 0L)
        assertTrue(unsupported.none { it.kind == InsightCollectionKind.RARITY })
    }
}
