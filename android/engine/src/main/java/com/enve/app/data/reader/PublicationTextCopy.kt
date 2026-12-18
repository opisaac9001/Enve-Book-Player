package com.enve.app.data.reader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.publication.services.rights
import org.readium.r2.shared.util.data.decodeString
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.mediatype.MediaType

const val MAX_COPY_CHARACTERS = 300_000

class CopyTextException(message: String) : Exception(message)

data class CopyChapter(val title: String, val section: Int, val depth: Int)

data class TocLine(val href: String, val title: String, val depth: Int)

object PublicationTextCopy {
    fun chapters(readingOrder: List<String>, toc: List<TocLine>): List<CopyChapter> {
        val sections = readingOrder.withIndex().associate { (index, href) -> href to index }
        val chapters = mutableListOf<CopyChapter>()
        for (line in toc) {
            val section = sections[line.href.substringBefore('#')] ?: continue
            if (section <= (chapters.lastOrNull()?.section ?: -1)) continue
            chapters += CopyChapter(line.title.replace(Regex("\\s+"), " ").trim(), section, line.depth)
        }
        return chapters
    }

    fun sections(chapters: List<CopyChapter>, first: Int, last: Int, sectionCount: Int): IntRange {
        require(first in chapters.indices && last in chapters.indices && first <= last) {
            "Choose a start chapter at or before the end chapter."
        }
        val end = chapters.getOrNull(last + 1)?.section ?: sectionCount
        return chapters[first].section until end
    }

    fun plainText(html: String): String {
        val text = StringBuilder()
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when {
                    node is TextNode -> text.append(node.text())
                    node is Element && node.normalName() == "br" -> text.append('\n')
                    node is Element && node.isBlock -> text.append("\n\n")
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element && node.isBlock) text.append("\n\n")
            }
        }, Jsoup.parse(html).body())
        return text.lines()
            .joinToString("\n") { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    fun copyAvailable(publication: Publication): Boolean =
        !publication.isRestricted && publication.rights.canCopy

    fun tableOfContents(publication: Publication): List<TocLine> = publication.tableOfContents.flatten(0)

    fun readingOrder(publication: Publication): List<String> = publication.readingOrder.map { it.resourceHref() }

    suspend fun text(publication: Publication, sections: IntRange): String = withContext(Dispatchers.IO) {
        val parts = mutableListOf<String>()
        var length = 0
        for (section in sections) {
            currentCoroutineContext().ensureActive()
            val link = publication.readingOrder[section]
            if (!(link.mediaType ?: MediaType.XHTML).isHtml) continue
            val resource = publication.get(link) ?: throw CopyTextException("A book section could not be opened.")
            val html = try {
                resource.read().getOrElse { throw CopyTextException("A book section could not be read.") }
                    .decodeString().getOrElse { throw CopyTextException("A book section could not be decoded.") }
            } finally {
                resource.close()
            }
            val part = plainText(html)
            if (part.isEmpty()) continue
            length += part.length + 2
            if (length > MAX_COPY_CHARACTERS) throw CopyTextException(tooLong())
            parts += part
        }
        parts.joinToString("\n\n").ifEmpty { throw CopyTextException("No text was found in this part of the book.") }
    }

    suspend fun claim(publication: Publication, text: String): Boolean =
        !publication.isRestricted && publication.rights.copy(text)

    fun tooLong(): String =
        "That is too much text to copy at once. Choose a chapter range under ${"%,d".format(MAX_COPY_CHARACTERS)} characters."

    private fun List<Link>.flatten(depth: Int): List<TocLine> = flatMap { link ->
        val title = link.title?.trim().orEmpty()
        listOfNotNull(TocLine(link.resourceHref(), title, depth).takeIf { title.isNotEmpty() }) + link.children.flatten(depth + 1)
    }

    private fun Link.resourceHref(): String = url().removeFragment().normalize().toString()
}
