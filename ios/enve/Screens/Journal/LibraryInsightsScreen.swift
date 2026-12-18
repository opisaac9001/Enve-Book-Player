#if os(iOS)
import Charts
import SwiftUI

struct LibraryInsightsScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset
    @State private var model: LibraryInsightsModel

    init(session: ProfileSession) {
        _model = State(initialValue: LibraryInsightsModel(session: session))
    }

    var body: some View {
        let books = model.languageBooks
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 24) {
                JournalScreenHeader(overline: "Patterns across your shelves", title: "Library insights")
                if !model.loaded {
                    JournalLoadingNote(text: "Gathering analyzed books…")
                } else if model.downloadedCount == 0 {
                    ContentUnavailableView(
                        "No downloaded EPUBs",
                        systemImage: "books.vertical",
                        description: Text("Download EPUBs to compare their writing on this device.")
                    )
                } else {
                    if model.languages.count > 1 {
                        Picker("Language", selection: $model.languageKey) {
                            ForEach(model.languages) { language in
                                Text("\(language.name) (\(language.bookCount))").tag(language.id)
                            }
                        }
                        .pickerStyle(.menu)
                        .accessibilityIdentifier("library-insights-language")
                    }
                    LibraryInsightsAnalysisCard(model: model)
                    if books.isEmpty {
                        Text("Analyze your downloaded EPUBs to see rankings, author fingerprints and recommendations.")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.textSecondary)
                    } else {
                        LibraryInsightsOverviewCard(books: books)
                        LibraryInsightsRankingCard(model: model, books: books)
                        LibraryInsightsRecommendationCard(model: model, books: books)
                        LibraryInsightsSeriesCard(model: model, books: books)
                        LibraryInsightsFingerprintCard(model: model, books: books)
                    }
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .hearthBackBar()
        .toolbarBackground(.hidden, for: .navigationBar)
        .tint(hearth.ember)
        .refreshable {
            if !model.isRunning { await model.load() }
        }
        .task {
            if !model.loaded { await model.load() }
        }
    }
}

private struct LibraryInsightsAnalysisCard: View {
    let model: LibraryInsightsModel
    @Environment(\.hearth) private var hearth
    @State private var confirmReanalyze = false
    @State private var confirmClear = false

    var body: some View {
        let stale = model.staleIDs.count
        let newCount = model.pending.count - stale
        JournalCard("On-device analysis") {
            Text("\(model.books.count) of \(model.downloadedCount) downloaded EPUBs analyzed")
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
            if newCount > 0 || stale > 0 {
                Text("\(newCount) new · \(stale) changed since their last analysis")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            if model.isRunning {
                LibraryInsightsRunStatus(model: model)
                Button("Stop analysis", role: .cancel) { model.cancel() }
                    .buttonStyle(.bordered)
            } else {
                ViewThatFits {
                    HStack { actions }
                    VStack(alignment: .leading) { actions }
                }
            }
            if !model.failures.isEmpty {
                Divider()
                ForEach(model.failures) { failure in
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(failure.candidate.book.title)
                                .font(.hearthUI(14, weight: .medium))
                                .foregroundStyle(hearth.text)
                                .lineLimit(1)
                            Text(failure.message)
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                        }
                        Spacer()
                        Button("Retry") { model.retry(failure) }
                            .disabled(model.isRunning)
                            .accessibilityLabel("Retry \(failure.candidate.book.title)")
                    }
                }
            }
            Divider()
            LabeledContent("Saved analyses", value: ByteCountFormatter.string(fromByteCount: model.storageBytes, countStyle: .file))
                .font(.hearthUI(14))
                .foregroundStyle(hearth.text)
            Button("Clear saved analyses", role: .destructive) { confirmClear = true }
                .disabled(model.storageBytes == 0 && model.books.isEmpty)
            Text("Analysis runs on this device when you request it here or open a book’s insights.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .alert("Re-analyze every downloaded EPUB?", isPresented: $confirmReanalyze) {
            Button("Cancel", role: .cancel) {}
            Button("Re-analyze \(model.downloadedCount) books") { model.analyze(.all) }
        } message: {
            Text("Each saved result is discarded and rebuilt in turn. This can take a while on large libraries.")
        }
        .confirmationDialog("Clear analysis for every book in this profile?", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("Cancel", role: .cancel) {}
            Button("Clear analyses", role: .destructive) {
                Task { await model.clearAll() }
            }
        } message: {
            Text("Insights stay empty until books are analyzed again.")
        }
    }

    @ViewBuilder private var actions: some View {
        Button("Analyze new & changed") { model.analyze(.newAndChanged) }
            .buttonStyle(.borderedProminent)
            .disabled(model.pending.isEmpty && model.failures.isEmpty)
        Button("Re-analyze all") { confirmReanalyze = true }
            .buttonStyle(.bordered)
    }
}

/// Separate view so per-book progress ticks don't re-render the whole dashboard.
private struct LibraryInsightsRunStatus: View {
    let model: LibraryInsightsModel
    @Environment(\.hearth) private var hearth

    var body: some View {
        if let progress = model.progress {
            VStack(alignment: .leading, spacing: 6) {
                Text("Analyzing \(progress.completed + 1) of \(progress.total)")
                    .font(.hearthUI(14, weight: .medium))
                    .foregroundStyle(hearth.text)
                Text(progress.title)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(1)
                ProgressView(value: Double(progress.completed) + (model.currentBookFraction() ?? 0), total: Double(progress.total))
            }
        }
    }
}

private struct LibraryInsightsOverviewCard: View {
    let books: [LibraryInsightsBook]
    @Environment(\.hearth) private var hearth

    var body: some View {
        let words = books.reduce(0) { $0 + $1.words }
        let ranked = books.sorted { $0.difficulty < $1.difficulty }
        JournalCard("Library summary") {
            LazyVGrid(columns: [GridItem(.flexible(), alignment: .leading), GridItem(.flexible(), alignment: .leading)], spacing: 16) {
                tile(books.count.formatted(), books.count == 1 ? "Book" : "Books", "books.vertical")
                tile(words.formatted(), "Words", "number")
                ForEach(LibraryInsightsSummary.fingerprintMetrics) { metric in
                    if let value = metric.aggregate(books) {
                        tile(metric.format(value), metric.title, metric.symbol)
                    }
                }
            }
            if let easiest = ranked.first, let hardest = ranked.last, ranked.count > 1 {
                Divider()
                LabeledContent("Most approachable", value: easiest.title)
                LabeledContent("Most demanding", value: hardest.title)
            }
        }
        .font(.hearthUI(14))
        .foregroundStyle(hearth.text)
    }

    private func tile(_ value: String, _ label: String, _ symbol: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(value)
                .font(.hearthDisplay(22, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            Label(label, systemImage: symbol)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .accessibilityElement(children: .combine)
    }
}

private struct LibraryInsightsRankingCard: View {
    let model: LibraryInsightsModel
    let books: [LibraryInsightsBook]
    @Environment(\.hearth) private var hearth
    @State private var grouping = LibraryInsightsGrouping.books
    @State private var metric = LibraryInsightsMetric.difficulty
    @State private var ascending = false

    var body: some View {
        let rows = LibraryInsightsSummary.ranking(books, grouping: grouping, metric: metric, ascending: ascending)
        JournalCard("Compare and rank") {
            Picker("Group", selection: $grouping) {
                ForEach(LibraryInsightsGrouping.allCases) { Text($0.title).tag($0) }
            }
            .pickerStyle(.segmented)
            HStack {
                LibraryInsightsMetricPicker(metric: $metric)
                Spacer()
                Button {
                    ascending.toggle()
                } label: {
                    Image(systemName: ascending ? "arrow.up" : "arrow.down")
                }
                .accessibilityLabel(ascending ? "Lowest first" : "Highest first")
            }
            if rows.isEmpty {
                Text("No analyzed books have this information yet.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            } else {
                let top = Array(rows.prefix(8))
                Chart(top) { row in
                    BarMark(x: .value(metric.title, row.value), y: .value("Name", row.title))
                        .foregroundStyle(hearth.ember)
                }
                .frame(height: CGFloat(top.count) * 30 + 24)
                .accessibilityHidden(true)
                ForEach(Array(rows.prefix(5).enumerated()), id: \.element.id) { index, row in
                    LibraryInsightsRowLink(model: model, row: row, rank: index + 1, metric: metric)
                }
                if rows.count > 5 {
                    NavigationLink("All \(rows.count) \(grouping.title.lowercased())") {
                        LibraryInsightsListScreen(title: "\(grouping.title) by \(metric.title.lowercased())", model: model, rows: rows, metric: metric)
                    }
                }
                if grouping != .books {
                    Text(metric == .wordCount
                        ? "Groups show the average book length."
                        : "Group values combine their books, weighted by length.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
            }
        }
    }
}

private struct LibraryInsightsMetricPicker: View {
    @Binding var metric: LibraryInsightsMetric

    var body: some View {
        Picker("Measure", selection: $metric) {
            ForEach(LibraryInsightsMetric.allCases) { Label($0.title, systemImage: $0.symbol).tag($0) }
        }
        .pickerStyle(.menu)
    }
}

private struct LibraryInsightsRowLink: View {
    let model: LibraryInsightsModel
    let row: LibraryInsightsRow
    let rank: Int?
    let metric: LibraryInsightsMetric
    @Environment(\.hearth) private var hearth

    var body: some View {
        if row.bookIDs == [row.id], let book = model.catalogBook(row.id) {
            NavigationLink { BookDetailScreen(book: book) } label: { label }
                .buttonStyle(.plain)
        } else {
            NavigationLink {
                let members = model.books.filter { row.bookIDs.contains($0.id) }
                LibraryInsightsListScreen(
                    title: row.title,
                    model: model,
                    rows: LibraryInsightsSummary.ranking(members, grouping: .books, metric: metric),
                    metric: metric
                )
            } label: { label }
                .buttonStyle(.plain)
        }
    }

    private var label: some View {
        HStack(spacing: 12) {
            if let rank {
                Text("\(rank)")
                    .font(.hearthUI(13, weight: .semibold))
                    .foregroundStyle(hearth.textSecondary)
                    .monospacedDigit()
                    .frame(minWidth: 22, alignment: .trailing)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                if let subtitle = row.subtitle {
                    Text(subtitle)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(1)
                }
            }
            Spacer()
            Text(metric.format(row.value))
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .monospacedDigit()
            Image(systemName: "chevron.right")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

private struct LibraryInsightsListScreen: View {
    let title: String
    let model: LibraryInsightsModel
    let rows: [LibraryInsightsRow]
    let metric: LibraryInsightsMetric
    var numbered = true
    @Environment(\.mantelInset) private var mantelInset

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 16) {
                JournalScreenHeader(overline: metric.title, title: title)
                ForEach(Array(rows.enumerated()), id: \.element.id) { index, row in
                    LibraryInsightsRowLink(model: model, row: row, rank: numbered ? index + 1 : nil, metric: metric)
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .hearthBackBar()
        .toolbarBackground(.hidden, for: .navigationBar)
    }
}

private struct LibraryInsightsRecommendationCard: View {
    let model: LibraryInsightsModel
    let books: [LibraryInsightsBook]
    @Environment(\.hearth) private var hearth
    @State private var target = 50.0
    @State private var custom = false

    var body: some View {
        let finished = LibraryInsightsSummary.finishedDifficulty(books)
        let picks = LibraryInsightsSummary.recommendations(books, target: target, limit: 6)
        JournalCard("Up next at your level") {
            LabeledContent("Preferred difficulty", value: target.formatted(.number.precision(.fractionLength(0))))
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
            Slider(value: Binding(get: { target }, set: { value in
                target = value
                custom = true
                model.setPreferredDifficulty(value)
            }), in: 0...100, step: 1) {
                Text("Preferred difficulty")
            }
            if custom, let finished {
                Button("Match books I’ve finished (\(finished.formatted(.number.precision(.fractionLength(0)))))") {
                    model.setPreferredDifficulty(nil)
                    target = finished
                    custom = false
                }
                .font(.hearthCaption)
            } else if !custom {
                Text(finished == nil
                    ? "Set your preference, or finish an analyzed book to tune it automatically."
                    : "Matched to the books you’ve finished in this language.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            if picks.isEmpty {
                Text("You’ve finished every analyzed book in this language.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            } else {
                ForEach(picks) { book in
                    LibraryInsightsRowLink(
                        model: model,
                        row: LibraryInsightsRow(id: book.id, title: book.title, subtitle: book.author, bookIDs: [book.id], value: book.difficulty),
                        rank: nil,
                        metric: .difficulty
                    )
                }
            }
        }
        .task(id: model.languageKey) {
            let stored = model.preferredDifficulty()
            custom = stored != nil
            target = (stored ?? finished ?? 50).rounded()
        }
    }
}

private struct LibraryInsightsSeriesCard: View {
    private nonisolated struct Point: Identifiable {
        let id: String
        let order: Int
        let value: Double
    }

    let model: LibraryInsightsModel
    let books: [LibraryInsightsBook]
    @Environment(\.hearth) private var hearth
    @State private var metric = LibraryInsightsMetric.difficulty
    @State private var expanded = false

    var body: some View {
        let series = LibraryInsightsSummary.series(books)
        if !series.isEmpty {
            JournalCard("Series trends") {
                LibraryInsightsMetricPicker(metric: $metric)
                ForEach(series.prefix(expanded ? series.count : 3)) { item in
                    trend(item)
                }
                if series.count > 3 {
                    Button(expanded ? "Show fewer" : "All \(series.count) series") { expanded.toggle() }
                }
            }
        }
    }

    private func trend(_ series: LibraryInsightsSeries) -> some View {
        let points = series.books.enumerated().compactMap { index, book in
            metric.value(of: book).map { Point(id: book.id, order: index + 1, value: $0) }
        }
        return NavigationLink {
            LibraryInsightsListScreen(
                title: series.name,
                model: model,
                rows: series.books.compactMap { book in
                    metric.value(of: book).map {
                        LibraryInsightsRow(id: book.id, title: book.title, subtitle: book.year.map(String.init), bookIDs: [book.id], value: $0)
                    }
                },
                metric: metric,
                numbered: true
            )
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(series.name)
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                        .lineLimit(1)
                    Spacer()
                    if let first = points.first, let last = points.last {
                        Text("\(metric.format(first.value)) → \(metric.format(last.value))")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .monospacedDigit()
                    }
                }
                Chart(points) { point in
                    LineMark(x: .value("Reading order", point.order), y: .value(metric.title, point.value))
                        .foregroundStyle(hearth.ember)
                    PointMark(x: .value("Reading order", point.order), y: .value(metric.title, point.value))
                        .foregroundStyle(hearth.ember)
                }
                .chartXAxis { AxisMarks(values: .stride(by: 1)) }
                .chartXScale(domain: 1...max(2, series.books.count))
                .frame(height: 110)
                .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(series.name), \(series.books.count) books in reading order")
    }
}

private struct LibraryInsightsFingerprintCard: View {
    let model: LibraryInsightsModel
    let books: [LibraryInsightsBook]
    @Environment(\.hearth) private var hearth

    var body: some View {
        let prints = LibraryInsightsSummary.fingerprints(books)
        if !prints.isEmpty {
            JournalCard("Author fingerprints") {
                Text("Bars show where each author falls among analyzed books in this language.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                ForEach(prints.prefix(3)) { LibraryInsightsFingerprintView(model: model, fingerprint: $0) }
                if prints.count > 3 {
                    NavigationLink("All \(prints.count) authors") {
                        LibraryInsightsFingerprintList(model: model, prints: prints)
                    }
                }
            }
        }
    }
}

private struct LibraryInsightsFingerprintList: View {
    let model: LibraryInsightsModel
    let prints: [LibraryInsightsFingerprint]
    @Environment(\.mantelInset) private var mantelInset

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 20) {
                JournalScreenHeader(overline: "Library insights", title: "Author fingerprints")
                ForEach(prints) { print in
                    JournalCard { LibraryInsightsFingerprintView(model: model, fingerprint: print) }
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .hearthBackBar()
        .toolbarBackground(.hidden, for: .navigationBar)
    }
}

private struct LibraryInsightsFingerprintView: View {
    let model: LibraryInsightsModel
    let fingerprint: LibraryInsightsFingerprint
    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            LibraryInsightsRowLink(
                model: model,
                row: LibraryInsightsRow(
                    id: fingerprint.author,
                    title: fingerprint.author,
                    subtitle: "\(fingerprint.bookIDs.count == 1 ? "1 book" : "\(fingerprint.bookIDs.count) books") · \(fingerprint.words.formatted()) words",
                    bookIDs: fingerprint.bookIDs,
                    value: fingerprint.traits.first { $0.metric == .difficulty }?.value ?? 0
                ),
                rank: nil,
                metric: .difficulty
            )
            ForEach(fingerprint.traits) { trait in
                HStack(spacing: 10) {
                    Image(systemName: trait.metric.symbol)
                        .frame(width: 20)
                        .foregroundStyle(hearth.textSecondary)
                    Text(trait.metric.title)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    ProgressView(value: trait.percentile)
                        .frame(maxWidth: 90)
                    Text(trait.metric.format(trait.value))
                        .monospacedDigit()
                        .frame(minWidth: 70, alignment: .trailing)
                }
                .font(.hearthCaption)
                .foregroundStyle(hearth.text)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(trait.metric.title)
                .accessibilityValue("\(trait.metric.format(trait.value)), at or above \(trait.percentile.formatted(.percent.precision(.fractionLength(0)))) of books")
            }
        }
    }
}
#endif
