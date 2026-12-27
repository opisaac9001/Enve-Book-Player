#if os(iOS)
import CryptoKit
import Foundation

nonisolated enum StoryBookTransferError: LocalizedError, Equatable {
    case invalidStory(String)
    case busy

    var errorDescription: String? {
        switch self {
        case .invalidStory: "This story couldn't be imported because its data is invalid."
        case .busy: "Stories are updating. Try again when the update finishes."
        }
    }
}

nonisolated struct StoryBookTransferMap: Sendable {
    nonisolated struct Entry: Codable, Equatable, Sendable {
        var storyID: String
        var bookID: String
        var relativePath: String
        var sections: [String: String]
        var sourceIDs: [String: String]
        var digest: String
        var modified: Int64
    }

    let fileURL: URL

    init(storage: ProfileStorageLocations) {
        fileURL = storage.applicationSupportDirectory.appendingPathComponent("Enve/StoryBookTransfer.json")
    }

    func load() -> [Entry] {
        guard let data = try? Data(contentsOf: fileURL) else { return [] }
        return (try? JSONDecoder().decode([Entry].self, from: data)) ?? []
    }

    func save(_ entries: [Entry]) throws {
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        try encoder.encode(entries).write(to: fileURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}

nonisolated enum StoryBookTransferIDs {
    static let maxCoverBytes = 8 * 1024 * 1024
    static let maxTextBytes = 64 * 1024 * 1024

    static func storyID(for source: WebStoryFollowSource) -> String? {
        switch source {
        case .ao3(let url): AO3Source(url: url).map { "ao3:\($0.workID)" }
        case .royalRoad(let url): WebStorySourceTrust.royalRoadFictionID(url).map { "royalroad:\($0)" }
        case .forum(let thread, _): "forum:\(thread.host):\(thread.threadID)"
        case .feed(let url): "feed:\(url.absoluteString)"
        }
    }

    static func storyID(identifier: String) -> String? {
        guard identifier.hasPrefix("urn:uuid:"), let uuid = UUID(uuidString: String(identifier.dropFirst(9))) else { return nil }
        return "book:\(uuid.uuidString.lowercased())"
    }

    static func identifier(for storyID: String) -> String {
        if storyID.hasPrefix("book:"), let uuid = UUID(uuidString: String(storyID.dropFirst(5))) {
            return "urn:uuid:\(uuid.uuidString.lowercased())"
        }
        var bytes = Array(SHA256.hash(data: Data("enve-stories:\(storyID)".utf8)).prefix(16))
        bytes[6] = (bytes[6] & 0x0F) | 0x50
        bytes[8] = (bytes[8] & 0x3F) | 0x80
        let uuid = UUID(uuid: (bytes[0], bytes[1], bytes[2], bytes[3], bytes[4], bytes[5], bytes[6], bytes[7],
                               bytes[8], bytes[9], bytes[10], bytes[11], bytes[12], bytes[13], bytes[14], bytes[15]))
        return "urn:uuid:\(uuid.uuidString.lowercased())"
    }

    static func sectionID(for chapter: WebStoryEPUBChapter, index: Int, source: WebStoryFollowSource?) -> String {
        if chapter.isLocal || chapter.sourceID.hasPrefix("manual:") {
            let suffix = chapter.sourceID.split(separator: ":", maxSplits: 1).last.map(String.init) ?? ""
            return "local-\((UUID(uuidString: suffix) ?? UUID()).uuidString.lowercased())"
        }
        switch source {
        case .ao3?:
            return URL(string: chapter.sourceID).flatMap { AO3Source(url: $0)?.chapterID } ?? "0"
        case .royalRoad?, .forum?:
            if let match = chapter.sourceID.firstMatch(of: /(\d{1,15})\/?$/) {
                if case .forum? = source { return "post-" + match.1 }
                return String(match.1)
            }
            return "local-\(UUID().uuidString.lowercased())"
        case .feed?:
            return String(WebStoryRevisionIDMap.sha256(of: Data(chapter.sourceID.utf8)).prefix(24))
        case nil:
            return "c\(index + 1)"
        }
    }

    static func nativeSourceID(for section: StorySection, index: Int, source: WebStoryFollowSource?, known: [String: String]) -> String {
        if let known = known[section.id] { return known }
        if section.id.hasPrefix("local-") { return WebStoryEPUBChapter.localSourcePrefix + String(section.id.dropFirst(6)) }
        switch source {
        case .ao3(let url)?:
            guard section.id != "0", let route = AO3Source(url: url) else { return url.absoluteString }
            return "https://archiveofourown.org/works/\(route.workID)/chapters/\(section.id)"
        case .royalRoad(let fictionURL)?:
            if let url = section.url.flatMap(webURL), let fictionID = WebStorySourceTrust.royalRoadFictionID(fictionURL),
                WebStorySourceTrust.isRoyalRoadChapter(url, fictionID: fictionID) {
                return WebStoryChapter(title: section.title, url: url).id
            }
            return "www.royalroad.com:/chapter/\(section.id)"
        case .forum(let thread, _)?:
            return thread.postURL(section.id.hasPrefix("post-") ? String(section.id.dropFirst(5)) : section.id).absoluteString
        case .feed?:
            return section.url ?? "feed:\(section.id)"
        case nil:
            return "text:\(index)"
        }
    }

    static func source(for subscription: StorySubscription) -> WebStoryFollowSource? {
        guard let url = webURL(subscription.url) else { return nil }
        switch subscription.kind {
        case "ao3": return AO3Source(url: url).map { .ao3(workURL: $0.workURL) }
        case "royalRoad": return WebStorySourceTrust.royalRoadFictionID(url) == nil ? nil : .royalRoad(fictionURL: url)
        case "forum": return WebForumThread(url: url).map { .forum($0, pageSize: nil) }
        case "feed": return webURL(subscription.feed ?? subscription.url).map { .feed($0) }
        default: return nil
        }
    }

    static func kind(of source: WebStoryFollowSource) -> String {
        switch source {
        case .ao3: "ao3"
        case .royalRoad: "royalRoad"
        case .forum: "forum"
        case .feed: "feed"
        }
    }

    static func webURL(_ value: String) -> URL? {
        guard value.count <= 2048, let url = URL(string: value), let scheme = url.scheme?.lowercased(),
            scheme == "https" || scheme == "http", url.host?.isEmpty == false, url.user == nil, url.password == nil
        else { return nil }
        return url
    }

    static func validate(_ story: PortableStory) throws {
        func fail(_ reason: String) -> StoryBookTransferError { .invalidStory(reason) }
        guard isToken(story.id, max: 2200) else { throw fail("id") }
        let validID: Bool
        if story.id.hasPrefix("ao3:") {
            validID = story.id.dropFirst(4).wholeMatch(of: /[1-9][0-9]{0,14}/) != nil
        } else if story.id.hasPrefix("royalroad:") {
            validID = story.id.dropFirst(10).wholeMatch(of: /[1-9]\d{0,14}/) != nil
        } else if story.id.hasPrefix("forum:") {
            let parts = story.id.split(separator: ":", omittingEmptySubsequences: false)
            validID = parts.count == 3 && WebForumThread.hosts[String(parts[1])] != nil && parts[2].wholeMatch(of: /\d{1,12}/) != nil
        } else if story.id.hasPrefix("feed:") {
            validID = webURL(String(story.id.dropFirst(5))) != nil
        } else if story.id.hasPrefix("book:") {
            let value = String(story.id.dropFirst(5))
            validID = UUID(uuidString: value)?.uuidString.lowercased() == value
        } else {
            validID = true
        }
        guard validID else { throw fail("id") }
        guard !story.chapters.isEmpty, Set(story.chapters.map(\.id)).count == story.chapters.count,
            story.chapters.allSatisfy({ isToken($0.id, max: 200) && $0.title.count <= 1000 })
        else { throw fail("chapters") }
        guard story.chapters.reduce(0, { $0 + $1.text.utf8.count }) <= maxTextBytes else { throw fail("size") }
        if let cover = story.cover {
            guard cover.utf8.count <= maxCoverBytes * 4 / 3 + 4, Data(base64Encoded: cover) != nil else { throw fail("cover") }
        }
        if let follow = story.follow {
            guard let source = source(for: follow), storyID(for: source) == story.id,
                follow.unread.allSatisfy(Set(story.chapters.map(\.id)).contains), follow.filter.count <= 100
            else { throw fail("follow") }
            if case .ao3 = source {
                for chapter in story.chapters where !chapter.local {
                    guard chapter.id == "0" || chapter.id.wholeMatch(of: /[1-9][0-9]{0,14}/) != nil,
                        chapter.url == nil || chapter.url == nativeSourceID(for: chapter, index: 0, source: source, known: [:])
                    else { throw fail("AO3 chapter") }
                }
            }
        }
    }

    private static func isToken(_ value: String, max: Int) -> Bool {
        !value.isEmpty && value.count <= max && !value.unicodeScalars.contains { CharacterSet.controlCharacters.contains($0) }
    }

    static func digest(_ sections: [StorySection]) -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return WebStoryRevisionIDMap.sha256(of: (try? encoder.encode(sections)) ?? Data())
    }
}

nonisolated final class StoryChapterText: NSObject, XMLParserDelegate {
    private static let blocks: Set<String> = [
        "p", "div", "blockquote", "li", "pre", "h1", "h2", "h3", "h4", "h5", "h6", "tr", "section", "article", "figure", "hr", "ul", "ol", "table",
    ]
    private var text = ""
    private var offset = 0
    private var depth = 0
    private var open: [Int: StoryVisualRange] = [:]
    private var ranges: [StoryVisualRange] = []
    private var inBody = false
    private var skipDepth = 0
    private var skippedHeading = false

    static func text(_ data: Data) -> String {
        content(data).text
    }

    static func content(_ data: Data) -> (text: String, annotations: [StoryVisualRange]?) {
        let delegate = StoryChapterText()
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.delegate = delegate
        let raw = parser.parse() ? delegate.text : WebStoryAnchorResolver.plainText(data)
        let plain = raw.split(separator: /\n[ \t]*\n\s*/)
            .map { $0.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.joined(separator: "\n") }
            .filter { !$0.isEmpty }
            .joined(separator: "\n\n")
        guard !delegate.ranges.isEmpty, !plain.isEmpty else { return (plain, nil) }
        let source = raw as NSString
        let result = plain as NSString
        let ranges = StoryVisualRange.chapters(delegate.ranges, text: source, starts: [0])[0]
        var index = 0
        var rendered = 0
        var offsets: [Int: Int] = [:]
        for point in Set(ranges.flatMap { [$0.start, $0.end] }).sorted() {
            while index < point && rendered < result.length {
                if source.character(at: index) == result.character(at: rendered) { rendered += 1 }
                index += 1
            }
            offsets[point] = rendered
        }
        let shifted = ranges.map { range in
            var span = range
            span.start = offsets[range.start] ?? 0
            span.end = offsets[range.end] ?? 0
            return span
        }
        let valid = StoryVisualRange.chapters(shifted, text: result, starts: [0])[0]
        return (plain, valid.isEmpty ? nil : valid)
    }

    static func normalize(_ text: String) -> String {
        Self.text(Data("<html><body><h1>x</h1>\(TextBookXHTML.plain(text))</body></html>".utf8))
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
        if elementName == "body" { inBody = true }
        guard inBody else { return }
        depth += 1
        if skipDepth > 0 {
            skipDepth += 1
            return
        }
        let isSource = attributes["class"]?.split(separator: " ").contains("source") == true
        if (elementName == "h1" && !skippedHeading) || isSource {
            if elementName == "h1" { skippedHeading = true }
            skipDepth = 1
        } else if elementName == "br" {
            text += "\n"
            offset += 1
        } else if ranges.count + open.count < 30_000 {
            if let url = attributes["data-enve-image"] {
                open[depth] = .init(start: offset, end: offset, href: url, image: true, alt: attributes["alt"] ?? attributes["aria-label"])
            } else if let url = attributes["data-enve-media"] ?? (elementName == "a" ? attributes["href"] : nil) {
                open[depth] = .init(start: offset, end: offset, href: url, alt: attributes["aria-label"])
            } else if let style = attributes["data-enve-style"] ?? Self.tags[elementName] {
                open[depth] = .init(start: offset, end: offset, style: style)
            }
        }
    }

    private static let tags = [
        "b": "bold", "strong": "bold", "em": "italic", "i": "italic", "u": "underline",
        "s": "strike", "del": "strike", "sup": "super", "sub": "sub", "small": "small",
        "code": "mono", "blockquote": "quote", "q": "quote",
    ]

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        guard inBody, skipDepth == 0 else { return }
        if var image = open[depth], image.image == true {
            image.alt = String(((image.alt ?? "") + string).prefix(200))
            open[depth] = image
            return
        }
        offset += string.utf16.count
        text += string.replacingOccurrences(of: "\n", with: " ")
    }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) {
        guard inBody else { return }
        defer { depth -= 1 }
        if elementName == "body" { inBody = false }
        if var span = open.removeValue(forKey: depth) {
            span.end = offset
            ranges.append(span)
        }
        if skipDepth > 0 {
            skipDepth -= 1
        } else if Self.blocks.contains(elementName) {
            text += "\n\n"
            offset += 2
        }
    }
}

@MainActor
final class StoryBookTransfer {
    private struct LocalStory {
        let bookID: String
        let file: URL
        let relativePath: String
        let sha: String
        let metadata: WebStoryEPUBMetadata
        let manifest: WebStoryEPUBManifest
        let follow: WebStoryFollow?
        let data: [String: Data]
        let cover: Data?
    }

    private struct Assignment {
        var sections: [String: String] = [:]
        var sourceIDs: [String: String] = [:]
    }

    private static let queue = PerBookSerialQueue()

    private let session: ProfileSession
    private let map: StoryBookTransferMap
    private let followStore: WebStoryFollowStore
    private let revisionIDs: WebStoryRevisionIDMap
    private let backups: TextBookAppendBackups
    private let stagingRoot: URL

    init(session: ProfileSession) {
        self.session = session
        map = StoryBookTransferMap(storage: session.storage)
        followStore = WebStoryFollowStore(storage: session.storage)
        revisionIDs = WebStoryRevisionIDMap(storage: session.storage)
        backups = TextBookAppendBackups(storage: session.storage)
        stagingRoot = session.storage.applicationSupportDirectory.appendingPathComponent("Enve/WebStoryStaging", isDirectory: true)
    }

    func books() async throws -> [PortableStory] {
        let follows = followStore.load()
        var entries = map.load()
        let reader = StoryReaderTransfer(session: session)
        var stories: [PortableStory] = []
        for book in libraryBooks() {
            try Task.checkCancellation()
            guard let local = try? await read(bookID: book.id, file: URL(fileURLWithPath: book.filePath), follows: follows) else { continue }
            let index = entries.firstIndex { $0.bookID == local.bookID && $0.relativePath == local.relativePath }
            let assignment = assign(local, entry: index.map { entries[$0] })
            let storyID = index.map { entries[$0].storyID }
                ?? local.follow.flatMap { StoryBookTransferIDs.storyID(for: $0.source) }
                ?? StoryBookTransferIDs.storyID(identifier: local.manifest.identifier)
            guard let storyID, !stories.contains(where: { $0.id == storyID }) else { continue }
            let sections = self.sections(of: local, assignment: assignment)
            let digest = StoryBookTransferIDs.digest(sections)
            let modified: Int64
            if let index, entries[index].digest == digest {
                modified = entries[index].modified
            } else {
                let date = local.follow?.updatedAt
                    ?? (try? FileManager.default.attributesOfItem(atPath: local.file.path)[.modificationDate] as? Date)
                modified = date.map { Int64(($0.timeIntervalSince1970 * 1000).rounded()) } ?? 0
            }
            let entry = StoryBookTransferMap.Entry(
                storyID: storyID, bookID: local.bookID, relativePath: local.relativePath,
                sections: assignment.sections, sourceIDs: assignment.sourceIDs, digest: digest, modified: modified
            )
            if let index { entries[index] = entry } else { entries.append(entry) }
            stories.append(PortableStory(
                id: storyID, title: local.metadata.title, author: local.metadata.author ?? "", chapters: sections,
                follow: local.follow.map { subscription(for: $0, sections: assignment.sections) },
                marks: try reader.marks(bookID: local.bookID, paths: assignment.sections),
                rules: try reader.rules(bookID: local.bookID),
                modified: modified, cover: local.cover?.base64EncodedString(),
                source: local.follow?.source.url.absoluteString ?? local.metadata.sourceURL?.absoluteString,
                recentPlaces: try reader.recentPlaces(bookID: local.bookID, paths: assignment.sections, chapters: sections)
            ))
        }
        try map.save(entries)
        return stories
    }

    func apply(_ story: PortableStory) async throws {
        try StoryBookTransferIDs.validate(story)
        try ensureIdle()
        var failure: (any Error)?
        await Self.queue.enqueue(bookId: "story:\(story.id)", cancelWithCaller: true) { [self] in
            do { try await applySerialized(story) } catch { failure = error }
        }
        if let failure { throw failure }
    }

    private func applySerialized(_ story: PortableStory) async throws {
        try ensureIdle()
        let follows = followStore.load()
        let entries = map.load()
        let local = try await locate(story, entries: entries, follows: follows)
        let entry = local.flatMap { local in entries.first { $0.bookID == local.bookID && $0.relativePath == local.relativePath } }
        let source = story.follow.flatMap(StoryBookTransferIDs.source(for:)) ?? local?.follow?.source
        let existing = local.map { assign($0, entry: entry) } ?? Assignment()
        let hrefs = Dictionary(existing.sections.map { ($1, $0) }, uniquingKeysWith: { first, _ in first })
        let known = source == nil ? [:] : (entry?.sourceIDs ?? [:]).merging(existing.sourceIDs) { $1 }
        let sourceIDs = story.chapters.enumerated().map { index, section in
            StoryBookTransferIDs.nativeSourceID(for: section, index: index, source: source, known: known)
        }

        var unchanged = false
        if let local {
            let current = sections(of: local, assignment: existing)
            let currentSourceIDs = local.manifest.chapters.map(\.sourceID)
            unchanged = current.map { [$0.id, $0.title, $0.text] } == story.chapters.map { [$0.id, $0.title, StoryChapterText.normalize($0.text)] }
                && zip(current, story.chapters).allSatisfy { $1.annotations == nil || $0.annotations == $1.annotations }
                && (source == nil || currentSourceIDs == sourceIDs)
                && (story.cover == nil || local.cover != nil)
        }

        if let local, unchanged {
            try await finish(story, bookID: local.bookID, relativePath: local.relativePath, manifest: local.manifest,
                             newSHA: nil, source: source, follows: follows, entries: entries)
            return
        }

        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("StoryTransfer-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let language = local?.manifest.language ?? Locale.current.language.languageCode?.identifier ?? "en"
        let builder = try await WebStoryEPUBBuilder(
            directory: directory,
            metadata: WebStoryEPUBMetadata(
                title: story.title.isEmpty ? "Untitled" : story.title, author: story.author.isEmpty ? nil : story.author,
                sourceURL: story.source.flatMap(StoryBookTransferIDs.webURL), description: local?.metadata.description ?? "", language: language
            ),
            identifier: local?.manifest.identifier ?? StoryBookTransferIDs.identifier(for: story.id)
        )
        if let local { try await builder.carryImages(from: local.file) }
        let reused = story.chapters.compactMap { section in hrefs[section.id].flatMap { href in local?.manifest.chapters.first { $0.href == href } } }
        builder.reserve(reused.map(\.href))
        let oldTexts = local.map { Dictionary(uniqueKeysWithValues: sections(of: $0, assignment: existing).map { ($0.id, $0) }) } ?? [:]
        for (index, section) in story.chapters.enumerated() {
            try Task.checkCancellation()
            let title = section.title.isEmpty ? "Chapter \(index + 1)" : section.title
            let url = section.url.flatMap(StoryBookTransferIDs.webURL)
            let body = StoryVisualRange.xhtml(section.text, annotations: section.annotations)
            if let href = hrefs[section.id], let old = local?.manifest.chapters.first(where: { $0.href == href }) {
                let previous = oldTexts[section.id]
                let data = previous?.title == section.title && previous?.text == StoryChapterText.normalize(section.text)
                    && (section.annotations == nil || previous?.annotations == section.annotations)
                    ? local?.data[href] ?? builder.chapterData(title: title, bodyXHTML: body, language: language)
                    : builder.chapterData(title: title, bodyXHTML: body, language: language)
                try await builder.write(WebStoryEPUBChapter(sourceID: sourceIDs[index], title: title, url: url, path: old.path, sha256: ""), data: data)
            } else {
                try await builder.append(title: title, bodyXHTML: body, language: language, sourceID: sourceIDs[index], url: url)
            }
        }
        if let cover = story.cover.flatMap({ Data(base64Encoded: $0) }) ?? local?.cover {
            try await builder.setCover(imageData: cover)
        }
        let staged = try await builder.finish()
        let manifest = builder.manifest
        try await WebStoryRevisionValidator.validate(staged, manifest: manifest)

        if let local {
            try await replace(local, with: staged) { [self] newSHA in
                try await finish(story, bookID: local.bookID, relativePath: local.relativePath, manifest: manifest,
                                 newSHA: newSHA, source: source, follows: follows, entries: entries)
            }
        } else {
            try ensureIdle()
            guard let imported = try await session.engine.sources.importFiles(urls: [staged], mode: .groupByFolder).first(where: { $0.mediaType == .ebook }),
                let path = imported.filePath
            else { throw WebStoryRevisionError.libraryRejectedRevision }
            let file = URL(fileURLWithPath: path)
            guard let relativePath = revisionIDs.relativePath(of: file) else { throw WebStoryRevisionError.invalidLocalFile }
            let sha = try WebStoryRevisionIDMap.sha256(of: file)
            // The file picker returns a temporary UUID. The scanner assigns the durable book ID.
            guard let scanned = libraryBooks().first(where: {
                revisionIDs.relativePath(of: URL(fileURLWithPath: $0.filePath)) == relativePath
            }) else { throw WebStoryRevisionError.libraryRejectedRevision }
            let bookID = scanned.id
            try revisionIDs.record(relativePath: relativePath, originalID: bookID, revisions: [sha])
            if await session.bookStore.book(byBookId: bookID) == nil {
                await session.bookStore.upsertBooks([scanned.toBook(libraryId: LocalLibraryService.fileSharingLibraryId)])
            }
            try await finish(story, bookID: bookID, relativePath: relativePath, manifest: manifest,
                             newSHA: sha, source: source, follows: follows, entries: entries)
        }
    }

    private func finish(
        _ story: PortableStory, bookID: String, relativePath: String, manifest: WebStoryEPUBManifest,
        newSHA: String?, source: WebStoryFollowSource?, follows: [WebStoryFollow], entries: [StoryBookTransferMap.Entry]
    ) async throws {
        let sections = Dictionary(uniqueKeysWithValues: zip(manifest.chapters.map(\.href), story.chapters.map(\.id)))
        let hrefs = Dictionary(uniqueKeysWithValues: sections.map { ($1, $0) })
        var next = follows
        let index = next.firstIndex { $0.book?.bookID == bookID && $0.book?.relativePath == relativePath }
        if let index, let newSHA {
            next[index].book = WebStoryFollowBook(bookID: bookID, relativePath: relativePath, revisionSHA256: newSHA, manifest: manifest)
        }
        if let subscription = story.follow, let source {
            let unread = subscription.unread.compactMap { hrefs[$0] }
            let followed = Set(manifest.chapters.filter { !$0.isLocal }.map(\.sourceID))
            if let index {
                next[index].autoUpdate = subscription.automatic && Self.isSafe(source)
                next[index].titleFilter = subscription.filter.isEmpty ? nil : subscription.filter
                next[index].seenSourceIDs = Array((next[index].seenSourceIDs + followed.subtracting(next[index].seenSourceIDs)).suffix(WebStoryFollow.maxSeenSourceIDs))
                next[index].unreadHrefs = []
                next[index].addUnread(unread)
            } else if !next.contains(where: { $0.source == source }) {
                let sha = try newSHA ?? WebStoryRevisionIDMap.sha256(of: try revisionIDs.fileURL(forRelativePath: relativePath))
                var follow = WebStoryFollow(
                    id: UUID(), source: source, title: story.title, author: story.author.isEmpty ? nil : story.author,
                    siteName: Self.siteName(source), book: WebStoryFollowBook(bookID: bookID, relativePath: relativePath, revisionSHA256: sha, manifest: manifest),
                    seenSourceIDs: Array(followed.sorted().suffix(WebStoryFollow.maxSeenSourceIDs)),
                    updatedAt: story.modified > 0 ? Date(timeIntervalSince1970: Double(story.modified) / 1000) : nil,
                    titleFilter: subscription.filter.isEmpty ? nil : subscription.filter,
                    autoUpdate: subscription.automatic && Self.isSafe(source),
                    nextCheckAt: WebStoryFollowSchedule.nextCheck(after: Date(), failures: 0)
                )
                follow.addUnread(unread)
                next.append(follow)
            }
        }

        var updatedEntries = entries.filter { $0.storyID != story.id && !($0.bookID == bookID && $0.relativePath == relativePath) }
        let sourceIDs = source == nil ? [:] : Dictionary(uniqueKeysWithValues: zip(story.chapters.map(\.id), manifest.chapters.map(\.sourceID)))
        let reader = StoryReaderTransfer(session: session)
        let followsChanged = next != follows
        let webFollows = session.engine.sources.webFollows
        do {
            if followsChanged {
                try followStore.save(next)
                guard webFollows.reloadTransferredStories() else { throw StoryBookTransferError.busy }
            }
            // The digest must come from what export will read back, so an unchanged re-export keeps the incoming `modified`.
            let written = try await read(bookID: bookID, file: try revisionIDs.fileURL(forRelativePath: relativePath), follows: next)
            let digest = StoryBookTransferIDs.digest(self.sections(of: written, assignment: Assignment(sections: sections, sourceIDs: sourceIDs)))
            updatedEntries.append(StoryBookTransferMap.Entry(
                storyID: story.id, bookID: bookID, relativePath: relativePath, sections: sections,
                sourceIDs: sourceIDs, digest: digest, modified: story.modified
            ))
            try map.save(updatedEntries)
            let oldRules = try reader.rules(bookID: bookID)
            if oldRules != story.rules { try reader.saveRules(story.rules, bookID: bookID) }
            do {
                try reader.apply(story.marks, bookID: bookID, paths: sections, recentPlaces: story.recentPlaces)
            } catch {
                if oldRules != story.rules { try? reader.saveRules(oldRules, bookID: bookID) }
                throw error
            }
        } catch {
            if followsChanged {
                try? followStore.save(follows)
                webFollows.reloadTransferredStories()
            }
            try? map.save(entries)
            throw error
        }
    }

    private func replace(_ local: LocalStory, with staged: URL, finalize: (String) async throws -> Void) async throws {
        try ensureIdle()
        let currentSHA = try WebStoryRevisionIDMap.sha256(of: local.file)
        guard currentSHA == local.sha else { throw WebStoryRevisionError.localFileChanged }
        let newSHA = try WebStoryRevisionIDMap.sha256(of: staged)
        _ = try backups.save(local.file, relativePath: local.relativePath)

        let workspace = stagingRoot.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: workspace) }
        let replacement = workspace.appendingPathComponent("transfer.epub")
        let previous = workspace.appendingPathComponent("previous.epub")
        try FileManager.default.copyItem(at: staged, to: replacement)
        try FileManager.default.copyItem(at: local.file, to: previous)

        // Both digests resolve to the original ID while the swap is in flight, so a crash can't orphan annotations.
        try revisionIDs.record(relativePath: local.relativePath, originalID: local.bookID, revisions: [currentSHA, newSHA])
        do {
            try ensureIdle()
            _ = try FileManager.default.replaceItemAt(local.file, withItemAt: replacement)
            try? FileManager.default.removeItem(atPath: LocalBookFile.sidecarPath(for: local.file.path))
            try revisionIDs.record(relativePath: local.relativePath, originalID: local.bookID, revisions: [newSHA])
            guard try await refreshLibrary().contains(local.bookID) else { throw WebStoryRevisionError.libraryRejectedRevision }
            try await finalize(newSHA)
        } catch {
            if (try? WebStoryRevisionIDMap.sha256(of: local.file)) != currentSHA {
                _ = try? FileManager.default.replaceItemAt(local.file, withItemAt: previous)
            }
            try? revisionIDs.record(relativePath: local.relativePath, originalID: local.bookID, revisions: [currentSHA])
            if !session.sync.isEbookReaderOpen { _ = try? await refreshLibrary() }
            throw error
        }
    }

    private func locate(_ story: PortableStory, entries: [StoryBookTransferMap.Entry], follows: [WebStoryFollow]) async throws -> LocalStory? {
        let books = libraryBooks()
        func load(_ bookID: String) async -> LocalStory? {
            guard let book = books.first(where: { $0.id == bookID }) else { return nil }
            return try? await read(bookID: book.id, file: URL(fileURLWithPath: book.filePath), follows: follows)
        }
        if let entry = entries.first(where: { $0.storyID == story.id }), let local = await load(entry.bookID), local.relativePath == entry.relativePath {
            return local
        }
        if let follow = follows.first(where: { $0.book != nil && StoryBookTransferIDs.storyID(for: $0.source) == story.id }),
            let book = follow.book, let local = await load(book.bookID) {
            return local
        }
        let identifier = StoryBookTransferIDs.identifier(for: story.id)
        for book in books {
            try Task.checkCancellation()
            let file = URL(fileURLWithPath: book.filePath)
            guard revisionIDs.relativePath(of: file) != nil,
                let epub = try? await EnveTextEPUB.read(file, hashingChapters: false), epub.manifest.identifier.lowercased() == identifier
            else { continue }
            return await load(book.id)
        }
        return nil
    }

    private func read(bookID: String, file: URL, follows: [WebStoryFollow]) async throws -> LocalStory {
        guard let relativePath = revisionIDs.relativePath(of: file) else { throw WebStoryRevisionError.invalidLocalFile }
        let sha = try WebStoryRevisionIDMap.sha256(of: file)
        let epub = try await EnveTextEPUB.read(file)
        let follow = follows.first { $0.book?.bookID == bookID && $0.book?.relativePath == relativePath }
        var manifest = epub.manifest
        if let saved = follow?.book?.manifest, saved.chapters.map(\.href) == manifest.chapters.map(\.href) { manifest = saved }
        let archive = try await EpubArchive(url: file)
        var data: [String: Data] = [:]
        for chapter in manifest.chapters {
            try Task.checkCancellation()
            data[chapter.href] = try await EpubArchive.entryData(chapter.href, from: archive.archive)
        }
        var cover: Data?
        if manifest.hasCover { cover = try? await EpubArchive.entryData("OEBPS/cover.jpg", from: archive.archive) }
        return LocalStory(
            bookID: bookID, file: file, relativePath: relativePath, sha: sha, metadata: epub.metadata,
            manifest: manifest, follow: follow, data: data, cover: cover
        )
    }

    private func assign(_ local: LocalStory, entry: StoryBookTransferMap.Entry?) -> Assignment {
        var assignment = Assignment()
        var used: Set<String> = []
        for (index, chapter) in local.manifest.chapters.enumerated() {
            var id = entry?.sections[chapter.href] ?? StoryBookTransferIDs.sectionID(for: chapter, index: index, source: local.follow?.source)
            if used.contains(id) { id = "local-\(UUID().uuidString.lowercased())" }
            used.insert(id)
            assignment.sections[chapter.href] = id
            if local.follow != nil { assignment.sourceIDs[id] = chapter.sourceID }
        }
        return assignment
    }

    private func sections(of local: LocalStory, assignment: Assignment) -> [StorySection] {
        local.manifest.chapters.map { chapter in
            let content = local.data[chapter.href].map(StoryChapterText.content)
            return StorySection(
                id: assignment.sections[chapter.href] ?? chapter.sourceID, title: chapter.title,
                text: content?.text ?? "",
                url: chapter.url?.absoluteString, local: chapter.isLocal || local.follow == nil,
                annotations: content?.annotations
            )
        }
    }

    private func subscription(for follow: WebStoryFollow, sections: [String: String]) -> StorySubscription {
        let url: String
        if case .forum(let thread, _) = follow.source { url = thread.readerURL(page: 1).absoluteString }
        else { url = follow.source.url.absoluteString }
        return StorySubscription(
            kind: StoryBookTransferIDs.kind(of: follow.source), url: url, feed: follow.source.isFeed ? url : nil,
            automatic: follow.autoUpdate, filter: follow.titleFilter ?? "", unread: follow.unreadHrefs.compactMap { sections[$0] }
        )
    }

    private func ensureIdle() throws {
        guard !session.isRetired, !session.sync.isEbookReaderOpen else { throw WebStoryRevisionError.readerOpen }
        guard !session.engine.sources.webFollows.isUpdatingStories else { throw StoryBookTransferError.busy }
    }

    private func libraryBooks() -> [LocalBookFile] {
        session.localLibrary.loadBooks(libraryId: LocalLibraryService.fileSharingLibraryId)
            .filter { URL(fileURLWithPath: $0.filePath).pathExtension.lowercased() == "epub" }
    }

    private func refreshLibrary() async throws -> Set<String> {
        guard !session.isRetired else { throw CancellationError() }
        _ = try await session.engine.sources.scanDragDropLibrary()
        guard !session.isRetired else { throw CancellationError() }
        return Set(session.engine.sources.dragDropBooks().map(\.id))
    }

    private static func isSafe(_ source: WebStoryFollowSource) -> Bool {
        source.url.scheme?.lowercased() == "https"
    }

    private static func siteName(_ source: WebStoryFollowSource) -> String {
        switch source {
        case .ao3: "Archive of Our Own"
        case .royalRoad: "Royal Road"
        case .forum(let thread, _): thread.siteName
        case .feed(let url): url.host ?? url.absoluteString
        }
    }
}
#endif
