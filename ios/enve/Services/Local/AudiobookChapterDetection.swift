import Foundation

nonisolated enum AudiobookChapterDetection {
    nonisolated struct Marker: Equatable, Sendable {
        var title: String
        let offset: TimeInterval
    }

    nonisolated struct CueSection: Equatable, Sendable {
        let fileName: String?
        var markers: [Marker]
    }

    static let maximumCueSheetBytes = 512 * 1024
    static let maximumFolderCueSheets = 8
    static let maximumMediaMarkersLength = 1_000_000
    static let maximumMarkersPerFile = 2_000
    private static let duplicateMarkerTolerance: TimeInterval = 0.5

    static func cueSections(from text: String) -> [CueSection] {
        var sections: [CueSection] = []
        var trackNumber: Int?
        var trackTitle: String?
        var placedMarker: (section: Int, marker: Int)?
        let trimmed = CharacterSet.whitespaces.union(CharacterSet(charactersIn: "\u{FEFF}"))

        for rawLine in text.components(separatedBy: .newlines) {
            let line = rawLine.trimmingCharacters(in: trimmed)
            guard let separator = line.firstIndex(where: \.isWhitespace) else { continue }
            let argument = line[separator...].trimmingCharacters(in: .whitespaces)

            switch line[..<separator].uppercased() {
            case "FILE":
                sections.append(CueSection(fileName: cueValue(argument, dropsTrailingType: true), markers: []))
            case "TRACK":
                trackNumber = argument.split(whereSeparator: \.isWhitespace).first.flatMap { Int($0) }
                trackTitle = nil
                placedMarker = nil
            case "TITLE":
                // A TITLE before the first TRACK names the disc, not a chapter.
                guard trackNumber != nil, let title = cueValue(argument, dropsTrailingType: false) else { continue }
                trackTitle = title
                if let placedMarker {
                    sections[placedMarker.section].markers[placedMarker.marker].title = title
                }
            case "INDEX":
                // INDEX 00 is pregap; a track starts at INDEX 01, which may follow a later FILE line.
                let parts = argument.split(whereSeparator: \.isWhitespace)
                guard let number = trackNumber, placedMarker == nil, parts.count == 2, Int(parts[0]) == 1,
                    let offset = cueTime(parts[1])
                else { continue }
                if sections.isEmpty {
                    sections.append(CueSection(fileName: nil, markers: []))
                }
                let section = sections.count - 1
                guard sections[section].markers.count < maximumMarkersPerFile else { continue }
                sections[section].markers.append(
                    Marker(title: trackTitle ?? String(format: "Track %02d", number), offset: offset)
                )
                placedMarker = (section, sections[section].markers.count - 1)
            default:
                continue
            }
        }
        return sections
    }

    /// Maps CUE sections onto the selected audio files by name only. Returns nil when any section
    /// references a file outside the selection, so a sheet never widens what the import reads.
    static func assign(
        _ sections: [CueSection],
        toFileNames fileNames: [String],
        sheetNamedFor namedIndex: Int?
    ) -> [Int: [Marker]]? {
        guard !sections.isEmpty else { return nil }
        var assigned: [Int: [Marker]] = [:]
        var claimed = Set<Int>()
        for section in sections {
            let index =
                section.fileName.flatMap { matchingIndex(for: $0, in: fileNames) }
                ?? (sections.count == 1 ? namedIndex : nil)
            guard let index, claimed.insert(index).inserted else { return nil }
            if !section.markers.isEmpty {
                assigned[index] = section.markers
            }
        }
        return assigned.isEmpty ? nil : assigned
    }

    static func mediaMarkers(fromXML xml: String) -> [Marker] {
        guard xml.utf16.count <= maximumMediaMarkersLength,
            let markerPattern = try? NSRegularExpression(
                pattern: #"<Marker\b[^>]*>(.*?)</Marker>"#,
                options: [.caseInsensitive, .dotMatchesLineSeparators]
            )
        else { return [] }

        return markerPattern.matches(in: xml, range: NSRange(xml.startIndex..., in: xml))
            .prefix(maximumMarkersPerFile)
            .compactMap { match in
                guard let bodyRange = Range(match.range(at: 1), in: xml) else { return nil }
                let body = String(xml[bodyRange])
                guard let offset = element("Time", in: body).flatMap(markerTime) else { return nil }
                return Marker(title: element("Name", in: body) ?? "", offset: offset)
            }
    }

    static func continuationBase(of title: String) -> String? {
        guard
            let pattern = try? NSRegularExpression(
                pattern: #"^(.*?)(?:^|[\s,:;(\[\-\x{2013}\x{2014}]+)(?:continued|cont['\x{2019}]d|cont\.?)\s*[)\]]?\s*$"#,
                options: .caseInsensitive
            ),
            let match = pattern.firstMatch(in: title, range: NSRange(title.startIndex..., in: title)),
            let range = Range(match.range(at: 1), in: title)
        else { return nil }
        return title[range].trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Builds one book timeline from per-file markers. Audio before a file's first marker belongs to
    /// the preceding chapter, and an explicit "continued" marker extends it instead of starting another.
    static func chapters(from files: [(duration: TimeInterval, markers: [Marker])]) -> [LocalChapter] {
        var starts: [(title: String, start: TimeInterval)] = []
        var fileStart: TimeInterval = 0

        for file in files {
            guard file.duration.isFinite, file.duration > 0 else { return [] }
            var lastOffset = -duplicateMarkerTolerance
            let markers = file.markers
                .filter { $0.offset.isFinite && $0.offset >= 0 && $0.offset < file.duration }
                .sorted { $0.offset < $1.offset }

            for marker in markers where marker.offset - lastOffset >= duplicateMarkerTolerance {
                lastOffset = marker.offset
                let title = marker.title.trimmingCharacters(in: .whitespacesAndNewlines)
                if let previous = starts.last, isContinuation(title, of: previous.title) { continue }
                starts.append((title.isEmpty ? "Chapter \(starts.count + 1)" : title, fileStart + marker.offset))
            }
            fileStart += file.duration
        }

        guard !starts.isEmpty else { return [] }
        starts[0].start = 0

        return starts.indices.compactMap { index in
            let start = starts[index].start
            let end = index + 1 < starts.count ? starts[index + 1].start : fileStart
            guard end > start else { return nil }
            return LocalChapter(
                id: "ch_\(index)",
                title: starts[index].title,
                startTime: start,
                endTime: end,
                duration: end - start
            )
        }
    }

    private static func isContinuation(_ title: String, of previousTitle: String) -> Bool {
        guard let base = continuationBase(of: title) else { return false }
        return base.isEmpty || comparable(base) == comparable(previousTitle)
    }

    private static func comparable(_ title: String) -> String {
        title.lowercased()
            .components(separatedBy: CharacterSet.alphanumerics.inverted)
            .filter { !$0.isEmpty }
            .joined(separator: " ")
    }

    private static func matchingIndex(for reference: String, in fileNames: [String]) -> Int? {
        let name = (reference.replacingOccurrences(of: "\\", with: "/") as NSString).lastPathComponent.lowercased()
        let lowered = fileNames.map { $0.lowercased() }
        if let exact = lowered.firstIndex(of: name) { return exact }

        // CUE sheets often name the original rip (WAV/FLAC) of a file that was later transcoded.
        let stem = (name as NSString).deletingPathExtension
        let matches = lowered.indices.filter { (lowered[$0] as NSString).deletingPathExtension == stem }
        return matches.count == 1 ? matches[0] : nil
    }

    private static func cueValue(_ argument: String, dropsTrailingType: Bool) -> String? {
        let value: Substring
        if argument.hasPrefix("\"") {
            let body = argument.dropFirst()
            guard let close = body.firstIndex(of: "\"") else { return nil }
            value = body[..<close]
        } else if dropsTrailingType, let last = argument.lastIndex(where: \.isWhitespace) {
            value = argument[..<last]
        } else {
            value = Substring(argument)
        }
        let trimmed = value.trimmingCharacters(in: .whitespaces)
        return trimmed.isEmpty ? nil : trimmed
    }

    /// CUE times are MM:SS:FF with 75 frames per second; minutes may exceed 99.
    private static func cueTime(_ value: Substring) -> TimeInterval? {
        let parts = value.split(separator: ":").compactMap { Int($0) }
        guard parts.count == 3, parts[0] >= 0, (0..<60).contains(parts[1]), (0..<75).contains(parts[2]) else {
            return nil
        }
        return TimeInterval(parts[0] * 60 + parts[1]) + TimeInterval(parts[2]) / 75
    }

    private static func markerTime(_ value: String) -> TimeInterval? {
        let parts = value.split(separator: ":", omittingEmptySubsequences: false).map { Double($0) }
        guard (1...3).contains(parts.count),
            parts.allSatisfy({ $0.map { $0.isFinite && $0 >= 0 } ?? false })
        else { return nil }
        return parts.reduce(0) { $0 * 60 + ($1 ?? 0) }
    }

    private static func element(_ name: String, in xml: String) -> String? {
        guard
            let pattern = try? NSRegularExpression(
                pattern: "<\(name)\\b[^>]*>(.*?)</\(name)>",
                options: [.caseInsensitive, .dotMatchesLineSeparators]
            ),
            let match = pattern.firstMatch(in: xml, range: NSRange(xml.startIndex..., in: xml)),
            let range = Range(match.range(at: 1), in: xml)
        else { return nil }

        let value = xml[range].trimmingCharacters(in: .whitespacesAndNewlines)
        if value.hasPrefix("<![CDATA["), value.hasSuffix("]]>") {
            return String(value.dropFirst(9).dropLast(3)).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return [("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&apos;", "'"), ("&#39;", "'"), ("&amp;", "&")]
            .reduce(value) { $0.replacingOccurrences(of: $1.0, with: $1.1) }
    }
}
