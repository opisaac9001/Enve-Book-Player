#if os(iOS)
import SwiftUI

struct ClubMomentDetailScreen: View {
    let store: ClubsStore
    let account: ClubAccount
    let club: ClubDetails
    let read: ClubRead
    let momentID: String
    let readArchived: Bool
    let onChanged: () -> Void
    let onRemoved: () -> Void
    let onHidden: () -> Void

    @Environment(\.dismiss) private var dismiss
    // Applies to the moment and its replies together, because replies inherit the gate of the moment they answer.
    @State private var revealSpoilers: Bool
    // Bumped on every reveal or hide; a response requested under an earlier value is discarded.
    @State private var revealGeneration = 0
    @State private var moment: ClubMoment?
    @State private var replies: [ClubMoment] = []
    @State private var after: String?
    @State private var replyCount = 0
    @State private var loaded = false
    @State private var activeRequest: UUID?
    @State private var working: Set<String> = []
    @State private var sheet: Sheet?
    @State private var removing: ClubMoment?
    @State private var error: String?
    @State private var notice: String?

    private enum Sheet: Identifiable {
        case reply(ClubMoment), edit(ClubMoment), report(ClubMoment)

        var id: String {
            switch self {
            case .reply(let moment): "reply-" + moment.id
            case .edit(let moment): "edit-" + moment.id
            case .report(let moment): "report-" + moment.id
            }
        }
    }

    init(store: ClubsStore, account: ClubAccount, club: ClubDetails, read: ClubRead, momentID: String, readArchived: Bool,
         revealSpoilers: Bool, onChanged: @escaping () -> Void, onRemoved: @escaping () -> Void,
         onHidden: @escaping () -> Void) {
        self.store = store
        self.account = account
        self.club = club
        self.read = read
        self.momentID = momentID
        self.readArchived = readArchived
        self.onChanged = onChanged
        self.onRemoved = onRemoved
        self.onHidden = onHidden
        _revealSpoilers = State(initialValue: revealSpoilers)
    }

    private var isMember: Bool { club.members.contains { $0.id == account.id } }
    private var canManage: Bool { store.canManage(club) }
    private var signedIn: Bool { store.account?.id == account.id }
    private var loading: Bool { activeRequest != nil }

    var body: some View {
        ClubPage {
            ClubHeading(overline: read.title, title: moment?.kind.displayName ?? "Moment")
            if signedIn {
                if let notice { Label(notice, systemImage: "checkmark.circle").font(.callout) }
                if let error { ClubErrorLine(message: error) }
                if let moment {
                    card(moment)
                    repliesSection(moment)
                } else if loading || (!loaded && error == nil) {
                    ProgressView().accessibilityLabel("Loading moment")
                } else if !loaded {
                    Button("Try Again") { Task { await load() } }
                }
            } else {
                ClubNote("You’re no longer signed in to this server.")
            }
        }
        .navigationTitle("Moment")
        .navigationBarTitleDisplayMode(.inline)
        .task { if !loaded { await load() } }
        .refreshable { await load() }
        .onChange(of: signedIn) { _, signedIn in
            if !signedIn { clear() }
        }
        .sheet(item: $sheet) { sheet in
            switch sheet {
            case .reply(let parent):
                ClubMomentEditor(store: store, clubID: club.id, readID: read.id, mode: .reply(to: parent)) {
                    notice = "Reply posted."
                    Task { await showNewReplies() }
                }
            case .edit(let edited):
                ClubMomentEditor(store: store, clubID: club.id, readID: read.id, mode: .edit(edited)) {
                    Task { await refresh(edited.id) }
                }
            case .report(let reported):
                ClubMomentReportEditor(store: store, clubID: club.id, readID: read.id, moment: reported) {
                    notice = "Report sent to the club’s host."
                }
            }
        }
        .alert(removing?.isMine == false ? "Remove this?" : "Delete this?",
               isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { target in
            Button(target.isMine ? "Delete" : "Remove", role: .destructive) { remove(target) }
            Button("Cancel", role: .cancel) {}
        } message: { target in
            Text(!target.isReply && replyCount > 0 ? "Its replies are removed with it. This can’t be undone." : "This can’t be undone.")
        }
    }

    private func card(_ shown: ClubMoment) -> some View {
        ClubMomentCard(moment: shown, isMember: isMember, canManage: canManage, readArchived: readArchived, viewerID: account.id,
                       revealedOnRequest: revealSpoilers && shown.gate == .spoiler && !shown.isMine,
                       working: working.contains(shown.id)) { action in
            perform(action, on: shown)
        }
    }

    @ViewBuilder private func repliesSection(_ root: ClubMoment) -> some View {
        if !root.isConcealed {
            Text(replyCount == 0 ? "No replies yet" : replyCount == 1 ? "1 reply" : "\(replyCount) replies")
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
            if root.canReply(isMember: isMember, readArchived: readArchived) {
                Button("Reply", systemImage: "arrowshape.turn.up.left") { sheet = .reply(root) }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("clubs-moment-reply")
            }
            ForEach(replies) { reply in card(reply) }
            if let after {
                Button("Load More Replies") { Task { await loadReplies(after: after) } }
                    .buttonStyle(.bordered)
                    .disabled(loading)
                    .accessibilityIdentifier("clubs-moment-replies-more")
            }
        }
    }

    private func perform(_ action: ClubMomentAction, on target: ClubMoment) {
        switch action {
        case .reveal: setReveal(true)
        case .hide: setReveal(false)
        case .react(let emoji, let enabled): react(target.id, emoji: emoji, enabled: enabled)
        case .edit: sheet = .edit(target)
        case .delete: removing = target
        case .report: sheet = .report(target)
        }
    }

    // Revealed text is dropped before the new request starts, so hiding never waits on the network.
    private func setReveal(_ value: Bool) {
        guard revealSpoilers != value else { return }
        revealSpoilers = value
        if !value { onHidden() }
        revealGeneration += 1
        activeRequest = nil
        moment = nil
        replies = []
        after = nil
        loaded = false
        Task { await load() }
    }

    private func load() async {
        guard signedIn else { return }
        let request = UUID()
        let generation = revealGeneration
        activeRequest = request
        defer { if activeRequest == request { activeRequest = nil } }
        do {
            let thread = try await store.momentThread(clubID: club.id, readID: read.id, momentID: momentID, revealSpoilers: revealSpoilers)
            guard signedIn, activeRequest == request, revealGeneration == generation, thread.moment.id == momentID else { return }
            moment = thread.moment
            replies = thread.moment.isConcealed ? [] : thread.replies
            after = thread.moment.isConcealed ? nil : thread.after
            replyCount = thread.moment.replyCount
            loaded = true
            error = nil
        } catch {
            guard activeRequest == request, revealGeneration == generation, !Task.isCancelled,
                  let message = error.clubMessage else { return }
            if error.clubRevokesAccess {
                clear()
                onRemoved()
            }
            self.error = message
        }
    }

    private func loadReplies(after cursor: String?) async {
        guard signedIn, !loading else { return }
        let request = UUID()
        let generation = revealGeneration
        activeRequest = request
        defer { if activeRequest == request { activeRequest = nil } }
        do {
            let page = try await store.momentReplies(clubID: club.id, readID: read.id, momentID: momentID, after: cursor,
                                                     revealSpoilers: revealSpoilers)
            guard signedIn, activeRequest == request, revealGeneration == generation, moment?.isConcealed == false else { return }
            let known = Set(replies.map(\.id))
            replies += page.replies.filter { !known.contains($0.id) }
            after = page.after
            replyCount = page.replyCount
            error = nil
        } catch {
            guard activeRequest == request, revealGeneration == generation, !Task.isCancelled else { return }
            fail(error, for: momentID)
        }
    }

    /// Replies page oldest first, so a new one appears only once every earlier page is loaded.
    private func showNewReplies() async {
        onChanged()
        if loading {
            notice = "Reply posted. Pull down to refresh the discussion."
        } else if after == nil {
            await loadReplies(after: replies.last?.pageCursor)
        } else {
            await refresh(momentID)
            notice = "Reply posted. Load more replies to reach it."
        }
    }

    private func refresh(_ id: String) async {
        guard signedIn else { return }
        let generation = revealGeneration
        do {
            let fresh = try await store.momentThread(clubID: club.id, readID: read.id, momentID: id, revealSpoilers: revealSpoilers).moment
            // After a reveal or hide, the load it started is the only response allowed to fill the screen.
            guard signedIn, revealGeneration == generation, fresh.id == id else { return }
            if id == momentID {
                guard moment != nil else { return }
                moment = fresh
                replyCount = fresh.replyCount
                if fresh.isConcealed {
                    replies = []
                    after = nil
                }
            } else if let index = replies.firstIndex(where: { $0.id == id }) {
                replies[index] = fresh
            }
            onChanged()
        } catch {
            guard revealGeneration == generation else { return }
            fail(error, for: id)
        }
    }

    private func react(_ id: String, emoji: String, enabled: Bool) {
        guard working.insert(id).inserted else { return }
        Task {
            defer { working.remove(id) }
            do {
                try await store.setMomentReaction(clubID: club.id, readID: read.id, momentID: id, emoji: emoji, enabled: enabled)
                error = nil
                await refresh(id)
            } catch {
                fail(error, for: id)
            }
        }
    }

    private func remove(_ target: ClubMoment) {
        guard working.insert(target.id).inserted else { return }
        Task {
            defer { working.remove(target.id) }
            do {
                try await store.deleteMoment(clubID: club.id, readID: read.id, momentID: target.id)
                error = nil
                forget(target.id)
            } catch {
                fail(error, for: target.id)
            }
        }
    }

    /// A 404 removes only that moment or reply; 401 and 403 mean nothing on screen can be trusted, so it is cleared and re-read.
    private func fail(_ error: any Error, for id: String) {
        guard let message = error.clubMessage else { return }
        self.error = message
        guard let response = error as? ClubsResponseError else { return }
        if response.status == 404 {
            forget(id)
            // A missing reply can also mean the whole club is gone; the moment's own 404 then closes this screen.
            if id != momentID { Task { await refresh(momentID) } }
        } else if response.status == 401 || response.code == "membership_required" {
            clear()
            Task {
                await load()
                if loaded { self.error = message }
            }
        }
    }

    private func forget(_ id: String) {
        if id == momentID {
            clear()
            onRemoved()
            dismiss()
        } else if replies.contains(where: { $0.id == id }) {
            replies.removeAll { $0.id == id }
            replyCount = max(0, replyCount - 1)
            onChanged()
        }
    }

    private func clear() {
        revealGeneration += 1
        activeRequest = nil
        moment = nil
        replies = []
        after = nil
        replyCount = 0
        loaded = false
        sheet = nil
        removing = nil
        notice = nil
    }
}
#endif
