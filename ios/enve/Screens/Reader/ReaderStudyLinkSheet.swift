#if os(iOS)
import SwiftUI

struct ReaderStudyLinkSheet: View {
    let origin: ReaderStudyItem
    let profileSession: ProfileSession
    let onLinked: () -> Void

    @Environment(\.hearth) private var hearth
    @State private var query = ""
    @State private var books: [Book] = []
    @State private var loaded = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("“\(origin.passage.excerpt)”")
                        .font(.hearthDisplay(15, weight: .regular))
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(3)
                        .listRowBackground(Color.clear)
                }
                if loaded && books.isEmpty {
                    Text("No books with text match.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                        .listRowBackground(Color.clear)
                }
                Section(query.isEmpty ? "Recent books" : "Matching books") {
                    ForEach(books, id: \.stableId) { book in
                        NavigationLink {
                            ReaderStudyLinkPassages(origin: origin, book: book, profileSession: profileSession, onLinked: onLinked)
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(book.title)
                                    .font(.hearthUI(16, weight: .medium))
                                    .foregroundStyle(hearth.text)
                                if let author = book.author {
                                    Text(author).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                                }
                            }
                        }
                        .listRowBackground(Color.clear)
                    }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .background(hearth.bg)
            .tint(hearth.ember)
            .navigationTitle("Link a passage")
            .navigationBarTitleDisplayMode(.inline)
            .hearthSearch(text: $query, prompt: "Title or author", aboveMantel: false)
            .task(id: query) { await search() }
        }
    }

    private func search() async {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let store = profileSession.appState.bookStore
        let results: [Book]
        if term.isEmpty {
            results = await store.recentBooks(limit: 60)
        } else {
            do { try await Task.sleep(for: .milliseconds(200)) } catch { return }
            results = await store.searchBooks(query: term, limit: 100)
        }
        guard !Task.isCancelled else { return }
        books = results.filter { $0.mediaType == .ebook }
        loaded = true
    }
}

private struct ReaderStudyLinkPassages: View {
    let origin: ReaderStudyItem
    let book: Book
    let profileSession: ProfileSession
    let onLinked: () -> Void

    @Environment(\.hearth) private var hearth
    @State private var annotations: [ReaderAnnotation] = []
    @State private var linked: Set<String> = []
    @State private var revealed: Set<String> = []
    @State private var loaded = false

    private var spoilers: ReaderNotebookSpoilers { ReaderNotebookSpoilers(defaults: profileSession.defaults, bookStableID: book.stableId) }
    private var trails: ReaderNotebookTrails { ReaderNotebookTrails(defaults: profileSession.defaults) }

    var body: some View {
        List(annotations) { annotation in
            let item = ReaderStudyItem(annotation: annotation, bookStableID: book.stableId, bookTitle: book.title, author: book.author)
            Group {
                if isHidden(annotation) {
                    ReaderNotebookHiddenRow(entry: ReaderNotebookEntry(content: .annotation(annotation))) {
                        spoilers.reveal([entryID(annotation)])
                        revealed = spoilers.revealed
                    }
                } else {
                    Button { link(item) } label: {
                        HStack(alignment: .top, spacing: 8) {
                            ReaderNotebookRowLabel(
                                entry: ReaderNotebookEntry(content: .annotation(annotation)),
                                caption: annotation.chapterTitle ?? annotation.position.formatted(.percent.precision(.fractionLength(0)))
                            )
                            if linked.contains(item.id) {
                                Image(systemName: "link")
                                    .font(.hearthUI(13, weight: .semibold))
                                    .foregroundStyle(hearth.ember)
                                    .padding(.top, 4)
                                    .accessibilityHidden(true)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .disabled(linked.contains(item.id))
                    .accessibilityHint(linked.contains(item.id) ? "Already linked" : "Links this passage to your highlight")
                }
            }
            .listRowBackground(Color.clear)
            .listRowSeparatorTint(hearth.hairline)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(hearth.bg)
        .overlay {
            if loaded && annotations.isEmpty {
                Text("No highlights in this book yet.")
                    .font(.hearthDisplay(16, weight: .regular))
                    .foregroundStyle(hearth.textSecondary)
            }
        }
        .navigationTitle(book.title)
        .navigationBarTitleDisplayMode(.inline)
        .task(id: book.stableId) {
            let found = await profileSession.bookStore.annotations(forBookStableId: book.stableId)
            annotations = found.filter { !$0.isRemotePlaceholder && !(book.stableId == origin.bookStableID && $0.id == origin.annotation.id) }
                .sorted { $0.position < $1.position }
            linked = Set(trails.links(for: origin.passage).compactMap { $0.other(than: origin.passage)?.id })
            revealed = spoilers.revealed
            loaded = true
        }
    }

    private func entryID(_ annotation: ReaderAnnotation) -> String {
        ReaderNotebookEntry(content: .annotation(annotation)).id
    }

    private func isHidden(_ annotation: ReaderAnnotation) -> Bool {
        let progress = book.canonicalEbookProgress
        let reading = ReaderNotebookReadingPosition(progress: progress > 0 ? progress : nil, chapterTitle: nil, chapterOrder: [])
        return !revealed.contains(entryID(annotation)) && ReaderNotebook.isAhead(ReaderNotebookEntry(content: .annotation(annotation)), of: reading)
    }

    private func link(_ item: ReaderStudyItem) {
        guard trails.link(origin.passage, to: item.passage) else { return }
        PlatformHaptics.impact(.light)
        onLinked()
    }
}
#endif
