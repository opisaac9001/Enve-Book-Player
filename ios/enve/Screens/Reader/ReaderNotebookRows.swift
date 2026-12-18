#if os(iOS)
import SwiftUI

struct ReaderNotebookRowLabel: View {
    let entry: ReaderNotebookEntry
    let caption: String
    var isSelected: Bool?

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            if let isSelected {
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .font(.hearthUI(17))
                    .foregroundStyle(isSelected ? hearth.ember : hearth.textTertiary)
                    .accessibilityHidden(true)
            }
            marker
            VStack(alignment: .leading, spacing: 4) {
                content
                Text(caption)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
                    .lineLimit(2)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.vertical, 3)
        .contentShape(Rectangle())
    }

    @ViewBuilder
    private var marker: some View {
        switch entry.content {
        case .annotation(let annotation):
            Image(systemName: ReaderInkMeaning.shapeSymbol(forHex: annotation.colorHex))
                .font(.hearthUI(10))
                .foregroundStyle(Color(legacyHexString: annotation.colorHex) ?? hearth.ember)
                .frame(width: 14)
                .padding(.top, 5)
                .accessibilityHidden(true)
        case .bookmark:
            glyph("bookmark.fill", color: hearth.ember)
        case .word:
            glyph("character.book.closed", color: hearth.textSecondary)
        case .clip:
            glyph("waveform", color: hearth.textSecondary)
        case .voiceNote:
            glyph("mic.fill", color: hearth.ember)
        }
    }

    private func glyph(_ name: String, color: Color) -> some View {
        Image(systemName: name)
            .font(.hearthUI(11))
            .foregroundStyle(color)
            .frame(width: 14)
            .padding(.top, 4)
            .accessibilityHidden(true)
    }

    @ViewBuilder
    private var content: some View {
        switch entry.content {
        case .annotation(let annotation):
            Text(annotation.text)
                .font(.hearthDisplay(15, weight: .regular))
                .foregroundStyle(hearth.text)
                .lineLimit(4)
            if let note = annotation.note, !note.isEmpty {
                Text(ReaderStudyMarkdown.attributed(note))
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(3)
            }
        case .bookmark(let bookmark):
            Text(bookmark.title)
                .font(.hearthDisplay(16, weight: .regular))
                .foregroundStyle(hearth.text)
                .lineLimit(2)
            secondary(bookmark.note, lines: 2)
        case .word(let word):
            Text(word.word)
                .font(.hearthDisplay(17, weight: .medium))
                .foregroundStyle(hearth.text)
            secondary(word.definitionSnapshot, lines: 2)
            if !word.sentence.isEmpty {
                Text(word.sentence)
                    .font(.hearthDisplay(14, weight: .regular))
                    .italic()
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(2)
            }
        case .clip(let clip):
            Text(clip.clip.transcript.flatMap { $0.isEmpty ? nil : "“\($0)”" } ?? clip.title)
                .font(.hearthDisplay(15, weight: .regular))
                .foregroundStyle(hearth.text)
                .lineLimit(4)
            secondary(clip.note, lines: 2)
        case .voiceNote(let note):
            Text(note.excerpt.map { "“\($0)”" } ?? note.chapterTitle ?? "Voice note")
                .font(.hearthDisplay(15, weight: .regular))
                .foregroundStyle(hearth.text)
                .lineLimit(3)
        }
    }

    @ViewBuilder
    private func secondary(_ text: String?, lines: Int) -> some View {
        if let text, !text.isEmpty {
            Text(text)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .lineLimit(lines)
        }
    }
}

struct ReaderNotebookHiddenRow: View {
    let entry: ReaderNotebookEntry
    let onReveal: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "eye.slash")
                .font(.hearthUI(13))
                .foregroundStyle(hearth.textTertiary)
                .frame(width: 14)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.hearthDisplay(15, weight: .regular))
                    .foregroundStyle(hearth.textSecondary)
                Text(entry.chapterTitle ?? "Later in the book")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            Button(action: onReveal) {
                Text("Reveal")
                    .font(.hearthUI(13, weight: .semibold))
                    .foregroundStyle(hearth.ember)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Reveal \(title.lowercased())")
        }
        .accessibilityElement(children: .combine)
    }

    private var title: String {
        switch entry.content {
        case .voiceNote: "Your recording, ahead of your place"
        case .clip: "Narrator clip, ahead of your place"
        default: "Ahead of your place"
        }
    }
}

struct ReaderNotebookReturnBar: View {
    let place: ReaderNotebookTrails.Return
    let depth: Int
    let isOtherBook: Bool
    let onReturn: () -> Void
    let onClear: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 4) {
            Button(action: onReturn) {
                Label {
                    VStack(alignment: .leading, spacing: 1) {
                        Text("Back to \(place.label)")
                            .font(.hearthUI(13, weight: .medium))
                            .foregroundStyle(hearth.ember)
                            .lineLimit(1)
                        if isOtherBook || depth > 1 {
                            Text(depth > 1 ? "\(place.bookTitle) · \(depth) steps back" : place.bookTitle)
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textTertiary)
                                .lineLimit(1)
                        }
                    }
                } icon: {
                    Image(systemName: "arrow.uturn.backward")
                        .foregroundStyle(hearth.ember)
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityHint("Returns to where you followed a quotation trail")
            Button(action: onClear) {
                Image(systemName: "xmark")
                    .font(.hearthUI(11, weight: .medium))
                    .foregroundStyle(hearth.textTertiary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Forget trail return points")
        }
        .padding(.horizontal, 20)
    }
}

struct ReaderNotebookExportButton: View {
    let bookTitle: String
    let entries: [ReaderNotebookEntry]
    let selectedCount: Int
    let packet: (Bool) -> String
    let recordingURL: (ReaderVoiceNote) -> URL

    @Environment(\.hearth) private var hearth
    @State private var share: PlayerSharePayload?
    @State private var exportDirectory: URL?
    @State private var failed = false

    var body: some View {
        Group {
            if recordings.isEmpty {
                ShareLink(
                    item: packet(false),
                    subject: Text(bookTitle),
                    preview: SharePreview("\(bookTitle) study packet")
                ) { icon }
            } else {
                Menu {
                    Button { present(includingRecordings: false) } label: {
                        Label("Notes only", systemImage: "doc.text")
                    }
                    Button { present(includingRecordings: true) } label: {
                        Label(
                            recordings.count == 1 ? "Include my recording" : "Include my \(recordings.count) recordings",
                            systemImage: "mic"
                        )
                    }
                } label: { icon }
            }
        }
        .disabled(entries.isEmpty)
        .accessibilityLabel(selectedCount == 0 ? "Export study packet" : "Export \(selectedCount) selected entries")
        .sheet(item: $share, onDismiss: removeExport) { payload in
            PlayerShareSheet(items: payload.items)
        }
        .alert("Couldn’t prepare the study packet.", isPresented: $failed) {
            Button("OK", role: .cancel) {}
        }
    }

    private var icon: some View {
        Image(systemName: "square.and.arrow.up")
            .font(.hearthUI(15, weight: .medium))
            .foregroundStyle(hearth.ember)
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
    }

    private var recordings: [ReaderVoiceNote] {
        entries.compactMap { entry in
            if case .voiceNote(let note) = entry.content { note } else { nil }
        }
    }

    private func present(includingRecordings: Bool) {
        let text = packet(includingRecordings)
        guard includingRecordings else {
            share = PlayerSharePayload(items: [text])
            return
        }
        removeExport()
        let directory = FileManager.default.temporaryDirectory.appending(path: "StudyPacket-\(UUID().uuidString)", directoryHint: .isDirectory)
        do {
            let files = try ReaderNotebookExport.write(
                packet: text,
                bookTitle: bookTitle,
                recordings: recordings.map { .init(name: ReaderNotebook.recordingFileName(for: $0), source: recordingURL($0)) },
                into: directory
            )
            exportDirectory = directory
            share = PlayerSharePayload(items: files)
        } catch {
            try? FileManager.default.removeItem(at: directory)
            failed = true
        }
    }

    private func removeExport() {
        guard let exportDirectory else { return }
        try? FileManager.default.removeItem(at: exportDirectory)
        self.exportDirectory = nil
    }
}
#endif
