import SwiftUI
import UIKit

struct JournalMarginaliaScreen: View {
    @Environment(EnveEngine.self) private var engine
    @Environment(\.profileSession) private var profileSession
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    @State private var entries: [JournalMarginaliaEntry] = []
    @State private var loaded = false
    @State private var cardRequest: QuoteCardRequest?
    @State private var excludedPassages: Set<String> = []
    @State private var excludedBooks: Set<String> = []
    @State private var notebookBook: Book?
    @State private var showsNotebook = false

    private var session: ProfileSession { profileSession ?? .owner }
    private var highlights: JournalHighlightStore { JournalHighlightResolver.store(for: session) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 32) {
                VStack(alignment: .leading, spacing: 6) {
                    Overline("Notes in the margins")
                    Text("Marginalia")
                        .font(.hearthScreenTitle)
                        .foregroundStyle(hearth.text)
                }
                .padding(.horizontal, 24)

                if loaded && entries.isEmpty {
                    Text("Nothing in the margins yet.")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                        .padding(.horizontal, 24)
                }

                ForEach(entries) { entry in
                    bookSection(entry)
                }
            }
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .hearthBackBar()
        .toolbarBackground(.hidden, for: .navigationBar)
        .task { await load() }
        .sheet(item: $cardRequest) { request in
            QuoteCardSheet(quote: request.text, book: request.book, attribution: request.attribution)
                .enveEnvironment()
                .presentationDetents([.large])
        }
        .navigationDestination(isPresented: $showsNotebook) {
            if let notebookBook {
                ReaderNotebookScreen(book: notebookBook, profileSession: session)
            }
        }
    }

    private func bookSection(_ entry: JournalMarginaliaEntry) -> some View {
        let bookExcluded = excludedBooks.contains(entry.book.stableId)
        return VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 14) {
                CoverTile(book: entry.book, width: 44)
                VStack(alignment: .leading, spacing: 3) {
                    Text(entry.book.title)
                        .font(.hearthDisplay(18, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                    if let author = entry.book.author {
                        Text(author)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .lineLimit(1)
                    }
                    if bookExcluded {
                        Text("Kept out of daily highlights")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textTertiary)
                    }
                }
                Spacer(minLength: 8)
                Menu {
                    Button { openNotebook(entry.book) } label: { Label("Open notebook", systemImage: "book.pages") }
                    Button {
                        highlights.setBook(entry.book.stableId, excluded: !bookExcluded)
                        exclusionsChanged()
                    } label: {
                        Label(
                            bookExcluded ? "Allow in daily highlights" : "Keep out of daily highlights",
                            systemImage: bookExcluded ? "plus.circle" : "minus.circle"
                        )
                    }
                } label: {
                    Image(systemName: "ellipsis")
                        .font(.hearthUI(15, weight: .semibold))
                        .foregroundStyle(hearth.textSecondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("Options for \(entry.book.title)")
            }

            ForEach(entry.annotations) { annotation in
                let passageExcluded = excludedPassages.contains(annotation.id)
                Button {
                    cardRequest = QuoteCardRequest(text: annotation.text, book: entry.book, attribution: annotation.chapterTitle)
                } label: {
                    VStack(alignment: .leading, spacing: 8) {
                        JournalQuoteView(text: annotation.text, attribution: annotation.chapterTitle ?? entry.book.title)
                        if let note = annotation.note, !note.isEmpty {
                            Text(note)
                                .font(.hearthUI(14))
                                .foregroundStyle(hearth.textSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .contextMenu {
                    Button {
                        cardRequest = QuoteCardRequest(text: annotation.text, book: entry.book, attribution: annotation.chapterTitle)
                    } label: {
                        Label("Make a quote card", systemImage: "square.and.arrow.up")
                    }
                    Button {
                        UIPasteboard.general.string = annotation.text
                    } label: {
                        Label("Copy text", systemImage: "doc.on.doc")
                    }
                    if !annotation.isRemotePlaceholder {
                        // Only a saved location can open the book; anything else would be a guess at the page.
                        if annotation.locator?.isEmpty == false {
                            Button { open(annotation, in: entry.book) } label: { Label("Open in book", systemImage: "book") }
                        }
                        Button {
                            highlights.setPassage(annotation.id, excluded: !passageExcluded)
                            exclusionsChanged()
                        } label: {
                            Label(
                                passageExcluded ? "Allow as a daily highlight" : "Keep out of daily highlights",
                                systemImage: passageExcluded ? "plus.circle" : "minus.circle"
                            )
                        }
                    }
                }
            }

            Rectangle()
                .fill(hearth.hairline)
                .frame(height: 1)
        }
        .padding(.horizontal, 24)
    }

    private func load() async {
        entries = await engine.journal.marginaliaEntries()
        excludedPassages = highlights.excludedPassages
        excludedBooks = highlights.excludedBooks
        loaded = true
    }

    private func exclusionsChanged() {
        excludedPassages = highlights.excludedPassages
        excludedBooks = highlights.excludedBooks
        // A child profile never owns the widget bridge, and asking for it would create one.
        if session.isOwner { session.widgetBridge.refreshShelf() }
    }

    private func open(_ annotation: ReaderAnnotation, in book: Book) {
        Task {
            let shown = JournalHighlight(book: book, annotation: annotation, source: .personal)
            guard let current = await JournalHighlightResolver.verified(shown, session: session), let locator = current.exactLocator else {
                await load()
                return
            }
            engine.playback.openEbook(current.book, at: locator)
        }
    }

    private func openNotebook(_ book: Book) {
        Task {
            guard let current = await session.bookStore.book(stableId: book.stableId) else {
                await load()
                return
            }
            notebookBook = current
            showsNotebook = true
        }
    }
}
