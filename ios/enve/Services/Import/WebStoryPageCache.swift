#if os(iOS)
import CryptoKit
import Foundation

actor WebStoryPageCache {
    private let root: URL
    private let folder: URL
    private var available: Int?
    private static let lifetime: TimeInterval = 3600

    init(root: URL, source: String) {
        self.root = root
        folder = root.appendingPathComponent(Self.key(source), isDirectory: true)
    }

    static func eligible(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", url.port == nil, url.fragment == nil,
            url.user == nil, url.password == nil else { return false }
        if WebStorySourceTrust.royalRoadHosts.contains(url.host?.lowercased() ?? "") {
            let id = url.pathComponents.dropFirst(2).first ?? ""
            return url.query == nil && (WebStorySourceTrust.royalRoadFictionID(url) != nil ||
                WebStorySourceTrust.isRoyalRoadChapter(url, fictionID: id))
        }
        return WebForumThread(url: url)?.readerPage(of: url) != nil
    }

    static func isPublic(_ response: HTTPURLResponse, for url: URL) -> Bool {
        guard response.statusCode == 200, response.url == url, eligible(url),
            response.value(forHTTPHeaderField: "Set-Cookie") == nil else { return false }
        let control = response.value(forHTTPHeaderField: "Cache-Control")?.lowercased() ?? ""
        let vary = response.value(forHTTPHeaderField: "Vary")?.lowercased() ?? ""
        return !["private", "no-store", "no-cache"].contains(where: control.contains)
            && !["cookie", "authorization", "*"].contains(where: vary.contains)
    }

    private static func key(_ value: String) -> String {
        SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private func file(_ url: URL, script: String?) -> URL {
        folder.appendingPathComponent(Self.key(url.absoluteString + "\n" + (script ?? WebStoryExtraction.script)))
    }

    func load(_ url: URL, script: String?) -> WebStoryPageResult? {
        guard Self.eligible(url) else { return nil }
        let path = file(url, script: script)
        guard let values = try? path.resourceValues(forKeys: [.contentModificationDateKey, .fileSizeKey]),
            let modified = values.contentModificationDate, (-Self.lifetime...0).contains(modified.timeIntervalSinceNow),
            let size = values.fileSize, (1...WebStoryPageLoader.maxDocumentBytes).contains(size),
            let data = try? Data(contentsOf: path) else { return nil }
        if script != nil { return .document(data) }
        guard let page = try? JSONDecoder().decode(WebStoryPage.self, from: data), page.url == url else { return nil }
        return .page(page)
    }

    func save(_ result: WebStoryPageResult, url: URL, script: String?) {
        guard Self.eligible(url) else { return }
        let data: Data
        switch result {
        case .page(let page):
            guard page.url == url, let encoded = try? JSONEncoder().encode(page) else { return }
            data = encoded
        case .document(let document):
            guard let page = try? JSONDecoder().decode(WebForumReaderPage.self, from: document),
                page.url == url, !page.posts.isEmpty else { return }
            data = document
        case .file: return
        }
        if available == nil { prune() }
        guard let available, data.count <= min(available, WebStoryPageLoader.maxDocumentBytes) else { return }
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try data.write(to: file(url, script: script), options: [.atomic, .completeFileProtection])
            self.available = available - data.count
        } catch {
            return
        }
    }

    func prune() {
        var remaining = 64 * 1024 * 1024
        let keys: Set<URLResourceKey> = [.contentModificationDateKey, .fileSizeKey, .isRegularFileKey]
        let files = FileManager.default.enumerator(at: root, includingPropertiesForKeys: Array(keys))
        while let file = files?.nextObject() as? URL {
            guard let values = try? file.resourceValues(forKeys: keys), values.isRegularFile == true else { continue }
            if let modified = values.contentModificationDate, (-Self.lifetime...0).contains(modified.timeIntervalSinceNow) {
                remaining -= values.fileSize ?? 0
            } else {
                try? FileManager.default.removeItem(at: file)
            }
        }
        available = remaining
    }

    func clear() {
        try? FileManager.default.removeItem(at: folder)
    }
}
#endif
