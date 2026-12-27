package com.enve.app.webimport

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal object StillReaderStory {
    @Serializable
    private data class Backup(val format: String, val version: Int, val library: List<Story>)

    @Serializable
    private data class Story(
        val kind: String,
        val title: String,
        val author: String? = null,
        val text: String,
        val chapters: List<Heading> = emptyList(),
        val annotations: kotlinx.serialization.json.JsonElement? = null,
    )

    @Serializable
    private data class Heading(val title: String, val start: Int)

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(raw: String, limit: Int): TextStoryDraft {
        val story = try {
            val data = raw.removePrefix("\uFEFF")
            val root = json.parseToJsonElement(data) as? kotlinx.serialization.json.JsonObject ?: invalid()
            if ("format" in root) {
                val backup = json.decodeFromString<Backup>(data)
                if (backup.format != "still-reader-backup" || backup.version != 1) invalid()
                backup.library.singleOrNull() ?: invalid()
            } else json.decodeFromString<Story>(data)
        } catch (_: SerializationException) {
            invalid()
        }
        if (story.kind != "story" || story.title.isBlank() ||
            story.text.isBlank() || '\u0000' in story.text || story.chapters.size > limit
        ) invalid()
        val visuals = StoryVisuals.read(story.text, story.annotations)
        if (story.chapters.isEmpty() && visuals.isEmpty()) {
            return TextStoryParser.parse(story.text, TextStoryFormat.PLAIN, story.title, limit)
                .copy(title = story.title, author = story.author.orEmpty())
        }
        val headings = if (story.chapters.firstOrNull()?.start == 0) story.chapters else listOf(Heading(story.title, 0)) + story.chapters
        if (headings.size > limit || headings.any { it.start !in story.text.indices } ||
            headings.zipWithNext().any { (a, b) -> a.start >= b.start }) invalid()
        val ranges = StoryVisuals.chapters(headings.map { it.start }, story.text.length, visuals)
        val sections = buildList {
            headings.forEachIndexed { index, heading ->
                val start = heading.start
                val end = headings.getOrNull(index + 1)?.start ?: story.text.length
                if (start !in 0 until end || end > story.text.length || story.text[start].isLowSurrogate() ||
                    heading.title.isBlank() || heading.title.length > 250
                ) invalid()
                add(section(heading.title, story.text.substring(start, end), ranges[index]))
            }
        }
        return TextStoryDraft(story.title, story.author.orEmpty(), sections)
    }

    private fun section(title: String, text: String, ranges: List<StoryVisual>): TextStorySection {
        val body = StoryVisuals.xhtml(text, ranges)
        return TextStorySection(title, body, text.take(160).dropLastWhile(Char::isHighSurrogate), Regex("\\S+").findAll(text).count())
    }

    private fun invalid(): Nothing = throw WebStoryImportException(WebStoryImportException.Reason.INVALID_STORY)
}
