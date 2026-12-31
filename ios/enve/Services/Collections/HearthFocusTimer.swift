import Foundation

@MainActor
@Observable
final class HearthFocusTimer {
    enum Phase: Codable, Equatable {
        case idle
        case running(endsAt: Date)
        case paused(remaining: TimeInterval)
    }

    struct Sitting: Codable, Equatable {
        let plannedSeconds: TimeInterval
        let spans: [DateInterval]
        var creditedSeconds: TimeInterval?

        var focusedSeconds: TimeInterval { spans.reduce(0) { $0 + $1.duration } }
    }

    private struct Stored: Codable {
        var phase: Phase
        var plannedSeconds: TimeInterval
        var spans: [DateInterval]
        var spanStart: Date?
        var lastSitting: Sitting?
    }

    static let minuteRange = 5...120
    static let suggestedMinutes = 25
    private static let key = "hearthRoom.focusTimer.v1"

    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private var spans: [DateInterval]
    @ObservationIgnored private var spanStart: Date?

    private(set) var phase: Phase
    private(set) var plannedSeconds: TimeInterval
    private(set) var lastSitting: Sitting?

    init(defaults: UserDefaults, now: Date = .now) {
        self.defaults = defaults
        let stored = defaults.data(forKey: Self.key).flatMap { try? JSONDecoder().decode(Stored.self, from: $0) }
        phase = stored?.phase ?? .idle
        plannedSeconds = stored?.plannedSeconds ?? TimeInterval(Self.suggestedMinutes * 60)
        spans = stored?.spans ?? []
        spanStart = stored?.spanStart
        lastSitting = stored?.lastSitting
        settle(now: now)
    }

    var isActive: Bool { phase != .idle }

    func remaining(at now: Date = .now) -> TimeInterval {
        switch phase {
        case .idle: 0
        case .running(let endsAt): max(0, endsAt.timeIntervalSince(now))
        case .paused(let remaining): remaining
        }
    }

    func start(minutes: Int, now: Date = .now) {
        precondition(Self.minuteRange.contains(minutes))
        plannedSeconds = TimeInterval(minutes * 60)
        spans = []
        spanStart = now
        phase = .running(endsAt: now.addingTimeInterval(plannedSeconds))
        persist()
    }

    func pause(now: Date = .now) {
        settle(now: now)
        guard case .running(let endsAt) = phase else { return }
        closeSpan(at: now)
        phase = .paused(remaining: endsAt.timeIntervalSince(now))
        persist()
    }

    func resume(now: Date = .now) {
        guard case .paused(let remaining) = phase else { return }
        spanStart = now
        phase = .running(endsAt: now.addingTimeInterval(remaining))
        persist()
    }

    func stop(now: Date = .now) {
        settle(now: now)
        guard phase != .idle else { return }
        closeSpan(at: now)
        finish()
    }

    func settle(now: Date = .now) {
        guard case .running(let endsAt) = phase, now >= endsAt else { return }
        closeSpan(at: endsAt)
        finish()
    }

    func credit(sessions: [HistorySession]) {
        guard var sitting = lastSitting else { return }
        let credited = Self.creditedSeconds(spans: sitting.spans, sessions: sessions)
        guard sitting.creditedSeconds != credited else { return }
        sitting.creditedSeconds = credited
        lastSitting = sitting
        persist()
    }

    static func creditedSeconds(spans: [DateInterval], sessions: [HistorySession]) -> TimeInterval {
        var credited: [DateInterval] = []
        for session in sessions where session.durationSeconds > 0 && session.endTime > session.startTime {
            let span = DateInterval(start: session.startTime, end: session.endTime)
            var budget = TimeInterval(session.durationSeconds)
            for focus in spans.sorted(by: { $0.start < $1.start }) {
                guard budget > 0, let shared = focus.intersection(with: span), shared.duration > 0 else { continue }
                let counted = min(shared.duration, budget)
                credited.append(DateInterval(start: shared.start, duration: counted))
                budget -= counted
            }
        }
        var total: TimeInterval = 0
        var cursor: Date?
        for piece in credited.sorted(by: { $0.start < $1.start }) {
            let start = cursor.map { max($0, piece.start) } ?? piece.start
            if piece.end > start {
                total += piece.end.timeIntervalSince(start)
                cursor = piece.end
            }
        }
        return min(total, spans.reduce(0) { $0 + $1.duration })
    }

    private func closeSpan(at end: Date) {
        if let start = spanStart, end > start {
            spans.append(DateInterval(start: start, end: end))
        }
        spanStart = nil
    }

    private func finish() {
        lastSitting = spans.isEmpty ? lastSitting : Sitting(plannedSeconds: plannedSeconds, spans: spans, creditedSeconds: nil)
        spans = []
        phase = .idle
        persist()
    }

    private func persist() {
        let stored = Stored(phase: phase, plannedSeconds: plannedSeconds, spans: spans, spanStart: spanStart, lastSitting: lastSitting)
        guard let data = try? JSONEncoder().encode(stored) else { return }
        defaults.set(data, forKey: Self.key)
    }
}
