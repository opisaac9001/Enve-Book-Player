#if os(iOS)
import Charts
import SwiftUI

struct InsightWordProfile: View {
    let term: String
    let words: [InsightWord]
    let libraryWords: [InsightWord]
    let books: [InsightReport.Entry]
    let book: Book
    let session: ProfileSession
    let corpus: InsightWordCatalog.Corpus
    let lexicon: InsightLexicon?
    let entries: [VocabEntry]
    let onSave: (VocabEntry) -> Void
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var rows: [Usage] = []
    @State private var forms: [Form] = []
    private enum Order: String, CaseIterable {
        case frequency = "Frequency", count = "Occurrences", lift = "Lift", title = "Title"
    }
    @State private var order = Order.frequency
    @State private var loading = true
    @State private var define = false
    @State private var practice = false
    @State private var libraryChart = false
    @State private var probe: Int?
    @State private var titles: [String: String] = [:]

    private struct Usage: Identifiable {
        let id: String
        let title: String
        let count: Int
        let rank: Int
        let rate: Double
        let distinctive: Bool
        let lift: Double?
    }

    private struct Form: Identifiable {
        let id: String
        let count: Int
    }

    private var bookIndex: Int? { words.firstIndex { $0.term == term } }
    private var libraryIndex: Int? { libraryWords.firstIndex { $0.term == term } }
    private var bookWord: InsightWord? { bookIndex.map { words[$0] } }
    private var saved: [VocabEntry] { entries.filter { $0.word.lowercased() == term.lowercased() } }
    private var savedHere: Bool { saved.contains { $0.bookStableId == book.stableId } }

    var body: some View {
        NavigationStack {
            List {
                summary
                frequencyChart
                variants
                usages
                vocabulary
            }
            .scrollContentBackground(.hidden)
            .background(hearth.bg)
            .navigationTitle(term)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .fullScreenCover(isPresented: $practice) {
                VocabStudyScreen(entries: saved, booksById: [book.stableId: book], vocabulary: session.engine.vocabulary)
                    .enveEnvironment()
            }
            .sheet(isPresented: $define) {
                ReaderDefineSheet(term: term, vocabEntry: newEntry, initiallySaved: savedHere, offlineOnly: true) { onSave($0) }
                    .presentationDetents([.medium, .large])
            }
        }
        .tint(hearth.ember)
        .task { await loadUsages() }
        .task(id: saved.map(\.id)) {
            let ids = Set(saved.map(\.bookStableId)).subtracting(titles.keys)
            guard !ids.isEmpty else { return }
            for (id, item) in await session.bookStore.booksByStableIds(ids) { titles[id] = item.title }
        }
    }

    private var newEntry: VocabEntry {
        VocabEntry(bookStableId: book.stableId, word: term, sentence: "", sourceLanguage: book.language)
    }

    private var summary: some View {
        Section {
            WordListeningControls(
                word: term,
                sentence: saved.first { $0.bookStableId == book.stableId }?.sentence ?? "",
                language: book.language
            )
            if let index = bookIndex, let word = bookWord {
                LabeledContent("Rank in this book", value: (index + 1).formatted())
                LabeledContent("Uses in this book", value: word.count.formatted())
                LabeledContent("Per 10,000 words", value: rate(InsightWordCatalog.perTenThousand(word.count, of: corpus.total)))
                if corpus.otherCount > 0 {
                    LabeledContent("Per 10,000 elsewhere", value: rate(InsightWordCatalog.perTenThousand(word.elsewhere, of: corpus.otherCount)))
                }
                if let lift = InsightWordCatalog.lift(word, corpus: corpus) {
                    LabeledContent("Lift", value: lift.formatted(.number.precision(.fractionLength(1))) + "×")
                        .accessibilityHint("How much more often this book uses the word than your other analyzed books")
                }
            } else {
                Text("Not used in this book.").foregroundStyle(hearth.textSecondary)
            }
            if let index = libraryIndex {
                LabeledContent("Library rank", value: (index + 1).formatted())
                LabeledContent("Library uses", value: libraryWords[index].count.formatted())
            }
            if let lexicon, lexicon.supported {
                let zipf = lexicon.zipf(term)
                LabeledContent("General use", value: InsightWordCatalog.rarity(zipf: zipf).label)
                if let zipf {
                    LabeledContent("Zipf frequency", value: zipf.formatted(.number.precision(.fractionLength(1))))
                }
            }
            Button { define = true } label: { Label("Definition", systemImage: "character.book.closed") }
            if savedHere {
                Label("Saved for study", systemImage: "checkmark.circle.fill").foregroundStyle(hearth.ember)
            } else {
                Button { onSave(newEntry) } label: { Label("Save for study", systemImage: "text.book.closed") }
            }
        }
    }

    @ViewBuilder private var frequencyChart: some View {
        let library = libraryChart && !libraryWords.isEmpty
        let ranked = library ? libraryWords : words
        let rank = (library ? libraryIndex : bookIndex).map { $0 + 1 }
        if ranked.count > 1 {
            Section {
                if !libraryWords.isEmpty {
                    Picker("Frequency scope", selection: $libraryChart) {
                        Text("This book").tag(false)
                        Text("Analyzed library").tag(true)
                    }.pickerStyle(.segmented)
                }
                Chart {
                    ForEach(InsightWordCatalog.curve(ranked, including: rank)) { point in
                        LineMark(x: .value("Rank", point.id), y: .value("Uses", point.words))
                            .foregroundStyle(hearth.textSecondary)
                    }
                    if let rank {
                        PointMark(x: .value("Rank", rank), y: .value("Uses", ranked[rank - 1].count))
                            .foregroundStyle(hearth.ember).symbolSize(110)
                            .accessibilityLabel("\(term), rank \(rank)")
                    }
                    if let probed = probed(ranked) {
                        RuleMark(x: .value("Rank", probed.rank)).foregroundStyle(hearth.ember.opacity(0.4))
                    }
                }
                .chartXScale(type: .log).chartYScale(type: .log)
                .chartXSelection(value: $probe)
                .frame(height: 170)
                Group {
                    if let probed = probed(ranked) {
                        Text("Rank \(probed.rank.formatted()) · \(probed.word.term) · \(probed.word.count.formatted()) uses")
                    } else {
                        Text("Drag across the chart to compare nearby ranks.")
                    }
                }
                .font(.footnote).foregroundStyle(hearth.textSecondary)
            } header: {
                Text("Frequency")
            }
        }
    }

    private func probed(_ ranked: [InsightWord]) -> (rank: Int, word: InsightWord)? {
        guard let probe else { return nil }
        let rank = min(max(1, probe), ranked.count)
        return (rank, ranked[rank - 1])
    }

    @ViewBuilder private var variants: some View {
        if !forms.isEmpty || !(bookWord?.forms.isEmpty ?? true) {
            Section(forms.isEmpty ? "Forms" : "Forms across analyzed books") {
                if forms.isEmpty, let bookWord {
                    Text(bookWord.forms.joined(separator: ", "))
                } else {
                    ForEach(forms) { item in
                        LabeledContent(item.id, value: item.count.formatted())
                    }
                }
            }
        }
    }

    private var orderedRows: [Usage] {
        rows.sorted { a, b in
            switch order {
            case .title: return a.title.localizedStandardCompare(b.title) == .orderedAscending
            case .frequency: return a.rate > b.rate
            case .count: return a.count > b.count
            case .lift: return (a.lift ?? .infinity) > (b.lift ?? .infinity)
            }
        }
    }

    private var usages: some View {
        Section("Uses by book") {
            if loading { ProgressView() }
            if rows.count > 1 {
                Picker("Sort by", selection: $order) {
                    ForEach(Order.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }
            }
            ForEach(orderedRows) { row in
                VStack(alignment: .leading, spacing: 4) {
                    Text(row.title).font(.headline)
                    Text("\(row.count.formatted()) uses · \(rate(row.rate)) per 10,000 · Rank \(row.rank.formatted())")
                        .font(.subheadline).foregroundStyle(hearth.textSecondary)
                    if let lift = row.lift { Text("Lift \(rate(lift))×").font(.caption) }
                    if row.distinctive { Label("Distinctive", systemImage: "star.fill").font(.caption) }
                }
            }
            if !loading && rows.isEmpty { Text("No analyzed book uses this word.").foregroundStyle(hearth.textSecondary) }
        }
    }

    @ViewBuilder private var vocabulary: some View {
        if !saved.isEmpty {
            Section("Your vocabulary") {
                Button("Practice this word") { practice = true }
                ForEach(saved) { entry in
                    LabeledContent(entry.bookStableId == book.stableId ? book.title : titles[entry.bookStableId] ?? "Another book",
                                   value: progress(entry))
                }
            }
        }
    }

    private func progress(_ entry: VocabEntry) -> String {
        if entry.isMastered { return "Learned" }
        if entry.isNew { return "New" }
        return entry.isDue ? "Due for review" : "Box \(entry.studyBox)"
    }

    private func rate(_ value: Double) -> String {
        value.formatted(.number.precision(.fractionLength(value < 10 ? 1 : 0)))
    }

    private func loadUsages() async {
        let service = session.bookAnalysis
        let library = await session.bookStore.booksByStableIds(Set(books.map(\.id)))
        let libraryCount = libraryIndex.map { libraryWords[$0].count } ?? bookWord?.count ?? 0
        let total = books.reduce(0) { $0 + $1.words }
        var merged: [String: Int] = [:]
        for entry in books {
            guard !Task.isCancelled, !session.isRetired else { return }
            guard let item = library[entry.id], let url = session.downloads.existingReaderAsset(for: item),
                  let analysis = await service.cachedAnalysis(bookKey: entry.id, epubURL: url, languageHint: item.language),
                  let index = analysis.lemmas.firstIndex(where: { $0.lemma == term }) else { continue }
            let lemma = analysis.lemmas[index]
            for form in lemma.forms { merged[form.form, default: 0] += form.count }
            let distinctive = lemma.count >= 3 && Double(lemma.count) * Double(total - entry.words)
                > 2 * Double(libraryCount - lemma.count) * Double(entry.words)
            let lift = libraryCount > lemma.count && entry.words > 0
                ? Double(lemma.count) * Double(total - entry.words) / (Double(libraryCount - lemma.count) * Double(entry.words))
                : nil
            rows.append(Usage(id: entry.id, title: entry.title, count: lemma.count, rank: index + 1,
                              rate: InsightWordCatalog.perTenThousand(lemma.count, of: entry.words), distinctive: distinctive, lift: lift))
        }
        forms = merged.map { Form(id: $0.key, count: $0.value) }.sorted { $0.count == $1.count ? $0.id < $1.id : $0.count > $1.count }
        loading = false
    }
}
#endif
