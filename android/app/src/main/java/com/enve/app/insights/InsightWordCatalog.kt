package com.enve.app.insights

import com.enve.core.data.model.VocabEntry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max

internal const val INSIGHT_RARE_ZIPF = 4.0
internal const val INSIGHT_DISTINCTIVE_LIFT = 2.0
private const val DISTINCTIVE_MIN_COUNT = 3
private const val CURVE_STEP = 1.04

internal enum class InsightWordTab(val label: String) {
    FREQUENT("Frequent"),
    RARE("Rare"),
    ONCE("Once"),
    DISTINCTIVE("Distinctive"),
    LIBRARY("Library"),
}

internal enum class InsightWordSort(val label: String) {
    COUNT("Count"),
    ALPHABETICAL("A–Z"),
    FREQUENCY("Frequency"),
    LIFT("Lift"),
}

internal enum class InsightUsageSort { TITLE, USES, RATE }

internal data class InsightWordSource(
    val id: String,
    val title: String,
    val words: Int,
    val counts: Map<String, Int>,
    val forms: Map<String, List<String>>,
)

internal data class InsightWordStat(
    val word: String,
    val count: Int,
    val perTenK: Double,
    val zipf: Double?,
    val lift: Double?,
    val books: Int,
    val common: Boolean,
)

internal data class InsightWordQuery(
    val tab: InsightWordTab = InsightWordTab.FREQUENT,
    val sort: InsightWordSort = InsightWordSort.COUNT,
    val text: String = "",
    val hideCommon: Boolean = false,
    val dictionaryWords: Set<String>? = null,
)

internal data class InsightWordUsage(
    val bookId: String,
    val title: String,
    val count: Int,
    val perTenK: Double,
)

internal data class InsightCurvePoint(val rank: Int, val perTenK: Double)

internal class InsightWordCatalog(
    val bookWords: List<InsightWordStat>,
    val libraryWords: List<InsightWordStat>,
    val forms: Map<String, List<String>>,
    private val sources: List<InsightWordSource>,
) {
    private val bookIndex = bookWords.withIndex().associate { it.value.word to it.index }
    private val libraryIndex = libraryWords.withIndex().associate { it.value.word to it.index }

    val bookCurve: List<InsightCurvePoint> = curve(bookWords)
    val libraryCurve: List<InsightCurvePoint> = curve(libraryWords)

    fun bookStat(word: String): InsightWordStat? = bookIndex[word]?.let(bookWords::get)
    fun libraryStat(word: String): InsightWordStat? = libraryIndex[word]?.let(libraryWords::get)
    fun bookRank(word: String): Int? = bookIndex[word]?.plus(1)
    fun libraryRank(word: String): Int? = libraryIndex[word]?.plus(1)

    fun usage(word: String, sort: InsightUsageSort): List<InsightWordUsage> {
        val rows = sources.mapNotNull { source ->
            val count = source.counts[word] ?: return@mapNotNull null
            InsightWordUsage(source.id, source.title, count, perTenK(count, source.words))
        }
        return when (sort) {
            InsightUsageSort.TITLE -> rows.sortedBy { it.title.lowercase() }
            InsightUsageSort.USES -> rows.sortedWith(compareByDescending<InsightWordUsage> { it.count }.thenBy { it.title })
            InsightUsageSort.RATE -> rows.sortedWith(compareByDescending<InsightWordUsage> { it.perTenK }.thenBy { it.title })
        }
    }

    fun select(query: InsightWordQuery): List<InsightWordStat> {
        val needle = query.text.trim().lowercase()
        val base = when (query.tab) {
            InsightWordTab.FREQUENT -> bookWords
            InsightWordTab.RARE -> bookWords.filter { it.zipf != null && it.zipf < INSIGHT_RARE_ZIPF }
            InsightWordTab.ONCE -> bookWords.filter { it.count == 1 && it.books == 1 }
            InsightWordTab.DISTINCTIVE -> bookWords.filter {
                it.count >= DISTINCTIVE_MIN_COUNT && (it.lift ?: 0.0) >= INSIGHT_DISTINCTIVE_LIFT
            }
            InsightWordTab.LIBRARY -> libraryWords
        }
        val filtered = base.filter { stat ->
            (!query.hideCommon || !stat.common) &&
                (query.dictionaryWords == null || stat.word in query.dictionaryWords) &&
                (needle.isEmpty() || stat.word.contains(needle) ||
                    forms[stat.word].orEmpty().any { it.lowercase().contains(needle) })
        }
        return when (query.sort) {
            InsightWordSort.COUNT -> filtered
            InsightWordSort.ALPHABETICAL -> filtered.sortedBy { it.word }
            InsightWordSort.FREQUENCY -> filtered.sortedWith(
                compareBy<InsightWordStat> { it.zipf == null }.thenByDescending { it.zipf }.thenBy { it.word },
            )
            InsightWordSort.LIFT -> filtered.sortedWith(
                compareBy<InsightWordStat> { it.lift == null }.thenByDescending { it.lift }.thenBy { it.word },
            )
        }
    }

    fun cloud(words: List<InsightWordStat>, limit: Int): List<Pair<InsightWordStat, Float>> {
        val top = words.sortedByDescending { it.count }.take(limit)
        if (top.isEmpty()) return emptyList()
        val high = ln(top.first().count.toDouble() + 1)
        val low = ln(top.last().count.toDouble() + 1)
        val span = (high - low).takeIf { it > 0 } ?: 1.0
        return top
            .map { it to ((ln(it.count.toDouble() + 1) - low) / span).toFloat() }
            .sortedBy { it.first.word }
    }
}

internal suspend fun buildInsightWordCatalog(
    currentId: String,
    sources: List<InsightWordSource>,
    zipf: (String) -> Double?,
    isCommon: (String) -> Boolean,
): InsightWordCatalog {
    val current = sources.first { it.id == currentId }
    val libraryCounts = HashMap<String, Int>()
    val presence = HashMap<String, Int>()
    val forms = HashMap<String, LinkedHashSet<String>>()
    var libraryTotal = 0L
    for (source in sources) {
        currentCoroutineContext().ensureActive()
        libraryTotal += source.words
        for ((word, count) in source.counts) {
            libraryCounts.merge(word, count, Int::plus)
            presence.merge(word, 1, Int::plus)
        }
        for ((word, list) in source.forms) forms.getOrPut(word) { LinkedHashSet() }.addAll(list)
    }
    currentCoroutineContext().ensureActive()
    val zipfs = HashMap<String, Double?>(libraryCounts.size)
    val common = HashMap<String, Boolean>(libraryCounts.size)
    for (word in libraryCounts.keys) {
        zipfs[word] = zipf(word)
        common[word] = isCommon(word)
    }
    currentCoroutineContext().ensureActive()
    val otherTotal = libraryTotal - current.words
    val rankOrder = compareByDescending<InsightWordStat> { it.count }.thenBy { it.word }
    val bookWords = current.counts.map { (word, count) ->
        val others = libraryCounts.getValue(word) - count
        InsightWordStat(
            word = word,
            count = count,
            perTenK = perTenK(count, current.words),
            zipf = zipfs[word],
            lift = if (otherTotal > 0) {
                (count.toDouble() / max(current.words, 1)) / ((others + 0.5) / otherTotal)
            } else {
                null
            },
            books = presence.getValue(word),
            common = common.getValue(word),
        )
    }.sortedWith(rankOrder)
    currentCoroutineContext().ensureActive()
    val libraryWords = libraryCounts.map { (word, count) ->
        InsightWordStat(
            word = word,
            count = count,
            perTenK = count * 10_000.0 / max(libraryTotal, 1L),
            zipf = zipfs[word],
            lift = null,
            books = presence.getValue(word),
            common = common.getValue(word),
        )
    }.sortedWith(rankOrder)
    return InsightWordCatalog(
        bookWords = bookWords,
        libraryWords = libraryWords,
        forms = forms.mapValues { (_, set) -> set.toList() },
        sources = sources,
    )
}

internal enum class InsightCollectionKind(val label: String) { LANGUAGE("Language"), BOOK("Book"), RARITY("Rarity") }

internal data class InsightStudyCollection(
    val kind: InsightCollectionKind,
    val title: String,
    val entryIds: Set<String>,
    val due: Int,
    val learned: Int,
)

internal fun insightStudyCollections(
    entries: List<VocabEntry>,
    language: String,
    titles: Map<String, String>,
    zipf: (String) -> Double?,
    zipfSupported: Boolean,
    now: Long,
): List<InsightStudyCollection> {
    fun collection(kind: InsightCollectionKind, title: String, group: List<VocabEntry>) = InsightStudyCollection(
        kind = kind,
        title = title,
        entryIds = group.mapTo(LinkedHashSet()) { it.id },
        due = group.count { it.isDue(now) },
        learned = group.count { it.isMastered },
    )

    val languageOf = { entry: VocabEntry ->
        if (entry.bookStableId in titles) language else entry.sourceLanguage?.takeIf { it.isNotBlank() }
    }
    val byLanguage = entries.groupBy { languageOf(it) }
        .entries
        .sortedWith(compareBy<Map.Entry<String?, List<VocabEntry>>> { it.key != language }.thenBy { it.key == null }.thenBy { it.key })
        .map { (code, group) -> collection(InsightCollectionKind.LANGUAGE, insightLanguageName(code), group) }

    val byBook = titles.mapNotNull { (bookId, title) ->
        entries.filter { it.bookStableId == bookId }.takeIf { it.isNotEmpty() }
            ?.let { collection(InsightCollectionKind.BOOK, title, it) }
    }

    val sameLanguage = entries.filter { languageOf(it) == language }
    val byRarity = if (!zipfSupported) {
        emptyList()
    } else {
        val bands = sameLanguage.groupBy { entry ->
            val value = zipf(entry.word.trim().lowercase())
            when {
                value == null -> 3
                value < INSIGHT_RARE_ZIPF -> 0
                value < 5.0 -> 1
                else -> 2
            }
        }
        listOf("Rare (Zipf under 4)", "Uncommon (Zipf 4–5)", "Common (Zipf 5+)", "Not in word list")
            .mapIndexedNotNull { band, title ->
                bands[band]?.let { collection(InsightCollectionKind.RARITY, title, it) }
            }
    }
    return byLanguage + byBook + byRarity
}

internal fun insightLanguageName(code: String?): String {
    if (code.isNullOrBlank()) return "Unknown language"
    return Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault()).ifBlank { code }
}

internal fun formatInsightNumber(value: Double, decimals: Int): String =
    String.format(Locale.getDefault(), "%.${decimals}f", value)

private fun perTenK(count: Int, words: Int): Double = count * 10_000.0 / max(words, 1)

private fun curve(ranked: List<InsightWordStat>): List<InsightCurvePoint> {
    val points = ArrayList<InsightCurvePoint>()
    var rank = 1
    while (rank <= ranked.size) {
        points += InsightCurvePoint(rank, ranked[rank - 1].perTenK)
        rank = max(rank + 1, (rank * CURVE_STEP).toInt())
    }
    if (ranked.isNotEmpty() && points.last().rank != ranked.size) {
        points += InsightCurvePoint(ranked.size, ranked.last().perTenK)
    }
    return points
}
