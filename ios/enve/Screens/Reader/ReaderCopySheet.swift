#if !os(tvOS)
import SwiftUI
@preconcurrency import ReadiumShared

struct ReaderCopySheet: View {
    let publication: Publication
    let entries: [ClassicTOCEntry]
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var first = 0
    @State private var last = 0
    @State private var whole = true
    @State private var copying = false
    @State private var message: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Toggle("Whole book", isOn: $whole)
                    if !whole {
                        Picker("From", selection: $first) {
                            ForEach(publication.readingOrder.indices, id: \.self) { index in
                                Text(title(index)).tag(index)
                            }
                        }
                        .onChange(of: first) { last = max(last, first) }
                        Picker("Through", selection: $last) {
                            ForEach(first..<publication.readingOrder.count, id: \.self) { index in
                                Text(title(index)).tag(index)
                            }
                        }
                    }
                } footer: {
                    Text("Copies plain text in reading order. Chapters sharing a file are grouped together.")
                }
                .disabled(copying)
                .listRowBackground(hearth.bgElevated)
                Section {
                    Button("Copy text") { message = nil; copying = true }
                        .disabled(copying)
                    if copying { ProgressView("Preparing text…") }
                    if let message { Text(message).font(.hearthCaption) }
                }
                .listRowBackground(hearth.bgElevated)
            }
            .scrollContentBackground(.hidden)
            .background(hearth.bg)
            .tint(hearth.ember)
            .navigationTitle("Copy chapters")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
            .task(id: copying) {
                guard copying else { return }
                defer { copying = false }
                do {
                    let range = whole ? publication.readingOrder.indices : first..<(last + 1)
                    let text = try await Self.extract(publication, range: range)
                    try Task.checkCancellation()
                    guard await publication.rights.copy(text: text) else {
                        message = "This book doesn’t allow copying that much text."
                        return
                    }
                    try Task.checkCancellation()
                    UIPasteboard.general.string = text
                    message = "Copied to clipboard."
                } catch is CancellationError {
                    return
                } catch {
                    message = "Couldn’t copy this selection. Try a shorter range."
                }
            }
        }
    }

    private func title(_ index: Int) -> String {
        let link = publication.readingOrder[index]
        let title = entries.first { ReaderTOCIndex.normalizedResourcePath($0.href) == link.href }?.displayTitle ?? link.title
        return "\(index + 1). \(title ?? link.href)"
    }

    static func extract(_ publication: Publication, range: Range<Int>) async throws -> String {
        let spine = publication.readingOrder
        guard !range.isEmpty, range.lowerBound >= 0, range.upperBound <= spine.count,
            let start = await publication.locate(spine[range.lowerBound]),
            let iterator = publication.content(from: start)?.iterator()
        else { throw CocoaError(.fileReadCorruptFile) }
        let paths = spine.map { ReaderTOCIndex.normalizedResourcePath($0.href).removingPercentEncoding ?? $0.href }
        var current = range.lowerBound
        var result = ""
        var bytes = 0
        while let element = try await iterator.next() {
            try Task.checkCancellation()
            let href = ReaderTOCIndex.normalizedResourcePath(element.locator.href.string)
            guard let index = paths[current...].firstIndex(of: href.removingPercentEncoding ?? href) else {
                throw CocoaError(.fileReadCorruptFile)
            }
            if index >= range.upperBound { break }
            current = index
            guard let text = (element as? TextualContentElement)?.text, !text.isEmpty else { continue }
            bytes += text.utf8.count + 2
            guard bytes <= 32 * 1024 * 1024 else { throw CocoaError(.fileReadTooLarge) }
            if !result.isEmpty { result += "\n\n" }
            result += text
        }
        guard !result.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
        return result
    }
}
#endif
