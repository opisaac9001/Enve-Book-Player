#if os(iOS)
import SwiftUI
import UIKit

struct ReaderMarkupSettingsSheet: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var profileSession
    @Environment(\.dismiss) private var dismiss

    @State private var inks: [ReaderMarkupInk] = ReaderMarkupPalette.standard
    @State private var autoHighlight = false
    @State private var captureVocabulary = false
    @State private var newColor = Color(legacyHexString: "#FFCC80") ?? .orange
    @State private var newMeaning = ""

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach($inks) { $ink in
                        inkRow($ink)
                    }
                    .onDelete { offsets in
                        guard let palette else { return }
                        for hex in offsets.map({ inks[$0].hex }) { inks = palette.remove(hex: hex) }
                    }
                    .onMove { source, destination in
                        inks = palette?.move(fromOffsets: source, toOffset: destination) ?? inks
                    }
                    addRow
                } header: {
                    Text("Colors and Meanings")
                } footer: {
                    Text("Meanings name each color in the annotate bar and for VoiceOver.")
                }

                Section {
                    Toggle("Highlight when selection settles", isOn: $autoHighlight)
                        .onChange(of: autoHighlight) { _, value in preferences?.autoHighlightsSettledSelection = value }
                    Toggle("Save marked words to Vocabulary", isOn: $captureVocabulary)
                        .onChange(of: captureVocabulary) { _, value in preferences?.capturesSelectedVocabulary = value }
                } header: {
                    Text("Highlighting")
                } footer: {
                    Text("Settled selections use your last color and style and stay selected for copying. Only marks of up to three words are saved as vocabulary.")
                }

                Section {
                    Button("Restore Default Colors", role: .destructive) {
                        inks = palette?.reset() ?? ReaderMarkupPalette.standard
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(hearth.bg)
            .tint(hearth.ember)
            .font(.hearthUI(16))
            .navigationTitle("Markup")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
                ToolbarItem(placement: .topBarLeading) {
                    EditButton()
                }
            }
        }
        .hearthPresentationBackground()
        .onAppear(perform: load)
    }

    private var preferences: ReaderMarkupPreferences? {
        profileSession.map { ReaderMarkupPreferences(defaults: $0.defaults) }
    }

    private var palette: ReaderMarkupPalette? {
        profileSession.map { ReaderMarkupPalette(defaults: $0.defaults) }
    }

    private func load() {
        inks = palette?.inks ?? ReaderMarkupPalette.standard
        autoHighlight = preferences?.autoHighlightsSettledSelection ?? false
        captureVocabulary = preferences?.capturesSelectedVocabulary ?? false
    }

    private func inkRow(_ ink: Binding<ReaderMarkupInk>) -> some View {
        HStack(spacing: 12) {
            swatch(Color(legacyHexString: ink.wrappedValue.hex) ?? .yellow, symbol: ReaderInkMeaning.shapeSymbol(forHex: ink.wrappedValue.hex))
            TextField("Meaning", text: ink.meaning)
                .foregroundStyle(hearth.text)
                .submitLabel(.done)
                .onChange(of: ink.wrappedValue.meaning) { _, meaning in
                    palette?.rename(hex: ink.wrappedValue.hex, meaning: meaning)
                }
                .accessibilityLabel("Meaning for \(ReaderInkMeaning(hex: ink.wrappedValue.hex)?.colorName.lowercased() ?? "custom") color")
        }
        .accessibilityElement(children: .contain)
    }

    private var addRow: some View {
        HStack(spacing: 12) {
            ColorPicker("New color", selection: $newColor, supportsOpacity: false)
                .labelsHidden()
                .frame(width: 44, height: 44)
            TextField("New meaning", text: $newMeaning)
                .foregroundStyle(hearth.text)
                .submitLabel(.done)
                .onSubmit(addInk)
            Button("Add", action: addInk)
                .disabled(inks.count >= ReaderMarkupPalette.limit)
                .accessibilityHint("Adds the chosen color to your highlight palette")
        }
    }

    private func addInk() {
        guard let palette, inks.count < ReaderMarkupPalette.limit else { return }
        inks = palette.add(UIColor(newColor), meaning: newMeaning)
        newMeaning = ""
    }

    private func swatch(_ color: Color, symbol: String) -> some View {
        Circle()
            .fill(color)
            .frame(width: 26, height: 26)
            .overlay { Circle().strokeBorder(hearth.hairline, lineWidth: 1) }
            .overlay {
                Image(systemName: symbol)
                    .font(.hearthUI(9))
                    .foregroundStyle(hearth.text.opacity(0.7))
            }
            .frame(width: 44, height: 44)
            .accessibilityHidden(true)
    }
}
#endif
