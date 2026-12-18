import Foundation
import PDFKit
import Testing
import UIKit

@testable import enve

struct PDFReflowConverterTests {
    private static let paragraph = "The quick brown fox jumps over the lazy dog while the river keeps running through the quiet valley below the hills."

    private func makePDF(documentInfo: [String: Any] = [:]) -> Data {
        let format = UIGraphicsPDFRendererFormat()
        format.documentInfo = documentInfo
        let bounds = CGRect(x: 0, y: 0, width: 612, height: 792)
        return UIGraphicsPDFRenderer(bounds: bounds, format: format).pdfData { context in
            context.beginPage()
            (Self.paragraph as NSString).draw(
                in: CGRect(x: 72, y: 72, width: 468, height: 200),
                withAttributes: [.font: UIFont.systemFont(ofSize: 14)]
            )
            context.beginPage()
        }
    }

    private func makeCaches() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("PDFReflowConverterTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    @Test func textPagesReflowAndBlankCandidatesAreDropped() async throws {
        let caches = try makeCaches()
        defer { try? FileManager.default.removeItem(at: caches) }
        let converter = try PDFReflowConverter(source: .data(makePDF()), bookID: "book", cachesDirectory: caches)

        let page = try await converter.page(0, cleanup: PDFReflowCleanup())

        let text = page.blocks.compactMap(\.text).joined(separator: " ")
        #expect(text.contains("quick brown fox jumps over the lazy dog"))
        let hasRegions = page.blocks.contains { $0.isRegion }
        if hasRegions {
            for name in page.blocks.compactMap({ block -> String? in
                if case .region(let region) = block { return region.imageName }
                return nil
            }) {
                let data = try Data(contentsOf: converter.imageURL(for: name))
                Attachment.record(data, named: name)
            }
        }
        #expect(!hasRegions, "Unexpected blocks: \(page.blocks)")
        #expect(page.isMappingReliable)
        #expect(try await converter.page(0, cleanup: PDFReflowCleanup()) == page)
    }

    @Test func blankPagesProduceNoPlaceholderBlocks() async throws {
        let caches = try makeCaches()
        defer { try? FileManager.default.removeItem(at: caches) }
        let converter = try PDFReflowConverter(source: .data(makePDF()), bookID: "book", cachesDirectory: caches)

        let page = try await converter.page(1, cleanup: PDFReflowCleanup())

        #expect(page.blocks.isEmpty)
        #expect(page.flags.contains(.sparseText))
        let scan = try await converter.scan()
        #expect(scan.pagesNeedingOCR == [1])
    }

    @Test func derivedFilesAreMeasuredAndRemovable() async throws {
        let caches = try makeCaches()
        defer { try? FileManager.default.removeItem(at: caches) }
        let converter = try PDFReflowConverter(source: .data(makePDF()), bookID: "book", cachesDirectory: caches)

        _ = try await converter.page(0, cleanup: PDFReflowCleanup())
        #expect(await converter.storageBytes() > 0)

        await converter.removeDerivedFiles()
        #expect(await converter.storageBytes() == 0)
    }

    @Test func changingCleanupReplacesThePagesDerivedFiles() async throws {
        let caches = try makeCaches()
        defer { try? FileManager.default.removeItem(at: caches) }
        let converter = try PDFReflowConverter(source: .data(makePDF()), bookID: "book", cachesDirectory: caches)

        _ = try await converter.page(0, cleanup: PDFReflowCleanup())
        _ = try await converter.page(0, cleanup: PDFReflowCleanup(deskew: true, trimMargins: false, recognizeText: false))

        let files = try FileManager.default.contentsOfDirectory(atPath: converter.directory.path)
        #expect(files.filter { $0.hasPrefix("page-0-") && $0.hasSuffix(".json") }.count == 1)
    }

    private func makeFixture(_ draw: (UIGraphicsPDFRendererContext) -> Void) -> Data {
        UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 612, height: 792), format: UIGraphicsPDFRendererFormat()).pdfData { context in
            context.beginPage()
            draw(context)
        }
    }

    private func text(_ string: String, in rect: CGRect, size: CGFloat = 12) {
        (string as NSString).draw(in: rect, withAttributes: [.font: UIFont.systemFont(ofSize: size)])
    }

    private func regions(_ page: PDFReflowPage) -> [PDFReflowRegion] {
        page.blocks.compactMap {
            if case .region(let region) = $0 { return region }
            return nil
        }
    }

    @Test func figuresKeepAZoomableCropWithTheirCaptionInline() async throws {
        let caches = try makeCaches()
        defer { try? FileManager.default.removeItem(at: caches) }
        let data = makeFixture { context in
            text(Self.paragraph, in: CGRect(x: 72, y: 72, width: 468, height: 60))
            UIColor.gray.setFill()
            context.fill(CGRect(x: 156, y: 180, width: 300, height: 220))
            text("Figure 1 A grey test pattern", in: CGRect(x: 72, y: 412, width: 468, height: 20))
            text("The discussion continues after the figure with enough words to form a real paragraph of prose.", in: CGRect(x: 72, y: 470, width: 468, height: 60))
        }
        let converter = try PDFReflowConverter(source: .data(data), bookID: "figure", cachesDirectory: caches)

        let page = try await converter.page(0, cleanup: PDFReflowCleanup())

        let figure = try #require(regions(page).first { $0.kind == .figure && $0.caption != nil })
        #expect(figure.caption?.hasPrefix("Figure 1") == true)
        let name = try #require(figure.imageName)
        #expect(FileManager.default.fileExists(atPath: converter.imageURL(for: name).path))
        #expect(figure.frame.minY < 180.0 / 792 + 0.02 && figure.frame.maxY > 400.0 / 792 - 0.02)
        #expect(!page.blocks.contains { $0 == .paragraph("Figure 1 A grey test pattern") })
        #expect(page.frames.count == page.blocks.count)
    }

    @Test func columnsAreNeverInterleavedIntoProse() async throws {
        let caches = try makeCaches()
        defer { try? FileManager.default.removeItem(at: caches) }
        let columns = ["a", "b", "c"]
        let data = makeFixture { _ in
            for (offset, prefix) in columns.enumerated() {
                let words = (10..<70).map { "\(prefix)\($0)" }.joined(separator: " ")
                text(words, in: CGRect(x: 40 + CGFloat(offset) * 190, y: 72, width: 160, height: 600))
            }
        }
        let converter = try PDFReflowConverter(source: .data(data), bookID: "columns", cachesDirectory: caches)

        let page = try await converter.page(0, cleanup: PDFReflowCleanup())

        if page.flags.contains(.columnOrderUncertain) {
            #expect(page.blocks.count == 1)
            #expect(regions(page).first?.kind == .columns)
            #expect(regions(page).first?.imageName != nil)
        } else {
            let tokens = page.blocks.filter { !$0.isRegion }.compactMap(\.text).joined(separator: " ")
                .matches(of: #/\b([abc])(\d+)\b/#).map { (String($0.output.1), Int($0.output.2) ?? 0) }
            let switches = zip(tokens, tokens.dropFirst()).filter { $0.0 != $1.0 }.count
            #expect(switches <= columns.count - 1, "Columns were interleaved")
            for prefix in columns {
                let numbers = tokens.filter { $0.0 == prefix }.map { $0.1 }
                #expect(numbers == numbers.sorted(), "Column \(prefix) is out of order")
            }
        }
    }

    @Test func blockFramesLocateTheirTextOnTheOriginalPage() async throws {
        let caches = try makeCaches()
        defer { try? FileManager.default.removeItem(at: caches) }
        let data = makePDF()
        let converter = try PDFReflowConverter(source: .data(data), bookID: "frames", cachesDirectory: caches)
        let document = try #require(PDFDocument(data: data))
        let pdfPage = try #require(document.page(at: 0))

        let page = try await converter.page(0, cleanup: PDFReflowCleanup())

        let index = try #require(page.blocks.firstIndex { $0.text?.contains("quick brown fox") == true })
        let frame = try #require(page.frame(of: index))
        let rect = PDFReflowLayoutAnalyzer.pageRect(frame, bounds: pdfPage.bounds(for: .cropBox), rotation: pdfPage.rotation)
        #expect(pdfPage.selection(for: rect)?.string?.contains("quick brown fox") == true)
        #expect(page.block(atVisibleTop: frame.midY) == index)
    }

    @Test func blockFramesFollowPageRotation() async throws {
        let caches = try makeCaches()
        defer { try? FileManager.default.removeItem(at: caches) }
        let rotatedDocument = try #require(PDFDocument(data: makePDF()))
        let sourcePage = try #require(rotatedDocument.page(at: 0))
        sourcePage.rotation = 90
        let data = try #require(rotatedDocument.dataRepresentation())
        let document = try #require(PDFDocument(data: data))
        let pdfPage = try #require(document.page(at: 0))
        #expect(pdfPage.rotation == 90)
        let converter = try PDFReflowConverter(source: .data(data), bookID: "rotated", cachesDirectory: caches)

        let page = try await converter.page(0, cleanup: PDFReflowCleanup())

        let index = try #require(page.blocks.firstIndex { $0.text?.contains("quick brown fox") == true })
        let frame = try #require(page.frame(of: index))
        #expect(frame.width < frame.height)
        let rect = PDFReflowLayoutAnalyzer.pageRect(frame, bounds: pdfPage.bounds(for: .cropBox), rotation: pdfPage.rotation)
        #expect(pdfPage.selection(for: rect)?.string?.contains("quick brown fox") == true)
    }

    @Test func protectedDocumentsAreRefused() throws {
        let caches = try makeCaches()
        defer { try? FileManager.default.removeItem(at: caches) }

        let locked = makePDF(documentInfo: [
            kCGPDFContextUserPassword as String: "reader",
            kCGPDFContextOwnerPassword as String: "owner",
        ])
        #expect(throws: PDFReflowError.locked) {
            try PDFReflowConverter(source: .data(locked), bookID: "locked", cachesDirectory: caches)
        }

        let noCopying = makePDF(documentInfo: [
            kCGPDFContextOwnerPassword as String: "owner",
            kCGPDFContextAllowsCopying as String: false,
        ])
        #expect(throws: PDFReflowError.copyingNotAllowed) {
            try PDFReflowConverter(source: .data(noCopying), bookID: "copy", cachesDirectory: caches)
        }
    }
}
