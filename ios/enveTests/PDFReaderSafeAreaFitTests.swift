import Foundation
import PDFKit
import Testing
import UIKit

@testable import enve

@MainActor
struct PDFReaderSafeAreaFitTests {
    @Test func theFirstSpreadFitsInsideTheSafeArea() throws {
        let (controller, window) = try Self.host(layout: PDFReadingLayout(twoPageEnabled: true),
            size: CGSize(width: 1100, height: 669), insets: UIEdgeInsets(top: 0, left: 0, bottom: 34, right: 0))
        defer { window.isHidden = true }
        let pdfView = try #require(controller.view.subviews.compactMap { $0 as? PDFView }.first)
        let safe = pdfView.bounds.inset(by: pdfView.safeAreaInsets).size
        #expect(pdfView.safeAreaInsets.bottom >= 34)
        // Two 300 x 400 pages side by side: the pair is 600 x 400.
        let fit = min(safe.width / 600, safe.height / 400)
        #expect(fit < min(pdfView.bounds.width / 600, pdfView.bounds.height / 400), "the safe area must change the fit")
        #expect(abs(pdfView.scaleFactor - fit) <= fit * 0.005, "scale \(pdfView.scaleFactor), safe-area fit \(fit), bounds \(pdfView.bounds.size)")
        #expect(400 * pdfView.scaleFactor <= safe.height + 0.5)
    }

    @Test func theFitMatchesPDFKitsOwnSizeToFitWithSideInsets() throws {
        let (controller, window) = try Self.host(layout: PDFReadingLayout(), size: CGSize(width: 500, height: 900),
            insets: UIEdgeInsets(top: 0, left: 40, bottom: 34, right: 40))
        defer { window.isHidden = true }
        let pdfView = try #require(controller.view.subviews.compactMap { $0 as? PDFView }.first)
        // One 300 x 400 page, fitted by width.
        #expect(abs(pdfView.scaleFactor - pdfView.scaleFactorForSizeToFit) <= 0.01,
            "scale \(pdfView.scaleFactor), PDFKit size-to-fit \(pdfView.scaleFactorForSizeToFit), safe \(pdfView.safeAreaInsets)")
    }

    @Test func aSafeAreaChangeAloneKeepsTheReadersZoom() throws {
        let (controller, window) = try Self.host(layout: PDFReadingLayout(), size: CGSize(width: 500, height: 900),
            insets: UIEdgeInsets(top: 0, left: 0, bottom: 34, right: 0))
        defer { window.isHidden = true }
        let pdfView = try #require(controller.view.subviews.compactMap { $0 as? PDFView }.first)
        pdfView.scaleFactor = 3
        // The chrome shows the status bar: only the top inset changes.
        controller.additionalSafeAreaInsets.top = 24
        controller.view.layoutIfNeeded()
        #expect(abs(pdfView.scaleFactor - 3) <= 0.01, "scale \(pdfView.scaleFactor)")
    }

    private static func host(layout: PDFReadingLayout, size: CGSize, insets: UIEdgeInsets) throws -> (PDFReaderController, UIWindow) {
        let document = try #require(PDFDocument(url: try writePDF(pageCount: 4)))
        let controller = PDFReaderController(document: document, initialPageIndex: 0, scrollEnabled: false,
            layout: layout, onPageChange: { _ in }, onTap: { _, _ in })
        controller.additionalSafeAreaInsets = insets
        let window = UIWindow(frame: CGRect(origin: .zero, size: size))
        window.rootViewController = controller
        window.isHidden = false
        controller.view.layoutIfNeeded()
        return (controller, window)
    }

    private static func writePDF(pageCount: Int) throws -> URL {
        let bounds = CGRect(x: 0, y: 0, width: 300, height: 400)
        let data = UIGraphicsPDFRenderer(bounds: bounds).pdfData { context in
            for _ in 0..<pageCount { context.beginPage() }
        }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("pdf-safe-area-\(UUID().uuidString).pdf")
        try data.write(to: url)
        return url
    }
}
