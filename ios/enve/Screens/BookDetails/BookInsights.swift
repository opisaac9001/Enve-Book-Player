#if os(iOS)
import Charts
import SwiftUI

struct BookInsightsLink: View {
    let book: Book
    let file: URL
    let session: ProfileSession
    @Environment(\.hearth) private var hearth
    @State private var presented = false

    var body: some View {
        Button { presented = true } label: {
            HStack(spacing: 14) {
                Image(systemName: "chart.bar.xaxis").foregroundStyle(hearth.ember).font(.title2)
                VStack(alignment: .leading, spacing: 4) {
                    Text("Book insights").font(.hearthDisplay(21, weight: .semibold))
                    Text("Reading time, chapters and vocabulary").font(.subheadline).foregroundStyle(hearth.textSecondary)
                }
                Spacer()
                Image(systemName: "chevron.right").foregroundStyle(hearth.textSecondary)
            }
            .foregroundStyle(hearth.text).padding(16)
            .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 18))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("book-insights")
        .sheet(isPresented: $presented) {
            BookInsights(book: book, file: file, session: session).enveEnvironment(session: session)
        }
    }
}

private struct BookInsights: View {
    let book: Book
    let file: URL
    let session: ProfileSession
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var report: InsightReport?
    @State private var failed = false
    @State private var retry = 0
    @State private var pace = 250
    @State private var expanded = false
    @State private var libraryCurve = false
    @State private var byLength = false
    private enum Grouping { case books, authors, decades }
    @State private var grouping = Grouping.books
    @State private var analyzingDownloads = false
    @State private var progress = ""
    @State private var showClear = false

    var body: some View {
        NavigationStack {
            Group {
                if let report {
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 24) {
                            Text(book.title).font(.hearthDisplay(30, weight: .semibold))
                            overview(report)
                            NavigationLink {
                                InsightWords(words: report.words, libraryWords: report.libraryWords, books: report.books, book: book, session: session,
                                             otherCount: report.otherWords, total: report.current.words, languageCode: report.analysis.languageCode)
                            } label: {
                                Label("Explore vocabulary", systemImage: "text.magnifyingglass")
                                    .frame(maxWidth: .infinity).padding(.vertical, 6)
                            }
                            .buttonStyle(.borderedProminent)
                            NavigationLink {
                                ChapterPlanner(book: book, analysis: report.analysis, session: session, pace: pace)
                            } label: {
                                Label("Plan a reading session", systemImage: "clock.badge.checkmark")
                            }
                            .accessibilityIdentifier("insights-chapter-planner")
                            chapters(report)
                            distribution(report)
                            comparison(report)
                            libraryControls
                        }.padding(20)
                    }
                } else if failed {
                    ContentUnavailableView {
                        Label("Couldn’t analyze this EPUB", systemImage: "book.closed")
                    } description: {
                        Text("Check that the book is downloaded and contains readable text.")
                    } actions: {
                        Button("Try again") { retry += 1 }
                    }
                } else {
                    if let fraction = session.bookAnalysis.progressByBookKey[book.stableId] {
                        ProgressView("Analyzing on this device…", value: fraction).padding(32)
                    } else {
                        ProgressView("Preparing insights…")
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(hearth.bg).foregroundStyle(hearth.text)
            .navigationTitle("Book insights").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .tint(hearth.ember)
        .task(id: analyzingDownloads) {
            if analyzingDownloads { await analyzeDownloads() }
        }
        .task(id: retry) {
            failed = false
            let stats = await session.listeningStats.currentSnapshot()
            if let ppm = stats.averageReadingProgressPerMinute, (50...900).contains(ppm * 250) {
                pace = Int((ppm * 250).rounded())
            }
            do {
                let result = try await InsightReport.load(book: book, file: file, session: session)
                guard !Task.isCancelled, !session.isRetired else { return }
                report = result
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }

    private var libraryControls: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button(analyzingDownloads ? "Stop analysis" : "Analyze downloaded EPUBs") {
                analyzingDownloads.toggle()
                if !analyzingDownloads { progress = "Analysis stopped"; retry += 1 }
            }.buttonStyle(.bordered)
            if analyzingDownloads { ProgressView() }
            if !progress.isEmpty { Text(progress).font(.footnote) }
            Text("Enve stores word counts and statistics on this device. Close this sheet to stop analysis.")
                .foregroundStyle(hearth.textSecondary).font(.footnote)
            if !analyzingDownloads {
                Button("Clear saved analyses", role: .destructive) { showClear = true }
                    .confirmationDialog("Clear analysis for all books in this profile?", isPresented: $showClear) {
                        Button("Clear analyses", role: .destructive) {
                            Task {
                                await session.bookAnalysis.removeAll()
                                session.defaults.removeObject(forKey: InsightReport.indexKey)
                                dismiss()
                            }
                        }
                    }
            }
        }
    }

    private func analyzeDownloads() async {
        progress = "Finding downloaded books…"
        let downloads = await session.engine.library.downloadedEbooks(limit: Int.max)
        let service = session.bookAnalysis
        var analyzed = 0
        var failedCount = 0
        for (index, candidate) in downloads.enumerated() {
            guard !Task.isCancelled, !session.isRetired else { return }
            guard let url = session.downloads.existingReaderAsset(for: candidate),
                url.isFileURL, url.pathExtension.lowercased() == "epub" else { continue }
            progress = "Checking download \(index + 1) of \(downloads.count) · \(candidate.title)"
            do {
                _ = try await service.analysis(bookKey: candidate.stableId, epubURL: url, languageHint: candidate.language)
                guard !Task.isCancelled, !session.isRetired else { return }
                var ids = session.defaults.stringArray(forKey: InsightReport.indexKey) ?? []
                if !ids.contains(candidate.stableId) {
                    ids.append(candidate.stableId)
                    session.defaults.set(ids, forKey: InsightReport.indexKey)
                }
                analyzed += 1
            } catch is CancellationError { return }
            catch { failedCount += 1 }
        }
        guard !Task.isCancelled, !session.isRetired else { return }
        progress = "\(analyzed) analyzed · \(failedCount) failed"
        analyzingDownloads = false
        retry += 1
    }

    private func overview(_ report: InsightReport) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(adjustedDuration(report)).font(.hearthDisplay(34, weight: .semibold)).foregroundStyle(hearth.ember)
            Stepper("Estimated at \(pace) words/min", value: $pace, in: 50...900, step: 10)
                .font(.subheadline)
            Divider()
            LabeledContent("Words", value: report.current.words.formatted())
            LabeledContent(report.lemmatized ? "Unique base words" : "Unique words", value: report.words.count.formatted())
            LabeledContent("Sections", value: report.sections.count.formatted())
            LabeledContent("Sentences", value: report.sentences.formatted())
            LabeledContent("Estimated difficulty", value: "\(Int(report.analysis.difficultyScore.rounded())) / 100")
            LabeledContent("Quoted dialogue", value: report.analysis.dialogueShare.formatted(.percent.precision(.fractionLength(1))))
            if let share = report.analysis.rareShare, let unknown = report.analysis.unknownShare {
                LabeledContent("Rare content words", value: share.formatted(.percent.precision(.fractionLength(1))))
                Text("Includes \(unknown.formatted(.percent.precision(.fractionLength(1)))) missing from the reference list. Names and unusual spellings can raise this number.")
                    .font(.footnote).foregroundStyle(hearth.textSecondary)
            }
            if let diversity = report.current.diversity {
                LabeledContent("Vocabulary diversity", value: diversity.formatted(.percent.precision(.fractionLength(1))))
                Text("Average share of different words across overlapping passages of 500 words.")
                    .font(.footnote).foregroundStyle(hearth.textSecondary)
            }
        }
        .padding(18).background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 20))
    }

    private func adjustedDuration(_ report: InsightReport) -> String {
        duration(zip(report.analysis.chapters, report.analysis.guides).reduce(0.0) {
            $0 + ChapterReadingGuide.minutes(words: $1.0.wordCount, pace: pace, difficulty: $1.1.difficulty)
        })
    }

    private func duration(_ estimate: Double) -> String {
        let minutes = max(1, Int(estimate.rounded(.up)))
        return minutes < 60 ? "\(minutes) min" : "\(minutes / 60) hr \(minutes % 60) min"
    }

    private func chapters(_ report: InsightReport) -> some View {
        let longest = report.sections.map(\.words).max() ?? 1
        return VStack(alignment: .leading, spacing: 14) {
            Text("Reading time by section").font(.hearthDisplay(23, weight: .semibold))
            ForEach(report.sections.prefix(expanded ? report.sections.count : 6)) { item in
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text(item.title).lineLimit(2)
                        Spacer()
                        Text(duration(ChapterReadingGuide.minutes(words: item.words, pace: pace, difficulty: report.analysis.guides[item.id].difficulty))).monospacedDigit().fixedSize()
                    }
                    ProgressView(value: Double(item.words), total: Double(max(1, longest)))
                        .accessibilityValue("\(item.words) words")
                }
            }
            if report.sections.count > 6 {
                Button(expanded ? "Show fewer" : "All \(report.sections.count) sections") { expanded.toggle() }
            }
        }
    }

    private func distribution(_ report: InsightReport) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if report.diversitySamples.count > 1 {
                Text("Vocabulary through the book").font(.hearthDisplay(23, weight: .semibold))
                Chart(Array(report.diversitySamples.indices), id: \.self) { index in
                    LineMark(x: .value("Book position", Double(index) / Double(report.diversitySamples.count - 1)),
                             y: .value("Diversity", report.diversitySamples[index]))
                        .foregroundStyle(hearth.ember)
                }
                .chartXAxis { AxisMarks(format: FloatingPointFormatStyle<Double>.Percent()) }
                .chartYAxis { AxisMarks(format: FloatingPointFormatStyle<Double>.Percent()) }
                .frame(height: 150)
            }
            Text("Sentence length").font(.hearthDisplay(23, weight: .semibold))
            Text("Average \(report.histogram.meanWords.formatted(.number.precision(.fractionLength(1)))) words · Median \(report.histogram.medianWords) · Longest \(report.histogram.maxWords)")
                .font(.subheadline)
            Chart(report.lengths) { bin in
                BarMark(x: .value("Words", bin.title), y: .value("Sentences", bin.words))
                    .foregroundStyle(hearth.ember)
            }.frame(height: 155)
            Text("Words per sentence").font(.caption).foregroundStyle(hearth.textSecondary)
            Text("Word frequency").font(.hearthDisplay(23, weight: .semibold))
            if !report.libraryRanks.isEmpty {
                Picker("Frequency scope", selection: $libraryCurve) {
                    Text("This book").tag(false)
                    Text("Analyzed library").tag(true)
                }.pickerStyle(.segmented)
            }
            Chart(libraryCurve ? report.libraryRanks : report.ranks) { point in
                LineMark(x: .value("Rank", point.id), y: .value("Uses", point.words))
                    .foregroundStyle(hearth.ember)
            }.chartXScale(type: .log).chartYScale(type: .log).frame(height: 155)
            Text("Each word’s rank and number of uses, on logarithmic scales.")
                .font(.footnote).foregroundStyle(hearth.textSecondary)
        }
    }

    private func comparison(_ report: InsightReport) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Compare writing").font(.hearthDisplay(23, weight: .semibold))
            if report.books.count < 2 {
                Text("Open insights for another EPUB in this language to compare the two.")
                    .foregroundStyle(hearth.textSecondary)
            } else {
                Picker("Compare", selection: $grouping) {
                    Text("Books").tag(Grouping.books)
                    if !report.authors.isEmpty { Text("Authors").tag(Grouping.authors) }
                    if !report.decades.isEmpty { Text("Decades").tag(Grouping.decades) }
                }.pickerStyle(.segmented)
                Picker("Rank by", selection: $byLength) {
                    Text("Vocabulary diversity").tag(false)
                    Text("Word count").tag(true)
                }.pickerStyle(.menu)
                Text("Analyzed books in this language. Group averages are weighted by word count. Decades use publication years.")
                    .font(.footnote).foregroundStyle(hearth.textSecondary)
                let rows: [InsightReport.Entry] = switch grouping {
                case .books: report.books
                case .authors: report.authors
                case .decades: report.decades
                }
                ForEach(byLength ? rows.sorted { $0.words > $1.words } : rows) { entry in
                    VStack(alignment: .leading) {
                        Text(entry.title).font(.headline)
                        if let author = entry.author { Text(author).font(.subheadline) }
                        if grouping != .books {
                            Text(entry.bookCount == 1 ? "1 book" : "\(entry.bookCount) books").font(.caption)
                        }
                        Text("\(entry.words.formatted()) words · \(entry.diversity.map { $0.formatted(.percent.precision(.fractionLength(1))) } ?? "—") diversity")
                            .foregroundStyle(hearth.textSecondary).font(.subheadline)
                    }
                }
            }
        }
    }
}
#endif
