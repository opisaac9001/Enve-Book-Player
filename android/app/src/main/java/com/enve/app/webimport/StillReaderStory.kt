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
    )

    @Serializable
    private data class Heading(val title: String, val start: Int)

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(raw: String, limit: Int): TextStoryDraft {
        val backup = try {
            json.decodeFromString<Backup>(raw.removePrefix("\uFEFF"))
        } catch (_: SerializationException) {
            invalid()
        }
        val story = backup.library.singleOrNull() ?: invalid()
        if (backup.format != "still-reader-backup" || backup.version != 1 || story.kind != "story" ||
            story.text.isBlank() || '\u0000' in story.text || story.chapters.size > limit
        ) invalid()
        if (story.chapters.isEmpty()) {
            return TextStoryParser.parse(story.text, TextStoryFormat.PLAIN, story.title, limit)
                .copy(title = story.title, author = story.author.orEmpty())
        }
        val sections = buildList {
            story.chapters.forEachIndexed { index, heading ->
                val start = heading.start
                val end = story.chapters.getOrNull(index + 1)?.start ?: story.text.length
                if (start !in 0 until end || end > story.text.length || story.text[start].isLowSurrogate() ||
                    heading.title.isBlank() || heading.title.length > 250
                ) invalid()
                if (index == 0 && start > 0) add(section(story.title, story.text.substring(0, start)))
                add(section(heading.title, story.text.substring(start, end)))
            }
        }
        return TextStoryDraft(story.title, story.author.orEmpty(), sections)
    }

    private fun section(title: String, text: String): TextStorySection {
        val body = WebStoryEpubWriter.escape(WebStorySanitizer.xmlSafe(text)).replace("\n", "<br/>")
        return TextStorySection(title, "<p>$body</p>", text.take(160), Regex("\\S+").findAll(text).count())
    }

    private fun invalid(): Nothing = throw WebStoryImportException(WebStoryImportException.Reason.INVALID_STORY)
}
