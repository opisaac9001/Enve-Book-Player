import CoreGraphics
import Testing
import UIKit

@testable import enve

@MainActor
@Suite(.serialized, .timeLimit(.minutes(1)))
struct ReaderCurlStressTests {
    @Test func aBurstOfTapsMovesExactlyOncePerTapAndStopsAtTheBookEdge() async {
        let animator = ReaderPageTurnAnimator()
        var position = 0
        var calls = 0
        let lastPage = 9
        func step() -> Bool {
            calls += 1
            guard position < lastPage else { return false }
            position += 1
            return true
        }
        let moved = await animator.turn(in: nil, forward: true) { _ in
            for _ in 0..<30 {
                let queued = await animator.turn(in: nil, forward: true) { _ in step() }
                #expect(queued)
            }
            return step()
        }
        #expect(moved)
        #expect(position == lastPage)
        #expect(calls == lastPage + 1)
        #expect(animator.queuedMoveCount == 0)
        #expect(!animator.isMoving)
        #expect(!animator.isTurning)
    }

    @Test func concurrentTurnsNeverGhostOrDropAMove() async {
        let animator = ReaderPageTurnAnimator()
        let counter = Counter()
        let turns = 40
        let requests = (0..<turns).map { _ in
            Task { @MainActor in
                await animator.turn(in: nil, forward: true) { _ in
                    await Task.yield()
                    counter.value += 1
                    return true
                }
            }
        }
        var results: [Bool] = []
        for request in requests { results.append(await request.value) }
        #expect(results.count == turns)
        #expect(results.allSatisfy { $0 })
        #expect(counter.value == turns)
        #expect(animator.queuedMoveCount == 0)
        #expect(!animator.isMoving)
    }

    @MainActor
    private final class Counter {
        var value = 0
    }

    @Test func everyTuningLandsInsideThePageForEveryRelease() {
        var generator = SystemRandomNumberGenerator()
        let size = CGSize(width: 320, height: 540)
        for iteration in 0..<400 {
            let tuning = ReaderCurlTuning(
                speed: .random(in: ReaderCurlTuning.speedRange, using: &generator),
                stiffness: .random(in: 0...1, using: &generator),
                dragSensitivity: .random(in: ReaderCurlTuning.sensitivityRange, using: &generator),
                cornerLift: .random(in: 0...1, using: &generator)
            )
            let layout = ReaderCurlLeafLayout(
                size: size, spine: iteration.isMultiple(of: 3) ? size.width / 2 : 0,
                isRightToLeft: iteration.isMultiple(of: 2), forward: iteration.isMultiple(of: 5), tuning: tuning
            )
            let translation = CGPoint(x: .random(in: -900...900, using: &generator), y: .random(in: -300...300, using: &generator))
            let corner: ReaderCurlGeometry.Corner = iteration.isMultiple(of: 4) ? .top : .bottom
            let start = layout.tracking(translation: translation, corner: corner)
            let motion = ReaderCurlMotion(
                layout: layout, from: start, committing: .random(using: &generator),
                velocityX: .random(in: -4000...4000, using: &generator), pace: .random(in: 0.3...1, using: &generator)
            )
            #expect(motion.duration >= 0)
            #expect(motion.duration < 2)
            for step in 0...24 {
                let geometry = motion.geometry(at: CGFloat(step) / 24)
                #expect((0...1).contains(geometry.progress))
                #expect(hypot(geometry.tip.x, geometry.tip.y - geometry.cornerPoint.y) <= layout.leafSize.width + 0.5)
            }
            #expect(motion.geometry(at: 1) == motion.end)
        }
    }

    @Test func rapidSettlesCompleteExactlyOnceEach() {
        let size = CGSize(width: 200, height: 320)
        let tunings = [
            ReaderCurlTuning.standard,
            ReaderCurlTuning(speed: 2, stiffness: 1, haptics: true, reverseTexture: false, fingerShadow: false),
            ReaderCurlTuning(speed: 0.5, stiffness: 0, dragSensitivity: 1.5, cornerLift: 1),
        ]
        for tuning in tunings {
            let layout = ReaderCurlLeafLayout(size: size, isRightToLeft: false, tuning: tuning)
            let view = ReaderCurlView(
                frame: CGRect(origin: .zero, size: size), layout: layout, paper: .white,
                geometry: layout.initialGeometry(corner: .bottom)
            )
            var completions = 0
            for turn in 0..<60 {
                view.apply(layout.tracking(translation: CGPoint(x: -CGFloat(turn % 30) * 8, y: 0), corner: .bottom), touching: true)
                view.settle(committing: turn.isMultiple(of: 2), velocityX: -800, pace: 0.45) { completions += 1 }
                view.finishSettle()
                view.finishSettle()
                #expect(!view.isSettling)
            }
            #expect(completions == 60)
            view.invalidate()
        }
    }
}
