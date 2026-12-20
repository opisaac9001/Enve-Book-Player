import Foundation

@MainActor
final class WebDAVActivitySync {
    private weak var session: ProfileSession?
    private var pending: [String: Task<Void, Never>] = [:]
    private var applying = false
    private var running = Set<String>()

    init(session: ProfileSession) { self.session = session }

    var isEnabled: Bool { active != nil }

    private var active: ProfileSession? {
        guard let session, session.isOwner, !session.isRetired, session.serverSyncEnabled,
              session.defaults.bool(forKey: "enve.webdav.activity.v1"), session.progress.syncProgressToServer
        else { return nil }
        return session
    }

    func changed(_ stableID: String, edited: [String] = [], removed: [String] = []) {
        guard !applying, stableID.hasPrefix("webdav:"), let session = active else { return }
        let now = Date().timeIntervalSince1970 * 1000
        for id in edited { session.defaults.set(now, forKey: "webdav.edited.\(stableID).\(id)") }
        if !removed.isEmpty {
            let key = "webdav.deleted." + stableID
            var dates = session.defaults.dictionary(forKey: key) ?? [:]
            for id in removed { dates[id] = now }
            session.defaults.set(dates, forKey: key)
        }
        guard pending[stableID] == nil else { return }
        pending[stableID] = Task { [weak self, weak session] in
            try? await Task.sleep(for: .seconds(2))
            self?.pending[stableID] = nil
            guard !Task.isCancelled, let session, !session.isRetired,
                  let book = await session.bookStore.book(stableId: stableID) else { return }
            await self?.refresh(book, pullPosition: false)
        }
    }

    @discardableResult
    func refresh(_ book: Book, pullPosition: Bool = true) async -> WebDAVActivity.Position? {
        guard book.source == .webdav, let session = active,
              let provider = session.appState.getProvider(book.providerId) as? WebDAVProvider,
              provider.connection.type == .webdav, !provider.connection.isArchived,
              let base = URL(string: provider.connection.url),
              let path = book.audioTracks?.count == 1 ? book.audioTracks?.first?.filePath : book.filePath
        else { return nil }
        let config = session.remoteImport.webDAVServers.first { $0.id == book.providerId.uuidString }
            ?? WebDAVServerConfig(id: book.providerId.uuidString, name: provider.connection.name, baseURL: base,
                                  rootPath: provider.connection.rootPath ?? "/")
        guard config.isEnabled, let origin = SettingsWebDAVBackupOrigin(base), origin.contains(config.baseURL),
              let url = WebDAVActivity.sidecar(for: config.url(for: path), base: base) else { return nil }
        guard running.insert(book.stableId).inserted else { changed(book.stableId); return nil }
        defer { running.remove(book.stableId) }
        let local = snapshot(book, session)
        guard local.valid else { return nil }
        do {
            let connection = provider.connection
            let delegate = SameOriginWebDAVDelegate(
                origin: origin, username: connection.username ?? config.username ?? "",
                password: connection.password ?? connection.token ?? config.password ?? "",
                certificateTransport: session.transport
            )
            let merged = try await WebDAVActivityTransport.exchange(local, url: url, delegate: delegate)
            guard !Task.isCancelled, active === session, !provider.connection.isArchived else { return nil }
            let latest = snapshot(book, session)
            if latest.marks == local.marks, merged.marks != local.marks {
                apply(merged.marks, to: book, session: session)
            }
            if pullPosition, let remote = merged.position, remote.updated > (latest.position?.updated ?? 0) {
                let audio = book.mediaType == .audiobook
                let progress = UserMediaProgress(
                    id: book.uniqueId, libraryItemId: book.id, providerId: book.providerId, episodeId: nil,
                    currentTime: audio ? remote.seconds : book.currentTime, progress: remote.fraction,
                    isFinished: remote.finished, duration: book.duration ?? 0,
                    lastUpdate: Date(timeIntervalSince1970: Double(remote.updated) / 1000),
                    ebookProgress: audio ? book.ebookProgress : remote.fraction,
                    epubLocator: audio ? book.epubLocator : remote.locator
                )
                await session.progress.applyAuthoritativeServerActivity([(
                    progress, book, book.hideFromContinue, progress.epubLocator, book.serverReadStatus
                )])
            }
            if let current = latest.position, current.updated > (merged.position?.updated ?? 0) {
                return current
            }
            return merged.position
        } catch {
            if !Task.isCancelled { session.defaults.set(Date(), forKey: "enve.webdav.activity.lastFailure") }
            return nil
        }
    }

    private func snapshot(_ seed: Book, _ session: ProfileSession) -> WebDAVActivity {
        let current = session.appState.bookInMemory(uniqueId: seed.uniqueId)
        let book = current.flatMap { $0.lastUpdate >= seed.lastUpdate ? $0 : nil } ?? seed
        func ms(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000).rounded()) }
        let key = book.stableId
        let audio = book.mediaType == .audiobook
        let prior = session.progress.progress(forUniqueId: book.uniqueId)
        let saved = prior.flatMap { $0.lastUpdate >= book.lastUpdate ? $0 : nil }
        let seconds = audio ? (saved?.currentTime ?? book.currentTime) : 0
        let fraction = audio ? (saved?.progress ?? seconds / max(1, book.duration ?? 1)) : (saved?.ebookProgress ?? book.ebookProgress ?? 0)
        let done = saved?.isFinished ?? book.isFinished
        let stamp = ms(saved?.lastUpdate ?? book.lastUpdate)
        let hasPosition = stamp > 0 && (saved?.epubLocator != nil || book.epubLocator != nil || fraction > 0 || seconds > 0 || done)
        let point = hasPosition ? WebDAVActivity.Position(
            updated: stamp, fraction: min(1, max(0, fraction)), seconds: seconds, finished: done,
            locator: audio ? nil : (saved?.epubLocator ?? book.epubLocator)
        ) : nil
        var marks = session.readerArtifacts.loadBookmarks(bookId: key).filter { !$0.isRemotePlaceholder }.map { mark in
            let edited = session.defaults.double(forKey: "webdav.edited.\(key).\(mark.id)")
            return WebDAVActivity.Mark(
                id: mark.id, kind: "bookmark", updated: max(ms(mark.timestamp), Int64(edited)),
                created: ms(mark.timestamp), position: mark.position, text: mark.title, note: mark.note,
                locator: mark.locator, chapter: mark.chapterTitle, color: nil, style: nil
            )
        }
        if !audio {
            for mark in session.readerArtifacts.loadAnnotations(bookId: key) where !mark.isRemotePlaceholder {
                marks.append(.init(
                    id: mark.id, kind: mark.text.isEmpty ? "note" : "highlight", updated: ms(mark.updatedAt),
                    created: ms(mark.createdAt), position: mark.position, text: mark.text, note: mark.note,
                    locator: mark.locator, chapter: mark.chapterTitle, color: mark.colorHex, style: mark.style.rawValue
                ))
            }
        }
        let retained = Set(marks.map(\.id))
        for (id, value) in session.defaults.dictionary(forKey: "webdav.deleted." + key) ?? [:] where !retained.contains(id) {
            guard let deleted = (value as? NSNumber)?.int64Value else { continue }
            marks.append(.init(id: id, kind: "bookmark", updated: deleted, created: deleted, position: 0, text: "",
                               note: nil, locator: nil, chapter: nil, color: nil, style: nil, deleted: true))
        }
        return WebDAVActivity(media: audio ? "audio" : "ebook", position: point, marks: marks.sorted { $0.id < $1.id })
    }

    private func apply(_ entries: [WebDAVActivity.Mark], to book: Book, session: ProfileSession) {
        let key = book.stableId
        var bookmarks = session.readerArtifacts.loadBookmarks(bookId: key)
        var notes = session.readerArtifacts.loadAnnotations(bookId: key)
        for entry in entries {
            bookmarks.removeAll { $0.id == entry.id }
            notes.removeAll { $0.id == entry.id }
            guard !entry.deleted else { continue }
            let created = Date(timeIntervalSince1970: Double(entry.created) / 1000)
            if entry.kind == "bookmark" {
                session.defaults.set(Double(entry.updated), forKey: "webdav.edited.\(key).\(entry.id)")
                bookmarks.append(Bookmark(id: entry.id, bookId: key, position: entry.position, title: entry.text,
                                          note: entry.note, timestamp: created, locator: entry.locator,
                                          mediaType: book.mediaType, chapterTitle: entry.chapter))
            } else {
                notes.append(ReaderAnnotation(
                    id: entry.id, bookId: key, locator: entry.locator, position: entry.position,
                    text: entry.text, note: entry.note, colorHex: entry.color ?? "#FFF59D",
                    style: ReaderAnnotationStyle(rawValue: entry.style ?? "") ?? .highlight,
                    chapterTitle: entry.chapter, createdAt: created,
                    updatedAt: Date(timeIntervalSince1970: Double(entry.updated) / 1000)
                ))
            }
        }
        applying = true
        defer { applying = false }
        ReaderArtifactsAdapter(book: book, store: session.readerArtifacts, profileSession: session)
            .replace(bookmarks: bookmarks.sorted { $0.position < $1.position }, annotations: notes.sorted { $0.position < $1.position })
    }
}
