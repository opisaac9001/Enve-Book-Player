#if os(iOS)
import SwiftUI
import UserNotifications

struct HardcoverInsightsView: View {
    let remote: [HardcoverTransferBook]
    let books: [Book]
    let matches: [HardcoverCandidate]

    private enum Tab: String, CaseIterable, Identifiable {
        case overview = "Overview", history = "History", collections = "Collections", series = "Series", notes = "Notes"
        var id: Self { self }
    }

    private enum HistoryFilter: String, CaseIterable, Identifiable {
        case all = "All", rereads = "Rereads", unowned = "Not owned"
        var id: Self { self }
    }

    private static let historyPage = 100
    private static let collectionPreview = 6

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(EnveEngine.self) private var engine

    @State private var store: HardcoverInsightsStore?
    @State private var insights: HardcoverInsights?
    @State private var loaded = false
    @State private var tab = Tab.overview
    @State private var historyFilter = HistoryFilter.all
    @State private var historyLimit = Self.historyPage
    @State private var selectedYear: Int?
    @State private var expandedLists: Set<String> = []
    @State private var refreshingSocial = false
    @State private var showSettings = false
    @State private var editingNote: HardcoverInsightsNote?
    @State private var message: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                header
                content
            }
            .padding(.top, 8)
            .padding(.bottom, 32)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .task { await load() }
        .sheet(isPresented: $showSettings, onDismiss: { Task { await load(refreshPreferences: true) } }) {
            if let store {
                HardcoverInsightsSettingsView(store: store) { rebuild() }
            }
        }
        .sheet(item: $editingNote) { note in
            if let store {
                HardcoverInsightsNoteEditor(store: store, note: note) { rebuild() }
            }
        }
    }

    private var header: some View {
        HStack(alignment: .top, spacing: 14) {
            VStack(alignment: .leading, spacing: 6) {
                Overline("Hardcover")
                Text("Insights")
                    .font(.hearthScreenTitle)
                    .foregroundStyle(hearth.text)
                if let scanned = store?.archive.scannedAt {
                    Text("Updated \(scanned.formatted(.relative(presentation: .named)))")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
            }
            Spacer(minLength: 0)
            if store != nil {
                GlyphButton(systemImage: "slider.horizontal.3", size: 40, glyphSize: 15, label: "Import settings") { showSettings = true }
            }
            QuietButton(title: "Done") { dismiss() }
        }
        .padding(.horizontal, 24)
    }

    @ViewBuilder
    private var content: some View {
        if !loaded {
            HardcoverLoading(line: "Gathering your shelves.")
        } else if let store {
            if let error = store.loadError {
                HardcoverEmpty(glyph: "exclamationmark.triangle", title: "Insights are unavailable.", line: error)
            } else if !store.preferences.importsAnything {
                setupCard
            } else if let insights {
                if let message {
                    Text(message)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.statusWarn)
                        .padding(.horizontal, 24)
                }
                tabs
                switch tab {
                case .overview: overview(insights, preferences: store.preferences, newly: store.archive.newlyAvailable)
                case .history: history(insights, preferences: store.preferences)
                case .collections: collections(insights, preferences: store.preferences)
                case .series: series(insights, preferences: store.preferences)
                case .notes: notes(store)
                }
            }
        } else {
            HardcoverEmpty(glyph: "lock", title: "Hardcover belongs to another profile.",
                           line: "Connect Hardcover from the owner profile to see insights.")
        }
    }

    private var setupCard: some View {
        HardcoverCard {
            Text("Choose what to bring in")
                .font(.hearthDisplay(20, weight: .semibold))
                .foregroundStyle(hearth.text)
            Text("Nothing is imported until you pick it. History, ratings and reviews stay on this device for this profile and Hardcover account, separate from your listening stats.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
            EmberButton(title: "Choose categories", systemImage: "checklist") { showSettings = true }
        }
        .padding(.horizontal, 24)
    }

    private var tabs: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(Tab.allCases) { option in
                    HearthChip(title: option.rawValue, isSelected: tab == option) { tab = option }
                }
            }
            .padding(.horizontal, 24)
        }
        .scrollIndicators(.hidden)
    }

    @ViewBuilder
    private func overview(_ insights: HardcoverInsights, preferences: HardcoverInsightsPreferences, newly: Set<Int>) -> some View {
        let fresh = insights.items.filter { newly.contains($0.id) && $0.isAvailable }
        if !fresh.isEmpty {
            section("Newly available", line: "In your library since the last scan.") { rows(fresh, preferences: preferences) }
        }
        if preferences.importHistory || preferences.importGoals, !insights.years.isEmpty {
            yearSection(insights)
        }
        if !insights.inProgress.isEmpty {
            section("In progress") {
                ForEach(insights.inProgress) { item in
                    row(item, detail: item.remote.progress.map { "\(Int(($0 * 100).rounded()))% on Hardcover" }) {
                        if let progress = item.remote.progress {
                            ProgressView(value: min(max(progress, 0), 1)).tint(hearth.ember)
                        }
                    }
                }
            }
        }
        if !insights.setAside.isEmpty {
            section("Set aside", line: "Paused or left unfinished.") { rows(insights.setAside, preferences: preferences) }
        }
        if preferences.ownRecommendations, !insights.suggestions.isEmpty {
            section("From authors you rate highly", line: "Unread and already in your library.") {
                ForEach(insights.suggestions, id: \.stableId) { book in localRow(book) }
            }
        }
        let picks = friendPicks(insights)
        if preferences.friendRecommendations {
            if !picks.isEmpty {
                section("Loved by people you follow", line: "Public ratings of 4 stars or more, already in your library.") {
                    ForEach(picks) { pick in friendRow(pick, insights: insights) }
                }
            } else if refreshingSocial {
                section("Loved by people you follow") {
                    Text("Checking public ratings…").font(.hearthCaption).foregroundStyle(hearth.textTertiary)
                }
            }
        }
        if fresh.isEmpty, insights.inProgress.isEmpty, insights.setAside.isEmpty, insights.years.isEmpty,
           insights.suggestions.isEmpty, picks.isEmpty {
            HardcoverEmpty(glyph: "books.vertical", title: "Quiet shelves.", line: "Insights appear after your next Hardcover scan.")
        }
    }

    private func yearSection(_ insights: HardcoverInsights) -> some View {
        let year = selectedYear ?? insights.years.first?.year ?? HardcoverInsights.calendar.component(.year, from: .now)
        let months = insights.months(in: year)
        let peak = max(months.max() ?? 0, 1)
        let total = insights.years.first { $0.year == year }
        return section("Reading years") {
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    ForEach(insights.years) { entry in
                        HearthChip(title: "\(String(entry.year)) · \(entry.finished)\(entry.goal?.isMet == true ? " ✓" : "")",
                                   isSelected: entry.year == year) { selectedYear = entry.year }
                            .accessibilityValue(entry.goal.map { $0.isMet ? "Goal met" : "Goal \($0.current) of \($0.target)" } ?? "")
                    }
                }
            }
            .scrollIndicators(.hidden)
            HStack(alignment: .bottom, spacing: 6) {
                ForEach(Array(months.enumerated()), id: \.offset) { index, count in
                    VStack(spacing: 4) {
                        Capsule()
                            .fill(count > 0 ? hearth.ember : hearth.hairline)
                            .frame(height: max(4, 64 * CGFloat(count) / CGFloat(peak)))
                        Text(HardcoverInsights.calendar.veryShortMonthSymbols[index])
                            .font(.hearthUI(10))
                            .foregroundStyle(hearth.textTertiary)
                    }
                    .frame(maxWidth: .infinity)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("\(HardcoverInsights.calendar.monthSymbols[index]): \(count) finished")
                }
            }
            .frame(height: 84, alignment: .bottom)
            if let goal = total?.goal {
                HStack(spacing: 6) {
                    Text("Goal \(goal.current) of \(goal.target) books")
                        .font(.hearthCaption)
                        .foregroundStyle(goal.isMet ? hearth.statusOK : hearth.textSecondary)
                    if goal.isMet { badge("Met", tint: hearth.statusOK) }
                    if goal.archived { badge("Archived", tint: hearth.textTertiary) }
                }
                ProgressView(value: Double(min(goal.current, goal.target)), total: Double(max(goal.target, 1))).tint(hearth.ember)
            }
            let goals = insights.years.compactMap(\.goal).filter { $0.year != year }
            if !goals.isEmpty {
                Text(goals.map { "\(String($0.year)): \($0.current)/\($0.target)\($0.isMet ? " ✓" : "")" }.joined(separator: "  ·  "))
                    .font(.hearthUI(11))
                    .foregroundStyle(hearth.textTertiary)
            }
        }
    }

    @ViewBuilder
    private func history(_ insights: HardcoverInsights, preferences: HardcoverInsightsPreferences) -> some View {
        if !preferences.importHistory {
            HardcoverEmpty(glyph: "clock", title: "History is off.", line: "Turn on reading history in import settings.")
        } else {
            let reads = insights.history.filter {
                switch historyFilter {
                case .all: true
                case .rereads: $0.isReread
                case .unowned: !$0.item.isAvailable
                }
            }
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    ForEach(HistoryFilter.allCases) { option in
                        HearthChip(title: option.rawValue, isSelected: historyFilter == option) {
                            historyFilter = option
                            historyLimit = Self.historyPage
                        }
                    }
                }
                .padding(.horizontal, 24)
            }
            .scrollIndicators(.hidden)
            if reads.isEmpty {
                HardcoverEmpty(glyph: "clock", title: "Nothing here yet.", line: "Finished reads gather here.")
            } else {
                LazyVStack(spacing: 0) {
                    ForEach(reads.prefix(historyLimit)) { read in
                        row(read.item, detail: historyDetail(read)) {
                            HStack(spacing: 6) {
                                if read.isReread { badge("Read \(read.number)", tint: hearth.ember) }
                                if !read.item.isAvailable { badge("Not owned", tint: hearth.textTertiary) }
                                if let rating = read.item.remote.rating, rating > 0 { HardcoverStars(rating: rating, size: 9) }
                            }
                        }
                        Rectangle().fill(hearth.hairline).frame(height: 1)
                    }
                    if reads.count > historyLimit {
                        QuietButton(title: "Further back", systemImage: "arrow.down") { historyLimit += Self.historyPage }
                            .padding(.top, 16)
                    }
                }
                .padding(.horizontal, 24)
            }
        }
    }

    private func historyDetail(_ read: HardcoverInsights.Read) -> String {
        if let finished = read.finished { return "Finished \(finished.formatted(Self.day))" }
        if let started = read.started { return "Started \(started.formatted(Self.day))" }
        return "Finished, date not recorded"
    }

    private static let day = Date.FormatStyle(date: .abbreviated, time: .omitted, timeZone: .gmt)

    @ViewBuilder
    private func collections(_ insights: HardcoverInsights, preferences: HardcoverInsightsPreferences) -> some View {
        HStack(spacing: 8) {
            HearthChip(title: "Available only", isSelected: preferences.availableOnly) {
                update { $0.availableOnly.toggle() }
            }
            HearthChip(title: "Hide finished", isSelected: preferences.hideFinished) {
                update { $0.hideFinished.toggle() }
            }
        }
        .padding(.horizontal, 24)
        if preferences.importWant {
            collection("Available now", items: insights.availableNow, preferences: preferences,
                       empty: "Want to Read books you own appear here.")
            if !preferences.availableOnly {
                collection("Wish list", items: insights.wishList, preferences: preferences, empty: "Every wanted book is already in your library.")
            }
        }
        if preferences.importLists {
            ForEach(insights.lists) { list in
                collection(list.name, items: list.items, preferences: preferences, empty: "Nothing matches these filters.")
            }
        }
        if !preferences.importWant, !preferences.importLists || insights.lists.isEmpty {
            HardcoverEmpty(glyph: "square.stack", title: "No collections yet.",
                           line: "Turn on Want to Read or lists in import settings.")
        }
    }

    private func collection(_ name: String, items: [HardcoverInsights.Item], preferences: HardcoverInsightsPreferences, empty: String) -> some View {
        let visible = filtered(items, preferences: preferences)
        let expanded = expandedLists.contains(name)
        let available = visible.filter(\.isAvailable).count
        return section(name, line: "\(visible.count) books · \(available) available") {
            if visible.isEmpty {
                Text(empty).font(.hearthCaption).foregroundStyle(hearth.textTertiary)
            } else {
                rows(Array(visible.prefix(expanded ? visible.count : Self.collectionPreview)), preferences: preferences)
                if visible.count > Self.collectionPreview {
                    QuietButton(title: expanded ? "Show fewer" : "Show all \(visible.count)") {
                        if expanded { expandedLists.remove(name) } else { expandedLists.insert(name) }
                    }
                }
            }
        }
    }

    private func filtered(_ items: [HardcoverInsights.Item], preferences: HardcoverInsightsPreferences) -> [HardcoverInsights.Item] {
        items.filter { (!preferences.availableOnly || $0.isAvailable) && (!preferences.hideFinished || !$0.isFinished) }
    }

    @ViewBuilder
    private func series(_ insights: HardcoverInsights, preferences: HardcoverInsightsPreferences) -> some View {
        let visible = insights.series.filter { !preferences.hideFinished || !$0.isComplete }
        if !preferences.importSeries {
            HardcoverEmpty(glyph: "books.vertical", title: "Series tracking is off.", line: "Turn on series in import settings.")
        } else if visible.isEmpty {
            HardcoverEmpty(glyph: "books.vertical", title: "No series started.", line: "Series appear once you finish a volume.")
        } else {
            LazyVStack(spacing: 12) {
                ForEach(visible) { entry in seriesCard(entry) }
            }
            .padding(.horizontal, 24)
        }
    }

    private func seriesCard(_ entry: HardcoverInsights.Series) -> some View {
        HardcoverCard {
            HStack {
                Text(entry.name)
                    .font(.hearthDisplay(17, weight: .semibold))
                    .foregroundStyle(hearth.text)
                Spacer()
                if entry.isComplete { badge("Complete", tint: hearth.statusOK) }
            }
            Text("\(entry.finished) finished of \(entry.known) known")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            if !entry.missing.isEmpty {
                Text("Missing \(entry.missing.prefix(12).map(String.init).joined(separator: ", "))\(entry.missing.count > 12 ? "…" : "")")
                    .font(.hearthUI(12))
                    .foregroundStyle(hearth.statusWarn)
            }
            if let number = entry.nextNumber {
                HStack {
                    Text("Next: #\(number.formatted()) \(entry.next?.remote.title ?? entry.nextLocal?.title ?? "")")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                    Spacer()
                    if let book = entry.nextLocal {
                        openButton([book])
                    } else {
                        badge("Not owned", tint: hearth.textTertiary)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func notes(_ store: HardcoverInsightsStore) -> some View {
        let notes = store.notes
        if notes.isEmpty {
            HardcoverEmpty(glyph: "note.text", title: "No private notes.",
                           line: store.preferences.importReviews ? "Reviews you write on Hardcover arrive here as private notes." : "Turn on reviews in import settings.")
        } else {
            LazyVStack(spacing: 0) {
                ForEach(notes) { note in
                    Button { editingNote = note } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text(note.title)
                                    .font(.hearthDisplay(16, weight: .semibold))
                                    .foregroundStyle(hearth.text)
                                    .lineLimit(1)
                                Spacer()
                                if note.hasUnpublishedChanges { badge("Private edits", tint: hearth.statusWarn) }
                            }
                            Text(note.text)
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                                .lineLimit(3)
                                .multilineTextAlignment(.leading)
                        }
                        .padding(.vertical, 11)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableStyle())
                    Rectangle().fill(hearth.hairline).frame(height: 1)
                }
            }
            .padding(.horizontal, 24)
        }
    }

    private func section<Content: View>(_ title: String, line: String? = nil, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.hearthDisplay(19, weight: .semibold))
                    .foregroundStyle(hearth.text)
                if let line {
                    Text(line).font(.hearthCaption).foregroundStyle(hearth.textTertiary)
                }
            }
            content()
        }
        .padding(.horizontal, 24)
    }

    private func rows(_ items: [HardcoverInsights.Item], preferences: HardcoverInsightsPreferences) -> some View {
        let friendLoved = preferences.friendRecommendations ? Set((store?.archive.friendPicks ?? []).map(\.bookId)) : []
        return ForEach(items) { item in
            row(item, detail: item.remote.author) {
                HStack(spacing: 6) {
                    if let status = item.status { HardcoverStatusChip(status: status) }
                    if !item.isAvailable { badge("Not owned", tint: hearth.textTertiary) }
                    if friendLoved.contains(item.id) { badge("Friends loved", tint: hearth.ember) }
                }
            }
        }
    }

    private func row<Accessory: View>(_ item: HardcoverInsights.Item, detail: String?, @ViewBuilder accessory: () -> Accessory) -> some View {
        HStack(spacing: 14) {
            NavigationLink {
                HardcoverBookDetailScreen(bookId: item.id, bookTitle: item.remote.title)
            } label: {
                HStack(spacing: 14) {
                    HardcoverCoverThumb(urlString: item.remote.cover)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(item.remote.title)
                            .font(.hearthDisplay(16, weight: .semibold))
                            .foregroundStyle(hearth.text)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                        if let detail {
                            Text(detail).font(.hearthCaption).foregroundStyle(hearth.textSecondary).lineLimit(1)
                        }
                        accessory()
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            if item.isAvailable { openButton(item.local) }
        }
        .padding(.vertical, 9)
    }

    private func localRow(_ book: Book) -> some View {
        HStack(spacing: 14) {
            HardcoverCoverThumb(urlString: nil)
            VStack(alignment: .leading, spacing: 4) {
                Text(book.title)
                    .font(.hearthDisplay(16, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                if let author = book.author {
                    Text(author).font(.hearthCaption).foregroundStyle(hearth.textSecondary).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
            openButton([book])
        }
        .padding(.vertical, 9)
    }

    private func friendRow(_ pick: HardcoverFriendPick, insights: HardcoverInsights) -> some View {
        let local = insights.local(for: pick.bookId)
        let named = pick.friends.prefix(2).formatted(.list(type: .and))
        let others = pick.count - min(pick.friends.count, 2)
        return HStack(spacing: 14) {
            HardcoverCoverThumb(urlString: nil)
            VStack(alignment: .leading, spacing: 4) {
                Text(local.first?.title ?? "Untitled")
                    .font(.hearthDisplay(16, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                Text(named.isEmpty ? "\(pick.count) people you follow" : others > 0 ? "\(named) and \(others) more" : named)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(1)
                HardcoverStars(rating: pick.average, size: 9)
            }
            Spacer(minLength: 0)
            if !local.isEmpty { openButton(local) }
        }
        .padding(.vertical, 9)
    }

    private func friendPicks(_ insights: HardcoverInsights) -> [HardcoverFriendPick] {
        (store?.archive.friendPicks ?? []).filter { insights.friendCandidates.contains($0.bookId) }
    }

    @ViewBuilder
    private func openButton(_ local: [Book]) -> some View {
        if local.count == 1, let book = local.first {
            GlyphButton(systemImage: glyph(for: book), size: 36, glyphSize: 14, label: "Open \(book.title)") { open(book) }
        } else {
            Menu {
                ForEach(local, id: \.stableId) { book in
                    Button(formatName(book), systemImage: glyph(for: book)) { open(book) }
                }
            } label: {
                Image(systemName: "play.fill")
                    .font(.hearthUI(14, weight: .semibold))
                    .foregroundStyle(hearth.ember)
                    .frame(width: 36, height: 36)
            }
            .accessibilityLabel("Open a format")
        }
    }

    private func badge(_ title: String, tint: Color) -> some View {
        Text(title)
            .font(.hearthUI(11, weight: .medium))
            .foregroundStyle(tint)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(Capsule().fill(tint.opacity(0.12)))
    }

    private func glyph(for book: Book) -> String {
        book.mediaType == .audiobook ? "headphones" : "book"
    }

    private func formatName(_ book: Book) -> String {
        let kind = book.mediaType == .audiobook ? "Listen" : "Read \(book.ebookFormat?.uppercased() ?? "")"
        return [kind, book.libraryName ?? book.backendName].compactMap { $0 }.joined(separator: " · ")
    }

    private func open(_ book: Book) {
        dismiss()
        engine.playback.play(book)
    }

    private func update(_ change: (inout HardcoverInsightsPreferences) -> Void) {
        guard let store else { return }
        var preferences = store.preferences
        change(&preferences)
        do { try store.setPreferences(preferences) } catch { message = error.localizedDescription }
    }

    private func rebuild() {
        guard let store else { return }
        insights = HardcoverInsights(remote: store.archive.books, books: books, matches: matches, goals: store.archive.goals)
    }

    private func load(refreshPreferences: Bool = false) async {
        guard refreshPreferences || !loaded else { return }
        let store = HardcoverInsightsStore.current()
        self.store = store
        defer { loaded = true }
        guard let store, store.loadError == nil else { return }
        let preferences = store.preferences
        if refreshPreferences, !remote.isEmpty, preferences.importsAnything || preferences.notifyNewlyAvailable {
            let owned = Set(books.map(\.stableId))
            let available = Set(matches.filter { owned.contains($0.key) }.compactMap(\.remoteId)).intersection(remote.map(\.id))
            do {
                try store.ingest(remote: remote, available: available, refreshPreferences: true)
            } catch {
                message = error.localizedDescription
            }
        }
        rebuild()
        await refreshSocial()
    }

    private func refreshSocial() async {
        guard let store, store.loadError == nil, !refreshingSocial else { return }
        let preferences = store.preferences
        guard preferences.importGoals || preferences.friendRecommendations else { return }
        refreshingSocial = true
        defer { refreshingSocial = false }
        do {
            if preferences.importGoals {
                try await store.refreshGoals()
                rebuild()
            }
            if preferences.friendRecommendations, let candidates = insights?.friendCandidates {
                try await store.refreshFriendPicks(candidates: candidates)
            }
        } catch is CancellationError {
        } catch {
            message = error.localizedDescription
        }
    }
}
#endif
