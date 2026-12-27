package com.enve.app.readium

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import kotlin.math.roundToInt

internal class SpeechMarkup private constructor() : NodeVisitor {
    internal data class Line(val text: String, val box: Int?, val single: Boolean, var closes: Boolean = false)

    private val lines = mutableListOf<Line>()
    private val content = StringBuilder()
    private val unique = mutableMapOf<String, Int>()
    private var breaks = 0
    private var boxDepth = -1
    private var boxCount = 0
    private var lineBox: Int? = null

    fun match(text: String, progression: Double?): Line? {
        if (lines.isEmpty()) return null
        val key = normalized(text)
        val index = progression?.let { (it * lines.size).roundToInt() }
        return index?.let(lines::getOrNull)?.takeIf { it.text == key } ?: unique[key]?.let(lines::getOrNull)
    }

    override fun head(node: Node, depth: Int) {
        when (node) {
            is TextNode -> {
                if (node.isBlank) return
                val box = boxCount.takeIf { boxDepth >= 0 }
                lineBox = if (content.isEmpty() || lineBox == box) box else null
                content.append(node.wholeText)
            }
            is Element -> {
                val tag = node.normalName()
                if (tag == "br" || tag == "img" || node.isBlock) {
                    flush()
                    breaks = if (tag == "br") breaks + 1 else 2
                }
                if (boxDepth < 0 && (tag == "blockquote" || node.hasClass("story-quote") || node.attr("data-enve-style") == "quote")) {
                    boxDepth = depth
                    boxCount++
                }
            }
        }
    }

    override fun tail(node: Node, depth: Int) {
        if (node !is Element) return
        if (node.isBlock) {
            flush()
            breaks = 2
        }
        if (boxDepth == depth) boxDepth = -1
    }

    private fun flush() {
        if (content.isEmpty()) return
        val key = normalized(content.toString())
        content.clear()
        if (key.isEmpty()) return
        if (key in unique) unique[key] = -1 else unique[key] = lines.size
        lines.lastOrNull()?.let { it.closes = it.box != null && it.box != lineBox }
        lines.add(Line(key, lineBox, breaks == 1))
        breaks = 0
    }

    companion object {
        const val LIMIT = 2 * 1024 * 1024
        private fun normalized(value: String) = value.filterNot { it.isWhitespace() }

        fun parse(html: String): SpeechMarkup {
            val result = SpeechMarkup()
            NodeTraversor.traverse(result, Jsoup.parse(html).body())
            result.flush()
            result.lines.lastOrNull()?.let { it.closes = it.box != null }
            return result
        }

        suspend fun read(publication: Publication, href: Url): SpeechMarkup? = try {
            val bytes = publication.get(href)?.let { resource ->
                try {
                    resource.read(0L..LIMIT.toLong()).getOrNull()
                } finally {
                    resource.close()
                }
            }
            currentCoroutineContext().ensureActive()
            bytes?.takeIf { it.size <= LIMIT }?.let { parse(it.decodeToString()) }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }
}
