#if !os(tvOS)
import Foundation
import SwiftData

nonisolated enum StoryLocationError: LocalizedError {
    case changed, missing

    var errorDescription: String? {
        switch self {
        case .changed: "A saved passage can't be matched with certainty. Your current book was kept."
        case .missing: "This version is missing a chapter with saved reading data. Your current book was kept."
        }
    }
}

nonisolated struct StoryLocationMap {
    let chapters: [WebStoryEPUBChapter]
    let replacements: [String: String]
    let reordered: Bool

    func moved(_ locator: String?, quote: String? = nil) throws -> String? {
        let anchor = WebStoryRevisionAnchor(locatorJSON: locator, fallbackQuote: quote)
        guard let locator, let href = anchor.href,
              let chapter = chapters.first(where: { WebStoryEPUBChapter.matches(href, $0.href) })
        else { throw StoryLocationError.missing }
        let text = replacements[chapter.href]
        guard text != nil || reordered else { return locator }
        guard var object = try JSONSerialization.jsonObject(with: Data(locator.utf8)) as? [String: Any] else {
            throw StoryLocationError.changed
        }
        var locations = object["locations"] as? [String: Any] ?? [:]
        locations.removeValue(forKey: "position")
        locations.removeValue(forKey: "totalProgression")
        if let text {
            guard let range = WebStoryAnchorResolver.resolve(anchor, in: text) else { throw StoryLocationError.changed }
            let match = String(text[range])
            let before = String(text[..<range.lowerBound].suffix(48))
            let after = String(text[range.upperBound...].prefix(48))
            let fraction = Double(text[..<range.lowerBound].utf16.count) / Double(max(1, text.utf16.count))
            locations = ["progression": fraction]
            object["text"] = ["before": before, "highlight": match, "after": after]
            object["href"] = chapter.href
            object["title"] = chapter.title
        }
        object["locations"] = locations
        return String(decoding: try JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]), as: UTF8.self)
    }
}

@MainActor
struct WebStoryReaderMarks {
    let context: ModelContext
    let book: BookRecord
    let bookmarks: [BookmarkRecord]
    let annotations: [AnnotationRecord]
    let artifacts: ReaderArtifactsStore
    let progress: UserProgressStore?
    private let keys: [String]
    private let history: ReaderRecentPlaces?

    init(store: SwiftDataBookStore, bookID: String, artifacts: ReaderArtifactsStore, progress: UserProgressStore? = nil, defaults: UserDefaults? = nil) throws {
        let context = store.storyRevisionContext()
        context.autosaveEnabled = false
        let books = try context.fetch(FetchDescriptor<BookRecord>(predicate: #Predicate { $0.bookId == bookID && !$0.isDeleted }))
        guard books.count == 1, let book = books.first, book.source == Book.BookSource.local.rawValue else {
            throw WebStoryRevisionError.libraryRejectedRevision
        }
        let sid = book.stableId
        self.context = context
        self.book = book
        self.artifacts = artifacts
        self.progress = progress
        history = defaults.map { ReaderRecentPlaces(bookID: sid, defaults: $0) }
        keys = sid == bookID ? [sid] : [sid, bookID]
        bookmarks = try context.fetch(FetchDescriptor<BookmarkRecord>(predicate: #Predicate {
            $0.bookStableId == sid || $0.bookStableId == bookID
        })).filter { $0.mediaType == AppMediaType.ebook.rawValue }
        annotations = try context.fetch(FetchDescriptor<AnnotationRecord>(predicate: #Predicate {
            $0.bookStableId == sid || $0.bookStableId == bookID
        }))
    }

    var anchors: [WebStoryRevisionAnchor] {
        var result = (history?.places ?? []).map { WebStoryRevisionAnchor(locatorJSON: $0.locator) }
        result += annotations.map { WebStoryRevisionAnchor(locatorJSON: $0.locator, fallbackQuote: $0.text) }
        result += bookmarks.map { WebStoryRevisionAnchor(locatorJSON: $0.locator) }
        for id in keys {
            result += artifacts.loadBookmarks(bookId: id).filter { $0.mediaType == .ebook }.map { WebStoryRevisionAnchor(locatorJSON: $0.locator) }
            result += artifacts.loadAnnotations(bookId: id).map { WebStoryRevisionAnchor(locatorJSON: $0.locator, fallbackQuote: $0.text) }
        }
        if book.epubLocator != nil || (book.ebookProgress ?? 0) > 0 {
            result.append(WebStoryRevisionAnchor(locatorJSON: book.epubLocator))
        }
        if let current = progress?.progress(forUniqueId: book.uniqueId), current.epubLocator != nil || (current.ebookProgress ?? 0) > 0 {
            result.append(WebStoryRevisionAnchor(locatorJSON: current.epubLocator))
        }
        return result
    }

    func apply(_ map: StoryLocationMap) throws {
        if book.epubLocator != nil || (book.ebookProgress ?? 0) > 0 {
            book.epubLocator = try map.moved(book.epubLocator)
        }
        var reading = progress?.progress(forUniqueId: book.uniqueId)
        if let current = reading, current.epubLocator != nil || (current.ebookProgress ?? 0) > 0 {
            reading?.epubLocator = try map.moved(current.epubLocator)
        }
        for item in bookmarks { item.locator = try map.moved(item.locator) }
        for item in annotations { item.locator = try map.moved(item.locator, quote: item.text) }

        var pending: [(String, [Bookmark], [ReaderAnnotation])] = []
        for id in keys {
            let marks = try artifacts.loadBookmarks(bookId: id).map { mark -> Bookmark in
                guard mark.mediaType == .ebook else { return mark }
                return Bookmark(id: mark.id, bookId: mark.bookId, position: mark.position, title: mark.title, note: mark.note,
                                timestamp: mark.timestamp, locator: try map.moved(mark.locator), mediaType: mark.mediaType,
                                chapterTitle: mark.chapterTitle, remoteID: mark.remoteID, isRemotePlaceholder: mark.isRemotePlaceholder)
            }
            var notes = artifacts.loadAnnotations(bookId: id)
            for i in notes.indices {
                notes[i].locator = try map.moved(notes[i].locator, quote: notes[i].text)
            }
            pending.append((id, marks, notes))
        }
        let places = try history?.places.map { place in
            guard let locator = try map.moved(place.locator) else { throw StoryLocationError.missing }
            let anchor = WebStoryRevisionAnchor(locatorJSON: locator)
            let chapter = anchor.href.flatMap { href in map.chapters.first { WebStoryEPUBChapter.matches(href, $0.href) } }
            return ReaderRecentPlaces.Place(locator: locator, chapter: chapter?.title ?? place.chapter,
                                            progress: locator == place.locator ? place.progress : nil, visited: place.visited)
        }
        try context.save()
        if let places, !places.isEmpty { history?.replace(places) }
        for (id, marks, notes) in pending {
            if !marks.isEmpty { artifacts.saveBookmarks(bookId: id, bookmarks: marks) }
            if !notes.isEmpty { artifacts.saveAnnotations(bookId: id, annotations: notes) }
            artifacts.clearCachedChapters(bookId: id)
        }
        if let reading { progress?.update(reading) }
    }
}
#endif
