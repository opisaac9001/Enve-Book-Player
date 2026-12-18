package com.enve.app.webimport

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal sealed interface WebArticleRefresh {
    data object Unchanged : WebArticleRefresh

    data class Blocked(val reason: String) : WebArticleRefresh

    data class Append(val story: PortableStory, val updated: PortableStory, val paragraphs: Int) : WebArticleRefresh

    companion object {
        private const val PARAGRAPH = "\n\n"
        private const val PREFIX = "local-"

        fun source(story: PortableStory): HttpUrl? =
            story.source?.takeIf { story.follow == null && story.chapters.isNotEmpty() && StoryArchiveCodec.validUrl(it) }
                ?.toHttpUrlOrNull()?.takeIf { origin ->
                    story.chapters.all { it.url == null || it.url.toHttpUrlOrNull()?.host == origin.host }
                }

        fun text(page: WebStoryPage): String = StoryBookText.plain("<section><h1></h1>${page.bodyXhtml}</section>")

        fun compare(story: PortableStory, fetched: String): WebArticleRefresh {
            val saved = StoryBookText.normalize(story.chapters.joinToString(PARAGRAPH) { it.text })
            val current = StoryBookText.normalize(fetched)
            if (current == saved) return Unchanged
            if (saved.isEmpty() || !current.startsWith(saved + PARAGRAPH)) {
                return Blocked("The article no longer starts with your saved text. It may have been shortened or rewritten, so nothing was changed.")
            }
            val added = current.substring(saved.length + PARAGRAPH.length)
            val paragraphs = added.split(PARAGRAPH).count { it.isNotBlank() }
            if (paragraphs == 0) return Unchanged
            val first = saved.split(PARAGRAPH).count { it.isNotBlank() }
            val key = added.split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")
            val id = PREFIX + StoryArchiveCodec.stableID("article-refresh:" + story.id + ":$first:$key")
            if (story.chapters.any { it.id == id }) return Unchanged
            val count = story.chapters.size + 1
            val section = StorySection(id, "Continued $count", added, story.source, local = true)
            val updated = story.copy(chapters = story.chapters + section, modified = maxOf(System.currentTimeMillis(), story.modified + 1))
            return Append(story, updated, paragraphs)
        }
    }
}
