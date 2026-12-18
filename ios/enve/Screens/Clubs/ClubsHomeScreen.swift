#if os(iOS)
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct ClubsHomeScreen: View {
    let connections: ClubConnectionStore
    let session: ProfileSession
    var invitation: ClubInvitationLink?
    var initialBook: Book?
    var initialSource: LibraryClubSource?
    var initialClubID: Int?

    @Environment(\.dismiss) private var dismiss
    @State private var selection: LibraryClubSource?
    @State private var showStandalone = false

    var body: some View {
        let sources = LibraryClubSource.available(in: session)
        let preferred = selection ?? initialSource ?? sources.first { $0.id == initialBook?.providerId }
        if invitation == nil, let source = preferred ?? sources.first,
           initialBook == nil || preferred != nil || !connections.hasSignedInInstance {
            if sources.contains(source) {
                LibraryClubsScreen(
                    session: session, api: LibraryClubsAPI(source: source, session: session),
                    sources: sources, initialBook: initialBook,
                    initialClubID: source == initialSource ? initialClubID : nil,
                    select: { selection = $0 }, close: { dismiss() },
                    standalone: connections.hasSignedInInstance ? { showStandalone = true } : nil
                )
                .id(source)
                .sheet(isPresented: $showStandalone, onDismiss: {
                    if connections.hasQueuedBook { dismiss() }
                }) {
                    StandaloneClubsHomeScreen(connections: connections, session: session, initialBook: initialBook)
                        .enveEnvironment(session: session)
                        .hearthPresentationBackground()
                }
            } else {
                ClubPage {
                    ClubHeading(overline: "Book Clubs", title: "Library unavailable")
                    ClubNote("Check this source in Settings, then reopen Book Clubs.")
                    QuietButton(title: "Done") { dismiss() }
                }
            }
        } else {
            StandaloneClubsHomeScreen(
                connections: connections, session: session, invitation: invitation, initialBook: initialBook
            )
        }
    }
}

private struct StandaloneClubsHomeScreen: View {
    let connections: ClubConnectionStore
    let session: ProfileSession
    var invitation: ClubInvitationLink? = nil
    var initialBook: Book? = nil

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var path: [Route] = []
    @State private var pendingPath: [Route]?
    @State private var destination: Destination?
    @State private var loadedSession: String?
    @State private var error: String?
    @State private var invite: ClubInvitationLink?
    @State private var inviteOrigin: ClubOrigin?
    @State private var startedInvitation = false
    @State private var joinOffered = false
    @State private var createOffered = false
    @State private var newProfile: ClubOrigin?
    @State private var landing: Route?
    @State private var unreadNotifications: (session: String, count: Int)?

    private enum Route: Hashable {
        case club(ClubOrigin, String)
        case discussion(ClubOrigin, ClubDiscussionLink)
        case notes(ClubOrigin)
        case notifications(ClubOrigin)
        case notificationTarget(ClubOrigin, ClubNotificationRoute)
    }

    private enum Destination: Identifiable {
        case create(ClubsStore), join(ClubsStore, code: String), account(ClubsStore), feed(ClubsStore)
        case servers, connect(ClubInvitationLink?)

        var id: String {
            switch self {
            case .create: "create"
            case .join: "join"
            case .account: "account"
            case .feed: "feed"
            case .servers: "servers"
            case .connect: "connect"
            }
        }

        var needsSession: Bool {
            switch self {
            case .create, .join, .account, .feed: true
            case .servers, .connect: false
            }
        }
    }

    private var sessionKey: String? {
        guard let store = connections.selected, let account = store.account else { return nil }
        return store.origin.id + "|" + account.id
    }

    private var loaded: Bool { loadedSession != nil && loadedSession == sessionKey }

    private var inviteStore: ClubsStore? {
        guard let invite else { return nil }
        if let inviteOrigin { return connections.store(for: inviteOrigin) }
        return connections.store(for: invite)
    }

    private var joinOfferKey: String? {
        guard let invite, invite.clubCode != nil, !joinOffered, destination == nil,
              let store = inviteStore, let account = store.account,
              store.origin == connections.selected?.origin, !showsRecoveryKey(store) else { return nil }
        return store.origin.id + "|" + account.id
    }

    var body: some View {
        NavigationStack(path: $path) {
            ClubPage {
                ClubHeading(overline: "Read together", title: "Book Clubs")
                if let invite { invitationPanel(invite) }
                if let store = connections.selected {
                    serverMenu(store)
                    if let error { ClubErrorLine(message: error) }
                    if store.account != nil {
                        signedIn(store)
                    } else {
                        ClubSignInView(store: store, invitation: inviteStore === store ? invite : nil) { event in
                            signUp(event, on: store)
                        }
                        .id(store.origin)
                    }
                } else {
                    welcome
                }
            }
            .navigationTitle("Book Clubs")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
                if let store = connections.selected, store.account != nil {
                    ToolbarItem(placement: .primaryAction) {
                        Button { destination = .account(store) } label: { Image(systemName: "person.crop.circle") }
                            .accessibilityLabel("Clubs account")
                    }
                }
            }
            .navigationDestination(for: Route.self) { route in routeScreen(route) }
            .task { startInvitation() }
            .task(id: sessionKey) { await startSession() }
            .task(id: path.isEmpty) {
                if path.isEmpty, loaded { await reload() }
            }
            .task(id: joinOfferKey) { offerJoin() }
            .onChange(of: connections.selected?.origin) { _, _ in
                path = []
                error = nil
                landing = nil
            }
            .refreshable { await reload() }
            .sheet(item: $destination, onDismiss: openPendingClub) { destination in
                switch destination {
                case .create(let store):
                    ClubStartEditor(store: store, input: .create(initialBook)) { openClub($0, on: store) }
                case .join(let store, let code):
                    ClubJoinEditor(store: store, initialCode: code) { id in
                        if code == invite?.clubCode { invite = nil }
                        openClub(id, on: store)
                    }
                case .account(let store):
                    ClubAccountScreen(store: store) { error = $0 }
                case .feed(let store):
                    ClubActivityFeedScreen(store: store) { id, discussion in openClub(id, discussion: discussion, on: store) }
                case .servers:
                    ClubServersScreen(connections: connections)
                case .connect(let link):
                    ClubConnectScreen(connections: connections, invitation: link) { pasted in
                        invite = pasted
                        inviteOrigin = nil
                        joinOffered = false
                    }
                }
            }
        }
        .tint(Hearth.accent)
    }

    private var welcome: some View {
        VStack(alignment: .leading, spacing: 16) {
            ClubPanel {
                Text("Read the same book with friends")
                    .font(.hearthDisplay(22, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
                Text("Connect Enve Library to start a club or join with an invitation code. Your books and clubs share one sign-in.")
                    .font(.hearthBody).foregroundStyle(hearth.textSecondary)
                NavigationLink {
                    SettingsParentGate { SourcesQuickConnectScreen() }
                } label: {
                    Label("Add Enve Library", systemImage: "plus").frame(minHeight: 44)
                }
                .accessibilityIdentifier("clubs-add-library")
            }
            QuietButton(title: "Connect a standalone club", systemImage: "server.rack") { destination = .connect(nil) }
                .accessibilityIdentifier("clubs-connect-first")
        }
    }

    private func serverMenu(_ store: ClubsStore) -> some View {
        Menu {
            ForEach(connections.instances) { instance in
                Button {
                    connections.select(instance.origin)
                } label: {
                    Label(instance.origin.displayHost, systemImage: instance.origin == store.origin ? "checkmark" : "server.rack")
                }
            }
            Divider()
            Button("Connect Another Server", systemImage: "plus") { destination = .connect(nil) }
            Button("Manage Servers", systemImage: "slider.horizontal.3") { destination = .servers }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "server.rack").font(.hearthUI(17)).foregroundStyle(hearth.ember)
                VStack(alignment: .leading, spacing: 2) {
                    Text(store.origin.displayHost).font(.hearthUI(15, weight: .semibold)).foregroundStyle(hearth.text)
                    Text(store.discovery?.name ?? "Book club server").font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 8)
                Image(systemName: "chevron.up.chevron.down").font(.hearthUI(13, weight: .semibold)).foregroundStyle(hearth.textSecondary)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .frame(minHeight: 52)
            .background {
                HearthChromeBackground(shape: .rounded(Hearth.radiusInner), fill: hearth.bgElevated, stroke: hearth.hairline,
                                       tint: hearth.bgElevated)
            }
        }
        .accessibilityLabel("Server, \(store.origin.displayHost)")
        .accessibilityHint("Switch servers or connect another")
        .accessibilityIdentifier("clubs-server-menu")
    }

    private func signedIn(_ store: ClubsStore) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            if showsRecoveryKey(store), let key = store.recoveryKey { recoveryPanel(key, store: store) }
            if let initialBook, loaded, !store.canCreateClubs {
                ClubPanel {
                    Text("Starting a club needs hosting permission").font(.hearthUI(17, weight: .semibold))
                    ClubNote("Ask an administrator of \(store.origin.displayHost) to make you a host, then start a club for “\(initialBook.title)”.")
                }
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { clubActions(store) }
                VStack(alignment: .leading, spacing: 10) { clubActions(store) }
            }
            if loaded, !store.canCreateClubs, store.discovery?.supportsRoles == true {
                ClubNote("Hosts start clubs on this server. Ask its administrator if you’d like to host one.")
                    .accessibilityIdentifier("clubs-hosting-note")
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { memberActions(store) }
                VStack(alignment: .leading, spacing: 10) { memberActions(store) }
            }
            if !loaded {
                if error == nil {
                    ProgressView().accessibilityLabel("Loading clubs")
                } else {
                    QuietButton(title: "Try Again", systemImage: "arrow.clockwise") { Task { await reload() } }
                }
            } else if store.clubSummaries.isEmpty {
                ClubPanel {
                    Text("Your reading group starts here.").font(.hearthUI(17, weight: .semibold))
                    Text(store.canCreateClubs ? "Start a private club or join friends with an invitation."
                                              : "Join friends with a club invitation.")
                        .font(.hearthBody).foregroundStyle(hearth.textSecondary)
                }
            } else {
                ForEach(store.clubSummaries) { club in
                    NavigationLink(value: Route.club(store.origin, club.id)) {
                        ClubPanel {
                            Label(club.name, systemImage: "books.vertical").font(.hearthUI(17, weight: .semibold))
                            if let current = club.currentTitle {
                                Text(current).font(.hearthBody).foregroundStyle(hearth.textSecondary)
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    @ViewBuilder private func clubActions(_ store: ClubsStore) -> some View {
        if store.canCreateClubs {
            EmberButton(title: "Start a Club", systemImage: "plus") { destination = .create(store) }
                .accessibilityIdentifier("clubs-create")
        }
        QuietButton(title: "Join a Club", systemImage: "person.badge.plus") { destination = .join(store, code: "") }
            .accessibilityIdentifier("clubs-join")
    }

    @ViewBuilder private func memberActions(_ store: ClubsStore) -> some View {
        if store.discovery?.features.contains("club-feed") == true {
            QuietButton(title: "Club Feed", systemImage: "text.bubble") { destination = .feed(store) }
                .accessibilityIdentifier("clubs-feed")
        }
        QuietButton(title: "My Club Notes", systemImage: "note.text") { path.append(.notes(store.origin)) }
            .accessibilityIdentifier("clubs-my-notes")
        if store.discovery?.supportsNotifications == true {
            let unread = unreadNotifications.flatMap { $0.session == sessionKey ? $0.count : nil } ?? 0
            QuietButton(title: unread > 0 ? "Notifications (\(unread))" : "Notifications",
                        systemImage: unread > 0 ? "bell.badge" : "bell") { path.append(.notifications(store.origin)) }
                .accessibilityLabel(unread > 0 ? "Notifications, \(unread) unread" : "Notifications")
                .accessibilityIdentifier("clubs-notifications")
        }
    }

    private func showsRecoveryKey(_ store: ClubsStore) -> Bool {
        store.recoveryKey != nil && (store.profile?.hasPassword == true || newProfile == store.origin)
    }

    private func recoveryPanel(_ key: String, store: ClubsStore) -> some View {
        let hasPassword = store.profile?.hasPassword == true
        return ClubPanel {
            Overline("Save this now", color: hearth.ember)
            Text("Your recovery key").font(.hearthDisplay(20, weight: .semibold)).accessibilityAddTraits(.isHeader)
            ClubRecoveryKeyText(key: key)
            ClubNote(hasPassword
                ? "It restores your profile if you forget your password. Enve won’t show this key again after you continue."
                : "It’s the only way back into this profile on another device. You can see it again in Clubs Account.")
            if landing != nil { ClubNote("Your club opens next.") }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { recoveryActions(key, store: store) }
                VStack(alignment: .leading, spacing: 10) { recoveryActions(key, store: store) }
            }
        }
    }

    @ViewBuilder private func recoveryActions(_ key: String, store: ClubsStore) -> some View {
        QuietButton(title: "Copy", systemImage: "doc.on.doc") {
            // Keeps the key off Universal Clipboard and clears it shortly after.
            UIPasteboard.general.setItems([[UTType.utf8PlainText.identifier: key]],
                                          options: [.localOnly: true, .expirationDate: Date.now.addingTimeInterval(120)])
        }
        EmberButton(title: "I’ve Saved It", systemImage: "checkmark") {
            do {
                try store.acknowledgeRecoveryKey()
                newProfile = nil
                openLanding()
            } catch { self.error = error.localizedDescription }
        }
        .accessibilityIdentifier("clubs-recovery-saved")
    }

    @ViewBuilder private func invitationPanel(_ link: ClubInvitationLink) -> some View {
        let target = inviteStore
        ClubPanel {
            Overline("Invitation", color: hearth.ember)
            Text(link.clubCode == nil ? "You’re invited to join a server" : "You’re invited to a book club")
                .font(.hearthDisplay(20, weight: .semibold))
                .accessibilityAddTraits(.isHeader)
            if let origin = target?.origin ?? link.origin {
                Text(origin.string)
                    .font(.hearthUI(15, weight: .medium).monospaced())
                    .textSelection(.enabled)
                    .accessibilityLabel("Invitation from \(origin.string)")
                    .accessibilityIdentifier("clubs-invitation-origin")
            }
            if let target {
                if target.origin != connections.selected?.origin {
                    ClubNote("This invitation is for a different server than the one shown below.")
                    QuietButton(title: "Switch to \(target.origin.displayHost)") { connections.select(target.origin) }
                } else if target.account == nil {
                    ClubNote(link.signupInvitation == nil ? "Sign in or create a profile below to accept."
                                                          : "Create a profile below to accept. Your sign-up invitation is filled in.")
                } else if let code = link.clubCode {
                    EmberButton(title: "Join Club", systemImage: "person.badge.plus") { destination = .join(target, code: code) }
                        .accessibilityIdentifier("clubs-invitation-join")
                } else {
                    ClubNote("You already have a profile on this server, so this sign-up invitation isn’t needed.")
                }
            } else if link.origin != nil {
                ClubNote("Connect to this server to continue. Nothing about you is sent until you choose to sign in.")
                EmberButton(title: "Review Server", systemImage: "server.rack") { destination = .connect(link) }
                    .accessibilityIdentifier("clubs-invitation-review")
            } else if connections.instances.isEmpty {
                ClubNote("This invitation doesn’t say which server it’s for. Ask the person who invited you for the server address, then connect it.")
                EmberButton(title: "Connect a Server", systemImage: "plus") { destination = .connect(nil) }
            } else {
                ClubNote("This invitation doesn’t say which server it’s for. Choose the one it came from.")
                ForEach(connections.instances) { instance in
                    QuietButton(title: instance.origin.displayHost, systemImage: "server.rack") {
                        inviteOrigin = instance.origin
                        connections.select(instance.origin)
                    }
                }
            }
            Button("Dismiss Invitation") { invite = nil }
                .font(.hearthUI(15))
                .foregroundStyle(hearth.textSecondary)
                .frame(minHeight: 44, alignment: .leading)
                .accessibilityIdentifier("clubs-invitation-dismiss")
        }
    }

    @ViewBuilder private func routeScreen(_ route: Route) -> some View {
        switch route {
        case .club(let origin, let id):
            if let store = connections.store(for: origin), let account = store.account {
                ClubDashboard(store: store, session: session, account: account, clubID: id, closeClubs: { dismiss() })
            } else {
                signedOutPage
            }
        case .discussion(let origin, let link):
            if let store = connections.store(for: origin), let account = store.account {
                ClubDiscussionLinkScreen(store: store, session: session, account: account, link: link, closeClubs: { dismiss() })
            } else {
                signedOutPage
            }
        case .notes(let origin):
            if let store = connections.store(for: origin), let account = store.account {
                ClubNotesScreen(store: store, account: account, source: .personal)
            } else {
                signedOutPage
            }
        case .notifications(let origin):
            if let store = connections.store(for: origin), let account = store.account {
                ClubNotificationsScreen(store: store, account: account) { route in
                    path.append(.notificationTarget(origin, route))
                }
            } else {
                signedOutPage
            }
        case .notificationTarget(let origin, let route):
            if let store = connections.store(for: origin), let account = store.account {
                ClubNotificationTargetScreen(store: store, session: session, account: account, route: route,
                                             closeClubs: { dismiss() })
            } else {
                signedOutPage
            }
        }
    }

    private var signedOutPage: some View {
        ClubPage { ClubNote("You’re no longer signed in to this server.") }
    }

    private func startInvitation() {
        guard !startedInvitation else { return }
        startedInvitation = true
        guard let invitation else { return }
        invite = invitation
        if let store = connections.store(for: invitation) {
            connections.select(store.origin)
        } else if invitation.origin != nil {
            destination = .connect(invitation)
        }
    }

    private func offerJoin() {
        guard joinOfferKey != nil, let store = inviteStore, let code = invite?.clubCode else { return }
        joinOffered = true
        destination = .join(store, code: code)
    }

    private func startSession() async {
        guard let store = connections.selected, store.account != nil else {
            path = []
            landing = nil
            if destination?.needsSession == true { destination = nil }
            return
        }
        error = nil
        try? await store.refreshDiscovery()
        await reload()
        if !showsRecoveryKey(store) { openLanding() }
        guard !Task.isCancelled, initialBook != nil, !createOffered, destination == nil else { return }
        let hosts = [store] + connections.signedInStores.filter { $0 !== store }
        guard let host = hosts.first(where: { $0.canCreateClubs }) else { return }
        createOffered = true
        connections.select(host.origin)
        destination = .create(host)
    }

    private func reload() async {
        guard let store = connections.selected, let key = sessionKey else { return }
        do {
            try await store.refreshClubs()
            loadedSession = key
            error = nil
        } catch is CancellationError {
            return
        } catch {
            if !Task.isCancelled { self.error = error.localizedDescription }
            return
        }
        // The count is a hint on the button; the notifications screen reports its own loading errors.
        guard store.discovery?.supportsNotifications == true else { return }
        let count = try? await store.unreadNotificationCount()
        guard key == sessionKey else { return }
        unreadNotifications = count.map { (session: key, count: $0) }
    }

    private func openClub(_ id: String, discussion: ClubDiscussionLink? = nil, on store: ClubsStore) {
        var routes = [Route.club(store.origin, id)]
        if let discussion { routes.append(.discussion(store.origin, discussion)) }
        pendingPath = routes
        destination = nil
    }

    // The key panel is armed before the request so an invitation's join step can't open ahead of it.
    private func signUp(_ event: ClubSignInView.SignUp, on store: ClubsStore) {
        switch event {
        case .started:
            newProfile = store.origin
        case .failed:
            newProfile = nil
        case .finished(let joinedClubID):
            guard let joinedClubID else { return }
            invite = nil
            landing = .club(store.origin, joinedClubID)
        }
    }

    private func openLanding() {
        guard let landing, case .club(let origin, _) = landing, origin == connections.selected?.origin else { return }
        self.landing = nil
        path = [landing]
    }

    private func openPendingClub() {
        guard let pendingPath else { return }
        self.pendingPath = nil
        path = pendingPath
        Task { await reload() }
    }
}
#endif
