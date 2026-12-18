#if os(iOS)
import SwiftUI

struct ReaderPracticeBook: View {
    let appearance: ClassicReaderAppearance
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var lesson = 0
    @State private var page = 0
    @State private var held: Int?
    @State private var preview: Double?
    @State private var draft = ""
    @State private var saved = ""
    @State private var returned = false

    private static let pages = [
        "At the end of the pier, a green door stood open.",
        "Beyond it a narrow stair wound down into the sea.",
        "I counted twenty steps before I heard a bell.",
        "A lantern bobbed beneath the waves, warm and steady.",
        "Someone down there had left a light on for me."
    ]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    Picker("Lesson", selection: $lesson) {
                        Text("Turn").tag(0)
                        Text("Return").tag(1)
                        Text("Note").tag(2)
                    }
                    .pickerStyle(.segmented)
                    if lesson == 0 {
                        ReaderScenePageTurnSampler(appearance: appearance, practiceOnly: true) { _ in lesson = 1 }
                    } else {
                        Text(Self.pages[page])
                            .font(.hearthDisplay(23))
                            .padding(24)
                            .frame(maxWidth: .infinity, minHeight: 190, alignment: .topLeading)
                            .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 12))
                        if lesson == 1 { detour } else { annotation }
                    }
                    if lesson < 2 {
                        EmberButton(title: "Next lesson") { lesson += 1 }
                    }
                    Text("Practice only. These pages and notes disappear when you close this book.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                .padding(22)
            }
            .background(hearth.bg)
            .foregroundStyle(hearth.text)
            .navigationTitle("Practice book")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
        }
    }

    private var detour: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(returned ? "You’re back at the same passage." : "Hold your place, drag to another page, then return. Slide up as you drag for finer control.")
            ReaderPageStrip(
                progress: preview ?? Double(page) / 4, tint: hearth.ember, ticks: [0.25, 0.5, 0.75], flags: [],
                held: held.map { Double($0) / 4 }, reversed: false,
                summary: "Page \(preview.map { Int(($0 * 4).rounded()) + 1 } ?? page + 1) of 5", destination: nil,
                onScrub: { preview = $0 }, onCommit: { page = Int(($0 * 4).rounded()) }, onFlag: { _ in },
                onStep: { page = min(4, max(0, page + ($0 ? 1 : -1))) }
            )
            if let held {
                Button("Return to page \(held + 1)") {
                    page = held
                    self.held = nil
                    returned = true
                }
                .disabled(held == page)
                .frame(minHeight: 44)
            } else {
                Button("Hold my place") { held = page; returned = false }
                    .frame(minHeight: 44)
            }
        }
        .tint(hearth.ember)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("practice-detour")
    }

    private var annotation: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("In a book, select a passage and choose Note. Try writing one about the passage above.")
            TextField("A thought about this passage", text: $draft, axis: .vertical)
                .textFieldStyle(.roundedBorder)
            EmberButton(title: "Save practice note") { saved = draft }
                .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            if !saved.isEmpty { Label(saved, systemImage: "bookmark.fill") }
        }
    }
}
#endif
