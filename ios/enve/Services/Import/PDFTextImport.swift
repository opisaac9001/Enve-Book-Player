#if !os(tvOS)
import Foundation
import PDFKit
import Vision

nonisolated enum PDFTextImportError: LocalizedError, Equatable {
    case unreadable
    case locked
    case copyingNotAllowed
    case tooManyPages
    case scanned(imageOnlyPages: Int, totalPages: Int)

    var errorDescription: String? {
        switch self {
        case .unreadable: "Enve couldn't open this PDF."
        case .locked: "This PDF is password protected or uses DRM, so its text can't be imported."
        case .copyingNotAllowed: "This PDF's permissions don't allow copying its text."
        case .tooManyPages: "This PDF has too many pages to convert. Split it into smaller files and import those."
        case let .scanned(imageOnly, total):
            imageOnly == total
                ? "Enve couldn’t recognize readable text in this PDF."
                : "\(imageOnly) of \(total) pages couldn’t be read. Check the original scan before importing."
        }
    }
}

nonisolated enum PDFTextExtractor {
    static let maxFileBytes: Int64 = 256 * 1024 * 1024
    static let maxPages = 3000
    private static let minPageCharacters = 16
    // Mostly-image PDFs would import as a handful of stray captions, which reads like data loss.
    private static let maxImageOnlyFraction = 0.25

    static func draft(from url: URL, suggestedTitle: String) throws -> TextBookDraft {
        try ImportLimits.validateFileSize(url, maxBytes: maxFileBytes)
        guard let document = PDFDocument(url: url) else { throw PDFTextImportError.unreadable }
        if document.isLocked { throw PDFTextImportError.locked }
        guard document.allowsCopying else { throw PDFTextImportError.copyingNotAllowed }
        guard document.pageCount > 0 else { throw TextBookImportError.empty }
        guard document.pageCount <= maxPages else { throw PDFTextImportError.tooManyPages }

        var pages: [String] = []
        var imageOnly = 0
        var bytes = 0
        for index in 0..<document.pageCount {
            try Task.checkCancellation()
            guard let page = document.page(at: index) else { throw PDFTextImportError.unreadable }
            var raw = page.string ?? ""
            if raw.lazy.filter({ !$0.isWhitespace }).prefix(minPageCharacters).count < minPageCharacters {
                let detected = try autoreleasepool { try recognize(page) }
                if detected.count > raw.count { raw = detected }
                if raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { imageOnly += 1 }
            }
            let text = reflow(raw)
            bytes += text.utf8.count
            guard bytes <= TextBookDraft.maxBytes else { throw TextBookImportError.tooLarge }
            pages.append(text)
        }
        if imageOnly == document.pageCount || Double(imageOnly) / Double(document.pageCount) > maxImageOnlyFraction {
            throw PDFTextImportError.scanned(imageOnlyPages: imageOnly, totalPages: document.pageCount)
        }

        let attributes = document.documentAttributes ?? [:]
        let metadataTitle = (attributes[PDFDocumentAttribute.titleAttribute] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let title = metadataTitle.isEmpty ? suggestedTitle : metadataTitle
        let author = (attributes[PDFDocumentAttribute.authorAttribute] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        let outline = outlineSections(document)
        var draft: TextBookDraft
        if outline.count >= 2 {
            var chapters: [TextBookChapterDraft] = []
            if outline[0].page > 0 {
                let opening = pages[0..<outline[0].page].joined(separator: "\n\n")
                chapters.append(TextBookChapterDraft(title: "Opening", body: opening, isIncluded: opening.count >= 200))
            }
            for (offset, section) in outline.enumerated() {
                let end = offset + 1 < outline.count ? outline[offset + 1].page : pages.count
                chapters.append(TextBookChapterDraft(title: section.title, body: pages[section.page..<max(section.page + 1, end)].joined(separator: "\n\n")))
            }
            draft = try TextBookDraft(title: title, author: author, format: .plain, chapters: chapters)
        } else {
            draft = try TextBookDraft(text: pages.joined(separator: "\n\n"), format: .plain, suggestedTitle: title)
            draft.title = title
            draft.author = author
        }
        return draft
    }

    private static func recognize(_ page: PDFPage) throws -> String {
        guard let ref = page.pageRef else { throw PDFTextImportError.unreadable }
        let bounds = page.bounds(for: .cropBox)
        let edge = max(bounds.width, bounds.height)
        guard edge.isFinite, edge > 0 else { throw PDFTextImportError.unreadable }
        let size = bounds.size.applying(.init(scaleX: 2200 / edge, y: 2200 / edge))
        let width = max(1, Int(size.width.rounded()))
        let height = max(1, Int(size.height.rounded()))
        guard let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8,
                                      bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { throw PDFTextImportError.unreadable }
        let area = CGRect(x: 0, y: 0, width: width, height: height)
        context.setFillColor(gray: 1, alpha: 1)
        context.fill(area)
        context.concatenate(ref.getDrawingTransform(.cropBox, rect: area, rotate: 0, preserveAspectRatio: true))
        context.drawPDFPage(ref)
        guard let image = context.makeImage() else { throw PDFTextImportError.unreadable }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.automaticallyDetectsLanguage = true
        try VNImageRequestHandler(cgImage: image, options: [:]).perform([request])
        return (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }.joined(separator: "\n")
    }

    static func outlineSections(_ document: PDFDocument) -> [(title: String, page: Int)] {
        guard let root = document.outlineRoot else { return [] }
        var sections: [(title: String, page: Int)] = []
        for index in 0..<root.numberOfChildren {
            guard let item = root.child(at: index), let page = item.destination?.page else { continue }
            let pageIndex = document.index(for: page)
            let title = (item.label ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            guard pageIndex != NSNotFound, !title.isEmpty else { continue }
            if let last = sections.last, pageIndex <= last.page { continue }
            sections.append((title, pageIndex))
        }
        return sections
    }

    // PDF text arrives as hard-wrapped lines; rejoin them into paragraphs and drop bare page numbers.
    static func reflow(_ text: String) -> String {
        let lines = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
            .components(separatedBy: "\n").map { $0.trimmingCharacters(in: .whitespaces) }
        let content = lines.enumerated().filter { index, line in
            !((index == 0 || index == lines.count - 1) && line.wholeMatch(of: /\d{1,5}/) != nil)
        }.map(\.element)
        let lengths = content.map(\.count).filter { $0 > 0 }.sorted()
        let typical = lengths.isEmpty ? 0 : lengths[lengths.count * 3 / 4]
        var paragraphs: [String] = []
        var current = ""
        for line in content {
            guard !line.isEmpty else {
                if !current.isEmpty { paragraphs.append(current) }
                current = ""
                continue
            }
            if current.isEmpty {
                current = line
            } else if current.hasSuffix("-"), let first = line.first, first.isLowercase {
                current = String(current.dropLast()) + line
            } else {
                current += " " + line
            }
            let isShortHeading = current == line && Double(line.count) < Double(typical) * 0.5
            let endsSentence = line.last.map { ".!?:\"”’)".contains($0) } ?? false
            if isShortHeading || (endsSentence && Double(line.count) < Double(typical) * 0.8) {
                paragraphs.append(current)
                current = ""
            }
        }
        if !current.isEmpty { paragraphs.append(current) }
        return paragraphs.joined(separator: "\n\n")
    }
}
#endif
