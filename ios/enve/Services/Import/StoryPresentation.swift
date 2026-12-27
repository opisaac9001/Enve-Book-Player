#if !os(tvOS)
import Foundation

nonisolated struct StoryVisualRange: Codable, Hashable {
    var start: Int
    var end: Int
    var style: String?
    var href: String?
    var image: Bool?
    var alt: String?

    struct Entry: Decodable {
        let range: StoryVisualRange?
        init(from decoder: any Decoder) throws {
            range = try? StoryVisualRange(from: decoder)
        }
    }

    private static let styles = [
        "bold": "font-weight:bold", "italic": "font-style:italic", "underline": "text-decoration:underline",
        "strike": "text-decoration:line-through", "small": "font-size:smaller", "large": "font-size:larger",
        "super": "vertical-align:super;font-size:smaller", "sub": "vertical-align:sub;font-size:smaller",
        "quote": "display:block;margin:0.6em 1em;padding:0.5em;border-left:0.18em solid currentColor",
        "mono": "font-family:monospace", "courier": "font-family:Courier,monospace",
        "serif": "font-family:serif", "georgia": "font-family:Georgia,serif",
        "times": "font-family:'Times New Roman',serif", "sans": "font-family:sans-serif",
        "arial": "font-family:Arial,sans-serif", "verdana": "font-family:Verdana,sans-serif",
        "tahoma": "font-family:Tahoma,sans-serif", "comic": "font-family:'Comic Sans MS',cursive",
        "impact": "font-family:Impact,fantasy", "cursive": "font-family:cursive", "fantasy": "font-family:fantasy",
    ]

    private var safeLink: String? {
        guard let href, href.utf8.count <= 4096, let url = URL(string: href),
            let scheme = url.scheme?.lowercased(), ["https", "http"].contains(scheme),
            url.user == nil, url.password == nil, url.host?.isEmpty == false
        else { return nil }
        return url.absoluteString
    }

    static func chapters(_ ranges: [Self]?, text: NSString, starts: [Int]) -> [[Self]] {
        var result = [[Self]](repeating: [], count: starts.count)
        guard let ranges, !ranges.isEmpty, starts.first == 0 else { return result }
        let ends = Array(starts.dropFirst()) + [text.length]
        guard zip(starts, ends).allSatisfy({ $0 < $1 }) else { return result }
        func valid(_ offset: Int) -> Bool {
            (0...text.length).contains(offset) && (offset == text.length || !(0xdc00...0xdfff).contains(text.character(at: offset)))
        }
        var chapter = 0
        var budget = 2_000_000
        var open: [Int] = []
        for var item in ranges.prefix(30_000).sorted(by: { $0.start == $1.start ? $0.end > $1.end : $0.start < $1.start }) {
            guard item.start <= item.end, valid(item.start), valid(item.end) else { continue }
            if let style = item.style, styles[style] != nil, item.start < item.end {
                item = Self(start: item.start, end: item.end, style: style)
            } else if let href = item.safeLink {
                item = Self(start: item.start, end: item.end, href: href, image: item.image == true ? true : nil,
                            alt: item.alt.map { String($0.prefix(200)) })
            } else { continue }
            if item.start < item.end {
                open.removeAll { $0 <= item.start }
                guard open.count < 16 else { continue }
                open.append(item.end)
            }
            while chapter + 1 < starts.count, item.start >= ends[chapter] { chapter += 1 }
            var index = chapter
            repeat {
                budget -= 64 + (item.href?.utf8.count ?? 0) + (item.alt?.utf8.count ?? 0)
                if budget < 0 { return result }
                var local = item
                local.start = max(0, item.start - starts[index])
                local.end = min(ends[index], item.end) - starts[index]
                result[index].append(local)
                index += 1
            } while index < starts.count && starts[index] < item.end
        }
        for index in result.indices {
            result[index].sort { $0.start == $1.start ? $0.end > $1.end : $0.start < $1.start }
        }
        return result
    }

    static func relocated(_ ranges: [Self]?, from original: String, to text: String) -> [Self]? {
        guard let ranges, !ranges.isEmpty, text != original else { return ranges }
        let source = original as NSString
        let target = text as NSString
        let prefix = source.commonPrefix(with: text, options: [.literal]).utf16.count
        let limit = min(source.length, target.length) - prefix
        var suffix = 0
        while suffix < limit && source.character(at: source.length - 1 - suffix) == target.character(at: target.length - 1 - suffix) {
            suffix += 1
        }
        var budget = 8_000_000
        var moved: [Self] = []
        for var span in chapters(ranges, text: source, starts: [0])[0] {
            let shift: Int
            if span.end <= prefix && span.start < prefix {
                shift = 0
            } else if span.start >= source.length - suffix {
                shift = target.length - source.length
            } else {
                budget -= target.length
                guard budget >= 0 else { continue }
                let start = max(0, span.start - 16)
                let end = min(source.length, span.end + 16)
                let quote = source.substring(with: NSRange(location: start, length: end - start))
                guard !quote.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
                let first = target.range(of: quote, options: .literal)
                guard first.location != NSNotFound, first == target.range(of: quote, options: [.literal, .backwards]) else { continue }
                shift = first.location - start
            }
            span.start += shift
            span.end += shift
            moved.append(span)
        }
        let valid = chapters(moved, text: target, starts: [0])[0]
        return valid.isEmpty ? nil : valid
    }

    static func xhtml(_ text: String, annotations: [Self]?) -> String {
        guard let annotations, !annotations.isEmpty else { return TextBookXHTML.plain(text) }
        let source = text as NSString
        let ranges = chapters(annotations, text: source, starts: [0])[0]
        guard !ranges.isEmpty else { return TextBookXHTML.plain(text) }
        let starts = Dictionary(grouping: ranges, by: \.start)
        let boundaries = Set(ranges.flatMap { [$0.start, $0.end] } + [0, source.length]).sorted()
        var active: [Self] = []
        var html = "<p>"
        var overhead = 0
        var previous = 0
        for point in boundaries {
            if point > previous {
                var value = WebStoryXML.escape(source.substring(with: NSRange(location: previous, length: point - previous)))
                    .replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
                    .replacingOccurrences(of: "\n", with: "<br/>")
                var opening = ""
                var closing = ""
                var linked = false
                for item in active {
                    if let style = item.style, let css = styles[style] {
                        opening += "<span data-enve-style=\"\(style)\" style=\"\(css)\">"
                        closing = "</span>" + closing
                    } else if let link = item.href, !linked {
                        opening += "<a href=\"\(WebStoryXML.escape(link))\">"
                        closing = "</a>" + closing
                        linked = true
                    }
                }
                overhead += opening.utf8.count + closing.utf8.count
                if overhead > 8 * 1024 * 1024 { return TextBookXHTML.plain(text) }
                if active.isEmpty {
                    value = value.replacingOccurrences(of: "<br/><br/>", with: "</p><p>")
                }
                html += opening + value + closing
            }
            active.removeAll { $0.end <= point }
            for item in starts[point] ?? [] {
                if item.image == true, let href = item.href {
                    html += "<span data-enve-image=\"\(WebStoryXML.escape(href))\" aria-label=\"\(WebStoryXML.escape(item.alt ?? ""))\"></span>"
                } else if item.end > point {
                    active.append(item)
                } else if let href = item.href {
                    html += "<a href=\"\(WebStoryXML.escape(href))\" aria-label=\"\(WebStoryXML.escape(item.alt ?? ""))\"></a>"
                }
            }
            previous = point
        }
        return html + "</p>"
    }
}
#endif
