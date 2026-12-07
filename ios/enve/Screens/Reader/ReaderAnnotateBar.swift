import SwiftUI

struct ReaderAnnotateBar: View {
    @Binding var selectedColor: String
    let onHighlight: (String) -> Void
    let onUnderline: () -> Void
    let onStrikethrough: () -> Void
    let onSquiggle: () -> Void
    let onNote: () -> Void
    let onCopy: () -> Void
    let onDefine: () -> Void
    let onTranslate: () -> Void
    let onWikipedia: () -> Void
    let onLibrarian: (() -> Void)?

    @Environment(\.hearth) private var hearth

    private static let target: CGFloat = 44

    private static let inks: [(hex: String, label: String)] = [
        ("#FFF59D", "Yellow highlight"),
        ("#A5D6A7", "Green highlight"),
        ("#90CAF9", "Blue highlight"),
        ("#F8BBD0", "Pink highlight"),
    ]

    var body: some View {
        GeometryReader { proxy in
            let compact = proxy.size.width < 390
            let inlineLibrarian = onLibrarian != nil && proxy.size.width >= 370
            HStack(spacing: inlineLibrarian ? 3 : compact ? 4 : 8) {
                selectedColorButton(compact: compact)
                colorMenu(compact: compact)

                Rectangle()
                    .fill(hearth.hairline)
                    .frame(width: 1, height: compact ? 20 : 22)

                barGlyph("square.and.pencil", label: "Note", compact: compact, action: onNote)
                barGlyph("doc.on.doc", label: "Copy", compact: compact, action: onCopy)
                barGlyph("character.book.closed", label: "Define", compact: compact, action: onDefine)
                if inlineLibrarian, let onLibrarian {
                    barGlyph("books.vertical", label: "Who is this?", compact: compact, action: onLibrarian)
                }
                styleMenu(compact: compact, includesLibrarian: !inlineLibrarian)
            }
            .padding(.horizontal, compact || inlineLibrarian ? 6 : 10)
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
    }

    private func selectedColorButton(compact: Bool) -> some View {
        Button {
            onHighlight(selectedColor)
        } label: {
            Circle()
                .fill(Color(legacyHexString: selectedColor) ?? .yellow)
                .frame(width: compact ? 23 : 26, height: compact ? 23 : 26)
                .overlay {
                    Circle().strokeBorder(hearth.text, lineWidth: 2)
                }
                .frame(width: Self.target, height: Self.target)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(currentColorLabel)
    }

    private func colorMenu(compact: Bool) -> some View {
        Menu {
            ForEach(Self.inks, id: \.hex) { ink in
                Button {
                    selectedColor = ink.hex
                    onHighlight(ink.hex)
                } label: {
                    Label {
                        Text(ink.label)
                    } icon: {
                        Circle()
                            .fill(Color(legacyHexString: ink.hex) ?? .yellow)
                    }
                }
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

    private func styleMenu(compact: Bool, includesLibrarian: Bool) -> some View {
        Menu {
            Section {
                Button(action: onUnderline) {
                    Label("Underline", systemImage: "underline")
                }
                Button(action: onStrikethrough) {
                    Label("Strikethrough", systemImage: "strikethrough")
                }
                Button(action: onSquiggle) {
                    Label("Squiggle", systemImage: "scribble.variable")
                }
            }
            Section("Look Up") {
                if includesLibrarian, let onLibrarian {
                    Button(action: onLibrarian) {
                        Label("Who is this?", systemImage: "books.vertical")
                    }
                }
                Button(action: onTranslate) {
                    Label("Translate", systemImage: "translate")
                }
                Button(action: onWikipedia) {
                    Label("Search Wikipedia", systemImage: "globe")
                }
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

    private var currentColorLabel: String {
        Self.inks.first(where: { $0.hex == selectedColor })?.label ?? "Highlight"
    }

    private func barGlyph(_ systemImage: String, label: String, compact: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.hearthUI(compact ? 14 : 16, weight: .medium))
                .foregroundStyle(hearth.text)
                .frame(width: Self.target, height: Self.target)
                .contentShape(Rectangle())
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
