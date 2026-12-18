#if os(iOS)
import ImageIO
import PDFKit
import SwiftUI

struct ReaderPageLens: View {
    @ObservedObject var model: ClassicReaderModel
    let fraction: Double?
    let comicIndex: Int?
    let hideFuture: Bool

    @Environment(\.hearth) private var hearth
    @State private var cache = NSCache<NSNumber, UIImage>()
    @State private var images: [Int: UIImage] = [:]

    private var targets: [Int] {
        if let comicIndex {
            guard model.comicPages.indices.contains(comicIndex) else { return [] }
            let spread = model.comicSpread(at: comicIndex)
            guard !hideFuture || spread.upperBound < (model.visiblePageRange?.upperBound ?? 0) else { return [] }
            return model.isRightToLeftPageProgression ? Array(spread.reversed()) : Array(spread)
        }
        guard case .readyPDF(let document) = model.state, let fraction, document.pageCount > 0,
              !hideFuture || fraction <= (model.currentProgress ?? 0) else { return [] }
        return [Int((fraction * Double(document.pageCount - 1)).rounded())]
    }

    var body: some View {
        let indexes = targets
        ZStack {
            if !indexes.isEmpty, indexes.allSatisfy({ images[$0] != nil }) {
                HStack(spacing: 1) {
                    ForEach(indexes, id: \.self) { index in
                        if let image = images[index] {
                            Image(uiImage: image)
                                .resizable().scaledToFit()
                                .frame(maxWidth: indexes.count == 2 ? 138 : 186, maxHeight: 228)
                        }
                    }
                }
                .environment(\.layoutDirection, .leftToRight)
                .padding(5)
                .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                .shadow(color: .black.opacity(0.25), radius: 14, y: 8)
                .transition(.opacity)
            }
        }
        .accessibilityHidden(true)
        .allowsHitTesting(false)
        .task(id: indexes) {
            guard !indexes.isEmpty else { images = [:]; return }
            if indexes.contains(where: { cache.object(forKey: NSNumber(value: $0)) == nil }) {
                try? await Task.sleep(for: .milliseconds(115))
            }
            var next = [Int: UIImage]()
            for index in indexes {
                guard !Task.isCancelled, let image = await preview(index) else { return }
                next[index] = image
            }
            if !Task.isCancelled { images = next }
        }
    }

    private func preview(_ index: Int) async -> UIImage? {
        let key = NSNumber(value: index)
        if let image = cache.object(forKey: key) { return image }
        let image: UIImage?
        if case .readyPDF(let document) = model.state {
            image = document.page(at: index)?.thumbnail(of: CGSize(width: 372, height: 456), for: .cropBox)
        } else if model.comicPages.indices.contains(index), model.comicPages[index].isFileURL,
                  let data = try? await model.comicPageData(at: model.comicPages[index]) {
            let thumb = await Task.detached(priority: .utility) { Self.thumbnail(data) }.value
            image = thumb.map { UIImage(cgImage: $0) }
        } else {
            return nil
        }
        guard !Task.isCancelled, let image else { return nil }
        cache.countLimit = 12
        cache.setObject(image, forKey: key)
        return image
    }

    private nonisolated static func thumbnail(_ data: Data) -> CGImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        return CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 456
        ] as CFDictionary)
    }
}
#endif
