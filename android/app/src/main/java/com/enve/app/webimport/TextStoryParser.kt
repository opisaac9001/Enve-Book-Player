package com.enve.app.webimport

import com.enve.app.webimport.WebStoryImportException.Reason
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.TextNode
import java.io.File
import java.time.Instant
import java.util.UUID

enum class TextStoryFormat {
    PLAIN, MARKDOWN, HTML, STORY;

    companion object {
        fun detect(name: String?, mimeType: String?): TextStoryFormat? {
            val extension = name?.substringAfterLast('.', "")?.lowercase()
            return when {
                extension in setOf("md", "markdown") || mimeType == "text/markdown" -> MARKDOWN
                extension in setOf("html", "htm", "xhtml") || mimeType == "text/html" || mimeType == "application/xhtml+xml" -> HTML
                extension == "json" || mimeType == "application/json" -> STORY
                extension in setOf("txt", "text") || mimeType == "text/plain" -> PLAIN
                else -> null
            }
        }
    }
}

data class TextStorySection(
    val title: String,
    val bodyXhtml: String,
    val excerpt: String,
    val words: Int,
    val startsChapter: Boolean = true,
    val included: Boolean = true,
)

data class TextStoryDraft(
    val title: String,
    val author: String,
    val sections: List<TextStorySection>,
) {
    val chapterCount: Int get() = sections.filter { it.included }.withIndex().count { (index, section) -> index == 0 || section.startsChapter }

    fun chapters(): List<Pair<String, String>> {
        val chapters = mutableListOf<Pair<String, StringBuilder>>()
        sections.filter { it.included }.forEachIndexed { index, section ->
            val title = section.title.trim().ifEmpty { "Chapter ${chapters.size + 1}" }
            if (index == 0 || section.startsChapter) {
                chapters += title to StringBuilder(section.bodyXhtml)
            } else {
                chapters.last().second.append("<h2>").append(WebStoryEpubWriter.escape(title)).append("</h2>").append(section.bodyXhtml)
            }
        }
        return chapters.map { (title, body) -> title to body.toString() }
    }
}

internal fun TextStoryDraft.writeEpub(
    workDir: File,
    maxBytes: Long,
    images: Map<okhttp3.HttpUrl, ByteArray> = emptyMap(),
): File {
    check(workDir.isDirectory || workDir.mkdirs())
    val file = File(workDir, "${UUID.randomUUID()}.epub")
    try {
        WebStoryEpubWriter(file, maxBytes).use { writer ->
            images.forEach { (url, data) -> writer.addIllustration(url, data) }
            chapters().forEach { (title, body) -> writer.addChapter(title, body, "und", source = null) }
            writer.finishDocument(title.trim().ifEmpty { "Untitled" }, author.trim().ifEmpty { null }, "und", Instant.now())
        }
        return file
    } catch (e: Throwable) {
        file.delete()
        throw e
    }
}

internal object TextStoryParser {
    const val MAX_CHARS = 8_000_000
    private const val MAX_TITLE_LENGTH = 250
    private const val EXCERPT_LENGTH = 160
    private val htmlBase = "https://text-import.invalid/".toHttpUrl()

    private const val NUMBER = "(?:[0-9]+(?:[.][0-9]+)*|[ivxlcdm]+|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|" +
        "thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred)" +
        "(?:[ -](?:one|two|three|four|five|six|seven|eight|nine))?"
    private val named = Regex("^(?:chapter|chap\\.?|ch\\.|part|book|volume|arc)\\s+$NUMBER(?:\\s*[:.\\-–—]\\s*.*|\\s+[^.!?]+)?$", RegexOption.IGNORE_CASE)
    private val special = Regex(
        "^(?:prologue|epilogue|interlude|introduction|foreword|afterword|preface|appendix)(?:\\s*[:\\-–—]\\s*.+|\\s+[A-Z0-9IVX]+)?$",
        RegexOption.IGNORE_CASE,
    )
    private val numbered = Regex("^\\d+(?:[.]\\d+)*(?:\\s*[:\\-–—]\\s*|[.)]\\s+)\\p{Lu}[^.!?]{0,150}$")
    private val markdownHeading = Regex("^(#{1,6})\\s+(.+?)\\s*#*\\s*$")
    private val fence = Regex("^(```|~~~)")
    private val rule = Regex("^(?:-{3,}|\\*{3,}|_{3,})\\s*$")
    private val bullet = Regex("^[-*+]\\s+(.*)$")
    private val ordered = Regex("^\\d{1,9}[.)]\\s+(.*)$")
    private val whitespace = Regex("\\s+")
    private val hashPrefix = Regex("^#{1,6}\\s+")

    fun parse(raw: String, format: TextStoryFormat, fallbackTitle: String, maxSections: Int): TextStoryDraft {
        if (raw.length > MAX_CHARS) throw WebStoryImportException(Reason.TOO_LARGE)
        val text = WebStorySanitizer.xmlSafe(raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n'))
        val (title, sections) = when (format) {
            TextStoryFormat.STORY -> return StillReaderStory.parse(raw, maxSections)
            TextStoryFormat.PLAIN -> null to plain(text)
            TextStoryFormat.MARKDOWN -> markdown(text)
            TextStoryFormat.HTML -> html(text)
        }
        val populated = sections.filter { it.words > 0 || it.bodyXhtml.isNotBlank() }
        if (populated.none { it.words > 0 }) throw WebStoryImportException(Reason.NO_CONTENT)
        if (populated.size > maxSections) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
        val bookTitle = title ?: fallbackTitle
        return TextStoryDraft(
            title = clean(bookTitle) ?: "Untitled",
            author = "",
            sections = populated.map { if (it.title.isBlank()) it.copy(title = clean(bookTitle) ?: "Untitled") else it },
        )
    }

    fun detectHeadings(lines: List<String>): Set<Int> {
        val namedLines = mutableListOf<Int>()
        val numberedLines = mutableListOf<Int>()
        lines.forEachIndexed { index, line ->
            val title = headingText(line) ?: return@forEachIndexed
            val isolated = (index == 0 || lines[index - 1].isBlank()) && (index == lines.lastIndex || lines[index + 1].isBlank())
            when {
                named.matches(title) || special.matches(title) -> namedLines += index
                isolated && numbered.matches(title) -> numberedLines += index
            }
        }
        return (namedLines + numberedLines.takeIf { it.size >= 2 }.orEmpty()).toSortedSet()
    }

    private fun headingText(line: String): String? {
        val title = line.trim().replace(hashPrefix, "")
        return title.takeIf { it.isNotEmpty() && it.length <= 180 && it.split(whitespace).size <= 24 }
    }

    private fun plain(text: String): List<TextStorySection> {
        val lines = text.split('\n')
        val headings = detectHeadings(lines)
        val sections = mutableListOf<TextStorySection>()
        var title = ""
        var start = 0
        fun flush(end: Int) {
            val body = paragraphs(lines.subList(start, end))
            if (body.isNotEmpty() || title.isNotEmpty()) sections += section(title, body)
        }
        for (index in headings) {
            flush(index)
            title = clean(headingText(lines[index])).orEmpty()
            start = index + 1
        }
        flush(lines.size)
        return sections
    }

    private fun paragraphs(lines: List<String>): String = buildString {
        val block = mutableListOf<String>()
        fun emit() {
            if (block.isNotEmpty()) append(block.joinToString("<br />", "<p>", "</p>") { WebStoryEpubWriter.escape(it) })
            block.clear()
        }
        for (line in lines) {
            if (line.isBlank()) emit() else block += line.trim()
        }
        emit()
    }

    private fun markdown(text: String): Pair<String?, List<TextStorySection>> {
        val lines = text.split('\n')
        val headings = mutableListOf<Triple<Int, Int, String>>()
        var fenced = false
        lines.forEachIndexed { index, line ->
            if (fence.containsMatchIn(line.trim())) fenced = !fenced
            if (fenced) return@forEachIndexed
            markdownHeading.matchEntire(line.trim())?.let { headings += Triple(index, it.groupValues[1].length, it.groupValues[2]) }
        }
        val (bookTitle, level) = chapterLevel(headings.map { it.second to it.third })
        val sections = mutableListOf<TextStorySection>()
        var title = ""
        var start = 0
        fun flush(end: Int) {
            val body = markdownBody(lines.subList(start, end))
            if (body.isNotEmpty() || title.isNotEmpty()) sections += section(title, body)
        }
        for ((index, headingLevel, heading) in headings) {
            if (headingLevel > level) continue
            flush(index)
            title = if (headingLevel < level) "" else clean(inlinePlain(heading)).orEmpty()
            start = index + 1
        }
        flush(lines.size)
        return bookTitle?.let { clean(inlinePlain(it)) } to sections.filterNot { it.title.isEmpty() && it.words == 0 }
    }

    private fun chapterLevel(headings: List<Pair<Int, String>>): Pair<String?, Int> {
        if (headings.isEmpty()) return null to 1
        val top = headings.minOf { it.first }
        val tops = headings.filter { it.first == top }
        val deeper = headings.filter { it.first > top }
        return if (tops.size == 1 && headings.first().first == top && deeper.isNotEmpty()) {
            tops.single().second to deeper.minOf { it.first }
        } else {
            null to top
        }
    }

    private fun markdownBody(lines: List<String>): String = buildString {
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> index++
                fence.containsMatchIn(trimmed) -> {
                    val code = mutableListOf<String>()
                    index++
                    while (index < lines.size && !fence.containsMatchIn(lines[index].trim())) code += lines[index++]
                    index++
                    append("<pre><code>").append(WebStoryEpubWriter.escape(code.joinToString("\n"))).append("</code></pre>")
                }
                rule.matches(trimmed) -> {
                    append("<hr />")
                    index++
                }
                markdownHeading.matches(trimmed) -> {
                    val match = markdownHeading.matchEntire(trimmed)!!
                    val level = (match.groupValues[1].length).coerceIn(2, 6)
                    append("<h$level>").append(inline(match.groupValues[2])).append("</h$level>")
                    index++
                }
                trimmed.startsWith(">") -> {
                    val quote = mutableListOf<String>()
                    while (index < lines.size && lines[index].trim().startsWith(">")) quote += lines[index++].trim().removePrefix(">").trim()
                    append("<blockquote><p>").append(inline(quote.joinToString(" "))).append("</p></blockquote>")
                }
                bullet.matches(trimmed) || ordered.matches(trimmed) -> {
                    val pattern = if (bullet.matches(trimmed)) bullet else ordered
                    val tag = if (pattern === bullet) "ul" else "ol"
                    append("<$tag>")
                    while (index < lines.size) {
                        val item = pattern.matchEntire(lines[index].trim()) ?: break
                        append("<li>").append(inline(item.groupValues[1])).append("</li>")
                        index++
                    }
                    append("</$tag>")
                }
                else -> {
                    val paragraph = mutableListOf<String>()
                    while (index < lines.size) {
                        val next = lines[index].trim()
                        if (next.isEmpty() || fence.containsMatchIn(next) || markdownHeading.matches(next) || rule.matches(next) ||
                            next.startsWith(">") || bullet.matches(next) || ordered.matches(next)
                        ) {
                            break
                        }
                        paragraph += next
                        index++
                    }
                    append("<p>").append(inline(paragraph.joinToString(" "))).append("</p>")
                }
            }
        }
    }

    private val markdownLink = Regex("""(!?)\[([^\]\n]*)]\(([^)\s]+)\)""")

    private fun inline(markdown: String): String = buildString {
        var start = 0
        for (match in markdownLink.findAll(markdown)) {
            append(emphasis(markdown.substring(start, match.range.first)))
            val label = match.groupValues[2]
            val url = StoryLinks.url(match.groupValues[3])
            val image = match.groupValues[1] == "!"
            if (url != null) append(StoryLinks.openAnchor(url.toString(), image, label.takeIf { image }))
            if (!image || url == null) append(emphasis(label))
            if (url != null) append("</a>")
            start = match.range.last + 1
        }
        append(emphasis(markdown.substring(start)))
    }

    private fun emphasis(text: String): String {
        var html = WebStoryEpubWriter.escape(text)
        html = html.replace(Regex("`([^`]+)`")) { "<code>${it.groupValues[1]}</code>" }
        html = html.replace(Regex("(\\*\\*|__)(?=\\S)(.+?)(?<=\\S)\\1")) { "<strong>${it.groupValues[2]}</strong>" }
        html = html.replace(Regex("(?<![\\w*])([*_])(?=\\S)(.+?)(?<=\\S)\\1(?![\\w*])")) { "<em>${it.groupValues[2]}</em>" }
        return html
    }

    private fun inlinePlain(markdown: String): String = Jsoup.parse(inline(markdown)).text()

    private fun html(text: String): Pair<String?, List<TextStorySection>> {
        val source = Jsoup.parse(text, htmlBase.toString())
        val sanitized = WebStorySanitizer.sanitize(source.body(), htmlBase, WebStoryExtractor.hiddenClasses(source), title = null)
            ?: throw WebStoryImportException(Reason.NO_CONTENT)
        val doc = Jsoup.parseBodyFragment(sanitized, htmlBase.toString())
        doc.outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml)
            .charset(Charsets.UTF_8)
            .prettyPrint(false)
        val body = doc.body()
        body.select("a[href]").filter { it.attr("href").startsWith(htmlBase.toString()) }.forEach { it.unwrap() }
        while (body.select("div").isNotEmpty()) body.select("div").unwrap()
        val headings = body.children().filter { it.tagName() in setOf("h1", "h2", "h3") }
        val (bookTitle, level) = chapterLevel(headings.map { it.tagName().substring(1).toInt() to it.text() })
        val sections = mutableListOf<TextStorySection>()
        var title = ""
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty() || title.isNotEmpty()) sections += section(title, current.toString())
            current.clear()
        }
        for (node in body.childNodes()) {
            val headingLevel = (node as? Element)?.tagName()?.takeIf { it in setOf("h1", "h2", "h3") }?.substring(1)?.toInt()
            if (headingLevel != null && headingLevel <= level) {
                flush()
                title = if (headingLevel < level) "" else clean(node.text()).orEmpty()
                continue
            }
            if (node is TextNode && node.isBlank) continue
            current.append(node.outerHtml())
        }
        flush()
        val documentTitle = clean(source.title()) ?: bookTitle?.let(::clean)
        return documentTitle to sections.filterNot { it.title.isEmpty() && it.words == 0 }
    }

    fun section(title: String, bodyXhtml: String): TextStorySection {
        val plain = Jsoup.parse(bodyXhtml).text()
        val words = plain.split(whitespace).count { it.isNotEmpty() }
        return TextStorySection(title, bodyXhtml, plain.take(EXCERPT_LENGTH), words)
    }

    private fun clean(text: String?): String? = WebStorySanitizer.plainText(text, MAX_TITLE_LENGTH)
}
