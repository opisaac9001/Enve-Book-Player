#if os(iOS)
import CoreGraphics
import CryptoKit
import Foundation
import ImageIO
import PDFKit
import UniformTypeIdentifiers
import Vision

nonisolated enum PDFReflowSource: Sendable {
    case file(URL)
    case data(Data)
}

nonisolated enum PDFReflowError: LocalizedError, Equatable {
    case unreadable
    case locked
    case copyingNotAllowed

    var errorDescription: String? {
        switch self {
        case .unreadable: "Enve couldn't read this page."
        case .locked: "This PDF is password protected, so it can only be read in its original layout."
        case .copyingNotAllowed: "This PDF's permissions don't allow its text to be extracted, so it can only be read in its original layout."
        }
    }
}

nonisolated struct PDFReflowCleanup: Codable, Sendable, Hashable {
    var deskew = false
    var trimMargins = false
    var recognizeText = false

    var isEmpty: Bool { !deskew && !trimMargins && !recognizeText }
    var signature: String { [deskew, trimMargins, recognizeText].map { $0 ? "1" : "0" }.joined() }
}

nonisolated struct PDFReflowCleanupRange: Codable, Sendable, Hashable {
    var pages: ClosedRange<Int>
    var cleanup: PDFReflowCleanup
}

nonisolated struct PDFReflowScan: Sendable, Equatable {
    var characterCounts: [Int]

    var pagesNeedingOCR: [Int] {
        characterCounts.indices.filter { characterCounts[$0] < PDFReflowRenderer.minimumTextCharacters }
    }
}

nonisolated struct PDFReflowCleanupPreview: Sendable {
    var original: Data
    var cleaned: Data
    var skewDegrees: Double
    var recognizedText: String
}

/// Owns a private copy of the document so conversion never touches the PDF the visible reader renders from.
actor PDFReflowConverter {
    nonisolated let directory: URL
    nonisolated let pageCount: Int
    private let document: PDFDocument

    init(source: PDFReflowSource, bookID: String, cachesDirectory: URL) throws {
        let opened: PDFDocument?
        let fingerprint: String
        switch source {
        case .file(let url):
            opened = PDFDocument(url: url)
            let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
            fingerprint = "\(values?.fileSize ?? 0)-\(values?.contentModificationDate?.timeIntervalSince1970 ?? 0)"
        case .data(let data):
            opened = PDFDocument(data: data)
            fingerprint = "\(data.count)-" + PDFReflowRenderer.hex(SHA256.hash(data: data.prefix(1 << 20)))
        }
        guard let opened else { throw PDFReflowError.unreadable }
        if opened.isLocked { throw PDFReflowError.locked }
        guard opened.allowsCopying else { throw PDFReflowError.copyingNotAllowed }
        document = opened
        pageCount = opened.pageCount
        let key = PDFReflowRenderer.hex(SHA256.hash(data: Data("\(bookID)|\(fingerprint)|\(opened.pageCount)".utf8)))
        directory = cachesDirectory
            .appendingPathComponent("PDFReflow", isDirectory: true)
            .appendingPathComponent(String(key.prefix(32)), isDirectory: true)
    }

    nonisolated func imageURL(for name: String) -> URL {
        directory.appendingPathComponent(name)
    }

    func scan() throws -> PDFReflowScan {
        var counts: [Int] = []
        counts.reserveCapacity(document.pageCount)
        for index in 0..<document.pageCount {
            if index.isMultiple(of: 32) { try Task.checkCancellation() }
            counts.append(autoreleasepool { document.page(at: index)?.numberOfCharacters ?? 0 })
        }
        return PDFReflowScan(characterCounts: counts)
    }

    func page(_ index: Int, cleanup: PDFReflowCleanup) throws -> PDFReflowPage {
        let base = "page-\(index)-v\(PDFReflowRenderer.formatVersion)-\(cleanup.signature)"
        let file = directory.appendingPathComponent(base + ".json")
        if let data = try? Data(contentsOf: file),
           let cached = try? JSONDecoder().decode(PDFReflowPage.self, from: data),
           cached.imageNames.allSatisfy({ FileManager.default.fileExists(atPath: imageURL(for: $0).path) }) {
            return cached
        }
        try Task.checkCancellation()
        guard let pdfPage = document.page(at: index) else { throw PDFReflowError.unreadable }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        removeFiles(forPage: index, except: base)
        let page = try autoreleasepool { try convert(pdfPage, index: index, cleanup: cleanup, base: base) }
        try JSONEncoder().encode(page).write(to: file, options: .atomic)
        return page
    }

    func cleanupPreview(_ index: Int, cleanup: PDFReflowCleanup) throws -> PDFReflowCleanupPreview {
        try autoreleasepool {
            guard let page = document.page(at: index), let original = PDFReflowRenderer.render(page, longEdge: 1400) else {
                throw PDFReflowError.unreadable
            }
            try Task.checkCancellation()
            let canvas = try PDFReflowRenderer.cleanedCanvas(page, cleanup: cleanup, longEdge: 1400)
            let analysis = PDFReflowLayoutAnalyzer.analyze(canvas.lines, pageLabel: page.label)
            return PDFReflowCleanupPreview(
                original: try PDFReflowRenderer.jpegData(original),
                cleaned: try PDFReflowRenderer.jpegData(canvas.image),
                skewDegrees: canvas.appliedSkew,
                recognizedText: cleanup.recognizeText ? String(analysis.blocks.compactMap(\.text).joined(separator: "\n\n").prefix(600)) : ""
            )
        }
    }

    func storageBytes() -> Int64 {
        let keys: Set<URLResourceKey> = [.totalFileAllocatedSizeKey, .fileSizeKey]
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: Array(keys))) ?? []
        return files.reduce(0) { total, url in
            let values = try? url.resourceValues(forKeys: keys)
            return total + Int64(values?.totalFileAllocatedSize ?? values?.fileSize ?? 0)
        }
    }

    func removeDerivedFiles() {
        try? FileManager.default.removeItem(at: directory)
    }

    private func convert(_ page: PDFPage, index: Int, cleanup: PDFReflowCleanup, base: String) throws -> PDFReflowPage {
        if !cleanup.recognizeText {
            let lines = PDFReflowRenderer.nativeLines(page)
            if PDFReflowRenderer.visibleCharacters(lines) >= PDFReflowRenderer.minimumTextCharacters {
                let analysis = PDFReflowLayoutAnalyzer.analyze(lines, pageLabel: page.label)
                return try storing(analysis, index: index, base: base) { PDFReflowRenderer.render(page, longEdge: 2400) }
            }
        }
        try Task.checkCancellation()
        guard !cleanup.isEmpty else {
            guard let image = PDFReflowRenderer.render(page, longEdge: 2000) else { throw PDFReflowError.unreadable }
            return try scanPage(image, index: index, base: base)
        }
        let canvas = try PDFReflowRenderer.cleanedCanvas(page, cleanup: cleanup, longEdge: 2200)
        try Task.checkCancellation()
        if cleanup.recognizeText, PDFReflowRenderer.visibleCharacters(canvas.lines) >= PDFReflowRenderer.minimumTextCharacters {
            var analysis = PDFReflowLayoutAnalyzer.analyze(canvas.lines, pageLabel: page.label)
            analysis.flags.insert(.recognizedText)
            let mapsToPage = canvas.appliedSkew == 0 && !cleanup.trimMargins
            return try storing(analysis, index: index, base: base, keepsFrames: mapsToPage) { canvas.image }
        }
        return try scanPage(canvas.image, index: index, base: base)
    }

    private func scanPage(_ image: CGImage, index: Int, base: String) throws -> PDFReflowPage {
        let region = PDFReflowRegion(kind: .scan, frame: CGRect(x: 0, y: 0, width: 1, height: 1))
        guard let stored = try store(region, from: image, name: "\(base)-0") else {
            return PDFReflowPage(index: index, blocks: [], flags: [.sparseText])
        }
        return PDFReflowPage(index: index, blocks: [.region(stored)], flags: [.needsOCR], frames: [region.frame])
    }

    private func storing(
        _ analysis: PDFReflowAnalysis,
        index: Int,
        base: String,
        keepsFrames: Bool = true,
        canvas: () -> CGImage?
    ) throws -> PDFReflowPage {
        var image: CGImage?
        var blocks: [PDFReflowBlock] = []
        var frames: [CGRect] = []
        for (offset, block) in analysis.blocks.enumerated() {
            let frame = analysis.frames[offset]
            guard case .region(let region) = block else {
                blocks.append(block)
                frames.append(frame)
                continue
            }
            if image == nil { image = canvas() }
            guard let image else { throw PDFReflowError.unreadable }
            if let stored = try store(region, from: image, name: "\(base)-\(offset)") {
                blocks.append(.region(stored))
                frames.append(frame)
            } else if let caption = region.caption {
                blocks.append(.paragraph(caption))
                frames.append(frame)
            }
        }
        var flags = analysis.flags
        if !blocks.contains(where: \.isRegion) {
            flags.remove(.complexContent)
            if blocks.reduce(0, { $0 + ($1.text?.count ?? 0) }) < 200 { flags.insert(.sparseText) }
        }
        return PDFReflowPage(index: index, blocks: blocks, flags: flags, frames: keepsFrames ? frames : [])
    }

    private func store(_ region: PDFReflowRegion, from image: CGImage, name: String) throws -> PDFReflowRegion? {
        guard let crop = PDFReflowRenderer.crop(image, to: region.frame),
              PDFReflowRenderer.hasInk(crop) else { return nil }
        let url = imageURL(for: name + ".jpg")
        try PDFReflowRenderer.jpegData(crop).write(to: url, options: .atomic)
        var stored = region
        stored.imageName = url.lastPathComponent
        stored.aspectRatio = Double(crop.width) / Double(crop.height)
        return stored
    }

    private func removeFiles(forPage index: Int, except base: String) {
        let prefix = "page-\(index)-"
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        for file in files where file.lastPathComponent.hasPrefix(prefix) && !file.lastPathComponent.hasPrefix(base) {
            try? FileManager.default.removeItem(at: file)
        }
    }
}

nonisolated enum PDFReflowRenderer {
    static let minimumTextCharacters = 16
    static let formatVersion = 3

    nonisolated struct Canvas {
        var image: CGImage
        var lines: [PDFReflowLine]
        var appliedSkew: Double
    }

    static func nativeLines(_ page: PDFPage) -> [PDFReflowLine] {
        let bounds = page.bounds(for: .cropBox)
        guard bounds.width > 0, bounds.height > 0, let selection = page.selection(for: bounds) else { return [] }
        return selection.selectionsByLine().compactMap { line in
            guard let text = line.string, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            let rect = line.bounds(for: page)
            let unrotated = CGRect(
                x: (rect.minX - bounds.minX) / bounds.width,
                y: (bounds.maxY - rect.maxY) / bounds.height,
                width: rect.width / bounds.width,
                height: rect.height / bounds.height
            )
            return PDFReflowLine(text: text, frame: PDFReflowLayoutAnalyzer.rotated(unrotated, by: page.rotation))
        }
    }

    static func visibleCharacters(_ lines: [PDFReflowLine]) -> Int {
        lines.reduce(0) { $0 + $1.text.unicodeScalars.filter { !CharacterSet.whitespacesAndNewlines.contains($0) }.count }
    }

    static func render(_ page: PDFPage, longEdge: CGFloat) -> CGImage? {
        guard let reference = page.pageRef else { return nil }
        var size = page.bounds(for: .cropBox).size
        if !(((page.rotation % 360) + 360) % 360).isMultiple(of: 180) {
            size = CGSize(width: size.height, height: size.width)
        }
        let edge = max(size.width, size.height)
        guard edge.isFinite, size.width > 0, size.height > 0 else { return nil }
        let width = max(1, Int((size.width * longEdge / edge).rounded()))
        let height = max(1, Int((size.height * longEdge / edge).rounded()))
        guard let context = rgbContext(width: width, height: height) else { return nil }
        // Keep PDF coordinates in points. The PDF transform can center a small page without enlarging it.
        context.scaleBy(x: CGFloat(width) / size.width, y: CGFloat(height) / size.height)
        let area = CGRect(origin: .zero, size: size)
        context.concatenate(reference.getDrawingTransform(.cropBox, rect: area, rotate: 0, preserveAspectRatio: true))
        context.drawPDFPage(reference)
        return context.makeImage()
    }

    static func cleanedCanvas(_ page: PDFPage, cleanup: PDFReflowCleanup, longEdge: CGFloat) throws -> Canvas {
        guard var image = render(page, longEdge: longEdge) else { throw PDFReflowError.unreadable }
        var observations: [VNRecognizedTextObservation] = []
        if cleanup.deskew || cleanup.recognizeText {
            let request = VNRecognizeTextRequest()
            request.recognitionLevel = .accurate
            request.automaticallyDetectsLanguage = true
            try VNImageRequestHandler(cgImage: image, options: [:]).perform([request])
            observations = request.results ?? []
        }
        var lines = observations.compactMap { observation -> PDFReflowLine? in
            guard let text = observation.topCandidates(1).first?.string else { return nil }
            let box = observation.boundingBox
            return PDFReflowLine(text: text, frame: CGRect(x: box.minX, y: 1 - box.maxY, width: box.width, height: box.height))
        }

        var skew = 0.0
        if cleanup.deskew {
            let aspect = CGFloat(image.width) / CGFloat(image.height)
            let measured = PDFReflowLayoutAnalyzer.skewDegrees(
                baselines: observations.map { (start: $0.bottomLeft, end: $0.bottomRight) },
                aspectRatio: aspect
            )
            if abs(measured) >= 0.2, let rotated = rotate(image, degrees: measured) {
                image = rotated
                skew = measured
                lines = lines.map { PDFReflowLayoutAnalyzer.deskewed($0, degrees: measured, aspectRatio: aspect) }
            }
        }
        if cleanup.trimMargins, let content = inkBounds(image), let trimmed = crop(image, to: content) {
            image = trimmed
            lines = lines.map { PDFReflowLine(text: $0.text, frame: PDFReflowLayoutAnalyzer.relative($0.frame, to: content)) }
        }
        return Canvas(image: image, lines: cleanup.recognizeText ? lines : [], appliedSkew: skew)
    }

    static func crop(_ image: CGImage, to frame: CGRect) -> CGImage? {
        let bounds = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        let rect = CGRect(
            x: frame.minX * bounds.width,
            y: frame.minY * bounds.height,
            width: frame.width * bounds.width,
            height: frame.height * bounds.height
        ).integral.intersection(bounds)
        guard rect.width >= 8, rect.height >= 8 else { return nil }
        return image.cropping(to: rect)
    }

    static func hasInk(_ image: CGImage) -> Bool {
        let side = 128
        guard let pixels = grayscale(image, width: side, height: side) else { return false }
        return pixels.lazy.filter { $0 < 235 }.count >= 20
    }

    static func jpegData(_ image: CGImage) throws -> Data {
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else {
            throw PDFReflowError.unreadable
        }
        CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: 0.82] as CFDictionary)
        guard CGImageDestinationFinalize(destination) else { throw PDFReflowError.unreadable }
        return data as Data
    }

    static func hex(_ digest: SHA256.Digest) -> String {
        digest.map { String(format: "%02x", $0) }.joined()
    }

    private static func rotate(_ image: CGImage, degrees: Double) -> CGImage? {
        guard let context = rgbContext(width: image.width, height: image.height) else { return nil }
        let width = CGFloat(image.width)
        let height = CGFloat(image.height)
        context.translateBy(x: width / 2, y: height / 2)
        context.rotate(by: -CGFloat(degrees * .pi / 180))
        context.translateBy(x: -width / 2, y: -height / 2)
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        return context.makeImage()
    }

    private static func inkBounds(_ image: CGImage) -> CGRect? {
        let width = 256
        let height = max(1, Int((CGFloat(image.height) / CGFloat(image.width) * 256).rounded()))
        guard let pixels = grayscale(image, width: width, height: height) else { return nil }
        var rows: [Int] = []
        var columns = Array(repeating: 0, count: width)
        for row in 0..<height {
            var dark = 0
            for column in 0..<width where pixels[row * width + column] < 200 {
                dark += 1
                columns[column] += 1
            }
            if dark >= 2 { rows.append(row) }
        }
        let inkColumns = columns.indices.filter { columns[$0] >= 2 }
        guard let top = rows.first, let bottom = rows.last, let left = inkColumns.first, let right = inkColumns.last else { return nil }
        let content = CGRect(
            x: CGFloat(left) / CGFloat(width),
            y: CGFloat(top) / CGFloat(height),
            width: CGFloat(right - left + 1) / CGFloat(width),
            height: CGFloat(bottom - top + 1) / CGFloat(height)
        )
        return PDFReflowLayoutAnalyzer.padded(content, by: 0.015)
    }

    // Grayscale rows are stored top-down, matching the image's visual orientation.
    private static func grayscale(_ image: CGImage, width: Int, height: Int) -> [UInt8]? {
        var pixels = [UInt8](repeating: 255, count: width * height)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width,
                space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue
            ) else { return false }
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        return drawn ? pixels : nil
    }

    private static func rgbContext(width: Int, height: Int) -> CGContext? {
        guard let context = CGContext(
            data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
        ) else { return nil }
        context.setFillColor(gray: 1, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        return context
    }
}
#endif
