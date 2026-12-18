import Foundation
import Testing
@testable import enve

@MainActor
struct ReaderPageStripTests {
    @Test func previewSkipsHiddenAndNonReadingText() {
        let document = "<html><head><title>Spoiler</title></head><body><p>All <em>aboard!</em></p><nav>Index</nav><p hidden='hidden'>Secret</p><p>Next stop.</p></body></html>"
        #expect(ReaderPassageText.extract(from: Data(document.utf8)) == "All aboard! Next stop.")
        #expect(ReaderPassageText.extract(from: Data("<body>Incomplete".utf8)) == nil)
        #expect(ReaderPassageText.passage(in: "Short", progress: 1) == "Short")
        #expect(ReaderPassageText.passage(in: String(repeating: "word ", count: 80) + "end", progress: 1).hasSuffix("end"))
    }

    @Test func momentumChangesOnlyTheFan() {
        var drag = ReaderStripDrag(x: 25, width: 100, reversed: true)
        drag.sampleVelocity(-5_000)
        let peak = drag.momentum
        #expect(peak > 0 && peak <= 1)
        drag.sampleVelocity(0)
        #expect(drag.momentum < peak)
        #expect(drag.fraction == 0.75)
    }

    @Test func leavesRespectDistanceAndDirection() {
        #expect(ReaderLanding(pages: 0, reversed: false, scrolling: false) == nil)
        #expect(ReaderLanding(pages: 1, reversed: false, scrolling: false)?.count == 1)
        #expect(ReaderLanding(pages: 8, reversed: false, scrolling: false)?.count == 4)
        #expect(ReaderLanding(pages: 100, reversed: false, scrolling: false)?.count == 5)
        #expect(ReaderLanding(pages: 100, reversed: false, scrolling: true)?.count == 1)
        #expect(ReaderLanding(pages: -3, reversed: true, scrolling: false)?.fromRight == true)
        #expect(ReaderLanding(pages: 3, reversed: true, scrolling: false)?.fromRight == false)
    }

    @Test func changingSpeedPreservesPositionAndUsesRelativeMovement() {
        var drag = ReaderStripDrag(x: 50, width: 200, reversed: false)
        drag.move(to: 50, rise: 160, width: 200, reversed: false)
        #expect(drag.fraction == 0.25)
        #expect(drag.speed == 0.1)
        drag.move(to: 150, rise: 160, width: 200, reversed: false)
        #expect(abs(drag.fraction - 0.30) < 0.0001)
        drag.move(to: 150, rise: 0, width: 200, reversed: false)
        #expect(abs(drag.fraction - 0.30) < 0.0001)
        drag.move(to: 250, rise: 52, width: 200, reversed: false)
        #expect(abs(drag.fraction - 0.55) < 0.0001)
    }

    @Test func reversedAndClamped() {
        var drag = ReaderStripDrag(x: 90, width: 100, reversed: true)
        drag.move(to: 50, rise: 104, width: 100, reversed: true)
        #expect(abs(drag.fraction - 0.2) < 0.0001)
        drag.move(to: -100, rise: 0, width: 100, reversed: true)
        #expect(drag.fraction == 1)
        drag.move(to: 150, rise: 0, width: 100, reversed: true)
        #expect(drag.fraction == 0)
        drag.move(to: 40, rise: 0, width: 0, reversed: true)
        #expect(drag.fraction == 0)
    }
}
