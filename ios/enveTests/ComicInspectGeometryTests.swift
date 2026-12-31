import CoreGraphics
import Testing

@testable import enve

struct ComicInspectGeometryTests {
    @Test func actualPixelsScaleMapsOneImagePixelToOneDisplayPixel() {
        let scale = ComicInspectGeometry.actualPixelsScale(
            imagePixels: CGSize(width: 2400, height: 3600), fittedSize: CGSize(width: 400, height: 600), displayScale: 3)
        #expect(scale == 2)
        // 400 pt at 2x zoom is 800 pt, which is 2400 display pixels at 3x.
        #expect(400 * scale * 3 == 2400)

        let coarse = ComicInspectGeometry.actualPixelsScale(
            imagePixels: CGSize(width: 600, height: 900), fittedSize: CGSize(width: 400, height: 600), displayScale: 3)
        #expect(coarse == 0.5)
        #expect(ComicInspectGeometry.actualPixelsScale(imagePixels: .zero, fittedSize: .zero, displayScale: 3) == 1)
    }

    @Test func lensShowsNativePixelsUnlessTheScanIsTooCoarse() {
        #expect(ComicInspectGeometry.lensMagnification(actualPixelsScale: 3.4, zoomScale: 1) == 3.4)
        #expect(ComicInspectGeometry.lensMagnification(actualPixelsScale: 0.5, zoomScale: 1) == 2)
        #expect(ComicInspectGeometry.lensMagnification(actualPixelsScale: 3.4, zoomScale: 2.5) == 5)
    }

    @Test func lensSitsAboveTheFingerAndDropsBelowNearTheTop() {
        let bounds = CGRect(x: 0, y: 0, width: 400, height: 800)
        let lens = ComicInspectGeometry.lensSize
        let middle = ComicInspectGeometry.lensCenter(forTouch: CGPoint(x: 200, y: 500), in: bounds)
        #expect(middle.x == 200)
        #expect(middle.y + lens.height / 2 < 500)

        let top = ComicInspectGeometry.lensCenter(forTouch: CGPoint(x: 200, y: 60), in: bounds)
        #expect(top.y - lens.height / 2 > 60)

        let corner = ComicInspectGeometry.lensCenter(forTouch: CGPoint(x: 2, y: 500), in: bounds)
        #expect(corner.x - lens.width / 2 == ComicInspectGeometry.edgeMargin)
    }

    @Test func magnifiedContentPutsTheFocusedPointAtTheLensCentre() {
        let lens = ComicInspectGeometry.lensSize
        let focus = CGPoint(x: 120, y: 340)
        let origin = ComicInspectGeometry.stageOrigin(focus: focus, magnification: 3)
        #expect(origin.x + focus.x * 3 == lens.width / 2)
        #expect(origin.y + focus.y * 3 == lens.height / 2)
    }

    @Test func overviewReportsTheVisiblePartOfThePage() {
        let content = CGSize(width: 400, height: 600)
        let zoomed = ComicInspectGeometry.visibleUnitRect(
            visible: CGRect(x: 100, y: 150, width: 200, height: 300), content: content)
        #expect(zoomed == CGRect(x: 0.25, y: 0.25, width: 0.5, height: 0.5))

        let fitted = ComicInspectGeometry.visibleUnitRect(
            visible: CGRect(x: -20, y: -40, width: 440, height: 680), content: content)
        #expect(fitted == CGRect(x: 0, y: 0, width: 1, height: 1))
    }

    @Test func draggingTheOverviewCentresThatPointAndStaysOnThePage() {
        let content = CGSize(width: 400, height: 600)
        let viewport = CGSize(width: 400, height: 800)
        let centre = ComicInspectGeometry.contentOffset(
            centering: CGPoint(x: 200, y: 300), zoomScale: 2, viewport: viewport, contentSize: content)
        #expect(centre == CGPoint(x: 200, y: 200))

        let corner = ComicInspectGeometry.contentOffset(
            centering: CGPoint(x: 400, y: 600), zoomScale: 2, viewport: viewport, contentSize: content)
        #expect(corner == CGPoint(x: 400, y: 400))

        let origin = ComicInspectGeometry.contentOffset(
            centering: .zero, zoomScale: 2, viewport: viewport, contentSize: content)
        #expect(origin == .zero)
    }

    @Test func overviewKeepsThePageShapeAndSnapsToTheNearestCorner() {
        let size = ComicInspectGeometry.mapSize(content: CGSize(width: 400, height: 600))
        #expect(size.height == ComicInspectGeometry.mapExtent)
        #expect(abs(size.width / size.height - 400.0 / 600.0) < 0.0001)
        #expect(ComicInspectGeometry.mapSize(content: .zero) == .zero)

        let bounds = CGRect(x: 0, y: 40, width: 400, height: 760)
        let margin = ComicInspectGeometry.edgeMargin
        #expect(ComicInspectGeometry.corner(nearest: CGPoint(x: 30, y: 700), in: bounds) == .bottomLeading)
        #expect(ComicInspectGeometry.corner(nearest: CGPoint(x: 390, y: 60), in: bounds) == .topTrailing)
        #expect(
            ComicInspectGeometry.mapOrigin(corner: .bottomTrailing, mapSize: size, in: bounds)
                == CGPoint(x: 400 - margin - size.width, y: 800 - margin - size.height))
        #expect(ComicInspectGeometry.mapOrigin(corner: .topLeading, mapSize: size, in: bounds) == CGPoint(x: margin, y: 40 + margin))

        var corner = ComicOverviewCorner.topLeading
        for _ in ComicOverviewCorner.allCases { corner = corner.next }
        #expect(corner == .topLeading)
    }
}
