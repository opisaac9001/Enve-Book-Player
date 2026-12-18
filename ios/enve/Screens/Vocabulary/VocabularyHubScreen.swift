import Combine
import SwiftUI

struct VocabularyHubScreen: View {
    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    @State private var entries: [VocabEntry] = []
    @State private var booksById: [String: Book] = [:]
    @Environment(\.profileSession) private var profileSession
    @State private var prefs = UserPreferences.default
    @State private var query = ""
    @State private var stageFilter = VocabStageFilter.all
    @State private var languageFilter: String?
    @State private var studyLaunch: VocabStudyLaunch?
    @State private var pendingDeletion: VocabEntry?
    @State private var confirmingDeletion = false
    @State private var loaded = false
    @State private var practicedToday = 0

    private var isFiltering: Bool {
        stageFilter != .all || languageFilter != nil || !query.isEmpty
    }

    private var filteredEntries: [VocabEntry] {
        var result = entries
        if let languageFilter {
            result = result.filter { $0.sourceLanguage?.lowercased() == languageFilter }
        }
        if stageFilter != .all {
            result = result.filter { stageFilter.matches($0) }
        }
        if !query.isEmpty {
            let q = query.lowercased()
            result = result.filter {
                $0.word.lowercased().contains(q)
                    || $0.sentence.lowercased().contains(q)
                    || ($0.definitionSnapshot?.lowercased().contains(q) ?? false)
                    || ($0.userNote?.lowercased().contains(q) ?? false)
            }
        }
        return result
    }

    private var languages: [String] {
        Array(Set(entries.compactMap { $0.sourceLanguage?.lowercased() })).sorted()
    }

    private var grouped: [(key: String, book: Book?, entries: [VocabEntry])] {
        var byBook: [String: [VocabEntry]] = [:]
        for entry in filteredEntries {
            byBook[entry.bookStableId, default: []].append(entry)
        }
        return
            byBook
            .map { (key: $0.key, book: booksById[$0.key], entries: $0.value.sorted { $0.lookedUpAt > $1.lookedUpAt }) }
            .sorted { lhs, rhs in
                (lhs.entries.first?.lookedUpAt ?? .distantPast) > (rhs.entries.first?.lookedUpAt ?? .distantPast)
            }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 28) {
                header

                if !loaded {
                    HStack {
                        Spacer()
                        ProgressView()
                            .tint(hearth.ember)
                        Spacer()
                    }
                    .padding(.top, 60)
                } else if entries.isEmpty {
                    emptyState
                } else {
                    reviewHero
                    searchAndFilters

                    if filteredEntries.isEmpty {
                        noMatches
                    } else {
                        if isFiltering {
                            practiceFilteredRow
                        }
                        listHeader
                        ForEach(grouped, id: \.key) { group in
                            bookSection(book: group.book, entries: group.entries)
                        }
                    }
                }
            }
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
        .task { await vocabReload() }
        .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged)) { _ in
            Task { await vocabReload() }
        }
        .confirmationDialog(
            "Delete this word?",
            isPresented: $confirmingDeletion,
            titleVisibility: .visible,
            presenting: pendingDeletion
        ) { entry in
            Button("Delete “\(entry.word)”", role: .destructive) {
                Task { await vocabDelete(entry) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { entry in
            Text("“\(entry.word)” and its review history will be removed.")
        }
        .fullScreenCover(
            item: $studyLaunch,
            onDismiss: {
                Task { await vocabReload() }
            }
        ) { launch in
            VocabStudyScreen(
                mode: launch.mode,
                entries: launch.entries,
                booksById: booksById,
                vocabulary: engine.vocabulary
            )
            .enveEnvironment()
        }
    }

    private var header: some View {
        HStack(alignment: .top, spacing: 14) {
            VocabBackGlyph()
            VStack(alignment: .leading, spacing: 6) {
                Overline("Words you kept")
                Text("Vocabulary")
                    .font(.hearthScreenTitle)
                    .foregroundStyle(hearth.text)
                    .accessibilityAddTraits(.isHeader)
            }
            Spacer(minLength: 0)
            NavigationLink {
                VocabSettingsScreen()
            } label: {
                Image(systemName: "gearshape")
                    .font(.hearthUI(15, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .frame(width: 40, height: 40)
                    .background {
                        Circle()
                            .fill(hearth.bgElevated)
                            .overlay(Circle().strokeBorder(hearth.hairline, lineWidth: 1))
                    }
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Vocabulary settings")
        }
        .padding(.horizontal, 24)
    }

    private var reviewHero: some View {
        let plan = VocabStudyPlan(entries: entries, dailyNewLimit: prefs.studyDailyNewLimit)
        let sessionCount = plan.queue(shuffle: false).count
        let waiting = plan.due.count + plan.fresh.count

        return VStack(alignment: .leading, spacing: 12) {
            Overline("Daily review")

            if sessionCount > 0 {
                Text(sessionCount == 1 ? "One word is waiting." : "\(sessionCount) words this round")
                    .font(.hearthDisplay(26))
                    .foregroundStyle(hearth.text)
                Text(reviewBreakdown(plan: plan, sessionCount: sessionCount))
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textSecondary)
                    .accessibilityLabel(reviewBreakdown(plan: plan, sessionCount: sessionCount, spoken: true))
                if waiting > sessionCount {
                    Text("\(waiting - sessionCount) more after this round.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                EmberButton(title: "Begin review", systemImage: "rectangle.on.rectangle.angled") {
                    let queue = plan.queue(shuffle: prefs.studyShuffleQueue)
                    guard !queue.isEmpty else { return }
                    studyLaunch = VocabStudyLaunch(mode: .scheduled, entries: queue)
                }
                .padding(.top, 4)
            } else {
                Text("All caught up.")
                    .font(.hearthDisplay(26))
                    .foregroundStyle(hearth.text)
                Text(practicedToday > 0 || plan.reviewedToday > 0
                     ? "Nothing more is due today."
                     : "Nothing is due right now. New words join as you read.")
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textSecondary)
                QuietButton(title: "Practice freely", systemImage: "shuffle") {
                    beginPractice(entries)
                }
                .padding(.top, 4)
            }
            if practicedToday > 0 || plan.reviewedToday > 0 {
                Text("Today · \(plan.reviewedToday) reviewed · \(practicedToday) practice \(practicedToday == 1 ? "attempt" : "attempts")")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background { hubCard }
        .padding(.horizontal, 24)
    }

    private func reviewBreakdown(plan: VocabStudyPlan, sessionCount: Int, spoken: Bool = false) -> String {
        var parts: [String] = []
        let due = min(plan.due.count, sessionCount)
        if due > 0 { parts.append("\(due) due") }
        if sessionCount > due { parts.append("\(sessionCount - due) new") }
        let minutes = max(1, (sessionCount + 4) / 5)
        parts.append("about \(minutes) \(minutes == 1 ? "minute" : "minutes")")
        return parts.joined(separator: spoken ? ", " : " · ")
    }

    private var searchAndFilters: some View {
        VStack(alignment: .leading, spacing: 12) {
            searchField
            stageChips
            if languages.count > 1 {
                languageChips
            }
        }
    }

    private var searchField: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass")
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.textSecondary)
            TextField(
                "",
                text: $query,
                prompt: Text("Search words, meanings, notes…").font(.hearthDisplay(16, weight: .regular))
            )
            .font(.hearthUI(16))
            .foregroundStyle(hearth.text)
            .autocorrectionDisabled()
            if !query.isEmpty {
                Button {
                    query = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.hearthUI(15))
                        .foregroundStyle(hearth.textTertiary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("Clear search")
            }
        }
        .padding(.leading, 16)
        .padding(.trailing, query.isEmpty ? 16 : 0)
        .frame(height: 48)
        .background {
            Capsule()
                .fill(hearth.bgElevated)
                .overlay(Capsule().strokeBorder(hearth.hairline, lineWidth: 1))
        }
        .padding(.horizontal, 24)
    }

    private var stageChips: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(VocabStageFilter.allCases) { stage in
                    HearthChip(title: stage.title, isSelected: stageFilter == stage) {
                        stageFilter = stage
                    }
                }
            }
            .padding(.horizontal, 24)
        }
        .scrollIndicators(.hidden)
    }

    private var languageChips: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                HearthChip(title: "All languages", isSelected: languageFilter == nil) {
                    languageFilter = nil
                }
                ForEach(languages, id: \.self) { code in
                    HearthChip(title: languageName(code), isSelected: languageFilter == code) {
                        languageFilter = languageFilter == code ? nil : code
                    }
                }
            }
            .padding(.horizontal, 24)
        }
        .scrollIndicators(.hidden)
    }

    private func languageName(_ code: String) -> String {
        Locale.current.localizedString(forIdentifier: code)?.localizedCapitalized ?? code.uppercased()
    }

    private var practiceFilteredRow: some View {
        VStack(alignment: .leading, spacing: 6) {
            QuietButton(
                title: filteredEntries.count == 1
                    ? "Practice this word"
                    : "Practice these \(filteredEntries.count) words",
                systemImage: "shuffle"
            ) {
                beginPractice(filteredEntries)
            }
            Text("Practice never changes your review schedule.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .padding(.horizontal, 24)
    }

    private var listHeader: some View {
        HStack {
            Overline(
                isFiltering
                    ? "\(filteredEntries.count) of \(entries.count) words"
                    : (entries.count == 1 ? "1 word kept" : "\(entries.count) words kept")
            )
            Spacer()
        }
        .padding(.horizontal, 24)
    }

    private func bookSection(book: Book?, entries: [VocabEntry]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Text(book?.title ?? "An unknown book")
                    .font(.hearthDisplay(17, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                Text("\(entries.count)")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.ember)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(hearth.emberSoft, in: Capsule())
                Spacer()
                Button {
                    beginPractice(entries)
                } label: {
                    Text("Practice")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("Practice words from \(book?.title ?? "an unknown book")")
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 5)

            ForEach(entries) { entry in
                Rectangle()
                    .fill(hearth.hairline)
                    .frame(height: 1)
                    .padding(.horizontal, 16)
                vocabRow(entry)
            }
        }
        .background { hubCard }
        .padding(.horizontal, 24)
    }

    private func vocabRow(_ entry: VocabEntry) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(entry.word)
                    .font(.hearthDisplay(18, weight: .semibold))
                    .foregroundStyle(hearth.text)
                if entry.isDue && !entry.isNew && !entry.isMastered {
                    Text("Due")
                        .font(.hearthUI(11, weight: .semibold))
                        .foregroundStyle(hearth.ember)
                }
                Spacer()
                if entry.isMastered {
                    Image(systemName: "checkmark.seal.fill")
                        .font(.hearthUI(12))
                        .foregroundStyle(hearth.statusOK)
                        .accessibilityLabel("Mastered")
                }
                Text(entry.lookedUpAt.formatted(date: .abbreviated, time: .omitted))
                    .font(.hearthUI(11))
                    .foregroundStyle(hearth.textTertiary)
            }
            if !entry.sentence.isEmpty {
                Text(entry.sentence)
                    .font(.hearthDisplay(14, weight: .regular))
                    .italic()
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(3)
            }
            if let definition = entry.definitionSnapshot, !definition.isEmpty {
                Text(definition)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(2)
            }
            if let note = entry.userNote, !note.isEmpty {
                Text(note)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
                    .lineLimit(2)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 11)
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
        .contextMenu {
            Button {
                beginPractice([entry])
            } label: {
                Label("Practice this word", systemImage: "rectangle.on.rectangle.angled")
            }
            Button(role: .destructive) {
                pendingDeletion = entry
                confirmingDeletion = true
            } label: {
                Label("Delete word", systemImage: "trash")
            }
        }
    }

    private var noMatches: some View {
        VStack(spacing: 14) {
            Text("No words match your search or filters.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
            QuietButton(title: "Show all words") {
                query = ""
                stageFilter = .all
                languageFilter = nil
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 24)
    }

    private var emptyState: some View {
        HearthEmpty(
            glyph: "character.book.closed",
            title: "No words kept yet.",
            line: "Select a word while reading and tap Define to save it with its sentence."
        )
    }

    private var hubCard: some View {
        RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
            .fill(hearth.bgElevated)
            .overlay {
                RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                    .strokeBorder(hearth.hairline, lineWidth: 1)
            }
    }

    private func beginPractice(_ list: [VocabEntry]) {
        guard !list.isEmpty else { return }
        studyLaunch = VocabStudyLaunch(
            mode: .practice,
            entries: prefs.studyShuffleQueue ? list.shuffled() : list
        )
    }

    private func vocabReload() async {
        prefs = (profileSession ?? .owner).preferences.loadPreferences()
        practicedToday = VocabPracticeStore(defaults: (profileSession ?? .owner).defaults).count()
        let snapshot = await engine.vocabulary.snapshot()
        entries = snapshot.entries
        if let languageFilter, !languages.contains(languageFilter) { self.languageFilter = nil }
        booksById = snapshot.booksById
        loaded = true
    }

    private func vocabDelete(_ entry: VocabEntry) async {
        await engine.vocabulary.delete(entry)
        pendingDeletion = nil
        await vocabReload()
    }
}

private enum VocabStageFilter: String, CaseIterable, Identifiable {
    case all, new, learning, reviewing, mastered

    var id: String { rawValue }

    var title: String {
        switch self {
        case .all: "All"
        case .new: "New"
        case .learning: "Learning"
        case .reviewing: "Reviewing"
        case .mastered: "Mastered"
        }
    }

    func matches(_ entry: VocabEntry) -> Bool {
        switch self {
        case .all: true
        case .new: entry.isNew
        case .learning: !entry.isNew && !entry.isMastered && entry.studyBox <= 1
        case .reviewing: !entry.isMastered && entry.studyBox >= 2
        case .mastered: entry.isMastered
        }
    }
}

struct VocabStudyLaunch: Identifiable {
    let id = UUID()
    let mode: VocabStudyMode
    let entries: [VocabEntry]
}

struct VocabBackGlyph: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        GlyphButton(systemImage: "chevron.left", size: 40, glyphSize: 15, label: "Back") { dismiss() }
    }
}
