import SwiftUI

struct FindNarrationView: View {
    let book: Book
    let tint: Color

    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.hearth) private var hearth
    @State private var model: FindNarrationModel
    @State private var query = ""
    @State private var submitted = ""
    @State private var heardOnly = true
    // Fixed when the sheet opens so jumping to a result never widens the spoiler bound.
    @State private var heardThrough: TimeInterval

    init(book: Book, chapters: [Chapter], heardThrough: TimeInterval, library: EnveLibraryProvider?, tint: Color) {
        self.book = book
        self.tint = tint
        _model = State(initialValue: FindNarrationModel(book: book, chapters: chapters, library: library))
        _heardThrough = State(initialValue: heardThrough)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Toggle(isOn: $heardOnly) {
                        Text("Only what I've heard · \(HearthFormat.clock(heardThrough))")
                            .font(.hearthUI(14, weight: .medium))
                            .foregroundStyle(hearth.text)
                    }
                    .tint(tint)
                    if let held = playerVM.heldPosition {
                        Button("Back to where I was · \(HearthFormat.clock(held))", systemImage: "arrow.uturn.backward") {
                            PlatformHaptics.selection()
                            playerVM.returnToHeld()
                        }
                        .font(.hearthUI(14, weight: .semibold))
                        .foregroundStyle(tint)
                        .frame(minHeight: 44)
                    }
                    if let coverage = model.coverage {
                        coverageNotice(coverage)
                    }
                    results
                }
                .padding(20)
            }
            .navigationTitle("Find in audiobook")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Words you heard")
            .onSubmit(of: .search) { run() }
            .onChange(of: heardOnly) { if !submitted.isEmpty { run() } }
        }
    }

    @ViewBuilder
    private var results: some View {
        if model.isSearching && model.matches.isEmpty {
            ProgressView()
                .frame(maxWidth: .infinity)
                .padding(.top, 24)
        } else if model.coverage != nil && model.matches.isEmpty {
            ContentUnavailableView.search(text: submitted)
        } else {
            LazyVStack(spacing: 10) {
                ForEach(model.matches) { match in
                    row(match)
                }
                if model.nextCursor != nil {
                    Button("More from Enve Library") {
                        Task { await model.loadMore() }
                    }
                    .font(.hearthUI(14, weight: .semibold))
                    .foregroundStyle(tint)
                    .frame(minHeight: 44)
                    .disabled(model.isSearching)
                }
            }
        }
    }

    private func row(_ match: FindNarrationMatch) -> some View {
        Button {
            jump(to: match.start)
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(HearthFormat.clock(match.start))
                        .font(.hearthUI(13, weight: .semibold).monospacedDigit())
                        .foregroundStyle(tint)
                    Spacer()
                    Text(sourceLabel(match.source))
                        .font(.hearthUI(12))
                        .foregroundStyle(hearth.textSecondary)
                }
                Text(match.text)
                    .font(.hearthUI(15))
                    .foregroundStyle(hearth.text)
                    .multilineTextAlignment(.leading)
                    .lineLimit(4)
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(hearth.bgElevated)
                    .stroke(hearth.hairline)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityElement(children: .combine)
        .accessibilityHint("Plays from \(HearthFormat.clock(match.start))")
    }

    private func coverageNotice(_ coverage: FindNarrationCoverage) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(transcriptCoverage(coverage))
            switch coverage.library {
            case .searched: Text("Searched Enve Library narration text.")
            case .failed: Text("Enve Library couldn't search this book right now.")
            case .notApplicable: EmptyView()
            }
            Text("Chapter titles are always searched.")
        }
        .font(.hearthUI(12))
        .foregroundStyle(hearth.textSecondary)
        .accessibilityElement(children: .combine)
    }

    private func transcriptCoverage(_ coverage: FindNarrationCoverage) -> String {
        guard let through = coverage.transcriptThrough else { return "No on-device transcript for this book." }
        if coverage.transcriptComplete { return "Searched the on-device transcript." }
        return "On-device transcript covers up to \(HearthFormat.clock(through))."
    }

    private func sourceLabel(_ source: FindNarrationMatch.Source) -> String {
        switch source {
        case .transcript: "Transcript"
        case .library: "Enve Library"
        case .chapter: "Chapter"
        }
    }

    private func run() {
        submitted = query
        let bound = heardOnly ? heardThrough : nil
        Task { await model.search(query, heardThrough: bound) }
    }

    private func jump(to time: TimeInterval) {
        guard playerVM.isPlaybackLoaded, playerVM.currentBook?.stableId == book.stableId else { return }
        PlatformHaptics.selection()
        if playerVM.heldPosition == nil { playerVM.holdPlace() }
        playerVM.seek(to: time)
    }
}
