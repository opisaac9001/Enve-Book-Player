#if !os(tvOS)
import Foundation
import Observation

@MainActor
@Observable
final class ReaderJourneyStore {
    struct Stop: Codable, Identifiable, Equatable {
        enum Kind: String, Codable { case jump, link, scrub, held, back, forward }

        var id = UUID()
        let locator: String
        let progress: Double
        let chapter: String?
        var kind: Kind = .jump
        var at = Date()
    }

    struct Held: Codable, Identifiable, Equatable {
        var id = UUID()
        let locator: String
        let progress: Double
        let chapter: String?
        var created = Date()
    }

    struct Passage: Codable, Equatable {
        let text: String
        let chapter: String
        let progress: Double
    }

    private struct State: Codable {
        var held: [Held] = []
        var back: [Stop] = []
        var forward: [Stop] = []
        var timeline: [Stop] = []
    }

    static let heldLimit = 6
    static let stackLimit = 30
    static let timelineLimit = 60
    static let passageLimit = 240
    static let passageLength = 280

    private(set) var held: [Held] = []
    private(set) var back: [Stop] = []
    private(set) var forward: [Stop] = []
    private(set) var timeline: [Stop] = []
    var collectsExcerpts: Bool {
        didSet {
            guard !isReadOnly else { return }
            defaults.set(collectsExcerpts, forKey: passagesKey + ".enabled")
            if !collectsExcerpts {
                passages.removeAll()
                defaults.removeObject(forKey: passagesKey)
            }
        }
    }

    private(set) var passages: [Passage] = []
    private(set) var scrubOrigin: Stop?
    /// Origin of the most recent scrub that moved the reader; cleared once returned to or dismissed.
    private(set) var scrubRecovery: Stop?

    @ObservationIgnored private let isReadOnly: Bool
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let stateKey: String
    @ObservationIgnored private let passagesKey: String

    init(bookID: String, defaults: UserDefaults, readOnly: Bool = false) {
        isReadOnly = readOnly
        self.defaults = defaults
        stateKey = "reader.journey." + bookID
        passagesKey = "reader.journey.passages." + bookID
        collectsExcerpts = defaults.bool(forKey: passagesKey + ".enabled")
        if let data = defaults.data(forKey: stateKey), let state = try? JSONDecoder().decode(State.self, from: data) {
            held = state.held
            back = state.back
            forward = state.forward
            timeline = state.timeline
        }
        if let data = defaults.data(forKey: passagesKey) {
            passages = (try? JSONDecoder().decode([Passage].self, from: data)) ?? []
        }
    }

    @discardableResult
    func hold(_ place: ClassicReaderModel.HeldPlace, chapter: String?) -> Held {
        let entry = Held(locator: place.locator, progress: place.progress, chapter: chapter)
        held.removeAll { $0.locator == place.locator }
        held.insert(entry, at: 0)
        held = Array(held.prefix(Self.heldLimit))
        appendTimeline(.init(locator: place.locator, progress: place.progress, chapter: chapter, kind: .held))
        save()
        return entry
    }

    func release(_ id: Held.ID) -> (entry: Held, index: Int)? {
        guard let index = held.firstIndex(where: { $0.id == id }) else { return nil }
        let entry = held.remove(at: index)
        save()
        return (entry, index)
    }

    func undoRelease(_ entry: Held, at index: Int) {
        guard !held.contains(where: { $0.id == entry.id }) else { return }
        held.insert(entry, at: min(index, held.count))
        held = Array(held.prefix(Self.heldLimit))
        save()
    }

    /// The single place ReaderScreen previously kept in memory, now restored across launches.
    var latestHeldPlace: ClassicReaderModel.HeldPlace? {
        held.first.map { .init(locator: $0.locator, progress: $0.progress) }
    }

    func recordDeparture(from origin: Stop) {
        guard back.last?.locator != origin.locator else { return }
        back.append(origin)
        if back.count > Self.stackLimit { back.removeFirst(back.count - Self.stackLimit) }
        forward.removeAll()
        appendTimeline(origin)
        save()
    }

    func goBack(from current: Stop) -> Stop? {
        guard let target = back.popLast() else { return nil }
        forward.append(current)
        appendTimeline(.init(locator: target.locator, progress: target.progress, chapter: target.chapter, kind: .back))
        save()
        return target
    }

    func goForward(from current: Stop) -> Stop? {
        guard let target = forward.popLast() else { return nil }
        back.append(current)
        appendTimeline(.init(locator: target.locator, progress: target.progress, chapter: target.chapter, kind: .forward))
        save()
        return target
    }

    func beginScrub(from origin: Stop) {
        if scrubOrigin == nil { scrubOrigin = origin }
    }

    /// Returns the recoverable origin when the scrub actually moved the reader.
    @discardableResult
    func endScrub(at landing: Stop) -> Stop? {
        guard let origin = scrubOrigin else { return nil }
        scrubOrigin = nil
        guard abs(origin.progress - landing.progress) > 0.0005, origin.locator != landing.locator else { return nil }
        var departure = origin
        departure.kind = .scrub
        recordDeparture(from: departure)
        scrubRecovery = departure
        return departure
    }

    func dismissScrubRecovery() {
        scrubRecovery = nil
    }

    /// Call only after the reader has dwelt on a page so flipped-past pages never feed a recap.
    func noteSeen(text: String, chapter: String?, progress: Double) {
        guard !isReadOnly else { return }
        let trimmed = Self.normalized(text)
        guard trimmed.count >= 24, let chapter, !chapter.isEmpty else { return }
        let clipped = String(trimmed.prefix(Self.passageLength))
        guard !passages.contains(where: { $0.chapter == chapter && $0.text == clipped }) else { return }
        passages.append(.init(text: clipped, chapter: chapter, progress: progress))
        if passages.count > Self.passageLimit { passages.removeFirst(passages.count - Self.passageLimit) }
        defaults.set(try? JSONEncoder().encode(passages), forKey: passagesKey)
    }

    var recappableChapters: [String] {
        var seen = Set<String>()
        return passages.sorted { $0.progress < $1.progress }.compactMap { seen.insert($0.chapter).inserted ? $0.chapter : nil }
    }

    func recap(chapter: String, upTo progress: Double, limit: Int = 5) -> [String] {
        Self.recap(passages: passages, chapter: chapter, upTo: progress, limit: limit)
    }

    /// Extractive and offline: picks evenly spaced opening sentences from passages at or before `progress`.
    static func recap(passages: [Passage], chapter: String, upTo progress: Double, limit: Int) -> [String] {
        let eligible = passages
            .filter { $0.chapter == chapter && $0.progress <= progress + 0.000001 }
            .sorted { $0.progress < $1.progress }
        guard !eligible.isEmpty, limit > 0 else { return [] }
        let count = min(limit, eligible.count)
        let step = Double(eligible.count) / Double(count)
        var lines: [String] = []
        for slot in 0..<count {
            let sentence = firstSentence(eligible[Int(Double(slot) * step)].text)
            if !lines.contains(sentence) { lines.append(sentence) }
        }
        return lines
    }

    private static func firstSentence(_ text: String) -> String {
        var end: String.Index?
        text.enumerateSubstrings(in: text.startIndex..., options: .bySentences) { _, range, _, stop in
            end = range.upperBound
            stop = true
        }
        let sentence = text[..<(end ?? text.endIndex)].trimmingCharacters(in: .whitespacesAndNewlines)
        return sentence.last.map { ".!?…\"”’".contains($0) } == true ? sentence : sentence + "…"
    }

    private static func normalized(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    private func appendTimeline(_ stop: Stop) {
        timeline.append(stop)
        if timeline.count > Self.timelineLimit { timeline.removeFirst(timeline.count - Self.timelineLimit) }
    }

    private func save() {
        guard !isReadOnly else { return }
        let state = State(held: held, back: back, forward: forward, timeline: timeline)
        defaults.set(try? JSONEncoder().encode(state), forKey: stateKey)
    }
}
#endif
