#if !os(tvOS)
import SwiftUI

struct SourcesTextEditingChapter: Identifiable {
    let id: UUID
}

struct SourcesTextChapterEditor: View {
    @Bindable var model: SourcesTextImportModel
    let chapterID: UUID

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var isChoosingSplit = false

    private var chapter: TextBookChapterDraft? { model.draft?.chapters.first { $0.id == chapterID } }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    SourcesField(label: "Chapter title", text: titleBinding)
                    VStack(alignment: .leading, spacing: 8) {
                        Overline(model.draft?.format == .html ? "Chapter HTML" : "Chapter text")
                        TextEditor(text: bodyBinding)
                            .font(.hearthBody)
                            .foregroundStyle(hearth.text)
                            .scrollContentBackground(.hidden)
                            .frame(minHeight: 320)
                            .padding(8)
                            .background {
                                HearthChromeBackground(shape: .rounded(12), fill: hearth.bg, stroke: hearth.hairline, tint: hearth.bgElevated)
                            }
                            .accessibilityLabel("Chapter text")
                            .accessibilityIdentifier("text-import-chapter-body")
                        if model.draft?.format == .html {
                            Text("Unsupported markup and scripts are removed when you import.")
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    SourcesCard {
                        QuietButton(title: "Split into two chapters", systemImage: "scissors") { isChoosingSplit = true }
                            .disabled(splitPoints.isEmpty)
                            .accessibilityIdentifier("text-import-split")
                        QuietButton(title: "New chapter after this one", systemImage: "plus") {
                            model.draft?.insertChapter(after: chapterID)
                            dismiss()
                        }
                        .accessibilityIdentifier("text-import-new-chapter")
                        QuietButton(title: "Delete chapter", systemImage: "trash") {
                            model.draft?.remove(chapterID)
                            dismiss()
                        }
                        .disabled((model.draft?.chapters.count ?? 0) <= 1)
                    }
                }
                .padding(24)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(HearthBackground())
            .navigationTitle("Edit chapter")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .foregroundStyle(hearth.ember)
                }
            }
            .sheet(isPresented: $isChoosingSplit) { splitChooser }
        }
        .onChange(of: chapter == nil) { _, isMissing in if isMissing { dismiss() } }
    }

    private var splitPoints: [TextBookSplitPoint] { model.draft?.splitPoints(of: chapterID) ?? [] }

    private var splitChooser: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Choose the paragraph that starts the new chapter.")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    ForEach(splitPoints) { point in
                        Button {
                            let title = chapter?.title ?? ""
                            model.draft?.split(chapterID, at: point.offset, title: title.isEmpty ? "New chapter" : "\(title) (continued)")
                            isChoosingSplit = false
                        } label: {
                            Text(point.preview + "…")
                                .font(.hearthBody)
                                .foregroundStyle(hearth.text)
                                .multilineTextAlignment(.leading)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(12)
                                .background {
                                    HearthChromeBackground(shape: .rounded(12), fill: hearth.bgElevated, stroke: hearth.hairline, tint: hearth.bgElevated)
                                }
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Start the new chapter at: \(point.preview)")
                    }
                }
                .padding(24)
            }
            .background(HearthBackground())
            .navigationTitle("Split chapter")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { isChoosingSplit = false }
                        .foregroundStyle(hearth.textSecondary)
                }
            }
        }
    }

    private var titleBinding: Binding<String> {
        Binding(
            get: { chapter?.title ?? "" },
            set: { title in
                guard let index = model.draft?.chapters.firstIndex(where: { $0.id == chapterID }) else { return }
                model.draft?.chapters[index].title = title
            }
        )
    }

    private var bodyBinding: Binding<String> {
        Binding(get: { chapter?.body ?? "" }, set: { model.draft?.setBody($0, of: chapterID) })
    }
}
#endif
