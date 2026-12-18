import Foundation

struct PlayerPracticeSession: Equatable {
    let bookStableId: String
    let entryPosition: TimeInterval
    let entrySpeed: Double
    var loopStart: TimeInterval?
    var loopEnd: TimeInterval?
    var rate: Double
    var wasPlaying = false
    var repeating = false

    var loop: ClosedRange<TimeInterval>? {
        guard let loopStart, let loopEnd, loopEnd - loopStart >= PlayerPracticeSession.minimumSpan else { return nil }
        return loopStart...loopEnd
    }

    static let minimumSpan: TimeInterval = 1

    func wrappedPosition(for position: TimeInterval) -> TimeInterval? {
        guard let loop else { return nil }
        return position >= loop.upperBound || position < loop.lowerBound - 1 ? loop.lowerBound : nil
    }

    mutating func markStart(_ position: TimeInterval) {
        repeating = false
        loopStart = max(0, position)
        if let loopEnd, loopEnd <= position { self.loopEnd = nil }
    }

    mutating func markEnd(_ position: TimeInterval) {
        guard let loopStart, position > loopStart else { return }
        repeating = false
        loopEnd = position
    }
}

enum PlayerSkipStep: Hashable {
    case sentence
    case paragraph
    case chapter
    case seconds(TimeInterval)

    var title: String {
        switch self {
        case .sentence: "Sentence"
        case .paragraph: "Paragraph"
        case .chapter: "Chapter"
        case .seconds(let amount): "\(Int(amount)) s"
        }
    }

    static func available(narration: PlayerNarrationMap?, chapters: [Chapter], fallback: TimeInterval) -> [PlayerSkipStep] {
        var steps: [PlayerSkipStep] = []
        if let narration, !narration.sentences.isEmpty {
            steps.append(.sentence)
            if narration.hasParagraphs { steps.append(.paragraph) }
        }
        if chapters.count > 1 { steps.append(.chapter) }
        steps.append(.seconds(fallback))
        return steps
    }

    // Stepping back within this window of a boundary goes to the previous unit, like a track's back button.
    private var restartWindow: TimeInterval {
        switch self {
        case .sentence: 1.5
        case .paragraph, .chapter, .seconds: 3
        }
    }

    static func target(
        from position: TimeInterval,
        forward: Bool,
        step: PlayerSkipStep,
        boundaries: [TimeInterval],
        duration: TimeInterval
    ) -> TimeInterval {
        let upper = duration > 0 ? duration : .greatestFiniteMagnitude
        if case .seconds(let amount) = step {
            return min(max(0, position + (forward ? amount : -amount)), upper)
        }
        let starts = boundaries.sorted()
        if forward {
            return min(starts.first { $0 > position + 0.5 } ?? position, upper)
        }
        return starts.last { $0 < position - step.restartWindow } ?? starts.first.map { min($0, position) } ?? 0
    }
}

struct PlayerResumeChoice: Identifiable, Equatable {
    enum Kind: Equatable {
        case savedPoint, lastParagraph, briefRewind, chapterStart, sleepStart, sleepStop, bookmark
    }

    let kind: Kind
    let title: String
    let position: TimeInterval
    var excerpt: String? = nil
    var id: String { "\(kind)-\(position)" }
}

struct PlayerSleepRecovery: Equatable {
    let startedAt: Date?
    var startedPosition: TimeInterval? = nil
    let stoppedAt: Date?
    let stoppedPosition: TimeInterval
    let bookmarkTitle: String?
    let bookmarkPosition: TimeInterval?
}

enum PlayerResumePlanner {
    static let longBreak: TimeInterval = 6 * 60 * 60
    static let briefRewind: TimeInterval = 30

    static func sleepRecovery(
        state: SleepTimerState?,
        bookIds: Set<String>,
        bookmarks: [Bookmark],
        sleepStarts: [PlayerSleepStart] = []
    ) -> PlayerSleepRecovery? {
        guard let state, let stopped = state.timerFiredPosition,
            let firedBookId = state.timerFiredBookId, bookIds.contains(firedBookId)
        else { return nil }
        let earlier = bookmarks
            .filter { !$0.isRemotePlaceholder && $0.mediaType != .ebook && $0.position <= stopped }
            .max { $0.position < $1.position }
        let start = sleepStarts
            .filter { start in start.position <= stopped && (state.timerFiredDate.map { start.date <= $0 } ?? true) }
            .max { $0.date < $1.date }
        return PlayerSleepRecovery(
            startedAt: state.timerStartedDate ?? start?.date,
            startedPosition: start?.position,
            stoppedAt: state.timerFiredDate,
            stoppedPosition: stopped,
            bookmarkTitle: earlier?.title,
            bookmarkPosition: earlier?.position
        )
    }

    static func choices(
        savedPosition: TimeInterval,
        lastListened: Date?,
        now: Date,
        chapters: [Chapter],
        sleep: PlayerSleepRecovery?,
        lastParagraph: PlayerNarrationMap.Passage? = nil
    ) -> [PlayerResumeChoice] {
        var result = [PlayerResumeChoice(kind: .savedPoint, title: "Where you left off", position: savedPosition)]
        if let sleep {
            if sleep.stoppedPosition < savedPosition {
                result.append(PlayerResumeChoice(kind: .sleepStop, title: "Where the sleep timer stopped", position: sleep.stoppedPosition))
            }
            if let started = sleep.startedPosition, started < savedPosition {
                result.append(PlayerResumeChoice(kind: .sleepStart, title: "Where the sleep timer started", position: started))
            }
            if let mark = sleep.bookmarkPosition, mark < savedPosition {
                result.append(PlayerResumeChoice(kind: .bookmark, title: sleep.bookmarkTitle ?? "Nearest bookmark", position: mark))
            }
        }
        if let lastListened, now.timeIntervalSince(lastListened) >= longBreak, savedPosition > 0 {
            if let lastParagraph, lastParagraph.end <= savedPosition {
                result.append(
                    PlayerResumeChoice(
                        kind: .lastParagraph,
                        title: "The last full paragraph",
                        position: lastParagraph.start,
                        excerpt: lastParagraph.text
                    )
                )
            }
            result.append(
                PlayerResumeChoice(kind: .briefRewind, title: "A brief rewind", position: max(0, savedPosition - briefRewind))
            )
            if let chapter = chapters.last(where: { $0.start < savedPosition - briefRewind }) {
                result.append(PlayerResumeChoice(kind: .chapterStart, title: "Start of this chapter", position: chapter.start))
            }
        }
        var seen = Set<Int>()
        return result.filter { $0.position <= savedPosition && seen.insert(Int($0.position.rounded())).inserted }
    }
}
