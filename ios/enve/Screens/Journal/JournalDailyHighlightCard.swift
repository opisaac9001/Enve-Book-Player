#if os(iOS)
import SwiftUI

struct JournalDailyHighlightCard: View {
    let session: ProfileSession
    let revision: Int

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @State private var source = JournalHighlightSource.hearthQuotes
    @State private var highlight: JournalHighlight?
    @State private var isDismissed = false
    @State private var loaded = false
    @State private var notebook: JournalHighlight?
    @State private var showsNotebook = false

    private var store: JournalHighlightStore { JournalHighlightResolver.store(for: session) }
    private var offersPersonalSources: Bool { session.preferences.readingEnabled }

    var body: some View {
        JournalCard {
            HStack(alignment: .firstTextBaseline) {
                Overline(title)
                Spacer(minLength: 8)
                if offersPersonalSources || !isDismissed { menu }
            }
            if !loaded {
                EmptyView()
            } else if isDismissed {
                HStack {
                    Text("Hidden for today.")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                    Spacer(minLength: 8)
                    Button("Show") { setDismissed(false) }
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                        .frame(minWidth: 44, minHeight: 44)
                }
            } else if source == .hearthQuotes {
                let quote = HearthQuotes.daily
                JournalQuoteView(text: quote.text, attribution: quote.author)
            } else if let highlight {
                passage(highlight)
            } else {
                Text(source == .onThisDay
                    ? "Nothing was highlighted on this day in earlier years."
                    : "No highlights to show yet. Mark a passage while reading and it can appear here.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .task(id: revision) { await reload() }
        .navigationDestination(isPresented: $showsNotebook) {
            if let notebook {
                ReaderNotebookScreen(book: notebook.book, profileSession: session)
            }
        }
    }

    private var title: String {
        switch source {
        case .hearthQuotes: "Today’s quote"
        case .personal: "Your daily highlight"
        case .onThisDay: "On this day"
        }
    }

    private var menu: some View {
        Menu {
            if offersPersonalSources {
                Picker("Show", selection: Binding(get: { source }, set: { choose($0) })) {
                    ForEach(JournalHighlightSource.allCases) { Text($0.title).tag($0) }
                }
            }
            if !isDismissed {
                Button { setDismissed(true) } label: { Label("Hide for today", systemImage: "eye.slash") }
                if let highlight, source != .hearthQuotes {
                    Button {
                        store.setPassage(highlight.annotation.id, excluded: true)
                        refresh()
                    } label: { Label("Never show this passage", systemImage: "minus.circle") }
                    Button {
                        store.setBook(highlight.book.stableId, excluded: true)
                        refresh()
                    } label: { Label("Never show this book", systemImage: "book.closed") }
                }
            }
        } label: {
            Image(systemName: "ellipsis")
                .font(.hearthUI(15, weight: .semibold))
                .foregroundStyle(hearth.textSecondary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .accessibilityLabel("Daily highlight options")
    }

    private func passage(_ highlight: JournalHighlight) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            JournalQuoteView(text: highlight.annotation.text, attribution: attribution(highlight))
            HStack(spacing: 10) {
                if highlight.exactLocator != nil {
                    QuietButton(title: "Open in book", systemImage: "book") { open(highlight, inBook: true) }
                }
                QuietButton(title: "Notebook", systemImage: "book.pages") { open(highlight, inBook: false) }
            }
        }
    }

    // Chapter titles come from the saved passage. A page is never derived from its position.
    private func attribution(_ highlight: JournalHighlight) -> String {
        var parts = [highlight.book.title]
        if let chapter = highlight.annotation.chapterTitle?.trimmingCharacters(in: .whitespacesAndNewlines), !chapter.isEmpty {
            parts.append(chapter)
        }
        if source == .onThisDay {
            parts.append(highlight.annotation.createdAt.formatted(.dateTime.year()))
        }
        return parts.joined(separator: " · ")
    }

    private func choose(_ next: JournalHighlightSource) {
        store.setSource(next)
        refresh()
    }

    private func setDismissed(_ dismissed: Bool) {
        store.setDismissed(dismissed, source: source)
        refresh()
    }

    private func refresh() {
        Task {
            await reload()
            // A child profile never owns the widget bridge, and asking for it would create one.
            if session.isOwner { session.widgetBridge.refreshShelf() }
        }
    }

    private func reload() async {
        let next = JournalHighlightResolver.source(for: session)
        var fresh: JournalHighlight?
        if next != .hearthQuotes, let pick = await JournalHighlightResolver.today(source: next, session: session) {
            fresh = await JournalHighlightResolver.current(pick, session: session)
        }
        guard !Task.isCancelled else { return }
        source = next
        highlight = fresh
        isDismissed = store.isDismissed(next)
        loaded = true
    }

    private func open(_ shown: JournalHighlight, inBook: Bool) {
        Task {
            guard let current = await JournalHighlightResolver.current(shown, session: session) else {
                await reload()
                return
            }
            if inBook, let locator = current.exactLocator {
                engine.playback.openEbook(current.book, at: locator)
            } else {
                notebook = current
                showsNotebook = true
            }
        }
    }
}
#endif
