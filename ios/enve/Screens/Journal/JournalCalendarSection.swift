#if os(iOS)
import SwiftUI

struct JournalCalendarSection: View {
    let data: JournalCalendarData
    let goals: ReadingGoalStore
    @Binding var month: Date
    @Binding var selection: Date?

    @Environment(\.hearth) private var hearth

    private var local: Calendar { JournalCalendarPolicy.gridCalendar(.current) }

    var body: some View {
        let calendar = local
        let today = calendar.startOfDay(for: .now)
        let grid = JournalCalendarPolicy.monthGrid(month, calendar: calendar)
        let dates = grid.compactMap { $0 }
        let goalStates = Dictionary(
            goals.days(ledger: data.ledger, from: dates[0], count: dates.count, calendar: calendar)
                .map { (ReadingGoalStore.dayKey(for: $0.date, calendar: calendar), $0.state) },
            uniquingKeysWith: { first, _ in first }
        )
        let days = dates.map { data.day($0, goal: goalStates[ReadingGoalStore.dayKey(for: $0, calendar: calendar)], calendar: calendar) }
        let cap = max(days.map { $0.readingSeconds + $0.listeningSeconds }.max() ?? 0, 60)
        let leading = grid.count - dates.count

        VStack(alignment: .leading, spacing: 14) {
            pager(calendar: calendar, today: today)

            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: 7), spacing: 4) {
                ForEach(JournalCalendarPolicy.weekdayOrder(calendar: calendar), id: \.self) { weekday in
                    Text(calendar.veryShortStandaloneWeekdaySymbols[weekday - 1])
                        .font(.hearthUI(11, weight: .semibold))
                        .foregroundStyle(hearth.textTertiary)
                        .frame(maxWidth: .infinity)
                        .accessibilityHidden(true)
                }
                ForEach(0..<leading, id: \.self) { _ in
                    Color.clear.frame(height: 44).accessibilityHidden(true)
                }
                ForEach(days, id: \.key) { day in
                    dayCell(day, cap: cap, today: today, calendar: calendar)
                }
            }

            legend

            if let selection, calendar.isDate(selection, equalTo: month, toGranularity: .month),
               let day = days.first(where: { calendar.isDate($0.date, inSameDayAs: selection) }) {
                JournalDayDetail(day: day, isFuture: day.date > today, calendar: calendar)
            }
        }
    }

    private func pager(calendar: Calendar, today: Date) -> some View {
        let current = JournalCalendarPolicy.monthStart(containing: today, calendar: calendar)
        let earliest = data.ledger.dayKeys.min().flatMap { key -> Date? in
            let parts = key.split(separator: "-").compactMap { Int($0) }
            return parts.count == 3 ? calendar.date(from: DateComponents(year: parts[0], month: parts[1])) : nil
        } ?? current
        let lastClubDate = data.clubDates.values.flatMap { $0 }.map(\.dueAt).max()
        let latest = max(current, lastClubDate.map { JournalCalendarPolicy.monthStart(containing: $0, calendar: calendar) } ?? current)
        var style = Date.FormatStyle.dateTime.month(.wide).year()
        style.calendar = calendar
        style.timeZone = calendar.timeZone

        return HStack(spacing: 4) {
            Text(month.formatted(style))
                .font(.hearthDisplay(20, weight: .semibold))
                .foregroundStyle(hearth.text)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 8)
            if month != current {
                Button("Today") { show(current, selecting: today) }
                    .font(.hearthUI(13, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .frame(minWidth: 44, minHeight: 44)
            }
            step("chevron.left", label: "Previous month", enabled: month > min(earliest, current)) {
                show(calendar.date(byAdding: .month, value: -1, to: month)!, selecting: nil)
            }
            step("chevron.right", label: "Next month", enabled: month < latest) {
                show(calendar.date(byAdding: .month, value: 1, to: month)!, selecting: nil)
            }
        }
    }

    private func step(_ glyph: String, label: String, enabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: glyph)
                .font(.hearthUI(15, weight: .semibold))
                .foregroundStyle(enabled ? hearth.text : hearth.textTertiary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .disabled(!enabled)
        .accessibilityLabel(label)
    }

    private func show(_ next: Date, selecting day: Date?) {
        PlatformHaptics.selection()
        month = next
        selection = day
    }

    private func dayCell(_ day: JournalDayActivity, cap: TimeInterval, today: Date, calendar: Calendar) -> some View {
        let isSelected = selection.map { calendar.isDate($0, inSameDayAs: day.date) } ?? false
        let isFuture = day.date > today
        let total = day.readingSeconds + day.listeningSeconds
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        return Button {
            PlatformHaptics.selection()
            selection = isSelected ? nil : day.date
        } label: {
            VStack(spacing: 4) {
                Text(String(calendar.component(.day, from: day.date)))
                    .font(.hearthUI(14, weight: day.date == today ? .bold : .regular))
                    .foregroundStyle(isFuture ? hearth.textTertiary : hearth.text)
                HStack(spacing: 3) {
                    Circle().fill(day.readingSeconds > 0 ? hearth.ember : .clear).frame(width: 5, height: 5)
                    Circle().fill(day.listeningSeconds > 0 ? hearth.wood : .clear).frame(width: 5, height: 5)
                }
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(shape.fill(total > 0 ? hearth.ember.opacity(0.08 + 0.22 * min(total / cap, 1)) : hearth.bgElevated))
            .overlay(shape.strokeBorder(isSelected ? hearth.text : (day.date == today ? hearth.outline : .clear), lineWidth: isSelected ? 2 : 1))
            .overlay(alignment: .topTrailing) {
                if !day.completed.isEmpty || !day.clubDates.isEmpty {
                    Image(systemName: day.completed.isEmpty ? "person.2.fill" : "checkmark.seal.fill")
                        .font(.hearthUI(8))
                        .foregroundStyle(hearth.textSecondary)
                        .padding(3)
                }
            }
            .contentShape(shape)
        }
        .buttonStyle(PressableStyle())
        .disabled(isFuture && day.clubDates.isEmpty)
        .accessibilityLabel(JournalDayDetail.title(day.date, calendar: calendar))
        .accessibilityValue(JournalDayDetail.summary(day, isFuture: isFuture))
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private var legend: some View {
        HStack(spacing: 14) {
            legendItem("Reading", color: hearth.ember)
            legendItem("Listening", color: hearth.wood)
        }
        .accessibilityHidden(true)
    }

    private func legendItem(_ label: String, color: Color) -> some View {
        HStack(spacing: 5) {
            Circle().fill(color).frame(width: 6, height: 6)
            Text(label)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
    }
}

struct JournalDayDetail: View {
    let day: JournalDayActivity
    let isFuture: Bool
    let calendar: Calendar

    @Environment(\.hearth) private var hearth

    var body: some View {
        JournalCard(Self.title(day.date, calendar: calendar)) {
            if day.isEmpty {
                Text(isFuture ? "Nothing planned for this day." : "Nothing recorded this day.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
            }
            if day.readingSeconds > 0 || day.listeningSeconds > 0 {
                HStack(alignment: .firstTextBaseline, spacing: 16) {
                    stat(day.readingSeconds, label: "Reading")
                    stat(day.listeningSeconds, label: "Listening")
                }
            }
            if let goal = Self.goalText(day.goal) {
                Label(goal, systemImage: "target")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            ForEach(day.titles) { title in
                VStack(alignment: .leading, spacing: 2) {
                    Text(title.title)
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                    Text(Self.split(reading: title.readingSeconds, listening: title.listeningSeconds))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                .accessibilityElement(children: .combine)
            }
            if day.unavailableSeconds > 0 {
                Text("\(HearthFormat.duration(day.unavailableSeconds)) with titles no longer in your library")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            ForEach(day.completed) { book in
                Label("Finished \(book.title)", systemImage: "checkmark.seal")
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.text)
            }
            ForEach(day.clubDates) { date in
                Label("\(date.club): \(date.label), due \(date.dueAt.formatted(date: .omitted, time: .shortened))", systemImage: "person.2")
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func stat(_ seconds: TimeInterval, label: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(HearthFormat.duration(seconds))
                .font(.hearthDisplay(24, weight: .semibold))
                .foregroundStyle(hearth.text)
            Overline(label)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    static func title(_ date: Date, calendar: Calendar) -> String {
        var style = Date.FormatStyle.dateTime.weekday(.wide).month(.wide).day()
        style.calendar = calendar
        style.timeZone = calendar.timeZone
        return date.formatted(style)
    }

    static func summary(_ day: JournalDayActivity, isFuture: Bool) -> String {
        var parts: [String] = []
        if day.readingSeconds > 0 { parts.append("Reading \(HearthFormat.duration(day.readingSeconds))") }
        if day.listeningSeconds > 0 { parts.append("Listening \(HearthFormat.duration(day.listeningSeconds))") }
        if !day.completed.isEmpty { parts.append(day.completed.count == 1 ? "1 book finished" : "\(day.completed.count) books finished") }
        if !day.clubDates.isEmpty { parts.append(day.clubDates.count == 1 ? "1 club date" : "\(day.clubDates.count) club dates") }
        if let goal = goalText(day.goal) { parts.append(goal) }
        if parts.isEmpty { return isFuture ? "Nothing planned" : "Nothing recorded" }
        return parts.joined(separator: ", ")
    }

    static func goalText(_ state: ReadingGoalDay.State?) -> String? {
        switch state {
        case .met: "Goal met"
        case .rest: "Rest day, streak kept"
        case .missed: "Goal missed"
        case .pending: "Goal still open"
        case .paused: "Goal paused"
        case .skipped: "Not a goal day"
        case .inactive, .future, nil: nil
        }
    }

    private static func split(reading: TimeInterval, listening: TimeInterval) -> String {
        [reading > 0 ? "Read \(HearthFormat.duration(reading))" : nil, listening > 0 ? "Listened \(HearthFormat.duration(listening))" : nil]
            .compactMap { $0 }
            .joined(separator: " · ")
    }
}

struct JournalWeekHabits: View {
    let habits: [JournalWeekdayHabit]

    @Environment(\.hearth) private var hearth

    private var symbols: (short: [String], full: [String]) {
        let calendar = JournalCalendarPolicy.gridCalendar(.current)
        return (calendar.veryShortStandaloneWeekdaySymbols, calendar.standaloneWeekdaySymbols)
    }

    var body: some View {
        let names = symbols
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .bottom, spacing: 8) {
                ForEach(habits) { habit in
                    VStack(spacing: 6) {
                        Capsule()
                            .fill(habit.activeDays > 0 ? hearth.ember.opacity(0.3 + 0.7 * habit.share) : hearth.hairline)
                            .frame(height: 6 + 34 * habit.share)
                            .frame(maxHeight: 40, alignment: .bottom)
                        Text(names.short[habit.weekday - 1])
                            .font(.hearthUI(11, weight: .semibold))
                            .foregroundStyle(hearth.textTertiary)
                    }
                    .frame(maxWidth: .infinity)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(names.full[habit.weekday - 1])
                    .accessibilityValue("\(habit.activeDays) of the last \(habit.weeks) weeks, \(HearthFormat.duration(habit.averageSeconds)) on average")
                }
            }
            if let favorite = habits.max(by: { $0.activeDays == $1.activeDays ? $0.averageSeconds < $1.averageSeconds : $0.activeDays < $1.activeDays }),
               favorite.activeDays > 0 {
                Text("Most often on \(names.full[favorite.weekday - 1]), \(favorite.activeDays) of the last \(favorite.weeks) weeks.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}
#endif
