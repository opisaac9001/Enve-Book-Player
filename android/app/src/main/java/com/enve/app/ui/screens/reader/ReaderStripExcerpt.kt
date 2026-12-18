package com.enve.app.ui.screens.reader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object ReaderStripExcerptMath {
    fun plainText(html: String): String {
        val body = html
            .replace(HIDDEN_BLOCKS, " ")
            .replace(TAG, " ")
        return ENTITY.replace(body) { match -> decodeEntity(match.groupValues[1]) ?: match.value }
            .replace(WHITESPACE, " ")
            .trim()
    }

    fun excerpt(text: String, progression: Double, maxChars: Int = EXCERPT_CHARS): String? {
        if (text.isBlank()) return null
        val anchor = (progression.coerceIn(0.0, 1.0) * text.length).toInt().coerceIn(0, text.lastIndex)
        val reach = (anchor - SENTENCE_REACH).coerceAtLeast(0)
        val sentence = SENTENCE_END.findAll(text.substring(reach, anchor)).lastOrNull()
        val start = when {
            sentence != null -> reach + sentence.range.last + 1
            anchor == 0 -> 0
            else -> text.lastIndexOf(' ', anchor - 1) + 1
        }
        val limit = (start + maxChars).coerceAtMost(text.length)
        val end = if (limit < text.length) text.lastIndexOf(' ', limit).takeIf { it > start } ?: limit else limit
        val passage = text.substring(start, end).trim().ifEmpty { return null }
        val lead = if (start > 0 && sentence == null) "…" else ""
        val tail = if (end < text.length) "…" else ""
        return "$lead$passage$tail"
    }

    fun revealable(target: Float, current: Float, totalPages: Int, spoilerSafe: Boolean): Boolean =
        !spoilerSafe || target - current < ReaderPageStripMath.commitThreshold(totalPages)

    private fun decodeEntity(name: String): String? = when {
        name.startsWith("#x", ignoreCase = true) -> name.drop(2).toIntOrNull(16)?.let(::codePoint)
        name.startsWith("#") -> name.drop(1).toIntOrNull()?.let(::codePoint)
        else -> NAMED_ENTITIES[name]
    }

    private fun codePoint(value: Int): String? =
        if (Character.isValidCodePoint(value)) String(Character.toChars(value)) else null

    private const val EXCERPT_CHARS = 220
    private const val SENTENCE_REACH = 160
    private val HIDDEN_BLOCKS = Regex("""(?is)<(head|script|style|rt)\b.*?</\1\s*>""")
    private val TAG = Regex("""(?s)<[^>]*>""")
    private val ENTITY = Regex("""&(#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);""")
    private val WHITESPACE = Regex("""\s+""")
    private val SENTENCE_END = Regex("""[.!?…]["'”’)\]]*\s+""")
    private val NAMED_ENTITIES = mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "mdash" to "—",
        "ndash" to "–",
        "hellip" to "…",
        "lsquo" to "‘",
        "rsquo" to "’",
        "ldquo" to "“",
        "rdquo" to "”",
    )
}

internal class ReaderStripExcerpts {
    private var source: Any? = null
    private val texts = object : LinkedHashMap<String, String>(CACHED_RESOURCES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > CACHED_RESOURCES
    }

    suspend fun excerpt(source: Any, href: String, progression: Double, load: suspend () -> String?): String? {
        if (this.source !== source) {
            this.source = source
            texts.clear()
        }
        val text = texts[href] ?: run {
            val html = load() ?: return null
            withContext(Dispatchers.Default) { ReaderStripExcerptMath.plainText(html) }
        }
        if (this.source !== source) return null
        texts[href] = text
        return ReaderStripExcerptMath.excerpt(text, progression)
    }

    private companion object {
        const val CACHED_RESOURCES = 8
    }
}
