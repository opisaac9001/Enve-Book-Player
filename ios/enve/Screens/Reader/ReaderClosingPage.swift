#if os(iOS)
import SwiftUI

struct ReaderClosingPage: View {
    let book: Book
    let defaults: UserDefaults
    var celebratesFinish = false
    var continuation: SeriesContinuation?
    var onDismissContinuation: (() -> Void)?
    var onOpen: ((Book) -> Void)?
    @Environment(\.profileSession) private var session
    @Environment(EnveEngine.self) private var engine
    @State private var journalNext: Book?
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var quiet
    @State private var stars = 0
    @State private var note = ""
    @State private var settled = false
    @State private var hasSavedEntry = false

    private var key: String { "reader.reflection.\(book.stableId)" }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    if celebratesFinish {
                        Overline("Finished \(Date.now.formatted(.dateTime.month(.wide).day()))")
                            .accessibilityAddTraits(.isHeader)
                    }
                    shelf
                    Text(book.title).font(.hearthDisplay(24)).multilineTextAlignment(.center)
                    HStack(spacing: 0) {
                        ForEach(1...5, id: \.self) { value in
                            Button { stars = value == stars ? 0 : value } label: {
                                Image(systemName: stars >= value ? "star.fill" : "star")
                                    .font(.title2)
                                    .foregroundStyle(hearth.ember)
                                    .frame(width: 46, height: 48)
                            }
                            .accessibilityLabel("\(value) of 5 stars")
                            .accessibilityAddTraits(value == stars ? .isSelected : [])
                        }
                    }
                    TextField("What stayed with you?", text: $note, axis: .vertical)
                        .lineLimit(4...12)
                        .padding(14)
                        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 14))
                        .accessibilityLabel("Private note")
                    Text("Only in this profile on this device. Your rating and note won’t be shared with a server or club.")
                        .font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                    if hasSavedEntry {
                        Button("Remove reflection", role: .destructive) {
                            stars = 0
                            note = ""
                        }
                    }
                    if let continuation, let onDismissContinuation, let onOpen {
                        ReaderSeriesContinuationCard(
                            plan: continuation, isComic: false, tint: hearth.ember,
                            onDismiss: onDismissContinuation
                        ) { next in
                            save()
                            onOpen(next)
                        }
                    } else if let journalNext {
                        nextRow(journalNext)
                    }
                }
                .padding(24)
            }
            .background(hearth.bg)
            .foregroundStyle(hearth.text)
            .navigationTitle(celebratesFinish ? "The last page" : "Closing thoughts")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(celebratesFinish ? "Not now" : "Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save") { save() } }
            }
        }
        .sensoryFeedback(.success, trigger: settled) { _, isSettled in celebratesFinish && isSettled }
        .onAppear {
            if let entry = defaults.dictionary(forKey: key) {
                stars = entry["rating"] as? Int ?? 0
                note = entry["note"] as? String ?? ""
                hasSavedEntry = true
            }
            if celebratesFinish { ReaderCompletionMomentStore(defaults: defaults).markShown(book) }
            withAnimation(quiet ? nil : celebratesFinish ? .spring(duration: 0.7, bounce: 0.25).delay(0.15) : .smooth(duration: 0.38)) {
                settled = true
            }
        }
        .task(id: book.stableId) {
            guard onOpen == nil, let series = book.series?.trimmingCharacters(in: .whitespacesAndNewlines),
                !series.isEmpty else { return }
            let stored = await (session ?? .owner).appState.bookStore.books(inSeries: series)
            let remote = await engine.library.relatedCatalogBooks(.series, named: series)
            guard !Task.isCancelled else { return }
            journalNext = ReaderCompletionNext.next(after: book, in: LibraryEngine.mergingRelatedBooks(stored, remote: remote))
        }
    }

    private var shelf: some View {
        let lift: CGFloat = celebratesFinish ? -56 : -20
        return CoverTile(book: book, width: 105, badges: false, featured: true)
            .rotation3DEffect(.degrees(quiet || settled ? 0 : -34), axis: (0, 1, 0), anchor: .leading)
            .offset(y: quiet || settled ? 0 : lift)
            .shadow(color: .black.opacity(0.18), radius: 5, y: 4)
            .padding(.bottom, 4)
            .overlay(alignment: .bottom) {
                Capsule()
                    .fill(celebratesFinish && settled ? hearth.ember.opacity(0.6) : hearth.hairline)
                    .frame(width: celebratesFinish && settled ? 196 : 158, height: 4)
            }
            .padding(.top, celebratesFinish ? 8 : 0)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(celebratesFinish ? "\(book.title), on your finished shelf" : book.title)
    }

    private func nextRow(_ next: Book) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Next in the series", color: hearth.textTertiary)
            HStack(spacing: 12) {
                CoverTile(book: next, width: 44, badges: false)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(next.title)
                        .font(.hearthUI(16, weight: .medium))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                    if let position = next.seriesSequence ?? next.seriesNumber.map(String.init) {
                        Text("Book \(position) · \(next.mediaType.displayName)")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                }
                Spacer(minLength: 8)
            }
            .accessibilityElement(children: .combine)
            QuietButton(title: next.mediaType == .ebook ? "Start reading" : "Start listening", systemImage: "arrow.forward.circle") {
                save()
                engine.playback.play(next)
            }
            .accessibilityHint("Saves your reflection and opens \(next.title)")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 14))
        .padding(.top, 8)
    }

    private func save() {
        let text = note.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.isEmpty && stars == 0 {
            defaults.removeObject(forKey: key)
        } else {
            defaults.set(["rating": stars, "note": text], forKey: key)
        }
        dismiss()
    }
}
#endif
