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
        if (spine.size !in 1..maxChapters || zip.size() !in (spine.size + 5)..(spine.size + 31)) invalid()
        val files = doc.select("manifest > item").associate { it.id() to it.attr("href") }
        val expected = mutableSetOf("mimetype", "META-INF/container.xml", "OEBPS/content.opf", "OEBPS/nav.xhtml", "OEBPS/style.css")
        if (files["story-links"] == "links.xhtml") {
            val index = zip.getEntry("OEBPS/links.xhtml") ?: invalid()
            if (index.size !in 1..8_388_608L) invalid()
            expected += index.name
        }
        val cover = files["cover-image"]?.also { path ->
            if (!path.matches(Regex("cover[.](jpg|png|gif|webp)"))) invalid()
            val entry = zip.getEntry("OEBPS/$path") ?: invalid()
            if (entry.size !in 1..WebStoryPackage.MAX_COVER_BYTES) invalid()
            expected += entry.name
        }
        val media = files.filterKeys { it.startsWith("media-") }
        if (media.size > 24) invalid()
        var budget = 24L * 1024 * 1024
        for (path in media.values) {
            if (!path.matches(Regex("media/[a-f0-9]{64}[.]jpg"))) invalid()
            val entry = zip.getEntry("OEBPS/$path") ?: invalid()
            if (entry.size !in 1..minOf(budget, 4_194_304L)) invalid()
            budget -= entry.size
            val data = ByteArray(entry.size.toInt())
            java.io.DataInputStream(zip.getInputStream(entry)).use {
                it.readFully(data)
                if (it.read() != -1) invalid()
            }
            if (WebStoryImageFormat.detect(data) != WebStoryImageFormat.JPEG || WebStoryEpubWriter.illustrationPath(data) != path) invalid()
            expected += entry.name
        }
        val chapters = spine.mapIndexed { index, item ->
            val href = WebStoryPackage.chapterHref(index)
            expected += "OEBPS/$href"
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
        if (zip.size() != expected.size || zip.entries().asSequence().any { it.isDirectory || !expected.remove(it.name) }) invalid()
        return WebStorySourceManifest(
            cover = cover,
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
