#if os(iOS)
import Foundation
import NaturalLanguage
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import UIKit

struct ReaderNarrationFocus: Equatable {
    let scrolling: Bool
    let follows: Bool
    let highlights: Bool
    let unit: ReadAloudGranularityMode
    let color: ReadAloudHighlightColor
    let style: ReadAloudHighlightStyle
    let strength: Double

    init(_ appearance: ClassicReaderAppearance) {
        scrolling = appearance.scrollEnabled
        follows = appearance.readAloudFollowEnabled
        highlights = appearance.readAloudHighlightEnabled
        unit = appearance.readAloudGranularityMode
        color = appearance.readAloudHighlightColor
        style = appearance.readAloudHighlightStyle
        strength = appearance.readAloudHighlightStrength
    }

    var decoration: Decoration.Style {
        let tint = color.uiColor.withAlphaComponent(strength)
        switch style {
        case .fill:
            return Decoration.Style(id: "enve-saved-highlight", config: Decoration.Style.HighlightConfig(tint: tint, isActive: false))
        case .underline:
            return .underline(tint: tint, isActive: false)
        }
    }

    func overlayDecorations(active: Locator, sentence: [Locator], paragraph: Locator?) -> [Decoration] {
        guard highlights else { return [] }
        if unit == .paragraph, let paragraph {
            return [Decoration(id: "overlay-paragraph", locator: paragraph, style: decoration)]
        }
        let word = Decoration(id: "overlay-active", locator: active, style: decoration)
        guard unit != .wordOnly, !sentence.isEmpty else { return [word] }
        let combined = unit == .auto || unit == .sentenceAndWord
        let background = Decoration.Style(
            id: "enve-saved-highlight",
            config: Decoration.Style.HighlightConfig(tint: color.uiColor.withAlphaComponent(strength * 0.38), isActive: false)
        )
        let context = sentence.enumerated().map { index, locator in
            Decoration(id: "overlay-sentence-\(index)", locator: locator, style: combined ? background : decoration)
        }
        return combined ? context + [word] : context
    }

    func speechLocator(_ range: Locator, paragraph: Locator?) -> Locator {
        guard let paragraph, paragraph.href.isEquivalentTo(range.href) else { return range }
        switch unit {
        case .auto, .sentenceAndWord, .wordOnly: return range
        case .paragraph: return paragraph
        case .sentenceOnly:
            guard let text = paragraph.text.highlight, let word = range.text.highlight, !word.isEmpty else { return range }
            if word == text { return paragraph }
            // Readium prepends up to 50 characters from the previous paragraph to the spoken range.
            let before = range.text.before ?? ""
            let after = range.text.after ?? ""
            let context = before + word + after
            guard let bounds = context.range(of: text),
                let start = context.index(context.startIndex, offsetBy: before.count, limitedBy: context.endIndex),
                bounds.contains(start)
            else { return range }
            let tokenizer = NLTokenizer(unit: .sentence)
            tokenizer.string = context
            let sentence = tokenizer.tokenRange(at: start).clamped(to: bounds)
            guard !sentence.isEmpty else { return range }
            return range.copy(text: { $0 = Locator.Text(highlight: context)[sentence] })
        }
    }
}

struct ReaderNarrationViewport: Decodable {
    struct Box: Decodable {
        let top: Double
        let bottom: Double

        var height: Double { bottom - top }
    }

    let visible: Bool
    let viewport: Box
    let active: Box
    let paragraph: Box?
    let selector: String?
    var quote: String? = nil

    func scrollDelta(byParagraph: Bool, progress: Double = 0) -> Double {
        guard viewport.height > 0 else { return 0 }
        let target: Box
        if byParagraph, let paragraph, paragraph.height <= viewport.height {
            target = paragraph
        } else if active.height > viewport.height {
            let center = active.top + active.height * min(1, max(0, progress))
            let margin = min(20, viewport.height / 8)
            target = Box(top: max(active.top, center - margin), bottom: min(active.bottom, center + margin))
        } else {
            target = active
        }
        guard target.top < viewport.top - 1 || target.bottom > viewport.bottom + 1 else { return 0 }
        return (target.top + target.bottom - viewport.top - viewport.bottom) / 2
    }

    func paragraphLocator(from locator: Locator) -> Locator? {
        guard let selector else { return nil }
        return locator.copy(locations: {
            $0 = .init()
            $0.cssSelector = selector
        }, text: { $0 = .init() })
    }

    static func measure(fragment: String, in navigator: EPUBNavigatorViewController) async -> Self? {
        var target: [String: String] = [:]
        if fragment.hasPrefix(":~:text=") {
            guard let text = TextFragment.parse(String(fragment.dropFirst(":~:text=".count))) else { return nil }
            target["quote"] = text.textStart
            target["end"] = text.textEnd
            target["before"] = text.prefix
            target["after"] = text.suffix
        } else {
            target["id"] = fragment
        }
        return await measure(target, in: navigator)
    }

    static func measure(
        speech: Locator, sentence: Locator?, in navigator: EPUBNavigatorViewController
    ) async -> Self? {
        if let sentence, sentence != speech, let viewport = await measureRange(sentence, in: navigator),
            viewport.active.height <= viewport.viewport.height {
            return viewport
        }
        guard !Task.isCancelled else { return nil }
        return await measureRange(speech, in: navigator)
    }

    private static func measureRange(_ speech: Locator, in navigator: EPUBNavigatorViewController) async -> Self? {
        guard speech.locations.cssSelector != nil || speech.text.highlight?.isEmpty == false else { return nil }
        var target: [String: String] = [:]
        target["selector"] = speech.locations.cssSelector
        target["quote"] = speech.text.highlight
        target["before"] = speech.text.before.map { String($0.suffix(64)) }
        target["after"] = speech.text.after.map { String($0.prefix(64)) }
        return await measure(target, in: navigator)
    }

    private static func measure(_ target: [String: String], in navigator: EPUBNavigatorViewController) async -> Self? {
        guard let script = script(target), case .success(let value) = await navigator.evaluateJavaScript(script),
            let result = value as? String else { return nil }
        return try? JSONDecoder().decode(Self.self, from: Data(result.utf8))
    }

    static func script(_ target: [String: String]) -> String? {
        guard let data = try? JSONEncoder().encode(target) else { return nil }
        return """
        (() => {
            const t = \(String(decoding: data, as: UTF8.self));
            let root = document.body;
            if (t.id) root = document.getElementById(t.id);
            if (t.selector) {
                try { root = document.querySelector(t.selector); } catch { return null; }
            }
            if (!root) return null;
            let active = root, element = root;
            if (t.quote) {
                const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
                const nodes = [];
                let text = '';
                while (walker.nextNode()) {
                    const node = walker.currentNode;
                    if (!node.length) continue;
                    nodes.push({node, start: text.length, end: text.length + node.length});
                    text += node.data;
                }
                let start = -1, end;
                while (true) {
                    start = text.indexOf(t.quote, start + 1);
                    if (start < 0) return null;
                    end = start + t.quote.length;
                    if (t.end) {
                        const tail = text.indexOf(t.end, end);
                        if (tail < 0) return null;
                        end = tail + t.end.length;
                    }
                    const before = t.before || '', after = t.after || '';
                    if (!t.selector && (before.length > start || end + after.length > text.length)) continue;
                    if (!before.endsWith(text.slice(Math.max(0, start - before.length), start)) ||
                        !after.startsWith(text.slice(end, end + after.length))) continue;
                    break;
                }
                const first = nodes.find(n => n.end > start);
                const last = nodes.find(n => n.end >= end);
                if (!first || !last) return null;
                active = document.createRange();
                active.setStart(first.node, start - first.start);
                active.setEnd(last.node, end - last.start);
                element = first.node.parentElement;
            }
            let block = element.closest('p,li,blockquote,pre,figcaption,dt,dd,h1,h2,h3,h4,h5,h6');
            if (!block) {
                const parent = element.closest('div');
                if (parent && !parent.querySelector('p,div,section,article,li')) block = parent;
            }
            const box = node => {
                const rect = node.getBoundingClientRect();
                return {top: rect.top, bottom: rect.bottom};
            };
            const path = [];
            for (let node = block; node && node !== document.body; node = node.parentElement) {
                if (node.id) { path.unshift('#' + CSS.escape(node.id)); break; }
                path.unshift(':nth-child(' + (Array.prototype.indexOf.call(node.parentElement.children, node) + 1) + ')');
                if (node.parentElement === document.body) path.unshift('body');
            }
            const style = getComputedStyle(document.documentElement);
            const viewport = {top: parseFloat(style.paddingTop) || 0, bottom: innerHeight - (parseFloat(style.paddingBottom) || 0)};
            const bounds = box(active);
            if (bounds.bottom <= bounds.top) return null;
            const visible = Array.from(active.getClientRects()).some(r => r.width > 0 && r.height > 0 &&
                r.right > 0 && r.left < innerWidth && r.bottom > viewport.top && r.top < viewport.bottom);
            return JSON.stringify({viewport, visible, quote: t.end ? active.toString() : null, active: bounds, paragraph: block && box(block), selector: path.join(' > ') || null});
        })()
        """
    }
}
#endif
