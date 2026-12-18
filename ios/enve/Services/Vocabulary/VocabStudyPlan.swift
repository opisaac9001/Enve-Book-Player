#if os(iOS)
import Foundation

struct VocabStudyPlan {
    let due: [VocabEntry]
    let fresh: [VocabEntry]
    let reviewedToday: Int

    init(entries: [VocabEntry], dailyNewLimit: Int, now: Date = Date(), calendar: Calendar = .current) {
        let today = calendar.startOfDay(for: now)
        let introduced = entries.count { ($0.firstReviewedAt ?? .distantPast) >= today }
        reviewedToday = entries.count { ($0.lastReviewedAt ?? .distantPast) >= today }
        due = entries.filter {
            !$0.isNew && !$0.isMastered && ($0.nextReviewAt ?? .distantPast) <= now
        }.sorted { ($0.nextReviewAt ?? .distantPast) < ($1.nextReviewAt ?? .distantPast) }
        let available = max(0, dailyNewLimit - introduced)
        fresh = Array(entries.filter(\.isNew).sorted { $0.lookedUpAt < $1.lookedUpAt }.prefix(available))
    }

    func queue(shuffle: Bool) -> [VocabEntry] {
        let reviews = Array(due.prefix(20))
        let introductions = Array(fresh.prefix(20 - reviews.count))
        return shuffle ? reviews.shuffled() + introductions.shuffled() : reviews + introductions
    }
}

extension VocabEntry {
    var maskedSentence: String? {
        let term = word.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !term.isEmpty, !sentence.isEmpty else { return nil }
        let literal = NSRegularExpression.escapedPattern(for: term)
        let pattern = #"(?<![\p{L}\p{M}\p{N}])"# + literal + #"(?![\p{L}\p{M}\p{N}])"#
        let masked = sentence.replacingOccurrences(of: pattern, with: "____", options: [.regularExpression, .caseInsensitive])
        guard masked != sentence, masked.rangeOfCharacter(from: .alphanumerics) != nil else { return nil }
        return masked
    }
}
#endif
