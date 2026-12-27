package com.enve.app.webimport

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

internal object TextStoryEditor {
    const val NEW_CHAPTER = "New chapter"
    private val paragraphBreak = Regex("\n\\s*\n")

    fun bodyText(bodyXhtml: String): String = blocks(bodyXhtml).joinToString("\n\n") { it.plain() }

    fun setBody(draft: TextStoryDraft, index: Int, text: String): TextStoryDraft = replace(draft, index) { section ->
        if (text == bodyText(section.bodyXhtml)) return@replace section
        val source = StoryBookText.content(section.bodyXhtml)
        val plain = StoryBookText.normalize(text)
        val visuals = StoryVisuals.relocated(source.text, plain, source.annotations)
        rebuilt(section, if (visuals == null) paragraphs(text) else StoryVisuals.xhtml(plain, visuals))
    }

    fun split(draft: TextStoryDraft, index: Int, offset: Int): TextStoryDraft {
        val section = draft.sections.getOrNull(index) ?: return draft
        val blocks = blocks(section.bodyXhtml)
        var end = 0
        val before = blocks.indices.count { block ->
            end += blocks[block].plain().length + if (block == 0) 0 else 2
            end <= offset
        }
        if (before == 0 || before == blocks.size) return draft
        val tail = blocks.drop(before).toMutableList()
        val heading = tail.first().plain().trim().takeIf { TextStoryParser.detectHeadings(listOf("", it, "")).isNotEmpty() }
        if (heading != null && tail.size > 1) tail.removeAt(0)
        val first = rebuilt(section, blocks.take(before).joinToString("") { it.outerHtml() })
        val second = TextStoryParser.section(heading ?: NEW_CHAPTER, tail.joinToString("") { it.outerHtml() })
        return draft.copy(sections = draft.sections.toMutableList().apply {
            this[index] = first
            add(index + 1, second.copy(included = section.included))
        })
    }

    fun insertChapter(draft: TextStoryDraft, after: Int): TextStoryDraft = draft.copy(
        sections = draft.sections.toMutableList().apply {
            add((after + 1).coerceIn(0, size), TextStoryParser.section(NEW_CHAPTER, ""))
        },
    )

    fun mergeWithPrevious(draft: TextStoryDraft, index: Int): TextStoryDraft {
        if (index !in 1..draft.sections.lastIndex) return draft
        val previous = draft.sections[index - 1]
        val current = draft.sections[index]
        val heading = current.title.trim().takeIf { it.isNotEmpty() && it != previous.title.trim() }
            ?.let { "<h2>${WebStoryEpubWriter.escape(it)}</h2>" }.orEmpty()
        val merged = rebuilt(previous, previous.bodyXhtml + heading + current.bodyXhtml)
        return draft.copy(sections = draft.sections.toMutableList().apply {
            this[index - 1] = merged
            removeAt(index)
        })
    }

    fun move(draft: TextStoryDraft, index: Int, delta: Int): TextStoryDraft {
        val target = index + delta
        if (index !in draft.sections.indices || target !in draft.sections.indices) return draft
        return draft.copy(sections = draft.sections.toMutableList().apply { add(target, removeAt(index)) })
    }

    fun setIncluded(draft: TextStoryDraft, index: Int, included: Boolean): TextStoryDraft =
        replace(draft, index) { it.copy(included = included) }

    fun fromPage(preview: WebStoryPreview.Page): TextStoryDraft {
        val title = preview.metadata.title
        return TextStoryDraft(title, preview.metadata.author.orEmpty(), listOf(TextStoryParser.section(title, preview.page.bodyXhtml)))
    }

    private fun replace(draft: TextStoryDraft, index: Int, change: (TextStorySection) -> TextStorySection): TextStoryDraft =
        if (index !in draft.sections.indices) draft else draft.copy(sections = draft.sections.mapIndexed { i, s -> if (i == index) change(s) else s })

    private fun rebuilt(section: TextStorySection, bodyXhtml: String): TextStorySection =
        TextStoryParser.section(section.title, bodyXhtml).copy(startsChapter = section.startsChapter, included = section.included)

    private fun paragraphs(text: String): String = text.replace("\r\n", "\n").split(paragraphBreak)
        .map { block -> block.lines().map(String::trim).filter(String::isNotEmpty) }
        .filter { it.isNotEmpty() }
        .joinToString("") { lines -> lines.joinToString("<br />", "<p>", "</p>") { WebStoryEpubWriter.escape(it) } }

    private fun blocks(bodyXhtml: String): List<Node> {
        val doc = Jsoup.parseBodyFragment(bodyXhtml)
        doc.outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml)
            .charset(Charsets.UTF_8)
            .prettyPrint(false)
        return doc.body().childNodes().filterNot { it is TextNode && it.isBlank }
    }

    private fun Node.plain(): String = when (this) {
        is TextNode -> text().trim()
        is Element -> text()
        else -> ""
    }
}
