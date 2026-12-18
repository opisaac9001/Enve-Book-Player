package com.enve.app.onboarding

import com.enve.core.data.model.BookSource
import java.net.URI
import java.net.URLDecoder

enum class SetupLink(val source: BookSource, val serverUrl: String, private val path: String) {
    AUDIOBOOKSHELF(BookSource.AUDIOBOOKSHELF, "https://books.envemedia.com", "/audiobookshelf"),
    GRIMMORY(BookSource.GRIMMORY, "https://read.envemedia.com", "/grimmory");

    companion object {
        fun parse(link: String): SetupLink? {
            val uri = runCatching { URI(link) }.getOrNull() ?: return null
            if (uri.scheme != "enve-book" || uri.rawAuthority != "setup" || uri.rawFragment != null) return null
            val setup = entries.firstOrNull { it.path == uri.rawPath } ?: return null
            val query = uri.rawQuery ?: return setup
            val server = query.takeIf { '&' !in it }?.removePrefix("server=")?.takeIf { it != query } ?: return null
            val decoded = runCatching { URLDecoder.decode(server, "UTF-8") }.getOrNull() ?: return null
            return setup.takeIf { decoded == it.serverUrl }
        }
    }
}
