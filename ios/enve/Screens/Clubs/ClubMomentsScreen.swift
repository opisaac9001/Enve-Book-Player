#if os(iOS)
import SwiftUI

struct ClubMomentsScreen: View {
    let store: ClubsStore
    let account: ClubAccount
    let club: ClubDetails
    let read: ClubRead

    @State private var moments: [ClubMoment] = []
    // Spoilers the member asked to see, keyed by moment. The listed copy stays concealed so hiding again needs no request.
    @State private var revealed: [String: ClubMoment] = [:]
    // Bumped whenever a moment is hidden again, so a response requested while it was revealed is discarded.
    @State private var revealVersions: [String: Int] = [:]
    @State private var working: Set<String> = []
    @State private var before: String?
    @State private var archived = false
    @State private var checkpoints: [ClubCheckpoint] = []
    @State private var loaded = false
    @State private var activeRequest: UUID?
    @State private var sheet: Sheet?
    @State private var removing: ClubMoment?
    @State private var error: String?
    @State private var notice: String?

    private enum Sheet: Identifiable {
        case compose, edit(ClubMoment), report(ClubMoment)

        var id: String {
            switch self {
            case .compose: "compose"
            case .edit(let moment): "edit-" + moment.id
            case .report(let moment): "report-" + moment.id
            }
        }
    }

    private var isMember: Bool { club.members.contains { $0.id == account.id } }
    private var canManage: Bool { store.canManage(club) }
    private var readArchived: Bool { archived || read.closedAt != nil }
    private var signedIn: Bool { store.account?.id == account.id }
    private var loading: Bool { activeRequest != nil }

    var body: some View {
        ClubPage {
            ClubHeading(overline: read.title, title: "Reading Moments")
            if signedIn {
                intro
                if let notice { Label(notice, systemImage: "checkmark.circle").font(.callout) }
                if let error { ClubErrorLine(message: error) }
                if !loaded {
                    if loading || error == nil {
                        ProgressView().accessibilityLabel("Loading moments")
                    } else {
                        Button("Try Again") { Task { await load() } }
                    }
                } else if moments.isEmpty {
                    ClubPanel {
                        Text(readArchived ? "No moments were shared during this read."
                                          : "Share a thought, a quote, a reaction or a prediction as you read.")
                            .foregroundStyle(.secondary)
                    }
                } else {
                    ForEach(moments) { moment in card(moment) }
                }
                if let before {
                    Button("Load Older Moments") { Task { await load(before: before) } }
                        .buttonStyle(.bordered)
                        .disabled(loading)
                        .accessibilityIdentifier("clubs-moments-older")
                }
            } else {
                ClubNote("You’re no longer signed in to this server.")
            }
        }
        .navigationTitle("Reading Moments")
        .navigationBarTitleDisplayMode(.inline)
        .task { if !loaded { await load() } }
        .refreshable { await load() }
        .onChange(of: signedIn) { _, signedIn in
            if !signedIn { clear() }
        }
        .sheet(item: $sheet) { sheet in
            switch sheet {
            case .compose:
                ClubMomentEditor(store: store, clubID: club.id, readID: read.id, mode: .new(checkpoints: checkpoints)) {
                    notice = "Moment shared."
                    Task { await load() }
                }
            case .edit(let moment):
                ClubMomentEditor(store: store, clubID: club.id, readID: read.id, mode: .edit(moment)) {
                    Task { await refresh(moment.id) }
                }
            case .report(let moment):
                ClubMomentReportEditor(store: store, clubID: club.id, readID: read.id, moment: moment) {
                    notice = "Report sent to the club’s host."
                }
            }
        }
        .alert(removing?.isMine == false ? "Remove this moment?" : "Delete this moment?",
               isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { moment in
            Button(moment.isMine ? "Delete" : "Remove", role: .destructive) { remove(moment) }
            Button("Cancel", role: .cancel) {}
        } message: { moment in
            Text(moment.replyCount > 0 ? "Its replies are removed with it. This can’t be undone." : "This can’t be undone.")
        }
    }

    @ViewBuilder private var intro: some View {
        if readArchived {
            ClubNote("This read is finished, so new moments, replies and edits are closed. Predictions are open to everyone now.")
        } else if isMember {
            Button("Share a Moment", systemImage: "square.and.pencil") { sheet = .compose }
                .buttonStyle(.borderedProminent)
                .disabled(!loaded)
                .accessibilityIdentifier("clubs-moments-compose")
        }
        if !isMember {
            ClubNote("You’re viewing this club as an administrator. You can remove moments; sharing, reacting and reporting are for members.")
        }
    }

    private func card(_ listed: ClubMoment) -> some View {
        let onRequest = revealed[listed.id]
        let shown = onRequest ?? listed
        return ClubMomentCard(moment: shown, isMember: isMember, canManage: canManage, readArchived: readArchived,
                              viewerID: account.id, revealedOnRequest: onRequest != nil, working: working.contains(listed.id)) { action in
            perform(action, on: shown)
        } footer: {
            if !shown.isConcealed, shown.replyCount > 0 || shown.canReply(isMember: isMember, readArchived: readArchived) {
                NavigationLink {
                    ClubMomentDetailScreen(store: store, account: account, club: club, read: read, momentID: listed.id,
                                           readArchived: readArchived, revealSpoilers: onRequest != nil,
                                           onChanged: { Task { await refresh(listed.id) } },
                                           onRemoved: {
                                               drop(listed.id)
                                               Task { await verifyAccess() }
                                           }, onHidden: { hide(listed.id) })
                } label: {
                    Label(shown.replyCount == 0 ? "Reply" : shown.replyCount == 1 ? "1 reply" : "\(shown.replyCount) replies",
                          systemImage: "bubble.left")
                        .frame(minHeight: 44)
                }
                .accessibilityIdentifier("clubs-moment-replies-\(listed.id)")
            }
        }
    }

    private func perform(_ action: ClubMomentAction, on moment: ClubMoment) {
        switch action {
        case .reveal: reveal(moment.id)
        case .hide: hide(moment.id)
        case .react(let emoji, let enabled): react(moment.id, emoji: emoji, enabled: enabled)
        case .edit: sheet = .edit(moment)
        case .delete: removing = moment
        case .report: sheet = .report(moment)
        }
    }

    private func load(before cursor: String? = nil) async {
        guard signedIn, cursor == nil || !loading else { return }
        let request = UUID()
        activeRequest = request
        defer { if activeRequest == request { activeRequest = nil } }
        do {
            let page = try await store.moments(clubID: club.id, readID: read.id, before: cursor)
            guard activeRequest == request else { return }
            if cursor == nil {
                // The composer needs the plan as it is now, not as it was when this screen opened.
                let details: ClubReadDetails = try await store.request("clubs/\(club.id)/reads/\(read.id)")
                guard activeRequest == request else { return }
                checkpoints = details.checkpoints
                moments = page.moments
            } else {
                let known = Set(moments.map(\.id))
                moments += page.moments.filter { !known.contains($0.id) }
            }
            let concealed = Set(moments.lazy.filter(\.isConcealed).map(\.id))
            for id in revealed.keys where !concealed.contains(id) { hide(id) }
            before = page.before
            archived = page.archived
            loaded = true
            error = nil
        } catch {
            guard activeRequest == request, !Task.isCancelled, let message = error.clubMessage else { return }
            if error.clubRevokesAccess { clear() }
            self.error = message
        }
    }

    private func hide(_ id: String) {
        revealVersions[id, default: 0] += 1
        revealed.removeValue(forKey: id)
    }

    /// Re-reads one moment in place so older pages and the scroll position survive a reaction, edit or reply.
    private func refresh(_ id: String) async {
        while signedIn, moments.contains(where: { $0.id == id }) {
            let onRequest = revealed[id] != nil
            let version = revealVersions[id, default: 0]
            do {
                let fresh = try await store.momentThread(clubID: club.id, readID: read.id, momentID: id, revealSpoilers: onRequest).moment
                guard signedIn, fresh.id == id, let index = moments.firstIndex(where: { $0.id == id }) else { return }
                // Revealing or hiding during the request changes what may be shown, so the answer is asked for again.
                guard revealVersions[id, default: 0] == version, (revealed[id] != nil) == onRequest else { continue }
                if !onRequest {
                    moments[index] = fresh
                } else if !fresh.isConcealed, moments[index].isConcealed {
                    revealed[id] = fresh
                } else {
                    // Text fetched with a reveal never becomes the listed copy.
                    hide(id)
                    continue
                }
                return
            } catch {
                fail(error, for: id)
                return
            }
        }
    }

    private func reveal(_ id: String) {
        guard working.insert(id).inserted else { return }
        let version = revealVersions[id, default: 0]
        Task {
            defer { working.remove(id) }
            do {
                let fresh = try await store.momentThread(clubID: club.id, readID: read.id, momentID: id, revealSpoilers: true).moment
                guard signedIn, fresh.id == id, revealVersions[id, default: 0] == version,
                      moments.contains(where: { $0.id == id && $0.isConcealed }) else { return }
                if fresh.isConcealed {
                    error = "This moment can’t be revealed yet."
                } else {
                    revealed[id] = fresh
                    error = nil
                }
            } catch {
                fail(error, for: id)
            }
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

    private func remove(_ moment: ClubMoment) {
        guard working.insert(moment.id).inserted else { return }
        Task {
            defer { working.remove(moment.id) }
            do {
                try await store.deleteMoment(clubID: club.id, readID: read.id, momentID: moment.id)
                drop(moment.id)
                notice = moment.isMine ? "Moment deleted." : "Moment removed."
                error = nil
            } catch {
                fail(error, for: moment.id)
            }
        }
    }

    /// A 404 removes only that moment unless the club itself is gone; 401 and 403 mean nothing on screen can be trusted.
    private func fail(_ error: any Error, for id: String) {
        guard let message = error.clubMessage else { return }
        self.error = message
        guard let response = error as? ClubsResponseError else { return }
        if response.status == 404 {
            drop(id)
            Task { await verifyAccess() }
        } else if response.status == 401 || response.code == "membership_required" {
            clear()
            Task {
                await load()
                if loaded { self.error = message }
            }
        }
    }

    private func verifyAccess() async {
        guard signedIn else { return }
        do {
            _ = try await store.moments(clubID: club.id, readID: read.id)
        } catch {
            guard error.clubRevokesAccess, let message = error.clubMessage else { return }
            clear()
            self.error = message
        }
    }

    private func drop(_ id: String) {
        moments.removeAll { $0.id == id }
        hide(id)
    }

    private func clear() {
        activeRequest = nil
        moments = []
        for id in revealed.keys { revealVersions[id, default: 0] += 1 }
        revealed = [:]
        checkpoints = []
        before = nil
        loaded = false
        sheet = nil
        removing = nil
        notice = nil
    }
}

enum ClubMomentAction {
    case reveal, hide, react(emoji: String, enabled: Bool), edit, delete, report
}

// Renders only what `ClubMoment` exposes; a concealed moment has no body, quote or passage to read.
struct ClubMomentCard<Footer: View>: View {
    let moment: ClubMoment
    let isMember: Bool
    let canManage: Bool
    let readArchived: Bool
    let viewerID: String
    var revealedOnRequest = false
    var working = false
    let perform: (ClubMomentAction) -> Void
    @ViewBuilder var footer: Footer

    @Environment(\.hearth) private var hearth

    var body: some View {
        ClubPanel {
            header
            if let concealment = moment.concealment {
                concealed(concealment)
            } else {
                if let label = moment.checkpointLabel {
                    Label(label, systemImage: "flag").font(.caption).foregroundStyle(.secondary)
                }
                gate
                content
                reactions
            }
            footer
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("clubs-moment-\(moment.id)")
    }

    private var header: some View {
        HStack(alignment: .top) {
            ClubAvatar(name: moment.authorName, isYou: moment.isMine)
            VStack(alignment: .leading, spacing: 2) {
                Text(moment.authorName).font(.subheadline.weight(.semibold))
                Text("\(moment.kind.displayName) · \(moment.createdAt, style: .relative)\(moment.editedAt == nil ? "" : " · edited")")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Spacer(minLength: 4)
            if working { ProgressView().controlSize(.small).accessibilityLabel("Working") }
            menu
        }
    }

    @ViewBuilder private var menu: some View {
        let canEdit = moment.canEdit(readArchived: readArchived)
        let canReport = moment.canReport(isMember: isMember)
        let canDelete = moment.canDelete(canManage: canManage)
        if canEdit || canReport || canDelete {
            Menu {
                if canEdit { Button("Edit", systemImage: "pencil") { perform(.edit) } }
                if canReport { Button("Report", systemImage: "flag") { perform(.report) } }
                if canDelete {
                    Button(moment.isMine ? "Delete" : "Remove as Host", systemImage: "trash", role: .destructive) { perform(.delete) }
                }
            } label: {
                Image(systemName: "ellipsis").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
            }
            .disabled(working)
            .accessibilityLabel("Actions for \(moment.authorName)’s \(moment.kind.displayName.lowercased())")
        }
    }

    @ViewBuilder private func concealed(_ concealment: ClubMomentConcealment) -> some View {
        Label(title(for: concealment), systemImage: "eye.slash").font(.subheadline.weight(.semibold))
        Text(concealment.explanation).font(.callout).foregroundStyle(.secondary)
            .fixedSize(horizontal: false, vertical: true)
        if concealment.canRevealOnRequest {
            Button("Reveal Spoiler", systemImage: "eye") { perform(.reveal) }
                .buttonStyle(.bordered)
                .disabled(working)
                .accessibilityIdentifier("clubs-reveal-moment-\(moment.id)")
        }
    }

    private func title(for concealment: ClubMomentConcealment) -> String {
        switch concealment {
        case .spoiler: "Spoiler hidden"
        case .prediction: "Prediction sealed"
        case .unknown: "Hidden for now"
        }
    }

    @ViewBuilder private var gate: some View {
        let place = moment.checkpointLabel.map { "“\($0)”" } ?? "its checkpoint"
        if moment.gate == .spoiler {
            HStack {
                Label("Spoiler", systemImage: "eye").font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                Spacer(minLength: 4)
                if revealedOnRequest {
                    Button("Hide Again") { perform(.hide) }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("clubs-hide-moment-\(moment.id)")
                }
            }
            if moment.isMine {
                ClubNote("Hidden from members who haven’t checked in at \(place), unless they choose to reveal it.")
            }
        } else if moment.gate == .prediction {
            Label("Prediction", systemImage: "sparkles").font(.caption.weight(.semibold)).foregroundStyle(.secondary)
            if moment.isMine, !readArchived {
                ClubNote("Only you can see this until members check in at \(place) or the read ends. Predictions can’t be edited.")
            }
        }
    }

    @ViewBuilder private var content: some View {
        if let quote = moment.quote, !quote.isEmpty {
            Text(quote).font(.body.italic()).textSelection(.enabled)
                .padding(.leading, 10)
                .overlay(alignment: .leading) { Rectangle().fill(hearth.ember).frame(width: 2).accessibilityHidden(true) }
                .accessibilityLabel("Quote: \(quote)")
        }
        if let passage = moment.passage {
            ClubNote(passage.explanation + " Enve shows the words only. It doesn’t open your own copy at this place, because editions differ.")
        }
        if let body = moment.body, !body.isEmpty {
            Text(body).textSelection(.enabled)
        }
    }

    @ViewBuilder private var reactions: some View {
        let summary = moment.reactionSummary(viewerID: viewerID)
        if moment.canReact(isMember: isMember) {
            ScrollView(.horizontal) {
                HStack(spacing: 5) {
                    ForEach(ClubReaction.choices, id: \.self) { emoji in
                        let count = summary.first { $0.emoji == emoji }?.count ?? 0
                        let mine = moment.viewerReacted(emoji, viewerID: viewerID)
                        Button {
                            perform(.react(emoji: emoji, enabled: !mine))
                        } label: {
                            Text(count == 0 ? emoji : "\(emoji) \(count)").font(.subheadline)
                        }
                        .buttonStyle(.bordered)
                        .tint(mine ? hearth.ember : .secondary)
                        .accessibilityLabel("\(emoji), \(count) reactions")
                        .accessibilityAddTraits(mine ? .isSelected : [])
                    }
                }
            }
            .scrollIndicators(.hidden)
            .disabled(working)
        } else if !summary.isEmpty {
            Text(summary.map { "\($0.emoji) \($0.count)" }.joined(separator: "   "))
                .font(.subheadline)
                .accessibilityLabel("Reactions: " + summary.map { "\($0.emoji) \($0.count)" }.joined(separator: ", "))
        }
    }
}

extension ClubMomentCard where Footer == EmptyView {
    init(moment: ClubMoment, isMember: Bool, canManage: Bool, readArchived: Bool, viewerID: String,
         revealedOnRequest: Bool = false, working: Bool = false, perform: @escaping (ClubMomentAction) -> Void) {
        self.init(moment: moment, isMember: isMember, canManage: canManage, readArchived: readArchived, viewerID: viewerID,
                  revealedOnRequest: revealedOnRequest, working: working, perform: perform) { EmptyView() }
    }
}
#endif
