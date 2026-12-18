#if os(iOS)
import SwiftUI

nonisolated struct ReadingPlan: Equatable {
    let start: Int
    let end: Int?
    let minutes: Int
    let nextBreak: Int

    init(estimates: [Double], progress: Double, budget: Int, wordCounts: [Int]? = nil) {
        let lengths = wordCounts?.map(Double.init) ?? estimates
        var unreadOffset = lengths.reduce(0, +) * min(1, max(0, progress))
        var elapsed = 0.0
        for (length, estimate) in zip(lengths, estimates) where unreadOffset > 0 && length > 0 {
            elapsed += min(1, unreadOffset / length) * estimate
            unreadOffset -= length
        }
        var before = 0.0, used = 0.0
        var first: Int?, last: Int?, remaining = 0
        for (index, estimate) in estimates.enumerated() {
            before += estimate
            guard before > elapsed else { continue }
            if first == nil {
                first = index
                remaining = Int(ceil(before - elapsed))
            }
            guard before - elapsed <= Double(budget) else { break }
            last = index
            used = before - elapsed
        }
        start = first ?? estimates.count
        end = last
        minutes = Int(ceil(used))
        nextBreak = remaining
    }
}

struct ChapterPlanner: View {
    let book: Book
    let analysis: BookAnalysis
    let session: ProfileSession
    let pace: Int
    @State private var budget = 20
    @State private var revealTitles = false
    @State private var saved: [String: VocabEntry] = [:]
    @State private var practice: [VocabEntry] = []
    @State private var showingPractice = false
    @State private var chosen: Term?
    @Environment(\.hearth) private var hearth

    private struct Term: Identifiable {
        let id: String
        let chapter: Int
    }

    var body: some View {
        let estimates = zip(analysis.chapters, analysis.guides).map {
            ChapterReadingGuide.minutes(words: $0.wordCount, pace: pace, difficulty: $1.difficulty)
        }
        let plan = ReadingPlan(estimates: estimates, progress: book.canonicalEbookProgress, budget: budget, wordCounts: analysis.chapters.map(\.wordCount))
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 16) {
                Stepper("I have \(budget) min", value: $budget, in: 5...180, step: 5)
                    .font(.headline)
                Group {
                    if let end = plan.end {
                        Text("Stop after section \(end + 1) · about \(plan.minutes) min")
                    } else if plan.start == estimates.count {
                        Text("You’ve reached the end.")
                    } else {
                        Text("The next section break is about \(plan.nextBreak) min away.")
                    }
                }
                .font(.hearthDisplay(25, weight: .semibold)).foregroundStyle(hearth.ember)
                Text("Estimated from your book progress and \(pace) words per minute. Sentence length and unusual words can shift section times by up to 20%.")
                    .font(.footnote).foregroundStyle(hearth.textSecondary)
                Toggle("Show section titles", isOn: $revealTitles)
                Text("Open a section to preview vocabulary. Names are filtered when possible. Words may still hint at the story.")
                    .font(.footnote).foregroundStyle(hearth.textSecondary)
                ForEach(analysis.chapters) { chapter in
                    let guide = analysis.guides[chapter.index]
                    DisclosureGroup {
                        let cards = guide.terms.compactMap { saved[$0.lowercased()] }
                        let terms = guide.terms.filter { saved[$0.lowercased()] == nil }.prefix(12)
                        if !cards.isEmpty {
                            Button("Practice saved words (\(cards.count))") {
                                practice = cards
                                showingPractice = true
                            }
                        }
                        if terms.isEmpty {
                            Text("No new study words in this section.").font(.footnote)
                        }
                        ForEach(terms, id: \.self) { term in
                            Button {
                                chosen = Term(id: term, chapter: chapter.index)
                            } label: {
                                HStack { Text(term); Spacer(); Image(systemName: "book") }
                                    .padding(.vertical, 6).contentShape(Rectangle())
                            }
                        }
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(revealTitles ? chapter.title : "Section \(chapter.index + 1)").font(.headline)
                            Text("\(Int(ceil(estimates[chapter.index]))) min · \(chapter.wordCount.formatted()) words")
                                .font(.subheadline).foregroundStyle(hearth.textSecondary)
                            if chapter.index == plan.start { Text("Estimated current section").font(.caption).foregroundStyle(hearth.ember) }
                        }
                    }
                    Divider()
                }
                Text("How estimates work").font(.headline)
                Text("Difficulty combines sentence length, the share of rare words and vocabulary diversity when available. It is a reading aid, not a grade level. Quoted text estimates dialogue. Rare words score 4 or less on the Zipf scale, or are missing from the reference list.")
                    .font(.footnote).foregroundStyle(hearth.textSecondary)
                NavigationLink("Frequency data and credits") {
                    ScrollView { Text(credits).font(.footnote).padding(20).textSelection(.enabled) }
                        .navigationTitle("Frequency data")
                }
            }.padding(20)
        }
        .background(hearth.bg).foregroundStyle(hearth.text)
        .navigationTitle("Reading plan").navigationBarTitleDisplayMode(.inline)
        .task { await reloadWords() }
        .fullScreenCover(isPresented: $showingPractice, onDismiss: { Task { await reloadWords() } }) {
            VocabStudyScreen(entries: practice, booksById: [book.stableId: book], vocabulary: session.engine.vocabulary)
                .enveEnvironment()
        }
        .sheet(item: $chosen) { term in
            ReaderDefineSheet(term: term.id, vocabEntry: VocabEntry(bookStableId: book.stableId, word: term.id,
                sentence: "", chapterTitle: revealTitles ? analysis.chapters[term.chapter].title : nil,
                sourceLanguage: analysis.languageCode), initiallySaved: saved[term.id.lowercased()] != nil, offlineOnly: true) { entry in
                guard saved[term.id.lowercased()] == nil else { return }
                saved[term.id.lowercased()] = entry
                Task { await session.engine.vocabulary.save(entry) }
            }
        }
    }

    private func reloadWords() async {
        let entries = await session.bookStore.vocabEntries(forBookStableId: book.stableId)
        saved = Dictionary(entries.map { ($0.word.lowercased(), $0) }, uniquingKeysWith: { first, _ in first })
    }

    private var credits: String {
        guard let url = Bundle.main.url(forResource: "ReadingFrequencyCredits", withExtension: "txt"),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return "wordfreq 3.1.1 · Robyn Speer · CC BY-SA 4.0" }
        return text
    }
}
#endif
