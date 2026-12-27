package com.enve.plex

private val audiobookLabel = Regex("""audio[\s._-]*books?(?![\p{L}\p{N}])|\bbooks?\b""", RegexOption.IGNORE_CASE)

internal fun isLikelyPlexAudiobookSection(
    type: String,
    title: String,
    agent: String?,
    scanner: String?,
): Boolean {
    if (!type.equals("artist", ignoreCase = true)) return false
    return listOfNotNull(title, agent, scanner).any {
        it.contains("audnexus", ignoreCase = true) || audiobookLabel.containsMatchIn(it)
    }
}
