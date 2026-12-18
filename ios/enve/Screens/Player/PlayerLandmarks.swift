import Foundation

struct PlayerLandmark: Identifiable, Equatable {
    enum Kind: String, Codable, CaseIterable {
        case bookmark, note, clip, sleepStart

        var title: String {
            switch self {
            case .bookmark: "Bookmarks"
            case .note: "Notes"
            case .clip: "Clips"
            case .sleepStart: "Sleep starts"
            }
        }

        var systemImage: String {
            switch self {
            case .bookmark: "bookmark"
            case .note: "note.text"
            case .clip: "scissors"
            case .sleepStart: "moon.zzz"
            }
        }
    }

    let id: String
    let kind: Kind
    let position: TimeInterval
    var end: TimeInterval? = nil

    static func make(
        bookmarks: [Bookmark],
        clips: [String: ClosedRange<TimeInterval>],
        sleepStarts: [PlayerSleepStart]
    ) -> [PlayerLandmark] {
        var result: [PlayerLandmark] = bookmarks
            .filter { !$0.isRemotePlaceholder && $0.mediaType != .ebook }
            .map { bookmark in
                if let clip = clips[bookmark.id] {
                    return PlayerLandmark(id: bookmark.id, kind: .clip, position: clip.lowerBound, end: clip.upperBound)
                }
                let hasNote = bookmark.note.map { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } ?? false
                return PlayerLandmark(id: bookmark.id, kind: hasNote ? .note : .bookmark, position: bookmark.position)
            }
        result += sleepStarts.map {
            PlayerLandmark(id: "sleep-\($0.date.timeIntervalSince1970)", kind: .sleepStart, position: $0.position)
        }
        return result.sorted { $0.position < $1.position }
    }
}

enum PlayerLandmarkLayout {
    static let minimumSpacing: Double = 8
    private static let crowdingOrder: [PlayerLandmark.Kind] = [.sleepStart, .clip, .note]

    /// Drops whole categories, least personal first, until the marks in `span` fit `width`. Bookmarks always stay.
    static func visible(
        _ landmarks: [PlayerLandmark],
        in span: ClosedRange<TimeInterval>,
        width: Double
    ) -> [PlayerLandmark] {
        var kept = landmarks.filter { span.contains($0.position) }
        let capacity = max(1, Int(width / minimumSpacing))
        for kind in crowdingOrder where kept.count > capacity {
            kept.removeAll { $0.kind == kind }
        }
        return kept
    }
}
