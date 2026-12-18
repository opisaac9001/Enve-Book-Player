#if os(iOS)
import CoreText
@preconcurrency import ReadiumShared
import SwiftUI

nonisolated enum ReaderTypographyVariation {
    struct Axis: Equatable, Sendable {
        let name: String
        let minimum: Double
        let maximum: Double
    }

    static func axes(of font: CTFont) -> [Axis] {
        guard let raw = CTFontCopyVariationAxes(font) as? [[String: Any]] else { return [] }
        return raw.compactMap { axis in
            guard let minimum = (axis[kCTFontVariationAxisMinimumValueKey as String] as? NSNumber)?.doubleValue,
                let maximum = (axis[kCTFontVariationAxisMaximumValueKey as String] as? NSNumber)?.doubleValue
            else { return nil }
            let name = axis[kCTFontVariationAxisNameKey as String] as? String ?? "Axis"
            return Axis(name: name, minimum: minimum, maximum: maximum)
        }
    }

    static func summary(_ axes: [Axis]) -> String {
        axes.map { "\($0.name) \(Int($0.minimum))–\(Int($0.maximum))" }.joined(separator: ", ")
    }

    // "wght" as a four-character tag; fonts without the axis simply ignore it.
    static func font(_ descriptor: CTFontDescriptor, size: CGFloat, weight: Int) -> CTFont {
        let variations = [0x7767_6874: weight] as CFDictionary
        let varied = CTFontDescriptorCreateCopyWithAttributes(
            descriptor,
            [kCTFontVariationAttribute as String: variations] as CFDictionary
        )
        return CTFontCreateWithFontDescriptor(varied, size, nil)
    }
}

struct ReaderTypographyEmbeddedFont: Identifiable {
    let id: String
    let family: String
    let style: String
    let descriptor: CTFontDescriptor
}

enum ReaderTypographyEmbeddedFontLoader {
    nonisolated static let fontExtensions: Set<String> = ["ttf", "otf", "woff", "woff2"]
    static let maxBytes = 8_000_000
    static let maxFonts = 16

    nonisolated static func isFontHref(_ href: String) -> Bool {
        let path = href.split(separator: "#").first.map(String.init) ?? href
        return fontExtensions.contains((path as NSString).pathExtension.lowercased())
    }

    static func load(from publication: Publication) async -> [ReaderTypographyEmbeddedFont] {
        var fonts: [ReaderTypographyEmbeddedFont] = []
        var seen = Set<String>()
        for link in publication.resources where isFontHref(link.href) {
            guard fonts.count < maxFonts, !Task.isCancelled else { break }
            guard let resource = publication.get(link),
                let data = try? await resource.read().get(),
                data.count <= maxBytes,
                let descriptors = CTFontManagerCreateFontDescriptorsFromData(data as CFData) as? [CTFontDescriptor]
            else { continue }
            for descriptor in descriptors {
                let family = CTFontDescriptorCopyAttribute(descriptor, kCTFontFamilyNameAttribute) as? String ?? "Embedded font"
                let style = CTFontDescriptorCopyAttribute(descriptor, kCTFontStyleNameAttribute) as? String ?? "Regular"
                let key = "\(family)|\(style)"
                guard seen.insert(key).inserted else { continue }
                fonts.append(ReaderTypographyEmbeddedFont(id: key, family: family, style: style, descriptor: descriptor))
            }
        }
        return fonts.sorted { ($0.family, $0.style) < ($1.family, $1.style) }
    }
}

struct ReaderTypographyEmbeddedFonts: View {
    @ObservedObject var model: ClassicReaderModel
    let publication: Publication?

    @Environment(\.hearth) private var hearth
    @ScaledMetric(relativeTo: .body) private var previewSize: CGFloat = 17
    @State private var fonts: [ReaderTypographyEmbeddedFont] = []

    var body: some View {
        Group {
            if !fonts.isEmpty {
                VStack(alignment: .leading, spacing: 12) {
                    Overline("Fonts in this book")
                    Toggle(isOn: $model.appearance.publisherStyles) {
                        Text("Use the book’s styles and fonts")
                            .font(.hearthUI(15, weight: .medium))
                            .foregroundStyle(hearth.text)
                    }
                    .tint(hearth.ember)
                    VStack(spacing: 0) {
                        ForEach(Array(fonts.enumerated()), id: \.element.id) { index, font in
                            if index > 0 {
                                Rectangle().fill(hearth.hairline).frame(height: 1).padding(.leading, 16)
                            }
                            row(font)
                        }
                    }
                    .background {
                        RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                            .fill(hearth.bgElevated)
                            .overlay {
                                RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                                    .strokeBorder(hearth.hairline, lineWidth: 1)
                            }
                    }
                }
            }
        }
        .task(id: publication.map { ObjectIdentifier($0) }) {
            guard let publication else { fonts = []; return }
            fonts = await ReaderTypographyEmbeddedFontLoader.load(from: publication)
        }
    }

    private func row(_ font: ReaderTypographyEmbeddedFont) -> some View {
        let ctFont = ReaderTypographyVariation.font(font.descriptor, size: previewSize, weight: model.appearance.studio.fontWeight)
        let axes = ReaderTypographyVariation.axes(of: ctFont)
        let detail = axes.isEmpty ? font.style : "\(font.style) · Variable: \(ReaderTypographyVariation.summary(axes))"
        return VStack(alignment: .leading, spacing: 6) {
            Text("\(font.family) · \(detail)")
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(hearth.textSecondary)
            Text(ReaderSceneTypographyPreview.excerpt(from: model.lastKnownLocator))
                .font(Font(ctFont))
                .foregroundStyle(hearth.text)
                .lineLimit(3)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(font.family), \(detail)")
    }
}
#endif
