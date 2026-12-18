#if os(iOS)
import Foundation
import SwiftData

nonisolated enum StoryReaderTransferError: LocalizedError, Equatable {
    case unavailable
    case missingBook
    case unlocated(String)
    case unknownChapter(String)
    case invalidMark(String)
    case invalidRule(String)
    case tooManyRules

    var errorDescription: String? {
        switch self {
        case .unavailable: "This profile's library isn't available right now."
        case .missingBook: "The book for these reading marks couldn't be found."
        case .unlocated(let name): "“\(name)” has no saved chapter location, so it can't be transferred."
        case .unknownChapter(let name): "“\(name)” points to a chapter this story doesn't have. Nothing was changed."
        case .invalidMark(let id): "The reading mark “\(id)” is malformed. Nothing was changed."
        case .invalidRule(let spelling): "The pronunciation “\(spelling)” is malformed or too long. Nothing was changed."
        case .tooManyRules: "A pronunciation list can hold 250 rules. Nothing was changed."
        }
    }
}

@MainActor
struct StoryReaderTransfer {
    let session: ProfileSession

    func marks(bookID: String, paths: [String: String]) throws -> [StoryMark] {
        try storage().marks(bookID: bookID, paths: paths)
    }

    func recentPlaces(bookID: String, paths: [String: String], chapters: [StorySection]) throws -> [StoryMark]? {
        try storage().recentPlaces(bookID: bookID, paths: paths, chapters: chapters)
    }

    func rules(bookID: String?) throws -> [StoryRule] {
        try storage().rules(bookID: bookID)
    }

    func saveRules(_ rules: [StoryRule], bookID: String?) throws {
        try storage().saveRules(rules, bookID: bookID)
    }

    func apply(_ marks: [StoryMark], bookID: String, paths: [String: String], recentPlaces: [StoryMark]? = nil) throws {
        try storage().apply(marks, bookID: bookID, paths: paths, recentPlaces: recentPlaces)
    }

    func remove(_ markIDs: Set<String>, bookID: String) throws {
        try storage().remove(markIDs, bookID: bookID)
    }

    private func storage() throws -> StoryReaderStorage {
        guard !session.isRetired, let store = session.bookStore as? SwiftDataBookStore else {
            throw StoryReaderTransferError.unavailable
        }
        return StoryReaderStorage(store: store, artifacts: session.readerArtifacts, defaults: session.defaults,
                                  progress: session.progress, library: session.appState)
    }
}

@MainActor
struct StoryReaderStorage {
    let store: SwiftDataBookStore
    let artifacts: ReaderArtifactsStore
    let defaults: UserDefaults
    var progress: UserProgressStore?
    var library: AppState?

    func recentPlaces(bookID: String, paths: [String: String], chapters: [StorySection]) throws -> [StoryMark]? {
        let sid = try load(bookID).book.stableId
        let places = ReaderRecentPlaces(bookID: sid, defaults: defaults).places
        guard !places.isEmpty else { return nil }
        let history = try places.map { place in
            var mark = try Self.portable(id: "", kind: "recent", name: "Recent place", locator: place.locator,
                                         position: place.progress ?? 0, quote: "", note: nil, title: place.chapter,
                                         color: "", date: place.visited, paths: paths)
            mark.id = StoryArchiveCodec.stableID("recent:\(mark.modified):\(mark.chapter)")
            return mark
        }
        guard places.contains(where: { $0.progress == nil }) else { return history }
        return StoryVolume.recomputePercents(history, chapters: chapters)
    }

    private static let kinds: Set<String> = ["progress", "bookmark", "highlight", "note"]

    private struct Loaded {
        let context: ModelContext
        let book: BookRecord
        let keys: [String]
        let bookmarks: [BookmarkRecord]
        let annotations: [AnnotationRecord]
    }

    func marks(bookID: String, paths: [String: String]) throws -> [StoryMark] {
        let loaded = try load(bookID)
        var result: [String: StoryMark] = [:]
        func keep(_ mark: StoryMark) {
            if let old = result[mark.id], old.modified >= mark.modified { return }
            result[mark.id] = mark
        }

        if let reading = currentReading(loaded) {
            try keep(Self.portable(id: "progress", kind: "progress", name: "Reading position", locator: reading.locator,
                                   position: reading.percent, quote: "", note: nil, title: nil, color: "",
                                   date: reading.date, paths: paths))
        }
        var bookmarks = loaded.bookmarks.map {
            Bookmark(id: $0.id, bookId: $0.bookStableId, position: $0.position, title: $0.title, note: $0.note,
                     timestamp: $0.timestamp, locator: $0.locator, mediaType: AppMediaType(rawValue: $0.mediaType) ?? .ebook,
                     chapterTitle: $0.chapterTitle, remoteID: $0.remoteID, isRemotePlaceholder: $0.isRemotePlaceholder)
        }
        var annotations = loaded.annotations.map {
            ReaderAnnotation(id: $0.id, bookId: $0.bookStableId, locator: $0.locator, position: $0.position, text: $0.text,
                             note: $0.note, colorHex: $0.colorHex, style: ReaderAnnotationStyle(rawValue: $0.style) ?? .highlight,
                             chapterTitle: $0.chapterTitle, createdAt: $0.createdAt, updatedAt: $0.updatedAt,
                             remoteID: $0.remoteID, isRemotePlaceholder: $0.isRemotePlaceholder)
        }
        for key in loaded.keys {
            bookmarks += artifacts.loadBookmarks(bookId: key).filter { $0.mediaType == .ebook }
            annotations += artifacts.loadAnnotations(bookId: key)
        }
        for item in bookmarks where !item.isRemotePlaceholder {
            try keep(Self.portable(id: Self.canonicalID(item.id), kind: "bookmark", name: item.title, locator: item.locator,
                                   position: item.position, quote: "", note: item.note, title: item.title, color: "",
                                   date: item.timestamp, paths: paths))
        }
        for item in annotations where !item.isRemotePlaceholder {
            let hasNote = item.note?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
            try keep(Self.portable(id: Self.canonicalID(item.id), kind: hasNote ? "note" : "highlight", name: item.text,
                                   locator: item.locator, position: item.position, quote: item.text, note: item.note,
                                   title: item.chapterTitle, color: item.colorHex, date: item.updatedAt, paths: paths))
        }
        return result.values.sorted {
            ($0.kind == "progress" ? 0 : 1, $0.percent, $0.id) < ($1.kind == "progress" ? 0 : 1, $1.percent, $1.id)
        }
    }

    func apply(_ marks: [StoryMark], bookID: String, paths: [String: String], recentPlaces: [StoryMark]? = nil) throws {
        let hrefs = paths.sorted { $0.key < $1.key }.reduce(into: [String: String]()) { result, pair in
            if result[pair.value] == nil { result[pair.value] = pair.key }
        }
        var ids = Set<String>()
        for mark in marks {
            let valid = Self.kinds.contains(mark.kind) && mark.fraction.isFinite && mark.percent.isFinite
                && (mark.kind == "progress" ? mark.id == "progress" : UUID(uuidString: mark.id) != nil)
            guard valid, ids.insert(mark.kind == "progress" ? mark.id : Self.canonicalID(mark.id)).inserted else {
                throw StoryReaderTransferError.invalidMark(mark.id)
            }
            guard hrefs[mark.chapter] != nil else {
                throw StoryReaderTransferError.unknownChapter(mark.title.isEmpty ? mark.chapter : mark.title)
            }
        }

        let loaded = try load(bookID)
        let book = loaded.book
        let sid = book.stableId
        var cachedMarks = Dictionary(uniqueKeysWithValues: loaded.keys.map { ($0, artifacts.loadBookmarks(bookId: $0)) })
        var cachedNotes = Dictionary(uniqueKeysWithValues: loaded.keys.map { ($0, artifacts.loadAnnotations(bookId: $0)) })
        var reading: (locator: String, percent: Double, date: Date, entry: UserMediaProgress?)?

        for mark in marks {
            guard let href = hrefs[mark.chapter] else { continue }
            let percent = Book.normalizedFractionProgress(mark.percent) ?? 0
            let date = mark.modified > 0 ? Date(timeIntervalSince1970: Double(mark.modified) / 1000) : Date()
            let id = Self.canonicalID(mark.id)

            switch mark.kind {
            case "progress":
                let locator = try Self.locator(for: mark, href: href, title: mark.title, existing: book.epubLocator)
                guard locator != book.epubLocator || book.ebookProgress != percent else { continue }
                let entry = progress?.progress(forUniqueId: book.uniqueId)
                let stamp = max(date, book.lastUpdate, entry?.lastUpdate ?? .distantPast)
                book.epubLocator = locator
                book.ebookProgress = percent
                book.lastUpdate = stamp
                reading = (locator, percent, stamp, entry)

            case "bookmark":
                let records = loaded.bookmarks.filter { Self.canonicalID($0.id) == id }
                let cached = loaded.keys.compactMap { cachedMarks[$0]?.first { Self.canonicalID($0.id) == id } }.first
                let existing = records.first?.locator ?? cached?.locator
                let locator = try Self.locator(for: mark, href: href, title: nil, existing: existing)
                let title = mark.title.isEmpty ? (records.first?.title ?? cached?.title ?? "Bookmark") : mark.title
                let note = mark.note.isEmpty ? nil : mark.note
                let nativeID = records.first?.id ?? cached?.id ?? id
                for record in records {
                    record.locator = locator
                    record.position = percent
                    record.title = title
                    record.note = note
                    record.timestamp = date
                }
                if records.isEmpty {
                    loaded.context.insert(BookmarkRecord(
                        id: nativeID, bookStableId: sid, title: title, position: percent, timestamp: date, note: note,
                        locator: locator, mediaType: AppMediaType.ebook.rawValue, chapterTitle: cached?.chapterTitle,
                        remoteID: cached?.remoteID, isRemotePlaceholder: false
                    ))
                }
                func updated(_ old: Bookmark?) -> Bookmark {
                    Bookmark(id: old?.id ?? nativeID, bookId: old?.bookId ?? sid, position: percent, title: title, note: note,
                             timestamp: date, locator: locator, mediaType: .ebook, chapterTitle: old?.chapterTitle,
                             remoteID: old?.remoteID ?? records.first?.remoteID, isRemotePlaceholder: false)
                }
                var found = false
                for key in loaded.keys {
                    guard var list = cachedMarks[key] else { continue }
                    for index in list.indices where Self.canonicalID(list[index].id) == id {
                        list[index] = updated(list[index])
                        found = true
                    }
                    cachedMarks[key] = list
                }
                if !found { cachedMarks[sid, default: []].append(updated(nil)) }

            default:
                let records = loaded.annotations.filter { Self.canonicalID($0.id) == id }
                let cached = loaded.keys.compactMap { cachedNotes[$0]?.first { Self.canonicalID($0.id) == id } }.first
                let title = mark.title.isEmpty ? (records.first?.chapterTitle ?? cached?.chapterTitle) : mark.title
                let existing = records.first?.locator ?? cached?.locator
                let locator = try Self.locator(for: mark, href: href, title: title, existing: existing)
                let text = mark.quote.isEmpty ? (records.first?.text ?? cached?.text ?? "") : mark.quote
                let note = mark.note.isEmpty ? nil : mark.note
                let color = mark.color.isEmpty ? (records.first?.colorHex ?? cached?.colorHex ?? "#FFF59D") : mark.color
                let nativeID = records.first?.id ?? cached?.id ?? id
                for record in records {
                    record.locator = locator
                    record.position = percent
                    record.text = text
                    record.note = note
                    record.colorHex = color
                    record.chapterTitle = title
                    record.updatedAt = date
                }
                if records.isEmpty {
                    loaded.context.insert(AnnotationRecord(
                        id: nativeID, bookStableId: sid, locator: locator, position: percent, text: text, note: note,
                        colorHex: color, style: cached?.style.rawValue ?? ReaderAnnotationStyle.highlight.rawValue,
                        chapterTitle: title, createdAt: cached?.createdAt ?? date, updatedAt: date,
                        remoteID: cached?.remoteID, isRemotePlaceholder: false
                    ))
                }
                func updated(_ old: ReaderAnnotation?) -> ReaderAnnotation {
                    var value = old ?? ReaderAnnotation(
                        id: nativeID, bookId: sid, text: text,
                        style: records.first.flatMap { ReaderAnnotationStyle(rawValue: $0.style) } ?? .highlight,
                        createdAt: records.first?.createdAt ?? date, remoteID: records.first?.remoteID
                    )
                    value.locator = locator
                    value.position = percent
                    value.text = text
                    value.note = note
                    value.colorHex = color
                    value.chapterTitle = title
                    value.updatedAt = date
                    value.isRemotePlaceholder = false
                    return value
                }
                var found = false
                for key in loaded.keys {
                    guard var list = cachedNotes[key] else { continue }
                    for index in list.indices where Self.canonicalID(list[index].id) == id {
                        list[index] = updated(list[index])
                        found = true
                    }
                    cachedNotes[key] = list
                }
                if !found { cachedNotes[sid, default: []].append(updated(nil)) }
            }
        }

        let places = try recentPlaces?.map { mark in
            guard let href = hrefs[mark.chapter] else { throw StoryReaderTransferError.unknownChapter(mark.chapter) }
            return ReaderRecentPlaces.Place(
                locator: try Self.locator(for: mark, href: href, title: mark.title, existing: nil),
                chapter: mark.title, progress: mark.percent, visited: Date(timeIntervalSince1970: Double(mark.modified) / 1000)
            )
        }
        try loaded.context.save()
        if let places { ReaderRecentPlaces(bookID: sid, defaults: defaults).replace(places) }
        for key in loaded.keys {
            if let list = cachedMarks[key], !list.isEmpty { artifacts.saveBookmarks(bookId: key, bookmarks: list) }
            if let list = cachedNotes[key], !list.isEmpty { artifacts.saveAnnotations(bookId: key, annotations: list) }
        }
        if let reading {
            _ = library?.mutateBook(uniqueId: book.uniqueId) {
                $0.epubLocator = reading.locator
                $0.ebookProgress = reading.percent
                $0.lastUpdate = reading.date
            }
            if let entry = reading.entry {
                progress?.update(UserMediaProgress(
                    id: entry.id, libraryItemId: entry.libraryItemId, providerId: entry.providerId, episodeId: entry.episodeId,
                    currentTime: entry.currentTime, progress: entry.progress, isFinished: entry.isFinished,
                    duration: entry.duration, lastUpdate: reading.date, ebookProgress: reading.percent,
                    epubLocator: reading.locator
                ))
            }
        }
    }

    func remove(_ markIDs: Set<String>, bookID: String) throws {
        let ids = Set(markIDs.filter { $0 != "progress" }.map(Self.canonicalID))
        guard !ids.isEmpty else { return }
        let loaded = try load(bookID)
        for record in loaded.bookmarks where ids.contains(Self.canonicalID(record.id)) { loaded.context.delete(record) }
        for record in loaded.annotations where ids.contains(Self.canonicalID(record.id)) { loaded.context.delete(record) }
        try loaded.context.save()
        for key in loaded.keys {
            let bookmarks = artifacts.loadBookmarks(bookId: key)
            let keptBookmarks = bookmarks.filter { $0.mediaType != .ebook || !ids.contains(Self.canonicalID($0.id)) }
            if keptBookmarks.count != bookmarks.count { artifacts.saveBookmarks(bookId: key, bookmarks: keptBookmarks) }
            let annotations = artifacts.loadAnnotations(bookId: key)
            let keptAnnotations = annotations.filter { !ids.contains(Self.canonicalID($0.id)) }
            if keptAnnotations.count != annotations.count { artifacts.saveAnnotations(bookId: key, annotations: keptAnnotations) }
        }
    }

    func rules(bookID: String?) throws -> [StoryRule] {
        guard let bookID else {
            return read(ReaderPronunciations.sharedKey).map { Self.portable($0, enabled: true) }
        }
        let key = try rulesKey(bookID)
        let disabled = disabledRules(key)
        return read(key).map { Self.portable($0, enabled: !disabled.contains($0.id)) }
    }

    func saveRules(_ incoming: [StoryRule], bookID: String?) throws {
        let key = try bookID.map(rulesKey) ?? ReaderPronunciations.sharedKey
        var rules = read(key)
        var disabled = disabledRules(key)
        for rule in incoming {
            let limit = ReaderPronunciations.textLimit
            guard let id = UUID(uuidString: rule.id), !rule.from.isEmpty, !rule.to.isEmpty,
                  rule.from.utf16.count <= limit, rule.to.utf16.count <= limit
            else { throw StoryReaderTransferError.invalidRule(rule.from) }
            let value = ReaderPronunciations.Rule(id: id, spelling: rule.from, replacement: rule.to, matchCase: rule.matchCase)
            rules.removeAll { other in
                other.id != id && other.matchCase == value.matchCase && (value.matchCase
                    ? other.spelling == value.spelling
                    : other.spelling.caseInsensitiveCompare(value.spelling) == .orderedSame)
            }
            if let index = rules.firstIndex(where: { $0.id == id }) { rules[index] = value } else { rules.append(value) }
            if rule.enabled { disabled.remove(id) } else { disabled.insert(id) }
        }
        guard rules.count <= ReaderPronunciations.ruleLimit else { throw StoryReaderTransferError.tooManyRules }
        defaults.set(try JSONEncoder().encode(rules), forKey: key)
        // The shared list has no per-rule switch; disabling is stored per book.
        if bookID != nil { defaults.set(disabled.map(\.uuidString), forKey: key + ".disabled") }
    }

    private func rulesKey(_ bookID: String) throws -> String {
        ReaderPronunciations.bookRulesKey(try record(bookID, in: store.storyRevisionContext()).stableId)
    }

    private func read(_ key: String) -> [ReaderPronunciations.Rule] {
        guard let data = defaults.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([ReaderPronunciations.Rule].self, from: data)) ?? []
    }

    private func disabledRules(_ key: String) -> Set<UUID> {
        Set((defaults.stringArray(forKey: key + ".disabled") ?? []).compactMap(UUID.init(uuidString:)))
    }

    private static func portable(_ rule: ReaderPronunciations.Rule, enabled: Bool) -> StoryRule {
        StoryRule(id: rule.id.uuidString.lowercased(), from: rule.spelling, to: rule.replacement,
                  matchCase: rule.matchCase, enabled: enabled)
    }

    private func record(_ bookID: String, in context: ModelContext) throws -> BookRecord {
        let books = try context.fetch(FetchDescriptor<BookRecord>(predicate: #Predicate { $0.bookId == bookID && !$0.isDeleted }))
        guard books.count == 1, let book = books.first else { throw StoryReaderTransferError.missingBook }
        return book
    }

    private func load(_ bookID: String) throws -> Loaded {
        let context = store.storyRevisionContext()
        context.autosaveEnabled = false
        let book = try record(bookID, in: context)
        let sid = book.stableId
        let bookmarks = try context.fetch(FetchDescriptor<BookmarkRecord>(predicate: #Predicate {
            $0.bookStableId == sid || $0.bookStableId == bookID
        })).filter { $0.mediaType == AppMediaType.ebook.rawValue }
        let annotations = try context.fetch(FetchDescriptor<AnnotationRecord>(predicate: #Predicate {
            $0.bookStableId == sid || $0.bookStableId == bookID
        }))
        return Loaded(context: context, book: book, keys: sid == bookID ? [sid] : [sid, bookID],
                      bookmarks: bookmarks, annotations: annotations)
    }

    private func currentReading(_ loaded: Loaded) -> (locator: String?, percent: Double, date: Date)? {
        let book = loaded.book
        var candidates: [(locator: String?, percent: Double, date: Date)] = []
        if book.epubLocator != nil || (book.ebookProgress ?? 0) > 0 {
            candidates.append((book.epubLocator, book.ebookProgress ?? 0, book.lastUpdate))
        }
        if let entry = progress?.progress(forUniqueId: book.uniqueId), entry.epubLocator != nil || (entry.ebookProgress ?? 0) > 0 {
            candidates.append((entry.epubLocator, entry.ebookProgress ?? 0, entry.lastUpdate))
        }
        return candidates.max { $0.date < $1.date }
    }

    nonisolated static func canonicalID(_ id: String) -> String {
        if let uuid = UUID(uuidString: id) { return uuid.uuidString.lowercased() }
        return StoryArchiveCodec.stableID("enve.story-mark:\(id)")
    }

    private static func object(_ locator: String?) -> [String: Any]? {
        locator.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
    }

    private static func section(_ href: String, in paths: [String: String]) -> String? {
        paths[href] ?? paths.sorted { $0.key < $1.key }.first { WebStoryEPUBChapter.matches(href, $0.key) }?.value
    }

    private static func portable(
        id: String, kind: String, name: String, locator: String?, position: Double, quote: String, note: String?,
        title: String?, color: String, date: Date, paths: [String: String]
    ) throws -> StoryMark {
        let label = name.isEmpty ? id : String(name.prefix(60))
        guard let object = object(locator), let href = object["href"] as? String else {
            throw StoryReaderTransferError.unlocated(label)
        }
        guard let chapter = section(href, in: paths) else { throw StoryReaderTransferError.unknownChapter(label) }
        let locations = object["locations"] as? [String: Any] ?? [:]
        let text = object["text"] as? [String: Any] ?? [:]
        let highlight = text["highlight"] as? String ?? ""
        return StoryMark(
            id: id, kind: kind, chapter: chapter,
            fraction: Book.normalizedFractionProgress(locations["progression"] as? Double) ?? 0,
            percent: Book.normalizedFractionProgress(locations["totalProgression"] as? Double)
                ?? Book.normalizedFractionProgress(position) ?? 0,
            quote: highlight.isEmpty ? quote : highlight,
            before: text["before"] as? String ?? "", after: text["after"] as? String ?? "",
            note: note ?? "", title: title ?? object["title"] as? String ?? "", color: color,
            modified: max(0, Int64((date.timeIntervalSince1970 * 1000).rounded()))
        )
    }

    private static func locator(for mark: StoryMark, href: String, title: String?, existing: String?) throws -> String {
        let fraction = Book.normalizedFractionProgress(mark.fraction) ?? 0
        if let existing, var old = object(existing), let oldHref = old["href"] as? String,
           WebStoryEPUBChapter.matches(oldHref, href),
           ((old["text"] as? [String: Any])?["highlight"] as? String ?? "") == mark.quote,
           var locations = old["locations"] as? [String: Any], let progression = locations["progression"] as? Double,
           abs(progression - fraction) < 0.0005 {
            if locations["totalProgression"] as? Double == mark.percent { return existing }
            locations["totalProgression"] = mark.percent
            old["locations"] = locations
            return String(decoding: try JSONSerialization.data(withJSONObject: old, options: [.sortedKeys]), as: UTF8.self)
        }
        var object: [String: Any] = [
            "href": href,
            "type": "application/xhtml+xml",
            "locations": ["progression": fraction, "totalProgression": Book.normalizedFractionProgress(mark.percent) ?? 0],
        ]
        let text = [("before", mark.before), ("highlight", mark.quote), ("after", mark.after)].filter { !$0.1.isEmpty }
        if !text.isEmpty { object["text"] = Dictionary(uniqueKeysWithValues: text) }
        if let title, !title.isEmpty { object["title"] = title }
        return String(decoding: try JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]), as: UTF8.self)
    }
}
#endif
