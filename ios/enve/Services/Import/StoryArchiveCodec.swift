#if os(iOS)
import CryptoKit
import Foundation

nonisolated enum StoryTransferError: LocalizedError {
    case invalid, oversized, busy, changed, conflict(String), unsafe(String)

    var errorDescription: String? {
        switch self {
        case .invalid: "Choose an intact Enve story library or Still Reader v1 backup."
        case .oversized: "This library exceeds the 96 MB transfer limit."
        case .busy: "Close the reader and wait for other updates to finish."
        case .changed: "Your stories changed while syncing. Nothing was overwritten."
        case .conflict(let title): "Both copies of \(title) changed. The originals were kept. Export the copies separately before resolving the differences."
        case .unsafe(let title): "A saved passage in \(title) could not be matched safely. The current book was kept."
        }
    }
}

nonisolated enum StoryArchiveCodec {
    static let limit = 96 * 1024 * 1024

    static func stableID(_ seed: String) -> String {
        var bytes = Array(SHA256.hash(data: Data(seed.utf8)).prefix(16))
        bytes[6] = (bytes[6] & 15) | 80
        bytes[8] = (bytes[8] & 63) | 128
        return bytes.enumerated().map { ([4, 6, 8, 10].contains($0.offset) ? "-" : "") + String(format: "%02x", $0.element) }.joined()
    }

    static func decode(_ data: Data) throws -> StoryArchive {
        guard data.count <= limit else { throw StoryTransferError.oversized }
        do {
            let decoder = JSONDecoder()
            let header = try decoder.decode(Header.self, from: data)
            guard header.version == 1 else { throw StoryTransferError.invalid }
            let result: StoryArchive
            switch header.format {
            case "enve-stories": result = try decoder.decode(StoryArchive.self, from: data)
            case "still-reader-backup": result = try decoder.decode(StillLibrary.self, from: data).archive()
            default: throw StoryTransferError.invalid
            }
            try validate(result)
            return result
        } catch is DecodingError {
            throw StoryTransferError.invalid
        }
    }

    static func encode(_ archive: StoryArchive) throws -> Data {
        try validate(archive)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        let data = try encoder.encode(archive)
        guard data.count <= limit else { throw StoryTransferError.oversized }
        return data
    }

    static func validate(_ archive: StoryArchive) throws {
        func validRules(_ rules: [StoryRule]) -> Bool {
            Set(rules.map(\.id)).count == rules.count && rules.allSatisfy {
                UUID(uuidString: $0.id) != nil && !$0.from.isEmpty && !$0.to.isEmpty
            }
        }
        guard archive.format == "enve-stories", archive.version == 1, archive.books.count <= 2000,
              Set(archive.books.map(\.id)).count == archive.books.count, validRules(archive.rules),
              Set(archive.shelf.keys).isSubset(of: Set(archive.books.map(\.id))),
              archive.shelf.values.allSatisfy({ (0...253402300799999).contains($0.modified) }),
              archive.deletions.count <= StorySyncPlanner.deletionLimit,
              archive.deletions.allSatisfy({
                  !$0.book.isEmpty && UUID(uuidString: $0.mark) != nil && (0...253402300799999).contains($0.modified)
              })
        else { throw StoryTransferError.invalid }
        for book in archive.books {
            let ids = Set(book.chapters.map(\.id))
            let places = book.recentPlaces ?? []
            guard places.count <= 8, Set(places.map(\.id)).count == places.count, places.allSatisfy({
                $0.kind == "recent" && UUID(uuidString: $0.id) != nil && (1...253402300799999).contains($0.modified)
                    && ids.contains($0.chapter) && (0...1).contains($0.fraction) && (0...1).contains($0.percent)
            }) else { throw StoryTransferError.invalid }
            guard (0...253402300799999).contains(book.modified), !book.id.isEmpty, !book.title.isEmpty, !ids.isEmpty, !ids.contains(""),
                  ids.count == book.chapters.count, ids.count <= 10000,
                  book.chapters.allSatisfy({ !$0.title.isEmpty && !$0.text.contains("\0") }),
                  Set(book.marks.map(\.id)).count == book.marks.count, validRules(book.rules),
                  book.marks.allSatisfy({ mark in
                      (0...253402300799999).contains(mark.modified) && ids.contains(mark.chapter) && (0...1).contains(mark.fraction) && (0...1).contains(mark.percent)
                      && (mark.kind == "progress" ? mark.id == "progress" :
                            (["bookmark", "highlight", "note"].contains(mark.kind) && UUID(uuidString: mark.id) != nil))
                  })
            else { throw StoryTransferError.invalid }
            if let follow = book.follow {
                guard Set(follow.unread).isSubset(of: ids), ["royalRoad", "forum", "feed", "ao3"].contains(follow.kind),
                      validURL(follow.url), follow.feed.map(validURL) ?? true
                else { throw StoryTransferError.invalid }
            }
        }
    }

    static func validURL(_ value: String) -> Bool {
        guard let url = URL(string: value), ["https", "http"].contains(url.scheme?.lowercased()),
              url.host != nil, url.user == nil, url.password == nil else { return false }
        return true
    }

    private nonisolated struct Header: Decodable { let format: String; let version: Int }
}

private nonisolated struct StillLibrary: Decodable {
    struct Rule: Decodable {
        let id, from, to: String
        let caseSensitive: Bool?
        func converted(scope: String, prefs: Preferences? = nil) -> StoryRule {
            StoryRule(id: StoryArchiveCodec.stableID("rule:\(scope):\(id)"), from: from, to: to,
                      matchCase: caseSensitive ?? true, enabled: prefs?.enabled != false && prefs?.disabled?.contains(id) != true)
        }
    }
    struct Preferences: Decodable {
        let enabled: Bool?
        let disabled: [String]?
        let rules: [Rule]?
    }
    struct DictionarySettings: Decodable {
        let shared: [Rule]?
        let stories: [String: Preferences]?
    }
    struct Settings: Decodable { let pronunciations: DictionarySettings? }
    struct Heading: Decodable { let start: Int; let title: String }
    struct Bookmark: Decodable { let index: Int; let note: String? }
    struct Item: Decodable {
        let id, title, text: String
        let author, source, updatedAt, coverImage: String?
        let position: Int?
        let chapters: [Heading]?
        let bookmarks: [Bookmark]?
        let annotations: [StoryVisualRange.Entry]?
    }
    struct Watch: Decodable {
        struct Site: Decodable {
            let follow: Bool?
            let feedURL, filter: String?
        }
        struct State: Decodable {
            let posts, fresh: [Int]?
            let auto, locked: Bool?
            let site: Site?

            func reconnect(_ original: PortableStory, headingCount: Int) -> PortableStory {
                guard let source = original.source, let url = URL(string: source), url.scheme == "https" else { return original }
                var story = original
                let kind: String
                let address: URL
                let ids: [String]
                let values = posts ?? []
                if let site, site.follow == true, let feed = site.feedURL.flatMap(StoryBookTransferIDs.webURL), feed.scheme == "https" {
                    kind = "feed"
                    address = feed
                    ids = story.chapters.indices.map { "local-" + StoryArchiveCodec.stableID("\(story.id):\($0)") }
                } else {
                    let route = AO3Source(url: url)
                    let single = route != nil && values == [0]
                    guard values.count == headingCount, !values.isEmpty,
                          single || values.allSatisfy({ (1...999999999999999).contains($0) }),
                          Set(values).count == values.count else { return original }
                    if let route {
                        kind = "ao3"
                        address = route.workURL
                        ids = values.map(String.init)
                    } else if WebStorySourceTrust.royalRoadFictionID(url) != nil {
                        kind = "royalRoad"
                        address = url
                        ids = values.map(String.init)
                    } else if let thread = WebForumThread(url: url) {
                        kind = "forum"
                        address = thread.readerURL(page: 1)
                        ids = values.map { "post-\($0)" }
                    } else { return original }
                }
                let offset = story.chapters.count - ids.count
                guard (0...1).contains(offset) else { return original }
                let unread = (fresh ?? []).compactMap { ids.indices.contains($0) ? ids[$0] : nil }
                let sub = StorySubscription(kind: kind, url: address.absoluteString, feed: kind == "feed" ? address.absoluteString : nil,
                    automatic: auto != false && locked != true, filter: site?.filter ?? "", unread: unread)
                guard let route = StoryBookTransferIDs.source(for: sub), let id = StoryBookTransferIDs.storyID(for: route) else { return original }
                story.id = id
                story.follow = sub
                var mapping: [String: String] = [:]
                for i in story.chapters.indices {
                    let key = i < offset ? "local-" + StoryArchiveCodec.stableID(original.id + ":intro") : ids[i - offset]
                    mapping[story.chapters[i].id] = key
                    story.chapters[i].id = key
                    story.chapters[i].local = key.hasPrefix("local-")
                    if !story.chapters[i].local && kind == "ao3" {
                        story.chapters[i].url = StoryBookTransferIDs.nativeSourceID(
                            for: story.chapters[i], index: i, source: route, known: [:]
                        )
                    } else if !story.chapters[i].local {
                        let path = kind == "forum" ? "/posts/\(values[i - offset])/" : "/fiction/chapter/\(key)"
                        story.chapters[i].url = URL(string: path, relativeTo: address)?.absoluteString
                    }
                }
                for i in story.marks.indices {
                    let old = story.marks[i].chapter
                    story.marks[i].chapter = mapping[old] ?? old
                }
                return story
            }
        }
        let version: Int
        let stories: [String: State]
    }
    let watch: Watch?
    let library: [Item]
    let settings: Settings?

    func archive() throws -> StoryArchive {
        let dictionary = settings?.pronunciations
        let shared = dictionary?.shared ?? []
        let books = try library.map { item -> PortableStory in
            let text = item.text as NSString
            guard text.length > 0, !item.id.isEmpty else { throw StoryTransferError.invalid }
            var headings = item.chapters ?? []
            if headings.first?.start != 0 { headings.insert(Heading(start: 0, title: item.title), at: 0) }
            func valid(_ index: Int) -> Bool {
                (0...text.length).contains(index) && (index == text.length || !(0xdc00...0xdfff).contains(text.character(at: index)))
            }
            guard headings.count <= 10_000 else { throw StoryTransferError.invalid }
            let ranges = StoryVisualRange.chapters(item.annotations?.compactMap(\.range), text: text, starts: headings.map(\.start))
            let chapters = try headings.enumerated().map { i, heading -> StorySection in
                let end = i + 1 < headings.count ? headings[i + 1].start : text.length
                guard valid(heading.start), valid(end), end > heading.start else { throw StoryTransferError.invalid }
                return StorySection(id: "c\(i + 1)", title: heading.title,
                                    text: text.substring(with: NSRange(location: heading.start, length: end - heading.start)),
                                    url: nil, local: false, annotations: ranges[i].isEmpty ? nil : ranges[i])
            }
            let date = item.updatedAt.flatMap { try? Date.ISO8601FormatStyle(includingFractionalSeconds: true).parse($0) }
                ?? item.updatedAt.flatMap { try? Date.ISO8601FormatStyle().parse($0) }
            let time = Int64((date?.timeIntervalSince1970 ?? 0) * 1000)
            func mark(at index: Int, id: String, note: String) throws -> StoryMark {
                guard valid(index), let i = headings.lastIndex(where: { $0.start <= index }) else { throw StoryTransferError.invalid }
                let section = chapters[i]
                let local = section.text as NSString
                let offset = index - headings[i].start
                var start = offset, end = min(local.length, offset + 56)
                if start == local.length { start = max(0, start - 56) }
                if !valid(headings[i].start + start) { start += 1 }
                if !valid(headings[i].start + end) { end -= 1 }
                let quote = local.substring(with: NSRange(location: start, length: end - start))
                return StoryMark(id: id, kind: id == "progress" ? "progress" : "bookmark", chapter: section.id,
                                 fraction: Double(offset) / Double(local.length), percent: Double(index) / Double(text.length),
                                 quote: quote, before: String(local.substring(to: start).suffix(48)),
                                 after: String(local.substring(from: end).prefix(48)), note: note,
                                 title: section.title, color: "", modified: time)
            }
            var marks = try (item.bookmarks ?? []).enumerated().map { i, bookmark in
                try mark(at: bookmark.index, id: StoryArchiveCodec.stableID("bookmark:\(item.id):\(i):\(bookmark.index)"),
                         note: bookmark.note ?? "")
            }
            if let position = item.position, position != 0 { marks.append(try mark(at: position, id: "progress", note: "")) }
            let prefs = dictionary?.stories?[item.id]
            var rules = (prefs?.rules ?? []).map { $0.converted(scope: item.id, prefs: prefs) }
            rules += shared.filter { prefs?.enabled == false || prefs?.disabled?.contains($0.id) == true }
                .map { $0.converted(scope: "shared", prefs: prefs) }
            let image = item.coverImage.flatMap { $0.hasPrefix("data:image/") ? $0.components(separatedBy: ";base64,").dropFirst().first : nil }
            let story = PortableStory(id: "still:" + item.id, title: item.title, author: item.author ?? "", chapters: chapters,
                                 follow: nil, marks: marks, rules: rules, modified: time, cover: image,
                                 source: item.source.flatMap { StoryArchiveCodec.validURL($0) ? $0 : nil })
            guard let watch, watch.version == 1, let state = watch.stories[item.id] else { return story }
            return state.reconnect(story, headingCount: item.chapters?.count ?? 0)
        }
        return StoryArchive(format: "enve-stories", version: 1, device: "still-reader", books: books,
                            rules: shared.map { $0.converted(scope: "shared") })
    }
}
#endif
