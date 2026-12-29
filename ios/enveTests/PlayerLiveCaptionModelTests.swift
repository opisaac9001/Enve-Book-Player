import Foundation
import Testing

@testable import enve

@MainActor
struct PlayerLiveCaptionModelTests {
    private let planner = LiveCaptionPlanner()

    private func segment(_ start: TimeInterval, _ end: TimeInterval, _ text: String, track: Int = 0) -> TranscriptSegment {
        TranscriptSegment(
            id: "b|\(track)|\(start)", bookStableId: "b", chapterId: nil, trackIndex: track,
            startTime: start, endTime: end, text: text, confidence: nil, isFinal: true
        )
    }

    @Test func firstWindowStartsJustBeforePlayhead() {
        #expect(planner.nextWindow(playhead: 100, covered: [], duration: 3600) == 97..<127)
        #expect(planner.nextWindow(playhead: 1, covered: [], duration: 3600) == 0..<30)
    }

    @Test func nextWindowContinuesAfterCoverageAndStopsAtLookahead() {
        #expect(planner.nextWindow(playhead: 100, covered: [97..<127], duration: 3600) == 127..<157)
        #expect(planner.nextWindow(playhead: 100, covered: [97..<127, 127..<160], duration: 3600) == nil)
    }

    @Test func windowFillsGapBeforeLaterCoverageAndClampsToDuration() {
        #expect(planner.nextWindow(playhead: 100, covered: [120..<150], duration: 3600) == 97..<120)
        #expect(planner.nextWindow(playhead: 100, covered: [], duration: 110) == 97..<110)
        #expect(planner.nextWindow(playhead: 109.5, covered: [97..<110], duration: 110) == nil)
    }

    @Test func subsecondGapsCountAsCovered() {
        #expect(planner.nextWindow(playhead: 100, covered: [97..<127, 127.5..<157], duration: 3600) == 157..<187)
    }

    @Test func unknownDurationDoesNotBlockPlanning() {
        #expect(planner.nextWindow(playhead: 10, covered: [], duration: 0) == 7..<37)
    }

    @Test func cacheEvictsWindowsFarFromPlayhead() {
        var cache = LiveCaptionCache()
        cache.insert(0..<30, segments: [segment(1, 4, "Early")])
        cache.insert(300..<330, segments: [segment(301, 304, "Later")])
        cache.evict(around: 310)
        #expect(cache.ranges == [300..<330])
        #expect(cache.segments.map(\.text) == ["Later"])
    }

    @Test func cacheBoundsWindowCountByDistance() {
        var cache = LiveCaptionCache()
        cache.retainBehind = 1000
        cache.retainAhead = 1000
        cache.maximumWindows = 2
        cache.insert(0..<10, segments: [])
        cache.insert(10..<20, segments: [])
        cache.insert(90..<100, segments: [])
        cache.evict(around: 12)
        #expect(cache.ranges == [0..<10, 10..<20])
    }

    @Test func cacheReplacesOverlappingWindowAndFindsActiveSegment() {
        var cache = LiveCaptionCache()
        cache.insert(0..<30, segments: [segment(1, 4, "Old")])
        cache.insert(0..<30, segments: [segment(2, 5, "First line"), segment(8, 11, "Second line")])
        #expect(cache.segments.map(\.text) == ["First line", "Second line"])
        #expect(cache.activeSegment(at: 9)?.text == "Second line")
        #expect(cache.activeSegment(at: 5.5)?.text == "First line")
        #expect(cache.activeSegment(at: 7) == nil)
    }

    @Test func resourceConstraintPausesForHeatAndLowPower() {
        #expect(LiveCaptionPause.resourceConstraint(thermal: .serious, lowPower: false) == .temperature)
        #expect(LiveCaptionPause.resourceConstraint(thermal: .critical, lowPower: true) == .temperature)
        #expect(LiveCaptionPause.resourceConstraint(thermal: .fair, lowPower: true) == .lowPower)
        #expect(LiveCaptionPause.resourceConstraint(thermal: .nominal, lowPower: false) == nil)
    }

    @Test func runPublishesWindowSegmentsAndStopsOnFailure() async {
        let model = PlayerLiveCaptionModel(resourceConstraint: { nil })
        model.updatePlayhead(100)
        let recorder = WindowRecorder()
        let first = segment(101, 104, "Call me Ishmael.")
        await model.run(duration: 3600) { start, end in
            recorder.ranges.append(start..<end)
            guard recorder.ranges.count == 1 else { throw AudiobookTimelineError.downloadRequired }
            return [first]
        }
        #expect(recorder.ranges == [97..<127, 127..<157])
        #expect(model.segments.map(\.text) == ["Call me Ishmael."])
        #expect(model.activeSegmentID(at: 102) == first.id)
        #expect(model.phase == .failed(AudiobookTimelineError.downloadRequired.localizedDescription))
    }

    @Test func runWaitsWhileDeviceIsConstrained() async {
        let model = PlayerLiveCaptionModel(resourceConstraint: { .lowPower })
        let recorder = WindowRecorder()
        let task = Task {
            await model.run(duration: 3600) { start, end in
                recorder.ranges.append(start..<end)
                return []
            }
        }
        while model.phase == .preparing { await Task.yield() }
        #expect(model.phase == .paused(.lowPower))
        task.cancel()
        await task.value
        #expect(recorder.ranges.isEmpty)
    }
}

@MainActor
private final class WindowRecorder {
    var ranges: [Range<TimeInterval>] = []
}
