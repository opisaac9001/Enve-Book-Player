package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.webimport.WebStoryImportException.Reason
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.util.zip.ZipFile

internal object SavedRoyalRoadStory {
    fun read(
        zip: ZipFile,
        opf: String,
        maxChapters: Int,
        text: (String) -> String,
    ): WebStorySourceManifest {
        val doc = Jsoup.parse(opf, "", Parser.xmlParser())
        fun field(name: String) = doc.getElementsByTag("dc:$name").singleOrNull()?.text()
        val source = field("source")?.toHttpUrlOrNull() ?: invalid()
        val route = RoyalRoadSource.route(source) ?: invalid()
        if (route.chapterId != null || !source.isHttps || source.port != 443) invalid()
        val uid = doc.getElementById("book-id")?.text()?.removePrefix("urn:uuid:") ?: invalid()
        val spine = doc.select("spine > itemref")
        if (spine.size !in 1..maxChapters || zip.size() != spine.size + 5) invalid()
        val files = doc.select("manifest > item").associate { it.id() to it.attr("href") }
        val chapters = spine.mapIndexed { index, item ->
            val href = WebStoryPackage.chapterHref(index)
            val key = item.attr("idref")
            if (key != "chapter-${index + 1}" || files[key] != href) invalid()
            val page = Jsoup.parse(text(href), "", Parser.xmlParser())
            val link = page.selectFirst("body > section > p.source:last-child > a") ?: invalid()
            if (link.text() != "Original page") invalid()
            val url = link.attr("href").toHttpUrlOrNull() ?: invalid()
            val chapter = RoyalRoadSource.route(url) ?: invalid()
            if (chapter.fictionId != route.fictionId || !WebStoryUrls.sameOrigin(source, url)) invalid()
            WebStorySourceChapter(chapter.chapterId ?: invalid(), page.title(), href, url.toString())
        }
        return WebStorySourceManifest(
            kind = WebStoryFollowKind.ROYAL_ROAD,
            packageId = uid,
            sourceUrl = source.toString(),
            title = field("title") ?: invalid(),
            author = field("creator"),
            description = field("description"),
            language = field("language") ?: invalid(),
            chapters = chapters,
        )
    }

    private fun invalid(): Nothing = throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
}
