#if os(iOS)
import SwiftUI

struct LibraryClubsScreen: View {
    let session: ProfileSession
    let api: LibraryClubsAPI
    let sources: [LibraryClubSource]
    let initialBook: Book?
    let initialClubID: Int?
    let select: (LibraryClubSource) -> Void
    let close: () -> Void
    let standalone: (() -> Void)?

    @Environment(\.hearth) private var hearth
    @State private var memberships: [LibraryClub] = []
    @State private var agenda: [LibraryClub.Agenda] = []
    @State private var destination: LibraryClub?
    @State private var didOpenInitial = false
    @State private var form: Form?
    @State private var text = ""
    @State private var busy = false
    @State private var error: String?

    private enum Form { case create, join }

    private var proposal: Book? {
        guard let initialBook, api.source.bookID(for: initialBook) != nil else { return nil }
        return initialBook
    }

    var body: some View {
        NavigationStack {
            ClubPage {
                ClubHeading(overline: "Enve Library", title: "Book Clubs")
                sourceMenu
                if let proposal {
                    ClubNote("Choose a club to discuss or nominate “\(proposal.title)”.")
                }
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 10) { actions }
                    VStack(alignment: .leading, spacing: 10) { actions }
                }
                if let form { entry(form) }
                if busy {
                    ProgressView().accessibilityLabel("Loading clubs")
                } else if let error {
                    ClubErrorLine(message: error)
                    QuietButton(title: "Refresh clubs", systemImage: "arrow.clockwise") { Task { await refresh() } }
                } else if memberships.isEmpty && form == nil {
                    ClubPanel {
                        Text("Share your next read").font(.hearthDisplay(22, weight: .semibold))
                        ClubNote("Start a private club or ask your host for an invitation code. Your library account is all you need.")
                    }
                }
                ForEach(memberships) { club in
                    membership(club, read: agenda.first { $0.clubId == club.id })
                }
                if let standalone {
                    QuietButton(title: "Standalone clubs", systemImage: "server.rack", action: standalone)
                }
            }
            .disabled(busy)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done", action: close) }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Refresh clubs", systemImage: "arrow.clockwise") { Task { await refresh() } }
                        .disabled(busy)
                }
            }
            .navigationDestination(item: $destination) { club in
                LibraryClubRoomScreen(
                    api: api, club: club, session: session, initialBook: proposal, close: close
                )
            }
            .refreshable { await refresh() }
        }
        .task(id: destination) {
            if destination == nil { await refresh() }
        }
        .tint(Hearth.accent)
    }

    @ViewBuilder private var sourceMenu: some View {
        if sources.count > 1 {
            Menu {
                ForEach(sources) { source in
                    Button { select(source) } label: {
                        Label(source.label, systemImage: source == api.source ? "checkmark" : "books.vertical")
                    }
                }
            } label: {
                Label(api.source.label, systemImage: "chevron.up.chevron.down")
                    .frame(minHeight: 44)
            }
            .accessibilityLabel("Library account, \(api.source.label)")
        } else {
            Label(api.source.label, systemImage: "person.crop.circle")
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.textSecondary)
        }
    }

    @ViewBuilder private var actions: some View {
        EmberButton(title: "Start a Club", systemImage: "plus") { toggle(.create) }
            .accessibilityIdentifier("clubs-create")
        QuietButton(title: "Join a Club", systemImage: "person.2") { toggle(.join) }
            .accessibilityIdentifier("clubs-join")
    }

    private func toggle(_ selected: Form) {
        text = ""
        error = nil
        form = form == selected ? nil : selected
    }

    private func entry(_ kind: Form) -> some View {
        let creating = kind == .create
        let value = text.clubTrimmed
        return ClubPanel {
            ClubField(label: creating ? "Club name" : "Invitation code", text: $text,
                      prompt: creating ? "Sunday readers" : "Paste your 32-character code",
                      kind: creating ? .name : .code, identifier: "library-clubs-entry")
            ClubNote(creating ? "Invite other readers on this library. Joining won’t change anyone’s book access."
                              : "Use your host’s single-use code for this library within 48 hours.")
            EmberButton(title: creating ? "Create club" : "Join club") {
                Task { await refresh(enter: creating ? .create(value) : .join(value)) }
            }
            .clubDisabled(creating ? value.isEmpty || value.unicodeScalars.count > 80 :
                value.utf8.count != 32 || !value.allSatisfy { $0.isASCII && $0.isHexDigit })
        }
    }

    private func membership(_ club: LibraryClub, read: LibraryClub.Agenda?) -> some View {
        Button { destination = club } label: {
            ClubPanel {
                HStack {
                    Label(club.name, systemImage: "person.3").font(.hearthUI(17, weight: .semibold))
                    Spacer()
                    if club.host { Overline("Host") }
                    Image(systemName: "chevron.right").foregroundStyle(hearth.textSecondary)
                }
                if let read {
                    Text(read.title).font(.hearthDisplay(21, weight: .medium))
                    if let startsAt = read.startsAt {
                        ClubNote("Meeting · \(startsAt.formatted(date: .abbreviated, time: .shortened))")
                    } else if let date = read.finishBy {
                        ClubNote("Finish by \(date.formatted(date: .abbreviated, time: .omitted))")
                    }
                } else {
                    ClubNote("View nominations and past reads")
                }
            }
            .multilineTextAlignment(.leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func refresh(enter: LibraryClubsAPI.Entry? = nil) async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        error = nil
        do {
            var next: Int?
            if let enter {
                next = try await api.enter(enter)
                form = nil
                text = ""
            }
            let clubs = try await api.memberships()
            let reads = clubs.isEmpty ? [] : try await api.agenda()
            memberships = clubs
            agenda = reads
            if next == nil && !didOpenInitial {
                next = initialClubID
                if next == nil, let proposal, let bookID = api.source.bookID(for: proposal) {
                    let reading = agenda.filter { $0.bookId == bookID }
                    if reading.count == 1 { next = reading.first?.clubId }
                }
            }
            didOpenInitial = true
            if let next { destination = memberships.first { $0.id == next } }
        } catch {
            guard !Task.isCancelled else { return }
            memberships = []
            agenda = []
            self.error = error.libraryClubMessage
        }
    }
}

#endif
