import Combine
import SwiftUI

struct ReaderAppearanceTray: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    private let fontLibrary = ReaderFontLibrary.shared
    @State private var showingFontBrowser = false
    @State private var editingControls = false
    @State private var expandedType = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                DisclosureGroup {
                    ReaderAppearanceOverridesInspector(model: model)
                        .padding(.top, 12)
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Where settings apply")
                            .font(.hearthUI(15, weight: .semibold))
                            .foregroundStyle(hearth.text)
                        Text("This book's own settings and your profile defaults")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                }
                .tint(hearth.ember)
                switch model.state {
                case .readyComic:
                    brightnessControl
                    comicControls
                    gestureToggles
                case .readyPDF:
                    HStack {
                        Overline("PDF appearance")
                        Spacer()
                        Button("Done") { dismiss() }
                            .tint(hearth.ember)
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityIdentifier("reader-pdf-appearance-done")
                    }
                    brightnessControl
                    flowControls
                    pdfLayoutControls
                    gestureToggles
                default:
                    epubControls
                }
                ReaderControlsPreferenceSection(model: model)
                ReaderPaperSoundControls()
                nextSeriesControls
            }
            .padding(.horizontal, 20)
            .padding(.top, 26)
            .padding(.bottom, 44)
        }
        .scrollIndicators(.hidden)
        .overlay { ReaderSceneWeatherGlimpse(glimpse: ReaderSceneAmbiencePlayer.shared.glimpse) }
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .background(hearth.bg)
        .hearthPresentationBackground()
        .onAppear { fontLibrary.loadInstalledFonts() }
        .sheet(isPresented: $editingControls) {
            ReaderToolbarEditor(tapEdges: $model.appearance.tapEdgesTurnPages)
        }
        .sheet(isPresented: $showingFontBrowser) {
            ReaderFontBrowser(model: model)
        }
    }

    @ViewBuilder
    private var epubControls: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Theme")
            readerToggle(
                "Follow system appearance",
                isOn: Binding(
                    get: { model.appearance.themeMode == .automatic },
                    set: {
                        PlatformHaptics.selection()
                        model.appearance.themeMode = $0 ? .automatic : .fixed
                    }
                )
            )

            if model.appearance.themeMode == .automatic {
                VStack(spacing: 8) {
                    ReaderAutomaticThemeRow(
                        title: "Light mode",
                        selection: Binding(
                            get: { model.appearance.lightTheme },
                            set: { model.appearance.lightTheme = $0 }
                        )
                    )
                    ReaderAutomaticThemeRow(
                        title: "Dark mode",
                        selection: Binding(
                            get: { model.appearance.darkTheme },
                            set: { model.appearance.darkTheme = $0 }
                        )
                    )
                }
                Text("The reader changes with the app and system appearance.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            } else {
                HStack(spacing: 10) {
                    ForEach(ReaderThemeOption.allCases) { option in
                        ReaderThemeCard(option: option, isSelected: model.appearance.theme == option) {
                            PlatformHaptics.selection()
                            model.appearance.theme = option
                        }
                    }
                }
            }
        }

        brightnessControl

        if !model.isFixedLayoutBook {
            VStack(alignment: .leading, spacing: 4) {
                ReaderStepperRow(
                    title: "Text size",
                    display: "\(Int((model.appearance.fontSize * 100).rounded()))%",
                    decreaseLabel: "Smaller text",
                    increaseLabel: "Larger text",
                    onDecrease: { adjustFontSize(-0.1) },
                    onIncrease: { adjustFontSize(0.1) }
                )
                DisclosureGroup("Spacing and minimum size", isExpanded: $expandedType) {
                    spacingControls
                }
                .font(.hearthUI(15, weight: .medium))
                .tint(hearth.ember)
                .padding(.vertical, 8)
            }

            ReaderEnvironmentControls(model: model)

            flowControls

            ReaderScenePageTurnSampler(appearance: model.effectiveAppearance) { style in
                var appearance = model.appearance
                appearance.scrollEnabled = style == .scroll
                if style != .scroll { appearance.pageTurnAnimation = style == .curl ? .curl : .standard }
                model.appearance = appearance
            }

            typesettingToggles

            gestureToggles

            bionicToggle

            ReaderFocusControls(model: model)

            ambienceControls

            ReaderStudioControls(model: model, publication: model.readerPublication)

            ReaderSceneTypographyPreview(model: model)

            fontLibrarySection
        } else {
            pageTurnControls
            ambienceControls
        }
    }

    private var ambienceControls: some View {
        ReaderSceneAmbienceControls(model: model, showsGlimpse: model.presetStore.showsWeatherGlimpse)
    }

    private var spacingControls: some View {
        VStack(alignment: .leading, spacing: 4) {
            ReaderStepperRow(
                title: "Minimum size",
                display: model.appearance.minimumFontSize > 0 ? "\(Int(model.appearance.minimumFontSize)) pt" : "Off",
                decreaseLabel: "Lower the minimum text size",
                increaseLabel: "Raise the minimum text size",
                onDecrease: { adjustMinimumFontSize(-2) },
                onIncrease: { adjustMinimumFontSize(2) }
            )
            ReaderStepperRow(
                title: "Line height",
                display: String(format: "%.2f", model.appearance.lineHeight),
                decreaseLabel: "Tighter line spacing",
                increaseLabel: "Looser line spacing",
                onDecrease: { adjustLineHeight(-0.05) },
                onIncrease: { adjustLineHeight(0.05) }
            )
            ReaderStepperRow(
                title: "Margins",
                display: String(format: "%.1f", model.appearance.pageMargins),
                decreaseLabel: "Narrower margins",
                increaseLabel: "Wider margins",
                onDecrease: { adjustMargins(-0.1) },
                onIncrease: { adjustMargins(0.1) }
            )
            ReaderStepperRow(
                title: "Top & bottom",
                display: String(format: "%.1f", model.appearance.topMargins),
                decreaseLabel: "Smaller top and bottom margins",
                increaseLabel: "Larger top and bottom margins",
                onDecrease: { adjustVerticalMargins(-0.1) },
                onIncrease: { adjustVerticalMargins(0.1) }
            )
            ReaderStepperRow(
                title: "Paragraph spacing",
                display: String(format: "%.2f", model.appearance.paragraphSpacing),
                decreaseLabel: "Less paragraph spacing",
                increaseLabel: "More paragraph spacing",
                onDecrease: { adjust(\.paragraphSpacing, by: -0.25, min: 0, max: 2) },
                onIncrease: { adjust(\.paragraphSpacing, by: 0.25, min: 0, max: 2) }
            )
            ReaderStepperRow(
                title: "Paragraph indent",
                display: String(format: "%.2f", model.appearance.paragraphIndent),
                decreaseLabel: "Less paragraph indentation",
                increaseLabel: "More paragraph indentation",
                onDecrease: { adjust(\.paragraphIndent, by: -0.25, min: 0, max: 3) },
                onIncrease: { adjust(\.paragraphIndent, by: 0.25, min: 0, max: 3) }
            )
            ReaderStepperRow(
                title: "Word spacing",
                display: String(format: "%.2f", model.appearance.wordSpacing),
                decreaseLabel: "Less word spacing",
                increaseLabel: "More word spacing",
                onDecrease: { adjust(\.wordSpacing, by: -0.1, min: 0, max: 1) },
                onIncrease: { adjust(\.wordSpacing, by: 0.1, min: 0, max: 1) }
            )
            ReaderStepperRow(
                title: "Letter spacing",
                display: String(format: "%.2f", model.appearance.letterSpacing),
                decreaseLabel: "Less letter spacing",
                increaseLabel: "More letter spacing",
                onDecrease: { adjust(\.letterSpacing, by: -0.05, min: 0, max: 0.5) },
                onIncrease: { adjust(\.letterSpacing, by: 0.05, min: 0, max: 0.5) }
            )
        }
    }

    private var bionicToggle: some View {
        VStack(alignment: .leading, spacing: 6) {
            Toggle(
                isOn: Binding(
                    get: { model.appearance.bionicReading },
                    set: { model.appearance.bionicReading = $0 }
                )
            ) {
                Text("Bionic reading")
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
            }
            .tint(hearth.ember)
            Text("Bolds the first letters of each word to anchor the eye.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .padding(.vertical, 2)
    }

    private var brightnessControl: some View {
        VStack(alignment: .leading, spacing: 8) {
            Overline("Reader dimmer")
            HStack(spacing: 12) {
                Image(systemName: "sun.min").font(.hearthUI(13)).foregroundStyle(hearth.textSecondary)
                Slider(
                    value: Binding(
                        get: { model.appearance.brightness },
                        set: { model.appearance.brightness = $0 }
                    ),
                    in: 0.2...1.0
                )
                .tint(hearth.ember)
                .accessibilityLabel("Reader dimmer")
                .accessibilityValue("\(Int((model.appearance.brightness * 100).rounded())) percent brightness")
                Image(systemName: "sun.max.fill").font(.hearthUI(13)).foregroundStyle(hearth.textSecondary)
            }
        }
    }

    private var typesettingToggles: some View {
        VStack(alignment: .leading, spacing: 8) {
            Overline("Typesetting")
            readerToggle(
                "Justified text",
                isOn: Binding(
                    get: { model.appearance.justifiedText },
                    set: { model.appearance.justifiedText = $0 }
                )
            )
            readerToggle(
                "Hyphenation",
                isOn: Binding(
                    get: { model.appearance.hyphenation },
                    set: { model.appearance.hyphenation = $0 }
                )
            )
            readerToggle(
                "Respect publisher styling",
                isOn: Binding(
                    get: { model.appearance.publisherStyles },
                    set: { model.appearance.publisherStyles = $0 }
                )
            )
        }
    }

    private var gestureToggles: some View {
        VStack(alignment: .leading, spacing: 8) {
            Overline("Page turns")
            Button {
                editingControls = true
            } label: {
                HStack {
                    Label("Toolbar and tap zones", systemImage: "hand.tap")
                    Spacer()
                    Image(systemName: "chevron.right")
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .font(.hearthUI(15, weight: .medium))
            .tint(hearth.ember)
            .accessibilityIdentifier("reader-toolbar-editor")
            readerToggle(
                "Tap the edges",
                isOn: Binding(
                    get: { model.appearance.tapEdgesTurnPages },
                    set: { model.appearance.tapEdgesTurnPages = $0 }
                )
            )
            readerToggle(
                "Volume buttons",
                isOn: Binding(
                    get: { model.appearance.volumeButtonsTurnPages },
                    set: { model.appearance.volumeButtonsTurnPages = $0 }
                )
            )
            readerToggle(
                "Keyboards and page turners",
                isOn: Binding(
                    get: { model.appearance.keyboardTurnsPages },
                    set: { model.appearance.keyboardTurnsPages = $0 }
                )
            )
            .accessibilityIdentifier("reader-keyboard-page-turns")
            readerToggle(
                "Game controllers",
                isOn: Binding(
                    get: { model.appearance.gameControllersTurnPages },
                    set: { model.appearance.gameControllersTurnPages = $0 }
                )
            )
            .accessibilityIdentifier("reader-game-controller-page-turns")
            Text("Arrows, Page Up and Down, Space, Return, F1 and F2, or a controller’s shoulder buttons, triggers and D-pad. Press Up twice to hold your place or Down twice to return in ebooks and PDFs.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var nextSeriesControls: some View {
        VStack(alignment: .leading, spacing: 8) {
            Overline("At the end")
            readerToggle(
                "Suggest the next book",
                isOn: Binding(
                    get: { model.appearance.showNextSeriesPrompt },
                    set: { model.appearance.showNextSeriesPrompt = $0 }
                )
            )
            if model.appearance.showNextSeriesPrompt {
                HStack(spacing: 8) {
                    ForEach(ReaderNextSeriesPromptPlacement.allCases) { placement in
                        HearthChip(
                            title: placement.label,
                            isSelected: model.appearance.nextSeriesPromptPlacement == placement
                        ) {
                            PlatformHaptics.selection()
                            model.appearance.nextSeriesPromptPlacement = placement
                        }
                    }
                }
                .accessibilityElement(children: .contain)
                .accessibilityLabel("Next book suggestion position")
            }
        }
    }

    private func readerToggle(_ title: String, isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            Text(title)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
        }
        .tint(hearth.ember)
    }

    private var flowControls: some View {
        let isPDF: Bool
        if case .readyPDF = model.state {
            isPDF = true
        } else {
            isPDF = false
        }
        let scrollEnabled = isPDF ? model.appearance.pdfScrollEnabled : model.appearance.scrollEnabled
        return VStack(alignment: .leading, spacing: 12) {
            Overline("Page flow")
            HStack(spacing: 8) {
                HearthChip(title: "Paged", isSelected: !scrollEnabled) {
                    PlatformHaptics.selection()
                    if isPDF {
                        model.appearance.pdfScrollEnabled = false
                    } else {
                        model.appearance.scrollEnabled = false
                    }
                }
                HearthChip(title: "Scrolled", isSelected: scrollEnabled) {
                    PlatformHaptics.selection()
                    if isPDF {
                        model.appearance.pdfScrollEnabled = true
                    } else {
                        model.appearance.scrollEnabled = true
                    }
                }
            }
            if !scrollEnabled {
                if !isPDF && !model.isFixedLayoutBook {
                    Overline("Columns")
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 8) { columnOptions }.fixedSize(horizontal: true, vertical: false)
                        VStack(alignment: .leading, spacing: 8) { columnOptions }
                    }
                }
                pageTurnControls
            }
        }
    }

    @ViewBuilder
    private var columnOptions: some View {
        ForEach(ReaderColumnOption.allCases) { option in
            HearthChip(title: option.label, isSelected: model.appearance.columnMode == option) {
                PlatformHaptics.selection()
                model.appearance.columnMode = option
            }
            .accessibilityLabel(option == .auto ? "Automatic columns" : option.label)
        }
    }

    @ViewBuilder
    private var pageTurnControls: some View {
        switch model.state {
        case .readyEPUB, .readyFoliate, .readyPDF:
            VStack(alignment: .leading, spacing: 12) {
                Overline("Page turn")
                HStack(spacing: 8) {
                    ForEach(ReaderPageTurnAnimation.allCases) { animation in
                        HearthChip(title: animation.label, isSelected: model.appearance.pageTurnAnimation == animation) {
                            PlatformHaptics.selection()
                            model.appearance.pageTurnAnimation = animation
                        }
                        .accessibilityIdentifier("reader-page-turn-\(animation.rawValue)")
                    }
                }
                if model.appearance.pageTurnAnimation == .curl {
                    ReaderCurlControls()
                }
            }
        default:
            EmptyView()
        }
    }

    private var pdfLayoutControls: some View {
        let layout = model.pdfLayout
        return VStack(alignment: .leading, spacing: 12) {
            Overline("Pages")
            VStack(spacing: 0) {
                comicToggleRow(
                    title: "Two-page view",
                    note: "Show facing pages side by side.",
                    isOn: Binding(
                        get: { model.pdfLayout.twoPageEnabled },
                        set: { value in
                            PlatformHaptics.selection()
                            var next = model.pdfLayout
                            next.twoPageEnabled = value
                            model.setPDFLayout(next)
                        }
                    )
                )
                .accessibilityIdentifier("reader-pdf-two-page")
                comicDivider
                comicToggleRow(
                    title: "Show cover separately",
                    note: "Keep the first page on its own, then pair the rest.",
                    isOn: Binding(
                        get: { model.pdfLayout.showsCoverSeparately },
                        set: { value in
                            PlatformHaptics.selection()
                            var next = model.pdfLayout
                            next.showsCoverSeparately = value
                            model.setPDFLayout(next)
                        }
                    )
                )
                .accessibilityIdentifier("reader-pdf-cover-separately")
                .disabled(!layout.twoPageEnabled)
                .opacity(layout.twoPageEnabled ? 1 : 0.48)
            }
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
            Overline("Page adjust")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(PDFPageAdjust.allCases) { adjust in
                        HearthChip(title: adjust.label, isSelected: layout.pageAdjust == adjust) {
                            PlatformHaptics.selection()
                            var next = model.pdfLayout
                            next.pageAdjust = adjust
                            model.setPDFLayout(next)
                        }
                        .accessibilityIdentifier("reader-pdf-page-adjust-\(adjust.rawValue)")
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Page adjust")
        }
    }

    private var fontLibrarySection: some View {
        Button {
            showingFontBrowser = true
        } label: {
            HStack(spacing: 10) {
                Image(systemName: "textformat")
                    .font(.hearthUI(14, weight: .medium))
                    .foregroundStyle(hearth.ember)
                VStack(alignment: .leading, spacing: 3) {
                    Text("Browse fonts")
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Text("Download from Google Fonts or bring in your own.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                Spacer()
                Image(systemName: "chevron.right")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 13)
            .contentShape(Rectangle())
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
        }
        .buttonStyle(PressableStyle())
        .accessibilityIdentifier("reader-font-browser")
    }

    @ViewBuilder
    private var comicControls: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Page flow")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    HearthChip(
                        title: model.comicLayoutOverride == nil ? "Auto · \(Self.comicLayoutTitle(model.autoComicLayout))" : "Auto",
                        isSelected: model.comicLayoutOverride == nil
                    ) {
                        PlatformHaptics.selection()
                        model.setComicLayoutOverride(nil)
                    }
                    ForEach(ReaderComicLayoutOption.allCases) { layout in
                        HearthChip(title: Self.comicLayoutTitle(layout), isSelected: model.comicLayoutOverride == layout) {
                            PlatformHaptics.selection()
                            model.setComicLayoutOverride(layout)
                        }
                    }
                }
            }
            Text("Auto follows the series or the file, then your default.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Default page flow")
            HStack(spacing: 8) {
                ForEach(ReaderComicLayoutOption.allCases) { layout in
                    comicLayoutChip(layout, title: Self.comicLayoutTitle(layout))
                }
            }
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Page fit")
            HStack(spacing: 8) {
                ForEach(ComicPageFit.allCases) { fit in
                    HearthChip(title: fit.label, isSelected: model.appearance.comicPageFit == fit) {
                        PlatformHaptics.selection()
                        model.appearance.comicPageFit = fit
                    }
                }
            }
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Zoom")
            VStack(spacing: 0) {
                comicToggleRow(
                    title: "Tap-to-zoom",
                    note: "Let a double tap move closer to the art.",
                    isOn: Binding(
                        get: { model.appearance.comicZoomEnabled },
                        set: { value in
                            PlatformHaptics.selection()
                            model.appearance.comicZoomEnabled = value
                        }
                    )
                )
                comicDivider
                comicToggleRow(
                    title: "One-handed zoom",
                    note: "A thumb-friendly zoom path for page turns.",
                    isOn: Binding(
                        get: { model.appearance.comicOneHandedZoom },
                        set: { value in
                            PlatformHaptics.selection()
                            model.appearance.comicOneHandedZoom = value
                        }
                    )
                )
                .disabled(!model.appearance.comicZoomEnabled)
                .opacity(model.appearance.comicZoomEnabled ? 1 : 0.48)
            }
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Small lettering")
            VStack(spacing: 0) {
                comicToggleRow(
                    title: "Hold to magnify",
                    note: model.appearance.comicOneHandedZoom && model.appearance.comicZoomEnabled
                        ? "One-handed zoom uses the hold. Use Inspect in the toolbar instead."
                        : "Press and hold a page to magnify the lettering under your finger.",
                    isOn: comicToggle(\.comicHoldToInspect)
                )
                comicDivider
                comicToggleRow(
                    title: "Page overview",
                    note: "A movable map of the page while you are zoomed in.",
                    isOn: comicToggle(\.comicOverviewMap)
                )
                comicDivider
                comicToggleRow(
                    title: "Stronger contrast",
                    note: "Deepens faint ink. Turning it off restores the page exactly.",
                    isOn: comicToggle(\.comicContrastBoost)
                )
            }
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Next issue")
            comicToggleRow(
                title: "Ready the next issue",
                note: "After the next issue is offered, fetch its opening page when your data, battery and memory allow. Nothing counts as read until you open it.",
                isOn: comicToggle(\.comicPrepareNextIssue)
            )
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Landscape")
            comicToggleRow(
                title: "Two-page spread",
                note: "Pair facing pages when the device turns sideways. Wide pages stay full width.",
                isOn: Binding(
                    get: { model.appearance.comicLandscapeSpread },
                    set: { value in
                        PlatformHaptics.selection()
                        model.appearance.comicLandscapeSpread = value
                    }
                )
            )
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Background")
            HStack(spacing: 8) {
                ForEach(ComicBackgroundColor.allCases) { color in
                    HearthChip(title: color.label, isSelected: model.appearance.comicBackgroundColor == color) {
                        PlatformHaptics.selection()
                        model.appearance.comicBackgroundColor = color
                    }
                }
            }
        }
    }

    private static func comicLayoutTitle(_ layout: ReaderComicLayoutOption) -> String {
        switch layout {
        case .scroll: "Scroll"
        case .leftToRight: "Left to right"
        case .rightToLeft: "Right to left"
        }
    }

    private func comicLayoutChip(_ layout: ReaderComicLayoutOption, title: String) -> some View {
        HearthChip(title: title, isSelected: model.appearance.comicLayout == layout) {
            PlatformHaptics.selection()
            model.appearance.comicLayout = layout
        }
    }

    private func comicToggleRow(title: String, note: String, isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                Text(note)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .tint(hearth.ember)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }

    private func comicToggle(_ keyPath: WritableKeyPath<ClassicReaderAppearance, Bool>) -> Binding<Bool> {
        Binding(
            get: { model.appearance[keyPath: keyPath] },
            set: { value in
                PlatformHaptics.selection()
                model.appearance[keyPath: keyPath] = value
            }
        )
    }

    private var comicDivider: some View {
        Rectangle()
            .fill(hearth.hairline)
            .frame(height: 1)
            .padding(.leading, 16)
    }

    private func adjustFontSize(_ delta: Double) {
        model.appearance.fontSize = min(3.0, max(0.5, model.appearance.fontSize + delta))
        PlatformHaptics.selection()
    }

    // Steps from Off straight to 8 pt; smaller floors leave ordinary book text unchanged.
    private func adjustMinimumFontSize(_ delta: Double) {
        let range = ReaderReadingFocusScript.minimumFontSizeRange
        let current = model.appearance.minimumFontSize
        let next = current == 0 && delta > 0 ? 8 : current + delta
        model.appearance.minimumFontSize = next < 8 ? 0 : min(range.upperBound, next)
        PlatformHaptics.selection()
    }

    private func adjustLineHeight(_ delta: Double) {
        model.appearance.lineHeight = min(2.0, max(1.1, model.appearance.lineHeight + delta))
        PlatformHaptics.selection()
    }

    private func adjustMargins(_ delta: Double) {
        model.appearance.pageMargins = min(2.0, max(0.0, model.appearance.pageMargins + delta))
        PlatformHaptics.selection()
    }

    private func adjustVerticalMargins(_ delta: Double) {
        let value = min(2.0, max(0.0, model.appearance.topMargins + delta))
        model.appearance.topMargins = value
        model.appearance.bottomMargins = value
        PlatformHaptics.selection()
    }

    private func adjust(_ keyPath: WritableKeyPath<ClassicReaderAppearance, Double>, by delta: Double, min lo: Double, max hi: Double) {
        let next = Swift.min(hi, Swift.max(lo, model.appearance[keyPath: keyPath] + delta))
        model.appearance[keyPath: keyPath] = next
        PlatformHaptics.selection()
    }
}

private struct ReaderAutomaticThemeRow: View {
    let title: String
    @Binding var selection: ReaderThemeOption

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Menu {
            ForEach(ReaderThemeOption.allCases) { option in
                Button {
                    PlatformHaptics.selection()
                    selection = option
                } label: {
                    if selection == option {
                        Label(option.label, systemImage: "checkmark")
                    } else {
                        Text(option.label)
                    }
                }
            }
        } label: {
            HStack(spacing: 12) {
                Text(title)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                Spacer()
                Text(selection.label)
                    .font(.hearthUI(14, weight: .medium))
                    .foregroundStyle(hearth.textSecondary)
                RoundedRectangle(cornerRadius: 5, style: .continuous)
                    .fill(selection.previewGradient)
                    .frame(width: 30, height: 24)
                    .overlay {
                        RoundedRectangle(cornerRadius: 5, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
                Image(systemName: "chevron.up.chevron.down")
                    .font(.hearthUI(11, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
            }
            .padding(.horizontal, 14)
            .frame(minHeight: 48)
            .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .accessibilityLabel("\(title) reader theme")
        .accessibilityValue(selection.label)
    }
}

private struct ReaderThemeCard: View {
    let option: ReaderThemeOption
    let isSelected: Bool
    let action: () -> Void

    @Environment(\.hearth) private var hearth
    @State private var swatchCenter: CGPoint?

    var body: some View {
        Button {
            if let swatchCenter { ReaderPaperRevealOrigin.shared.mark(swatchCenter) }
            action()
        } label: {
            VStack(spacing: 8) {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(option.previewGradient)
                    .frame(height: 58)
                    .overlay {
                        Text("Aa")
                            .font(.hearthDisplay(19, weight: .semibold))
                            .foregroundStyle(sampleTextColor)
                    }
                    .overlay {
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .strokeBorder(isSelected ? hearth.ember : hearth.hairline, lineWidth: isSelected ? 2 : 1)
                    }
                    .onGeometryChange(for: CGPoint.self) {
                        let frame = $0.frame(in: .global)
                        return CGPoint(x: frame.midX, y: frame.midY)
                    } action: { swatchCenter = $0 }
                Text(displayName)
                    .font(.hearthUI(12, weight: isSelected ? .semibold : .medium))
                    .foregroundStyle(isSelected ? hearth.text : hearth.textSecondary)
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(PressableStyle())
    }

    private var displayName: String {
        switch option {
        case .paper: "Paper"
        case .sepia: "Sepia"
        case .midnight: "Ink"
        case .eink: "E-ink"
        }
    }

    private var sampleTextColor: Color {
        var sample = ClassicReaderAppearance()
        sample.theme = option
        return sample.primaryTextColor
    }
}

struct ReaderStepperRow: View {
    let title: String
    let display: String
    let decreaseLabel: String
    let increaseLabel: String
    let onDecrease: () -> Void
    let onIncrease: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        HStack(spacing: 12) {
            Text(title)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
            Spacer()
            Text(display)
                .font(.hearthUI(14, weight: .medium).monospacedDigit())
                .foregroundStyle(hearth.textSecondary)
            GlyphButton(systemImage: "minus", size: 44, glyphSize: 13, label: decreaseLabel, action: onDecrease)
            GlyphButton(systemImage: "plus", size: 44, glyphSize: 13, label: increaseLabel, action: onIncrease)
        }
        .padding(.vertical, 2)
    }
}
