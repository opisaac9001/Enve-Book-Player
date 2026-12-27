#if !os(tvOS)
import Foundation
import Observation
@preconcurrency import WebKit

nonisolated struct WebStoryImportProgress: Sendable {
    let completedChapters: Int
    let totalChapters: Int
    let chapterTitle: String

    var fraction: Double { Double(completedChapters) / Double(max(1, totalChapters)) }
}

nonisolated struct WebStoryStaging: Sendable {
    let url: URL
    let directory: URL
    var manifest: WebStoryEPUBManifest? = nil

    func remove() { try? FileManager.default.removeItem(at: directory) }
}

@MainActor
@Observable
final class WebStoryImportService {
    static let chapterDelay: Duration = .milliseconds(800)

    private let loader: WebStoryPageLoader
    private let session: URLSession
    private var pages: [String: WebStoryPage] = [:]
    private var remoteFile: WebStoryRemoteFile?
    private(set) var progress: WebStoryImportProgress?
    private(set) var currentURL: URL?

    var webView: WKWebView { loader.webView }

    init(loader: WebStoryPageLoader = WebStoryPageLoader(), session: URLSession? = nil) {
        self.loader = loader
        self.session = session ?? Self.makeSession()
        loader.onURLChange = { [weak self] url in self?.currentURL = url }
    }

    static func makeSession() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.timeoutIntervalForRequest = 45
        configuration.timeoutIntervalForResource = 1800
        return URLSession(configuration: configuration)
    }

    static func validatedURL(from text: String) throws -> URL {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: text),
            let scheme = url.scheme?.lowercased(), ["http", "https"].contains(scheme),
            let host = url.host, !host.isEmpty, url.user == nil, url.password == nil
        else { throw WebStoryImportError.invalidURL }
        return url
    }

    func preview(url: URL) async throws -> WebStoryPreview {
        _ = try Self.validatedURL(from: url.absoluteString)
        pages.removeAll()
        remoteFile = nil
        if let source = AO3Source(url: url) {
            let content = try await source.content(ao3Document(source.workURL))
            pages = content.pages
            return content.preview
        }
        if Self.supportsFile(url.lastPathComponent) {
            return try filePreview(WebStoryRemoteFile(url: url, filename: url.lastPathComponent))
        }
        if let thread = WebForumThread(url: url) {
            return try await forumPreview(thread)
        }
        switch try await loader.load(url) {
        case .page(let page): return try await preview(page: page)
        case .file(let file): return try filePreview(file)
        case .document: throw WebStoryImportError.unreadablePage
        }
    }

    func ao3Document(_ url: URL) async throws -> Data {
        let isolated = WebStoryPageLoader()
        do {
            return try await isolated.document(at: url, script: AO3Source.script)
        } catch WebStoryImportError.accessRequired {
            throw AO3Source.Failure.restricted
        }
    }

    private func forumPreview(_ thread: WebForumThread) async throws -> WebStoryPreview {
        defer { progress = nil }
        let walk = try await walkThreadmarks(WebForumThreadmarkWalk(thread: thread)) { page, count in
            progress = WebStoryImportProgress(completedChapters: page, totalChapters: count, chapterTitle: thread.siteName)
        }
        for post in walk.posts {
            let page = walk.page(for: post)
            guard !page.html.isEmpty else { throw WebStoryImportError.accessRequired }
            pages[page.chapter.id] = page
        }
        let chapters = walk.chapters()
        return WebStoryPreview(
            title: walk.title, author: walk.author, siteName: thread.siteName, sourceURL: thread.threadURL,
            excerpt: "", wordCount: walk.posts.reduce(0) { $0 + $1.wordCount }, chapters: chapters, currentChapterIndex: 0,
            isStoryIndex: true, isDirectFile: false, followSource: .forum(thread, pageSize: walk.pageSize)
        )
    }

    func walkThreadmarks(
        _ start: WebForumThreadmarkWalk,
        onPage: (Int, Int) -> Void = { _, _ in }
    ) async throws -> WebForumThreadmarkWalk {
        var walk = start
        var next: Int? = start.startPage
        while let page = next {
            try Task.checkCancellation()
            if page > start.startPage { try await Task.sleep(for: Self.chapterDelay) }
            let data = try await loader.document(at: walk.thread.readerURL(page: page), script: WebForumThreadmarkWalk.script)
            guard let reader = try? JSONDecoder().decode(WebForumReaderPage.self, from: data) else { throw WebStoryImportError.unreadablePage }
            next = try walk.accept(reader, requested: page)
            onPage(page, reader.pageCount)
        }
        return walk
    }

    func render(html: String, baseURL: URL?) async throws -> WebStoryPage {
        try await loader.render(html: html, baseURL: baseURL)
    }

    func load(_ url: URL) async throws -> WebStoryPageResult {
        try await loader.load(url)
    }

    func previewCurrentPage() async throws -> WebStoryPreview {
        if let url = loader.webView.url, AO3Source(url: url) != nil { return try await preview(url: url) }
        if let file = loader.currentFile { return try filePreview(file) }
        return try await preview(page: loader.snapshot())
    }

    private func filePreview(_ file: WebStoryRemoteFile) throws -> WebStoryPreview {
        guard Self.supportsFile(file.filename) else { throw WebStoryImportError.unsupportedFile }
        remoteFile = file
        let name = (file.filename as NSString).lastPathComponent
        let title = (name as NSString).deletingPathExtension
        return WebStoryPreview(
            title: title, author: nil, siteName: file.url.host ?? "", sourceURL: file.url,
            excerpt: "Save this book to your library for reading and listening.", wordCount: 0,
            chapters: [WebStoryChapter(title: title, url: file.url)], currentChapterIndex: 0,
            isStoryIndex: false, isDirectFile: true
        )
    }

    private static func supportsFile(_ filename: String) -> Bool {
        let extensionName = (filename as NSString).pathExtension.lowercased()
        return extensionName != "imagefolder" &&
            (EbookFormat.allExtensions.contains(extensionName) || EbookFormat.mobiExtensions.contains(extensionName))
    }

    private func preview(page: WebStoryPage) async throws -> WebStoryPreview {
        _ = try Self.validatedURL(from: page.url.absoluteString)
        if AO3Source(url: page.url) != nil { return try await preview(url: page.url) }
        pages[page.chapter.id] = page
        var index = page
        if page.chapters.isEmpty, let storyURL = page.storyURL, storyURL != page.url {
            do {
                if case .page(let story) = try await loader.load(storyURL),
                    story.url.host == page.url.host, story.url.scheme == page.url.scheme, story.url.port == page.url.port {
                    index = story
                }
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                try Task.checkCancellation()
            }
        }
        let chapters = index.chapters.isEmpty ? [page.chapter] : index.chapters
        let current = chapters.firstIndex { $0.id == page.chapter.id } ?? 0
        let isIndex = !page.chapters.isEmpty && !page.url.path.contains("/chapter/")
        guard isIndex || !page.html.isEmpty else { throw WebStoryImportError.unreadablePage }
        let fictionURL = index.chapters.isEmpty ? nil : index.url
        let followSource = fictionURL.flatMap { url -> WebStoryFollowSource? in
            guard let fictionID = WebStorySourceTrust.royalRoadFictionID(url),
                chapters.allSatisfy({ WebStorySourceTrust.isRoyalRoadChapter($0.url, fictionID: fictionID) })
            else { return nil }
            return .royalRoad(fictionURL: url)
        }
        let coverURL = (index.coverURL ?? page.coverURL).flatMap { url in
            followSource == nil || WebStorySourceTrust.isRoyalRoadCover(url) ? url : nil
        }
        return WebStoryPreview(
            title: index.chapters.isEmpty ? (page.storyTitle.isEmpty ? page.title : page.storyTitle) : index.storyTitle,
            author: page.author ?? index.author, siteName: page.siteName, sourceURL: page.storyURL ?? page.url,
            excerpt: page.excerpt, wordCount: page.wordCount, chapters: chapters,
            currentChapterIndex: current, isStoryIndex: isIndex, isDirectFile: false,
            coverURL: coverURL.flatMap { WebStorySourceTrust.isWebLink($0) ? $0 : nil }, followSource: followSource
        )
    }

    func coverData(from url: URL?) async -> Data? {
        guard let url else { return nil }
        return try? await WebBoundedDownload.data(from: url, session: session, maxBytes: WebStoryEPUBBuilder.maxCoverBytes, accept: "image/*").0
    }

    func stage(preview: WebStoryPreview, chapters: Range<Int>, saveImages: Bool = false) async throws -> WebStoryStaging {
        guard !chapters.isEmpty, chapters.lowerBound >= 0, chapters.upperBound <= preview.chapters.count else {
            throw WebStoryImportError.missingChapter
        }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("WebImport-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { progress = nil }
        do {
            if preview.isDirectFile {
                guard let file = remoteFile else { throw WebStoryImportError.downloadFailed }
                progress = WebStoryImportProgress(completedChapters: 0, totalChapters: 1, chapterTitle: preview.title)
                let (temporary, response) = try await session.download(from: file.url)
                defer { try? FileManager.default.removeItem(at: temporary) }
                guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode),
                    !(response.mimeType?.lowercased().contains("html") ?? false)
                else { throw WebStoryImportError.downloadFailed }
                try Task.checkCancellation()
                try ImportLimits.validateImportedMediaFile(temporary)
                let url = directory.appendingPathComponent((file.filename as NSString).lastPathComponent)
                try FileManager.default.moveItem(at: temporary, to: url)
                progress = WebStoryImportProgress(completedChapters: 1, totalChapters: 1, chapterTitle: preview.title)
                return WebStoryStaging(url: url, directory: directory)
            }
            let builder = try await WebStoryEPUBBuilder(directory: directory, preview: preview, saveImages: saveImages)
            if let cover = await coverData(from: preview.coverURL) {
                try await builder.setCover(imageData: cover)
            }
            for (completed, index) in chapters.enumerated() {
                try Task.checkCancellation()
                let chapter = preview.chapters[index]
                progress = WebStoryImportProgress(completedChapters: completed, totalChapters: chapters.count, chapterTitle: chapter.title)
                let page = try await chapterPage(chapter, isFirst: completed == 0)
                try await builder.append(page: page)
                progress = WebStoryImportProgress(completedChapters: completed + 1, totalChapters: chapters.count, chapterTitle: chapter.title)
            }
            try Task.checkCancellation()
            return WebStoryStaging(url: try await builder.finish(), directory: directory, manifest: builder.manifest)
        } catch {
            try? FileManager.default.removeItem(at: directory)
            throw error
        }
    }

    func chapterPage(_ chapter: WebStoryChapter, isFirst: Bool) async throws -> WebStoryPage {
        if let cached = pages[chapter.id] {
            guard !cached.html.isEmpty else { throw WebStoryImportError.accessRequired }
            return cached
        }
        if AO3Source(url: chapter.url) != nil { throw WebStoryImportError.missingChapter }
        if !isFirst { try await Task.sleep(for: Self.chapterDelay) }
        guard case .page(let loaded) = try await loader.load(chapter.url), loaded.chapter.id == chapter.id else {
            throw WebStoryImportError.missingChapter
        }
        guard !loaded.html.isEmpty else { throw WebStoryImportError.accessRequired }
        return loaded
    }

    func openInBrowser(_ url: URL) { loader.open(url) }
    func cancel() { loader.cancel() }
}
#endif
