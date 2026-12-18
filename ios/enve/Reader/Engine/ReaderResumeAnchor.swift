#if os(iOS)
import CoreGraphics
import Foundation
@preconcurrency import ReadiumShared

/// The reader's exact starting line, held as a Readium text quote so a reflow lands on the same words.
///
/// It lives only in memory for the open session. Saved and synced progress keep their own locators.
struct ReaderResumeAnchor: Equatable, Sendable {
    static let maxHighlightLength = 64
    static let maxContextLength = 32

    let highlight: String
    let before: String
    let after: String
    let resourcePath: String
    let progression: Double?
    let locatorJSON: String
    private(set) var viewportSize: CGSize

    init?(scriptResult: Any?, base: Locator, viewportSize: CGSize) {
        guard let json = scriptResult as? String,
            let data = json.data(using: .utf8),
            let fields = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            let highlight = fields["highlight"] as? String
        else { return nil }
        self.init(
            highlight: highlight,
            before: fields["before"] as? String ?? "",
            after: fields["after"] as? String ?? "",
            base: base,
            viewportSize: viewportSize
        )
    }

    // The quote must stay a contiguous slice of the resource text, so oversized input is rejected, never trimmed.
    init?(highlight: String, before: String, after: String, base: Locator, viewportSize: CGSize) {
        guard highlight.count <= Self.maxHighlightLength,
            before.count <= Self.maxContextLength,
            after.count <= Self.maxContextLength,
            let first = highlight.unicodeScalars.first,
            !CharacterSet.whitespacesAndNewlines.contains(first),
            highlight.unicodeScalars.filter({ CharacterSet.alphanumerics.contains($0) }).count >= 3,
            let locatorJSON = Self.anchoredLocatorJSON(base: base, highlight: highlight, before: before, after: after)
        else { return nil }
        self.highlight = highlight
        self.before = before
        self.after = after
        self.resourcePath = ReaderTOCIndex.normalizedResourcePath(base.href.string)
        self.progression = base.locations.progression
        self.locatorJSON = locatorJSON
        self.viewportSize = viewportSize
    }

    var locator: Locator? { try? Locator(jsonString: locatorJSON) }

    func isInResource(of locator: Locator) -> Bool {
        resourcePath == ReaderTOCIndex.normalizedResourcePath(locator.href.string)
    }

    /// A pinned anchor has survived a reflow untouched by the reader, so its stored progression is expected to drift.
    func isUsable(at current: Locator, pinned: Bool) -> Bool {
        guard isInResource(of: current) else { return false }
        if pinned { return true }
        guard let progression, let now = current.locations.progression else { return false }
        return abs(progression - now) < 0.0005
    }

    func needsRestore(for size: CGSize) -> Bool {
        abs(size.width - viewportSize.width) > 1 || abs(size.height - viewportSize.height) > 1
    }

    func resized(to size: CGSize) -> ReaderResumeAnchor {
        var copy = self
        copy.viewportSize = size
        return copy
    }

    private static func anchoredLocatorJSON(base: Locator, highlight: String, before: String, after: String) -> String? {
        guard let data = (try? base.jsonString())?.data(using: .utf8),
            var object = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return nil }
        // Readium searches for the quote inside `cssSelector` when present; the base selector names another element.
        var locations = object["locations"] as? [String: Any] ?? [:]
        for key in ["cssSelector", "partialCfi", "domRange"] {
            locations.removeValue(forKey: key)
        }
        object["locations"] = locations
        var text: [String: Any] = ["highlight": highlight]
        if !before.isEmpty { text["before"] = before }
        if !after.isEmpty { text["after"] = after }
        object["text"] = text
        guard let encoded = try? JSONSerialization.data(withJSONObject: object),
            let json = String(data: encoded, encoding: .utf8),
            (try? Locator(jsonString: json)) != nil
        else { return nil }
        return json
    }
}
#endif
