#if !os(tvOS)
import Foundation

nonisolated struct WebForumThread: Codable, Hashable, Sendable {
    static let hosts: [String: String] = [
        "forums.spacebattles.com": "SpaceBattles",
        "forums.sufficientvelocity.com": "Sufficient Velocity",
    ]
    static let maxPages = 500

    let host: String
    let slug: String
    let threadID: String
    let category: Int

    var siteName: String { Self.hosts[host] ?? host }
    var threadURL: URL { URL(string: "https://\(host)/threads/\(slug)/")! }

    init?(url: URL) {
        guard url.scheme?.lowercased() == "https", url.user == nil, url.password == nil, url.port == nil,
            let host = url.host?.lowercased(), Self.hosts[host] != nil
        else { return nil }
        let parts = url.path.split(separator: "/", omittingEmptySubsequences: true).map(String.init)
        guard parts.count >= 2, parts[0] == "threads",
            let slugMatch = parts[1].wholeMatch(of: /[\p{L}\p{N}][\p{L}\p{M}\p{N}._-]{0,200}\.(\d{1,12})/)
        else { return nil }
        self.host = host
        slug = parts[1]
        threadID = String(slugMatch.1)
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let requested = query.first { $0.name == "threadmark_category" || $0.name == "category_id" }?.value
        category = requested.flatMap(Int.init).flatMap { (1...999).contains($0) ? $0 : nil } ?? 1
    }

    func readerURL(page: Int) -> URL {
        var components = URLComponents()
        components.scheme = "https"
        components.host = host
        components.path = page == 1 ? "/threads/\(slug)/reader/" : "/threads/\(slug)/reader/page-\(page)"
        if category != 1 { components.queryItems = [URLQueryItem(name: "threadmark_category", value: String(category))] }
        return components.url!
    }

    func postURL(_ postID: String) -> URL {
        URL(string: "https://\(host)/posts/\(postID)/")!
    }

    func readerPage(of url: URL) -> Int? {
        guard url.scheme?.lowercased() == "https", url.host?.lowercased() == host, url.user == nil, url.password == nil else { return nil }
        let parts = url.path.split(separator: "/", omittingEmptySubsequences: true).map(String.init)
        guard parts.count >= 3, parts[0] == "threads", parts[1].hasSuffix(".\(threadID)"), parts[2] == "reader" else { return nil }
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let queryCategory = query.first { $0.name == "threadmark_category" }?.value.flatMap(Int.init) ?? 1
        guard queryCategory == category, query.allSatisfy({ $0.name == "threadmark_category" }) else { return nil }
        if parts.count == 3 { return 1 }
        guard parts.count == 4, let match = parts[3].wholeMatch(of: /page-([1-9]\d{0,3})/) else { return nil }
        return Int(match.1)
    }
}

nonisolated struct WebForumPost: Codable, Hashable, Sendable {
    let id: String
    let title: String
    let html: String
    let wordCount: Int
}

nonisolated struct WebForumReaderPage: Codable, Sendable {
    let url: URL
    let threadTitle: String
    let author: String?
    let language: String
    let page: Int
    let pageCount: Int
    let threadmarkCount: Int?
    let nextURL: URL?
    let posts: [WebForumPost]
}

nonisolated enum WebForumThreadmarkError: LocalizedError, Equatable {
    case unexpectedPage, inconsistentPagination, duplicatePost, emptyPage, incompleteThreadmarks, tooManyPages

    var errorDescription: String? {
        switch self {
        case .unexpectedPage: "The forum returned a different page than requested, so nothing was imported."
        case .inconsistentPagination: "The forum's threadmark pages changed while reading, so nothing was imported. Try again shortly."
        case .duplicatePost: "The forum repeated a threadmark, so nothing was imported."
        case .emptyPage: "A threadmark page had no readable posts. Open the thread in the browser, then try again."
        case .incompleteThreadmarks: "Not every threadmark could be read, so nothing was imported."
        case .tooManyPages: "This thread has too many threadmark pages to import."
        }
    }
}

nonisolated struct WebForumThreadmarkWalk: Sendable {
    let thread: WebForumThread
    let startPage: Int
    private(set) var posts: [WebForumPost] = []
    private(set) var pageCount: Int?
    private(set) var pageSize: Int?
    private(set) var threadmarkCount: Int?
    private(set) var title = ""
    private(set) var author: String?
    private(set) var language = "en"
    private var nextPage: Int
    private var seen: Set<String> = []

    init(thread: WebForumThread, startPage: Int = 1, pageSize: Int? = nil) {
        precondition(startPage == 1 || pageSize != nil)
        self.thread = thread
        self.startPage = startPage
        self.pageSize = pageSize
        nextPage = startPage
    }

    var skippedCount: Int { (startPage - 1) * (pageSize ?? 0) }

    mutating func accept(_ page: WebForumReaderPage, requested: Int) throws -> Int? {
        guard requested == nextPage, thread.readerPage(of: page.url) == requested, page.page == requested else {
            throw WebForumThreadmarkError.unexpectedPage
        }
        guard page.pageCount >= 1, page.pageCount <= WebForumThread.maxPages else {
            throw page.pageCount > WebForumThread.maxPages ? WebForumThreadmarkError.tooManyPages : WebForumThreadmarkError.inconsistentPagination
        }
        if let pageCount, pageCount != page.pageCount { throw WebForumThreadmarkError.inconsistentPagination }
        if let threadmarkCount, let count = page.threadmarkCount, count != threadmarkCount { throw WebForumThreadmarkError.inconsistentPagination }
        guard !page.posts.isEmpty else { throw WebForumThreadmarkError.emptyPage }
        let isLast = requested == page.pageCount
        if let pageSize {
            guard isLast ? page.posts.count <= pageSize : page.posts.count == pageSize else { throw WebForumThreadmarkError.inconsistentPagination }
        } else if !isLast {
            pageSize = page.posts.count
        }
        if isLast {
            guard page.nextURL == nil else { throw WebForumThreadmarkError.inconsistentPagination }
        } else {
            guard let next = page.nextURL, thread.readerPage(of: next) == requested + 1 else { throw WebForumThreadmarkError.inconsistentPagination }
        }
        for post in page.posts {
            guard post.id.wholeMatch(of: /\d{1,12}/) != nil, seen.insert(post.id).inserted else { throw WebForumThreadmarkError.duplicatePost }
        }
        pageCount = page.pageCount
        threadmarkCount = threadmarkCount ?? page.threadmarkCount
        if title.isEmpty { title = page.threadTitle }
        if author == nil { author = page.author }
        language = page.language.isEmpty ? language : page.language
        posts += page.posts
        if isLast, let threadmarkCount, threadmarkCount != skippedCount + posts.count {
            throw WebForumThreadmarkError.incompleteThreadmarks
        }
        nextPage = requested + 1
        return isLast ? nil : nextPage
    }

    func chapters() -> [WebStoryChapter] {
        posts.map { WebStoryChapter(title: $0.title, url: thread.postURL($0.id)) }
    }

    func page(for post: WebForumPost) -> WebStoryPage {
        WebStoryPage(
            url: thread.postURL(post.id), title: post.title, storyTitle: title, author: author, siteName: thread.siteName,
            language: language, excerpt: "", html: post.html, wordCount: post.wordCount, storyURL: thread.threadURL, chapters: []
        )
    }

    static func firstUpdatePage(savedCount: Int, pageSize: Int) -> Int {
        max(1, (savedCount + pageSize - 1) / pageSize)
    }

    static let script = """
    return await (async () => {
    \(WebStoryExtraction.prelude)
    \(readerPage)
    })()
    """

    private static let readerPage = #"""
        const number = value => {
            const parsed = Number(String(value || '').replace(/[^\d]/g, ''));
            return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
        };
        const pageNav = document.querySelector('.pageNav, .pageNavSimple');
        const current = number(document.querySelector('.pageNav-page--current a, .pageNav-page--current')?.textContent)
            || number(location.pathname.match(/\/page-(\d+)/)?.[1]) || 1;
        const lastCandidates = [
            number(document.querySelector('.pageNav-main .pageNav-page:last-child a')?.textContent),
            number(document.querySelector('.pageNavSimple-el--last')?.getAttribute('href')?.match(/page-(\d+)/)?.[1]),
            number(enveClean(document.querySelector('.pageNavSimple-el--current')?.textContent).match(/(\d+)\s+of\s+(\d+)/i)?.[2])
        ].filter(Boolean);
        const pageCount = pageNav ? Math.max(current, ...lastCandidates) : 1;
        if (lastCandidates.length && lastCandidates.some(value => value !== pageCount)) throw new Error('Inconsistent page count.');
        const nextLink = document.querySelector('a.pageNav-jump--next[href], a.pageNavSimple-el--next[href], link[rel~="next"][href]');
        const next = nextLink ? enveAbsolute(nextLink.getAttribute('href')) : null;
        const statistics = [...document.querySelectorAll('.threadmarkListingHeader, .block-header, .threadmarkHeader')]
            .map(element => enveClean(element.textContent).match(/\(\s*([\d,]+)\s+threadmarks?\b/i)?.[1]).find(Boolean);
        const posts = [];
        for (const article of document.querySelectorAll('article.message--post')) {
            if (article.parentElement?.closest('article.message--post')) continue;
            const id = (article.getAttribute('data-content') || '').match(/^post-(\d+)$/)?.[1];
            const body = article.querySelector('.message-body .bbWrapper');
            if (!id || !body) continue;
            for (const control of body.querySelectorAll('.bbCodeSpoiler-button, .bbCodeBlock-expandLink, .bbCodeBlock-shrinkLink')) control.remove();
            for (const spoiler of body.querySelectorAll('.bbCodeSpoiler-content')) {
                spoiler.style.setProperty('display', 'block', 'important');
                spoiler.style.setProperty('visibility', 'visible', 'important');
                spoiler.style.setProperty('opacity', '1', 'important');
                const label = document.createElement('p');
                label.textContent = 'Spoiler';
                const box = document.createElement('blockquote');
                spoiler.replaceWith(box);
                box.append(label, spoiler);
            }
            const title = enveClean(article.querySelector('.threadmarkLabel')?.textContent) || `Threadmark ${posts.length + 1}`;
            const { html, readable } = enveSanitize(body, '');
            posts.push({ id, title, html, wordCount: readable ? readable.split(/\s+/).length : 0 });
        }
        return JSON.stringify({
            url: location.href,
            threadTitle: enveClean(document.querySelector('.p-title-value')?.textContent) || enveClean(document.title),
            author: enveClean(document.querySelector('.p-description .username, article.message--post .message-name .username')?.textContent) || null,
            language: document.documentElement.lang || 'en',
            page: current,
            pageCount,
            threadmarkCount: statistics ? number(statistics) : null,
            nextURL: next?.href || null,
            posts
        });
    """#
}
#endif
