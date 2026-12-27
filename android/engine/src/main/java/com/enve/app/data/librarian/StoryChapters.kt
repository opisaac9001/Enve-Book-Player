package com.enve.app.data.librarian

internal object StoryChapters {
    private val heading = Regex("""(?im)^[ \t]*chapter *(?:[ivxlcdm]+|\d+|one|two|three|four|five|six|seven|eight|nine|ten)\b(?:[.:—-][^\n]{0,90})?[ \t]*$""")
    private val front = Regex("""(?im)^(?:table of contents|contents|list of illustrations|preface|foreword|introduction|copyright|acknowledgments|dedication|the project gutenberg ebook of|editor’s note|author’s note)\b""")
    private val end = Regex("""(?im)^(?:\*+ *END OF THE PROJECT GUTENBERG|THE FULL PROJECT GUTENBERG|ENDNOTES$|ABOUT THE AUTHOR$|AFTERWORD$)""")
    private val part = Regex("""(?im)^\s*part +(?:[ivxlcdm]+|\d+)\b""")
    private val ornament = Regex("""(?im)^\[(?:Copyright|Illustration)[^\n]*]\s*$""")

    fun sections(title: String, text: String): List<Pair<String, String>> {
        val body = text.take(end.find(text)?.range?.first ?: text.length)
        val headers = heading.findAll(body).toList()
        val editorial = front.containsMatchIn(title) || front.containsMatchIn(body.take(1200))
        val start = if (editorial) headers.indexOfFirst { header ->
            val following = body.substring(header.range.last + 1, minOf(body.length, header.range.last + 401)).trimStart()
            following.lineSequence().take(3).any { it.length > 80 && !heading.matches(it) }
        } else 0
        if (start < 0) return emptyList()
        if (headers.isEmpty()) {
            if (body.length < 250 && part.containsMatchIn(body)) return emptyList()
            val clean = ornament.replace(body, "")
            return if (clean.isBlank()) emptyList() else listOf(title to clean)
        }
        return buildList {
            if (!editorial && headers.first().range.first > 0) {
                val prefix = ornament.replace(body.take(headers.first().range.first), "").trim()
                if (prefix.length > 240) add(title to prefix)
            }
            for (i in start..headers.lastIndex) {
                val header = headers[i]
                val next = headers.getOrNull(i + 1)?.range?.first ?: body.length
                var content = ornament.replace(body.substring(header.range.last + 1, next), "").trim()
                if (content.isEmpty()) continue
                val subtitle = content.substringBefore('\n')
                if (subtitle.length in 2..84 && (subtitle == subtitle.uppercase() || title.endsWith(subtitle)) && '\n' in content) {
                    content = content.substringAfter('\n').trim()
                }
                val label = header.value.trim().replace(Regex("(?i)^chapter *"), "Chapter ")
                val key = title.takeIf { it.startsWith(label, ignoreCase = true) && it.length <= 100 } ?: label
                add(key to content)
            }
        }
    }

    fun append(
        target: MutableList<Pair<String, String>>,
        title: String,
        text: String,
        parts: List<Pair<String, String>> = sections(title, text),
    ) {
        for ((i, part) in parts.withIndex()) {
            if (i == 0 && part.first == title && parts.size > 1 && target.isNotEmpty() && !heading.containsMatchIn(text.take(100))) {
                val previous = target.removeAt(target.lastIndex)
                target.add(previous.first to previous.second + "\n" + part.second)
            } else target += part
        }
    }
}
