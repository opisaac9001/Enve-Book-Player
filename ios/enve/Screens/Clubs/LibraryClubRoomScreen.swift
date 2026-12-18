#if os(iOS)
import SwiftUI

struct LibraryClubRoomScreen: View {
    let session: ProfileSession
    let initialBook: Book?
    let close: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var model: LibraryClubRoomModel
    @State private var confirmLeave = false
    @State private var confirmFinish = false
    @State private var confirmInvite = false

    init(api: LibraryClubsAPI, club: LibraryClub, session: ProfileSession,
         initialBook: Book?, close: @escaping () -> Void, archivedID: Int? = nil) {
        self.session = session
        self.initialBook = initialBook
        self.close = close
        _model = State(initialValue: LibraryClubRoomModel(api: api, club: club, archivedID: archivedID))
    }

    var body: some View {
        ClubPage {
            if let room = model.room {
                ClubHeading(overline: "\(room.readers) \(room.readers == 1 ? "reader" : "readers") · \(room.host ? "Hosting" : "Member")",
                            title: room.name)
                if room.restricted {
                    ClubNote("Your library account doesn’t have access to the current read.")
                }
            }
            if let read = model.read {
                Group {
                    reading(read)
                    if model.archivedID == nil && (read.meeting != nil || model.host) {
                        LibraryClubMeetingPanel(model: model, read: read)
                    }
                    LibraryClubDiscussion(model: model, read: read)
                }
                .id(read.id)
            }
            if let room = model.room {
                LibraryClubBallot(model: model, room: room, initialBook: initialBook)
                NavigationLink {
                    LibraryClubArchiveScreen(model: model, session: session, close: close)
                } label: {
                    Label("Past reads", systemImage: "clock.arrow.circlepath")
                        .frame(minHeight: 44)
                }
                if room.host { invitations } else { leave }
            } else if model.read == nil && !model.busy {
                QuietButton(title: "Reload", systemImage: "arrow.clockwise") { Task { await model.refresh() } }
            }
        }
        .disabled(model.busy)
        .navigationTitle(model.archivedID == nil ? "Book Club" : "Past read")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                if model.busy {
                    ProgressView()
                } else {
                    Button("Refresh", systemImage: "arrow.clockwise") { Task { await model.refresh() } }
                }
            }
        }
        .task { await model.refresh() }
        .refreshable { await model.refresh() }
        .alert("Book Clubs", isPresented: Binding(get: { model.error != nil }, set: { if !$0 { model.error = nil } })) {
            Button("OK") { model.error = nil }
        } message: {
            Text(model.error ?? "")
        }
    }

    private func reading(_ read: LibraryClub.Read) -> some View {
        ClubPanel {
            Overline(model.archivedID == nil ? "Reading together" : "Discussion closed")
            Text(read.title).font(.hearthDisplay(25, weight: .semibold)).accessibilityAddTraits(.isHeader)
            if let date = read.finishBy, model.archivedID == nil {
                ClubNote("Finish by \(date.formatted(date: .abbreviated, time: .omitted))")
            }
            ProgressView(value: Double(read.progress), total: 100)
                .accessibilityLabel("Library progress")
            ClubNote("Your library progress · \(read.progress)%")
            LibraryClubCopies(read: read, session: session, source: model.api.source, close: close)
            if model.host && model.archivedID == nil {
                Button("Close this read") { confirmFinish = true }
                    .frame(minHeight: 44)
                    .confirmationDialog("Move this read to the archive?", isPresented: $confirmFinish, titleVisibility: .visible) {
                        Button("Close read") { model.update(.finish(read.id)) }
                    } message: {
                        Text("The discussion will close. Your reading progress won’t change.")
                    }
            }
        }
    }

    private var invitations: some View {
        ClubPanel {
            Overline("Invite a reader")
            ClubNote("Share a single-use code with a reader on this library. It expires after 48 hours.")
            if let code = model.invitation {
                Text(code).font(.hearthUI(15).monospaced()).textSelection(.enabled)
                ShareLink(item: code) { Label("Share code", systemImage: "square.and.arrow.up") }
                    .frame(minHeight: 44)
                Button("Copy code", systemImage: "doc.on.doc") {
                    UIPasteboard.general.setItems([["public.utf8-plain-text": code]],
                                                  options: [.localOnly: true, .expirationDate: Date.now.addingTimeInterval(300)])
                }
                .frame(minHeight: 44)
            }
            QuietButton(title: "Generate invitation", systemImage: "person.badge.plus") { confirmInvite = true }
                .confirmationDialog("This replaces any unused code.", isPresented: $confirmInvite, titleVisibility: .visible) {
                    Button("Generate code") { Task { await model.invite() } }
                }
        }
    }

    private var leave: some View {
        Button("Leave club", role: .destructive) { confirmLeave = true }
            .frame(minHeight: 44)
            .confirmationDialog("Leave \(model.club.name)?", isPresented: $confirmLeave, titleVisibility: .visible) {
                Button("Leave club", role: .destructive) {
                    model.update(.leave) { dismiss() }
                }
            } message: {
                Text("You’ll lose your votes, RSVPs and private checkpoints. Your posts will stay in the club.")
            }
    }
}

private struct LibraryClubCopies: View {
    let read: LibraryClub.Read
    let session: ProfileSession
    let source: LibraryClubSource
    let close: () -> Void
    @State private var books: [Book]?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let books, books.isEmpty {
                ClubNote("Sync this book from Enve Library to open it here.")
            } else {
                ForEach(books ?? [], id: \.uniqueId) { book in
                    let audio = book.mediaType == .audiobook
                    QuietButton(title: audio ? "Listen" : "Read", systemImage: audio ? "headphones" : "book") {
                        guard LibraryClubSource.available(in: session).contains(source) else { return }
                        session.clubs?.queueBook(book)
                        close()
                    }
                }
            }
        }
        .task(id: read.bookId) { books = await source.copies(of: read.bookId, in: session) }
    }
}

private struct LibraryClubArchiveScreen: View {
    let model: LibraryClubRoomModel
    let session: ProfileSession
    let close: () -> Void
    @State private var page: LibraryClub.Archive?
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        ClubPage {
            ClubHeading(overline: model.club.name, title: "Past reads")
            if let error { ClubErrorLine(message: error) }
            if let page {
                if page.picks.isEmpty { ClubNote("No past reads available on this page.") }
                ForEach(page.picks) { pick in
                    NavigationLink {
                        LibraryClubRoomScreen(
                            api: model.api, club: model.club, session: session, initialBook: nil,
                            close: close, archivedID: pick.id
                        )
                    } label: {
                        ClubPanel {
                            Text(pick.title).font(.hearthDisplay(20, weight: .medium))
                            if let date = pick.closedAt {
                                ClubNote("Closed \(date.formatted(date: .abbreviated, time: .omitted))")
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
                if let next = page.next {
                    QuietButton(title: "Older reads", systemImage: "arrow.down") { Task { await fetch(next) } }
                }
            }
            if busy {
                ProgressView()
            } else {
                Button("Latest reads") { Task { await fetch(nil) } }.frame(minHeight: 44)
            }
        }
        .disabled(busy)
        .task { await fetch(nil) }
        .refreshable { await fetch(nil) }
    }

    private func fetch(_ before: Int?) async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        error = nil
        do {
            page = try await model.api.archive(model.club.id, before: before)
        } catch {
            page = nil
            self.error = error.libraryClubMessage
        }
    }
}
#endif
