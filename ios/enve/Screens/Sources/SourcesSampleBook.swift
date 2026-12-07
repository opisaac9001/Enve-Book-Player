#if os(iOS)
import SwiftUI

/// The bundled sample ebook, imported once into a profile's device library and reused afterwards.
struct SampleBookLibrary {
    static let fileName = "EnveSampleBook.epub"
    private static let title = "A Lantern for the Road"
    private static let stableIdKey = "sources.sampleBook.stableId"

    let session: ProfileSession

    static var bundledURL: URL? {
        Bundle.main.url(forResource: "EnveSampleBook", withExtension: "epub")
    }

    enum ImportError: LocalizedError {
        case notBundled
        case unreadable

        var errorDescription: String? {
            switch self {
            case .notBundled: "The sample book isn't included in this build."
            case .unreadable: "The sample book couldn't be added to this device."
            }
        }
    }

    func book() async throws -> Book {
        if let existing = await existingBook() { return existing }
        guard let url = Self.bundledURL else { throw ImportError.notBundled }
        let imported = try await session.engine.sources.importFiles(urls: [url], mode: .splitSelectedBooks)
        guard let book = imported.first(where: { $0.mediaType == .ebook }) else { throw ImportError.unreadable }
        await session.engine.sources.refreshVisibleLibraryScope(.device)
        session.defaults.set(book.stableId, forKey: Self.stableIdKey)
        return book
    }

    private func existingBook() async -> Book? {
        let library = session.engine.library
        if let stableId = session.defaults.string(forKey: Self.stableIdKey),
            let book = await library.book(stableId: stableId), Self.isSample(book)
        {
            return book
        }
        return await session.appState.bookStore.searchBooks(query: Self.title, mediaType: "ebook", limit: 100)
            .first(where: Self.isSample)
    }

    static func isSample(_ book: Book) -> Bool {
        guard book.source == .local, let bundledURL,
            let url = book.ebookFileURL ?? book.filePath.map({ URL(fileURLWithPath: $0) }),
            url.isFileURL,
            url.lastPathComponent == fileName || book.title == title,
            let bundled = try? Data(contentsOf: bundledURL)
        else { return false }
        return (try? Data(contentsOf: url)) == bundled
    }
}

struct SampleBookRow: View {
    var onOpened: () -> Void = {}

    @Environment(\.profileSession) private var capturedSession
    @State private var isOpening = false
    @State private var errorMessage: String?

    private var session: ProfileSession { capturedSession ?? .owner }

    var body: some View {
        if SampleBookLibrary.bundledURL != nil {
            VStack(alignment: .leading, spacing: 8) {
                Button(action: open) {
                    SettingsLinkRow(
                        title: "Try a sample book",
                        subtitle: isOpening ? "Opening…" : "A short book on this device. Works offline.",
                        systemImage: "book.pages"
                    )
                }
                .buttonStyle(PressableStyle())
                .disabled(isOpening)
                .accessibilityHint("Adds the sample to this device once, then opens it")
                .accessibilityIdentifier("sample-book-open")
                if let errorMessage {
                    SourcesErrorText(message: errorMessage)
                }
            }
        }
    }

    private func open() {
        isOpening = true
        errorMessage = nil
        Task {
            defer { isOpening = false }
            do {
                let book = try await SampleBookLibrary(session: session).book()
                guard !session.isRetired else { return }
                session.engine.playback.play(book)
                onOpened()
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }
}
#endif
