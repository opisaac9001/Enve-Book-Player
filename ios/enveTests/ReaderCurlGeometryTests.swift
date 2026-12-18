import CoreGraphics
import PDFKit
import Testing
import UIKit

@testable import enve

@MainActor
@Suite(.serialized)
struct ReaderCurlGeometryTests {
    private let size = CGSize(width: 300, height: 500)

    @Test func flatPageShowsOnlyTheFrontWithoutAFold() {
        let geometry = ReaderCurlGeometry.flat(size: size, corner: .bottom)
        #expect(!geometry.isFolded)
        #expect(geometry.progress == 0)
        #expect(geometry.frontPolygon.count == 4)
        #expect(geometry.foldedPolygon.isEmpty)
        #expect(geometry.flapPolygon.isEmpty)
    }

    @Test func turnedPageHasLeftTheViewportEntirely() {
        let geometry = ReaderCurlGeometry.turned(size: size, corner: .top)
        #expect(geometry.progress == 1)
        #expect(area(geometry.frontPolygon) < 0.5)
        #expect(geometry.flapPolygon.allSatisfy { $0.x <= 0.001 })
    }

    @Test func liftedCornerFoldsOntoTheFingerAcrossTheCrease() {
        let finger = CGPoint(x: 180, y: 420)
        let geometry = ReaderCurlGeometry(size: size, corner: .bottom, tip: finger)
        #expect(geometry.tip == finger)
        #expect(geometry.isFolded)
        let flap = geometry.flapPolygon
        #expect(flap.contains { hypot($0.x - finger.x, $0.y - finger.y) < 0.001 })
        let pageArea = size.width * size.height
        #expect(abs(area(geometry.frontPolygon) + area(geometry.foldedPolygon) - pageArea) < 0.5)
        #expect(abs(area(flap) - area(geometry.foldedPolygon)) < 0.5)
    }

    @Test func diagonalDragKeepsTheTouchedCorner() {
        #expect(ReaderCurlGeometry.corner(forTouchAt: CGPoint(x: 290, y: 40), in: size) == .top)
        #expect(ReaderCurlGeometry.corner(forTouchAt: CGPoint(x: 290, y: 460), in: size) == .bottom)
        let geometry = ReaderCurlGeometry(size: size, corner: .top, tip: CGPoint(x: 200, y: 60))
        #expect(geometry.foldedPolygon.contains { $0 == CGPoint(x: 300, y: 0) })
    }

    @Test func leafCannotTearAwayFromTheBinding() {
        let geometry = ReaderCurlGeometry(size: size, corner: .bottom, tip: CGPoint(x: -900, y: -400))
        let binding = CGPoint(x: 0, y: size.height)
        #expect(hypot(geometry.tip.x - binding.x, geometry.tip.y - binding.y) <= size.width + 0.001)
        #expect(hypot(geometry.tip.x, geometry.tip.y) <= hypot(size.width, size.height) + 0.001)
    }

    @Test func angledDragsInEitherDirectionCanStartATurnButVerticalDragsCannot() {
        for sign: CGFloat in [-1, 1] {
            #expect(ReaderCurlLeafLayout.isTurnDirection(CGPoint(x: 3 * sign, y: 2)))
            #expect(!ReaderCurlLeafLayout.isTurnDirection(CGPoint(x: 12 * sign, y: -80)))
            #expect(ReaderCurlLeafLayout.isTurnDirection(CGPoint(x: 20 * sign, y: -23)))
            #expect(ReaderCurlLeafLayout.isTurnDirection(CGPoint(x: 20 * sign, y: 23)))
        }
    }

    @Test func aStraightSwipeLiftsTheCornerAndTracksTheWholeDragInEitherDirection() {
        for rtl in [true, false] {
            for forward in [true, false] {
                let leaf = ReaderCurlLeafLayout(size: size, isRightToLeft: rtl, forward: forward)
                let dx: CGFloat = rtl == forward ? 150 : -150
                let halfway = leaf.tracking(translation: CGPoint(x: dx, y: 0), corner: .bottom)
                #expect(halfway.progress == 0.5)
                #expect(halfway.tip.y < size.height)
                #expect(leaf.display(halfway.foldMidpoint).x == size.width / 2)
                #expect(leaf.display(halfway.cornerPoint).x == (dx < 0 ? size.width : 0))
                let reverse = leaf.display(halfway.cornerPoint).applying(leaf.backTransform(for: halfway))
                #expect(hypot(reverse.x - leaf.display(halfway.tip).x, reverse.y - halfway.tip.y) < 0.001)
            }
        }
    }

    @Test func flicksCarryVelocityAndNeverOvershootTheBinding() {
        let leaf = ReaderCurlLeafLayout(size: size, isRightToLeft: false)
        let start = leaf.tracking(translation: CGPoint(x: -90, y: 45), corner: .top)
        let slow = ReaderCurlMotion(layout: leaf, from: start, committing: true, velocityX: 0)
        let flick = ReaderCurlMotion(layout: leaf, from: start, committing: true, velocityX: -2400)
        #expect(flick.duration < slow.duration)
        #expect(flick.geometry(at: 0.1).progress > slow.geometry(at: 0.1).progress)
        for motion in [slow, flick] {
            #expect(motion.geometry(at: 0) == start)
            var progress = start.progress
            for frame in 1...60 {
                let next = motion.geometry(at: CGFloat(frame) / 60)
                #expect(next.progress >= progress)
                progress = next.progress
            }
            #expect(motion.geometry(at: 1) == .turned(size: size, corner: .top))
        }
    }

    @Test func cancelReturnsToTheStartingLeafForSinglePagesAndSpreads() {
        for spine in [CGFloat.zero, size.width / 2] {
            for forward in [true, false] {
                let leaf = ReaderCurlLeafLayout(size: size, spine: spine, isRightToLeft: false, forward: forward)
                let start = leaf.tracking(translation: CGPoint(x: forward ? -30 : 30, y: 0), corner: .top)
                let cancel = ReaderCurlMotion(layout: leaf, from: start, committing: false, velocityX: 0)
                #expect(cancel.geometry(at: 1) == leaf.initialGeometry(corner: .top))
                #expect(cancel.duration < 0.2)
            }
        }
    }

    @Test func releaseFollowsTravelUnlessAFlickOverrides() {
        #expect(!ReaderCurlReleasePolicy.completes(travel: 0.1, velocity: 0))
        #expect(ReaderCurlReleasePolicy.completes(travel: 0.3, velocity: 0))
        #expect(ReaderCurlReleasePolicy.completes(travel: 0.05, velocity: 800))
        #expect(!ReaderCurlReleasePolicy.completes(travel: 0.6, velocity: -400))
    }

    @Test func curlStaysOffForScrollingRightToLeftSpreadsAndUntilEnabled() throws {
        let renderer = UIGraphicsPDFRenderer(bounds: CGRect(origin: .zero, size: size))
        let data = renderer.pdfData { context in
            for _ in 0..<3 { context.beginPage() }
        }
        let document = try #require(PDFDocument(data: data))
        let paged = PDFReaderController(document: document, initialPageIndex: 0, scrollEnabled: false,
            layout: PDFReadingLayout(), onPageChange: { _ in }, onTap: { _, _ in })
        #expect(!paged.isInteractiveCurlAvailable)
        paged.isInteractiveCurlEnabled = true
        #expect(!paged.isInteractiveTurnActive)
        paged.retireInteractiveTurn()
        #expect(!paged.isInteractiveTurnActive)

        let scrolling = PDFReaderController(document: document, initialPageIndex: 0, scrollEnabled: true,
            layout: PDFReadingLayout(), onPageChange: { _ in }, onTap: { _, _ in })
        scrolling.isInteractiveCurlEnabled = true
        #expect(!scrolling.isInteractiveCurlAvailable)

        var spreadLayout = PDFReadingLayout()
        spreadLayout.twoPageEnabled = true
        let spread = PDFReaderController(document: document, initialPageIndex: 0, scrollEnabled: false,
            layout: spreadLayout, onPageChange: { _ in }, onTap: { _, _ in })
        spread.isInteractiveCurlEnabled = true
        spread.isRightToLeft = true
        #expect(!spread.isInteractiveCurlAvailable)
    }

    @Test func singleLeafTurnsAboutTheBindingEdgeAndMirrorsForRightToLeft() {
        let ltr = ReaderCurlLeafLayout(size: size, isRightToLeft: false)
        #expect(!ltr.isSpread)
        #expect(ltr.leafSize == size)
        #expect(ltr.display(CGPoint(x: 40, y: 70)) == CGPoint(x: 40, y: 70))

        let rtl = ReaderCurlLeafLayout(size: size, isRightToLeft: true)
        #expect(rtl.display(CGPoint(x: 40, y: 70)) == CGPoint(x: 260, y: 70))
        #expect(rtl.leafPoint(fromDisplay: CGPoint(x: 260, y: 70)) == CGPoint(x: 40, y: 70))
    }

    @Test func spreadLeafTurnsAboutTheSpineAndKeepsTheFacingPageStill() {
        let wide = CGSize(width: 600, height: 500)
        let ltr = ReaderCurlLeafLayout(size: wide, spine: 300, isRightToLeft: false)
        #expect(ltr.isSpread)
        #expect(ltr.leafSize == CGSize(width: 300, height: 500))
        #expect(ltr.stationaryRect == CGRect(x: 0, y: 0, width: 300, height: 500))
        #expect(ltr.leafRect == CGRect(x: 300, y: 0, width: 300, height: 500))
        #expect(ltr.display(.zero) == CGPoint(x: 300, y: 0))

        let rtl = ReaderCurlLeafLayout(size: wide, spine: 240, isRightToLeft: true)
        #expect(rtl.stationaryRect == CGRect(x: 360, y: 0, width: 240, height: 500))
        #expect(rtl.leafRect == CGRect(x: 0, y: 0, width: 360, height: 500))
        #expect(rtl.display(.zero) == CGPoint(x: 360, y: 0))
        #expect(rtl.display(CGPoint(x: 360, y: 0)) == .zero)
    }

    @Test func turnedSpreadLeafShowsTheFollowingPageExactlyWhereItRests() {
        for isRightToLeft in [false, true] {
            let leaf = ReaderCurlLeafLayout(size: CGSize(width: 600, height: 500), spine: 300, isRightToLeft: isRightToLeft)
            let turned = ReaderCurlGeometry.turned(size: leaf.leafSize, corner: .bottom)
            #expect(isIdentity(leaf.backTransform(for: turned)))
            let turnedFlap = turned.flapPolygon.map(leaf.display)
            #expect(turnedFlap.allSatisfy { leaf.stationaryRect.insetBy(dx: -0.5, dy: -0.5).contains($0) })
        }
    }

    @Test func liftedSpreadLeafCarriesTheReversePageUnmirrored() {
        for isRightToLeft in [false, true] {
            let leaf = ReaderCurlLeafLayout(size: CGSize(width: 600, height: 500), spine: 300, isRightToLeft: isRightToLeft)
            let geometry = ReaderCurlGeometry(size: leaf.leafSize, corner: .bottom, tip: CGPoint(x: 120, y: 380))
            let transform = leaf.backTransform(for: geometry)
            #expect(abs(transform.a * transform.d - transform.b * transform.c - 1) < 0.0001)
            // The lifted corner's reverse is the facing page's outer corner once the leaf lands.
            let landedCorner = leaf.display(CGPoint(x: -geometry.cornerPoint.x, y: geometry.cornerPoint.y))
            let shown = landedCorner.applying(transform)
            let tip = leaf.display(geometry.tip)
            #expect(hypot(shown.x - tip.x, shown.y - tip.y) < 0.001)
        }
    }

    @Test func referenceZoomCarriesOnlyBetweenSimilarPages() throws {
        let zoom = ReaderReferenceZoom(scale: 2, anchor: CGPoint(x: 0.25, y: 0.4), pageSize: CGSize(width: 612, height: 792))
        let carried = try #require(zoom.carried(to: CGSize(width: 610, height: 790)))
        #expect(carried.scale == 2)
        #expect(carried.anchor == zoom.anchor)
        #expect(zoom.carried(to: CGSize(width: 792, height: 612)) == nil)
        #expect(zoom.carried(to: CGSize(width: 1224, height: 1584)) == nil)
        let unzoomed = ReaderReferenceZoom(scale: 1, anchor: zoom.anchor, pageSize: zoom.pageSize)
        #expect(unzoomed.carried(to: zoom.pageSize) == nil)
    }

    @Test func referenceZoomRestoresTheSameSpotWithinTheScrollableRange() {
        let viewport = CGSize(width: 400, height: 600)
        let content = CGSize(width: 1000, height: 1500)
        let anchor = ReaderReferenceZoom.anchor(contentOffset: CGPoint(x: 300, y: 450), viewport: viewport, contentSize: content)
        let zoom = ReaderReferenceZoom(scale: 2.5, anchor: anchor, pageSize: content)
        #expect(zoom.contentOffset(contentSize: content, viewport: viewport) == CGPoint(x: 300, y: 450))

        let corner = ReaderReferenceZoom(scale: 2.5, anchor: CGPoint(x: 1, y: 0), pageSize: content)
        let clamped = corner.contentOffset(contentSize: content, viewport: viewport, leading: CGPoint(x: 0, y: 20))
        #expect(clamped == CGPoint(x: 600, y: -20))
    }

    @Test func turnsRequestedMidMoveLandInOrderAfterIt() async {
        let animator = ReaderPageTurnAnimator()
        let log = TurnLog()
        let first = Task {
            await animator.turn(in: nil, forward: true) { _ in
                await withCheckedContinuation { log.release = $0 }
                log.order.append(1)
                return true
            }
        }
        while log.release == nil { await Task.yield() }
        #expect(animator.isMoving)
        let accepted = await animator.turn(in: nil, forward: true) { _ in
            log.order.append(2)
            return true
        }
        #expect(accepted)
        #expect(animator.queuedMoveCount == 1)
        log.release?.resume()
        #expect(await first.value)
        #expect(log.order == [1, 2])
        #expect(animator.queuedMoveCount == 0)
        #expect(!animator.isMoving)
    }

    private func isIdentity(_ transform: CGAffineTransform) -> Bool {
        abs(transform.a - 1) < 0.0001 && abs(transform.b) < 0.0001 && abs(transform.c) < 0.0001
            && abs(transform.d - 1) < 0.0001 && abs(transform.tx) < 0.001 && abs(transform.ty) < 0.001
    }

    @Test func retiringAnIdleAnimatorIsHarmlessAndTurnsStillMove() async {
        let animator = ReaderPageTurnAnimator()
        animator.retire()
        var calls = 0
        let moved = await animator.turn(in: nil, forward: true) { _ in
            calls += 1
            return true
        }
        #expect(moved)
        #expect(calls == 1)
        #expect(!animator.isMoving)
    }

    private func area(_ polygon: [CGPoint]) -> CGFloat {
        guard polygon.count >= 3 else { return 0 }
        var sum: CGFloat = 0
        for index in polygon.indices {
            let a = polygon[index]
            let b = polygon[(index + 1) % polygon.count]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2
    }
}

@MainActor
private final class TurnLog {
    var order: [Int] = []
    var release: CheckedContinuation<Void, Never>?
}
