#if os(iOS)
import SwiftUI

/// A library book's link to a club's current read, resolved from the signed-in stores already in memory.
struct ClubActiveRead: Identifiable {
    let store: ClubsStore
    let club: ClubSummary
    let readID: String

    var id: String { store.origin.id + "|" + club.id + "|" + readID }

    static func all(for book: Book, in connections: ClubConnectionStore) -> [ClubActiveRead] {
        connections.linkedCopies(for: book)
            .compactMap { linked in
                linked.store.clubSummaries
                    .first { $0.id == linked.copy.clubID && $0.currentReadID == linked.copy.readID }
                    .map { ClubActiveRead(store: linked.store, club: $0, readID: linked.copy.readID) }
            }
            .sorted { $0.club.name.localizedStandardCompare($1.club.name) == .orderedAscending }
    }

    /// Loads club summaries only for a linked club the store has not listed yet.
    static func refreshSummaries(for book: Book, in connections: ClubConnectionStore) async {
        for linked in connections.linkedCopies(for: book)
        where !linked.store.clubSummaries.contains(where: { $0.id == linked.copy.clubID }) {
            try? await linked.store.refreshClubs()
        }
    }

    static func nextCheckpoint(in details: ClubReadDetails, accountID: String) -> ClubCheckpoint? {
        let completed = details.completed(by: accountID)
        return details.checkpoints.filter { !completed.contains($0.id) }.min { $0.sortOrder < $1.sortOrder }
    }
}

struct ClubBookPanel: View {
    let book: Book
    let connections: ClubConnectionStore
    let open: (ClubActiveRead) -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        let reads = ClubActiveRead.all(for: book, in: connections)
        if !reads.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                Overline(reads.count == 1 ? "Book club" : "Book clubs")
                    .accessibilityAddTraits(.isHeader)
                ForEach(reads) { read in
                    row(read, showsClub: reads.count > 1)
                }
            }
            .padding(.horizontal, 24)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("detail-book-clubs")
        }
    }

    private func row(_ read: ClubActiveRead, showsClub: Bool) -> some View {
        SourcesCard {
            VStack(alignment: .leading, spacing: 4) {
                if showsClub {
                    Text(read.club.name)
                        .font(.hearthBody.weight(.semibold))
                        .foregroundStyle(hearth.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let next = read.club.nextCheckpoint {
                    Text("Next checkpoint")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                    Text(next.label)
                        .font(.hearthBody.weight(.medium))
                        .foregroundStyle(hearth.ember)
                        .fixedSize(horizontal: false, vertical: true)
                    if let dueAt = next.dueAt {
                        Text("Due \(dueAt, format: .dateTime.month(.abbreviated).day())")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                } else {
                    Text("No checkpoint ahead")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                }
            }
            .accessibilityElement(children: .combine)
            QuietButton(title: "Open discussion", systemImage: "bubble.left.and.bubble.right") {
                open(read)
            }
            .accessibilityLabel(showsClub ? "Open discussion in \(read.club.name)" : "Open discussion")
            .accessibilityIdentifier("detail-book-club-discussion-\(read.club.id)")
        }
    }
}

struct ClubBookDiscussionSheet: View {
    let read: ClubActiveRead
    let session: ProfileSession
    let book: Book
    let close: () -> Void

    @State private var context: Context?
    @State private var error: String?

    private struct Context {
        let club: ClubDetails
        let details: ClubReadDetails
        let checkpoint: ClubCheckpoint?
    }

    var body: some View {
        NavigationStack {
            content
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Done", action: close) }
                }
        }
        .tint(Hearth.accent)
    }

    @ViewBuilder private var content: some View {
        if let account = read.store.account {
            if let context {
                ClubThreadScreen(store: read.store, session: session, account: account, club: context.club,
                                 details: context.details, checkpoint: context.checkpoint, book: book, closeClubs: close)
            } else {
                ClubPage {
                    if let error {
                        ClubErrorLine(message: error)
                        Button("Try Again") { Task { await load(accountID: account.id) } }
                    } else {
                        ProgressView().accessibilityLabel("Loading discussion")
                    }
                }
                .navigationTitle("Discussion")
                .navigationBarTitleDisplayMode(.inline)
                .task { await load(accountID: account.id) }
            }
        } else {
            ClubPage {
                ClubNote("You’re no longer signed in to this server.")
            }
            .navigationTitle("Discussion")
            .navigationBarTitleDisplayMode(.inline)
        }
    }

    private func load(accountID: String) async {
        error = nil
        do {
            let base = "clubs/\(read.club.id)"
            let club: ClubDetails = try await read.store.request(base)
            guard club.currentRead?.id == read.readID else {
                error = "This club has moved on to another reading."
                return
            }
            let details: ClubReadDetails = try await read.store.request(base + "/reads/" + read.readID)
            context = Context(
                club: club, details: details,
                checkpoint: ClubActiveRead.nextCheckpoint(in: details, accountID: accountID)
            )
        } catch is CancellationError {
        } catch {
            self.error = error.localizedDescription
        }
    }
}
#endif
