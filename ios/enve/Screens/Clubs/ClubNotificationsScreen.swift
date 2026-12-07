#if os(iOS)
import SwiftUI

enum ClubNotificationRoute: Hashable {
    case club(clubID: String, section: ClubDashboard.Section)
    case session(clubID: String, sessionID: String)
    case read(clubID: String, readID: String)
    case moments(clubID: String)

    var clubID: String {
        switch self {
        case .club(let clubID, _), .session(let clubID, _), .read(let clubID, _), .moments(let clubID): clubID
        }
    }
}

struct ClubNotificationsScreen: View {
    let store: ClubsStore
    let account: ClubAccount
    let open: (ClubNotificationRoute) -> Void

    @Environment(\.hearth) private var hearth
    @State private var notifications: [ClubNotification] = []
    // Rows the server confirmed as read during this visit; never saved on the device.
    @State private var confirmedRead: Set<String> = []
    @State private var before: String?
    @State private var unreadCount = 0
    @State private var unreadOnly = false
    @State private var loaded = false
    @State private var activeRequest: UUID?
    @State private var marking: Set<String> = []
    @State private var markingAll = false
    @State private var explained: ClubNotification?
    @State private var pendingRoute: ClubNotificationRoute?
    @State private var opening = false
    @State private var error: String?

    private var loading: Bool { activeRequest != nil }
    private var signedIn: Bool { store.account?.id == account.id }

    var body: some View {
        ClubPage {
            ClubHeading(overline: "Book Clubs", title: "Notifications")
            if signedIn {
                summary
                if let error { ClubErrorLine(message: error) }
                if !loaded {
                    if loading || error == nil {
                        ProgressView().accessibilityLabel("Loading notifications")
                    } else {
                        Button("Try Again") { Task { await load() } }
                    }
                } else if notifications.isEmpty {
                    ClubPanel {
                        Text(unreadOnly ? "No unread notifications."
                                        : "Club news, session changes and the reminders you turn on will appear here.")
                            .foregroundStyle(.secondary)
                    }
                } else {
                    ForEach(notifications) { notification in row(notification) }
                }
                if let before {
                    Button("Load Older Notifications") { Task { await load(before: before) } }
                        .buttonStyle(.bordered)
                        .disabled(loading || markingAll)
                        .accessibilityIdentifier("clubs-notifications-older")
                }
            } else {
                ClubNote("You’re no longer signed in to this server.")
            }
        }
        .navigationTitle("Notifications")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .refreshable { await load() }
        .onChange(of: signedIn) { _, signedIn in
            if !signedIn { clear() }
        }
        .sheet(item: $explained, onDismiss: openPendingRoute) { notification in
            ClubNotificationExplanation(store: store, notification: notification) { route in
                pendingRoute = route
                explained = nil
            }
        }
    }

    private var summary: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(unreadCount == 0 ? "You’re all caught up." : "\(unreadCount) unread")
                .font(.hearthUI(17, weight: .semibold))
                .accessibilityIdentifier("clubs-notifications-unread")
            HStack(spacing: 8) {
                HearthChip(title: "All", isSelected: !unreadOnly) { setUnreadOnly(false) }
                HearthChip(title: "Unread", isSelected: unreadOnly) { setUnreadOnly(true) }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Show")
            if unreadCount > 0 {
                QuietButton(title: "Mark All Read", systemImage: "checkmark.circle") { markAllRead() }
                    .clubDisabled(markingAll || loading || !marking.isEmpty)
                    .accessibilityIdentifier("clubs-notifications-read-all")
            }
            ClubNote("Notifications stay inside Book Clubs. Enve doesn’t send alerts for them.")
        }
    }

    private func row(_ notification: ClubNotification) -> some View {
        let unread = isUnread(notification)
        let context = [notification.actor?.name, notification.clubName].compactMap { $0 }.joined(separator: " · ")
        return ClubPanel {
            Button { activate(notification) } label: {
                HStack(alignment: .top, spacing: 12) {
                    Image(systemName: icon(for: notification.kind))
                        .font(.hearthUI(17))
                        .foregroundStyle(unread ? hearth.ember : hearth.textSecondary)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(notification.displayTitle)
                            .font(.hearthUI(16, weight: unread ? .semibold : .regular))
                            .multilineTextAlignment(.leading)
                        if !context.isEmpty {
                            Text(context).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                                .multilineTextAlignment(.leading)
                        }
                        Text(notification.createdAt, style: .relative)
                            .font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                    }
                    Spacer(minLength: 4)
                    if unread {
                        Circle().fill(hearth.ember).frame(width: 9, height: 9).padding(.top, 6).accessibilityHidden(true)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(marking.contains(notification.id) || markingAll)
            .accessibilityElement(children: .combine)
            .accessibilityValue(unread ? "Unread" : "Read")
            .accessibilityHint(hint(for: notification))
            .accessibilityIdentifier("clubs-notification-\(notification.id)")
            if unread {
                Button("Mark Read") { Task { await markRead(notification) } }
                    .buttonStyle(.bordered)
                    .disabled(marking.contains(notification.id) || markingAll)
                    .accessibilityLabel("Mark read: \(notification.displayTitle)")
                    .accessibilityIdentifier("clubs-notification-read-\(notification.id)")
            }
        }
    }

    private func isUnread(_ notification: ClubNotification) -> Bool {
        notification.isUnread && !confirmedRead.contains(notification.id)
    }

    private func icon(for kind: ClubNotificationKind) -> String {
        switch kind {
        case .reply: "arrowshape.turn.up.left"
        case .mention: "at"
        case .follow, .followRequest, .followAccepted: "person.badge.plus"
        case .clubPoll: "chart.bar"
        case .clubRead: "book"
        case .clubEvent, .clubEventChanged, .reminderSession: "calendar"
        case .clubMoment: "sparkles"
        case .clubMeetingPoll: "calendar.badge.clock"
        case .reminderCheckpoint: "flag"
        case .other: "bell"
        }
    }

    private func route(for notification: ClubNotification) -> ClubNotificationRoute? {
        switch notification.destination {
        case .session(let clubID, let sessionID):
            return store.discovery?.supportsReadingSessions == true ? .session(clubID: clubID, sessionID: sessionID) : nil
        case .checkpoint(let clubID, let readID, _):
            return .read(clubID: clubID, readID: readID)
        case .club(let clubID):
            switch notification.kind {
            case .clubPoll: return .club(clubID: clubID, section: .next)
            case .clubEvent, .clubEventChanged, .reminderSession: return .club(clubID: clubID, section: .sessions)
            case .clubMoment where store.discovery?.supportsReadingMoments == true: return .moments(clubID: clubID)
            default: return .club(clubID: clubID, section: .now)
            }
        case .meetingPoll, .socialPost, .profile, .none:
            return nil
        }
    }

    private func hint(for notification: ClubNotification) -> String {
        switch route(for: notification) {
        case .session?: "Opens the session"
        case .read?: "Opens the reading plan"
        case .moments?: "Opens the club’s reading moments"
        case .club?: "Opens the club"
        case nil: "Explains where to find this"
        }
    }

    private func setUnreadOnly(_ value: Bool) {
        guard unreadOnly != value else { return }
        unreadOnly = value
        notifications = []
        before = nil
        loaded = false
        Task { await load() }
    }

    private func activate(_ notification: ClubNotification) {
        guard !opening, !marking.contains(notification.id), !markingAll else { return }
        opening = true
        Task {
            defer { opening = false }
            if isUnread(notification) {
                guard await markRead(notification) else { return }
            }
            guard signedIn, !Task.isCancelled else { return }
            if let route = route(for: notification) {
                open(route)
            } else {
                explained = notification
            }
        }
    }

    private func openPendingRoute() {
        guard let route = pendingRoute else { return }
        pendingRoute = nil
        if signedIn { open(route) }
    }

    private func load(before cursor: String? = nil) async {
        guard signedIn, cursor == nil || !loading else { return }
        let request = UUID()
        activeRequest = request
        defer { if activeRequest == request { activeRequest = nil } }
        do {
            let page = try await store.notifications(before: cursor, unreadOnly: unreadOnly)
            guard activeRequest == request else { return }
            if cursor == nil {
                notifications = page.notifications
                confirmedRead = []
            } else {
                let known = Set(notifications.map(\.id))
                notifications += page.notifications.filter { !known.contains($0.id) }
            }
            before = page.before
            unreadCount = page.unreadCount
            loaded = true
            error = nil
        } catch {
            guard activeRequest == request, !Task.isCancelled, let message = error.clubMessage else { return }
            if error.clubRevokesAccess { clear() }
            self.error = message
        }
    }

    /// False only when the server has withdrawn the notification, so there is nothing left to open.
    @discardableResult
    private func markRead(_ notification: ClubNotification) async -> Bool {
        guard isUnread(notification), marking.insert(notification.id).inserted else { return true }
        defer { marking.remove(notification.id) }
        do {
            try await store.markNotificationRead(notification.id)
            unreadCount = max(0, unreadCount - 1)
            error = nil
            if unreadOnly {
                notifications.removeAll { $0.id == notification.id }
            } else {
                confirmedRead.insert(notification.id)
            }
            if activeRequest != nil { await load() }
            return true
        } catch let error as ClubsResponseError where error.status == 404 {
            // The server withdraws a notification once its subject is gone or no longer visible to this member.
            notifications.removeAll { $0.id == notification.id }
            await load()
            self.error = "That notification is no longer available."
            return false
        } catch {
            return report(error)
        }
    }

    private func markAllRead() {
        guard !markingAll else { return }
        markingAll = true
        Task {
            defer { markingAll = false }
            do {
                try await store.markAllNotificationsRead()
                error = nil
                await load()
            } catch {
                report(error)
            }
        }
    }

    /// False when the failure means this account can no longer see the list, which is then cleared.
    @discardableResult
    private func report(_ error: any Error) -> Bool {
        guard let message = error.clubMessage else { return true }
        self.error = message
        guard let response = error as? ClubsResponseError, response.status == 401 || response.status == 403 else { return true }
        clear()
        return false
    }

    private func clear() {
        activeRequest = nil
        notifications = []
        confirmedRead = []
        before = nil
        unreadCount = 0
        loaded = false
        explained = nil
        pendingRoute = nil
    }
}

private struct ClubNotificationExplanation: View {
    let store: ClubsStore
    let notification: ClubNotification
    let openRoute: (ClubNotificationRoute) -> Void

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ClubPage {
                ClubHeading(overline: notification.clubName ?? store.origin.displayHost, title: notification.displayTitle)
                ClubPanel {
                    if let actor = notification.actor {
                        Label("From \(actor.name)", systemImage: "person").font(.subheadline.weight(.semibold))
                    }
                    Text(notification.createdAt, format: .dateTime.month().day().hour().minute())
                        .font(.caption).foregroundStyle(.secondary)
                    Text(explanation).fixedSize(horizontal: false, vertical: true)
                }
                .accessibilityIdentifier("clubs-notification-explanation")
                if case .meetingPoll(let clubID, _) = notification.destination {
                    QuietButton(title: "Open the Club in Enve", systemImage: "books.vertical") {
                        openRoute(.club(clubID: clubID, section: .now))
                    }
                }
                website
            }
            .navigationTitle("Notification")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .tint(Hearth.accent)
    }

    private var explanation: String {
        let host = store.origin.displayHost
        switch notification.destination {
        case .socialPost:
            return "This is about a post in the social feed on \(host). Enve doesn’t show that feed yet, so there’s nothing to open here."
        case .profile:
            return "Follows and reader profiles on \(host) aren’t part of Enve yet. Follow requests are answered on the server’s website."
        case .meetingPoll:
            return "Your club is choosing a meeting time. Enve doesn’t show meeting-time polls yet. Once a time is picked, the session appears under Sessions in the club."
        case .session:
            return "This is about a reading session, but \(host) isn’t offering reading sessions to Enve right now."
        case .checkpoint, .club, .none:
            return "Enve doesn’t have a screen for this kind of notification yet."
        }
    }

    // The link is the server's own address with no path, query or sign-in attached.
    @ViewBuilder private var website: some View {
        if store.discovery?.supportsBrowser == true {
            Link(destination: store.origin.url) {
                Label("Open \(store.origin.displayHost) in a Browser", systemImage: "safari")
                    .frame(minHeight: 44)
            }
            .accessibilityIdentifier("clubs-notification-website")
            ClubNote("This opens the server’s home page. Enve doesn’t hand your sign-in to the browser, so you may need to sign in there.")
        } else {
            ClubNote("This server doesn’t offer a website for members. Ask its host how to reach this.")
        }
    }
}

// Re-reads the club before showing a target, so a stale pointer gets an explanation instead of old content.
struct ClubNotificationTargetScreen: View {
    let store: ClubsStore
    let session: ProfileSession
    let account: ClubAccount
    let route: ClubNotificationRoute
    let closeClubs: () -> Void

    @State private var club: ClubDetails?
    @State private var error: String?

    var body: some View {
        if UUID(uuidString: route.clubID) == nil {
            ClubPage { ClubNote("This club is unavailable.") }
        } else if case .club(let clubID, let section) = route {
            ClubDashboard(store: store, session: session, account: account, clubID: clubID, initialSection: section,
                          closeClubs: closeClubs)
        } else if store.account?.id != account.id {
            ClubPage { ClubNote("You’re no longer signed in to this server.") }
        } else if let club {
            resolved(club)
        } else {
            ClubPage {
                if let error {
                    ClubErrorLine(message: error)
                    Button("Try Again") { Task { await load() } }
                } else {
                    ProgressView().accessibilityLabel("Loading club")
                }
            }
            .navigationTitle("Club")
            .navigationBarTitleDisplayMode(.inline)
            .task { await load() }
        }
    }

    @ViewBuilder private func resolved(_ club: ClubDetails) -> some View {
        switch route {
        case .club:
            EmptyView()
        case .session(_, let sessionID):
            ClubSessionScreen(store: store, account: account, club: club, sessionID: sessionID)
        case .read(_, let readID):
            if let read = club.reads.first(where: { $0.id == readID }) {
                ClubPage {
                    ClubReadingView(store: store, session: session, account: account, club: club, read: read, closeClubs: closeClubs)
                }
                .navigationTitle(read.title)
                .navigationBarTitleDisplayMode(.inline)
            } else {
                unavailable("This read is no longer part of \(club.name).", in: club)
            }
        case .moments:
            if let read = club.currentRead {
                ClubMomentsScreen(store: store, account: account, club: club, read: read)
            } else {
                unavailable("\(club.name) isn’t reading a book right now. Moments from finished reads stay with each read under History.",
                            in: club)
            }
        }
    }

    private func unavailable(_ message: String, in club: ClubDetails) -> some View {
        ClubPage { ClubPanel { Text(message).foregroundStyle(.secondary) } }
            .navigationTitle(club.name)
            .navigationBarTitleDisplayMode(.inline)
    }

    private func load() async {
        error = nil
        do {
            club = try await store.request("clubs/\(route.clubID)")
        } catch {
            if !Task.isCancelled, let message = error.clubMessage { self.error = message }
        }
    }
}
#endif
