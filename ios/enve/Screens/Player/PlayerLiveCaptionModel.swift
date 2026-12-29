import Foundation

struct LiveCaptionPlanner {
    var windowLength: TimeInterval = 30
    var leadIn: TimeInterval = 3
    var lookahead: TimeInterval = 60
    var minimumLength: TimeInterval = 1

    func nextWindow(playhead: TimeInterval, covered: [Range<TimeInterval>], duration: TimeInterval) -> Range<TimeInterval>? {
        let limit = duration > 0 ? duration : .infinity
        let horizon = min(playhead + lookahead, limit)
        let sorted = covered.sorted { $0.lowerBound < $1.lowerBound }
        var cursor = max(0, playhead - leadIn)
        for range in sorted {
            if range.upperBound <= cursor { continue }
            if range.lowerBound > cursor + minimumLength { break }
            cursor = max(cursor, range.upperBound)
        }
        guard horizon - cursor >= minimumLength else { return nil }
        let nextCovered = sorted.first { $0.lowerBound > cursor }?.lowerBound ?? .infinity
        let end = min(cursor + windowLength, nextCovered, limit)
        return end - cursor >= minimumLength ? cursor..<end : nil
    }
}

struct LiveCaptionCache {
    struct Window: Equatable {
        let range: Range<TimeInterval>
        let segments: [TranscriptSegment]
    }

    var retainBehind: TimeInterval = 120
    var retainAhead: TimeInterval = 150
    var maximumWindows = 12
    private(set) var windows: [Window] = []
    private(set) var segments: [TranscriptSegment] = []

    var ranges: [Range<TimeInterval>] { windows.map(\.range) }

    mutating func insert(_ range: Range<TimeInterval>, segments windowSegments: [TranscriptSegment]) {
        windows.removeAll { $0.range.overlaps(range) }
        windows.append(Window(range: range, segments: windowSegments))
        windows.sort { $0.range.lowerBound < $1.range.lowerBound }
        segments = TranscriptSegmentNormalizer.normalize(windows.flatMap(\.segments))
    }

    mutating func evict(around playhead: TimeInterval) {
        let kept = (playhead - retainBehind)..<(playhead + retainAhead)
        windows.removeAll { !$0.range.overlaps(kept) }
        if windows.count > maximumWindows {
            let farthest = windows
                .sorted { distance($0.range, playhead) > distance($1.range, playhead) }
                .prefix(windows.count - maximumWindows)
                .map(\.range)
            windows.removeAll { farthest.contains($0.range) }
        }
        segments = TranscriptSegmentNormalizer.normalize(windows.flatMap(\.segments))
    }

    func activeSegment(at time: TimeInterval, tolerance: TimeInterval = 1) -> TranscriptSegment? {
        segments.last { $0.startTime <= time && time < $0.endTime + tolerance }
    }

    private func distance(_ range: Range<TimeInterval>, _ time: TimeInterval) -> TimeInterval {
        range.contains(time) ? 0 : min(abs(range.lowerBound - time), abs(range.upperBound - time))
    }
}

enum LiveCaptionPause: Equatable {
    case temperature
    case lowPower
    case busy

    var message: String {
        switch self {
        case .temperature: "Captions paused while your device cools down."
        case .lowPower: "Captions paused in Low Power Mode."
        case .busy: "Captions will resume when another transcription finishes."
        }
    }

    static func resourceConstraint(thermal: ProcessInfo.ThermalState, lowPower: Bool) -> LiveCaptionPause? {
        if thermal == .serious || thermal == .critical { return .temperature }
        return lowPower ? .lowPower : nil
    }
}

@MainActor
@Observable
final class PlayerLiveCaptionModel {
    enum Phase: Equatable {
        case preparing
        case listening
        case paused(LiveCaptionPause)
        case failed(String)
    }

    typealias Transcribe = @MainActor (TimeInterval, TimeInterval) async throws -> [TranscriptSegment]

    private(set) var phase: Phase = .preparing
    private(set) var segments: [TranscriptSegment] = []

    @ObservationIgnored private let planner = LiveCaptionPlanner()
    @ObservationIgnored private var cache = LiveCaptionCache()
    @ObservationIgnored private var playhead: TimeInterval = 0
    @ObservationIgnored private var inFlight: (range: Range<TimeInterval>, task: Task<[TranscriptSegment], any Error>)?
    @ObservationIgnored private let resourceConstraint: () -> LiveCaptionPause?

    init(resourceConstraint: @escaping () -> LiveCaptionPause? = {
        LiveCaptionPause.resourceConstraint(
            thermal: ProcessInfo.processInfo.thermalState,
            lowPower: ProcessInfo.processInfo.isLowPowerModeEnabled
        )
    }) {
        self.resourceConstraint = resourceConstraint
    }

    func activeSegmentID(at time: TimeInterval) -> String? {
        cache.activeSegment(at: time)?.id
    }

    func updatePlayhead(_ time: TimeInterval) {
        playhead = time
        guard let inFlight else { return }
        let relevant = max(0, time - planner.leadIn)..<(time + planner.lookahead)
        if !inFlight.range.overlaps(relevant) {
            inFlight.task.cancel()
        }
    }

    func run(duration: TimeInterval, transcribe: @escaping Transcribe) async {
        cache = LiveCaptionCache()
        segments = []
        phase = .preparing
        while !Task.isCancelled {
            if let pause = resourceConstraint() {
                phase = .paused(pause)
                try? await Task.sleep(for: .seconds(10))
                continue
            }
            guard let range = planner.nextWindow(playhead: playhead, covered: cache.ranges, duration: duration) else {
                if phase != .listening { phase = .listening }
                try? await Task.sleep(for: .seconds(1))
                continue
            }
            let task = Task { try await transcribe(range.lowerBound, range.upperBound) }
            inFlight = (range, task)
            let result = await withTaskCancellationHandler {
                await task.result
            } onCancel: {
                task.cancel()
            }
            inFlight = nil
            guard !Task.isCancelled else { return }
            switch result {
            case .success(let windowSegments):
                cache.insert(range, segments: windowSegments)
                cache.evict(around: playhead)
                segments = cache.segments
                phase = .listening
            case .failure where task.isCancelled:
                continue
            case .failure(let error as AudiobookTranscriptionError) where error == .transcriptionBusy:
                phase = .paused(.busy)
                try? await Task.sleep(for: .seconds(3))
            case .failure(let error):
                phase = .failed(error.localizedDescription)
                return
            }
        }
    }
}
