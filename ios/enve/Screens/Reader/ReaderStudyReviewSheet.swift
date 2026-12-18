#if os(iOS)
import SwiftUI

struct ReaderStudyReviewSheet: View {
    let title: String
    let items: [ReaderStudyItem]
    let store: ReaderStudyStore
    let onOpen: (ReaderStudyItem) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var queue: [String] = []
    @State private var showsNote = false
    @State private var reviewed = 0
    @State private var loaded = false

    private var current: ReaderStudyItem? {
        queue.first.flatMap { id in items.first { $0.id == id } }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .firstTextBaseline) {
                Overline(title)
                Spacer()
                if !queue.isEmpty {
                    Text(queue.count == 1 ? "1 left" : "\(queue.count) left")
                        .font(.hearthCaption.monospacedDigit())
                        .foregroundStyle(hearth.textTertiary)
                }
            }
            if let current {
                card(current)
                    .id(current.id)
                    .transition(reduceMotion ? .opacity : .move(edge: .trailing).combined(with: .opacity))
                Spacer(minLength: 0)
                grades(for: current)
            } else if loaded {
                finished
            }
        }
        .padding(.horizontal, 24)
        .padding(.top, 26)
        .padding(.bottom, 20)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(hearth.bg)
        .onAppear {
            guard !loaded else { return }
            queue = ReaderStudyReview.queue(passageIDs: items.map(\.id), cards: store.cards, at: Date())
            loaded = true
        }
    }

    private func card(_ item: ReaderStudyItem) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text(item.annotation.chapterTitle.flatMap { $0.isEmpty ? nil : "\(item.bookTitle) · \($0)" } ?? item.bookTitle)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
                Text(item.annotation.text.trimmingCharacters(in: .whitespacesAndNewlines))
                    .font(.hearthDisplay(20, weight: .regular))
                    .foregroundStyle(hearth.text)
                    .padding(.leading, 12)
                    .overlay(alignment: .leading) {
                        RoundedRectangle(cornerRadius: 1)
                            .fill(Color(legacyHexString: item.annotation.colorHex) ?? hearth.ember)
                            .frame(width: 2)
                    }
                if let note = item.annotation.note, !note.isEmpty {
                    if showsNote {
                        Text(ReaderStudyMarkdown.attributed(note))
                            .font(.hearthUI(15))
                            .foregroundStyle(hearth.textSecondary)
                            .tint(hearth.ember)
                    } else {
                        QuietButton(title: "Show my note", systemImage: "text.bubble") {
                            withAnimation(reduceMotion ? nil : .easeOut(duration: 0.2)) { showsNote = true }
                        }
                        .accessibilityHint("Reveals the note you wrote with this highlight")
                    }
                }
                Button {
                    onOpen(item)
                    dismiss()
                } label: {
                    Label("Open in the book", systemImage: "book")
                        .font(.hearthUI(14, weight: .medium))
                        .foregroundStyle(hearth.ember)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func grades(for item: ReaderStudyItem) -> some View {
        let card = store.cards[item.id] ?? ReaderStudyCard(due: Date())
        return ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) { gradeButtons(item, card: card) }
            VStack(spacing: 8) { gradeButtons(item, card: card) }
        }
    }

    @ViewBuilder
    private func gradeButtons(_ item: ReaderStudyItem, card: ReaderStudyCard) -> some View {
        ForEach(ReaderStudyGrade.allCases) { grade in
            let interval = ReaderStudyReview.intervalLabel(for: card.reviewed(grade, at: Date()))
            Button { record(grade, for: item) } label: {
                VStack(spacing: 2) {
                    Text(grade.title)
                        .font(.hearthUI(15, weight: .semibold))
                        .foregroundStyle(grade == .good ? hearth.readableOnEmber : hearth.text)
                    Text(interval)
                        .font(.hearthCaption)
                        .foregroundStyle(grade == .good ? hearth.readableOnEmber.opacity(0.8) : hearth.textTertiary)
                }
                .frame(maxWidth: .infinity, minHeight: 56)
                .padding(.horizontal, 6)
                .background {
                    HearthChromeBackground(
                        shape: .rounded(Hearth.radiusInner),
                        fill: grade == .good ? hearth.ember : hearth.bgElevated,
                        stroke: grade == .good ? nil : hearth.hairline,
                        tint: grade == .good ? hearth.ember : hearth.bgElevated
                    )
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel(grade.title)
            .accessibilityValue("Next review in \(interval)")
        }
    }

    private var finished: some View {
        VStack(spacing: 14) {
            Spacer()
            Image(systemName: "checkmark.seal")
                .font(.hearthUI(34))
                .foregroundStyle(hearth.ember)
                .accessibilityHidden(true)
            Text(reviewed == 0 ? "Nothing due right now." : "All caught up.")
                .font(.hearthDisplay(20, weight: .regular))
                .foregroundStyle(hearth.text)
            if reviewed > 0 {
                Text(reviewed == 1 ? "You reviewed 1 highlight." : "You reviewed \(reviewed) highlights.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            QuietButton(title: "Done") { dismiss() }
            Spacer()
        }
        .frame(maxWidth: .infinity)
        .multilineTextAlignment(.center)
        .accessibilityElement(children: .contain)
    }

    private func record(_ grade: ReaderStudyGrade, for item: ReaderStudyItem) {
        PlatformHaptics.selection()
        store.record(grade, for: item.id)
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.25)) {
            queue.removeFirst()
            if grade == .again { queue.append(item.id) }
            reviewed += 1
            showsNote = false
        }
    }
}
#endif
