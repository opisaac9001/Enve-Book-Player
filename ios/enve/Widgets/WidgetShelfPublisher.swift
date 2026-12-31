#if os(iOS)
import UIKit
import WidgetKit

@MainActor
final class WidgetShelfPublisher {
    private var task: Task<Void, Never>?
    private var needsRefresh = false
    private var lastPlaybackID: String?
    private var lastPlaying = false
    private var lastMinute = -1

    func playbackChanged(_ snapshot: BookWidgetSnapshot, session: ProfileSession) {
        let minute = Int(snapshot.elapsed / 60)
        guard lastPlaybackID != snapshot.id || lastPlaying != snapshot.isPlaying || lastMinute != minute else { return }
        lastPlaybackID = snapshot.id
        lastPlaying = snapshot.isPlaying
        lastMinute = minute
        updateActiveBook(session)
        refresh(session)
    }

    func refresh(_ session: ProfileSession) {
        guard session.allowsSystemAccess else { return }
        needsRefresh = true
        guard task == nil else { return }
        task = Task(priority: .utility) { [weak self, weak session] in
            guard let self, let session else { return }
            while needsRefresh && !Task.isCancelled {
                needsRefresh = false
                await publish(session)
            }
            if !Task.isCancelled { task = nil }
        }
    }

    func cancel() {
        task?.cancel()
        task = nil
        needsRefresh = false
    }

    static func clear() {
        WidgetBooks.books = []
        WidgetBooks.journal = nil
        if let directory = WidgetBooks.directory { try? FileManager.default.removeItem(at: directory) }
    }

    private func updateActiveBook(_ session: ProfileSession) {
        let playback = session.playback.composition.controller.snapshot
        guard let active = playback.currentBook, playback.isLoaded else { return }
        let id = WidgetBookRouter.key(for: active)
        var books = WidgetBooks.books
        guard let index = books.firstIndex(where: { $0.id == id }) else { return }
        for i in books.indices {
            books[i].isCurrent = i == index
            books[i].isPlaying = i == index && playback.isPlaying
        }
        if playback.duration > 0 {
            books[index].progress = min(1, max(0, playback.position / playback.duration))
            books[index].remaining = max(0, playback.duration - playback.position)
        }
        if playback.isPlaying { books.insert(books.remove(at: index), at: 0) }
        if books != WidgetBooks.books {
            WidgetBooks.books = books
            reload()
        }
    }

    private func publish(_ session: ProfileSession) async {
        guard session.allowsSystemAccess else { return }
        if !session.appState.isBootstrapComplete {
            updateActiveBook(session)
            return
        }
        let placed: (pins: [String?], journal: [BookshelfContent])? = await withCheckedContinuation { continuation in
            WidgetCenter.shared.getCurrentConfigurations { result in
                guard let widgets = try? result.get().filter({
                    $0.kind == WidgetBooks.coverKind || $0.kind == WidgetBooks.shelfKind
                }) else {
                    continuation.resume(returning: nil)
                    return
                }
                let shelves = widgets.compactMap { $0.widgetConfigurationIntent(of: BookshelfConfiguration.self) }
                let ids = widgets.map {
                    $0.widgetConfigurationIntent(of: BookCoverConfiguration.self)?.book?.id ??
                        $0.widgetConfigurationIntent(of: BookshelfConfiguration.self)?.book?.id
                }
                continuation.resume(returning: (ids, shelves.map { $0.content }.filter { $0 != .shelf }))
            }
        }
        let configured = placed?.pins
        let pins = Set((configured ?? []).compactMap { $0 })
        let library = session.engine.library
        let previous = session.defaults.dictionary(forKey: WidgetBookRouter.indexKey) as? [String: String] ?? [:]
        var candidates = [Book]()
        if let last = session.lastOpened.stableId, let book = await library.book(stableId: last) {
            candidates.append(book)
        }
        let listening = await library.continueListeningBooks(limit: 12)
        let reading = await library.continueReadingBooks(limit: 12)
        candidates += (listening + reading).sorted { $0.lastUpdate > $1.lastUpdate }
        candidates += await library.recentHearthBooks(limit: 12)
        var unavailable = Set<String>()
        for id in pins.sorted() {
            guard !Task.isCancelled else { return }
            let recent = candidates.first { WidgetBookRouter.key(for: $0) == id }
            let stableID = recent?.stableId ?? previous[id]
            guard let book = await WidgetBookRouter.storedBook(id, stableID: stableID, session: session) else {
                unavailable.insert(id)
                continue
            }
            candidates.append(book)
        }
        let playback = session.playback.composition.controller.snapshot
        if let active = playback.currentBook ?? session.playback.player.currentBook {
            candidates.insert(active, at: playback.isPlaying ? 0 : min(1, candidates.count))
        }
        guard !Task.isCancelled, session.allowsSystemAccess, WidgetBookRouter.permitted(session) else { return }
        var seen = Set<String>()
        var index = [String: String]()
        var covers = [(String, URL)]()
        var books = [WidgetBook]()
        for book in candidates {
            let reader = book.mediaType == .ebook
            guard !book.isPodcastEpisode, (reader && session.preferences.readingEnabled) || book.mediaType == .audiobook,
                  seen.insert(book.uniqueId).inserted else { continue }
            let id = WidgetBookRouter.key(for: book)
            guard !unavailable.contains(id) else { continue }
            let current = !reader && playback.currentBook?.uniqueId == book.uniqueId && playback.isLoaded
            let duration = current && playback.duration > 0 ? playback.duration : book.duration ?? 0
            let progress = current && duration > 0 ? playback.position / duration : book.canonicalProgress
            let fraction = progress.isFinite ? min(1, max(0, progress)) : 0
            books.append(WidgetBook(id: id, title: book.title, author: book.author ?? "", isReader: reader,
                                    progress: fraction, remaining: !reader && duration.isFinite && duration > 0 ? duration * (1 - fraction) : nil,
                                    isPlaying: current && playback.isPlaying, isCurrent: current))
            index[id] = book.stableId
            if let url = book.coverURL { covers.append((id, url)) }
        }
        if configured == nil {
            index.merge(previous) { new, _ in new }
        } else {
            for pin in pins where index[pin] == nil { index[pin] = previous[pin] }
        }
        if previous != index { session.defaults.set(index, forKey: WidgetBookRouter.indexKey) }
        if books != WidgetBooks.books {
            WidgetBooks.books = books
            reload()
        }
        await publishJournal(Set(placed?.journal ?? []), session: session)
        let visible = configured?.isEmpty == false ? Set(books.prefix(6).map(\.id)).union(pins) : pins
        await updateCovers(covers, visible: visible, session: session)
    }

    // Goal and highlight leave the app only while a placed Bookshelf widget is set to show them.
    private func publishJournal(_ contents: Set<BookshelfContent>, session: ProfileSession) async {
        // The snapshot file cannot be read or replaced while the device is locked; the widget shows generic artwork until then.
        guard UIApplication.shared.isProtectedDataAvailable else { return }
        var snapshot: WidgetJournalSnapshot?
        if !contents.isEmpty {
            var next = WidgetJournalSnapshot(
                profile: WidgetBookRouter.key(type: "profile", uniqueID: session.profile.id),
                dayKey: WidgetJournalSnapshot.dayKey(for: .now)
            )
            if contents.contains(.goal) {
                let ledger = await ReadingGoalLedger.load(session: session)
                next.goal = session.readingGoal.progress(ledger: ledger).map { progress in
                    let scope = switch progress.period {
                    case .day: "Today’s"
                    case .week: "This week’s"
                    case .month: "This month’s"
                    }
                    let noun = switch progress.activity {
                    case .reading: "reading"
                    case .listening: "listening"
                    case .combined: "reading and listening"
                    }
                    return WidgetJournalSnapshot.Goal(
                        title: "\(scope) \(noun) goal", completedMinutes: progress.completedMinutes,
                        targetMinutes: progress.targetMinutes, streak: progress.streak, isPaused: progress.isPausedToday
                    )
                }
            }
            if contents.contains(.highlight) {
                next.highlight = await Self.highlight(for: session)
            }
            snapshot = next
        }
        guard !Task.isCancelled, session.allowsSystemAccess, WidgetBookRouter.permitted(session) else { return }
        if snapshot != WidgetBooks.journal {
            WidgetBooks.journal = snapshot
            WidgetCenter.shared.reloadTimelines(ofKind: WidgetBooks.shelfKind)
        }
    }

    private static func highlight(for session: ProfileSession) async -> WidgetJournalSnapshot.Highlight? {
        let source = JournalHighlightResolver.source(for: session)
        guard !JournalHighlightResolver.store(for: session).isDismissed(source) else { return nil }
        guard source != .hearthQuotes else {
            let quote = HearthQuotes.daily
            return WidgetJournalSnapshot.Highlight(text: quote.text, attribution: quote.author, isPersonal: false)
        }
        guard let pick = await JournalHighlightResolver.today(source: source, session: session),
              let highlight = await JournalHighlightResolver.current(pick, session: session)
        else { return nil }
        let text = highlight.annotation.text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        return WidgetJournalSnapshot.Highlight(text: String(text.prefix(280)), attribution: highlight.book.title, isPersonal: true)
    }

    private func updateCovers(_ covers: [(String, URL)], visible: Set<String>, session: ProfileSession) async {
        guard let directory = WidgetBooks.directory else { return }
        let files = FileManager.default
        try? files.createDirectory(at: directory, withIntermediateDirectories: true)
        let keep = Set(covers.map(\.0))
        for url in (try? files.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? [] {
            if !keep.contains(url.lastPathComponent) { try? files.removeItem(at: url) }
        }
        var changed = false
        for (key, url) in covers {
            guard !Task.isCancelled, session.allowsSystemAccess else { return }
            let destination = directory.appendingPathComponent(key)
            guard !files.fileExists(atPath: destination.path) else { continue }
            var image = await session.imageCache.image(for: url)
            if image == nil && url.isFileURL {
                image = UIImage(contentsOfFile: url.path)
            } else if image == nil && visible.contains(key) {
                let request = URLRequest(url: url, timeoutInterval: 5)
                if let data = try? await session.networkSession.data(for: request).0 { image = UIImage(data: data) }
            }
            guard let thumb = await image?.byPreparingThumbnail(ofSize: CGSize(width: 400, height: 480)),
                  !Task.isCancelled, session.allowsSystemAccess,
                  let data = thumb.jpegData(compressionQuality: 0.85) else { continue }
            do {
                try data.write(to: destination, options: .atomic)
                changed = true
            } catch { continue }
        }
        if changed { reload() }
    }

    private func reload() {
        WidgetCenter.shared.reloadTimelines(ofKind: WidgetBooks.coverKind)
        WidgetCenter.shared.reloadTimelines(ofKind: WidgetBooks.shelfKind)
    }
}
#endif
