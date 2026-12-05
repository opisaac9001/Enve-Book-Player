import CoreGraphics
import Testing

@testable import enve

struct DuoClosedLandscapePlayerLayoutTests {
    @Test(arguments: [
        CGSize(width: 594, height: 466),
        CGSize(width: 594, height: 442),
        CGSize(width: 560, height: 420),
    ])
    func shortLandscapeCanvasesUnderSixHundredPlaceControlsBesideTheCover(_ size: CGSize) {
        #expect(PlayerLayoutPolicy.arrangement(for: size, usesAccessibilityType: false) == .sideBySide)
    }

    @Test(arguments: [
        CGSize(width: 550, height: 440),
        CGSize(width: 590, height: 580),
        CGSize(width: 466, height: 678),
    ])
    func narrowOrTallEnoughCanvasesStillStack(_ size: CGSize) {
        #expect(PlayerLayoutPolicy.arrangement(for: size, usesAccessibilityType: false) == .stacked)
    }

    @Test func theNarrowSideBySideTransportFitsItsColumn() {
        // sideBySideLayout: 24 pt padding each side, 28 pt between the columns; the transport is 56 + 76 + 56 pt plus
        // two gaps.
        let width = PlayerLayoutPolicy.compactSideBySideMinimumWidth
        let column = (width - 48 - 28) / 2
        let transport = 56 + 76 + 56 + 2 * PlayerLayoutPolicy.transportSpacing(sideBySideWidth: width)
        #expect(transport <= column)
        #expect(PlayerLayoutPolicy.transportSpacing(sideBySideWidth: 852) == PlayerLayoutPolicy.sideBySideTransportSpacing)
    }

    @Test func accessibilityTypeStillStacks() {
        #expect(PlayerLayoutPolicy.arrangement(for: CGSize(width: 594, height: 466), usesAccessibilityType: true) == .stacked)
    }
}
