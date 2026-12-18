#if os(iOS)
import SwiftUI

struct VocabStudyCard: View {
    let entry: VocabEntry
    let attribution: String
    let showSentenceFirst: Bool
    let isRevealed: Bool
    let onTap: () -> Void
    let onDefinitionChange: (_ entryID: String, _ definition: String?, _ onlyIfMissing: Bool) async -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.profileSession) private var profileSession
    @State private var isFetchingDefinition = false
    @State private var isEditingDefinition = false
    @State private var lookupAttempted = false

    var body: some View {
        ZStack {
            cardFace { backFace }
                .opacity(isRevealed ? 1 : 0)
                .rotation3DEffect(.degrees(reduceMotion || isRevealed ? 0 : -180), axis: (x: 0, y: 1, z: 0))
                .accessibilityHidden(!isRevealed)
                .allowsHitTesting(isRevealed)
            cardFace { frontFace }
                .opacity(isRevealed ? 0 : 1)
                .rotation3DEffect(.degrees(reduceMotion || !isRevealed ? 0 : 180), axis: (x: 0, y: 1, z: 0))
                .accessibilityHidden(isRevealed)
                .allowsHitTesting(!isRevealed)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .contentShape(Rectangle())
        .simultaneousGesture(TapGesture().onEnded { onTap() })
        .task { await backfillDefinition() }
        .sheet(isPresented: $isEditingDefinition) {
            VocabDefinitionEditor(
                word: entry.word,
                initialDefinition: entry.definitionSnapshot ?? ""
            ) { newValue in
                await onDefinitionChange(entry.id, newValue, false)
            }
            .presentationDetents([.medium])
            .presentationDragIndicator(.visible)
            .enveEnvironment()
        }
    }

    private func backfillDefinition() async {
        guard entry.definitionSnapshot?.isEmpty ?? true, !lookupAttempted else { return }
        lookupAttempted = true
        isFetchingDefinition = true
        defer { isFetchingDefinition = false }
        let lookup = DefinitionLookupService.shared
        let definition: String?
        if (profileSession ?? .owner).preferences.loadPreferences().vocabOfflineOnly {
            definition = await lookup.offlineDefinition(for: entry.word)
        } else {
            definition = await lookup.definition(for: entry.word, language: entry.sourceLanguage)
        }
        if let definition, !Task.isCancelled, !isEditingDefinition {
            await onDefinitionChange(entry.id, definition, true)
        }
    }

    private func cardFace<C: View>(@ViewBuilder content: () -> C) -> some View {
        content()
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .clipShape(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
                    .shadow(color: .black.opacity(hearth.isInk ? 0.4 : 0.14), radius: 14, y: 6)
            }
    }

    private var frontFace: some View {
        GeometryReader { geo in
            ScrollView {
                VStack(spacing: 18) {
                    Spacer(minLength: 0)
                    if showSentenceFirst, let masked = entry.maskedSentence {
                        Text(masked)
                            .font(.hearthDisplay(20, weight: .regular))
                            .foregroundStyle(hearth.text)
                            .multilineTextAlignment(.center)
                            .accessibilityLabel(spokenMasked(masked))
                        Text("Which word is missing?")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    } else {
                        Text(entry.word)
                            .font(.hearthDisplay(34))
                            .foregroundStyle(hearth.text)
                            .multilineTextAlignment(.center)
                    }
                    Spacer(minLength: 18)
                    VStack(spacing: 6) {
                        if !attribution.isEmpty {
                            Text(attribution)
                                .font(.hearthUI(12))
                                .foregroundStyle(hearth.textTertiary)
                                .multilineTextAlignment(.center)
                                .lineLimit(2)
                        }
                    }
                }
                .padding(24)
                .frame(maxWidth: .infinity, minHeight: geo.size.height)
            }
            .scrollIndicators(.hidden)
        }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityHint("Reveals the meaning.")
    }

    private var backFace: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .firstTextBaseline) {
                    Text(entry.word)
                        .font(.hearthDisplay(26))
                        .foregroundStyle(hearth.text)
                    Spacer()
                    Button {
                        isEditingDefinition = true
                    } label: {
                        Image(systemName: "square.and.pencil")
                            .font(.hearthUI(15, weight: .medium))
                            .foregroundStyle(hearth.textSecondary)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel("Edit definition")
                }

                if let definition = entry.definitionSnapshot, !definition.isEmpty {
                    Text(definition)
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                } else if isFetchingDefinition {
                    HStack(spacing: 8) {
                        ProgressView()
                            .controlSize(.small)
                            .tint(hearth.ember)
                        Text("Looking it up…")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.textSecondary)
                    }
                } else {
                    Button {
                        isEditingDefinition = true
                    } label: {
                        Text("Add a definition")
                            .font(.hearthBody)
                            .italic()
                            .foregroundStyle(hearth.textSecondary)
                    }
                }

                if isRevealed {
                    WordListeningControls(word: entry.word, sentence: entry.sentence, language: entry.sourceLanguage)
                }
                if let note = entry.userNote, !note.isEmpty {
                    Text(note)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(hearth.bg, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                }

                if !entry.sentence.isEmpty {
                    VStack(alignment: .leading, spacing: 6) {
                        Overline("In the book")
                        Text(highlightedSentence)
                            .font(.hearthDisplay(15, weight: .regular))
                            .italic()
                            .foregroundStyle(hearth.textSecondary)
                        if !attribution.isEmpty {
                            Text(attribution)
                                .font(.hearthUI(12))
                                .foregroundStyle(hearth.textTertiary)
                        }
                    }
                    .padding(.top, 6)
                } else if !attribution.isEmpty {
                    Text(attribution)
                        .font(.hearthUI(12))
                        .foregroundStyle(hearth.textTertiary)
                        .padding(.top, 6)
                }
            }
            .padding(24)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .scrollIndicators(.hidden)
    }

    private func spokenMasked(_ masked: String) -> String {
        masked.replacing(/_+/, with: "blank")
    }

    private var highlightedSentence: AttributedString {
        var attributed = AttributedString(entry.sentence)
        if let range = attributed.range(of: entry.word) {
            attributed[range].font = .hearthUI(14, weight: .bold)
            attributed[range].foregroundColor = hearth.ember
        }
        return attributed
    }
}

private struct VocabDefinitionEditor: View {
    let word: String
    let initialDefinition: String
    let onSave: (String?) async -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(word)
                .font(.hearthDisplay(24, weight: .semibold))
                .foregroundStyle(hearth.text)

            TextEditor(text: $text)
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
                .scrollContentBackground(.hidden)
                .padding(10)
                .frame(minHeight: 140)
                .background {
                    RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                        .fill(hearth.bg)
                        .overlay {
                            RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                                .strokeBorder(hearth.hairline, lineWidth: 1)
                        }
                }

            Text("Leave it empty to clear the saved definition.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)

            HStack(spacing: 10) {
                QuietButton(title: "Cancel") { dismiss() }
                EmberButton(title: "Save") {
                    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    Task {
                        await onSave(trimmed.isEmpty ? nil : trimmed)
                        dismiss()
                    }
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 26)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(hearth.bgElevated)
        .hearthPresentationBackground()
        .onAppear { text = initialDefinition }
    }
}
#endif
