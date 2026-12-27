#if !os(tvOS)
import Foundation

nonisolated struct AO3Source: Sendable {
    let workID: String
    let chapterID: String?
    let workURL: URL
    let indexURL: URL

    init?(url: URL) {
        guard let host = url.host?.lowercased(),
            ["archiveofourown.org", "www.archiveofourown.org", "ao3.org"].contains(host),
            let scheme = url.scheme?.lowercased(), ["https", "http"].contains(scheme),
            url.port == nil, url.user == nil, url.password == nil,
            let path = url.path.wholeMatch(of: /\/works\/([1-9][0-9]{0,14})(?:\/chapters\/([1-9][0-9]{0,14})|\/navigate)?\/?/)
        else { return nil }
        let base = "https://archiveofourown.org/works/\(path.1)"
        guard let work = URL(string: base + "?view_full_work=true"), let index = URL(string: base + "/navigate") else { return nil }
        workID = String(path.1)
        chapterID = path.2.map { String($0) }
        workURL = work
        indexURL = index
    }

    func chapterURL(_ link: URL) -> URL? {
        guard link.scheme == "https", link.host == "archiveofourown.org",
            let route = AO3Source(url: link), route.workID == workID, let id = route.chapterID
        else { return nil }
        return URL(string: "https://archiveofourown.org/works/\(workID)/chapters/\(id)")
    }

    enum Failure: LocalizedError {
        case restricted
        case changed

        var errorDescription: String? {
            switch self {
            case .restricted: "Only public AO3 works available without signing in or confirming age can be imported."
            case .changed: "AO3 returned an incomplete or changed chapter list. Your library was left untouched."
            }
        }
    }

    private struct Document: Decodable {
        let url: URL
        let blocked: Bool
        let count: Int?
        let title: String?
        let author: String?
        let language: String?
        let published: Double?
        let rows: [Row]?
    }

    private struct Row: Decodable {
        let title: String
        let url: URL?
        let number: Int
        let html: String?
        let words: Int?
        let excerpt: String?
        let published: Double?
    }

    struct Content {
        let preview: WebStoryPreview
        let pages: [String: WebStoryPage]
    }

    private func document(_ data: Data, expected: URL) throws -> Document {
        let page = try JSONDecoder().decode(Document.self, from: data)
        guard page.url == expected, !page.blocked else { throw Failure.restricted }
        guard let count = page.count, count > 0, count <= WebStoryFollow.maxSeenSourceIDs,
            let rows = page.rows, !rows.isEmpty else { throw Failure.changed }
        return page
    }

    func index(_ data: Data) throws -> [WebStoryChapter] {
        let page = try document(data, expected: indexURL)
        guard let rows = page.rows, rows.count == page.count else { throw Failure.changed }
        var seen = Set<URL>()
        return try rows.enumerated().map { offset, row in
            guard row.number == offset + 1, !row.title.isEmpty, let link = row.url, let url = chapterURL(link),
                seen.insert(url).inserted else { throw Failure.changed }
            return WebStoryChapter(title: row.title, url: url, publicationTime: row.published)
        }
    }

    func content(
        _ data: Data, index: [WebStoryChapter]? = nil, single: Int? = nil, standaloneChapter: URL? = nil
    ) throws -> Content {
        if let single, index?.indices.contains(single) != true { throw Failure.changed }
        let expected = single.flatMap { index?[$0].url } ?? workURL
        let page = try document(data, expected: expected)
        guard let title = page.title, !title.isEmpty, let rows = page.rows, let count = page.count,
            index == nil || count == index?.count, rows.count == (single == nil ? count : 1)
        else { throw Failure.changed }
        var chapters: [WebStoryChapter] = []
        var pages: [String: WebStoryPage] = [:]
        var current: Int?
        for (i, row) in rows.enumerated() {
            let offset = single ?? i
            let expected = index?[offset]
            guard row.number == offset + 1, !row.title.isEmpty, let html = row.html, !html.isEmpty else { throw Failure.changed }
            let url: URL
            if let link = row.url {
                guard let canonical = chapterURL(link) else { throw Failure.changed }
                url = canonical
            } else if count == 1 {
                url = expected?.url ?? workURL
            } else {
                throw Failure.changed
            }
            if let expected, url != expected.url || row.title != expected.title { throw Failure.changed }
            let pageURL = url == standaloneChapter ? workURL : url
            let chapter = WebStoryChapter(
                title: row.title, url: pageURL,
                publicationTime: expected?.publicationTime ?? (offset == count - 1 ? page.published : nil)
            )
            if let chapterID, AO3Source(url: url)?.chapterID == chapterID { current = i }
            guard pages[chapter.id] == nil else { throw Failure.changed }
            chapters.append(chapter)
            pages[chapter.id] = WebStoryPage(
                url: pageURL, title: chapter.title, storyTitle: title, author: page.author, siteName: "AO3",
                language: page.language ?? "und", excerpt: row.excerpt ?? "", html: html, wordCount: row.words ?? 0,
                storyURL: workURL, chapters: []
            )
        }
        guard chapterID == nil || current != nil else { throw WebStoryImportError.missingChapter }
        let preview = WebStoryPreview(
            title: title, author: page.author, siteName: "AO3", sourceURL: workURL,
            excerpt: rows[current ?? 0].excerpt ?? "", wordCount: pages.values.reduce(0) { $0 + $1.wordCount },
            chapters: chapters, currentChapterIndex: current ?? 0, isStoryIndex: current == nil, isDirectFile: false,
            followSource: .ao3(workURL: workURL)
        )
        return Content(preview: preview, pages: pages)
    }

    static let script = WebStoryExtraction.prelude + #"""
        const url = location.href;
        if (document.querySelector('#main .caution, #main form[action*="/users/login"] input[type="password"]')) {
            return JSON.stringify({ url, blocked: true });
        }
        const result = { url, blocked: false, rows: [] };
        const text = el => enveClean(el?.textContent);
        const date = el => {
            const fields = text(el).match(/([0-9]{4})-([0-9]{2})-([0-9]{2})/);
            return fields ? new Date(+fields[1], +fields[2] - 1, +fields[3]).getTime() / 1000 : null;
        };
        if (location.pathname.endsWith('/navigate')) {
            const lists = document.querySelectorAll('ol.chapter.index');
            if (lists.length !== 1) return JSON.stringify(result);
            result.count = lists[0].children.length;
            if (result.count > 2000) return JSON.stringify(result);
            for (const child of lists[0].children) {
                const link = child.querySelector('a[href]');
                const parts = text(link).match(/^([0-9]+)\.\s+(.+)$/);
                if (child.tagName !== 'LI' || !parts) return JSON.stringify({ url, blocked: false });
                result.rows.push({ url: link.href, number: +parts[1], title: parts[2].slice(0, 300),
                    published: date(child.querySelector('.datetime')) });
            }
        } else {
            const root = document.querySelector('#workskin #chapters');
            const count = text(document.querySelector('dd.chapters')).match(/^([0-9,]+)\s*\/\s*(?:[0-9,]+|\?)$/);
            if (!root || !count) return JSON.stringify(result);
            result.count = Number(count[1].replaceAll(',', ''));
            if (result.count > 2000) return JSON.stringify(result);
            result.title = text(document.querySelector('#workskin > .preface h2.title')).slice(0, 300);
            result.author = text(document.querySelector('#workskin > .preface .byline')).slice(0, 200) || null;
            result.language = document.documentElement.lang || 'und';
            result.published = date(document.querySelector('dd.status') || document.querySelector('dd.published'));
            const wrappers = Array.from(root.querySelectorAll(':scope > .chapter'));
            const standalone = result.count === 1 && wrappers.length === 0;
            for (const section of standalone ? [root] : wrappers) {
                const bodies = section.querySelectorAll(':scope > .userstuff');
                if (bodies.length !== 1) return JSON.stringify({ url, blocked: false });
                let title = 'Chapter 1', number = 1, link = null;
                if (!standalone) {
                    const heading = section.querySelector(':scope > .preface h3.title');
                    const parts = text(heading).match(/^Chapter\s+([0-9]+)(?:\s*:\s*(.*))?$/i);
                    link = heading?.querySelector('a[href]')?.href;
                    if (!parts || !link || section.id !== 'chapter-' + parts[1]) return JSON.stringify({ url, blocked: false });
                    number = +parts[1];
                    title = (parts[2] || 'Chapter ' + number).slice(0, 300);
                }
                const body = bodies[0];
                body.querySelectorAll(':scope > .landmark').forEach(el => el.remove());
                const { html, readable } = enveSanitize(body, title, 1);
                result.rows.push({ title, number, url: link, html, excerpt: readable.slice(0, 320),
                    words: readable.split(/\s+/).length });
            }
        }
        return JSON.stringify(result);
    """#
}
#endif
