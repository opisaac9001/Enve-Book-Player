import SwiftUI

struct PlayerReadAloudLyricsView: View {
    let book: Book
    let width: CGFloat
    let currentTime: TimeInterval
    let ambient: Color
    let onSeek: (TimeInterval) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.profileSession) private var capturedSession
    private var profileSession: ProfileSession { capturedSession ?? .owner }
    @AppStorage("player.readAloud.upcomingLines") private var upcomingStyle = UpcomingLineStyle.show
    @AppStorage("player.readAloud.activePlacement") private var placement = ActiveLinePlacement.middle
    @State private var lines: [ReadAloudLyricLine] = []
    @State private var loadedHref: String?
    @State private var isFollowSuspended = false

    private var height: CGFloat { width * book.hearthCoverRatio }

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                .fill(.ultraThinMaterial)
            RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                .fill(ambient.opacity(0.12))
            RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                .strokeBorder(hearth.hairline.opacity(0.7), lineWidth: 1)
            content
        }
        .frame(width: width, height: height)
        .overlay(alignment: .topTrailing) {
            if !lines.isEmpty { optionsMenu }
        }
        .clipShape(RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous))
        .accessibilityIdentifier("Player.ReadMode")
        .task(id: activeHref) { await loadLines() }
    }

    @ViewBuilder
    private var content: some View {
        if lines.isEmpty {
            VStack(spacing: 8) {
                StorytellerReadAloudMark()
                    .frame(width: 20, height: 23)
                    .foregroundStyle(hearth.textSecondary.opacity(0.5))
                Text(timeline == nil ? "Preparing the narration…" : "No narrated text for this chapter.")
                    .font(.hearthUI(12))
                    .foregroundStyle(hearth.textSecondary)
                    .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 24)
        } else {
            ScrollViewReader { proxy in
                let spokenIndex = spokenThroughIndex
                ScrollView(showsIndicators: false) {
                    LazyVStack(alignment: .leading, spacing: 2) {
                        Color.clear.frame(height: height * placement.anchor.y)
                        ForEach(Array(lines.enumerated()), id: \.element.id) { index, line in
                            row(line, upcomingDistance: spokenIndex.map { index - $0 } ?? (index + 1)) {
                                seek(to: line)
                                isFollowSuspended = false
                                scroll(proxy, to: line.id)
                            }
                            .id(line.id)
                        }
                        Color.clear.frame(height: height * (1 - placement.anchor.y))
                    }
                    .padding(.horizontal, 20)
                }
                .modifier(ManualScrollObserver { isFollowSuspended = true })
                .onChange(of: activeLineId) { _, active in
                    guard !isFollowSuspended else { return }
                    scroll(proxy, to: active)
                }
                .onChange(of: placement) {
                    guard !isFollowSuspended else { return }
                    scroll(proxy, to: activeLineId)
                }
                .onAppear { scroll(proxy, to: activeLineId, animated: false) }
                .mask { edgeFade }
                .overlay(alignment: placement == .bottom ? .top : .bottom) {
                    if isFollowSuspended, activeLineId != nil {
                        returnButton {
                            isFollowSuspended = false
                            scroll(proxy, to: activeLineId)
                        }
                    }
                }
            }
        }
    }

    private func row(
        _ line: ReadAloudLyricLine,
        upcomingDistance: Int,
        onTap: @escaping () -> Void
    ) -> some View {
        let isActive = line.id == activeLineId
        let style = !isActive && upcomingDistance > 0 ? upcomingStyle : .show
        return Text(line.text)
            .font(.hearthDisplay(isActive ? 19 : 16, weight: isActive ? .semibold : .regular))
            .foregroundStyle(hearth.text.opacity(isActive ? 1 : style.opacity(distance: upcomingDistance)))
            .lineSpacing(3)
            .blur(radius: style == .blur ? 6 : 0)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.vertical, 7)
            .contentShape(Rectangle())
            .onTapGesture(perform: onTap)
            .allowsHitTesting(style != .hide)
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.28), value: isActive)
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.28), value: style)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(style == .blur ? Text("Upcoming line") : Text(line.text))
            .accessibilityAddTraits(isActive ? [.isButton, .isSelected] : .isButton)
            .accessibilityHidden(style == .hide)
    }

    private var optionsMenu: some View {
        Menu {
            Picker(selection: $upcomingStyle) {
                ForEach(UpcomingLineStyle.allCases, id: \.self) { style in
                    Label(style.title, systemImage: style.systemImage).tag(style)
                }
            } label: {
                Label("Upcoming Lines", systemImage: "text.line.last.and.arrowtriangle.forward")
            }
            .pickerStyle(.menu)
            Picker(selection: $placement) {
                ForEach(ActiveLinePlacement.allCases, id: \.self) { placement in
                    Label(placement.title, systemImage: placement.systemImage).tag(placement)
                }
            } label: {
                Label("Current Line Position", systemImage: "text.alignleft")
            }
            .pickerStyle(.menu)
        } label: {
            Image(systemName: "text.quote")
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(hearth.textSecondary)
                .frame(width: 30, height: 30)
                .background {
                    HearthChromeBackground(shape: .circle, fill: hearth.bgElevated, stroke: hearth.hairline)
                }
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .padding(4)
        .accessibilityLabel("Read-along display options")
    }

    private func returnButton(action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label("Current Line", systemImage: placement == .bottom ? "arrow.up" : "arrow.down")
                .font(.hearthUI(12, weight: .semibold))
                .foregroundStyle(hearth.text)
                .padding(.horizontal, 12)
                .frame(minHeight: 32)
                .background {
                    HearthChromeBackground(shape: .capsule, fill: hearth.bgElevated, stroke: hearth.hairline, shadow: true)
                }
                .frame(minHeight: 44)
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .padding(.vertical, 6)
        .accessibilityLabel("Return to current line")
    }

    private var edgeFade: some View {
        let anchor = placement.anchor.y
        let solidTop = max(0.08, anchor - 0.2)
        let solidBottom = min(0.92, anchor + 0.2)
        return LinearGradient(
            stops: [
                .init(color: .clear, location: 0),
                .init(color: .black.opacity(0.35), location: solidTop * 0.4),
                .init(color: .black, location: solidTop),
                .init(color: .black, location: solidBottom),
                .init(color: .black.opacity(0.35), location: 1 - (1 - solidBottom) * 0.4),
                .init(color: .clear, location: 1),
            ],
            startPoint: .top,
            endPoint: .bottom
        )
    }

    private func scroll(_ proxy: ScrollViewProxy, to id: String?, animated: Bool = true) {
        guard let id else { return }
        if animated && !reduceMotion {
            withAnimation(.easeInOut(duration: 0.4)) { proxy.scrollTo(id, anchor: placement.anchor) }
        } else {
            proxy.scrollTo(id, anchor: placement.anchor)
        }
    }

    private var timeline: MediaOverlayTimeline? {
        profileSession.playback.mediaOverlay.activeResult?.timeline
    }

    private var activeClipIndex: Int? {
        timeline?.clipIndex(atAudioTime: currentTime)
    }

    private var activeHref: String? {
        guard let index = activeClipIndex, let clips = timeline?.clips, clips.indices.contains(index)
        else { return nil }
        return clips[index].textHref
    }

    private var activeLineId: String? {
        guard let index = activeClipIndex, let clips = timeline?.clips, clips.indices.contains(index)
        else { return nil }
        return clips[index].fragmentId
    }

    private var spokenThroughIndex: Int? {
        guard let clip = activeClipIndex else { return nil }
        return lines.lastIndex { $0.clipIndex <= clip } ?? -1
    }

    private func seek(to line: ReadAloudLyricLine) {
        guard let audioTime = timeline?.audioTime(forClipIndex: line.clipIndex) else { return }
        PlatformHaptics.selection()
        onSeek(audioTime)
    }

    private func loadLines() async {
        guard let href = activeHref, href != loadedHref else { return }
        guard let clips = timeline?.clips,
            let epubURL = profileSession.ebooks.resolveEbookForOverlay(book: book),
            let html = await ReadAloudLyricsBuilder.chapterHTML(epubURL: epubURL, href: href)
        else { return }
        lines = ReadAloudLyricsBuilder.lines(for: clips, inHTML: html, matching: href)
        loadedHref = href
    }
}

private enum UpcomingLineStyle: String, CaseIterable {
    case show, fade, blur, hide

    var title: String {
        switch self {
        case .show: "Show"
        case .fade: "Fade"
        case .blur: "Blur"
        case .hide: "Hide"
        }
    }

    var systemImage: String {
        switch self {
        case .show: "eye"
        case .fade: "circle.lefthalf.filled"
        case .blur: "drop"
        case .hide: "eye.slash"
        }
    }

    func opacity(distance: Int) -> Double {
        switch self {
        case .show: 0.4
        case .fade: max(0.05, 0.4 * pow(0.6, Double(distance - 1)))
        case .blur: 0.35
        case .hide: 0
        }
    }
}

private enum ActiveLinePlacement: String, CaseIterable {
    case top, middle, bottom

    var title: String {
        switch self {
        case .top: "Top"
        case .middle: "Middle"
        case .bottom: "Bottom"
        }
    }

    var systemImage: String {
        switch self {
        case .top: "rectangle.tophalf.inset.filled"
        case .middle: "rectangle.center.inset.filled"
        case .bottom: "rectangle.bottomhalf.inset.filled"
        }
    }

    var anchor: UnitPoint {
        switch self {
        case .top: UnitPoint(x: 0.5, y: 0.22)
        case .middle: .center
        case .bottom: UnitPoint(x: 0.5, y: 0.75)
        }
    }
}

// Only user-driven scrolling should suspend follow; programmatic `scrollTo` must not.
private struct ManualScrollObserver: ViewModifier {
    let onManualScroll: () -> Void

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.onScrollPhaseChange { _, phase in
                if phase == .interacting { onManualScroll() }
            }
        } else {
            content.simultaneousGesture(DragGesture(minimumDistance: 12).onChanged { _ in onManualScroll() })
        }
    }
}
