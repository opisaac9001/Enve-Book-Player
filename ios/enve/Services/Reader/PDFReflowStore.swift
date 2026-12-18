#if os(iOS)
import Foundation

@MainActor
final class PDFReflowStore {
    enum ViewMode: String, CaseIterable, Identifiable {
        case reflow, original, sideBySide

        var id: String { rawValue }

        var title: String {
            switch self {
            case .reflow: "Reflow"
            case .original: "Original"
            case .sideBySide: "Side by Side"
            }
        }
    }

    static let fontScaleRange: ClosedRange<Double> = 0.8...2.2
    private static let fontScaleKey = "reader.pdfReflow.fontScale"

    private let defaults: UserDefaults

    init(defaults: UserDefaults) {
        self.defaults = defaults
    }

    var fontScale: Double {
        get {
            let stored = defaults.double(forKey: Self.fontScaleKey)
            return stored == 0 ? 1 : min(max(stored, Self.fontScaleRange.lowerBound), Self.fontScaleRange.upperBound)
        }
        set {
            defaults.set(min(max(newValue, Self.fontScaleRange.lowerBound), Self.fontScaleRange.upperBound), forKey: Self.fontScaleKey)
        }
    }

    func viewMode(forBookID bookID: String) -> ViewMode {
        defaults.string(forKey: key("mode", bookID)).flatMap(ViewMode.init(rawValue:)) ?? .reflow
    }

    func setViewMode(_ mode: ViewMode, forBookID bookID: String) {
        defaults.set(mode.rawValue, forKey: key("mode", bookID))
    }

    func location(forBookID bookID: String) -> PDFReflowAnchor? {
        decoded(PDFReflowAnchor.self, forKey: key("location", bookID))
    }

    func setLocation(_ anchor: PDFReflowAnchor, forBookID bookID: String) {
        encode(anchor, forKey: key("location", bookID))
    }

    func originalPage(forBookID bookID: String) -> Int? {
        defaults.object(forKey: key("originalPage", bookID)) as? Int
    }

    func setOriginalPage(_ page: Int, forBookID bookID: String) {
        defaults.set(page, forKey: key("originalPage", bookID))
    }

    func cleanupRanges(forBookID bookID: String) -> [PDFReflowCleanupRange] {
        decoded([PDFReflowCleanupRange].self, forKey: key("cleanup", bookID)) ?? []
    }

    func setCleanupRanges(_ ranges: [PDFReflowCleanupRange], forBookID bookID: String) {
        if ranges.isEmpty {
            defaults.removeObject(forKey: key("cleanup", bookID))
        } else {
            encode(ranges, forKey: key("cleanup", bookID))
        }
    }

    func hasReviewedSample(forBookID bookID: String) -> Bool {
        defaults.bool(forKey: key("sampleReviewed", bookID))
    }

    func setSampleReviewed(forBookID bookID: String) {
        defaults.set(true, forKey: key("sampleReviewed", bookID))
    }

    func reviewedMarkIDs(forBookID bookID: String) -> Set<String> {
        Set(defaults.stringArray(forKey: key("reviewedMarks", bookID)) ?? [])
    }

    func setReviewedMarkIDs(_ ids: Set<String>, forBookID bookID: String) {
        defaults.set(ids.sorted(), forKey: key("reviewedMarks", bookID))
    }

    func resolvedMarkAnchors(forBookID bookID: String) -> [String: PDFReflowAnchor] {
        decoded([String: PDFReflowAnchor].self, forKey: key("resolvedMarks", bookID)) ?? [:]
    }

    func setResolvedMarkAnchors(_ anchors: [String: PDFReflowAnchor], forBookID bookID: String) {
        if anchors.isEmpty {
            defaults.removeObject(forKey: key("resolvedMarks", bookID))
        } else {
            encode(anchors, forKey: key("resolvedMarks", bookID))
        }
    }

    private func key(_ name: String, _ bookID: String) -> String {
        "reader.pdfReflow.\(name).\(bookID)"
    }

    private func decoded<Value: Decodable>(_ type: Value.Type, forKey key: String) -> Value? {
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(type, from: $0) }
    }

    private func encode(_ value: some Encodable, forKey key: String) {
        defaults.set(try? JSONEncoder().encode(value), forKey: key)
    }
}
#endif
