import SwiftUI

struct VocabStudyScreen: View {
    let entries: [VocabEntry]
    let booksById: [String: Book]

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.profileSession) private var profileSession
    @State private var session: VocabStudySession
    @State private var showSentenceFirst = false
    @State private var started = false

    init(
        mode: VocabStudyMode = .practice,
        entries: [VocabEntry],
        booksById: [String: Book],
        vocabulary: VocabularyEngine = EnveEngine.shared.vocabulary
    ) {
        self.entries = entries
        self.booksById = booksById
        _session = State(initialValue: VocabStudySession(mode: mode, vocabulary: vocabulary))
    }

    var body: some View {
        ZStack {
            hearth.bg.ignoresSafeArea()

            VStack(spacing: 0) {
                topBar

                if !started {
                    Spacer()
                    ProgressView()
                        .tint(hearth.ember)
                    Spacer()
                } else if session.isEmpty {
                    emptyView
                } else if session.isFinished {
                    summaryView
                } else if let entry = session.currentEntry {
                    cardFlow(entry)
                }
            }
        }
        .alert("Couldn’t save this card", isPresented: $session.saveFailed) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Close the deck and reopen it to load the latest version.")
        }
        .onAppear {
            guard !started else { return }
            showSentenceFirst = (profileSession ?? .owner).preferences.loadPreferences().studyShowSentenceFirst
            session.start(with: entries)
            started = true
        }
    }

    private var topBar: some View {
        HStack {
            GlyphButton(systemImage: "xmark", label: "Close") { dismiss() }
            Spacer()
            Overline(session.mode == .scheduled ? "Review" : "Practice")
            Spacer()
            Color.clear.frame(width: 44, height: 44)
        }
        .padding(.horizontal, 20)
        .padding(.top, 8)
    }

    private func cardFlow(_ entry: VocabEntry) -> some View {
        VStack(spacing: 16) {
            progressHeader
                .padding(.horizontal, 24)
                .padding(.top, 14)

            VocabStudyCard(
                entry: entry,
                attribution: attribution(for: entry),
                showSentenceFirst: showSentenceFirst,
                isRevealed: session.isRevealed,
                onTap: reveal,
                onDefinitionChange: { entryID, newValue, onlyIfMissing in
                    await session.updateDefinition(for: entryID, newValue, onlyIfMissing: onlyIfMissing)
                }
            )
            .id(entry.id)
            .padding(.horizontal, 24)
            .frame(maxHeight: .infinity)

            footer(for: entry)
        }
        .animation(reduceMotion ? nil : .smooth(duration: 0.3), value: session.isRevealed)
    }

    private func reveal() {
        guard !session.isRevealed else { return }
        if reduceMotion {
            session.isRevealed = true
        } else {
            withAnimation(.spring(response: 0.45, dampingFraction: 0.78)) {
                session.isRevealed = true
            }
        }
        PlatformHaptics.impact(.light)
    }

    private var progressHeader: some View {
        let total = session.totalCards
        let fraction = total > 0 ? Double(session.cardsAnswered) / Double(total) : 0
        return VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Card \(session.cardsAnswered + 1) of \(total)")
                    .font(.hearthUI(12, weight: .medium).monospacedDigit())
                    .foregroundStyle(hearth.textSecondary)
                Spacer()
                if let entry = session.currentEntry {
                    stageBadge(for: entry)
                }
            }
            Ribbon(progress: fraction, tint: hearth.ember)
        }
        .accessibilityElement(children: .combine)
    }

    private func stageBadge(for entry: VocabEntry) -> some View {
        let (label, color): (String, Color) = {
            if entry.isNew { return ("New", hearth.ember) }
            switch entry.studyBox {
            case ...1: return ("Learning", hearth.statusWarn)
            case 2, 3: return ("Reviewing", hearth.statusWarn)
            case 4: return ("Nearly there", hearth.statusOK)
            default: return ("Mastered", hearth.statusOK)
            }
        }()
        return Text(label)
            .font(.hearthUI(11, weight: .semibold))
            .foregroundStyle(color)
            .padding(.horizontal, 9)
            .padding(.vertical, 3)
            .background(color.opacity(0.14), in: Capsule())
    }

    @ViewBuilder
    private func footer(for entry: VocabEntry) -> some View {
        if session.isRevealed {
            Group {
                if session.mode == .scheduled {
                    gradeBar(for: entry)
                } else {
                    practiceBar
                }
            }
            .padding(.horizontal, 24)
            .padding(.bottom, 28)
            .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
        } else {
            Text("Tap to reveal")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .padding(.bottom, 36)
        }
    }

    private func gradeBar(for entry: VocabEntry) -> some View {
        HStack(spacing: 10) {
            gradeButton(title: "Again", icon: "arrow.counterclockwise", color: hearth.statusError, action: .again, entry: entry)
            gradeButton(title: "Got it", icon: "checkmark", color: hearth.ember, action: .gotIt, entry: entry)
            gradeButton(title: "Mastered", icon: "star.fill", color: hearth.statusOK, action: .mastered, entry: entry)
        }
    }

    private func gradeButton(
        title: String,
        icon: String,
        color: Color,
        action: LeitnerScheduler.Action,
        entry: VocabEntry
    ) -> some View {
        let interval = intervalLabel(for: action, entry: entry)
        return Button {
            guard !session.isGrading else { return }
            PlatformHaptics.impact(.light)
            Task { await session.grade(action) }
        } label: {
            VStack(spacing: 5) {
                Image(systemName: icon)
                    .font(.hearthUI(17, weight: .semibold))
                Text(title)
                    .font(.hearthUI(14, weight: .semibold))
                Text(interval.short)
                    .font(.hearthUI(11))
                    .opacity(0.8)
            }
            .foregroundStyle(HearthPalette.readableForeground(on: color, dark: hearth.onEmber))
            .frame(maxWidth: .infinity)
            .padding(.vertical, 13)
            .background(color, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(PressableStyle())
        .disabled(session.isGrading)
        .accessibilityLabel("\(title), \(interval.spoken)")
    }

    private var practiceBar: some View {
        VStack(spacing: 10) {
            EmberButton(
                title: session.cardsAnswered + 1 >= session.totalCards ? "Finish practice" : "Next card",
                systemImage: "arrow.right"
            ) {
                PlatformHaptics.impact(.light)
                session.practiceNext(store: VocabPracticeStore(defaults: (profileSession ?? .owner).defaults))
            }
            Text("Practice never changes your review schedule.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .frame(maxWidth: .infinity)
    }

    private func intervalLabel(
        for action: LeitnerScheduler.Action,
        entry: VocabEntry
    ) -> (short: String, spoken: String) {
        let now = Date()
        let result = LeitnerScheduler.apply(
            action: action,
            currentBox: entry.studyBox,
            currentStreak: entry.reviewStreak,
            now: now
        )
        guard let next = result.nextReviewAt else { return ("Done", "mastered, no more reviews") }
        let start = Calendar.current.startOfDay(for: now)
        let days = max(1, Calendar.current.dateComponents([.day], from: start, to: next).day ?? 1)
        if days < 7 {
            return ("\(days)d", days == 1 ? "next review tomorrow" : "next review in \(days) days")
        }
        if days < 30 {
            let weeks = max(1, Int((Double(days) / 7).rounded()))
            return ("\(weeks)w", "next review in \(weeks) \(weeks == 1 ? "week" : "weeks")")
        }
        let months = max(1, Int((Double(days) / 30).rounded()))
        return ("\(months)mo", "next review in \(months) \(months == 1 ? "month" : "months")")
    }

    private func attribution(for entry: VocabEntry) -> String {
        let book = booksById[entry.bookStableId]?.title ?? ""
        let chapter = entry.chapterTitle ?? ""
        switch (book.isEmpty, chapter.isEmpty) {
        case (false, false): return "\(book) · \(chapter)"
        case (false, true): return book
        case (true, false): return chapter
        case (true, true): return ""
        }
    }

    private var summaryView: some View {
        ScrollView {
            VStack(spacing: 18) {
                Image(systemName: "checkmark.seal.fill")
                    .font(.hearthUI(48))
                    .foregroundStyle(hearth.statusOK)
                    .padding(.top, 60)
                    .accessibilityHidden(true)
                Text(session.mode == .scheduled ? "Review complete" : "Practice complete")
                    .font(.hearthDisplay(24, weight: .semibold))
                    .foregroundStyle(hearth.text)

                if session.mode == .scheduled {
                    scheduledSummary
                } else {
                    practiceSummary
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.bottom, 40)
        }
        .scrollIndicators(.hidden)
    }

    private var scheduledSummary: some View {
        let totals = sessionTotals()
        let missed = session.missedEntries
        return VStack(spacing: 18) {
            VStack(spacing: 10) {
                summaryRow(label: "Got it", value: totals.gotIt, color: hearth.ember)
                summaryRow(label: "Again", value: totals.again, color: hearth.statusError)
                summaryRow(label: "Mastered", value: totals.mastered, color: hearth.statusOK)
            }
            .padding(18)
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
            .padding(.horizontal, 40)

            if !missed.isEmpty {
                VStack(spacing: 8) {
                    EmberButton(title: "Retry missed as practice", systemImage: "arrow.counterclockwise") {
                        session.restartAsPractice(with: missed)
                    }
                    Text("A second look at the \(missed.count) you missed — grades won't change.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 40)
                }
            }

            QuietButton(title: "Close the deck") { dismiss() }
        }
    }

    private var practiceSummary: some View {
        VStack(spacing: 10) {
            Text(session.practicedCount == 1 ? "One card practiced." : "\(session.practicedCount) cards practiced.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
            Text("Practice leaves review dates unchanged.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textTertiary)
            EmberButton(title: "Close the deck") { dismiss() }
                .padding(.top, 8)
        }
    }

    private func summaryRow(label: String, value: Int, color: Color) -> some View {
        HStack(spacing: 10) {
            Circle().fill(color).frame(width: 9, height: 9)
            Text(label)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
            Spacer()
            Text("\(value)")
                .font(.hearthUI(15, weight: .semibold).monospacedDigit())
                .foregroundStyle(hearth.text)
        }
        .accessibilityElement(children: .combine)
    }

    private func sessionTotals() -> (gotIt: Int, again: Int, mastered: Int) {
        var gotIt = 0
        var again = 0
        var mastered = 0
        for review in session.graded {
            switch review.grade {
            case .gotIt: gotIt += 1
            case .again: again += 1
            case .mastered: mastered += 1
            }
        }
        return (gotIt, again, mastered)
    }

    private var emptyView: some View {
        VStack(spacing: 12) {
            Spacer()
            Image(systemName: "tray")
                .font(.hearthUI(40))
                .foregroundStyle(hearth.textSecondary)
                .accessibilityHidden(true)
            Text(session.mode == .scheduled ? "Nothing to review right now." : "Nothing to practice.")
                .font(.hearthDisplay(20, weight: .semibold))
                .foregroundStyle(hearth.text)
            Text(
                session.mode == .scheduled
                    ? "Keep words while reading, or come back when some are due."
                    : "Pick a word or a book from the vocabulary page to practice."
            )
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .multilineTextAlignment(.center)
            .padding(.horizontal, 40)
            QuietButton(title: "Close") { dismiss() }
                .padding(.top, 8)
            Spacer()
        }
    }
}
