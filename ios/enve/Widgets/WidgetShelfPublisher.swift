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
        let configured: [String?]? = await withCheckedContinuation { continuation in
            WidgetCenter.shared.getCurrentConfigurations { result in
                let ids = try? result.get().filter {
                    $0.kind == WidgetBooks.coverKind || $0.kind == WidgetBooks.shelfKind
                }.map {
                    $0.widgetConfigurationIntent(of: BookCoverConfiguration.self)?.book?.id ??
                        $0.widgetConfigurationIntent(of: BookshelfConfiguration.self)?.book?.id
                }
                continuation.resume(returning: ids)
            }
        }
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
        let visible = configured?.isEmpty == false ? Set(books.prefix(6).map(\.id)).union(pins) : pins
        await updateCovers(covers, visible: visible, session: session)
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
