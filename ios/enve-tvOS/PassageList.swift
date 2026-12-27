import SwiftUI

struct PassageList: View, Equatable {
    let chapter: TVStorytellerChapter
    let narratedSegment: Int?
    let browsedSegment: Int?
    let player: TVStorytellerAudioPlayer
    let fontSize: Double
    let face: TVReadingFace
    let wideSpacing: Bool
    let unit: TVHighlightUnit
    let emphasis: TVHighlightStyle
    let accent: Color
    let text: Color
    let textSecondary: Color
    let contextOpacity: Double
    let animates: Bool

    private var target: Int? { browsedSegment ?? narratedSegment }

    var body: some View {
        let paragraph = unit == .paragraph ? chapter.segments.first(where: { $0.id == narratedSegment })?.paragraph : nil
        GeometryReader { geometry in
            ScrollViewReader { proxy in
                ScrollView(.vertical) {
                    VStack(alignment: .leading, spacing: fontSize * 0.7) {
                        if chapter.segments.first?.text != chapter.title {
                            Text(chapter.title)
                                .font(.system(size: fontSize * 0.6, weight: .semibold))
                                .foregroundStyle(textSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        ForEach(chapter.segments) { segment in
                            passage(segment, paragraph: paragraph)
                                .overlay {
                                    if segment.id == narratedSegment, browsedSegment == nil {
                                        PassageScrollGuide(player: player, proxy: proxy, viewport: geometry.size.height, animates: animates)
                                    }
                                }
                                .id(segment.id)
                        }
                    }
                    // Half-viewport padding lets the first and last passages reach the center.
                    .padding(.vertical, geometry.size.height / 2)
                    .padding(.leading, 32)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .scrollIndicators(.hidden)
                .scrollDisabled(true)
                .onAppear { scroll(proxy, animated: false) }
                .onChange(of: target) { scroll(proxy, animated: animates) }
                .onChange(of: fontSize) { scroll(proxy, animated: false) }
                .onChange(of: geometry.size) { scroll(proxy, animated: false) }
            }
            .id(chapter.id)
        }
        .mask {
            LinearGradient(
                stops: [
                    .init(color: .clear, location: 0),
                    .init(color: .black, location: 0.14),
                    .init(color: .black, location: 0.86),
                    .init(color: .clear, location: 1),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
        }
    }

    private func scroll(_ proxy: ScrollViewProxy, animated: Bool) {
        guard let target else { return }
        withAnimation(animated ? .easeInOut(duration: 0.45) : nil) {
            proxy.scrollTo(target, anchor: .center)
        }
    }

    private func passage(_ segment: TVStorytellerTextSegment, paragraph: Int?) -> some View {
        let isNarrated = unit != .off && (segment.id == narratedSegment || segment.paragraph == paragraph)
        let isBrowsed = segment.id == browsedSegment
        let color: Color =
            if isBrowsed { text }
            else if isNarrated && (browsedSegment != nil || emphasis == .accent) { accent }
            else if !isNarrated && emphasis == .focus && unit != .off { text.opacity(contextOpacity) }
            else { text }

        return Text(segment.text)
            .font(.system(size: fontSize, design: face.design))
            .underline(isNarrated && emphasis == .underline, color: accent)
            .lineSpacing(fontSize * (wideSpacing ? 0.55 : 0.3))
            .foregroundStyle(color)
            .background(isNarrated && emphasis == .fill ? accent.opacity(0.32) : Color.clear, in: RoundedRectangle(cornerRadius: 8))
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .overlay(alignment: .leading) {
                if isBrowsed {
                    Capsule()
                        .fill(accent)
                        .frame(width: 6)
                        .offset(x: -24)
                }
            }
            .animation(animates ? .easeInOut(duration: 0.3) : nil, value: color)
    }
}

private struct PassageScrollGuide: View {
    @ObservedObject var player: TVStorytellerAudioPlayer
    let proxy: ScrollViewProxy
    let viewport: CGFloat
    let animates: Bool

    private struct Slice: Hashable {
        let clip: Int
        let index: Int
    }

    var body: some View {
        GeometryReader { geometry in
            let count = TVStorytellerTimeline.sliceCount(height: geometry.size.height, viewport: viewport)
            if count > 1 {
                let clip = player.currentClipIndex
                let target = Slice(clip: clip, index: min(count - 1, Int(player.passageProgress * Double(count))))
                VStack(spacing: 0) {
                    ForEach(0..<count, id: \.self) { index in
                        Color.clear.id(Slice(clip: clip, index: index))
                    }
                }
                .onChange(of: target, initial: true) { previous, current in
                    withAnimation(animates && previous != current ? .easeInOut(duration: 0.4) : nil) {
                        proxy.scrollTo(current, anchor: .center)
                    }
                }
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}
