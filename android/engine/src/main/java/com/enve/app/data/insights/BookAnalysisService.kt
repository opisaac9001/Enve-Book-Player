package com.enve.app.data.insights

import com.enve.app.storyalign.epub.parseEpubContainer
import com.enve.app.storyalign.epub.parseEpubManifest
import com.enve.app.storyalign.epub.parseEpubSpine
import com.enve.app.storyalign.epub.parseXmlDocument
import com.enve.app.storyalign.epub.resolvePath
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jsoup.Jsoup
import java.io.File
import java.text.BreakIterator
import java.util.Locale
import java.util.zip.ZipFile

class BookAnalysisService(private val lexicon: suspend (String) -> InsightLexicon) {
    suspend fun analyze(file: File, hint: String?, progress: (Float) -> Unit): BookAnalysis = ZipFile(file).use { zip ->
        var remaining = 64L * 1024 * 1024
        fun read(path: String): ByteArray {
            val entry = requireNotNull(zip.getEntry(path))
            require(entry.size in 1..minOf(remaining, 8L * 1024 * 1024))
            remaining -= entry.size
            return zip.getInputStream(entry).use { input ->
                val bytes = ByteArray(entry.size.toInt())
                java.io.DataInputStream(input).readFully(bytes)
                bytes
            }
        }
        val path = parseEpubContainer(read("META-INF/container.xml"))
        val opf = parseXmlDocument(read(path))
        val code = opf.allElements.firstOrNull { it.tagName().substringAfterLast(':') == "language" }?.text()
            ?.takeIf { it.isNotBlank() } ?: hint.orEmpty()
        val language = when (val raw = code.trim().lowercase().substringBefore('-').substringBefore('_')) {
            "eng", "english" -> "en"
            "ger", "deu", "german" -> "de"
            "fra", "fre", "french" -> "fr"
            "spa", "spanish" -> "es"
            "swe", "swedish" -> "sv"
            "fin", "finnish" -> "fi"
            else -> raw.takeIf { it.matches(Regex("[a-z]{2,3}")) } ?: "und"
        }
        val stats = BookAnalysisStatistics(language, lexicon(language))
        val manifest = parseEpubManifest(opf).associateBy { it.id }
        val spine = parseEpubSpine(opf).items
        require(spine.size <= 10000)
        for ((index, ref) in spine.withIndex()) {
            currentCoroutineContext().ensureActive()
            val item = manifest[ref.idref] ?: continue
            if (item.mediaType !in setOf("application/xhtml+xml", "text/html")) continue
            val href = resolvePath(path.substringBeforeLast('/', ""), item.href.replace("+", "%2B"))
            val doc = Jsoup.parse(read(href).inputStream(), null, "")
            doc.select("script, style, nav, aside, [hidden], [aria-hidden=true], rt, svg").remove()
            val body = doc.body()
            val title = body.selectFirst("h1,h2,h3")?.text()?.ifBlank { null } ?: doc.title()
            stats.add(title.take(180), body.wholeText())
            progress((index + 1f) / spine.size)
        }
        stats.finish()
    }
}

internal class BookAnalysisStatistics(private val language: String, private val lexicon: InsightLexicon) {
    private val sentences = BreakIterator.getSentenceInstance(Locale.forLanguageTag(language))
    private val words = Regex("""\p{L}[\p{L}\p{M}]*(?:[’'-]\p{L}[\p{L}\p{M}]*)*""")
    private val histogram = IntArray(7)
    private val sections = mutableListOf<InsightSection>()
    private val counts = mutableMapOf<String, Int>()
    private val forms = mutableMapOf<String, MutableSet<String>>()
    private val window = ArrayDeque<String>()
    private val windowCounts = mutableMapOf<String, Int>()
    private val samples = mutableListOf<Double>()
    private var total = 0
    private var quoted = 0
    private var uncommon = 0
    private var content = 0

    suspend fun add(title: String, text: String) {
        val local = mutableMapOf<String, Int>()
        val start = total
        val previousRare = uncommon
        val previousContent = content
        var sentenceCount = 0
        var inQuote = false
        var previous = 0
        var sentenceWords = 0
        sentences.setText(text)
        var end = sentences.next()
        fun countSentence() {
            if (sentenceWords == 0) return
            val bucket = when (sentenceWords) {
                in 1..5 -> 0
                in 6..10 -> 1
                in 11..15 -> 2
                in 16..20 -> 3
                in 21..30 -> 4
                in 31..50 -> 5
                else -> 6
            }
            histogram[bucket]++
            sentenceCount++
            sentenceWords = 0
        }
        for (match in words.findAll(text)) {
            if (total % 512 == 0) currentCoroutineContext().ensureActive()
            if (match.value.length > 80) continue
            while (end != BreakIterator.DONE && end <= match.range.first) {
                countSentence()
                end = sentences.next()
            }
            for (i in previous until match.range.first) {
                when (text[i]) {
                    '“', '«', '„', '「', '『' -> inQuote = true
                    '”', '»', '」', '』' -> inQuote = false
                    '"' -> inQuote = !inQuote
                }
            }
            previous = match.range.last + 1
            if (inQuote) quoted++
            val raw = match.value
            val word = raw.lowercase().replace('’', '\'')
            if (word != raw) {
                val spellings = forms.getOrPut(word) { mutableSetOf() }
                if (spellings.size < 6) spellings.add(raw)
            }
            total++
            require(total <= 3_000_000 && counts.size < 150_000)
            sentenceWords++
            counts[word] = (counts[word] ?: 0) + 1
            local[word] = (local[word] ?: 0) + 1
            if (!lexicon.isCommon(word)) {
                content++
                if ((lexicon.zipf(word) ?: 0.0) < 4) uncommon++
            }
            window.addLast(word)
            windowCounts[word] = (windowCounts[word] ?: 0) + 1
            if (window.size > 500) {
                val first = window.removeFirst()
                val n = windowCounts.getValue(first)
                if (n == 1) windowCounts.remove(first) else windowCounts[first] = n - 1
            }
            if (window.size == 500 && total % 250 == 0) samples.add(windowCounts.size / 500.0)
        }
        countSentence()
        val size = total - start
        if (size == 0) return
        val rarity = rarity(uncommon - previousRare, content - previousContent)
        val terms = local.keys.filter {
            it.length >= 4 && !lexicon.isCommon(it) && (forms[it]?.none { form -> form.first().isUpperCase() } != false || local.getValue(it) > 2)
        }
            .map { it to lexicon.zipf(it) }
            .filter { !lexicon.supported || it.second != null }
            .sortedWith(compareBy<Pair<String, Double?>> { it.second }.thenByDescending { local[it.first] })
            .take(32).map { it.first }
        sections += InsightSection(
            title.ifBlank { "Section " + (sections.size + 1) }, size,
            difficulty(size.toDouble() / sentenceCount, rarity, local.size.toDouble() / size), terms,
        )
    }

    fun finish(): BookAnalysis {
        require(total > 0)
        if (samples.isEmpty() || total % 250 != 0) samples += windowCounts.size.toDouble() / window.size
        val diversity = samples.average()
        val rarity = rarity(uncommon, content)
        val sentences = histogram.sum()
        return BookAnalysis(language, total, sentences, quoted.toDouble() / total, rarity, diversity,
            difficulty(total.toDouble() / sentences, rarity, diversity), sections, histogram.toList(), samples,
            counts, forms.mapValues { it.value.toList() })
    }

    private fun rarity(rare: Int, count: Int) =
        if (lexicon.supported && count > 0) rare.toDouble() / count else null

    private fun difficulty(mean: Double, rare: Double?, diversity: Double): Double {
        val length = ((mean - 7) / 29).coerceIn(0.0, 1.0)
        val variety = ((diversity - 0.25) / 0.5).coerceIn(0.0, 1.0)
        val score = length * 0.5 + variety * 0.2
        return if (rare == null) 100 * score / 0.7 else 100 * (score + (rare / 0.4).coerceAtMost(1.0) * 0.3)
    }
}
