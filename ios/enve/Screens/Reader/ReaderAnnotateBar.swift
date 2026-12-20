import SwiftUI

struct ReaderAnnotateBar: View {
    let onMark: (ReaderMarkupTool) -> Void
    let onNote: () -> Void
    let onCopy: () -> Void
    let onDefine: () -> Void
    let onTranslate: () -> Void
    let onBilingual: () -> Void
    let onWikipedia: () -> Void
    let onStoryGuide: (() -> Void)?
    let onLibrarian: (() -> Void)?
    let onMarkupSettings: () -> Void
    var shareText: String?

    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var profileSession
    @State private var recentInks: [String] = []
    @State private var inks: [ReaderMarkupInk] = ReaderMarkupPalette.standard
    @State private var tool: ReaderMarkupTool = .standard

    private static let target: CGFloat = 44

    private var translates: Bool { ReaderTranslationSupport.current != .unavailable }
    private var sharesInline: Bool { shareText?.isEmpty == false }

    var body: some View {
        GeometryReader { proxy in
            let compact = proxy.size.width < 390
            let spacing: CGFloat = compact ? 2 : 4
            let actionCount = 4 + (translates ? 1 : 0)
            let slots = ReaderInkRecents.slots(
                width: min(proxy.size.width - 28, compact ? 348 : 500) - (compact ? 12 : 20),
                actionCount: actionCount,
                target: Self.target,
                spacing: spacing
            )
            HStack(spacing: spacing) {
                ForEach(barInks(slots: slots), id: \.self) { hex in
                    inkButton(hex, compact: compact)
                }
                colorMenu(compact: compact)

                Rectangle()
                    .fill(hearth.hairline)
                    .frame(width: 1, height: compact ? 20 : 22)

                barGlyph("square.and.pencil", label: "Note", compact: compact, action: onNote)
                barGlyph("character.book.closed", label: "Define", compact: compact, action: onDefine)
                if translates {
                    barGlyph("translate", label: "Translate", compact: compact, action: onTranslate)
                }
                if let shareText, sharesInline {
                    ShareLink(item: shareText) {
                        glyph("square.and.arrow.up", compact: compact)
                    }
                    .buttonStyle(PressableStyle())
                    .accessibilityLabel("Share")
                } else {
                    barGlyph("doc.on.doc", label: "Copy", compact: compact, action: onCopy)
                }
                styleMenu(compact: compact)
            }
            .padding(.horizontal, compact ? 6 : 10)
            .padding(.vertical, (ReaderAnnotationToolbarLayout.barHeight - Self.target) / 2)
            .frame(maxWidth: proxy.size.width - 28)
            .background {
                HearthChromeBackground(
                    shape: .capsule,
                    fill: hearth.bgElevated,
                    stroke: hearth.hairline,
                    tint: hearth.bgElevated,
                    shadow: true
                )
            }
            .frame(maxWidth: .infinity, alignment: .center)
        }
        .frame(height: ReaderAnnotationToolbarLayout.barHeight)
        .onAppear(perform: load)
    }

    private var inkRecents: ReaderInkRecents? {
        profileSession.map { ReaderInkRecents(defaults: $0.defaults) }
    }

    private var preferences: ReaderMarkupPreferences? {
        profileSession.map { ReaderMarkupPreferences(defaults: $0.defaults) }
    }

    private var palette: ReaderMarkupPalette? {
        profileSession.map { ReaderMarkupPalette(defaults: $0.defaults) }
    }

    private func load() {
        inks = palette?.inks ?? ReaderMarkupPalette.standard
        tool = preferences?.tool ?? .standard
        recentInks = inkRecents?.colors ?? []
    }

    private func barInks(slots: Int) -> [String] {
        let available = Set(inks.map(\.id))
        return ReaderInkRecents.palette(
            recent: recentInks.filter { available.contains($0.uppercased()) },
            selected: tool.colorHex,
            base: inks.map(\.hex),
            slots: slots
        )
    }

    private func mark(style: ReaderAnnotationStyle? = nil, hex: String? = nil) {
        let next = ReaderMarkupTool(style: style ?? tool.style, colorHex: hex ?? tool.colorHex)
        tool = next
        preferences?.tool = next
        if let updated = inkRecents?.record(next.colorHex) { recentInks = updated }
        onMark(next)
    }

    private func meaning(_ hex: String) -> String {
        inks.first { $0.id == hex.uppercased() }?.meaning ?? ReaderInkMeaning(hex: hex)?.title ?? ""
    }

    private func colorName(_ hex: String) -> String {
        ReaderInkMeaning(hex: hex)?.colorName ?? "Custom"
    }

    private func inkButton(_ hex: String, compact: Bool) -> some View {
        let isCurrent = hex.caseInsensitiveCompare(tool.colorHex) == .orderedSame
        return Button {
            mark(hex: hex)
        } label: {
            Circle()
                .fill(Color(legacyHexString: hex) ?? .yellow)
                .frame(width: compact ? 23 : 26, height: compact ? 23 : 26)
                .overlay {
                    Circle().strokeBorder(isCurrent ? hearth.text : hearth.hairline, lineWidth: isCurrent ? 2 : 1)
                }
                .overlay {
                    if let meaning = ReaderInkMeaning(hex: hex) {
                        Image(systemName: meaning.shapeSymbol)
                            .font(.hearthUI(compact ? 8 : 9))
                            .foregroundStyle(hearth.text.opacity(0.7))
                    }
                }
                .frame(width: Self.target, height: Self.target)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel("\(colorName(hex)) \(tool.style.label.lowercased())")
        .accessibilityValue(meaning(hex))
        .accessibilityAddTraits(isCurrent ? .isSelected : [])
    }

    private func colorMenu(compact: Bool) -> some View {
        Menu {
            ForEach(inks) { ink in
                Button {
                    mark(hex: ink.hex)
                } label: {
                    Label {
                        Text("\(colorName(ink.hex)) \(tool.style.label.lowercased())")
                        if !ink.meaning.isEmpty { Text(ink.meaning) }
                    } icon: {
                        Image(systemName: ReaderInkMeaning.shapeSymbol(forHex: ink.hex))
                            .foregroundStyle(Color(legacyHexString: ink.hex) ?? .yellow)
                    }
                }
            }
            Divider()
            Button(action: onMarkupSettings) {
                Label("Edit Colors and Meanings", systemImage: "paintpalette")
            }
        } label: {
            ZStack {
                Circle()
                    .fill(
                        AngularGradient(
                            colors: [.red, .orange, .yellow, .green, .cyan, .blue, .purple, .red],
                            center: .center
                        )
                    )
                    .frame(width: compact ? 23 : 26, height: compact ? 23 : 26)
                Circle()
                    .strokeBorder(hearth.hairline, lineWidth: 1)
                    .frame(width: compact ? 23 : 26, height: compact ? 23 : 26)
            }
            .frame(width: Self.target, height: Self.target)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel("Highlight colors")
    }

    private func styleMenu(compact: Bool) -> some View {
        Menu {
            Section("Mark With") {
                ForEach(ReaderAnnotationStyle.allCases) { style in
                    Button {
                        mark(style: style)
                    } label: {
                        Label(style.label, systemImage: tool.style == style ? "checkmark" : style.systemImage)
                    }
                    .accessibilityAddTraits(tool.style == style ? .isSelected : [])
                }
            }
            if sharesInline {
                Button(action: onCopy) {
                    Label("Copy", systemImage: "doc.on.doc")
                }
            }
            Section("Look Up") {
                if let onStoryGuide {
                    Button(action: onStoryGuide) {
                        Label("Story Guide", systemImage: "book.pages")
                    }
                }
                if let onLibrarian {
                    Button(action: onLibrarian) {
                        Label("Who is this?", systemImage: "books.vertical")
                    }
                }
                if ReaderTranslationSupport.current == .bilingual {
                    Button(action: onBilingual) {
                        Label("Bilingual reading", systemImage: "text.book.closed")
                    }
                }
                Button(action: onWikipedia) {
                    Label("Search Wikipedia", systemImage: "globe")
                }
            }
            Button(action: onMarkupSettings) {
                Label("Markup Settings", systemImage: "slider.horizontal.3")
            }
        } label: {
            Image(systemName: "ellipsis")
                .font(.hearthUI(compact ? 15 : 17, weight: .medium))
                .foregroundStyle(hearth.text)
                .frame(width: Self.target, height: Self.target)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel("More annotation styles")
        .accessibilityHint("Show more highlight and lookup actions")
    }

    private func glyph(_ systemImage: String, compact: Bool) -> some View {
        Image(systemName: systemImage)
            .font(.hearthUI(compact ? 14 : 16, weight: .medium))
            .foregroundStyle(hearth.text)
            .frame(width: Self.target, height: Self.target)
            .contentShape(Rectangle())
    }

    private func barGlyph(_ systemImage: String, label: String, compact: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            glyph(systemImage, compact: compact)
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(label)
    }
}

struct ReaderNoteSheet: View {
    var title = "A note in the margin"
    var actionTitle = "Keep it"
    let excerpt: String
    let onSave: (String?) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var note = ""
    @FocusState private var fieldFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Overline(title)

            if !excerpt.isEmpty {
                Text(excerpt)
                    .font(.hearthDisplay(16, weight: .regular))
                    .italic()
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(3)
                    .padding(.leading, 12)
                    .overlay(alignment: .leading) {
                        RoundedRectangle(cornerRadius: 1)
                            .fill(hearth.ember)
                            .frame(width: 2)
                    }
            }

            TextField("", text: $note, prompt: Text("Write something…").font(.hearthDisplay(16, weight: .regular)), axis: .vertical)
                .font(.hearthUI(16))
                .foregroundStyle(hearth.text)
                .focused($fieldFocused)
                .lineLimit(3...6)
                .padding(14)
                .background {
                    RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                        .fill(hearth.bgElevated)
                        .overlay {
                            RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                                .strokeBorder(hearth.hairline, lineWidth: 1)
                        }
                }

            HStack {
                Spacer()
                EmberButton(title: actionTitle) {
                    let trimmed = note.trimmingCharacters(in: .whitespacesAndNewlines)
                    onSave(trimmed.isEmpty ? nil : trimmed)
                    dismiss()
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 24)
        .padding(.top, 26)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(hearth.bg)
        .hearthPresentationBackground()
        .onAppear { fieldFocused = true }
    }
}
