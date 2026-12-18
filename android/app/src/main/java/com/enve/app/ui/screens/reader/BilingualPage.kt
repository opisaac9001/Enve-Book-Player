package com.enve.app.ui.screens.reader

import java.text.BreakIterator
import java.util.Locale
import java.util.UUID

internal data class BilingualPage(val id: String, val sentences: List<String>) {
    companion object {
        fun from(text: String, language: String?): BilingualPage {
            val locale = language?.let(Locale::forLanguageTag) ?: Locale.getDefault()
            val splitter = BreakIterator.getSentenceInstance(locale)
            val sentences = buildList {
                for (line in text.lineSequence()) {
                    val paragraph = line.trim().replace(Regex("\\s+"), " ")
                    if (paragraph.isEmpty()) continue
                    splitter.setText(paragraph)
                    var start = splitter.first()
                    var end = splitter.next()
                    while (end != BreakIterator.DONE) {
                        var rest = paragraph.substring(start, end).trim()
                        while (rest.length > 1000) {
                            val space = rest.lastIndexOf(' ', 1000)
                            val cut = when {
                                space > 0 -> space
                                rest[999].isHighSurrogate() -> 999
                                else -> 1000
                            }
                            add(rest.substring(0, cut))
                            rest = rest.substring(cut).trimStart()
                        }
                        if (rest.isNotEmpty()) add(rest)
                        start = end
                        end = splitter.next()
                    }
                }
            }
            return BilingualPage(UUID.randomUUID().toString(), sentences)
        }
    }
}

internal object ReadiumPassage {
    val script = """
        (() => {
            const visible = rect => rect.width > 0 && rect.height > 0 &&
                rect.right > 0 && rect.left < innerWidth && rect.bottom > 0 && rect.top < innerHeight
            const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT)
            const probe = document.createRange()
            const hits = (node, start, end) => {
                probe.setStart(node, start)
                probe.setEnd(node, end)
                return Array.from(probe.getClientRects()).some(visible)
            }
            let first, last
            for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                if (!node.data.trim() || !hits(node, 0, node.length)) continue
                if (node.parentElement.closest('script, style, [hidden], [aria-hidden="true"]') ||
                    getComputedStyle(node.parentElement).visibility !== 'visible') continue
                if (!first) first = node
                last = node
            }
            if (!first) return ''
            const boundary = (node, start) => {
                let low = 0, high = node.length
                while (low + 1 < high) {
                    const mid = (low + high) >>> 1
                    if (start ? hits(node, 0, mid) : !hits(node, mid, node.length)) high = mid
                    else low = mid
                }
                return start ? low : high
            }
            const range = document.createRange()
            range.setStart(first, boundary(first, true))
            range.setEnd(last, boundary(last, false))
            const passage = visibleRange => {
                if (!visibleRange?.startContainer?.isConnected) return ''
                const range = visibleRange.cloneRange()
                const { startContainer: a, startOffset: i, endContainer: b, endOffset: j } = range
                if (a.nodeType === 3 && i > 0) {
                    const before = a.data.slice(Math.max(0, i - 400), i)
                    const tail = before.match(/[^.?!。？！\n]*$/u)[0]
                    if (tail.length < 400) range.setStart(a, i - tail.length)
                }
                if (b.nodeType === 3 && j < b.length && !/[.?!。？！]\s*$/u.test(b.data.slice(0, j))) {
                    const extra = b.data.slice(j, j + 400).match(/^[^.?!。？！\n]*[.?!。？！]/u)
                    if (extra) range.setEnd(b, j + extra[0].length)
                }
                const copy = range.cloneContents()
                for (const el of copy.querySelectorAll('script,style,[hidden],[aria-hidden="true"]')) el.remove()
                for (const el of copy.querySelectorAll('p,div,li,br,h1,h2,h3,h4,h5,h6,blockquote,tr')) el.after('\n')
                return copy.textContent.trim().slice(0, 16000)
            }
            return passage(range)
        })()
    """.trimIndent()
}
