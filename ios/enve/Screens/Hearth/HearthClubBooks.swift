#if os(iOS)
import SwiftUI

enum HearthClubDestination: Identifiable {
    case all, club(ClubOrigin, String)
    case library(LibraryClubSource, Int)

    var id: String {
        switch self {
        case .all: "all"
        case .club(let origin, let id): origin.id + "|" + id
        case .library(let source, let id): source.id.uuidString + "|" + String(id)
        }
    }
}

struct HearthClubBooks: View {
    let connections: ClubConnectionStore
    let session: ProfileSession
    let open: (HearthClubDestination) -> Void

    @Environment(\.hearth) private var hearth

    private struct Entry: Identifiable {
        let store: ClubsStore
        let club: ClubSummary
        var id: String { store.origin.id + "|" + club.id }
    }

    var body: some View {
        let stores = connections.signedInStores
        let sources = LibraryClubSource.available(in: session)
        if !sources.isEmpty {
            LibraryClubShelf(sources: sources, session: session, revision: connections.agendaRevision, open: open)
        } else if !stores.isEmpty {
            let current = stores.flatMap { store in
                store.clubSummaries.filter { $0.currentTitle != nil }.map { Entry(store: store, club: $0) }
            }
            if current.isEmpty {
                ShelfHeader(title: "Book Clubs", actionTitle: "All clubs") { open(.all) }
            } else {
                shelf(current, showsServer: stores.count > 1)
            }
        }
    }

    private func shelf(_ entries: [Entry], showsServer: Bool) -> some View {
        let width: CGFloat = 104
        let ratio = max(1.45, entries.compactMap { linkedBook(for: $0)?.hearthCoverRatio }.max() ?? 0)
        return VStack(alignment: .leading, spacing: 14) {
            ShelfHeader(title: "Book Club Books", actionTitle: "All clubs") { open(.all) }
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: 16) {
                    ForEach(entries) { entry in
                        Button {
                            open(.club(entry.store.origin, entry.club.id))
                        } label: {
                            card(entry, width: width, ratio: ratio, showsServer: showsServer)
                        }
                        .buttonStyle(PressableStyle())
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("clubs-hearth-book-\(entry.club.id)")
                    }
                }
                .padding(.horizontal, 24)
            }
            .scrollIndicators(.hidden)
        }
        .accessibilityIdentifier("hearth-book-club-books")
    }

    private func card(_ entry: Entry, width: CGFloat, ratio: CGFloat, showsServer: Bool) -> some View {
        VStack(spacing: 6) {
            cover(for: entry, width: width, ratio: ratio)
            Text(entry.club.currentTitle ?? "")
                .font(.hearthDisplay(14, weight: .medium))
                .foregroundStyle(hearth.text)
                .lineLimit(2)
            Text(entry.club.name)
                .font(.hearthUI(12))
                .foregroundStyle(hearth.textSecondary)
                .lineLimit(2)
            if showsServer {
                Text(entry.store.origin.displayHost)
                    .font(.hearthUI(11))
                    .foregroundStyle(hearth.textTertiary)
                    .lineLimit(1)
                    .truncationMode(.middle)
                    .accessibilityLabel("On \(entry.store.origin.displayHost)")
            }
            if let next = entry.club.nextCheckpoint {
                VStack(spacing: 2) {
                    Text(next.label)
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(hearth.ember)
                        .lineLimit(2)
                        .accessibilityLabel("Next checkpoint, \(next.label)")
                    if let dueAt = next.dueAt {
                        Text("Due \(dueAt, format: .dateTime.month(.abbreviated).day())")
                            .font(.hearthUI(11))
                            .foregroundStyle(hearth.textSecondary)
                    }
                }
                .padding(.top, 3)
            }
        }
        .multilineTextAlignment(.center)
        .frame(width: width)
    }

    @ViewBuilder
    private func cover(for entry: Entry, width: CGFloat, ratio: CGFloat) -> some View {
        if let book = linkedBook(for: entry) {
            ShelfCoverCell(book: book, width: width, cellRatio: ratio, showsProgress: false)
                .accessibilityHidden(true)
        } else {
            VStack(spacing: 9) {
                Image(systemName: "book.closed")
                    .font(.hearthUI(25))
                    .foregroundStyle(hearth.ember)
                if let author = entry.club.currentAuthor, !author.isEmpty {
                    Text(author)
                        .font(.hearthUI(11, weight: .medium))
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(2)
                }
            }
            .padding(8)
            .frame(width: width, height: width * 1.45)
            .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 8))
            .overlay {
                RoundedRectangle(cornerRadius: 8)
                    .strokeBorder(hearth.hairline)
            }
            .frame(width: width, height: width * ratio, alignment: .bottom)
            .accessibilityHidden(true)
        }
    }

    // The read-to-copy mapping is kept per server, so a matching read ID on another server can't borrow this cover.
    private func linkedBook(for entry: Entry) -> Book? {
        guard let readID = entry.club.currentReadID, let copy = entry.store.copy(for: readID) else { return nil }
        return session.appState.bookInMemory(uniqueId: copy.bookID)
    }
}

struct HearthClubSheet: View {
    let destination: HearthClubDestination
    let connections: ClubConnectionStore
    let session: ProfileSession
    let close: () -> Void

    var body: some View {
        switch destination {
        case .all:
            ClubsHomeScreen(connections: connections, session: session)
        case .library(let source, let clubID):
            ClubsHomeScreen(connections: connections, session: session, initialSource: source, initialClubID: clubID)
        case .club(let origin, let id):
            NavigationStack {
                if let store = connections.store(for: origin), let account = store.account {
                    ClubDashboard(store: store, session: session, account: account, clubID: id, closeClubs: close)
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) { Button("Done", action: close) }
                        }
                } else {
                    Button("Done", action: close)
                }
            }
            .tint(Hearth.accent)
        }
    }
}
#endif
