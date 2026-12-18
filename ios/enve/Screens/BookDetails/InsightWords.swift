#if os(iOS)
import SwiftUI

nonisolated struct InsightWord: Identifiable, Sendable {
    let term: String
    let count: Int
    let forms: [String]
    let elsewhere: Int
    var id: String { term }
}

struct InsightWords: View {
    let words: [InsightWord]
    let libraryWords: [InsightWord]
    let books: [InsightReport.Entry]
    let book: Book
    let session: ProfileSession
    let otherCount: Int
    let total: Int
    let languageCode: String?
    @Environment(\.hearth) private var hearth
    @State private var scope = InsightWordCatalog.Scope.frequent
    @State private var sort = InsightWordCatalog.Sort.count
    @State private var query = ""
    @State private var selected: InsightWord?
    @State private var matches: [InsightWord] = []
    @State private var dictionaryOnly = false
    @State private var hideCommon = true
    @State private var lexicon: InsightLexicon?
    @State private var checking = false
    @State private var definitions: [String: Bool] = [:]
    @State private var limit = 100
    @State private var entries: [VocabEntry] = []
    @State private var studying: InsightWordCatalog.Collection?
    @State private var studyBooks: [String: Book] = [:]

    private typealias Catalog = InsightWordCatalog

    private var corpus: Catalog.Corpus { Catalog.Corpus(total: total, otherCount: otherCount) }
    private var lexiconSupported: Bool { lexicon?.supported ?? false }
    private var statuses: [String: Catalog.Status] { Catalog.statuses(entries, bookStableId: book.stableId) }

    private var scopes: [Catalog.Scope] {
        Catalog.Scope.allCases.filter { scope in
            switch scope {
            case .library: !libraryWords.isEmpty
            case .rare: lexiconSupported
            default: true
            }
        }
    }

    private var sorts: [Catalog.Sort] {
        Catalog.Sort.allCases.filter { sort in
            switch sort {
            case .frequency: lexiconSupported
            case .lift: scope != .library && otherCount > 0
            default: true
            }
        }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                Picker("Word list", selection: $scope) {
                    ForEach(scopes, id: \.self) { Text($0.rawValue).tag($0) }
                }
                .pickerStyle(.segmented)
                if lexiconSupported {
                    Toggle("Hide common words", isOn: $hideCommon)
                }
                Toggle("In the system dictionary", isOn: $dictionaryOnly)
                Text(explanation).font(.footnote).foregroundStyle(hearth.textSecondary)
                collections
                if checking { ProgressView("Checking dictionary…") }
                if matches.isEmpty && !checking {
                    ContentUnavailableView("No matching words", systemImage: "text.magnifyingglass")
                } else {
                    cloud
                    HStack {
                        Text("\(matches.count.formatted()) words").font(.headline)
                        Spacer()
                        Text("Sorted by \(sort.rawValue.lowercased())").font(.caption).foregroundStyle(hearth.textSecondary)
                    }
                    let statuses = statuses
                    ForEach(matches.prefix(limit)) { word in
                        Button { selected = word } label: { row(word, status: statuses[word.term.lowercased()]) }
                            .buttonStyle(.plain)
                        Divider()
                    }
                    if matches.count > limit {
                        Button("Show more") { limit += 100 }
                    }
                }
            }.padding(20)
        }
        .background(hearth.bg)
        .navigationTitle("Word explorer")
        .hearthSearch(text: $query, prompt: "Search words and forms")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Picker("Sort by", selection: $sort) {
                        ForEach(sorts, id: \.self) { Text($0.rawValue).tag($0) }
                    }
                } label: {
                    Label("Sort", systemImage: "arrow.up.arrow.down")
                }
            }
        }
        .task(id: languageCode) {
            lexicon = await InsightLexicon.load(languageCode: languageCode)
        }
        .task { entries = await session.bookStore.allVocabEntries() }
        .onChange(of: scope) { if !sorts.contains(sort) { sort = .count } }
        .task(id: [scope.rawValue, sort.rawValue, query, String(dictionaryOnly), String(hideCommon), String(lexicon != nil)]) {
            await refresh()
        }
        .sheet(item: $selected) { word in
            InsightWordProfile(term: word.term, words: words, libraryWords: libraryWords, books: books, book: book,
                               session: session, corpus: corpus, lexicon: lexicon, entries: entries) { save($0) }
        }
        .fullScreenCover(item: $studying, onDismiss: { Task { entries = await session.bookStore.allVocabEntries() } }) { collection in
            VocabStudyScreen(entries: collection.entries, booksById: studyBooks, vocabulary: session.engine.vocabulary)
                .enveEnvironment(session: session)
        }
    }

    private func row(_ word: InsightWord, status: Catalog.Status?) -> some View {
        HStack {
            VStack(alignment: .leading) {
                Text(word.term).font(.hearthDisplay(20, weight: .medium))
                if !word.forms.isEmpty {
                    Text(word.forms.prefix(5).joined(separator: ", "))
                        .font(.caption).foregroundStyle(hearth.textSecondary)
                }
            }
            Spacer()
            if let status {
                if status.learned {
                    Image(systemName: "checkmark.seal.fill").foregroundStyle(hearth.ember).accessibilityLabel("Learned")
                } else if status.savedHere {
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(hearth.ember).accessibilityLabel("Saved")
                } else if status.saved {
                    Image(systemName: "bookmark.fill").foregroundStyle(hearth.textSecondary)
                        .accessibilityLabel("Saved from another book")
                }
            }
            Text(detail(word)).monospacedDigit()
            Image(systemName: "chevron.right").font(.caption)
        }
        .contentShape(Rectangle())
    }

    private func detail(_ word: InsightWord) -> String {
        switch sort {
        case .lift:
            Catalog.lift(word, corpus: corpus).map { $0.formatted(.number.precision(.fractionLength(1))) + "×" } ?? word.count.formatted()
        case .frequency:
            lexicon?.zipf(word.term).map { $0.formatted(.number.precision(.fractionLength(1))) } ?? "—"
        case .count, .title:
            word.count.formatted()
        }
    }

    @ViewBuilder private var collections: some View {
        let groups = Catalog.collections(entries, languageCode: languageCode, bookStableId: book.stableId) { lexicon?.zipf($0) }
        if !groups.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("Study collections").font(.hearthDisplay(20, weight: .semibold))
                ScrollView(.horizontal) {
                    HStack(spacing: 10) {
                        ForEach(groups) { group in
                            Button { study(group) } label: {
                                VStack(alignment: .leading, spacing: 6) {
                                    Label(group.title, systemImage: group.systemImage).font(.headline).lineLimit(1)
                                    Text(group.detail).font(.caption).foregroundStyle(hearth.textSecondary).lineLimit(2)
                                    Text(group.entries.count == 1 ? "1 word" : "\(group.entries.count.formatted()) words")
                                        .font(.caption.weight(.semibold)).foregroundStyle(hearth.ember)
                                }
                                .frame(width: 190, alignment: .leading)
                                .padding(14)
                                .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 16))
                            }
                            .buttonStyle(.plain)
                            .accessibilityHint("Starts a study session")
                        }
                    }
                }
                .scrollIndicators(.hidden)
            }
        }
    }

    private func study(_ group: Catalog.Collection) {
        Task {
            studyBooks = await session.bookStore.booksByStableIds(Set(group.entries.map(\.bookStableId)))
            studying = group
        }
    }

    private func save(_ entry: VocabEntry) {
        guard !entries.contains(where: { $0.bookStableId == entry.bookStableId && $0.word.lowercased() == entry.word.lowercased() })
        else { return }
        entries.append(entry)
        Task { await session.engine.vocabulary.save(entry) }
    }

    private func refresh() async {
        checking = dictionaryOnly
        matches = []
        let source = scope == .library ? libraryWords : words
        let search = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let request = (scope: scope, sort: sort, hideCommon: hideCommon && lexiconSupported, corpus: corpus, lexicon: lexicon)
        let results = await Task.detached(priority: .userInitiated) {
            let zipf = { (term: String) in request.lexicon?.zipf(term) }
            let selected = Catalog.select(source, scope: request.scope, search: search, hideCommon: request.hideCommon,
                                          corpus: request.corpus, isCommon: { request.lexicon?.isCommon($0) ?? false }, zipf: zipf)
            return Catalog.sorted(selected, by: request.sort, corpus: request.corpus, zipf: zipf)
        }.value
        guard !Task.isCancelled else { return }
        limit = 100
        guard dictionaryOnly else {
            matches = results
            return
        }
        var found: [InsightWord] = []
        for (index, word) in results.enumerated() {
            if index.isMultiple(of: 16) {
                if index.isMultiple(of: 256) { matches = found }
                await Task.yield()
                guard !Task.isCancelled else { return }
            }
            let exists = definitions[word.term] ?? UIReferenceLibraryViewController.dictionaryHasDefinition(forTerm: word.term)
            definitions[word.term] = exists
            if exists { found.append(word) }
        }
        checking = false
        matches = found
    }

    private var explanation: String {
        switch scope {
        case .frequent:
            hideCommon && lexiconSupported
                ? "Sorted by occurrences in this book, leaving out everyday words. Tap a word for its profile, definition and study options."
                : "Sorted by occurrences in this book. Tap a word for its profile, definition and study options."
        case .library: "Total uses across analyzed books in this language, including this book. Tap a word to see its ranks and uses by book."
        case .rare: "Words that are rare in general use for this language, regardless of how often this book uses them."
        case .once: "Words found just once across this book and the other analyzed books in its language."
        case .distinctive:
            otherCount == 0 ? "Analyze another book in this language to compare vocabulary." :
                "At least three uses here and more than twice as frequent per 10,000 words as in the other analyzed books in this language."
        }
    }

    private var cloud: some View {
        let highest = Double(matches.map(\.count).max() ?? 1)
        return WordCloudLayout {
            ForEach(matches.prefix(32)) { word in
                Button(word.term) { selected = word }
                    .font(.hearthDisplay(14 + 17 * sqrt(Double(word.count) / highest), weight: .semibold))
                    .foregroundStyle(Double(word.count) == highest ? hearth.ember : hearth.text)
                    .lineLimit(1).minimumScaleFactor(0.6)
            }
        }
        .padding(14).background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 18))
    }
}

private struct WordCloudLayout: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        arrange(width: proposal.width ?? 320, subviews: subviews, origin: nil)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        _ = arrange(width: bounds.width, subviews: subviews, origin: bounds.origin)
    }

    private func arrange(width: CGFloat, subviews: Subviews, origin: CGPoint?) -> CGSize {
        var x: CGFloat = 0, y: CGFloat = 0, height: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(ProposedViewSize(width: width, height: nil))
            if x > 0 && x + size.width > width {
                y += height + 6
                height = 0
                x = 0
            }
            if let origin {
                view.place(at: CGPoint(x: origin.x + x, y: origin.y + y), anchor: .topLeading, proposal: ProposedViewSize(size))
            }
            height = max(height, size.height)
            x += size.width + 10
        }
        return CGSize(width: width, height: y + height)
    }
}
#endif
