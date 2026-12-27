import SwiftUI

@MainActor
@Observable
final class TVReadAlongDownloads {
    static let shared = TVReadAlongDownloads()

    private var saved: Set<String> = []
    private var tasks: [String: Task<Void, Never>] = [:]
    private(set) var progress: [String: Double] = [:]
    private(set) var failures: [String: String] = [:]

    func refresh() {
        let root = LocalEbookImporter.shared.readaloudCacheRoot
        let names = (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []
        saved = Set(names.filter { $0.hasSuffix(".epub") })
    }

    func isSaved(_ book: Book) -> Bool {
        book.source == .storyteller && saved.contains(book.ebookStorageID + ".epub")
    }

    func isWorking(_ book: Book) -> Bool {
        tasks[book.stableId] != nil
    }

    func download(_ book: Book) {
        let id = book.stableId
        guard tasks[id] == nil else { return }
        progress[id] = 0
        failures[id] = nil
        tasks[id] = Task {
            defer { finish(id) }
            do {
                _ = try await UnifiedDownloadService.shared.prepareReaderAsset(for: book) { [self] fraction in
                    Task { @MainActor in
                        guard self.progress[id] != nil else { return }
                        self.progress[id] = min(1, max(0, fraction))
                    }
                }
            } catch {
                if !Task.isCancelled { failures[id] = "Download failed. Check your connection and try again." }
            }
        }
    }

    func cancel(_ book: Book) {
        guard let task = tasks[book.stableId], progress[book.stableId] != nil else { return }
        task.cancel()
        UnifiedDownloadService.shared.cancelReaderAssetPreparation(for: book)
    }

    func remove(_ book: Book) {
        let id = book.stableId
        guard tasks[id] == nil, isSaved(book) else { return }
        failures[id] = nil
        tasks[id] = Task {
            defer { finish(id) }
            do {
                try await UnifiedDownloadService.shared.removeTVReadAlong(for: book)
                try await Task.detached(priority: .utility) {
                    try TVStorytellerLoader.removeExtractedBook(id)
                }.value
            } catch {
                failures[id] = "Couldn’t remove the download. Close the reader and try again."
            }
        }
    }

    private func finish(_ id: String) {
        progress[id] = nil
        tasks[id] = nil
        refresh()
    }
}

struct TVReadAlongDownloadButton: View {
    let book: Book
    @State private var downloads = TVReadAlongDownloads.shared
    @State private var confirming = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let fraction = downloads.progress[book.stableId] {
                Button { downloads.cancel(book) } label: {
                    Label("Cancel download · \(fraction.formatted(.percent))", systemImage: "xmark.circle")
                }
            } else if downloads.isWorking(book) {
                ProgressView("Removing download…")
            } else if downloads.isSaved(book) {
                Button { confirming = true } label: {
                    Label("Remove TV download", systemImage: "trash")
                }
                .accessibilityIdentifier("readAlong.remove")
            } else {
                Button { downloads.download(book) } label: {
                    Label("Download on TV", systemImage: "arrow.down.circle")
                }
                .accessibilityIdentifier("readAlong.download")
            }
            if let message = downloads.failures[book.stableId] {
                Text(message).font(.callout)
            } else {
                Text("Apple TV may clear downloads when it needs space.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .onAppear { downloads.refresh() }
        .alert("Remove this TV download?", isPresented: $confirming) {
            Button("Remove", role: .destructive) { downloads.remove(book) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your Storyteller book, progress and annotations will stay intact.")
        }
    }
}
