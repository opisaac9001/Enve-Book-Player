#if os(iOS)
import SwiftUI
import UIKit

struct ReaderPaperTexture: View {
    private static let tile: UIImage = {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: 192, height: 192), format: format).image { renderer in
            let context = renderer.cgContext
            var seed: UInt64 = 124
            for i in 0..<9000 {
                seed = seed &* 6364136223846793005 &+ 1
                let x = Int((seed >> 32) % 192), y = Int((seed >> 16) % 192)
                let length = i.isMultiple(of: 20) ? 4 : 1
                context.setFillColor(gray: i.isMultiple(of: 2) ? 0 : 1, alpha: 0.09)
                context.fill(CGRect(x: x, y: y, width: length, height: 1))
            }
        }
    }()

    var typography = ReaderTypographySettings()

    var body: some View {
        ZStack {
            Image(uiImage: Self.tile).resizable(resizingMode: .tile)
                .opacity(min(typography.grain * 2, 1))
            if typography.grain > 0.5 {
                Image(uiImage: Self.tile).resizable(resizingMode: .tile)
                    .scaleEffect(x: -1, y: -1)
                    .opacity(typography.grain * 2 - 1)
            }
            if typography.paperTone == .aged {
                RadialGradient(
                    colors: [.clear, SwiftUI.Color(hex: 0x8A6A3A).opacity(0.16)],
                    center: .center,
                    startRadius: 120,
                    endRadius: 620
                )
                .blendMode(.multiply)
            }
        }
        .allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct ReaderStudioBackgroundLayer: View {
    let background: ReaderStudioBackground
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image {
                switch background.sizing {
                case .fill:
                    Image(uiImage: image).resizable().scaledToFill()
                case .fit:
                    Image(uiImage: image).resizable().scaledToFit()
                case .tile:
                    Image(uiImage: image).resizable(resizingMode: .tile)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipped()
        .opacity(background.opacity)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .task(id: background.fileName) {
            let url = ReaderStudioBackgroundStore.url(for: background)
            image = await Task.detached { UIImage(contentsOfFile: url.path(percentEncoded: false)) }.value
        }
    }
}

struct ReaderPageInfoOverlay: View {
    @ObservedObject var model: ClassicReaderModel

    var body: some View {
        let settings = model.appearance.studio.pageInfo
        VStack {
            label(for: settings.header, settings: settings)
            Spacer(minLength: 0)
            label(for: settings.footer, settings: settings)
        }
        .padding(.vertical, 6)
        .padding(.horizontal, 20)
        .allowsHitTesting(false)
    }

    @ViewBuilder
    private func label(for style: ReaderPageInfoStyle, settings: ReaderPageInfoSettings) -> some View {
        if let text = ReaderPageInfoSettings.text(
            for: style,
            progress: model.currentProgress,
            page: currentPage,
            totalPages: model.totalPages,
            chapterTitle: model.currentSectionTitle
        ) {
            Text(text)
                .font(.system(size: settings.size, weight: .medium).monospacedDigit())
                .foregroundStyle(settings.color.map { SwiftUI.Color(hex: $0) } ?? model.appearance.secondaryTextColor)
                .lineLimit(1)
                .frame(maxWidth: .infinity)
        }
    }

    private var currentPage: Int? {
        guard model.totalPages > 0 else { return nil }
        if let range = model.visiblePageRange { return range.lowerBound }
        return model.currentProgress.map { Int(($0 * Double(model.totalPages)).rounded()) }
    }
}
#endif
