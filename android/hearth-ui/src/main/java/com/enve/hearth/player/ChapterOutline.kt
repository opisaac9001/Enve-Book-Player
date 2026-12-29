package com.enve.hearth.player

import com.enve.core.data.model.Chapter
import java.util.Locale

sealed interface ChapterNode {
    data class Leaf(val chapter: Chapter, val title: String) : ChapterNode
    data class Group(val key: String, val title: String, val heading: Chapter?, val children: List<ChapterNode>) : ChapterNode

    val startTime: Long
        get() = when (this) {
            is Leaf -> chapter.startTime
            is Group -> heading?.startTime ?: children.first().startTime
        }

    fun contains(chapterIndex: Int): Boolean = when (this) {
        is Leaf -> chapter.index == chapterIndex
        is Group -> heading?.index == chapterIndex || children.any { it.contains(chapterIndex) }
    }
}

sealed interface ChapterRow {
    val depth: Int

    data class Header(val group: ChapterNode.Group, override val depth: Int, val expanded: Boolean) : ChapterRow
    data class Item(val leaf: ChapterNode.Leaf, override val depth: Int) : ChapterRow
}

object ChapterOutline {
    private const val UNITS = "one|two|three|four|five|six|seven|eight|nine"
    private const val WRITTEN =
        "ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|" +
            "(?:twenty|thirty|forty|fifty)(?:-(?:$UNITS))?|$UNITS"
    private const val ROMAN = "(?=[ivxlcdm])m{0,3}(?:cm|cd|d?c{0,3})(?:xc|xl|l?x{0,3})(?:ix|iv|v?i{0,3})"
    private val HEADING = Regex(
        "^((part|book|volume|vol\\.?|section)\\s+(?:\\d+|$ROMAN|$WRITTEN))\\b\\s*(?:[:.\\-–—]\\s*)?(.*)$",
        RegexOption.IGNORE_CASE,
    )
    private val PATH_DELIMITER = Regex("\\s+[>›/|]\\s+")

    private data class Heading(val keyword: String, val label: String, val rest: String)
    private class Entry(val chapter: Chapter, val path: List<String>, val title: String)
    private class OpenGroup(val heading: Chapter, val rank: Int) {
        val children = mutableListOf<ChapterNode>()
    }

    fun build(chapters: List<Chapter>): List<ChapterNode> =
        pathOutline(chapters) ?: headingOutline(chapters) ?: chapters.map { ChapterNode.Leaf(it, it.title) }

    fun rows(nodes: List<ChapterNode>, collapsed: Set<String>): List<ChapterRow> =
        buildList { appendRows(nodes, collapsed, 0) }

    fun openPath(nodes: List<ChapterNode>, chapterIndex: Int): List<String> =
        nodes.filterIsInstance<ChapterNode.Group>().firstOrNull { it.contains(chapterIndex) }
            ?.let { listOf(it.key) + openPath(it.children, chapterIndex) }
            .orEmpty()

    private fun MutableList<ChapterRow>.appendRows(nodes: List<ChapterNode>, collapsed: Set<String>, depth: Int) {
        nodes.forEach { node ->
            when (node) {
                is ChapterNode.Leaf -> add(ChapterRow.Item(node, depth))
                is ChapterNode.Group -> {
                    val expanded = node.key !in collapsed
                    add(ChapterRow.Header(node, depth, expanded))
                    if (expanded) appendRows(node.children, collapsed, depth + 1)
                }
            }
        }
    }

    private fun heading(title: String): Heading? {
        val match = HEADING.matchEntire(title.trim()) ?: return null
        val keyword = match.groupValues[2].lowercase(Locale.ROOT).let { if (it.startsWith("vol")) "volume" else it }
        return Heading(keyword, match.groupValues[1], match.groupValues[3].trim())
    }

    private fun normalized(text: String): String = text.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    private fun labelOf(title: String): String = normalized(heading(title)?.label ?: title)

    private fun splitPath(title: String): Pair<List<String>, String>? {
        val parts = title.split(PATH_DELIMITER).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size > 1) return parts.dropLast(1) to parts.last()
        val heading = heading(title)?.takeIf { it.rest.isNotEmpty() } ?: return null
        return listOf(heading.label) to heading.rest
    }

    private fun pathOutline(chapters: List<Chapter>): List<ChapterNode>? {
        val splits = chapters.map { splitPath(it.title) }
        val heads = splits.map { split -> split?.first?.first()?.let(::normalized) }
        val accepted = heads.mapIndexed { i, head ->
            head != null && (heads.getOrNull(i - 1) == head || heads.getOrNull(i + 1) == head)
        }
        if (heads.filterIndexed { i, _ -> accepted[i] }.distinct().size < 2) return null
        val entries = chapters.mapIndexed { i, chapter ->
            val split = splits[i]
            if (accepted[i] && split != null) Entry(chapter, split.first, split.second) else Entry(chapter, emptyList(), chapter.title)
        }
        return nest(entries, 0)
    }

    private fun nest(entries: List<Entry>, depth: Int): List<ChapterNode> {
        val nodes = mutableListOf<ChapterNode>()
        var start = 0
        while (start < entries.size) {
            val head = entries[start].path.getOrNull(depth)
            if (head == null) {
                nodes += ChapterNode.Leaf(entries[start].chapter, entries[start].title)
                start++
                continue
            }
            val key = normalized(head)
            var end = start + 1
            while (end < entries.size && entries[end].path.getOrNull(depth)?.let(::normalized) == key) end++
            val heading = (nodes.lastOrNull() as? ChapterNode.Leaf)?.takeIf { labelOf(it.chapter.title) == key }
            if (heading != null) nodes.removeAt(nodes.lastIndex)
            val first = heading?.chapter ?: entries[start].chapter
            nodes += ChapterNode.Group(
                key = "p$depth:${first.index}",
                title = heading?.chapter?.title ?: head,
                heading = heading?.chapter,
                children = nest(entries.subList(start, end), depth + 1),
            )
            start = end
        }
        return nodes
    }

    private fun headingOutline(chapters: List<Chapter>): List<ChapterNode>? {
        val headings = chapters.map { heading(it.title) }
        val counts = headings.filterNotNull().groupingBy { it.keyword }.eachCount()
        val ranks = headings.mapNotNull { it?.keyword }.distinct().filter { counts.getValue(it) >= 2 }
        if (ranks.isEmpty()) return null
        val root = mutableListOf<ChapterNode>()
        val stack = ArrayDeque<OpenGroup>()
        fun target() = stack.lastOrNull()?.children ?: root
        fun close() {
            val open = stack.removeLast()
            target().add(
                if (open.children.isEmpty()) {
                    ChapterNode.Leaf(open.heading, open.heading.title)
                } else {
                    ChapterNode.Group("h${open.heading.index}", open.heading.title, open.heading, open.children.toList())
                },
            )
        }
        chapters.forEachIndexed { i, chapter ->
            val rank = headings[i]?.let { ranks.indexOf(it.keyword) } ?: -1
            if (rank < 0) {
                target().add(ChapterNode.Leaf(chapter, chapter.title))
            } else {
                while (stack.lastOrNull()?.let { it.rank >= rank } == true) close()
                stack.addLast(OpenGroup(chapter, rank))
            }
        }
        while (stack.isNotEmpty()) close()
        return root.takeIf { groupCount(it) >= 2 }
    }

    private fun groupCount(nodes: List<ChapterNode>): Int =
        nodes.sumOf { if (it is ChapterNode.Group) 1 + groupCount(it.children) else 0 }
}
