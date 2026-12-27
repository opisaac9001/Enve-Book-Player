package com.enve.app.readium

import kotlinx.serialization.Serializable

@Serializable
data class SpeechCues(
    val boxes: Mode = Mode.Off,
    val opening: String = "Start of text box",
    val closing: String = "End of text box",
    val boxPauseMs: Int = 1500,
    val breaks: Mode = Mode.Off,
    val line: String = "Line break",
    val linePauseMs: Int = 1500,
    val scope: Scope = Scope.All,
) {
    @Serializable enum class Mode { Off, Speak, Pause }
    @Serializable enum class Scope { All, Single, Paragraph }

    val active: Boolean get() = boxes != Mode.Off || breaks != Mode.Off

    fun sanitized() = copy(
        opening = phrase(opening),
        closing = phrase(closing),
        line = phrase(line).ifBlank { "Line break" },
        boxPauseMs = duration(boxPauseMs),
        linePauseMs = duration(linePauseMs),
    )

    internal data class Cue(val offset: Int, val phrase: String = "", val pauseMs: Int = 0)

    internal fun plan(
        text: String,
        previous: EbookTTSParagraph?,
        current: EbookTTSParagraph,
    ): List<Cue> {
        if (current.literal || (boxes == Mode.Off && breaks == Mode.Off)) return emptyList()
        val prior = previous?.takeUnless { it.literal }
        val sameResource = prior != null && prior.locator?.href == current.locator?.href
        val box = current.box
        val entering = box != null && (!sameResource || prior.box != box)
        val leftBox = prior?.box != null && prior.endsBox && enabled(boxes, closing)
        return buildList {
            fun cue(at: Int, mode: Mode, phrase: String, duration: Int) {
                when (mode) {
                    Mode.Off -> Unit
                    Mode.Speak -> if (phrase.isNotBlank()) add(Cue(at, phrase))
                    Mode.Pause -> add(Cue(at, pauseMs = duration))
                }
            }
            fun lineBreak(at: Int, single: Boolean) {
                if (scope == Scope.All || (single && scope == Scope.Single) || (!single && scope == Scope.Paragraph)) {
                    cue(at, breaks, line, linePauseMs)
                }
            }

            if (entering && enabled(boxes, opening)) {
                cue(0, boxes, opening, boxPauseMs)
            } else if (prior != null && !leftBox) {
                lineBreak(0, sameResource && (current.singleBreak ?: (current.selector != null && current.selector == prior.selector)))
            }
            if (breaks != Mode.Off) {
                for (gap in gaps.findAll(text)) {
                    if (gap.range.first == 0 || gap.range.last == text.lastIndex) continue
                    lineBreak(gap.range.last + 1, gap.value.trimEnd(' ', '\t').let { it.length == 1 || it == "\r\n" })
                }
            }
            if (box != null && current.endsBox) cue(text.length, boxes, closing, boxPauseMs)
        }
    }

    private fun enabled(mode: Mode, phrase: String) = mode == Mode.Pause || mode == Mode.Speak && phrase.isNotBlank()

    private fun duration(millis: Int) = (millis.coerceIn(250, 5000) + 125) / 250 * 250

    private fun phrase(value: String): String {
        val clipped = value.take(80).replace(controls, " ").trim()
        return if (clipped.lastOrNull()?.isHighSurrogate() == true) clipped.dropLast(1) else clipped
    }

    companion object {
        private val controls = Regex("[\\x00-\\x1f\\x7f]+")
        private val gaps = Regex("[\\r\\n][\\r\\n \\t]*")

        internal fun box(selector: String?): String? {
            if (selector == null || !selector.contains("blockquote", ignoreCase = true)) return null
            val parts = selector.split('>').map(String::trim)
            val index = parts.indexOfFirst { it.substringBefore('.').substringBefore(':').equals("blockquote", ignoreCase = true) }
            return if (index < 0) null else parts.take(index + 1).joinToString(">")
        }
    }
}
