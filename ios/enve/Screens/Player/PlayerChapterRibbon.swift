import SwiftUI

enum PlayerScrubScope: String, CaseIterable, Identifiable {
    case book
    case chapter

    var id: String { rawValue }

    var title: String {
        switch self {
        case .book: return "Book"
        case .chapter: return "Chapter"
        }
    }
}

struct PlayerChapterRibbon: View {
    let chapters: [Chapter]
    let duration: TimeInterval
    let currentTime: TimeInterval
    let scope: PlayerScrubScope
    let currentChapter: Chapter?
    let tint: Color
    let landmarks: [PlayerLandmark]
    var previewBook: Book? = nil
    var clubStop: TimeInterval? = nil
    var browseTime: TimeInterval? = nil
    var practiceLoop: ClosedRange<TimeInterval>? = nil
    @Binding var scrubTime: TimeInterval?
    let onCommit: (TimeInterval) -> Void

    @Environment(\.hearth) private var hearth
    @State private var lastHapticIndex: Int?
    @State private var dragState: ReaderStripDrag?
    @State private var bounds: ClosedRange<TimeInterval>?
    @GestureState private var dragging = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private let gap: CGFloat = 2
    private let baseHeight: CGFloat = 5
    private let currentHeight: CGFloat = 8
    private let hitHeight: CGFloat = 44

    var body: some View {
        GeometryReader { geo in
            let width = geo.size.width
            let time = scrubTime ?? browseTime ?? currentTime
            HStack(spacing: gap) {
                if scope == .chapter, let currentChapter {
                    segment(width: width, height: currentHeight, fill: fraction(of: time, in: currentChapter))
                } else if !hasUsableBookTimeline || CGFloat(chapters.count) * 5 > width {
                    segment(width: width, height: currentHeight, fill: bookFraction(of: time))
                } else {
                    let available = max(1, width - gap * CGFloat(chapters.count - 1))
                    let current = currentIndex(at: time)
                    ForEach(Array(chapters.enumerated()), id: \.element.id) { index, chapter in
                        let segWidth = available * CGFloat(chapter.duration / max(duration, 1))
                        segment(
                            width: max(segWidth, 2),
                            height: index == current ? currentHeight : baseHeight,
                            fill: segmentFill(chapter: chapter, time: time)
                        )
                    }
                }
            }
            .frame(width: width, height: hitHeight)
            .contentShape(Rectangle())
            .overlay {
                Canvas { context, size in
                    if let practiceLoop, visibleSpan.overlaps(practiceLoop) {
                        let x0 = CGFloat(scrubFraction(of: practiceLoop.lowerBound)) * size.width
                        let x1 = CGFloat(scrubFraction(of: practiceLoop.upperBound)) * size.width
                        let band = CGRect(x: x0, y: size.height / 2 - 7, width: max(x1 - x0, 3), height: 14)
                        context.fill(Path(roundedRect: band, cornerRadius: 4), with: .color(tint.opacity(0.28)))
                        context.stroke(Path(roundedRect: band, cornerRadius: 4), with: .color(tint), lineWidth: 1)
                    }
                    for landmark in PlayerLandmarkLayout.visible(landmarks, in: visibleSpan, width: size.width) {
                        draw(landmark, in: &context, size: size)
                    }
                    if let clubStop, visibleSpan.contains(clubStop) {
                        let x = CGFloat(scrubFraction(of: clubStop)) * size.width
                        context.fill(Path(roundedRect: CGRect(x: x - 1, y: 6, width: 2, height: size.height - 12), cornerRadius: 1), with: .color(hearth.text))
                    }
                    if browseTime != nil, visibleSpan.contains(currentTime) {
                        let x = CGFloat(scrubFraction(of: currentTime)) * size.width
                        let dot = CGRect(x: x - 6, y: size.height / 2 - 6, width: 12, height: 12)
                        context.fill(Path(ellipseIn: dot.insetBy(dx: -2, dy: -2)), with: .color(hearth.bgElevated))
                        context.fill(Path(ellipseIn: dot), with: .color(hearth.text))
                        context.fill(Path(ellipseIn: dot.insetBy(dx: 3, dy: 3)), with: .color(tint))
                    }
                }
                .allowsHitTesting(false)
            }
            .gesture(drag(width: width))
            .onChange(of: dragging) { _, active in
                if !active { endDrag() }
            }
            .onDisappear { endDrag() }
            .overlay(alignment: .topLeading) {
                if let scrubTime {
                    bubble(time: scrubTime, width: width)
                }
            }
            .animation(reduceMotion ? nil : .snappy(duration: 0.18), value: currentIndex(at: time))
        }
        .frame(height: hitHeight)
        .accessibilityElement()
        .accessibilityLabel(browseTime != nil ? "Browse position" : scope == .chapter ? "Chapter position" : "Book position")
        .accessibilityValue(accessibilityPosition)
        .accessibilityAdjustableAction { direction in
            let step: TimeInterval = 30
            let base = browseTime ?? currentTime
            let target: TimeInterval
            switch direction {
            case .increment: target = base + step
            case .decrement: target = base - step
            @unknown default: return
            }
            var bounds = 0...max(duration, 0)
            if scope == .chapter, let currentChapter {
                bounds = currentChapter.start...max(currentChapter.start, currentChapter.end)
            }
            onCommit(min(max(target, bounds.lowerBound), bounds.upperBound))
        }
    }

    private var accessibilityPosition: String {
        let time = browseTime ?? currentTime
        let total = scope == .chapter ? currentChapter?.duration ?? duration : duration
        let elapsed = scope == .chapter ? time - (currentChapter?.start ?? 0) : time
        var parts = ["\(HearthFormat.clock(max(elapsed, 0))) of \(HearthFormat.clock(total))"]
        if browseTime != nil { parts.append("narration at \(HearthFormat.clock(currentTime))") }
        if let practiceLoop {
            parts.append("practice span \(HearthFormat.clock(practiceLoop.lowerBound)) to \(HearthFormat.clock(practiceLoop.upperBound))")
        }
        if let clubStop { parts.append("club stopping point at \(HearthFormat.clock(clubStop))") }
        return parts.joined(separator: ", ")
    }

    private var visibleSpan: ClosedRange<TimeInterval> {
        if scope == .chapter, let currentChapter {
            return currentChapter.start...max(currentChapter.start, currentChapter.end)
        }
        return 0...max(duration, 0)
    }

    private func draw(_ landmark: PlayerLandmark, in context: inout GraphicsContext, size: CGSize) {
        let x = CGFloat(scrubFraction(of: landmark.position)) * size.width
        switch landmark.kind {
        case .bookmark, .note:
            let flag = ReaderSilkRibbon().path(in: CGRect(x: x - 3, y: 4, width: 6, height: 12))
            context.fill(flag, with: .color(landmark.kind == .bookmark ? hearth.ember : hearth.text))
        case .clip:
            let endX = CGFloat(scrubFraction(of: landmark.end ?? landmark.position)) * size.width
            let bar = CGRect(x: x, y: size.height - 14, width: max(endX - x, 4), height: 4)
            context.fill(Path(roundedRect: bar, cornerRadius: 2), with: .color(hearth.ember))
        case .sleepStart:
            let ring = CGRect(x: x - 3.5, y: size.height - 15, width: 7, height: 7)
            context.stroke(Path(ellipseIn: ring), with: .color(hearth.textSecondary), lineWidth: 1.5)
        }
    }

    private func pastClubStop(_ time: TimeInterval) -> Bool {
        clubStop.map { time > $0 } ?? false
    }

    private func segment(width: CGFloat, height: CGFloat, fill: Double) -> some View {
        ZStack(alignment: .leading) {
            Capsule().fill(trackColor)
            Rectangle()
                .fill(tint)
                .frame(width: width * CGFloat(min(max(fill, 0), 1)))
        }
        .clipShape(Capsule())
        .frame(width: width, height: height)
    }

    private func bubble(time: TimeInterval, width: CGFloat) -> some View {
        let x = CGFloat(scrubFraction(of: time)) * width
        let bubbleWidth = min(width, 214)
        return VStack(spacing: 2) {
            if let index = currentIndex(at: time), !pastClubStop(time) {
                Text(chapters[index].title)
                    .font(.hearthUI(13, weight: .semibold))
                    .lineLimit(1)
            }
            if let previewBook, !pastClubStop(time) {
                PlayerPassagePreview(book: previewBook, time: time)
            }
            HStack(spacing: 7) {
                Text(HearthFormat.clock(time))
                if let speed = dragState?.speed, speed < 1 {
                    Text("\(speed.formatted())× precision")
                }
            }
            .font(.hearthUI(12, weight: .medium).monospacedDigit())
        }
        .foregroundStyle(hearth.text)
        .frame(width: max(0, bubbleWidth - 24))
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(hearth.hairline))
        .alignmentGuide(.top) { dimensions in dimensions.height + 4 }
        .offset(x: min(max(x - bubbleWidth / 2, 0), width - bubbleWidth))
        .allowsHitTesting(false)
        .transition(.opacity)
    }

    private func endDrag() {
        dragState = nil
        bounds = nil
        scrubTime = nil
    }

    private func drag(width: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .updating($dragging) { _, active, _ in active = true }
            .onChanged { value in
                guard width > 0, duration > 0 else { return }
                if bounds == nil {
                    if scope == .chapter, let currentChapter, currentChapter.duration > 0 {
                        bounds = currentChapter.start...currentChapter.end
                    } else {
                        bounds = 0...duration
                    }
                }
                guard let bounds else { return }
                var drag = dragState ?? ReaderStripDrag(x: value.startLocation.x, width: width, reversed: false)
                drag.move(to: value.location.x, rise: -value.translation.height, width: width, reversed: false)
                let time = bounds.lowerBound + drag.fraction * (bounds.upperBound - bounds.lowerBound)
                let index = currentIndex(at: time)
                if dragState?.speed != drag.speed {
                    PlatformHaptics.impact(.light)
                } else if index != lastHapticIndex {
                    PlatformHaptics.selection()
                }
                lastHapticIndex = index
                dragState = drag
                scrubTime = time
            }
            .onEnded { value in
                defer { endDrag() }
                guard value.location.y < hitHeight + 44, let scrubTime else { return }
                PlatformHaptics.impact(.medium)
                onCommit(scrubTime)
            }
    }

    private func scrubFraction(of time: TimeInterval) -> Double {
        if scope == .chapter, let currentChapter {
            return fraction(of: time, in: currentChapter)
        }
        return bookFraction(of: time)
    }

    private func bookFraction(of time: TimeInterval) -> Double {
        duration > 0 ? min(max(time / duration, 0), 1) : 0
    }

    private func fraction(of time: TimeInterval, in chapter: Chapter) -> Double {
        chapter.duration > 0 ? min(max((time - chapter.start) / chapter.duration, 0), 1) : 0
    }

    private func segmentFill(chapter: Chapter, time: TimeInterval) -> Double {
        guard chapter.duration > 0 else { return time >= chapter.end ? 1 : 0 }
        return (time - chapter.start) / chapter.duration
    }

    private func currentIndex(at time: TimeInterval) -> Int? {
        guard !chapters.isEmpty else { return nil }
        return chapters.lastIndex { $0.start <= time } ?? 0
    }

    private var hasUsableBookTimeline: Bool {
        guard duration > 0, !chapters.isEmpty else { return false }
        guard chapters.allSatisfy({ $0.duration > 0 }) else { return false }
        guard chapters.first?.start ?? duration <= max(1, duration * 0.01) else { return false }
        guard chapters.last?.end ?? 0 >= duration * 0.9 else { return false }
        return zip(chapters, chapters.dropFirst()).allSatisfy { previous, next in
            next.start >= previous.start && next.end > previous.end
        }
    }

    private var trackColor: Color {
        hearth.isInk ? .white.opacity(0.14) : .black.opacity(0.10)
    }
}

struct PlayerPassagePreview: View {
    let book: Book
    let time: TimeInterval
    @Environment(\.profileSession) private var session
    @State private var loadedHref: String?
    @State private var excerpts: [Int: String] = [:]

    var body: some View {
        let timeline = session?.playback.mediaOverlay.narrationTimeline(for: book)
        let index = timeline?.clipIndex(atAudioTime: time)
        let href = index.flatMap { timeline?.clips[$0].textHref }
        Group {
            if let index, let timeline, href == loadedHref,
               time >= timeline.clipTimings[index].audioStart, time < timeline.clipTimings[index].audioEnd,
               let text = excerpts[index] {
                Text(text)
                    .font(.hearthDisplay(15))
                    .multilineTextAlignment(.center)
                    .lineLimit(3)
            }
        }
        .task(id: href) {
            guard let href, let timeline, loadedHref != href else { return }
            try? await Task.sleep(for: .milliseconds(140))
            guard !Task.isCancelled, let url = session?.ebooks.resolveEbookForOverlay(book: book),
                  let html = await ReadAloudLyricsBuilder.chapterHTML(epubURL: url, href: href),
                  !Task.isCancelled else { return }
            let lines = ReadAloudLyricsBuilder.lines(for: timeline.clips, inHTML: html, matching: href)
            excerpts = Dictionary(uniqueKeysWithValues: lines.map { ($0.clipIndex, $0.text) })
            loadedHref = href
        }
    }
}
