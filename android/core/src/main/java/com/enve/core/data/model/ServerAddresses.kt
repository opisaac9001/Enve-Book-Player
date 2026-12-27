package com.enve.core.data.model

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
data class ServerAddresses(val home: String, val remote: String) {
    operator fun contains(value: String): Boolean = normalized(value) in listOf(home, remote)

    companion object {
        fun create(home: String, remote: String): ServerAddresses? {
            val local = normalized(home) ?: return null
            val away = normalized(remote) ?: return null
            return if (local == away) null else ServerAddresses(local, away)
        }

        fun supports(source: BookSource): Boolean = when (source) {
            BookSource.GRIMMORY, BookSource.STORYTELLER, BookSource.AUDIOBOOKSHELF, BookSource.JELLYFIN,
            BookSource.EMBY, BookSource.KOMGA, BookSource.KAVITA, BookSource.BOOKORBIT, BookSource.SILO,
            BookSource.ENVE_LIBRARY -> true
            else -> false
        }

        fun normalized(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            val url = (if ("://" in trimmed) trimmed else "https://$trimmed").toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
            return url.toString().trimEnd('/')
        }
    }
}
