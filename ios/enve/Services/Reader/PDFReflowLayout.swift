import CoreGraphics
import Foundation

nonisolated struct PDFReflowLine: Codable, Sendable, Equatable {
    var text: String
    /// Normalized to the displayed page, origin at the top left.
    var frame: CGRect
}

nonisolated struct PDFReflowAnchor: Codable, Sendable, Hashable {
    static let pageHeader = -1

    var page: Int
    var block: Int

    static func header(_ page: Int) -> PDFReflowAnchor {
        PDFReflowAnchor(page: page, block: pageHeader)
    }
}

nonisolated struct PDFReflowRegion: Codable, Sendable, Equatable {
    enum Kind: String, Codable, Sendable {
        case figure, table, equation, columns, scan
    }

    var kind: Kind
    var frame: CGRect
    var caption: String?
    var altText: String?
    var imageName: String?
    var aspectRatio = 1.0
}

nonisolated enum PDFReflowBlock: Codable, Sendable, Equatable {
    case heading(String)
    case paragraph(String)
    case region(PDFReflowRegion)

    var text: String? {
        switch self {
        case .heading(let text), .paragraph(let text): text
        case .region(let region): region.caption
        }
    }

    var searchableText: String {
        switch self {
        case .heading(let text), .paragraph(let text): text
        case .region(let region): [region.caption, region.altText].compactMap { $0 }.joined(separator: " ")
        }
    }

    var isRegion: Bool {
        if case .region = self { return true }
        return false
    }
}

nonisolated enum PDFReflowPageFlag: String, Codable, Sendable, CaseIterable {
    case columnOrderUncertain
    case sparseText
    case needsOCR
    case recognizedText
    case complexContent
}

nonisolated struct PDFReflowPage: Codable, Sendable, Equatable {
    var index: Int
    var blocks: [PDFReflowBlock]
    var flags: Set<PDFReflowPageFlag>
    /// Source area of each block on the displayed page, or empty when blocks can't be located on the original.
    var frames: [CGRect] = []

    var isMappingReliable: Bool {
        flags.isDisjoint(with: [.columnOrderUncertain, .needsOCR])
    }

    var hasBlockFrames: Bool {
        isMappingReliable && !frames.isEmpty && frames.count == blocks.count
    }

    func frame(of block: Int) -> CGRect? {
        hasBlockFrames && frames.indices.contains(block) ? frames[block] : nil
    }

    /// The first block in reading order that is still visible below a normalized top edge.
    func block(atVisibleTop y: CGFloat) -> Int? {
        guard hasBlockFrames else { return nil }
        return frames.indices.first { frames[$0].maxY > y } ?? frames.indices.last
    }

    var imageNames: [String] {
        blocks.compactMap {
            if case .region(let region) = $0 { return region.imageName }
            return nil
        }
    }
}

nonisolated struct PDFReflowAnalysis: Sendable, Equatable {
    var blocks: [PDFReflowBlock]
    var frames: [CGRect]
    var flags: Set<PDFReflowPageFlag>
}

nonisolated enum PDFReflowLayoutAnalyzer {
    private nonisolated struct Placed {
        var block: PDFReflowBlock
        var frame: CGRect
    }

    private nonisolated enum Item {
        case line(PDFReflowLine)
        case region(PDFReflowRegion)

        var frame: CGRect {
            switch self {
            case .line(let line): line.frame
            case .region(let region): region.frame
            }
        }
    }

    private static let mathScalars = Set("=+<>^_|±×÷√∑∏∫∞≈≠≤≥∂∇′″".unicodeScalars)
    private static let sentenceEndings = Set(".!?:;\"”’)]")

    static func analyze(_ rawLines: [PDFReflowLine], pageLabel: String?) -> PDFReflowAnalysis {
        let lines = rawLines.filter {
            $0.frame.width > 0 && $0.frame.height > 0
                && !collapsed($0.text).isEmpty
                && !isPageFurniture($0, label: pageLabel)
        }
        guard !lines.isEmpty else { return PDFReflowAnalysis(blocks: [], frames: [], flags: [.sparseText]) }
        let lineHeight = median(lines.map { Double($0.frame.height) }).map { CGFloat($0) } ?? 0.012
        let items = classify(lines, lineHeight: lineHeight)

        guard let segments = readingOrder(items, lineHeight: lineHeight) else {
            let frame = padded(lines.reduce(CGRect.null) { $0.union($1.frame) }, by: lineHeight)
            let region = PDFReflowRegion(
                kind: .columns,
                frame: frame,
                altText: lines.map { collapsed($0.text) }.joined(separator: " ")
            )
            return PDFReflowAnalysis(blocks: [.region(region)], frames: [frame], flags: [.columnOrderUncertain, .complexContent])
        }

        var placed: [Placed] = []
        for (offset, segment) in segments.enumerated() {
            placed += assemble(segment, lineHeight: lineHeight, isFirst: offset == 0, isLast: offset == segments.count - 1)
        }
        placed = attachingCaptions(placed)
        let blocks = placed.map(\.block)

        var flags: Set<PDFReflowPageFlag> = []
        let hasRegions = blocks.contains(where: \.isRegion)
        if hasRegions { flags.insert(.complexContent) }
        let characters = blocks.reduce(0) { $0 + ($1.isRegion ? 0 : ($1.text?.count ?? 0)) }
        if characters < 200, !hasRegions { flags.insert(.sparseText) }
        return PDFReflowAnalysis(blocks: blocks, frames: placed.map(\.frame), flags: flags)
    }

    private static func classify(_ lines: [PDFReflowLine], lineHeight: CGFloat) -> [Item] {
        var formulas: [PDFReflowLine] = []
        var prose: [PDFReflowLine] = []
        for line in lines {
            if isFormula(line.text) { formulas.append(line) } else { prose.append(line) }
        }

        var tableRows: [[PDFReflowLine]] = []
        var tables: [[[PDFReflowLine]]] = []
        var remaining: [PDFReflowLine] = []
        func closeTable() {
            if tableRows.count >= 2 { tables.append(tableRows) } else { remaining += tableRows.flatMap { $0 } }
            tableRows = []
        }
        for row in rows(of: prose, lineHeight: lineHeight) {
            let gaps = row.reduce(0) { $0 + internalGaps(in: $1.text) }
            let medianWidth = row.map(\.frame.width).sorted()[row.count / 2]
            // Narrow cells separate tables from multi-column prose, whose baselines often align too.
            let isTabular = (row.count >= 3 && medianWidth < 0.22) || (gaps >= 2 && row.count + gaps >= 3)
            guard isTabular else {
                closeTable()
                remaining += row
                continue
            }
            if let previous = tableRows.last,
               let top = row.map(\.frame.minY).min(), let bottom = previous.map(\.frame.maxY).max(),
               top - bottom > lineHeight * 2.5 {
                closeTable()
            }
            tableRows.append(row)
        }
        closeTable()

        var items = remaining.map(Item.line)
        for table in tables {
            let cells = table.flatMap { $0 }
            items.append(.region(PDFReflowRegion(
                kind: .table,
                frame: padded(cells.reduce(CGRect.null) { $0.union($1.frame) }, by: lineHeight * 0.5),
                altText: table.map { $0.map { collapsed($0.text) }.joined(separator: ", ") }.joined(separator: ". ")
            )))
        }

        var merged: [(frame: CGRect, text: [String])] = []
        for line in formulas.sorted(by: { $0.frame.minY < $1.frame.minY }) {
            if let last = merged.last, line.frame.minY - last.frame.maxY < lineHeight,
               line.frame.minX < last.frame.maxX, line.frame.maxX > last.frame.minX {
                merged[merged.count - 1] = (last.frame.union(line.frame), last.text + [collapsed(line.text)])
            } else {
                merged.append((line.frame, [collapsed(line.text)]))
            }
        }
        items += merged.map {
            Item.region(PDFReflowRegion(kind: .equation, frame: padded($0.frame, by: lineHeight * 0.5), altText: $0.text.joined(separator: " ")))
        }
        return items
    }

    private static func rows(of lines: [PDFReflowLine], lineHeight: CGFloat) -> [[PDFReflowLine]] {
        var rows: [[PDFReflowLine]] = []
        for line in lines.sorted(by: { $0.frame.midY < $1.frame.midY }) {
            if let row = rows.last, let anchor = row.first, abs(line.frame.midY - anchor.frame.midY) < lineHeight * 0.5 {
                rows[rows.count - 1].append(line)
            } else {
                rows.append([line])
            }
        }
        return rows.map { $0.sorted { $0.frame.minX < $1.frame.minX } }
    }

    private static func internalGaps(in text: String) -> Int {
        text.trimmingCharacters(in: .whitespacesAndNewlines).matches(of: /\S(?:\t+| {3,})(?=\S)/).count
    }

    static func isFormula(_ text: String) -> Bool {
        let scalars = text.unicodeScalars.filter { !CharacterSet.whitespacesAndNewlines.contains($0) }
        guard scalars.count >= 3 else { return false }
        // Private-use glyphs and replacement characters mean the font's text mapping can't be trusted.
        if scalars.contains(where: { (0xE000...0xF8FF).contains($0.value) || $0.value == 0xFFFD }) { return true }
        let math = scalars.filter {
            mathScalars.contains($0)
                || (0x2190...0x22FF).contains($0.value)
                || (0x1D400...0x1D7FF).contains($0.value)
        }.count
        return Double(math) / Double(scalars.count) >= 0.2
    }

    static func isPageFurniture(_ line: PDFReflowLine, label: String?) -> Bool {
        guard line.frame.minY < 0.07 || line.frame.maxY > 0.93 else { return false }
        let text = collapsed(line.text)
        guard text.count <= 80 else { return false }
        if text.wholeMatch(of: /\d{1,5}|[ivxlcdm]{1,8}|[IVXLCDM]{1,8}/) != nil { return true }
        guard let label, !label.isEmpty else { return false }
        let tokens = text.split(separator: " ")
        return tokens.first.map(String.init) == label || tokens.last.map(String.init) == label
    }

    /// Returns nil when the column structure can't be ordered with confidence.
    private static func readingOrder(_ items: [Item], lineHeight: CGFloat) -> [[Item]]? {
        let sorted = { (items: [Item]) in items.sorted { readingKey($0, lineHeight) < readingKey($1, lineHeight) } }
        guard let gutter = gutter(in: items) else { return [sorted(items)] }
        let left = items.filter { $0.frame.maxX <= gutter }
        let right = items.filter { $0.frame.minX >= gutter }
        if Self.gutter(in: left) != nil || Self.gutter(in: right) != nil { return nil }
        let spanning = items.filter { $0.frame.minX < gutter && $0.frame.maxX > gutter }.sorted { $0.frame.minY < $1.frame.minY }

        var segments: [[Item]] = []
        var lastWasSpanning = false
        var top = -CGFloat.infinity
        for boundary in spanning.map(Optional.some) + [nil] {
            let bottom = boundary?.frame.midY ?? .infinity
            for column in [left, right] {
                let band = sorted(column.filter { $0.frame.midY >= top && $0.frame.midY < bottom })
                guard !band.isEmpty else { continue }
                segments.append(band)
                lastWasSpanning = false
            }
            guard let boundary else { break }
            if lastWasSpanning {
                segments[segments.count - 1].append(boundary)
            } else {
                segments.append([boundary])
            }
            lastWasSpanning = true
            top = boundary.frame.midY
        }
        return segments
    }

    private static func readingKey(_ item: Item, _ lineHeight: CGFloat) -> (Int, CGFloat) {
        (Int((item.frame.midY / max(lineHeight * 0.6, 0.001)).rounded(.down)), item.frame.minX)
    }

    private static func gutter(in items: [Item]) -> CGFloat? {
        guard items.count >= 6,
              let minX = items.map(\.frame.minX).min(),
              let maxX = items.map(\.frame.maxX).max(),
              maxX - minX > 0.2 else { return nil }
        let width = maxX - minX
        let frames = items.map(\.frame)
        var best: (x: CGFloat, crossers: Int, balance: Int)?
        var x = minX + width * 0.2
        while x <= maxX - width * 0.2 {
            defer { x += 0.005 }
            var left: [CGRect] = []
            var right: [CGRect] = []
            var crossers = 0
            for frame in frames {
                if frame.maxX <= x { left.append(frame) } else if frame.minX >= x { right.append(frame) } else { crossers += 1 }
            }
            guard left.count >= 3, right.count >= 3, crossers <= max(1, frames.count / 8) else { continue }
            let besideEachOther = left.filter { frame in right.contains { $0.minY < frame.maxY && $0.maxY > frame.minY } }.count
            guard besideEachOther >= 3 else { continue }
            let balance = min(left.count, right.count)
            if let current = best, crossers > current.crossers || (crossers == current.crossers && balance <= current.balance) {
                continue
            }
            best = (x, crossers, balance)
        }
        return best?.x
    }

    private static func assemble(_ segment: [Item], lineHeight: CGFloat, isFirst: Bool, isLast: Bool) -> [Placed] {
        let left = segment.map(\.frame.minX).min() ?? 0
        let right = segment.map(\.frame.maxX).max() ?? 1
        let width = max(right - left, 0.01)
        let figureGap = max(0.08, lineHeight * 5)
        var blocks: [Placed] = []
        var paragraph = ""
        var paragraphFrame = CGRect.null
        var heading = ""
        var headingFrame = CGRect.null
        var previous: CGRect?
        var previousWasHeading = false

        func flushParagraph() {
            if !paragraph.isEmpty { blocks.append(Placed(block: .paragraph(paragraph), frame: paragraphFrame)) }
            paragraph = ""
            paragraphFrame = .null
        }

        func flushHeading() {
            if !heading.isEmpty { blocks.append(Placed(block: .heading(heading), frame: headingFrame)) }
            heading = ""
            headingFrame = .null
        }

        func flush() {
            flushParagraph()
            flushHeading()
        }

        func figure(from top: CGFloat, to bottom: CGFloat) -> Bool {
            guard bottom - top > figureGap else { return false }
            flush()
            let frame = CGRect(x: left, y: top, width: width, height: bottom - top)
            blocks.append(Placed(block: .region(PDFReflowRegion(kind: .figure, frame: frame)), frame: frame))
            return true
        }

        if isFirst, let first = segment.first {
            _ = figure(from: 0.04, to: first.frame.minY - lineHeight * 0.3)
        }

        for item in segment {
            switch item {
            case .region(let region):
                if let above = previous {
                    _ = figure(from: above.maxY + lineHeight * 0.3, to: region.frame.minY - lineHeight * 0.3)
                }
                flush()
                blocks.append(Placed(block: .region(region), frame: region.frame))
                previous = region.frame
                previousWasHeading = false
            case .line(let line):
                let frame = line.frame
                let text = collapsed(line.text)
                let isHeading = frame.height > lineHeight * 1.3 && text.count <= 120
                var startsNew = true
                if let above = previous {
                    let gap = frame.minY - above.maxY
                    let sameRow = frame.minY < above.maxY - lineHeight * 0.3
                    if figure(from: above.maxY + lineHeight * 0.3, to: frame.minY - lineHeight * 0.3) {
                        startsNew = true
                    } else if sameRow {
                        startsNew = false
                    } else if gap > lineHeight * 0.9 {
                        startsNew = true
                    } else if isHeading || previousWasHeading {
                        startsNew = isHeading != previousWasHeading
                    } else {
                        let indented = frame.minX - left > width * 0.025 && above.minX - left <= width * 0.015
                        let shortEnding = above.maxX < right - width * 0.15 && paragraph.last.map(sentenceEndings.contains) == true
                        startsNew = indented || shortEnding
                    }
                }

                if isHeading {
                    flushParagraph()
                    if startsNew || heading.isEmpty {
                        flushHeading()
                        heading = text
                        headingFrame = frame
                    } else {
                        heading += " " + text
                        headingFrame = headingFrame.union(frame)
                    }
                } else {
                    if !heading.isEmpty {
                        flushHeading()
                        startsNew = true
                    }
                    if startsNew || paragraph.isEmpty {
                        flushParagraph()
                        paragraph = text
                        paragraphFrame = frame
                    } else if paragraph.hasSuffix("-"), text.first?.isLowercase == true {
                        paragraph = String(paragraph.dropLast()) + text
                        paragraphFrame = paragraphFrame.union(frame)
                    } else {
                        paragraph += " " + text
                        paragraphFrame = paragraphFrame.union(frame)
                    }
                }
                previous = frame
                previousWasHeading = isHeading
            }
        }
        flush()
        if isLast, let bottom = segment.map(\.frame.maxY).max() {
            _ = figure(from: bottom + lineHeight * 0.3, to: 0.96)
        }
        return blocks
    }

    private static func attachingCaptions(_ blocks: [Placed]) -> [Placed] {
        func captionable(_ placed: Placed) -> PDFReflowRegion? {
            guard case .region(let region) = placed.block, region.caption == nil, region.kind != .columns, region.kind != .scan else { return nil }
            return region
        }

        var result = blocks
        var index = 0
        while index < result.count {
            guard case .paragraph(let text) = result[index].block, isCaption(text) else {
                index += 1
                continue
            }
            let preferred: PDFReflowRegion.Kind = text.lowercased().hasPrefix("table") ? .table : .figure
            let candidates = [index + 1, index - 1].filter { result.indices.contains($0) && captionable(result[$0]) != nil }
            guard let target = candidates.first(where: { captionable(result[$0])?.kind == preferred }) ?? candidates.first,
                  var region = captionable(result[target]) else {
                index += 1
                continue
            }
            region.caption = text
            result[target] = Placed(block: .region(region), frame: result[target].frame.union(result[index].frame))
            result.remove(at: index)
        }
        return result
    }

    static func isCaption(_ text: String) -> Bool {
        text.prefixMatch(of: /(?i)(?:figure|fig\.|table|chart|map|plate|diagram|exhibit|illustration)\s*[0-9ivxlc]/) != nil
    }

    static func rotated(_ rect: CGRect, by rotation: Int) -> CGRect {
        switch ((rotation % 360) + 360) % 360 {
        case 90: CGRect(x: 1 - rect.maxY, y: rect.minX, width: rect.height, height: rect.width)
        case 180: CGRect(x: 1 - rect.maxX, y: 1 - rect.maxY, width: rect.width, height: rect.height)
        case 270: CGRect(x: rect.minY, y: 1 - rect.maxX, width: rect.height, height: rect.width)
        default: rect
        }
    }

    /// Maps a displayed, top-left normalized frame back into PDF page space for `bounds`.
    static func pageRect(_ normalized: CGRect, bounds: CGRect, rotation: Int) -> CGRect {
        let unrotated = rotated(normalized, by: -rotation)
        return CGRect(
            x: bounds.minX + unrotated.minX * bounds.width,
            y: bounds.maxY - unrotated.maxY * bounds.height,
            width: unrotated.width * bounds.width,
            height: unrotated.height * bounds.height
        )
    }

    static func normalizedPoint(_ point: CGPoint, bounds: CGRect, rotation: Int) -> CGPoint {
        guard bounds.width > 0, bounds.height > 0 else { return .zero }
        let unrotated = CGRect(x: (point.x - bounds.minX) / bounds.width, y: (bounds.maxY - point.y) / bounds.height, width: 0, height: 0)
        return rotated(unrotated, by: rotation).origin
    }

    /// Baselines use Vision's normalized, bottom-left coordinates. Positive results rise to the right.
    static func skewDegrees(baselines: [(start: CGPoint, end: CGPoint)], aspectRatio: CGFloat) -> Double {
        let angles = baselines.compactMap { baseline -> Double? in
            let dx = Double((baseline.end.x - baseline.start.x) * aspectRatio)
            let dy = Double(baseline.end.y - baseline.start.y)
            guard dx > 0.1 else { return nil }
            return atan2(dy, dx) * 180 / .pi
        }
        guard angles.count >= 3, let value = median(angles), abs(value) <= 15 else { return 0 }
        return value
    }

    /// Rotates a top-left normalized frame about the page centre to match an image rotated by `-degrees`.
    static func deskewed(_ line: PDFReflowLine, degrees: Double, aspectRatio: CGFloat) -> PDFReflowLine {
        let radians = CGFloat(degrees * .pi / 180)
        let dx = (line.frame.midX - 0.5) * aspectRatio
        let dy = line.frame.midY - 0.5
        let x = 0.5 + (dx * cos(radians) - dy * sin(radians)) / aspectRatio
        let y = 0.5 + dx * sin(radians) + dy * cos(radians)
        let frame = CGRect(x: x - line.frame.width / 2, y: y - line.frame.height / 2, width: line.frame.width, height: line.frame.height)
        return PDFReflowLine(text: line.text, frame: frame)
    }

    static func relative(_ frame: CGRect, to content: CGRect) -> CGRect {
        CGRect(
            x: (frame.minX - content.minX) / content.width,
            y: (frame.minY - content.minY) / content.height,
            width: frame.width / content.width,
            height: frame.height / content.height
        )
    }

    static func padded(_ rect: CGRect, by amount: CGFloat) -> CGRect {
        rect.insetBy(dx: -amount, dy: -amount).intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
    }

    static func samplePageIndices(characterCounts: [Int], pageCount: Int) -> [Int] {
        guard pageCount > 2 else { return Array(0..<max(pageCount, 0)) }
        let counts = characterCounts.count == pageCount ? characterCounts : Array(repeating: 1, count: pageCount)
        let nonzero = counts.filter { $0 > 0 }.sorted()
        let typical = nonzero.isEmpty ? 0 : nonzero[nonzero.count / 2]
        func pick(from start: Int, excluding excluded: Int?) -> Int {
            let ordered = Array(start..<pageCount) + Array(0..<start)
            return ordered.first { $0 != excluded && counts[$0] >= typical } ?? ordered.first { $0 != excluded } ?? start
        }
        let first = pick(from: pageCount / 3, excluding: nil)
        let second = pick(from: pageCount * 2 / 3, excluding: first)
        return [first, second].sorted()
    }

    static func citations(in text: String) -> [(range: Range<String.Index>, label: String)] {
        text.matches(of: /(?i)\b(?:pp?\.|pages?)\s*(\d{1,5})\b/).map { ($0.range, String($0.output.1)) }
    }

    static func collapsed(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    private static func median<T: BinaryFloatingPoint>(_ values: [T]) -> T? {
        guard !values.isEmpty else { return nil }
        return values.sorted()[values.count / 2]
    }
}

nonisolated struct PDFReflowMark: Sendable, Hashable {
    var id: String
    var pageIndex: Int
    var text: String
    var colorHex: String
    var note: String?
}

nonisolated enum PDFReflowMarkStatus: Sendable, Equatable {
    case matched(PDFReflowAnchor)
    case ambiguous([PDFReflowAnchor])
    case unmatched
    case pending
}

nonisolated struct PDFReflowMarkResult: Sendable, Equatable, Identifiable {
    var mark: PDFReflowMark
    var status: PDFReflowMarkStatus

    var id: String { mark.id }
}

nonisolated enum PDFReflowMarkMatcher {
    private static let options: String.CompareOptions = [.caseInsensitive, .diacriticInsensitive]

    /// A reviewed choice only applies while it is still one of the candidate locations.
    static func status(of mark: PDFReflowMark, in pages: [Int: PDFReflowPage], resolved: PDFReflowAnchor? = nil) -> PDFReflowMarkStatus {
        let needle = normalized(mark.text)
        guard needle.count >= 2 else { return .unmatched }
        guard let page = pages[mark.pageIndex] else { return .pending }
        var candidates = anchors(of: needle, in: page)
        if candidates.isEmpty {
            candidates = [mark.pageIndex - 1, mark.pageIndex + 1].compactMap { pages[$0] }.flatMap { anchors(of: needle, in: $0) }
        }
        switch candidates.count {
        case 0: return .unmatched
        case 1: return .matched(candidates[0])
        default:
            if let resolved, candidates.contains(resolved) { return .matched(resolved) }
            return .ambiguous(candidates)
        }
    }

    static func candidates(in status: PDFReflowMarkStatus) -> [PDFReflowAnchor] {
        guard case .ambiguous(let anchors) = status else { return [] }
        var seen: Set<PDFReflowAnchor> = []
        return anchors.filter { seen.insert($0).inserted }
    }

    /// Locates reflowed text in a page's native text, where it may wrap across lines or hyphenate.
    static func range(of text: String, inPageText pageText: String) -> NSRange? {
        let exact = (pageText as NSString).range(of: text, options: options)
        if exact.location != NSNotFound { return exact }
        let words = normalized(text).split(separator: " ").map { NSRegularExpression.escapedPattern(for: String($0)) }
        guard !words.isEmpty,
              let expression = try? NSRegularExpression(pattern: words.joined(separator: "[\\s\\u00AD-]+"), options: [.caseInsensitive]) else { return nil }
        return expression.firstMatch(in: pageText, range: NSRange(pageText.startIndex..., in: pageText))?.range
    }

    static func normalized(_ text: String) -> String {
        PDFReflowLayoutAnalyzer.collapsed(text.replacing(/-\s+(?=\p{Ll})/, with: ""))
    }

    static func occurrences(of needle: String, in text: String) -> [Range<String.Index>] {
        var ranges: [Range<String.Index>] = []
        var searchStart = text.startIndex
        while searchStart < text.endIndex, let range = text.range(of: needle, options: options, range: searchStart..<text.endIndex) {
            ranges.append(range)
            searchStart = range.upperBound
        }
        return ranges
    }

    private static func anchors(of needle: String, in page: PDFReflowPage) -> [PDFReflowAnchor] {
        page.blocks.enumerated().flatMap { offset, block in
            Array(repeating: PDFReflowAnchor(page: page.index, block: offset), count: occurrences(of: needle, in: block.searchableText).count)
        }
    }
}
