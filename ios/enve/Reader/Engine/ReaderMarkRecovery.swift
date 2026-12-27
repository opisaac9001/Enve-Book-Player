#if os(iOS)
import CryptoKit
import Foundation
@preconcurrency import ReadiumShared
import ReadiumZIPFoundation

@MainActor
final class ReaderMarkRecovery {
    struct Quote: Hashable {
        let query: String
        let left: String
        let right: String

        init?(locatorJSON: String?, selectedText: String?) {
            let text = locatorJSON.flatMap(EpubCFI.jsonObject)?["text"] as? [String: Any]
            let highlight = Self.normalized(text?["highlight"] as? String)
            query = highlight.isEmpty ? Self.normalized(selectedText) : highlight
            left = String(Self.normalized(text?["before"] as? String).suffix(24))
            right = String(Self.normalized(text?["after"] as? String).prefix(24))
            guard !query.isEmpty, query.count >= 8 || left.count + right.count >= 8 else { return nil }
        }

        func matches(_ text: Locator.Text) -> Bool {
            Self.normalized(text.highlight) == query
                && (left.isEmpty || Self.normalized(text.before).hasSuffix(left))
                && (right.isEmpty || Self.normalized(text.after).hasPrefix(right))
        }

        private static func normalized(_ text: String?) -> String {
            (text ?? "").split(whereSeparator: \.isWhitespace).joined(separator: " ")
        }
    }

    private let revision: String?
    private let original: String?
    private let hrefs: Set<String>
    private var matches: [Quote: Locator] = [:]
    private var unresolved: Set<Quote> = []

    init(revision: String?, bookID: String, defaults: UserDefaults, readOnly: Bool, hrefs: [String]) {
        self.revision = revision
        self.hrefs = Set(hrefs.map { ReaderLocationController.normalizedHref($0) })
        let key = "reader.originalMarkRevision." + bookID
        original = defaults.string(forKey: key)
        if let revision, original == nil, !readOnly { defaults.set(revision, forKey: key) }
    }

    nonisolated static func revision(fileURL: URL) async -> String? {
        guard let archive = try? await Archive(url: fileURL, accessMode: .read),
            let entries = try? await archive.entries(), !entries.isEmpty
        else { return nil }
        var hash = SHA256()
        for entry in entries.sorted(by: { $0.path < $1.path }) {
            hash.update(data: Data("\(entry.path)\u{0}\(entry.uncompressedSize):\(entry.checksum)\n".utf8))
        }
        return hash.finalize().map { String(format: "%02x", $0) }.joined()
    }

    nonisolated static func fragmentAnchor(_ json: String, fileURL: URL) async -> String? {
        guard let object = EpubCFI.jsonObject(json), let href = object["href"] as? String,
            let locations = object["locations"] as? [String: Any],
            let id = (locations["fragments"] as? [String])?.first,
            let archive = try? await EpubArchive(url: fileURL),
            let section = archive.package.spineIndex(forHref: href),
            let document = try? await archive.document(spineIndex: section),
            let element = document.element(withID: id)
        else { return nil }
        let index = document.textIndex()
        let start = index.offset(of: EpubCFI.Point(element: element, text: nil))
        guard let quote = index.quote(at: start) else { return nil }
        return EpubCFI.jsonString(["text": ["highlight": quote.highlight, "before": quote.before]])
    }

    func stamp(_ json: String, anchor: String? = nil) -> String {
        guard var object = EpubCFI.jsonObject(json) else { return json }
        var locations = object["locations"] as? [String: Any] ?? [:]
        if let revision { locations["enveMarkRevision"] = revision }
        object["locations"] = locations
        if let anchor, let text = EpubCFI.jsonObject(anchor)?["text"] as? [String: Any],
            let quote = text["highlight"] as? String, !quote.isEmpty,
            ((object["text"] as? [String: Any])?["highlight"] as? String ?? "").isEmpty {
            object["text"] = text
        }
        guard let data = try? JSONSerialization.data(withJSONObject: object, options: .sortedKeys) else { return json }
        return String(decoding: data, as: UTF8.self)
    }

    func needsRecovery(_ json: String?) -> Bool {
        guard let json, let object = EpubCFI.jsonObject(json), let href = object["href"] as? String,
            hrefs.contains(ReaderLocationController.normalizedHref(href))
        else { return true }
        let locations = object["locations"] as? [String: Any]
        guard let saved = locations?["enveMarkRevision"] as? String ?? original, let revision else { return false }
        return saved != revision
    }

    func recover(_ json: String?, selectedText: String?, in publication: Publication) async -> Locator? {
        guard let quote = Quote(locatorJSON: json, selectedText: selectedText), !unresolved.contains(quote) else { return nil }
        if let match = matches[quote] { return match }
        let result = await Self.findUnique(quote, in: publication)
        guard !Task.isCancelled else { return nil }
        if let result { matches[quote] = result } else { unresolved.insert(quote) }
        return result
    }

    static func resolve(locatorJSON: String?, selectedText: String? = nil, in publication: Publication) async -> Locator? {
        guard let quote = Quote(locatorJSON: locatorJSON, selectedText: selectedText) else { return nil }
        return await findUnique(quote, in: publication)
    }

    private static func findUnique(_ quote: Quote, in publication: Publication) async -> Locator? {
        do {
            let search = ContentSearchService(
                publication: Weak(publication), language: publication.metadata.language,
                snippetLength: 64, searchAlgorithm: BasicStringSearchAlgorithm()
            )
            let iterator = try await search.search(query: quote.query, options: .init(exact: true)).get()
            var match: Locator?
            while let page = try await iterator.next().get() {
                try Task.checkCancellation()
                for candidate in page.locators where quote.matches(candidate.text) {
                    guard match == nil else { return nil }
                    match = candidate
                }
            }
            return match
        } catch {
            return nil
        }
    }
}
#endif
