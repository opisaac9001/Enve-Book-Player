import CoreGraphics
import SwiftUI
import Testing

@testable import enve

@MainActor
struct LibraryShelfContinuityTests {
    @Test func restoringAnchorReproducesTheTileOffset() throws {
        let frame = CGRect(x: 20, y: 300, width: 100, height: 150)
        let anchor = try #require(LibraryShelfAnchor.restoringAnchor(frame: frame, viewportHeight: 750))

        #expect(anchor.y == 0.5)
        #expect(anchor.y * (750 - frame.height) == frame.minY)
    }

    @Test func restoringAnchorCoversTheViewportEdges() {
        let top = LibraryShelfAnchor.restoringAnchor(frame: CGRect(x: 0, y: 0, width: 80, height: 120), viewportHeight: 600)
        let bottom = LibraryShelfAnchor.restoringAnchor(frame: CGRect(x: 0, y: 480, width: 80, height: 120), viewportHeight: 600)

        #expect(top?.y == 0)
        #expect(bottom?.y == 1)
    }

    @Test func partlyVisibleOrOversizedTilesAreNotRestored() {
        #expect(LibraryShelfAnchor.restoringAnchor(frame: CGRect(x: 0, y: -10, width: 80, height: 120), viewportHeight: 600) == nil)
        #expect(LibraryShelfAnchor.restoringAnchor(frame: CGRect(x: 0, y: 500, width: 80, height: 120), viewportHeight: 600) == nil)
        #expect(LibraryShelfAnchor.restoringAnchor(frame: CGRect(x: 0, y: 0, width: 80, height: 600), viewportHeight: 600) == nil)
    }

    @Test func openedBookOutranksThePlayingBook() {
        let continuity = LibraryShelfContinuity()
        continuity.playingID = "playing"
        #expect(continuity.anchorID == "playing")

        continuity.open("opened")
        #expect(continuity.anchorID == "opened")
    }

    @Test func targetUsesOnlyTheCurrentAnchorsFrame() {
        let continuity = LibraryShelfContinuity()
        continuity.viewportHeight = 800
        continuity.playingID = "playing"
        continuity.record(CGRect(x: 0, y: 200, width: 100, height: 200), for: "playing")

        #expect(continuity.restoringTarget() == .init(id: "playing", anchor: UnitPoint(x: 0.5, y: 200.0 / 600)))

        continuity.open("opened")
        #expect(continuity.restoringTarget() == nil)

        continuity.record(CGRect(x: 0, y: 0, width: 100, height: 200), for: "opened")
        #expect(continuity.restoringTarget() == .init(id: "opened", anchor: UnitPoint(x: 0.5, y: 0)))
    }

    @Test func offscreenAnchorLeavesTheScrollOffsetAlone() {
        let continuity = LibraryShelfContinuity()
        continuity.viewportHeight = 800
        continuity.open("opened")
        continuity.record(CGRect(x: 0, y: 1_200, width: 100, height: 200), for: "opened")

        #expect(continuity.restoringTarget() == nil)
    }
}
