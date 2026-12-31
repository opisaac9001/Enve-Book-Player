#if os(iOS)
import SwiftUI

enum HearthRoomSheet: String, Identifiable {
    case stack, timer, day, goal, trophy, passage, inbox

    var id: String { rawValue }
}

private struct HearthRoomSheetScaffold<Content: View>: View {
    let title: String
    @ViewBuilder let content: Content

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    content
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 16)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .scrollIndicators(.hidden)
            .background(hearth.bg)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }
}

private struct HearthRoomNote: View {
    let text: String

    @Environment(\.hearth) private var hearth

    var body: some View {
        Text(text)
            .font(.hearthCaption)
            .foregroundStyle(hearth.textTertiary)
            .fixedSize(horizontal: false, vertical: true)
    }
}

struct HearthRoomStackSheet: View {
    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    @State private var draft: [PlaybackQueueEntry] = []
    @State private var removed: Set<String> = []
    @State private var confirming = false

    private var queued: [PlaybackQueueEntry] { engine.playback.queue.entries }
    private var queuedIDs: [String] { queued.map(\.id) }
    private var hasChanges: Bool { draft.map(\.id) != queuedIDs }

    private var playing: Book? {
        guard let current = engine.playback.currentBook, engine.playback.isLive(current) else { return nil }
        return current
    }

    var body: some View {
        NavigationStack {
            Group {
                if draft.isEmpty && queued.isEmpty {
                    ContentUnavailableView {
                        Label("Up Next is empty", systemImage: "books.vertical")
                    } description: {
                        Text("Add books from the library, or use Play All on a series, author, or narrator page.")
                    }
                    .foregroundStyle(hearth.textSecondary)
                } else {
                    list
                }
            }
            .navigationTitle("Up Next")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(hasChanges ? "Cancel" : "Done") { dismiss() }
                }
                if hasChanges {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") {
                            if playing == nil {
                                commit()
                            } else {
                                confirming = true
                            }
                        }
                        .accessibilityIdentifier("hearth-room-stack-save")
                    }
                }
            }
            .confirmationDialog("Change what plays next?", isPresented: $confirming, titleVisibility: .visible, presenting: playing) { _ in
                Button("Change Up Next") { commit() }
                Button("Keep Current Order", role: .cancel) {}
            } message: { book in
                Text("\"\(book.title)\" is playing. The new order takes over when it ends.")
            }
        }
        .onAppear { draft = queued }
        // Playback can take or add a book while the sheet is open; the draft keeps its order for the rest.
        .onChange(of: queuedIDs) { _, ids in
            let known = Set(draft.map(\.id)).union(removed)
            draft = draft.filter { ids.contains($0.id) } + queued.filter { !known.contains($0.id) }
            removed.formIntersection(ids)
        }
    }

    private var list: some View {
        List {
            if let playing {
                Section("Now Playing") {
                    row(playing, position: nil)
                }
            }
            Section(draft.count == 1 ? "Up Next · 1 item" : "Up Next · \(draft.count) items") {
                ForEach(Array(draft.enumerated()), id: \.element.id) { index, entry in
                    row(entry.book, position: index + 1)
                        .accessibilityAction(named: "Move earlier") { move(entry.id, by: -1) }
                        .accessibilityAction(named: "Move later") { move(entry.id, by: 1) }
                        .accessibilityAction(named: "Remove from Up Next") { remove(entry.id) }
                }
                .onMove { offsets, destination in
                    draft.move(fromOffsets: offsets, toOffset: destination)
                }
                .onDelete { offsets in
                    for index in offsets { removed.insert(draft[index].id) }
                    draft.remove(atOffsets: offsets)
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(hearth.bgSunken)
        .environment(\.editMode, .constant(.active))
    }

    private func row(_ book: Book, position: Int?) -> some View {
        HStack(spacing: 13) {
            if let position {
                Text("\(position)")
                    .font(.hearthUI(12, weight: .semibold).monospacedDigit())
                    .foregroundStyle(hearth.textTertiary)
                    .frame(width: 20, alignment: .trailing)
            }
            CoverTile(book: book, width: 42, showsProgress: false, corner: 8)
            VStack(alignment: .leading, spacing: 3) {
                Text(book.title)
                    .font(.hearthDisplay(15, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                if let author = book.author, !author.isEmpty {
                    Text(author)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 8)
        }
        .padding(.vertical, 5)
        .accessibilityElement(children: .combine)
    }

    private func move(_ id: String, by delta: Int) {
        guard let source = draft.firstIndex(where: { $0.id == id }), draft.indices.contains(source + delta) else { return }
        draft.swapAt(source, source + delta)
    }

    private func remove(_ id: String) {
        removed.insert(id)
        draft.removeAll { $0.id == id }
    }

    private func commit() {
        for id in removed {
            engine.playback.removeQueued(bookID: id)
        }
        // Earlier places are already settled, so each book only ever moves toward the front.
        for (target, entry) in draft.enumerated() {
            guard let current = engine.playback.queue.entries.firstIndex(where: { $0.id == entry.id }), current > target else { continue }
            engine.playback.moveQueued(fromOffsets: IndexSet(integer: current), toOffset: target)
        }
        PlatformHaptics.impact(.light)
        dismiss()
    }
}

struct HearthRoomTimerSheet: View {
    let session: ProfileSession

    @Environment(\.hearth) private var hearth
    @State private var minutes: Int

    init(session: ProfileSession) {
        self.session = session
        let planned = Int(session.focusTimer.plannedSeconds / 60)
        let range = HearthFocusTimer.minuteRange
        _minutes = State(initialValue: min(max(planned, range.lowerBound), range.upperBound))
    }

    private var timer: HearthFocusTimer { session.focusTimer }

    var body: some View {
        HearthRoomSheetScaffold(title: "Focus timer") {
            TimelineView(.periodic(from: .now, by: 1)) { context in
                Text(HearthFormat.clock(timer.isActive ? timer.remaining(at: context.date) : TimeInterval(minutes * 60)))
                    .font(.hearthDisplay(52))
                    .monospacedDigit()
                    .foregroundStyle(hearth.text)
                    .frame(maxWidth: .infinity)
                    .accessibilityLabel("Time left")
                    .accessibilityValue(timer.isActive ? "\(Int(ceil(timer.remaining(at: context.date) / 60))) minutes" : "\(minutes) minutes")
            }

            controls

            HearthRoomNote(text: "This timer is separate from the player's sleep timer. Nothing stops or pauses when the sand runs out.")

            if let sitting = timer.lastSitting {
                SourcesCard {
                    Overline("Last sitting")
                    Text("\(HearthFormat.duration(sitting.focusedSeconds)) at the desk")
                        .font(.hearthDisplay(18, weight: .semibold))
                        .foregroundStyle(hearth.text)
                    Text(creditLine(sitting))
                        .font(.hearthUI(14))
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    HearthRoomNote(text: "Only reading and listening the app recorded during the sitting counts. The timer adds no time of its own.")
                }
                .accessibilityElement(children: .combine)
            }
        }
        .task(id: timer.phase) {
            let sessions = await session.historyStore.loadReadingSessions() + session.historyStore.loadListeningSessions()
            guard !Task.isCancelled else { return }
            timer.credit(sessions: sessions)
        }
    }

    @ViewBuilder
    private var controls: some View {
        switch timer.phase {
        case .idle:
            Stepper(value: $minutes, in: HearthFocusTimer.minuteRange, step: 5) {
                Text("\(minutes) minutes")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
            }
            .tint(hearth.ember)
            EmberButton(title: "Start", systemImage: "play.fill") {
                timer.start(minutes: minutes)
                PlatformHaptics.impact(.light)
            }
            .frame(maxWidth: .infinity)
            .accessibilityIdentifier("hearth-room-timer-start")
        case .running:
            HStack(spacing: 12) {
                QuietButton(title: "Pause", systemImage: "pause.fill") { timer.pause() }
                QuietButton(title: "Stop", systemImage: "stop.fill") { timer.stop() }
            }
            .frame(maxWidth: .infinity)
        case .paused:
            HStack(spacing: 12) {
                EmberButton(title: "Resume", systemImage: "play.fill") { timer.resume() }
                QuietButton(title: "Stop", systemImage: "stop.fill") { timer.stop() }
            }
            .frame(maxWidth: .infinity)
        }
    }

    private func creditLine(_ sitting: HearthFocusTimer.Sitting) -> String {
        guard let credited = sitting.creditedSeconds else { return "Checking what was read and heard…" }
        if credited < 30 { return "No reading or listening was recorded during it." }
        return "\(HearthFormat.duration(credited)) of reading and listening recorded during it."
    }
}

struct HearthRoomDaySheet: View {
    let session: ProfileSession

    @Environment(\.hearth) private var hearth
    @State private var day = Date()
    @State private var summary: Summary?

    private struct Entry: Identifiable {
        let id: String
        let title: String
        let seconds: TimeInterval
        let isListening: Bool
    }

    private struct Summary {
        let reading: TimeInterval
        let listening: TimeInterval
        let entries: [Entry]
        let goal: ReadingGoalProgress?
    }

    private var dayKey: String { ReadingGoalStore.dayKey(for: day, calendar: .current) }

    var body: some View {
        HearthRoomSheetScaffold(title: "Journal day") {
            DatePicker("Day", selection: $day, in: ...Date(), displayedComponents: .date)
                .datePickerStyle(.graphical)
                .tint(hearth.ember)
                .accessibilityIdentifier("hearth-room-day-picker")

            if let summary {
                Text(day.formatted(date: .complete, time: .omitted))
                    .font(.hearthDisplay(20, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .accessibilityAddTraits(.isHeader)

                HStack(alignment: .firstTextBaseline, spacing: 16) {
                    total(summary.reading, label: "Reading")
                    total(summary.listening, label: "Listening")
                }

                if let goal = summary.goal, goal.period == .day {
                    Label(
                        goal.isComplete ? "Goal met, \(goal.completedMinutes) of \(goal.targetMinutes) min" : "\(goal.completedMinutes) of \(goal.targetMinutes) min toward the goal",
                        systemImage: goal.isComplete ? "checkmark.seal.fill" : "leaf"
                    )
                    .font(.hearthUI(14, weight: .medium))
                    .foregroundStyle(goal.isComplete ? hearth.statusOK : hearth.textSecondary)
                }

                if summary.entries.isEmpty {
                    Text(summary.reading + summary.listening > 0 ? "No per-book sessions were kept for this day." : "Nothing was read or heard on this day.")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                } else {
                    SourcesCard {
                        ForEach(summary.entries) { entry in
                            HStack(spacing: 12) {
                                Image(systemName: entry.isListening ? "headphones" : "book")
                                    .foregroundStyle(hearth.ember)
                                    .frame(minWidth: 24)
                                    .accessibilityHidden(true)
                                Text(entry.title)
                                    .font(.hearthBody)
                                    .foregroundStyle(hearth.text)
                                    .fixedSize(horizontal: false, vertical: true)
                                Spacer(minLength: 8)
                                Text(HearthFormat.duration(entry.seconds))
                                    .font(.hearthUI(14, weight: .semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(hearth.textSecondary)
                            }
                            .accessibilityElement(children: .combine)
                        }
                    }
                }
            } else {
                ProgressView()
                    .tint(hearth.ember)
                    .frame(maxWidth: .infinity)
            }
        }
        .task(id: dayKey) {
            let loaded = await load(dayKey)
            guard !Task.isCancelled else { return }
            summary = loaded
        }
    }

    private func total(_ seconds: TimeInterval, label: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(HearthFormat.duration(seconds))
                .font(.hearthDisplay(30))
                .foregroundStyle(hearth.text)
            Overline(label)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    private func load(_ key: String) async -> Summary {
        let reading = await session.readingStats.currentSnapshot().dailySecondsRead[key] ?? 0
        let listening = await session.listeningStats.currentSnapshot().dailySeconds[key] ?? 0
        let read = await session.historyStore.loadReadingSessions()
        let heard = await session.historyStore.loadListeningSessions()

        var totals: [String: (seconds: TimeInterval, isListening: Bool)] = [:]
        for (sessions, isListening) in [(read, false), (heard, true)] {
            for item in sessions where item.durationSeconds > 0
                && ReadingGoalStore.dayKey(for: item.endTime, calendar: .current) == key
            {
                let id = (isListening ? "listen|" : "read|") + item.bookId
                totals[id] = ((totals[id]?.seconds ?? 0) + TimeInterval(item.durationSeconds), isListening)
            }
        }
        var entries: [Entry] = []
        for (id, total) in totals {
            let bookId = String(id.split(separator: "|", maxSplits: 1).last ?? "")
            guard let book = await session.bookStore.book(byAnyId: bookId), session.preferences.includesLibraryBook(book) else { continue }
            entries.append(Entry(id: id, title: book.title, seconds: total.seconds, isListening: total.isListening))
        }
        entries.sort { $0.seconds > $1.seconds }

        var goal: ReadingGoalProgress?
        if session.readingGoal.targetMinutes != nil, session.preferences.readingEnabled {
            let ledger = await ReadingGoalLedger.load(session: session)
            goal = session.readingGoal.progress(ledger: ledger, on: day)
        }
        return Summary(reading: reading, listening: listening, entries: entries, goal: goal)
    }
}

struct HearthRoomGoalSheet: View {
    let goal: ReadingGoalProgress?

    @Environment(\.hearth) private var hearth

    var body: some View {
        HearthRoomSheetScaffold(title: "Reading goal") {
            if let goal {
                HearthGoalRing(progress: goal, tint: hearth.ember)
                if goal.activity != .reading {
                    HStack(alignment: .firstTextBaseline, spacing: 16) {
                        part(goal.breakdown.readingSeconds, label: "Reading")
                        part(goal.breakdown.listeningSeconds, label: "Listening")
                    }
                    if goal.breakdown.sharedSeconds >= 60 {
                        HearthRoomNote(text: "\(HearthFormat.duration(goal.breakdown.sharedSeconds)) of reading along while listening is counted once.")
                    }
                }
                if goal.streak > 0 {
                    Label(goal.streak == 1 ? "1 goal kept" : "\(goal.streak) goals kept in a row", systemImage: "flame.fill")
                        .font(.hearthUI(14, weight: .medium))
                        .foregroundStyle(hearth.textSecondary)
                }
                HearthRoomNote(text: "The plant grows with this goal and flowers when it is met. Change the goal in Journal.")
            } else {
                HearthEmpty(
                    glyph: "leaf",
                    title: "No reading goal yet",
                    line: "Choose a goal in Journal and the plant will grow with it."
                )
            }
        }
    }

    private func part(_ seconds: TimeInterval, label: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(HearthFormat.duration(seconds))
                .font(.hearthDisplay(26))
                .foregroundStyle(hearth.text)
            Overline(label)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

struct HearthRoomTrophySheet: View {
    let session: ProfileSession
    let goal: ReadingGoalProgress?

    @Environment(\.hearth) private var hearth
    @State private var milestones: [HearthRoomMilestone]?

    private var selectedID: String? { session.hearthRoom.device.trophyID }

    var body: some View {
        HearthRoomSheetScaffold(title: "Milestones") {
            if let milestones {
                if milestones.isEmpty {
                    HearthEmpty(
                        glyph: "trophy",
                        title: "Nothing earned yet",
                        line: "Finish a book, complete a series, or keep a goal, and it can stand here."
                    )
                } else {
                    ForEach(HearthRoomMilestone.Kind.allCases, id: \.rawValue) { kind in
                        let group = milestones.filter { $0.kind == kind }
                        if !group.isEmpty {
                            VStack(alignment: .leading, spacing: 10) {
                                Overline(kind.title)
                                SourcesCard {
                                    ForEach(group) { milestone in
                                        row(milestone)
                                    }
                                }
                            }
                        }
                    }
                    if selectedID != nil {
                        QuietButton(title: "Leave the stand empty", systemImage: "xmark") {
                            session.hearthRoom.selectTrophy(nil)
                        }
                    }
                }
            } else {
                ProgressView()
                    .tint(hearth.ember)
                    .frame(maxWidth: .infinity)
            }
        }
        .task {
            let loaded = await HearthRoomMilestones.load(session: session, goal: goal)
            guard !Task.isCancelled else { return }
            milestones = loaded
        }
    }

    private func row(_ milestone: HearthRoomMilestone) -> some View {
        let isSelected = selectedID == milestone.id
        return Button {
            session.hearthRoom.selectTrophy(milestone.id)
            PlatformHaptics.selection()
        } label: {
            HStack(spacing: 12) {
                Image(systemName: milestone.systemImage)
                    .font(.hearthUI(18, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .frame(minWidth: 28)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(milestone.title)
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                        .multilineTextAlignment(.leading)
                    Text(milestone.detail)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .multilineTextAlignment(.leading)
                }
                Spacer(minLength: 8)
                if isSelected {
                    Image(systemName: "checkmark")
                        .font(.hearthUI(14, weight: .bold))
                        .foregroundStyle(hearth.ember)
                        .accessibilityHidden(true)
                }
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier("hearth-room-milestone-\(milestone.id)")
    }
}

struct HearthRoomPassageSheet: View {
    let session: ProfileSession
    let framed: HearthRoomPassage?

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var quotes: [JournalQuote]?

    var body: some View {
        HearthRoomSheetScaffold(title: "Framed passage") {
            if let framed {
                SourcesCard {
                    JournalQuoteView(text: framed.annotation.text, attribution: framed.book.title)
                    EmberButton(title: "Open in book", systemImage: "book") {
                        open(framed)
                    }
                    .accessibilityIdentifier("hearth-room-passage-open")
                    QuietButton(title: "Take it down", systemImage: "xmark") {
                        session.hearthRoom.framePassage(nil)
                    }
                }
            }

            if let quotes {
                if quotes.isEmpty, framed == nil {
                    HearthEmpty(
                        glyph: "quote.opening",
                        title: "No highlights yet",
                        line: "Highlight a line while reading and you can frame it here."
                    )
                } else if !quotes.isEmpty {
                    VStack(alignment: .leading, spacing: 10) {
                        Overline(framed == nil ? "Choose a highlight to frame" : "Frame another highlight")
                        ForEach(quotes) { quote in
                            Button {
                                session.hearthRoom.framePassage(.init(bookStableId: quote.book.stableId, annotationId: quote.annotation.id))
                                PlatformHaptics.selection()
                            } label: {
                                SourcesCard {
                                    JournalQuoteView(text: quote.annotation.text, attribution: quote.book.title)
                                }
                            }
                            .buttonStyle(PressableStyle())
                            .accessibilityHint("Frames this highlight in your room")
                        }
                    }
                }
                HearthRoomNote(text: "Nothing is framed until you choose it. The choice stays on this device and is hidden when privacy is on.")
            } else {
                ProgressView()
                    .tint(hearth.ember)
                    .frame(maxWidth: .infinity)
            }
        }
        .task {
            let library = session.preferences
            let hidden = library.loadPreferences().hiddenBookIds
            let recent = library.readingEnabled ? await engine.journal.recentQuotes(limit: 40) : []
            guard !Task.isCancelled else { return }
            quotes = recent.filter { library.includesLibraryBook($0.book) && !hidden.contains($0.book.stableId) }
        }
    }

    private func open(_ passage: HearthRoomPassage) {
        Task {
            let reference = HearthRoomDevicePreferences.PassageReference(
                bookStableId: passage.book.stableId, annotationId: passage.annotation.id
            )
            // The highlight is checked again at the moment of opening; a stale frame never opens a different place.
            guard let current = await HearthRoomPassage.verified(reference, session: session) else {
                session.hearthRoom.framePassage(nil)
                return
            }
            dismiss()
            engine.playback.openEbook(current.book, at: current.annotation.locator)
        }
    }
}

struct HearthRoomConflictCard: View {
    let store: HearthRoomStore
    let account: HearthRoomAccount

    @Environment(\.hearth) private var hearth

    var body: some View {
        if let conflict = store.conflict {
            SourcesCard {
                Overline("Two versions of your room")
                Text("This device and \(account.name) each changed the room. Choose the one to keep.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
                copy("This device", room: store.room)
                copy(account.name, room: conflict.theirs)
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 10) { choices }
                    VStack(alignment: .leading, spacing: 10) { choices }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("hearth-room-conflict")
        }
    }

    @ViewBuilder
    private var choices: some View {
        QuietButton(title: "Keep this device's") {
            Task { await store.keepLocalCopy(with: account) }
        }
        .accessibilityIdentifier("hearth-room-conflict-keep-local")
        QuietButton(title: "Use the account's") {
            store.useAccountCopy(from: account)
        }
        .accessibilityIdentifier("hearth-room-conflict-use-account")
    }

    private func copy(_ title: String, room: HearthRoom) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(hearth.text)
            Text(HearthRoomSummary.line(for: room))
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }
}

enum HearthRoomSummary {
    static func line(for room: HearthRoom) -> String {
        let shown = room.visibleObjects.count
        return [
            "\(room.shelves.title) shelves",
            "\(room.material.title.lowercased()) bindings",
            room.season == .off ? "no seasonal touches" : "\(room.season.title.lowercased()) season",
            shown == 1 ? "1 object out" : "\(shown) objects out",
        ].joined(separator: ", ")
    }
}
#endif
