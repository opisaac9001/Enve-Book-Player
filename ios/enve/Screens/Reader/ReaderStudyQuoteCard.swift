#if os(iOS)
import SwiftUI
import UIKit

enum ReaderStudyQuoteCardStyle: CaseIterable, Identifiable {
    case raised, shelf, ink

    var id: Self { self }

    var title: String {
        switch self {
        case .raised: "Card"
        case .shelf: "Shelf"
        case .ink: "Ink"
        }
    }
}

struct ReaderStudyQuoteCard: View {
    static let size = CGSize(width: 360, height: 450)

    let item: ReaderStudyItem
    let style: ReaderStudyQuoteCardStyle
    let palette: HearthPalette

    private var ink: Color { Color(legacyHexString: item.annotation.colorHex) ?? palette.ember }

    // Fixed point sizes: the card is rendered into a fixed-size shareable image, not laid out for reading.
    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Image(systemName: "quote.opening")
                .font(.system(size: 26, weight: .semibold))
                .foregroundStyle(ink)
            Text(item.annotation.text.trimmingCharacters(in: .whitespacesAndNewlines))
                .font(.system(size: 24, weight: .regular, design: .serif))
                .foregroundStyle(palette.text)
                .lineSpacing(5)
                .minimumScaleFactor(0.35)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            Capsule()
                .fill(ink)
                .frame(width: 36, height: 3)
            VStack(alignment: .leading, spacing: 3) {
                Text(item.bookTitle)
                    .font(.system(size: 15, weight: .semibold, design: .serif))
                    .foregroundStyle(palette.text)
                    .lineLimit(2)
                if let author = item.author, !author.isEmpty {
                    Text(author)
                        .font(.system(size: 13))
                        .foregroundStyle(palette.textSecondary)
                        .lineLimit(1)
                }
                if let chapter = item.annotation.chapterTitle, !chapter.isEmpty {
                    Text(chapter)
                        .font(.system(size: 12))
                        .foregroundStyle(palette.textTertiary)
                        .lineLimit(1)
                }
            }
        }
        .padding(32)
        .frame(width: Self.size.width, height: Self.size.height, alignment: .topLeading)
        .background { background }
    }

    @ViewBuilder
    private var background: some View {
        switch style {
        case .raised:
            palette.bgElevated
        case .shelf:
            palette.bg
        case .ink:
            ZStack {
                palette.bgElevated
                LinearGradient(colors: [ink.opacity(0.28), ink.opacity(0.06)], startPoint: .topLeading, endPoint: .bottomTrailing)
            }
        }
    }

    static func render(_ item: ReaderStudyItem, style: ReaderStudyQuoteCardStyle, palette: HearthPalette, scale: CGFloat) -> UIImage? {
        let renderer = ImageRenderer(content: ReaderStudyQuoteCard(item: item, style: style, palette: palette))
        renderer.scale = scale
        return renderer.uiImage
    }
}

struct ReaderStudyQuoteShareSheet: View {
    let item: ReaderStudyItem

    @Environment(\.hearth) private var hearth
    @Environment(\.displayScale) private var displayScale
    @State private var style: ReaderStudyQuoteCardStyle = .raised
    @State private var image: UIImage?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Overline("Quote card")
                Group {
                    if let image {
                        Image(uiImage: image)
                            .resizable()
                            .scaledToFit()
                    } else {
                        ProgressView().tint(hearth.ember)
                            .frame(maxWidth: .infinity, minHeight: 240)
                    }
                }
                .frame(maxWidth: ReaderStudyQuoteCard.size.width)
                .clipShape(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                        .strokeBorder(hearth.hairline, lineWidth: 1)
                }
                .frame(maxWidth: .infinity)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Quote card preview")
                .accessibilityValue("“\(item.passage.excerpt)” from \(item.bookTitle)")

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(ReaderStudyQuoteCardStyle.allCases) { option in
                            HearthChip(title: option.title, isSelected: style == option) {
                                PlatformHaptics.selection()
                                style = option
                            }
                        }
                    }
                }

                if let image {
                    let preview = Image(uiImage: image)
                    ShareLink(item: preview, preview: SharePreview(item.bookTitle, image: preview)) {
                        Label("Share card", systemImage: "square.and.arrow.up")
                            .font(.hearthUI(16, weight: .semibold))
                            .foregroundStyle(hearth.readableOnEmber)
                            .padding(.horizontal, 24)
                            .frame(maxWidth: .infinity, minHeight: 52)
                            .background {
                                HearthChromeBackground(shape: .capsule, fill: hearth.ember, tint: hearth.ember)
                            }
                    }
                    .buttonStyle(PressableStyle())
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, 26)
            .padding(.bottom, 28)
        }
        .background(hearth.bg)
        .task(id: style) {
            image = ReaderStudyQuoteCard.render(item, style: style, palette: hearth, scale: max(displayScale, 2))
        }
    }
}
#endif
