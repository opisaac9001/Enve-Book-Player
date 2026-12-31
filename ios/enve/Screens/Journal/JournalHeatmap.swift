import SwiftUI

struct JournalHeatmap: View {
    let daily: [String: TimeInterval]
    let width: CGFloat
    var selection: Date?
    var onSelect: ((Date) -> Void)?

    @Environment(\.hearth) private var hearth

    static let weeks = 52
    private static let gap: CGFloat = 2

    private struct Cell {
        let date: Date
        let intensity: Double
    }

    var body: some View {
        let cell = max(1, (width - CGFloat(Self.weeks - 1) * Self.gap) / CGFloat(Self.weeks))
        let height = cell * 7 + Self.gap * 6
        let grid = Self.grid(daily: daily)
        let selected = selection.map { Calendar.current.startOfDay(for: $0) }

        Canvas { context, _ in
            for (week, column) in grid.enumerated() {
                for (day, item) in column.enumerated() {
                    guard let item else { continue }
                    let rect = CGRect(
                        x: CGFloat(week) * (cell + Self.gap),
                        y: CGFloat(day) * (cell + Self.gap),
                        width: cell,
                        height: cell
                    )
                    let path = Path(roundedRect: rect, cornerRadius: cell * 0.28)
                    if item.intensity > 0 {
                        context.fill(path, with: .color(hearth.ember.opacity(0.16 + 0.84 * item.intensity)))
                    } else {
                        context.fill(path, with: .color(hearth.hairline))
                    }
                    if item.date == selected {
                        context.stroke(path, with: .color(hearth.text), lineWidth: 1.5)
                    }
                }
            }
        }
        .frame(width: max(1, width), height: height)
        .contentShape(Rectangle())
        .gesture(
            SpatialTapGesture().onEnded { tap in
                let week = Int(tap.location.x / (cell + Self.gap)), day = Int(tap.location.y / (cell + Self.gap))
                guard grid.indices.contains(week), grid[week].indices.contains(day), let item = grid[week][day] else { return }
                onSelect?(item.date)
            },
            isEnabled: onSelect != nil
        )
        // The month calendar below offers the same days as labelled buttons.
        .accessibilityHidden(true)
    }

    private static func grid(daily: [String: TimeInterval]) -> [[Cell?]] {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now)
        let weekStart = calendar.dateInterval(of: .weekOfYear, for: today)?.start ?? today
        guard let gridStart = calendar.date(byAdding: .weekOfYear, value: -(weeks - 1), to: weekStart) else {
            return []
        }

        var seconds: [[(date: Date, seconds: TimeInterval)?]] = []
        for week in 0..<weeks {
            var column: [(date: Date, seconds: TimeInterval)?] = []
            for day in 0..<7 {
                guard let date = calendar.date(byAdding: .day, value: week * 7 + day, to: gridStart),
                    date <= today
                else {
                    column.append(nil)
                    continue
                }
                column.append((date, daily[JournalStats.dayKey(for: date), default: 0]))
            }
            seconds.append(column)
        }

        let active = seconds.flatMap { $0 }.compactMap { $0?.seconds }.filter { $0 > 0 }.sorted()
        let cap = active.isEmpty ? 60 : max(active[Int(Double(active.count - 1) * 0.9)], 60)
        return seconds.map { column in
            column.map { value in value.map { Cell(date: $0.date, intensity: min($0.seconds / cap, 1)) } }
        }
    }
}
