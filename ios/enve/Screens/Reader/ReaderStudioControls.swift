#if os(iOS)
import PhotosUI
import ReadiumShared
import SwiftUI

struct ReaderStudioControls: View {
    @ObservedObject var model: ClassicReaderModel
    var publication: Publication?

    @Environment(\.hearth) private var hearth
    private var library: ReaderStudioLibrary { model.studioLibrary }
    @State private var themeName = ""
    @State private var profileName = ""
    @State private var cssDraft = ""
    @State private var cssRejected = false
    @State private var photoFailed = false
    @State private var photoItem: PhotosPickerItem?
    @State private var confirmingReset = false

    private var studio: ReaderStudioSettings { model.appearance.studio }

    var body: some View {
        VStack(alignment: .leading, spacing: 26) {
            themeSection
            profileSection
            backgroundSection
            pageInfoSection
            typographySection
            ReaderTypographyControls(model: model)
            DisclosureGroup("Compare fonts and preview book fonts") {
                VStack(spacing: 22) {
                    ReaderTypographyComparison(model: model)
                    ReaderTypographyEmbeddedFonts(model: model, publication: publication)
                }
                .padding(.top, 12)
            }
            .font(.hearthUI(15, weight: .medium))
            .tint(hearth.ember)
            layoutSection
            cssSection
            resetButton
        }
        .onAppear { cssDraft = studio.customCSS }
        .onChange(of: photoItem) { _, item in importBackground(item) }
    }


    private var themeSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Custom themes")
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    HearthChip(title: "Built-in", isSelected: studio.customTheme == nil) {
                        PlatformHaptics.selection()
                        model.appearance.studio.customTheme = nil
                    }
                    ForEach(library.themes) { theme in
                        HearthChip(title: theme.name, isSelected: studio.customTheme?.id == theme.id) {
                            PlatformHaptics.selection()
                            model.appearance.studio.customTheme = theme
                        }
                    }
                }
            }
            .scrollIndicators(.hidden)
            if let theme = studio.customTheme {
                colorRow("Text", value: theme.text) { edit(\.text, $0) }
                colorRow("Background", value: theme.background) { edit(\.background, $0) }
                colorRow("Accent", value: theme.accent) { edit(\.accent, $0) }
                HStack(spacing: 8) {
                    HearthChip(title: "Use in light mode", isSelected: studio.lightCustomTheme?.id == theme.id) {
                        model.appearance.studio.lightCustomTheme = studio.lightCustomTheme?.id == theme.id ? nil : theme
                    }
                    HearthChip(title: "Use in dark mode", isSelected: studio.darkCustomTheme?.id == theme.id) {
                        model.appearance.studio.darkCustomTheme = studio.darkCustomTheme?.id == theme.id ? nil : theme
                    }
                }
                Button("Delete theme", role: .destructive) {
                    library.deleteTheme(theme.id)
                    clearThemeReferences(theme.id)
                }
                .font(.hearthUI(14, weight: .medium))
            }
            nameField("Theme name", text: $themeName, action: "Create theme") {
                let base = model.appearance
                let theme = ReaderStudioTheme(
                    name: themeName.trimmingCharacters(in: .whitespacesAndNewlines),
                    text: ReaderStudioTheme.hex(from: SwiftUI.Color(uiColor: base.shellTextColor)),
                    background: ReaderStudioTheme.hex(from: SwiftUI.Color(uiColor: base.shellBackgroundColor)),
                    accent: ReaderStudioTheme.hex(from: base.accentColor)
                )
                library.upsert(theme)
                model.appearance.studio.customTheme = theme
                themeName = ""
            }
        }
    }

    private func edit(_ keyPath: WritableKeyPath<ReaderStudioTheme, Int>, _ value: Int) {
        guard var theme = studio.customTheme else { return }
        theme[keyPath: keyPath] = value
        library.upsert(theme)
        var next = model.appearance
        next.studio.customTheme = theme
        if next.studio.lightCustomTheme?.id == theme.id { next.studio.lightCustomTheme = theme }
        if next.studio.darkCustomTheme?.id == theme.id { next.studio.darkCustomTheme = theme }
        model.appearance = next
    }

    private func clearThemeReferences(_ id: UUID) {
        var next = model.appearance
        if next.studio.customTheme?.id == id { next.studio.customTheme = nil }
        if next.studio.lightCustomTheme?.id == id { next.studio.lightCustomTheme = nil }
        if next.studio.darkCustomTheme?.id == id { next.studio.darkCustomTheme = nil }
        model.appearance = next
    }


    private var profileSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Reading profiles")
            ForEach(library.profiles) { profile in
                HStack {
                    Text(profile.name)
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Spacer()
                    Button("Apply") {
                        PlatformHaptics.selection()
                        model.appearance = ReaderStudioLibrary.restoring(profile, over: model.appearance)
                        cssDraft = model.appearance.studio.customCSS
                    }
                    .tint(hearth.ember)
                    Button {
                        library.deleteProfile(profile.id)
                        if let photo = profile.appearance.studio.background, photo.fileName != studio.background?.fileName {
                            removeUnusedPhoto(photo)
                        }
                    } label: {
                        Image(systemName: "trash")
                    }
                    .tint(hearth.textSecondary)
                    .accessibilityLabel("Delete \(profile.name)")
                }
                .frame(minHeight: 44)
            }
            nameField("Profile name", text: $profileName, action: "Save profile") {
                library.saveProfile(named: profileName, appearance: model.appearance)
                profileName = ""
            }
        }
    }


    private var backgroundSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Page background")
            Toggle("Paper texture", isOn: $model.appearance.studio.paperTexture)
                .tint(hearth.ember)
                .accessibilityIdentifier("studio-paper-texture")
            let photoLabel = studio.background == nil ? "Choose photo" : "Replace photo"
            PhotosPicker(selection: $photoItem, matching: .images) {
                Label(photoLabel, systemImage: "photo")
            }
            .font(.hearthUI(15, weight: .medium))
            .tint(hearth.ember)
            if photoFailed { Text("Couldn’t load this photo. Choose another image.").font(.footnote) }
            if let background = studio.background {
                HStack(spacing: 8) {
                    ForEach(ReaderBackgroundSizing.allCases) { sizing in
                        HearthChip(title: sizing.label, isSelected: background.sizing == sizing) {
                            model.appearance.studio.background?.sizing = sizing
                        }
                    }
                }
                ReaderStepperRow(
                    title: "Opacity",
                    display: "\(Int((background.opacity * 100).rounded()))%",
                    decreaseLabel: "Make the photo fainter",
                    increaseLabel: "Make the photo stronger",
                    onDecrease: { adjustBackgroundOpacity(-0.05) },
                    onIncrease: { adjustBackgroundOpacity(0.05) }
                )
                Button("Remove photo", role: .destructive) {
                    removeUnusedPhoto(background)
                    model.appearance.studio.background = nil
                }
                .font(.hearthUI(14, weight: .medium))
            }
        }
    }

    private func removeUnusedPhoto(_ background: ReaderStudioBackground) {
        guard !library.profiles.contains(where: { $0.appearance.studio.background?.fileName == background.fileName }) else { return }
        ReaderStudioBackgroundStore.remove(background)
    }

    private func adjustBackgroundOpacity(_ delta: Double) {
        guard let opacity = studio.background?.opacity else { return }
        model.appearance.studio.background?.opacity = ReaderStudioSettings.clamp(opacity + delta, ReaderStudioBackground.opacityRange)
        PlatformHaptics.selection()
    }

    private func importBackground(_ item: PhotosPickerItem?) {
        guard let item else { return }
        Task {
            defer { photoItem = nil }
            photoFailed = false
            guard let data = try? await item.loadTransferable(type: Data.self) else { photoFailed = true; return }
            let previous = model.appearance.studio.background
            let saved = await Task.detached {
                try? ReaderStudioBackgroundStore.save(imageData: data, replacing: previous)
            }.value
            guard let saved else { photoFailed = true; return }
            if photoItem == item {
                model.appearance.studio.background = saved
                if let previous { removeUnusedPhoto(previous) }
            }
        }
    }


    private var pageInfoSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Header and footer")
            pageInfoPicker("Header", selection: \.header)
            pageInfoPicker("Footer", selection: \.footer)
            if studio.pageInfo.header != .off || studio.pageInfo.footer != .off {
                ReaderStepperRow(
                    title: "Size",
                    display: "\(Int(studio.pageInfo.size)) pt",
                    decreaseLabel: "Smaller header and footer",
                    increaseLabel: "Larger header and footer",
                    onDecrease: { adjustPageInfoSize(-1) },
                    onIncrease: { adjustPageInfoSize(1) }
                )
                optionalColorRow("Custom color", value: studio.pageInfo.color) {
                    model.appearance.studio.pageInfo.color = $0
                }
            }
        }
    }

    private func pageInfoPicker(_ title: String, selection: WritableKeyPath<ReaderPageInfoSettings, ReaderPageInfoStyle>) -> some View {
        Picker(title, selection: Binding(
            get: { studio.pageInfo[keyPath: selection] },
            set: { model.appearance.studio.pageInfo[keyPath: selection] = $0 }
        )) {
            ForEach(ReaderPageInfoStyle.allCases) { Text($0.label).tag($0) }
        }
        .font(.hearthUI(15, weight: .medium))
        .tint(hearth.ember)
    }

    private func adjustPageInfoSize(_ delta: Double) {
        model.appearance.studio.pageInfo.size = ReaderStudioSettings.clamp(studio.pageInfo.size + delta, ReaderPageInfoSettings.sizeRange)
        PlatformHaptics.selection()
    }


    private var typographySection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Type details")
            fontOverridePicker("Serif text", choices: ReaderFontOverrides.serifChoices, keyPath: \.serif)
            fontOverridePicker("Sans-serif text", choices: ReaderFontOverrides.sansChoices, keyPath: \.sans)
            fontOverridePicker("Monospaced text", choices: ReaderFontOverrides.monoChoices, keyPath: \.mono)
            ReaderStepperRow(
                title: "Highlight opacity",
                display: "\(Int((studio.highlightOpacity * 100).rounded()))%",
                decreaseLabel: "Fainter highlights",
                increaseLabel: "Stronger highlights",
                onDecrease: { adjust(\.highlightOpacity, -0.1, ReaderStudioSettings.highlightOpacityRange) },
                onIncrease: { adjust(\.highlightOpacity, 0.1, ReaderStudioSettings.highlightOpacityRange) }
            )
            optionalColorRow("Dialogue color", value: studio.dialogueTextColor) {
                model.appearance.studio.dialogueTextColor = $0
            }
            HStack(spacing: 8) {
                ForEach(ReaderDialogueEmphasis.allCases) { emphasis in
                    HearthChip(title: emphasis.label, isSelected: studio.dialogueEmphasis == emphasis) {
                        model.appearance.studio.dialogueEmphasis = emphasis
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Dialogue emphasis")
        }
    }

    private func fontOverridePicker(_ title: String, choices: [String], keyPath: WritableKeyPath<ReaderFontOverrides, String?>) -> some View {
        Picker(title, selection: Binding(
            get: { studio.fontOverrides[keyPath: keyPath] ?? "" },
            set: { model.appearance.studio.fontOverrides[keyPath: keyPath] = $0.isEmpty ? nil : $0 }
        )) {
            Text("Book default").tag("")
            ForEach(choices, id: \.self) { Text($0).tag($0) }
        }
        .font(.hearthUI(15, weight: .medium))
        .tint(hearth.ember)
    }


    private var layoutSection: some View {
        VStack(alignment: .leading, spacing: 4) {
            Overline("Layout")
            ReaderStepperRow(
                title: "Max width",
                display: studio.maxWidth > 0 ? "\(Int(studio.maxWidth)) em" : "Off",
                decreaseLabel: "Narrower text",
                increaseLabel: "Wider text",
                onDecrease: { adjustMaxWidth(-5) },
                onIncrease: { adjustMaxWidth(5) }
            )
            ReaderStepperRow(
                title: "Column gap",
                display: studio.columnGap > 0 ? "\(Int(studio.columnGap)) pt" : "Default",
                decreaseLabel: "Smaller column gap",
                increaseLabel: "Larger column gap",
                onDecrease: { adjust(\.columnGap, -8, ReaderStudioSettings.gapRange) },
                onIncrease: { adjust(\.columnGap, 8, ReaderStudioSettings.gapRange) }
            )
            ReaderStepperRow(
                title: "Left margin",
                display: String(format: "%.1f em", studio.leftMargin),
                decreaseLabel: "Smaller left margin",
                increaseLabel: "Larger left margin",
                onDecrease: { adjust(\.leftMargin, -0.5, ReaderStudioSettings.sideMarginRange) },
                onIncrease: { adjust(\.leftMargin, 0.5, ReaderStudioSettings.sideMarginRange) }
            )
            ReaderStepperRow(
                title: "Right margin",
                display: String(format: "%.1f em", studio.rightMargin),
                decreaseLabel: "Smaller right margin",
                increaseLabel: "Larger right margin",
                onDecrease: { adjust(\.rightMargin, -0.5, ReaderStudioSettings.sideMarginRange) },
                onIncrease: { adjust(\.rightMargin, 0.5, ReaderStudioSettings.sideMarginRange) }
            )
        }
    }

    // Widths under 20 em would wrap most words, so the first step jumps straight to 20.
    private func adjustMaxWidth(_ delta: Double) {
        let current = studio.maxWidth
        let next = current == 0 && delta > 0 ? 20 : current + delta
        model.appearance.studio.maxWidth = next < 20 ? 0 : min(ReaderStudioSettings.maxWidthRange.upperBound, next)
        PlatformHaptics.selection()
    }

    private func adjust(_ keyPath: WritableKeyPath<ReaderStudioSettings, Double>, _ delta: Double, _ range: ClosedRange<Double>) {
        model.appearance.studio[keyPath: keyPath] = ReaderStudioSettings.clamp(studio[keyPath: keyPath] + delta, range)
        PlatformHaptics.selection()
    }


    private var cssSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Overline("Custom CSS")
            TextEditor(text: $cssDraft)
                .font(.system(.footnote, design: .monospaced))
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .frame(minHeight: 110)
                .scrollContentBackground(.hidden)
                .padding(8)
                .background(hearth.bgSunken, in: RoundedRectangle(cornerRadius: 12))
                .accessibilityLabel("Custom CSS")
            if cssRejected {
                Text("Remove URLs, imports, font faces and backslashes, and keep braces balanced.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.statusError)
            }
            Button("Apply CSS") {
                if let safe = ReaderStudioCSS.sanitize(cssDraft) {
                    cssRejected = false
                    model.appearance.studio.customCSS = safe
                } else {
                    cssRejected = true
                }
            }
            .tint(hearth.ember)
            .font(.hearthUI(15, weight: .medium))
        }
    }

    private var resetButton: some View {
        Button("Reset appearance", role: .destructive) { confirmingReset = true }
            .font(.hearthUI(15, weight: .medium))
            .frame(minHeight: 44)
            .confirmationDialog("Reset reader appearance?", isPresented: $confirmingReset, titleVisibility: .visible) {
                Button("Reset", role: .destructive) {
                    model.appearance = ReaderStudioLibrary.reset(model.appearance)
                    cssDraft = ""
                }
            } message: {
                Text("Saved profiles, themes and fonts are kept.")
            }
    }


    private func colorRow(_ title: String, value: Int, onChange: @escaping (Int) -> Void) -> some View {
        ColorPicker(
            title,
            selection: Binding(
                get: { SwiftUI.Color(hex: value) },
                set: { onChange(ReaderStudioTheme.hex(from: $0)) }
            ),
            supportsOpacity: false
        )
        .font(.hearthUI(15, weight: .medium))
        .foregroundStyle(hearth.text)
    }

    @ViewBuilder
    private func optionalColorRow(_ title: String, value: Int?, onChange: @escaping (Int?) -> Void) -> some View {
        Toggle(isOn: Binding(get: { value != nil }, set: { onChange($0 ? 0xF5921A : nil) })) {
            Text(title)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
        }
        .tint(hearth.ember)
        if let value {
            colorRow("\(title) value", value: value) { onChange($0) }
        }
    }

    private func nameField(_ placeholder: String, text: Binding<String>, action: String, perform: @escaping () -> Void) -> some View {
        HStack {
            TextField(placeholder, text: text)
                .font(.hearthUI(15))
                .submitLabel(.done)
            Button(action, action: perform)
                .tint(hearth.ember)
                .disabled(text.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        .frame(minHeight: 44)
    }
}
#endif
