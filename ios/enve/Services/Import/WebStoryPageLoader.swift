#if !os(tvOS)
import Foundation
@preconcurrency import WebKit

nonisolated enum WebStoryImportError: LocalizedError {
    case invalidURL, unreadablePage, accessRequired, loadFailed, pageTooLarge, missingChapter, downloadFailed, unsupportedFile

    var errorDescription: String? {
        switch self {
        case .invalidURL: "Enter a complete http or https link without a username or password."
        case .unreadablePage: "No readable story or article was found. Open the page, then preview it again."
        case .accessRequired: "This site needs your attention. Open the page, complete any sign-in or verification, then preview it again."
        case .loadFailed: "The page couldn't be loaded. Check the link or open it in the browser."
        case .pageTooLarge: "This page is too large to import. Try a chapter link instead."
        case .missingChapter: "A chapter is no longer available at this address. The book hasn't been added."
        case .downloadFailed: "The book couldn't be downloaded. Check the link or open it in the browser."
        case .unsupportedFile: "This link doesn't contain a supported book file."
        }
    }
}

nonisolated struct WebStoryRemoteFile: Sendable {
    let url: URL
    let filename: String
}

nonisolated enum WebStoryPageResult: Sendable {
    case page(WebStoryPage)
    case file(WebStoryRemoteFile)
    case document(Data)
}

@MainActor
final class WebStoryPageLoader: NSObject, WKNavigationDelegate {
    nonisolated static let maxDocumentBytes = 4 * 1024 * 1024

    let webView: WKWebView
    var onURLChange: ((URL?) -> Void)?
    private(set) var currentFile: WebStoryRemoteFile?

    private struct Pending {
        let id: UUID
        let navigation: WKNavigation?
        let exactURL: URL?
        let script: String?
        let continuation: CheckedContinuation<WebStoryPageResult, any Error>
    }

    private var pending: Pending?
    private var deadline: Task<Void, Never>?
    private var responseStatus: Int?
    private var response: HTTPURLResponse?
    private var cooldown: Task<Void, Error>?
    private var usedCredentials = false
    private var isRenderingMarkup = false

    override init() {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.mediaTypesRequiringUserActionForPlayback = .all
        webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 844), configuration: configuration)
        super.init()
        webView.navigationDelegate = self
    }

    func load(_ url: URL) async throws -> WebStoryPageResult {
        try await fetch(url, script: nil)
    }

    func document(at url: URL, script: String) async throws -> Data {
        guard case .document(let data) = try await fetch(url, script: script) else {
            throw WebStoryImportError.unreadablePage
        }
        return data
    }

    private func fetch(_ url: URL, script: String?) async throws -> WebStoryPageResult {
        let run = WebImportRun.current ?? WebImportRun()
        let pages = run.pages
        let eligible = pages != nil && WebStoryPageCache.eligible(url)
        if eligible, await canReusePublicPages(), let saved = await pages?.load(url, script: script) {
            try Task.checkCancellation()
            onURLChange?(url)
            return saved
        }
        let exact = url.host?.lowercased() == "archiveofourown.org" ? url : nil
        var attempt = 0
        while true {
            try Task.checkCancellation()
            do {
                let result = try await navigate(script: script, exactURL: exact) { $0.load(URLRequest(url: url)) }
                if eligible, let response, WebStoryPageCache.isPublic(response, for: url), await canReusePublicPages() {
                    await pages?.save(result, url: url, script: script)
                }
                return result
            } catch let limited as WebStoryRateLimit {
                guard let seconds = run.retrySeconds(url: url, header: limited.retryAfter, attempt: attempt) else { throw limited }
                attempt += 1
                let wait = Task { try await run.pause(seconds) }
                cooldown = wait
                try await withTaskCancellationHandler {
                    try await wait.value
                } onCancel: {
                    wait.cancel()
                }
                cooldown = nil
            }
        }
    }

    private func canReusePublicPages() async -> Bool {
        guard !usedCredentials else { return false }
        let empty: Bool = await withCheckedContinuation { continuation in
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies in
                continuation.resume(returning: cookies.isEmpty)
            }
        }
        if !empty { usedCredentials = true }
        return !usedCredentials
    }

    func render(html: String, baseURL: URL?) async throws -> WebStoryPage {
        guard html.utf8.count <= Self.maxDocumentBytes else { throw WebStoryImportError.pageTooLarge }
        isRenderingMarkup = true
        defer { isRenderingMarkup = false }
        guard case .page(let page) = try await navigate(script: nil, { $0.loadHTMLString(html, baseURL: baseURL) }) else {
            throw WebStoryImportError.unreadablePage
        }
        return page
    }

    private func navigate(script: String?, exactURL: URL? = nil, _ start: @escaping (WKWebView) -> WKNavigation?) async throws -> WebStoryPageResult {
        cancel()
        try Task.checkCancellation()
        let id = UUID()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                let navigation = start(webView)
                pending = Pending(id: id, navigation: navigation, exactURL: exactURL, script: script, continuation: continuation)
                deadline = Task { [weak self] in
                    do { try await Task.sleep(for: .seconds(35)) } catch { return }
                    self?.finish(id: id, result: .failure(WebStoryImportError.loadFailed))
                    self?.webView.stopLoading()
                }
            }
        } onCancel: {
            Task { @MainActor [weak self] in
                guard self?.pending?.id == id else { return }
                self?.cancel()
            }
        }
    }

    func snapshot() async throws -> WebStoryPage {
        let json = try await evaluate(WebStoryExtraction.script)
        guard let page = try? JSONDecoder().decode(WebStoryPage.self, from: json) else {
            throw WebStoryImportError.unreadablePage
        }
        guard !page.html.isEmpty || !page.chapters.isEmpty else { throw WebStoryImportError.accessRequired }
        return page
    }

    func evaluate(_ script: String) async throws -> Data {
        if let responseStatus, responseStatus >= 400 {
            if [401, 403, 429].contains(responseStatus) { throw WebStoryImportError.accessRequired }
            throw WebStoryImportError.loadFailed
        }
        let json: String = try await withCheckedThrowingContinuation { continuation in
            webView.callAsyncJavaScript(script, arguments: [:], in: nil, in: .defaultClient) { result in
                switch result {
                case .success(let value):
                    guard let json = value as? String else {
                        continuation.resume(throwing: WebStoryImportError.unreadablePage)
                        return
                    }
                    continuation.resume(returning: json)
                case .failure:
                    continuation.resume(throwing: WebStoryImportError.unreadablePage)
                }
            }
        }
        try Task.checkCancellation()
        guard json.utf8.count <= Self.maxDocumentBytes else { throw WebStoryImportError.pageTooLarge }
        return Data(json.utf8)
    }

    func open(_ url: URL) {
        usedCredentials = true
        cancel()
        webView.load(URLRequest(url: url))
    }

    func cancel() {
        cooldown?.cancel()
        cooldown = nil
        deadline?.cancel()
        deadline = nil
        let completion = pending?.continuation
        pending = nil
        webView.stopLoading()
        completion?.resume(throwing: CancellationError())
    }

    private func finish(id: UUID, result: Result<WebStoryPageResult, any Error>) {
        guard pending?.id == id else { return }
        let completion = pending?.continuation
        pending = nil
        deadline?.cancel()
        deadline = nil
        completion?.resume(with: result)
    }

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        currentFile = nil
        responseStatus = nil
        response = nil
        onURLChange?(webView.url)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        onURLChange?(webView.url)
        guard let pending, navigation === pending.navigation else { return }
        Task {
            do {
                if let script = pending.script {
                    finish(id: pending.id, result: .success(.document(try await evaluate(script))))
                } else {
                    finish(id: pending.id, result: .success(.page(try await snapshot())))
                }
            } catch {
                finish(id: pending.id, result: .failure(error))
            }
        }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: any Error) {
        guard let pending, navigation === pending.navigation else { return }
        finish(id: pending.id, result: .failure(WebStoryImportError.loadFailed))
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) {
        self.webView(webView, didFail: navigation, withError: error)
    }

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationAction: WKNavigationAction,
        preferences: WKWebpagePreferences
    ) async -> (WKNavigationActionPolicy, WKWebpagePreferences) {
        guard let url = navigationAction.request.url,
            url.user == nil, url.password == nil,
            let scheme = url.scheme?.lowercased(), ["http", "https", "about"].contains(scheme)
        else { return (.cancel, preferences) }
        if navigationAction.targetFrame?.isMainFrame == true, let pending, let exact = pending.exactURL, url != exact {
            finish(id: pending.id, result: .failure(WebStoryImportError.accessRequired))
            return (.cancel, preferences)
        }
        if navigationAction.request.value(forHTTPHeaderField: "Cookie") != nil ||
            navigationAction.request.value(forHTTPHeaderField: "Authorization") != nil {
            usedCredentials = true
        }
        if isRenderingMarkup {
            guard navigationAction.targetFrame?.isMainFrame == true, navigationAction.navigationType == .other else { return (.cancel, preferences) }
            preferences.allowsContentJavaScript = false
        }
        return (.allow, preferences)
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigationResponse: WKNavigationResponse) async -> WKNavigationResponsePolicy {
        guard navigationResponse.isForMainFrame else { return .allow }
        let response = navigationResponse.response
        responseStatus = (response as? HTTPURLResponse)?.statusCode
        guard let url = response.url else { return .cancel }
        if let pending, let exact = pending.exactURL, url != exact {
            finish(id: pending.id, result: .failure(WebStoryImportError.accessRequired))
            return .cancel
        }
        self.response = response as? HTTPURLResponse
        onURLChange?(url)
        if let response = response as? HTTPURLResponse, response.statusCode == 429, let pending {
            let limit = WebStoryRateLimit(retryAfter: response.value(forHTTPHeaderField: "Retry-After"))
            finish(id: pending.id, result: .failure(limit))
            return .cancel
        }
        if let response = response as? HTTPURLResponse, response.statusCode == 404 || response.statusCode == 410 {
            if let pending { finish(id: pending.id, result: .failure(WebStoryImportError.missingChapter)) }
            return .cancel
        }
        let type = response.mimeType?.lowercased() ?? ""
        if type.contains("html") || type == "text/plain" || type.isEmpty { return .allow }
        var filename = response.suggestedFilename ?? url.lastPathComponent
        if (filename as NSString).pathExtension.isEmpty,
            let format = EbookFormat.allCases.first(where: { $0.mimeType == type }) {
            filename += ".\(format.rawValue)"
        }
        let file = WebStoryRemoteFile(url: url, filename: filename)
        currentFile = file
        if let pending { finish(id: pending.id, result: .success(.file(file))) }
        return .cancel
    }
}
#endif
