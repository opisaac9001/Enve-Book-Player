package com.enve.app.viewmodel

import com.enve.app.data.reader.NarrationFollow
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator

internal data class NarrationBounds(val top: Double, val bottom: Double) {
    val height get() = bottom - top

    fun scrollDistance(viewport: Double, fraction: Double? = null): Double {
        if (height > viewport) {
            if (fraction == null && top <= 0 && bottom >= viewport) return 0.0
            return top + (height * (fraction ?: 0.0) - viewport * 0.1).coerceIn(0.0, height - viewport)
        }
        if (top >= -1 && bottom <= viewport + 1) return 0.0
        return (top + bottom - viewport) / 2
    }
}

internal data class NarrationViewport(
    val height: Double,
    val paragraph: NarrationBounds,
    val sentence: NarrationBounds,
    val word: NarrationBounds?,
    val visible: Boolean,
) {
    fun target(mode: NarrationFollow): NarrationBounds = when {
        mode == NarrationFollow.PARAGRAPH && paragraph.height <= height -> paragraph
        sentence.height > height && word != null -> word
        else -> sentence
    }

    fun nextFraction(): Double? = if (sentence.height > height && sentence.bottom > height + 1) {
        ((height * 0.9 - sentence.top) / sentence.height).coerceIn(0.0, 1.0)
    } else null
}

internal suspend fun EpubNavigatorFragment.narrationViewport(
    fragment: String? = null,
    sentence: Locator? = null,
    paragraph: Locator? = null,
    word: Locator? = null,
): NarrationViewport? {
    val script = """
        (function() {
            const id = ${JSONObject.quote(fragment.orEmpty())};
            const exact = ${JSONObject.quote(sentence?.text?.highlight.orEmpty())};
            const focus = ${JSONObject.quote(word?.text?.highlight.orEmpty())};
            const context = ${JSONObject.quote(word?.text?.before.orEmpty().takeLast(48))};
            const selector = ${JSONObject.quote(paragraph?.locations?.otherLocations?.get("cssSelector") as? String ?: "")};
            const blocks = "p,li,blockquote,dd,dt,figcaption,h1,h2,h3,h4,h5,h6,pre,td,th";
            let sentence = id && ${narrationTargetScript(fragment.orEmpty())}, word;
            let element = sentence instanceof Range ? sentence.startContainer.parentElement : sentence;
            if (!element) {
                if (id || !exact) return null;
                if (selector) {
                    try { element = document.querySelector(selector); } catch (_) {}
                    if (element && !element.textContent.includes(exact)) element = null;
                }
                if (!element) {
                    for (const node of document.querySelectorAll(blocks)) {
                        if (!node.textContent.includes(exact)) continue;
                        if (element && !element.contains(node)) return null;
                        element = node;
                    }
                }
                if (!element) return null;
                const text = element.textContent;
                const start = text.indexOf(exact);
                if (start < 0 || start !== text.lastIndexOf(exact)) return null;
                const locate = (offset, length) => {
                    const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT);
                    const range = document.createRange();
                    let node, cursor = 0, found = false;
                    while ((node = walker.nextNode())) {
                        const end = cursor + node.length;
                        if (!found && offset < end) {
                            range.setStart(node, offset - cursor);
                            found = true;
                        }
                        if (found && offset + length <= end) {
                            range.setEnd(node, offset + length - cursor);
                            return range;
                        }
                        cursor = end;
                    }
                };
                sentence = locate(start, exact.length);
                if (focus) {
                    const index = text.indexOf(context + focus);
                    if (index >= 0 && index === text.lastIndexOf(context + focus)) {
                        word = locate(index + context.length, focus.length);
                    }
                }
            }
            if (!sentence) return null;
            const paragraph = element.closest(blocks) || element;
            const bounds = target => {
                const r = target.getBoundingClientRect();
                return { top:r.top, bottom:r.bottom };
            };
            const visible = Array.from((word || sentence).getClientRects()).some(r =>
                r.height > 0 && r.width > 0 && r.bottom > 0 && r.top < innerHeight && r.right > 0 && r.left < innerWidth);
            return {height:innerHeight, paragraph:bounds(paragraph), sentence:bounds(sentence),
                word:word ? bounds(word) : null, visible:visible};
        })()
    """.trimIndent()
    val raw = evaluateJavascript(script) ?: return null
    val data = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    val height = data.optDouble("height").takeIf { it > 0 && it.isFinite() } ?: return null
    fun bounds(key: String) = data.optJSONObject(key)?.let {
        NarrationBounds(it.optDouble("top"), it.optDouble("bottom")).takeIf { b -> b.height > 0 && b.height.isFinite() }
    }
    val spoken = bounds("sentence") ?: return null
    return NarrationViewport(height, bounds("paragraph") ?: spoken, spoken, bounds("word"), data.optBoolean("visible"))
}

internal suspend fun EpubNavigatorFragment.followNarration(bounds: NarrationBounds, height: Double, fraction: Double? = null) {
    val distance = bounds.scrollDistance(height, fraction)
    if (kotlin.math.abs(distance) >= 1.0) evaluateJavascript("window.scrollBy(0, $distance)")
}
