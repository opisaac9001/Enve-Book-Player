#if !os(tvOS)
import Foundation
import Logging
import Observation
import UserNotifications

@MainActor
@Observable
final class WebStoryFollowService {
    enum Activity: Equatable {
        case checking
        case updating(completed: Int, total: Int)
    }

    private(set) var follows: [WebStoryFollow]
    private(set) var activity: [UUID: Activity] = [:]
    private(set) var statusMessages: [UUID: String] = [:]
    private(set) var isCheckingDueFollows = false
    private(set) var backgroundPreferences: WebStoryBackgroundPreferences
    private(set) var notificationMessage: String?
    private(set) var archivedIDs: Set<UUID> = []

    @ObservationIgnored private let store: WebStoryFollowStore
    @ObservationIgnored private let preferencesStore: WebStoryBackgroundPreferencesStore
    @ObservationIgnored private let history: WebStoryChapterHistory
    @ObservationIgnored private let committer: WebStoryRevisionCommitter
    @ObservationIgnored private let queue = PerBookSerialQueue()
    @ObservationIgnored private let importBook: (URL) async throws -> Book?
    @ObservationIgnored private let refreshLibrary: () async throws -> Set<String>
    @ObservationIgnored private let readerMarks: (String) throws -> WebStoryReaderMarks?
    @ObservationIgnored private let session: URLSession
    @ObservationIgnored private let now: () -> Date
    @ObservationIgnored private let archivedFollows: ([WebStoryFollow]) -> Set<UUID>
    @ObservationIgnored private var fetcherStorage: WebStoryImportService?
    @ObservationIgnored private var dueCheckTask: Task<[WebStoryUpdateNotice], Never>?

    init(
        storage: ProfileStorageLocations,
        isReaderOpen: @escaping () -> Bool,
        importBook: @escaping (URL) async throws -> Book?,
        refreshLibrary: @escaping () async throws -> Set<String>,
        readerMarks: @escaping (String) throws -> WebStoryReaderMarks? = { _ in nil },
        session: URLSession = WebStoryImportService.makeSession(),
        now: @escaping () -> Date = Date.init,
        archivedFollows: (([WebStoryFollow]) -> Set<UUID>)? = nil
    ) {
        store = WebStoryFollowStore(storage: storage)
        preferencesStore = WebStoryBackgroundPreferencesStore(storage: storage)
        history = WebStoryChapterHistory(storage: storage)
        backgroundPreferences = preferencesStore.load()
        committer = WebStoryRevisionCommitter(storage: storage, isReaderOpen: isReaderOpen)
        self.importBook = importBook
        self.refreshLibrary = refreshLibrary
        self.readerMarks = readerMarks
        self.session = session
        self.now = now
        #if os(iOS)
        let lookup = WebStoryArchiveLookup(storage: storage)
        self.archivedFollows = archivedFollows ?? { lookup.archivedFollowIDs($0) }
        #else
        self.archivedFollows = archivedFollows ?? { _ in [] }
        #endif
        follows = store.load()
        archivedIDs = self.archivedFollows(follows)
    }

    var totalBadgeCount: Int { follows.reduce(0) { $0 + $1.badgeCount } }

    var isUpdatingStories: Bool { isCheckingDueFollows || !activity.isEmpty }

    var nextAutomaticCheck: Date? {
        follows.filter { $0.autoUpdate && !archivedIDs.contains($0.id) }.map(\.nextCheckAt).min()
    }

    func refreshArchived() {
        let next = archivedFollows(follows)
        if next != archivedIDs { archivedIDs = next }
    }

    private func isAutomaticallyDue(_ follow: WebStoryFollow) -> Bool {
        !archivedIDs.contains(follow.id) && WebStoryFollowSchedule.isDue(follow, at: now())
    }

    @discardableResult
    func reloadTransferredStories() -> Bool {
        guard !isUpdatingStories else { return false }
        follows = store.load()
        let ids = Set(follows.map(\.id))
        statusMessages = statusMessages.filter { ids.contains($0.key) }
        refreshArchived()
        return true
    }

    func setPeriodicChecks(_ enabled: Bool) {
        updatePreferences { $0.periodicChecks = enabled }
    }

    func setNotifications(_ enabled: Bool) async {
        notificationMessage = nil
        guard enabled else {
            updatePreferences { $0.notifications = false }
            return
        }
        let center = UNUserNotificationCenter.current()
        let granted = (try? await center.requestAuthorization(options: [.alert, .badge, .sound])) ?? false
        updatePreferences { $0.notifications = granted }
        if !granted { notificationMessage = "Notifications are off for Enve. Turn them on in Settings to hear about new chapters." }
    }

    private func updatePreferences(_ change: (inout WebStoryBackgroundPreferences) -> Void) {
        var next = backgroundPreferences
        change(&next)
        do {
            try preferencesStore.save(next)
            backgroundPreferences = next
        } catch {
            AppLogger.library.error("Couldn't save web story background preferences: \(error.localizedDescription)")
        }
    }

    func chapterRevisions(for id: UUID) -> [WebStoryChapterRevision] {
        history.revisions(for: id)
    }

    func text(of revision: WebStoryChapterRevision, followID: UUID) throws -> String {
        try history.text(of: revision, followID: followID)
    }

    @discardableResult
    func follow(preview: WebStoryPreview, staging: WebStoryStaging, imported: [Book]) throws -> WebStoryFollow {
        guard let source = preview.followSource, let manifest = staging.manifest,
            manifest.chapters.map(\.sourceID) == preview.chapters.map(\.id),
            let path = imported.first(where: { $0.mediaType == .ebook })?.filePath
        else { throw WebStoryRevisionError.invalidLocalFile }
        let book = try committer.adopt(fileAt: URL(fileURLWithPath: path), manifest: manifest)
        return try register(preview: preview, source: source, book: book)
    }

    func follow(saved: SavedRoyalRoadStory, preview: WebStoryPreview) throws {
        guard case .royalRoad(let url) = preview.followSource,
              !follows.contains(where: { $0.book?.relativePath == saved.file.lastPathComponent }),
              try WebStoryRevisionIDMap.sha256(of: saved.file) == saved.digest
        else { throw WebStoryRevisionError.localFileChanged }
        let book = try committer.adopt(fileAt: saved.file, manifest: saved.manifest)
        _ = try register(preview: preview, source: .royalRoad(fictionURL: url), book: book)
    }

    private func register(preview: WebStoryPreview, source: WebStoryFollowSource, book: WebStoryFollowBook) throws -> WebStoryFollow {
        if let existing = follows.first(where: { $0.book?.bookID == book.bookID }) { return existing }
        var follow = WebStoryFollow(
            id: UUID(), source: source, title: preview.title, author: preview.author, siteName: preview.siteName,
            coverURL: preview.coverURL, excerpt: preview.excerpt, book: book,
            nextCheckAt: now()
        )
        follow.recordPublicationDates(preview.chapters.compactMap(\.publicationTime))
        follow.nextCheckAt = WebStoryFollowSchedule.nextCheck(for: follow, after: now())
        try store.save(follows + [follow])
        follows.append(follow)
        return follow
    }

    @discardableResult
    func follow(feed: WebFeed, url: URL) throws -> WebStoryFollow {
        if let existing = follows.first(where: { $0.source == .feed(url) }) { return existing }
        let items = Array(feed.items.sorted { ($0.publishedAt ?? .distantPast) < ($1.publishedAt ?? .distantPast) }.suffix(WebStoryFollow.maxPendingItems))
        var follow = WebStoryFollow(
            id: UUID(), source: .feed(url), title: feed.title, siteName: url.host ?? feed.title,
            seenSourceIDs: Array(feed.items.map(\.sourceID).suffix(WebStoryFollow.maxSeenSourceIDs)), pending: items,
            nextCheckAt: now()
        )
        follow.recordPublicationDates(feed.items.compactMap { $0.publishedAt?.timeIntervalSince1970 })
        follow.nextCheckAt = WebStoryFollowSchedule.nextCheck(for: follow, after: now())
        try store.save(follows + [follow])
        follows.append(follow)
        return follow
    }

    func setTitleFilter(_ value: String, for id: UUID) {
        mutate(id) { follow in
            follow.titleFilter = String(value.trimmingCharacters(in: .whitespacesAndNewlines).prefix(100))
            follow.pending = follow.pending.filter { follow.matchesFilter($0.title) }
        }
    }

    func unfollow(_ id: UUID) {
        guard activity[id] == nil else { return }
        follows.removeAll { $0.id == id }
        statusMessages[id] = nil
        save()
        try? FileManager.default.removeItem(at: committer.backupDirectory(for: id))
        history.remove(id)
    }

    func setAutoUpdate(_ enabled: Bool, for id: UUID) {
        mutate(id) { $0.autoUpdate = enabled }
    }

    func markSeen(_ id: UUID) {
        mutate(id) { $0.unreadHrefs = [] }
    }

    func markChapterRead(bookID: String, href: String) {
        guard let follow = follows.first(where: { $0.book?.bookID == bookID }), !follow.unreadHrefs.isEmpty else { return }
        mutate(follow.id) { $0.markRead(href: href) }
    }

    func hasBackup(_ id: UUID) -> Bool {
        committer.hasBackup(for: id)
    }

    @discardableResult
    func checkDueFollows() -> Task<[WebStoryUpdateNotice], Never>? {
        if let dueCheckTask { return dueCheckTask }
        refreshArchived()
        guard follows.contains(where: isAutomaticallyDue) else { return nil }
        isCheckingDueFollows = true
        let task = Task { [weak self] () -> [WebStoryUpdateNotice] in
            guard let self else { return [] }
            defer {
                dueCheckTask = nil
                isCheckingDueFollows = false
            }
            var notices: [WebStoryUpdateNotice] = []
            for follow in follows {
                refreshArchived()
                guard isAutomaticallyDue(follow) else { continue }
                guard !Task.isCancelled, !committer.isReaderOpen() else { break }
                await refresh(follow.id)
                refreshArchived()
                if let updated = record(follow.id), !archivedIDs.contains(follow.id), updated.badgeCount > follow.badgeCount {
                    notices.append(WebStoryUpdateNotice(title: updated.title, newChapters: updated.badgeCount - follow.badgeCount))
                }
                try? await Task.sleep(for: .seconds(1.5))
            }
            return notices
        }
        dueCheckTask = task
        return task
    }

    func checkNow(_ id: UUID) async {
        await refresh(id)
    }

    func cancelChecks() {
        dueCheckTask?.cancel()
        fetcherStorage?.cancel()
    }

    private func refresh(_ id: UUID) async {
        guard activity[id] == nil, let follow = record(id) else { return }
        activity[id] = .checking
        defer { activity[id] = nil }
        do {
            guard !committer.isReaderOpen() else { throw WebStoryRevisionError.readerOpen }
            switch follow.source {
            case .feed(let url):
                let feed = try await WebFeedParser.fetch(url, session: session)
                mutate(id) { follow in
                    let seen = Set(follow.seenSourceIDs)
                    let fresh = feed.items.filter { !seen.contains($0.sourceID) }
                        .sorted { ($0.publishedAt ?? .distantPast) < ($1.publishedAt ?? .distantPast) }
                    if fresh.contains(where: { follow.matchesFilter($0.title) }) { follow.updatedAt = now() }
                    follow.pending = Array((follow.pending + fresh.filter { follow.matchesFilter($0.title) }).suffix(WebStoryFollow.maxPendingItems))
                    follow.seenSourceIDs = Array((follow.seenSourceIDs + fresh.map(\.sourceID)).suffix(WebStoryFollow.maxSeenSourceIDs))
                    follow.recordPublicationDates(feed.items.compactMap { $0.publishedAt?.timeIntervalSince1970 })
                }
                recordSuccess(id, message: record(id)?.pending.isEmpty == false ? "Posts are waiting for review." : "Up to date.")
            case .ao3, .royalRoad, .forum:
                let (additions, pages) = try await discover(follow)
                guard !additions.isEmpty else {
                    mutate(id) { $0.pending = [] }
                    recordSuccess(id, message: "Up to date.")
                    return
                }
                try await append(additions, to: id, cachedPages: pages)
                recordSuccess(id, message: "Added \(additions.count) chapter\(additions.count == 1 ? "" : "s").")
            }
        } catch {
            recordFailure(id, error: error)
        }
    }

    private func discover(_ follow: WebStoryFollow) async throws -> ([WebStoryChapter], [String: WebStoryPage]) {
        guard let book = follow.book else { throw WebStoryRevisionError.invalidLocalFile }
        let saved = book.manifest.chapters.filter { !$0.isLocal }.map(\.sourceID)
        let trusted: (URL) -> Bool = { WebStorySourceTrust.isTrusted($0, for: follow.source) }
        switch follow.source {
        case .ao3(let workURL):
            return try await ao3Changes(follow, workURL: workURL, deep: false)
        case .royalRoad(let fictionURL):
            guard case .page(let index) = try await fetcher.load(fictionURL),
                WebStorySourceTrust.royalRoadFictionID(index.url) == WebStorySourceTrust.royalRoadFictionID(fictionURL)
            else { throw WebStoryUpdateRejection.untrustedChapter }
            let additions = try WebStoryChapterReconciler.newChapters(saved: saved, remote: index.chapters, isTrusted: trusted)
            mutate(follow.id) { $0.recordPublicationDates(index.chapters.compactMap(\.publicationTime)) }
            return (additions, [:])
        case .forum(let thread, let pageSize):
            let start = pageSize.map { WebForumThreadmarkWalk.firstUpdatePage(savedCount: saved.count, pageSize: $0) } ?? 1
            let walk = try await fetcher.walkThreadmarks(WebForumThreadmarkWalk(thread: thread, startPage: start, pageSize: pageSize))
            if pageSize == nil, let learned = walk.pageSize {
                mutate(follow.id) { $0.source = .forum(thread, pageSize: learned) }
            }
            let additions = try WebStoryChapterReconciler.newChapters(
                saved: saved, remoteTail: walk.chapters(), offset: walk.skippedCount, isTrusted: trusted
            )
            let pages = Dictionary(uniqueKeysWithValues: walk.posts.map { post in
                let page = walk.page(for: post)
                return (page.chapter.id, page)
            })
            return (additions, pages)
        case .feed:
            return ([], [:])
        }
    }

    private func ao3Changes(
        _ follow: WebStoryFollow, workURL: URL, deep: Bool
    ) async throws -> ([WebStoryChapter], [String: WebStoryPage]) {
        guard let source = AO3Source(url: workURL), source.workURL == workURL, let book = follow.book else {
            throw WebStoryUpdateRejection.untrustedChapter
        }
        let saved = book.manifest.chapters.filter { !$0.isLocal }
        let indexData = try await fetcher.ao3Document(source.indexURL)
        let index = try source.index(indexData)
        let standalone = follow.ao3StandaloneChapter ?? (saved.first?.sourceID == workURL.absoluteString ? index.first?.url : nil)
        let chapters = index.map { chapter in
            chapter.url == standalone
                ? WebStoryChapter(title: chapter.title, url: workURL, publicationTime: chapter.publicationTime)
                : chapter
        }
        let needed: [WebStoryChapter]
        if deep {
            needed = chapters
        } else {
            needed = try WebStoryChapterReconciler.newChapters(
                saved: saved.map(\.sourceID), remote: chapters,
                isTrusted: { WebStorySourceTrust.isTrusted($0, for: follow.source) }
            )
            guard zip(saved, chapters).allSatisfy({ $0.title == $1.title }) else { throw AO3Source.Failure.changed }
        }
        mutate(follow.id) {
            $0.ao3StandaloneChapter = standalone
            $0.recordPublicationDates(index.compactMap(\.publicationTime))
        }
        guard !needed.isEmpty else { return ([], [:]) }
        let single = !deep && needed.count == 1 && chapters.count > 1 ? saved.count : nil
        try await Task.sleep(for: WebStoryImportService.chapterDelay)
        let data = try await fetcher.ao3Document(single.map { index[$0].url } ?? workURL)
        let content = try source.content(data, index: index, single: single, standaloneChapter: standalone)
        guard needed.allSatisfy({ content.pages[$0.id] != nil }) else { throw AO3Source.Failure.changed }
        return (needed, content.pages)
    }

    private func append(_ chapters: [WebStoryChapter], to id: UUID, cachedPages: [String: WebStoryPage]) async throws {
        guard let follow = record(id), let book = follow.book else { throw WebStoryRevisionError.invalidLocalFile }
        try await serialized(bookID: book.bookID) { [self] in
            var pages: [WebStoryPage] = []
            for (offset, chapter) in chapters.enumerated() {
                try Task.checkCancellation()
                activity[id] = .updating(completed: offset, total: chapters.count)
                if let cached = cachedPages[chapter.id] {
                    guard !cached.html.isEmpty else { throw WebStoryImportError.accessRequired }
                    pages.append(cached)
                } else {
                    let page = try await fetcher.chapterPage(chapter, isFirst: offset == 0)
                    guard WebStorySourceTrust.isTrusted(page.url, for: follow.source) else {
                        throw WebStoryUpdateRejection.untrustedChapter
                    }
                    pages.append(page)
                }
            }
            try await commit(pages, to: id)
        }
        mutate(id) { $0.pending = [] }
    }

    func appendPending(_ items: [WebStoryFollowItem], to id: UUID) async {
        guard activity[id] == nil, let follow = record(id), follow.source.isFeed, !items.isEmpty,
            items.allSatisfy({ follow.pending.contains($0) }) else { return }
        activity[id] = .updating(completed: 0, total: items.count)
        defer { activity[id] = nil }
        do {
            let pages = try await feedPages(items, follow: id)
            if follow.book == nil {
                try await createFeedBook(pages, for: id)
            } else if let bookID = follow.book?.bookID {
                try await serialized(bookID: bookID) { [self] in try await commit(pages, to: id) }
            }
            let added = Set(items.map(\.sourceID))
            mutate(id) { follow in
                follow.pending.removeAll { added.contains($0.sourceID) }
            }
            statusMessages[id] = "Added \(items.count) post\(items.count == 1 ? "" : "s") to the book."
        } catch {
            statusMessages[id] = Self.message(for: error)
        }
    }

    func saveSeparately(_ item: WebStoryFollowItem, from id: UUID) async {
        guard activity[id] == nil, record(id) != nil else { return }
        activity[id] = .updating(completed: 0, total: 1)
        defer { activity[id] = nil }
        do {
            let pages = try await feedPages([item], follow: id)
            let staging = try await stage(pages, metadata: WebStoryEPUBMetadata(
                title: item.title, author: nil, sourceURL: item.url, description: "", language: pages[0].language
            ), identifier: "urn:uuid:\(UUID().uuidString)")
            defer { staging.remove() }
            guard try await importBook(staging.url) != nil else { throw WebStoryImportError.unreadablePage }
            mutate(id) { $0.pending.removeAll { $0.sourceID == item.sourceID } }
            statusMessages[id] = "Saved “\(item.title)” to your library."
        } catch {
            statusMessages[id] = Self.message(for: error)
        }
    }

    func dismissPending(_ items: [WebStoryFollowItem], from id: UUID) {
        let dismissed = Set(items.map(\.sourceID))
        mutate(id) { $0.pending.removeAll { dismissed.contains($0.sourceID) } }
    }

    private func feedPages(_ items: [WebStoryFollowItem], follow id: UUID) async throws -> [WebStoryPage] {
        var pages: [WebStoryPage] = []
        for (offset, item) in items.enumerated() {
            try Task.checkCancellation()
            guard WebStorySourceTrust.isWebLink(item.url) else { throw WebStoryUpdateRejection.untrustedChapter }
            activity[id] = .updating(completed: offset, total: items.count)
            var page: WebStoryPage?
            if let html = item.contentHTML {
                page = try? await fetcher.render(html: "<article>\(html)</article>", baseURL: item.url)
            }
            if page?.html.isEmpty != false {
                if offset > 0 { try await Task.sleep(for: WebStoryImportService.chapterDelay) }
                guard case .page(let loaded) = try await fetcher.load(item.url), !loaded.html.isEmpty else {
                    throw WebStoryImportError.accessRequired
                }
                page = loaded
            }
            guard let page else { throw WebStoryImportError.unreadablePage }
            pages.append(WebStoryPage(
                url: item.url, title: item.title, storyTitle: page.storyTitle, author: page.author, siteName: page.siteName,
                language: page.language, excerpt: page.excerpt, html: page.html, wordCount: page.wordCount, storyURL: nil, chapters: []
            ))
        }
        return pages
    }

    private func createFeedBook(_ pages: [WebStoryPage], for id: UUID) async throws {
        guard let follow = record(id) else { return }
        let staging = try await stage(pages, metadata: metadata(for: follow, language: pages.first?.language ?? "en"), identifier: "urn:uuid:\(UUID().uuidString)")
        defer { staging.remove() }
        guard let manifest = staging.manifest, let imported = try await importBook(staging.url), let path = imported.filePath else {
            throw WebStoryImportError.unreadablePage
        }
        let book = try committer.adopt(fileAt: URL(fileURLWithPath: path), manifest: manifest)
        let date = now()
        mutate(id) { follow in
            follow.book = book
            follow.addUnread(book.manifest.chapters.map(\.href))
            follow.updatedAt = date
        }
    }

    private func commit(_ pages: [WebStoryPage], to id: UUID) async throws {
        try await commit(to: id) { builder in
            for page in pages { try await builder.append(page: page) }
        }
    }

    private func commit(
        to id: UUID, local: Bool = false, saveImages: Bool = false, appending: (WebStoryEPUBBuilder) async throws -> Void
    ) async throws {
        guard let follow = record(id), let book = follow.book else { throw WebStoryRevisionError.invalidLocalFile }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("WebRevision-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let builder = try await WebStoryEPUBBuilder(
            directory: directory, metadata: metadata(for: follow, language: book.manifest.language),
            identifier: book.manifest.identifier, saveImages: saveImages
        )
        try await builder.carry(from: try committer.revisionIDs.fileURL(forRelativePath: book.relativePath), manifest: book.manifest)
        try await appending(builder)
        let staged = try await builder.finish()
        let added = builder.manifest.chapters.dropFirst(book.manifest.chapters.count).map(\.href)
        let date = now()
        do {
            _ = try await committer.commit(staged, manifest: builder.manifest, onto: book, backup: local ? follow : nil) { updated in
                try await finalize(id, updated) { follow in
                    if !local { follow.addUnread(added) }
                    follow.updatedAt = date
                }
            }
        } catch {
            if !committer.isReaderOpen() { _ = try? await refreshLibrary() }
            throw error
        }
    }

    private func finalize(_ id: UUID, _ updated: WebStoryFollowBook, _ change: (inout WebStoryFollow) -> Void) async throws {
        guard try await refreshLibrary().contains(updated.bookID),
              let index = follows.firstIndex(where: { $0.id == id })
        else { throw WebStoryRevisionError.libraryRejectedRevision }
        guard !committer.isReaderOpen() else { throw WebStoryRevisionError.readerOpen }
        var locations: StoryLocationMap?
        if let previous = follows[index].book?.manifest, !updated.manifest.chapters.starts(with: previous.chapters) {
            let existing = Dictionary(uniqueKeysWithValues: previous.chapters.map { ($0.href, $0.sha256) })
            let url = try committer.revisionIDs.fileURL(forRelativePath: updated.relativePath)
            let epub = try await EpubArchive(url: url)
            var texts: [String: String] = [:]
            for chapter in updated.manifest.chapters where existing[chapter.href] != nil && existing[chapter.href] != chapter.sha256 {
                let data = try await EpubArchive.entryData(chapter.href, from: epub.archive)
                texts[chapter.href] = WebStoryAnchorResolver.plainText(data)
            }
            locations = StoryLocationMap(chapters: updated.manifest.chapters, replacements: texts,
                                         reordered: previous.chapters.map(\.href) != updated.manifest.chapters.map(\.href))
        }
        guard !committer.isReaderOpen(), let currentIndex = follows.firstIndex(where: { $0.id == id }) else {
            throw WebStoryRevisionError.libraryRejectedRevision
        }
        var next = follows
        next[currentIndex].book = updated
        change(&next[currentIndex])
        try store.save(next)
        do {
            if let locations { try readerMarks(updated.bookID)?.apply(locations) }
        } catch {
            try store.save(follows)
            throw error
        }
        follows = next
    }

    func appendLocalChapters(_ draft: TextBookDraft, to id: UUID) async throws {
        let chapters = draft.includedChapters
        guard activity[id] == nil, let book = record(id)?.book, !chapters.isEmpty else { throw WebStoryRevisionError.invalidLocalFile }
        activity[id] = .updating(completed: 0, total: chapters.count)
        defer { activity[id] = nil }
        try await serialized(bookID: book.bookID) { [self] in
            try await commit(to: id, local: true, saveImages: draft.saveImages) { builder in
                for chapter in chapters {
                    try Task.checkCancellation()
                    let title = chapter.title.trimmingCharacters(in: .whitespacesAndNewlines)
                    try await builder.append(
                        localTitle: title.isEmpty ? "Chapter \(builder.chapters.count + 1)" : title,
                        bodyXHTML: draft.xhtml(for: chapter)
                    )
                }
            }
        }
    }

    func previewRevision(_ id: UUID) async -> WebStoryRevisionPreview? {
        guard activity[id] == nil, let follow = record(id), !follow.source.isFeed, let book = follow.book else { return nil }
        activity[id] = .checking
        defer { activity[id] = nil }
        do {
            guard !committer.isReaderOpen() else { throw WebStoryRevisionError.readerOpen }
            let (remote, cached) = try await deepDiscover(follow)
            var preview: WebStoryRevisionPreview?
            try await serialized(bookID: book.bookID) { [self] in
                let draft = try await deepDraft(id, book: book, remote: remote, cachedPages: cached)
                draft.discard()
                preview = WebStoryRevisionPreview(
                    followID: id, book: book, plan: draft.plan, remote: remote,
                    pages: draft.pages, oldData: draft.oldData, newData: draft.newData
                )
            }
            guard let preview else { return nil }
            if !preview.hasChanges {
                mutate(id) { $0.revisionSummary = preview.summary }
                recordSuccess(id, message: preview.summary)
                return nil
            }
            statusMessages[id] = "Edits found. Review them before applying."
            return preview
        } catch {
            recordFailure(id, error: error)
            return nil
        }
    }

    func applyRevision(_ preview: WebStoryRevisionPreview) async {
        let id = preview.followID
        guard activity[id] == nil else { return }
        activity[id] = .updating(completed: 0, total: preview.remote.count)
        defer { activity[id] = nil }
        do {
            guard let book = record(id)?.book, book.revisionSHA256 == preview.baseRevision,
                  book.manifest.chapters == preview.baseChapters
            else { throw WebStoryRevisionPreviewError.stale }
            guard !committer.isReaderOpen() else { throw WebStoryRevisionError.readerOpen }
            try await serialized(bookID: book.bookID) { [self] in
                try await deepRevise(id, preview: preview)
            }
            recordSuccess(id, message: record(id)?.revisionSummary ?? "Up to date.")
        } catch {
            recordFailure(id, error: error)
        }
    }

    func validateTextRestore(bookID: String, chapters: [WebStoryEPUBChapter]) throws {
        for anchor in try readerMarks(bookID)?.anchors ?? [] {
            guard let href = anchor.href, chapters.contains(where: { WebStoryEPUBChapter.matches(href, $0.href) })
            else { throw StoryLocationError.missing }
        }
    }

    @discardableResult
    func restoreBackup(_ id: UUID) async -> Bool {
        guard activity[id] == nil, let book = record(id)?.book, committer.hasBackup(for: id) else { return false }
        activity[id] = .checking
        defer { activity[id] = nil }
        do {
            let date = now()
            try await serialized(bookID: book.bookID) { [self] in
                _ = try await committer.restore(id, current: book) { restored in
                    try await finalize(id, restored) { follow in
                        follow.addUnread([])
                        follow.revisionSummary = "Restored the previous version."
                        follow.updatedAt = date
                    }
                }
            }
            statusMessages[id] = record(id)?.revisionSummary
            return true
        } catch {
            if !committer.isReaderOpen() { _ = try? await refreshLibrary() }
            statusMessages[id] = Self.message(for: error)
            return false
        }
    }

    private func deepDiscover(_ follow: WebStoryFollow) async throws -> ([WebStoryChapter], [String: WebStoryPage]) {
        let trusted: (URL) -> Bool = { WebStorySourceTrust.isTrusted($0, for: follow.source) }
        let chapters: [WebStoryChapter]
        var pages: [String: WebStoryPage] = [:]
        switch follow.source {
        case .ao3(let workURL):
            return try await ao3Changes(follow, workURL: workURL, deep: true)
        case .royalRoad(let fictionURL):
            guard case .page(let index) = try await fetcher.load(fictionURL),
                WebStorySourceTrust.royalRoadFictionID(index.url) == WebStorySourceTrust.royalRoadFictionID(fictionURL)
            else { throw WebStoryUpdateRejection.untrustedChapter }
            chapters = index.chapters
            mutate(follow.id) { $0.recordPublicationDates(index.chapters.compactMap(\.publicationTime)) }
        case .forum(let thread, let pageSize):
            let walk = try await fetcher.walkThreadmarks(WebForumThreadmarkWalk(thread: thread, startPage: 1, pageSize: pageSize))
            guard walk.skippedCount == 0 else { throw WebStoryUpdateRejection.missingChapters(walk.skippedCount) }
            chapters = walk.chapters()
            for post in walk.posts {
                let page = walk.page(for: post)
                pages[page.chapter.id] = page
            }
        case .feed:
            throw WebStoryRevisionError.invalidLocalFile
        }
        guard chapters.allSatisfy({ trusted($0.url) }) else { throw WebStoryUpdateRejection.untrustedChapter }
        return (chapters, pages)
    }

    private struct DeepDraft {
        let directory: URL
        let builder: WebStoryEPUBBuilder
        let oldData: [String: Data]
        let newData: [String: Data]
        let pages: [String: WebStoryPage]
        let plan: WebStoryDeepRevisionPlan

        func discard() {
            try? FileManager.default.removeItem(at: directory)
        }
    }

    private func deepDraft(
        _ id: UUID, book: WebStoryFollowBook, remote: [WebStoryChapter], cachedPages: [String: WebStoryPage]
    ) async throws -> DeepDraft {
        guard let follow = record(id) else { throw WebStoryRevisionError.invalidLocalFile }
        guard remote.count <= WebStoryDeepRevisionPlanner.maxChapters else { throw WebStoryUpdateRejection.tooManyNewChapters }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("WebRevision-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        do {
            let builder = try await WebStoryEPUBBuilder(
                directory: directory, metadata: metadata(for: follow, language: book.manifest.language), identifier: book.manifest.identifier
            )
            let oldData = try await builder.carryResources(
                from: try committer.revisionIDs.fileURL(forRelativePath: book.relativePath), manifest: book.manifest
            )
            var pages: [String: WebStoryPage] = [:]
            var newData: [String: Data] = [:]
            for (offset, chapter) in remote.enumerated() {
                try Task.checkCancellation()
                activity[id] = .updating(completed: offset, total: remote.count)
                let page: WebStoryPage
                if let cached = cachedPages[chapter.id] {
                    page = cached
                } else {
                    page = try await fetcher.chapterPage(chapter, isFirst: offset == 0)
                    guard WebStorySourceTrust.isTrusted(page.url, for: follow.source) else { throw WebStoryUpdateRejection.untrustedChapter }
                }
                guard page.chapter.id == chapter.id else { throw WebStoryUpdateRejection.untrustedChapter }
                guard !page.html.isEmpty else { throw WebStoryImportError.accessRequired }
                pages[chapter.id] = page
                newData[chapter.id] = builder.chapterData(for: page)
            }
            let plan = try WebStoryDeepRevisionPlanner.plan(
                saved: book.manifest.chapters, remote: remote.map(\.id), oldData: oldData, newData: newData,
                anchors: try readerMarks(book.bookID)?.anchors
            )
            return DeepDraft(directory: directory, builder: builder, oldData: oldData, newData: newData, pages: pages, plan: plan)
        } catch {
            try? FileManager.default.removeItem(at: directory)
            throw error
        }
    }

    private func deepRevise(_ id: UUID, preview: WebStoryRevisionPreview) async throws {
        guard let follow = record(id), let book = follow.book, book.revisionSHA256 == preview.baseRevision,
              book.manifest.chapters == preview.baseChapters
        else { throw WebStoryRevisionPreviewError.stale }
        // Re-plan against the current file and reader marks so a preview never applies over newer notes or highlights.
        let draft = try await deepDraft(id, book: book, remote: preview.remote, cachedPages: preview.pages)
        defer { draft.discard() }
        guard draft.plan == preview.plan else { throw WebStoryRevisionPreviewError.stale }
        let builder = draft.builder, plan = draft.plan, oldData = draft.oldData, newData = draft.newData, pages = draft.pages
        let summary = preview.summary
        let date = now()

        let saved = Dictionary(uniqueKeysWithValues: book.manifest.chapters.map { ($0.sourceID, $0) })
        for step in plan.steps {
            switch step.action {
            case .keep, .protect:
                guard let chapter = saved[step.sourceID], let data = oldData[step.sourceID] else { throw WebStoryRevisionError.invalidRevision("plan") }
                try await builder.write(chapter, data: data)
            case .replace:
                guard let old = saved[step.sourceID], let page = pages[step.sourceID], let data = newData[step.sourceID] else {
                    throw WebStoryRevisionError.invalidRevision("plan")
                }
                try await builder.write(
                    WebStoryEPUBChapter(sourceID: old.sourceID, title: page.title, url: page.url, path: old.path, sha256: ""), data: data
                )
            case .insert:
                guard let page = pages[step.sourceID] else { throw WebStoryRevisionError.invalidRevision("plan") }
                try await builder.append(page: page)
            }
        }
        let staged = try await builder.finish()
        let manifest = builder.manifest
        let changed = Set(plan.sourceIDs(.insert))
        let unread = manifest.chapters.filter { changed.contains($0.sourceID) }.map(\.href)
        do {
            _ = try await committer.commitDeep(staged, manifest: manifest, onto: book, backup: follow) { updated in
                try await finalize(id, updated) { follow in
                    follow.addUnread(unread)
                    follow.revisionSummary = summary
                    follow.updatedAt = date
                }
            }
        } catch {
            if !committer.isReaderOpen() { _ = try? await refreshLibrary() }
            throw error
        }
        let previous = plan.sourceIDs(.replace).compactMap { sourceID -> WebStoryChapterHistory.Entry? in
            guard let chapter = saved[sourceID], let data = oldData[sourceID] else { return nil }
            return WebStoryChapterHistory.Entry(sourceID: sourceID, title: chapter.title, text: WebStoryAnchorResolver.plainText(data))
        }
        do {
            try history.record(previous, for: id, at: date)
        } catch {
            AppLogger.library.error("Couldn't save web story chapter history: \(error.localizedDescription)")
        }
    }

    private func stage(_ pages: [WebStoryPage], metadata: WebStoryEPUBMetadata, identifier: String) async throws -> WebStoryStaging {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("WebImport-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        do {
            let builder = try await WebStoryEPUBBuilder(directory: directory, metadata: metadata, identifier: identifier)
            for page in pages { try await builder.append(page: page) }
            return WebStoryStaging(url: try await builder.finish(), directory: directory, manifest: builder.manifest)
        } catch {
            try? FileManager.default.removeItem(at: directory)
            throw error
        }
    }

    private var fetcher: WebStoryImportService {
        if let fetcherStorage { return fetcherStorage }
        let fetcher = WebStoryImportService(session: session)
        fetcherStorage = fetcher
        return fetcher
    }

    private func metadata(for follow: WebStoryFollow, language: String) -> WebStoryEPUBMetadata {
        WebStoryEPUBMetadata(title: follow.title, author: follow.author, sourceURL: follow.source.url, description: follow.excerpt, language: language)
    }

    private func serialized(bookID: String, _ operation: @escaping () async throws -> Void) async throws {
        var failure: (any Error)?
        await queue.enqueue(bookId: bookID, cancelWithCaller: true) {
            do { try await operation() } catch { failure = error }
        }
        if let failure { throw failure }
    }

    private func record(_ id: UUID) -> WebStoryFollow? {
        follows.first { $0.id == id }
    }

    private func mutate(_ id: UUID, _ change: (inout WebStoryFollow) -> Void) {
        guard let index = follows.firstIndex(where: { $0.id == id }) else { return }
        change(&follows[index])
        save()
    }

    private func recordSuccess(_ id: UUID, message: String) {
        let date = now()
        mutate(id) { follow in
            follow.lastCheckedAt = date
            follow.failureCount = 0
            follow.lastFailure = nil
            follow.nextCheckAt = WebStoryFollowSchedule.nextCheck(for: follow, after: date)
        }
        statusMessages[id] = message
    }

    private func recordFailure(_ id: UUID, error: any Error) {
        if error is CancellationError { return }
        let date = now()
        let message = Self.message(for: error)
        mutate(id) { follow in
            follow.lastCheckedAt = date
            if case WebStoryRevisionError.readerOpen = error {
                follow.nextCheckAt = date.addingTimeInterval(WebStoryFollowSchedule.readerOpenRetry)
            } else {
                follow.failureCount += 1
                follow.lastFailure = message
                follow.nextCheckAt = WebStoryFollowSchedule.nextCheck(after: date, failures: follow.failureCount)
            }
        }
        statusMessages[id] = message
    }

    private static func message(for error: any Error) -> String {
        (error as? LocalizedError)?.errorDescription ?? "The update couldn't be completed. Try again later."
    }

    private func save() {
        do {
            try store.save(follows)
        } catch {
            AppLogger.library.error("Couldn't save web story follows: \(error.localizedDescription)")
        }
    }
}
#endif
