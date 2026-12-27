#if os(iOS)
import SwiftUI

struct LibraryClubSharePassage: View {
    let passage: LibraryClubPassage
    let session: ProfileSession
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var targets: [LibraryClub.Agenda] = []
    @State private var selection: Int?
    @State private var unlocked = [Int]()
    @State private var checkpoint: Int?
    @State private var excerpt = ""
    @State private var comment = ""
    @State private var loaded = false
    @State private var reviewing = false
    @State private var sending = false
    @State private var error: String?

    private var api: LibraryClubsAPI { LibraryClubsAPI(source: passage.source, session: session) }
    private var target: LibraryClub.Agenda? { targets.first { $0.id == selection } }
    private var message: String? { LibraryClubPassage.message(excerpt: excerpt, comment: comment) }

    var body: some View {
        NavigationStack {
            ClubPage {
                ClubHeading(overline: "Share a passage", title: reviewing ? "Review post" : "Book Clubs")
                ClubNote(passage.source.label)
                if let error {
                    ClubErrorLine(message: error)
                    QuietButton(title: "Refresh clubs", systemImage: "arrow.clockwise") { Task { await load() } }
                } else if !loaded {
                    ProgressView()
                } else if targets.isEmpty {
                    ClubNote("You can share an excerpt when one of your clubs is reading this book.")
                } else if reviewing, let target, let checkpoint, let message {
                    review(target, point: checkpoint, message: message)
                } else {
                    editor
                }
            }
            .disabled(sending)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.disabled(sending)
                }
            }
            .task {
                excerpt = String(passage.text.prefix(600))
                await load()
            }
            .task(id: selection) {
                guard let target else { return }
                do {
                    let points = try await passage.checkpoints(for: target, using: api)
                    if target.id == selection { unlocked = points }
                } catch {
                    if target.id == selection { report(error) }
                }
            }
        }
        .interactiveDismissDisabled(sending)
        .tint(Hearth.accent)
    }

    @ViewBuilder private var editor: some View {
        ClubPanel {
            Picker("Club", selection: Binding(get: { selection }, set: { choose($0) })) {
                Text("Select a club").tag(Int?.none)
                ForEach(targets) { target in
                    Text(target.name).tag(Optional(target.id))
                }
            }
            if let target {
                Text(target.title).font(.hearthDisplay(21, weight: .semibold))
                if unlocked.isEmpty {
                    ProgressView()
                } else {
                    Picker("Discussion", selection: $checkpoint) {
                        Text("Choose checkpoint").tag(Int?.none)
                        ForEach(unlocked, id: \.self) { point in
                            Text(topic(point)).tag(Optional(point))
                        }
                    }
                    ClubNote("Choose a checkpoint that won’t spoil the book for readers behind you.")
                }
            }
        }
        ClubPanel {
            Overline("Excerpt")
            TextField("Passage", text: $excerpt, axis: .vertical).lineLimit(3...8)
                .accessibilityLabel("Passage")
            if passage.text.count > 600 { ClubNote("The first 600 characters are included. You can shorten the excerpt.") }
            Divider()
            TextField("Add a comment (optional)", text: $comment, axis: .vertical).lineLimit(1...5)
            if message == nil { ClubNote("Use 1 to 600 characters for the excerpt and up to 2,000 characters for the full post.") }
        }
        EmberButton(title: "Review post", systemImage: "eye") { reviewing = true }
            .clubDisabled(message == nil || checkpoint == nil || target == nil)
    }

    private func topic(_ point: Int) -> String {
        point == 0 ? "Before reading" : "Through \(point)%"
    }

    @ViewBuilder private func review(_ target: LibraryClub.Agenda, point: Int, message: String) -> some View {
        ClubPanel {
            Text(target.name).font(.hearthDisplay(22, weight: .semibold))
            Text(target.title).font(.hearthBody)
            Text(topic(point)).font(.hearthUI(15, weight: .medium)).foregroundStyle(hearth.ember)
            Divider()
            Text(message).font(.hearthBody).fixedSize(horizontal: false, vertical: true)
        }
        ClubNote(point == 0 ? "Everyone in this discussion can read your post immediately."
                           : "Club members can see this post once they unlock this checkpoint.")
        if sending {
            ProgressView()
        } else {
            EmberButton(title: "Send to club", systemImage: "paperplane") {
                guard !sending else { return }
                sending = true
                Task {
                    defer { sending = false }
                    do {
                        try await passage.share(with: target, checkpoint: point, body: message, using: api)
                        dismiss()
                    } catch {
                        report(error)
                    }
                }
            }
            QuietButton(title: "Edit", systemImage: "pencil") { reviewing = false }
        }
    }

    private func choose(_ id: Int?) {
        guard selection != id else { return }
        unlocked = []
        checkpoint = nil
        selection = id
    }

    private func load() async {
        error = nil
        loaded = false
        reviewing = false
        choose(nil)
        do {
            targets = try await api.agenda().filter { $0.bookId == passage.bookID }
            if targets.count == 1 { choose(targets[0].id) }
            loaded = true
        } catch {
            report(error)
        }
    }

    private func report(_ error: Error) {
        reviewing = false
        self.error = error is LibraryClubPassage.ShareError
            ? "This discussion or checkpoint changed. Refresh to choose an available discussion."
            : error.libraryClubMessage
    }
}
#endif
