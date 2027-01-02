package com.enve.app.viewmodel

import android.net.Uri
import com.enve.app.data.reader.NarrationHighlight
import com.enve.app.readium.NarrationStyle
import com.enve.app.readium.SmilClip
import org.json.JSONObject
import org.readium.r2.navigator.Decoration
import org.readium.r2.shared.publication.Locator

internal data class NarrationMarks(val passage: Decoration, val word: Decoration? = null)

internal suspend fun narrationDecorations(
    active: Locator,
    clip: SmilClip?,
    mode: NarrationHighlight,
    style: NarrationStyle,
    evaluate: suspend (String) -> String?,
): NarrationMarks {
    fun single(target: Locator) = NarrationMarks(Decoration(id = "readAlong-active", locator = target, style = style))
    if (clip == null) return single(active)
    if (mode == NarrationHighlight.PARAGRAPH) {
        val paragraph = clip.paragraphFragment?.let { active.overlayTarget(it, evaluate) }
            ?: clip.textFragmentId?.let { active.enclosingParagraph(it, evaluate) }
        if (paragraph != null) return single(paragraph)
    }
    val sentence = clip.sentenceFragment?.takeUnless { mode == NarrationHighlight.WORD }
        ?.let { active.overlayTarget(it, evaluate) }
    if (sentence != null && (mode == NarrationHighlight.SENTENCE || mode == NarrationHighlight.PARAGRAPH)) {
        return single(sentence)
    }
    val word = clip.textFragmentId?.let { active.overlayTarget(it, evaluate) } ?: active
    if (sentence == null) return single(word)
    return NarrationMarks(
        passage = Decoration(
            id = "readAlong-active",
            locator = sentence,
            style = style.copy(strength = (style.strength * 0.38).toInt(), underline = false),
        ),
        word = Decoration(id = "readAlong-word", locator = word, style = style),
    )
}

private const val TEXT_DIRECTIVE = ":~:text="

private data class TextDirective(val start: String, val end: String?, val before: String?, val after: String?) {
    fun rangeScript() = """
        (() => {
            const text = document.body.textContent, head = ${JSONObject.quote(start)}, tail = ${JSONObject.quote(end.orEmpty())};
            const before = ${JSONObject.quote(before.orEmpty())}, after = ${JSONObject.quote(after.orEmpty())};
            let i = -1;
            while ((i = text.indexOf(head, i + 1)) >= 0) {
                if (i < before.length || !text.startsWith(before, i - before.length)) continue;
                const j = text.indexOf(tail, i + head.length);
                if (j < 0) return null;
                const end = j + tail.length;
                if (!text.startsWith(after, end)) continue;
                const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                const range = document.createRange();
                let node, offset = 0;
                while ((node = walker.nextNode())) {
                    if (offset <= i && i < offset + node.length) range.setStart(node, i - offset);
                    if (end <= offset + node.length) {
                        range.setEnd(node, end - offset);
                        return range;
                    }
                    offset += node.length;
                }
            }
            return null;
        })()
    """.trimIndent()
}

private fun String.textDirective(): TextDirective? {
    if (!startsWith(TEXT_DIRECTIVE)) return null
    val parts = removePrefix(TEXT_DIRECTIVE).split(',').toMutableList()
    val before = parts.firstOrNull()?.takeIf { it.endsWith('-') }?.let { Uri.decode(parts.removeAt(0).dropLast(1)) }
    val after = parts.lastOrNull()?.takeIf { it.startsWith('-') }?.let { Uri.decode(parts.removeAt(parts.lastIndex).drop(1)) }
    val start = parts.firstOrNull()?.takeIf { it.isNotEmpty() }?.let(Uri::decode) ?: return null
    return TextDirective(start, parts.getOrNull(1)?.let(Uri::decode), before, after)
}

internal fun narrationTargetScript(fragment: String): String =
    fragment.textDirective()?.rangeScript() ?: "document.getElementById(${JSONObject.quote(fragment)})"

internal suspend fun Locator.overlayTarget(fragment: String, evaluate: suspend (String) -> String?): Locator? {
    val target = copy(locations = locations.copy(fragments = listOf(fragment), otherLocations = locations.otherLocations - "cssSelector"))
    val directive = fragment.textDirective() ?: return target
    val quote = if (directive.end.isNullOrEmpty()) directive.start else evaluate("${directive.rangeScript()}?.toString()") ?: return null
    return target.copy(text = Locator.Text(before = directive.before, highlight = quote, after = directive.after))
}

private suspend fun Locator.enclosingParagraph(fragment: String, evaluate: suspend (String) -> String?): Locator? {
    val selector = evaluate(
        """
        (() => {
            const target = ${narrationTargetScript(fragment)};
            const element = target instanceof Range ? target.startContainer.parentElement : target;
            let node = element?.closest('p,li,blockquote,pre,figcaption,dt,dd,h1,h2,h3,h4,h5,h6,td,th');
            if (!node) return null;
            const path = [];
            while (node && node !== document.body) {
                if (node.id) { path.unshift('#' + CSS.escape(node.id)); break; }
                path.unshift(':nth-child(' + (Array.prototype.indexOf.call(node.parentElement.children, node) + 1) + ')');
                node = node.parentElement;
                if (node === document.body) path.unshift('body');
            }
            return path.join(' > ');
        })()
        """.trimIndent(),
    ) ?: return null
    return copy(locations = locations.copy(fragments = emptyList(), otherLocations = locations.otherLocations + ("cssSelector" to selector)))
}
