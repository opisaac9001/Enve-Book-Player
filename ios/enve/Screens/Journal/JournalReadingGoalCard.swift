#if os(iOS)
import SwiftUI

extension ReadingGoalLedger {
    static func load(session: ProfileSession, calendar: Calendar = .current) async -> ReadingGoalLedger {
        let listening = await session.listeningStats.currentSnapshot()
        let reading = await session.readingStats.currentSnapshot()
        let listeningSessions = await session.historyStore.loadListeningSessions()
        let readingSessions = await session.historyStore.loadReadingSessions()
        return ReadingGoalLedger(
            reading: reading.dailySecondsRead,
            listening: listening.dailySeconds,
            overlap: overlap(reading: readingSessions, listening: listeningSessions, calendar: calendar)
        )
    }
}

enum JournalReadingGoalSlot: String, Identifiable {
    case primary, secondary

    var id: String { rawValue }
}

struct JournalReadingGoalCard: View {
    let store: ReadingGoalStore
    let ledger: ReadingGoalLedger

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.scenePhase) private var scenePhase
    @State private var activatedAt = Date.now
    @State private var editing: JournalReadingGoalSlot?

    var body: some View {
        Group {
            if store.targetMinutes == nil {
                offCard
            } else {
                TimelineView(.everyMinute) { context in
                    VStack(spacing: 16) {
                        if let progress = store.progress(ledger: ledger, on: context.date) {
                            goalCard(progress, slot: .primary)
                        }
                        if let progress = store.secondaryProgress(ledger: ledger, on: context.date) {
                            goalCard(progress, slot: .secondary)
                        }
                    }
                }
                .id(activatedAt)
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { activatedAt = .now }
        }
        .task(id: reminderFingerprint) {
            guard store.reminderMinute != nil else { return }
            await store.reconcileReminders(ledger: ledger)
        }
        .sheet(item: $editing) { slot in
            JournalReadingGoalEditor(store: store, slot: slot)
                .enveEnvironment()
        }
    }

    private var reminderFingerprint: String {
        let secondary = store.secondaryGoal.map { goal in
            "\(goal.period.rawValue)-\(goal.minutes)-\(goal.activity.rawValue)"
        }
        let weekdays = store.activeWeekdays.sorted().map { String($0) }.joined(separator: ",")
        let paused = store.pausedThrough().map { ReadingGoalStore.dayKey(for: $0, calendar: .current) }
        let fields: [String] = [
            store.reminderMinute.map { String($0) } ?? "off",
            store.targetMinutes.map { String($0) } ?? "none",
            store.period.rawValue,
            store.activity.rawValue,
            secondary ?? "single",
            weekdays,
            paused ?? "active",
            store.progress(ledger: ledger)?.isComplete == true ? "met" : "open",
            store.secondaryProgress(ledger: ledger)?.isComplete == true ? "met" : "open",
            ReadingGoalStore.dayKey(for: activatedAt, calendar: .current),
        ]
        return fields.joined(separator: "|")
    }

    private var offCard: some View {
        JournalCard("Reading goal") {
            Text("Give each day, week or month a few quiet minutes in a book.")
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
            Text(ledgerNote(store.activity))
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            QuietButton(title: "Set a goal", systemImage: "target") { editing = .primary }
        }
    }

    private func goalCard(_ progress: ReadingGoalProgress, slot: JournalReadingGoalSlot) -> some View {
        let summary = progress.isComplete
            ? "\(minutesPhrase(progress.completedMinutes)) \(activityVerb(progress.activity))"
            : "\(progress.completedMinutes) of \(minutesPhrase(progress.targetMinutes))"
        let title = cardTitle(progress)
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 12))
        return JournalCard(title) {
            layout {
                Text(summary)
                    .font(.hearthDisplay(24, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .accessibilityHidden(true)
                Spacer(minLength: 0)
                Button { editing = slot } label: {
                    Text("Edit")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel("Edit \(title.lowercased())")
            }
            ProgressView(value: progress.fraction)
                .tint(hearth.ember)
                .accessibilityLabel(title)
                .accessibilityValue(summary)
            Text(statusText(progress))
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            if slot == .primary, let paused = store.pausedThrough() {
                pausedRow(through: paused)
            }
            if progress.activity != .reading || progress.breakdown.listeningSeconds > 0 {
                breakdown(progress.breakdown, period: progress.period)
            }
            weekStrip(progress.week, period: progress.period)
                .padding(.top, 2)
            if let streak = streakText(progress) {
                Text(streak)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            Text("\(compactDuration(progress.weekSeconds)) this week · \(compactDuration(progress.monthSeconds)) this month · \(compactDuration(progress.yearSeconds)) this year")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityLabel("Recorded \(activityNoun(progress.activity)) time: \(spokenDuration(progress.weekSeconds)) this week, \(spokenDuration(progress.monthSeconds)) this month, \(spokenDuration(progress.yearSeconds)) this year")
            Text(ledgerNote(progress.activity))
                .font(.hearthCaption)
                .foregroundStyle(hearth.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
            if slot == .primary, store.secondaryGoal == nil {
                Button { editing = .secondary } label: {
                    Label("Add another goal", systemImage: "plus")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityHint("Track reading and listening with separate targets")
            }
        }
        .contextMenu {
            if store.pausedThrough() == nil {
                Button("Skip today", systemImage: "pause.circle") { store.pause(days: 1) }
                Button("Pause for a week", systemImage: "pause.circle") { store.pause(days: 7) }
            }
        }
        .accessibilityAction(named: "Skip today") { store.pause(days: 1) }
        .accessibilityAction(named: "Pause for a week") { store.pause(days: 7) }
    }

    private func pausedRow(through date: Date) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Image(systemName: "pause.fill")
                .font(.hearthUI(11, weight: .semibold))
                .foregroundStyle(hearth.textSecondary)
                .accessibilityHidden(true)
            Text("Paused through \(date.formatted(.dateTime.weekday(.wide).month(.abbreviated).day())).")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            Button { store.resume() } label: {
                Text("Resume")
                    .font(.hearthUI(13, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Resume reading goal")
        }
    }

    private func breakdown(_ breakdown: ReadingGoalBreakdown, period: ReadingGoalPeriod) -> some View {
        var parts = [
            "Reading \(compactDuration(breakdown.readingSeconds))",
            "Listening \(compactDuration(breakdown.listeningSeconds))",
        ]
        var spoken = "\(spokenDuration(breakdown.readingSeconds)) reading, \(spokenDuration(breakdown.listeningSeconds)) listening"
        if breakdown.sharedSeconds >= 60 {
            parts.append("\(compactDuration(breakdown.sharedSeconds)) at once, counted once")
            spoken += ", \(spokenDuration(breakdown.sharedSeconds)) of both at once, counted once"
        }
        return Text(parts.joined(separator: " · "))
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityLabel("Time \(periodPhrase(period)): \(spoken)")
    }

    private func weekStrip(_ week: [ReadingGoalDay], period: ReadingGoalPeriod) -> some View {
        HStack(spacing: 0) {
            ForEach(week, id: \.date) { day in
                VStack(spacing: 5) {
                    Text(day.date.formatted(.dateTime.weekday(.narrow)))
                        .font(.hearthUI(10, weight: .medium))
                        .foregroundStyle(Calendar.current.isDateInToday(day.date) ? hearth.ember : hearth.textTertiary)
                    mark(for: day.state)
                        .frame(width: 12, height: 12)
                }
                .frame(maxWidth: .infinity)
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("This week")
        .accessibilityValue(weekDescription(week, period: period))
    }

    @ViewBuilder
    private func mark(for state: ReadingGoalDay.State) -> some View {
        switch state {
        case .met:
            Circle().fill(hearth.ember)
        case .pending:
            Circle().strokeBorder(hearth.ember, lineWidth: 1.5)
        case .missed:
            Circle().strokeBorder(hearth.hairline, lineWidth: 1.5)
        case .rest:
            Image(systemName: "moon.fill")
                .font(.hearthUI(10, weight: .semibold))
                .foregroundStyle(hearth.textSecondary)
        case .paused:
            Image(systemName: "pause.fill")
                .font(.hearthUI(9, weight: .semibold))
                .foregroundStyle(hearth.textSecondary)
        case .skipped:
            Capsule().fill(hearth.hairline).frame(width: 8, height: 2)
        case .inactive:
            Circle().fill(hearth.hairline).frame(width: 4, height: 4)
        case .future:
            Circle().strokeBorder(hearth.hairline, style: StrokeStyle(lineWidth: 1, dash: [2, 2]))
        }
    }

    private func weekDescription(_ week: [ReadingGoalDay], period: ReadingGoalPeriod) -> String {
        week.map { day in
            let name = day.date.formatted(.dateTime.weekday(.wide))
            switch day.state {
            case .met: return period == .day ? "\(name), goal met" : "\(name), time recorded"
            case .rest: return "\(name), rest day"
            case .missed: return "\(name), not met"
            case .pending: return "\(name), in progress"
            case .paused: return "\(name), paused"
            case .skipped: return "\(name), not a goal day"
            case .inactive: return period == .day ? "\(name), no goal" : "\(name), no time recorded"
            case .future: return "\(name), upcoming"
            }
        }
        .joined(separator: ", ")
    }

    private func statusText(_ progress: ReadingGoalProgress) -> String {
        if progress.isComplete {
            return "\(progress.targetMinutes)-minute goal reached \(periodPhrase(progress.period))."
        }
        let remaining = "\(minutesPhrase(progress.remainingMinutes)) to go \(periodPhrase(progress.period))."
        guard progress.period != .day, progress.remainingActiveDays > 1 else { return remaining }
        let pace = Int(ceil(Double(progress.remainingMinutes) / Double(progress.remainingActiveDays)))
        return "\(remaining) About \(minutesPhrase(pace)) a day over \(progress.remainingActiveDays) goal days."
    }

    private func streakText(_ progress: ReadingGoalProgress) -> String? {
        guard progress.streak > 0 else { return nil }
        switch progress.period {
        case .day:
            let days = progress.streak == 1 ? "1-day streak" : "\(progress.streak)-day streak"
            guard let rest = progress.week.first(where: { $0.state == .rest }) else { return days }
            return "\(days) · rested \(rest.date.formatted(.dateTime.weekday(.wide)))"
        case .week:
            return progress.streak == 1 ? "1 week kept" : "\(progress.streak) weeks in a row"
        case .month:
            return progress.streak == 1 ? "1 month kept" : "\(progress.streak) months in a row"
        }
    }

    private func cardTitle(_ progress: ReadingGoalProgress) -> String {
        let kind = switch (store.secondaryGoal == nil, progress.activity) {
        case (true, _): ""
        case (false, .reading): "reading "
        case (false, .listening): "listening "
        case (false, .combined): "reading & listening "
        }
        return switch progress.period {
        case .day: "Today's \(kind)goal"
        case .week: "This week's \(kind)goal"
        case .month: "This month's \(kind)goal"
        }
    }
}

private struct JournalReadingGoalEditor: View {
    let store: ReadingGoalStore
    let slot: JournalReadingGoalSlot

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var period: ReadingGoalPeriod
    @State private var minutes: Int
    @State private var activity: ReadingGoalActivity
    @State private var weekdays: Set<Int>
    @State private var remindsDaily: Bool
    @State private var reminderTime: Date
    @State private var reminderDenied = false
    @State private var saving = false

    init(store: ReadingGoalStore, slot: JournalReadingGoalSlot) {
        self.store = store
        self.slot = slot
        let period: ReadingGoalPeriod
        let minutes: Int?
        let activity: ReadingGoalActivity
        switch slot {
        case .primary:
            period = store.targetMinutes == nil ? .day : store.period
            minutes = store.targetMinutes
            activity = store.activity
        case .secondary:
            period = store.secondaryGoal?.period ?? .week
            minutes = store.secondaryGoal?.minutes
            activity = store.secondaryGoal?.activity ?? (store.activity == .listening ? .reading : .listening)
        }
        _period = State(initialValue: period)
        _minutes = State(initialValue: minutes ?? ReadingGoalStore.suggestedGoalMinutes(for: period))
        _activity = State(initialValue: activity)
        _weekdays = State(initialValue: store.activeWeekdays)
        _remindsDaily = State(initialValue: store.reminderMinute != nil)
        let minute = store.reminderMinute ?? 20 * 60
        _reminderTime = State(initialValue: Calendar.current.date(
            bySettingHour: minute / 60, minute: minute % 60, second: 0, of: .now) ?? .now)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                VStack(alignment: .leading, spacing: 6) {
                    Overline(slot == .primary ? "Reading goal" : "Another goal")
                    Text(headline)
                        .font(.hearthDisplay(24, weight: .semibold))
                        .foregroundStyle(hearth.text)
                }
                .padding(.top, 24)

                section("Goal length") {
                    chipRow {
                        ForEach(ReadingGoalPeriod.allCases, id: \.self) { option in
                            HearthChip(title: periodTitle(option), isSelected: period == option) { select(option) }
                        }
                    }
                }

                section("Counts") {
                    chipRow {
                        ForEach(activityOptions, id: \.self) { option in
                            HearthChip(title: activityTitle(option), isSelected: activity == option) { activity = option }
                        }
                    }
                    Text(ledgerNote(activity))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    if let taken = takenActivity {
                        Text("\(activityTitle(taken)) already has its own goal. Each goal keeps its own target and streak.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textTertiary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                JournalCard {
                    Stepper(value: $minutes, in: ReadingGoalStore.goalMinuteRange(for: period), step: stepSize) {
                        Text(minutesPhrase(minutes))
                            .font(.hearthDisplay(22, weight: .semibold))
                            .foregroundStyle(hearth.text)
                    }
                    .accessibilityLabel(headline)
                    .accessibilityValue(minutesPhrase(minutes))
                }

                chipRow {
                    ForEach(presets, id: \.self) { value in
                        HearthChip(title: presetTitle(value), isSelected: minutes == value) { minutes = value }
                            .accessibilityLabel(minutesPhrase(value))
                    }
                }

                if slot == .secondary {
                    Text("Goal days, the reminder and pauses are shared with your first goal. A reminder is skipped only once every goal is met.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                } else {
                    sharedSettings
                }

                Text("Changes start today.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)

                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) { actions }
                    VStack(alignment: .leading, spacing: 12) { actions }
                }

                if isExistingGoal {
                    Button {
                        switch slot {
                        case .primary: store.turnOffPrimaryGoal()
                        case .secondary: store.setSecondaryGoal(nil)
                        }
                        dismiss()
                    } label: {
                        Text(store.secondaryGoal == nil ? "Turn off reading goal" : "Remove this goal")
                            .font(.hearthUI(15, weight: .medium))
                            .foregroundStyle(hearth.textSecondary)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableStyle())
                }
            }
            .padding(.horizontal, 24)
            .padding(.bottom, 32)
        }
        .scrollIndicators(.hidden)
        .presentationDetents([.medium, .large])
        .hearthPresentationBackground()
    }

    @ViewBuilder
    private var sharedSettings: some View {
        section("Goal days") {
            HStack(spacing: 6) {
                ForEach(orderedWeekdays, id: \.self) { weekday in
                    weekdayToggle(weekday)
                }
            }
            .dynamicTypeSize(...DynamicTypeSize.accessibility2)
            Text(period == .day
                ? "Days you leave out don't count against your streak. Each Monday through Sunday, one rest day keeps your streak going."
                : "Goal days set your daily pace and when reminders arrive.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }

        section("Reminder") {
            Toggle(isOn: $remindsDaily) {
                Text("Remind me on goal days")
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
            }
            .tint(hearth.ember)
            if remindsDaily {
                DatePicker("Time", selection: $reminderTime, displayedComponents: .hourAndMinute)
                    .font(.hearthUI(15))
                    .foregroundStyle(hearth.text)
                    .tint(hearth.ember)
            }
            Text(reminderDenied
                ? "Notifications are off for Enve. Allow them in Settings to get goal reminders."
                : "A local notification on this device. It's skipped once every goal is met and while goals are paused.")
                .font(.hearthCaption)
                .foregroundStyle(reminderDenied ? hearth.ember : hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }

        if store.targetMinutes != nil {
            section("Pause") {
                if let paused = store.pausedThrough() {
                    Text("Paused through \(paused.formatted(.dateTime.weekday(.wide).month(.abbreviated).day())). Paused days don't break your streak.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    QuietButton(title: "Resume now", systemImage: "play.fill") { store.resume() }
                } else {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 12) { pauseButtons }
                        VStack(alignment: .leading, spacing: 12) { pauseButtons }
                    }
                }
            }
        }
    }

    private var isExistingGoal: Bool {
        slot == .primary ? store.targetMinutes != nil : store.secondaryGoal != nil
    }

    private var takenActivity: ReadingGoalActivity? {
        switch slot {
        case .primary: store.secondaryGoal?.activity
        case .secondary: store.activity
        }
    }

    private var activityOptions: [ReadingGoalActivity] {
        ReadingGoalActivity.allCases.filter { $0 != takenActivity }
    }

    private var headline: String {
        switch period {
        case .day: "Minutes a day"
        case .week: "Minutes a week"
        case .month: "Minutes a month"
        }
    }

    private var stepSize: Int {
        switch period {
        case .day: 1
        case .week: 10
        case .month: 30
        }
    }

    private var presets: [Int] {
        switch period {
        case .day: [10, 20, 30, 60]
        case .week: [60, 150, 300, 600]
        case .month: [300, 600, 1200, 1800]
        }
    }

    private var orderedWeekdays: [Int] {
        let first = Calendar.current.firstWeekday
        return (0..<7).map { (first - 1 + $0) % 7 + 1 }
    }

    private func select(_ option: ReadingGoalPeriod) {
        guard option != period else { return }
        period = option
        let saved = switch slot {
        case .primary: store.targetMinutes.flatMap { store.period == option ? $0 : nil }
        case .secondary: store.secondaryGoal.flatMap { $0.period == option ? $0.minutes : nil }
        }
        minutes = saved ?? ReadingGoalStore.suggestedGoalMinutes(for: option)
    }

    private func weekdayToggle(_ weekday: Int) -> some View {
        let isOn = weekdays.contains(weekday)
        let symbols = Calendar.current.veryShortStandaloneWeekdaySymbols
        let names = Calendar.current.standaloneWeekdaySymbols
        return Button {
            if isOn {
                guard weekdays.count > 1 else { return }
                weekdays.remove(weekday)
            } else {
                weekdays.insert(weekday)
            }
        } label: {
            Text(symbols[weekday - 1])
                .font(.hearthUI(14, weight: .semibold))
                .foregroundStyle(isOn ? HearthPalette.readableForeground(on: hearth.ember, dark: hearth.onEmber) : hearth.textSecondary)
                .frame(maxWidth: .infinity, minHeight: 44)
                .background {
                    Circle()
                        .fill(isOn ? hearth.ember : hearth.bgElevated)
                        .overlay { Circle().strokeBorder(isOn ? .clear : hearth.hairline, lineWidth: 1) }
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(names[weekday - 1])
        .accessibilityValue(isOn ? "Goal day" : "Off")
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    @ViewBuilder
    private var pauseButtons: some View {
        QuietButton(title: "Skip today", systemImage: "pause.circle") {
            store.pause(days: 1)
            dismiss()
        }
        QuietButton(title: "Pause for a week", systemImage: "pause.circle") {
            store.pause(days: 7)
            dismiss()
        }
    }

    @ViewBuilder
    private var actions: some View {
        QuietButton(title: "Cancel") { dismiss() }
        EmberButton(title: saving ? "Saving…" : "Save") {
            guard !saving else { return }
            if slot == .secondary {
                store.setSecondaryGoal(ReadingGoalTarget(period: period, minutes: minutes, activity: activity))
                dismiss()
                return
            }
            saving = true
            Task {
                defer { saving = false }
                guard await applyReminder() else {
                    reminderDenied = true
                    return
                }
                store.setGoal(period: period, minutes: minutes)
                store.setActivity(activity)
                if weekdays != store.activeWeekdays { store.setActiveWeekdays(weekdays) }
                dismiss()
            }
        }
        .disabled(saving)
    }

    private func applyReminder() async -> Bool {
        guard remindsDaily else {
            if store.reminderMinute != nil { await store.disableReminder() }
            return true
        }
        let time = Calendar.current.dateComponents([.hour, .minute], from: reminderTime)
        let minute = (time.hour ?? 0) * 60 + (time.minute ?? 0)
        guard minute != store.reminderMinute else { return true }
        return await store.enableReminder(hour: minute / 60, minute: minute % 60)
    }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Overline(title)
            content()
        }
    }

    private func chipRow<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) { content() }
            VStack(alignment: .leading, spacing: 8) { content() }
        }
    }

    private func presetTitle(_ minutes: Int) -> String {
        minutes >= 60 && minutes % 60 == 0 ? "\(minutes / 60) hr" : "\(minutes) min"
    }

    private func periodTitle(_ period: ReadingGoalPeriod) -> String {
        switch period {
        case .day: "Daily"
        case .week: "Weekly"
        case .month: "Monthly"
        }
    }

    private func activityTitle(_ activity: ReadingGoalActivity) -> String {
        switch activity {
        case .reading: "Reading"
        case .listening: "Listening"
        case .combined: "Both"
        }
    }
}

private func ledgerNote(_ activity: ReadingGoalActivity) -> String {
    switch activity {
    case .reading: "Counts recorded ebook reading time, separate from listening. Updates as your reading is saved."
    case .listening: "Counts recorded listening time, including podcasts. Updates as your listening is saved."
    case .combined: "Counts reading and listening together. Time spent reading along while listening counts once."
    }
}

private func activityNoun(_ activity: ReadingGoalActivity) -> String {
    switch activity {
    case .reading: "ebook"
    case .listening: "listening"
    case .combined: "reading and listening"
    }
}

private func activityVerb(_ activity: ReadingGoalActivity) -> String {
    switch activity {
    case .reading: "read"
    case .listening: "listened"
    case .combined: "spent"
    }
}

private func periodPhrase(_ period: ReadingGoalPeriod) -> String {
    switch period {
    case .day: "today"
    case .week: "this week"
    case .month: "this month"
    }
}

private func minutesPhrase(_ minutes: Int) -> String {
    minutes == 1 ? "1 minute" : "\(minutes) minutes"
}

private func compactDuration(_ seconds: TimeInterval) -> String {
    let totalMinutes = Int(seconds / 60)
    let hours = totalMinutes / 60
    let minutes = totalMinutes % 60
    if hours == 0 { return "\(minutes)m" }
    return minutes == 0 ? "\(hours)h" : "\(hours)h \(minutes)m"
}

private func spokenDuration(_ seconds: TimeInterval) -> String {
    let totalMinutes = Int(seconds / 60)
    let hours = totalMinutes / 60
    let minutes = totalMinutes % 60
    if hours == 0 { return minutesPhrase(minutes) }
    let hoursPhrase = hours == 1 ? "1 hour" : "\(hours) hours"
    return minutes == 0 ? hoursPhrase : "\(hoursPhrase) \(minutesPhrase(minutes))"
}
#endif
