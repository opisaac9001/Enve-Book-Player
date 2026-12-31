#if os(iOS)
import SwiftUI
import UIKit

// Press feedback is an instant dim: the quiet display never animates.
struct QuietPressStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(isEnabled ? (configuration.isPressed ? 0.6 : 1) : 0.4)
    }
}

struct QuietActionButton: View {
    let title: String
    var systemImage: String?
    var prominent = false
    var expands = true
    let action: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
        Button(action: action) {
            HStack(spacing: 8) {
                if let systemImage, !dynamicTypeSize.isAccessibilitySize {
                    Image(systemName: systemImage)
                        .font(.hearthUI(15, weight: .semibold))
                        .accessibilityHidden(true)
                }
                Text(title)
                    .font(.hearthUI(16, weight: .semibold))
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .foregroundStyle(prominent ? hearth.bg : hearth.text)
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .frame(maxWidth: expands ? .infinity : nil, minHeight: 52)
            .background(shape.fill(prominent ? hearth.text : hearth.bgElevated))
            .overlay(shape.strokeBorder(hearth.outline, lineWidth: 1.5))
            .contentShape(shape)
        }
        .buttonStyle(QuietPressStyle())
    }
}

struct QuietBookRow: View {
    let book: Book
    let status: String
    var isPrimary = false
    let action: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
        Button(action: action) {
            VStack(alignment: .leading, spacing: 4) {
                if isPrimary {
                    Overline("Resume", color: hearth.bg)
                }
                Text(book.title)
                    .font(.hearthUI(17, weight: .semibold))
                if let author {
                    Text(author)
                        .font(.hearthCaption)
                }
                Text("\(QuietBookLabel.format(book)) · \(status)")
                    .font(.hearthCaption.weight(.medium))
            }
            .multilineTextAlignment(.leading)
            .fixedSize(horizontal: false, vertical: true)
            .foregroundStyle(isPrimary ? hearth.bg : hearth.text)
            .padding(14)
            .frame(maxWidth: .infinity, minHeight: 52, alignment: .leading)
            .background(shape.fill(isPrimary ? hearth.text : hearth.bgElevated))
            .overlay(shape.strokeBorder(hearth.outline, lineWidth: 1.5))
            .contentShape(shape)
        }
        .buttonStyle(QuietPressStyle())
        .accessibilityLabel(accessibilityLabel)
        .accessibilityHint(isPrimary ? "Resumes this book" : "Opens this book")
    }

    private var author: String? {
        guard let author = book.author, !author.isEmpty else { return nil }
        return author
    }

    private var accessibilityLabel: String {
        ([isPrimary ? "Resume" : nil, book.title, author.map { "by \($0)" }, QuietBookLabel.format(book), status] as [String?])
            .compactMap { $0 }
            .joined(separator: ", ")
    }
}

struct QuietCalendarGrid: View {
    let month: QuietCalendarMonth
    let showsActivity: Bool

    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(month.title)
                .font(.hearthUI(17, weight: .semibold))
                .foregroundStyle(hearth.text)
            Grid(horizontalSpacing: 4, verticalSpacing: 6) {
                GridRow {
                    ForEach(Array(month.weekdaySymbols.enumerated()), id: \.offset) { symbol in
                        Text(symbol.element)
                            .font(.hearthUI(12, weight: .semibold))
                            .lineLimit(1)
                            .minimumScaleFactor(0.5)
                            .foregroundStyle(hearth.text)
                            .frame(maxWidth: .infinity)
                    }
                }
                ForEach(Array(month.weeks.enumerated()), id: \.offset) { week in
                    GridRow {
                        ForEach(Array(week.element.enumerated()), id: \.offset) { cell in
                            dayCell(cell.element)
                        }
                    }
                }
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(month.summary(includingActivity: showsActivity))
    }

    // Shape, not hue, carries the meaning: a filled disc is a day with activity, a square outline is today.
    @ViewBuilder
    private func dayCell(_ day: QuietCalendarMonth.Day?) -> some View {
        if let day {
            let marked = showsActivity && day.isActive
            Text(day.number, format: .number)
                .font(.hearthUI(15, weight: day.isToday ? .bold : .regular))
                .lineLimit(1)
                .minimumScaleFactor(0.5)
                .foregroundStyle(marked ? hearth.bg : hearth.text)
                .frame(maxWidth: .infinity, minHeight: 34)
                .background {
                    if marked {
                        Circle().fill(hearth.text)
                    }
                }
                .overlay {
                    if day.isToday {
                        RoundedRectangle(cornerRadius: 6, style: .continuous)
                            .strokeBorder(hearth.text, lineWidth: 2)
                    }
                }
        } else {
            Color.clear.frame(maxWidth: .infinity, minHeight: 34)
        }
    }
}

struct QuietIdleScreen: View {
    let content: QuietIdleContent
    let art: UIImage?
    let artCaption: String?
    let passage: QuietIdlePassage?
    let onWake: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        Button(action: onWake) {
            VStack(spacing: 24) {
                Spacer(minLength: 0)
                switch content {
                case .art: artContent
                case .calendar: calendarContent
                case .passage: passageContent
                }
                Spacer(minLength: 0)
                Text("Tap to return")
                    .font(.hearthCaption.weight(.medium))
                    .foregroundStyle(hearth.text)
            }
            .padding(32)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(hearth.bg.ignoresSafeArea())
            .contentShape(Rectangle())
        }
        .buttonStyle(QuietPressStyle())
        .accessibilityLabel(accessibilityLabel)
        .accessibilityHint("Returns to the quiet display")
        .accessibilityIdentifier("quiet-idle-screen")
    }

    @ViewBuilder
    private var artContent: some View {
        if let art {
            Image(uiImage: art)
                .resizable()
                .scaledToFit()
                .frame(maxWidth: 420)
                .overlay(Rectangle().strokeBorder(hearth.outline, lineWidth: 1.5))
        }
        if let artCaption {
            Text(artCaption)
                .font(.hearthDisplay(22, weight: .semibold))
                .foregroundStyle(hearth.text)
                .multilineTextAlignment(.center)
                .minimumScaleFactor(0.5)
        }
    }

    private var calendarContent: some View {
        VStack(spacing: 20) {
            Text(Date.now, format: .dateTime.weekday(.wide).month(.wide).day())
                .font(.hearthDisplay(30))
                .foregroundStyle(hearth.text)
                .multilineTextAlignment(.center)
                .minimumScaleFactor(0.5)
            // Activity marks stay on the dashboard; the idle screen can be seen by anyone nearby.
            QuietCalendarGrid(month: QuietCalendarMonth(containing: .now, daily: [:]), showsActivity: false)
                .frame(maxWidth: 420)
        }
    }

    @ViewBuilder
    private var passageContent: some View {
        if let passage {
            Text("“\(passage.text)”")
                .font(.hearthDisplay(24, weight: .regular))
                .foregroundStyle(hearth.text)
                .multilineTextAlignment(.center)
                .minimumScaleFactor(0.4)
            if let attribution = passage.attribution {
                Text(attribution)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .multilineTextAlignment(.center)
                    .minimumScaleFactor(0.5)
            }
        }
    }

    private var accessibilityLabel: String {
        let detail: String? =
            switch content {
            case .art: artCaption.map { "Cover of \($0)" }
            case .calendar: QuietCalendarMonth(containing: .now, daily: [:]).summary(includingActivity: false)
            case .passage: passage.map { [$0.text, $0.attribution].compactMap { $0 }.joined(separator: ". ") }
            }
        return ["Idle screen", detail].compactMap { $0 }.joined(separator: ". ")
    }
}
#endif
