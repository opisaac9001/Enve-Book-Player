#if os(iOS)
import SwiftUI

/// Embedded in the club dashboard, which supplies the page and its scrolling.
struct ClubSessionsView: View {
    let store: ClubsStore
    let account: ClubAccount
    let club: ClubDetails

    @Environment(\.scenePhase) private var scenePhase
    @State private var sessions: [ClubSession] = []
    @State private var clock: ClubServerClock?
    @State private var includePast = false
    @State private var revoked = false
    @State private var activeRequest: UUID?
    @State private var scheduling = false
    @State private var error: String?
    @State private var notice: String?
    @State private var timelineStart = Date.now

    private var isMember: Bool { club.members.contains { $0.id == account.id } }
    private var canManage: Bool { store.canManage(club) }
    private var signedIn: Bool { store.account?.id == account.id }
    private var loading: Bool { activeRequest != nil }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if signedIn {
                intro
                if let notice { Label(notice, systemImage: "checkmark.circle").font(.callout) }
                if let error { ClubErrorLine(message: error) }
                if let clock {
                    TimelineView(.periodic(from: timelineStart, by: 10)) { context in
                        list(at: clock.now(at: context.date))
                    }
                    pastToggle
                } else if loading || error == nil {
                    ProgressView().accessibilityLabel("Loading sessions")
                } else {
                    Button("Try Again") { Task { await load() } }
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("clubs-sessions-retry")
                }
            } else {
                ClubNote("You’re no longer signed in to this server.")
            }
        }
        .task(id: [scenePhase == .active, signedIn, revoked, includePast]) {
            guard scenePhase == .active, signedIn, !revoked else { return }
            while !Task.isCancelled {
                await load()
                try? await Task.sleep(for: .seconds(30))
            }
        }
        .onChange(of: signedIn) { _, signedIn in
            if !signedIn { clear() }
        }
        .sheet(isPresented: $scheduling) {
            ClubSessionEditor(store: store, clubID: club.id, session: nil) {
                guard signedIn else { return }
                notice = "Session scheduled."
                Task { await load() }
            }
        }
    }

    private var intro: some View {
        ClubPanel {
            Text("Reading Sessions").font(.headline).accessibilityAddTraits(.isHeader)
            Text("Set a time to read together. The room opens \(Int(ClubSession.earlyJoin / 60)) minutes before each start.")
                .foregroundStyle(.secondary)
            if canManage {
                Button("Schedule a Session", systemImage: "calendar.badge.plus") { scheduling = true }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .accessibilityIdentifier("clubs-session-schedule")
            }
            if !isMember {
                ClubNote("You’re viewing this club as an administrator. You can schedule and manage sessions; RSVPs and joining the room are for members.")
            }
        }
    }

    private func list(at now: Date) -> some View {
        let live = sessions.filter { $0.isLive(at: now) }
        let ended = sessions.filter { $0.status(at: now) == .ended }
        let upcoming = sessions.filter { !$0.isLive(at: now) && $0.status(at: now) != .ended }
        return VStack(alignment: .leading, spacing: 16) {
            group("Live Now", live, at: now)
            group("Upcoming", upcoming, at: now)
            if live.isEmpty && upcoming.isEmpty {
                ClubPanel {
                    Text(canManage ? "No sessions are scheduled. Schedule one to read together."
                                   : "No sessions are scheduled yet. The host can set one up.")
                        .foregroundStyle(.secondary)
                }
            }
            if includePast {
                group("Past", ended.reversed(), at: now)
                if ended.isEmpty { ClubNote("No sessions ended in the last 90 days.") }
            }
        }
    }

    @ViewBuilder private func group(_ title: String, _ sessions: [ClubSession], at now: Date) -> some View {
        if !sessions.isEmpty {
            Text(title).font(.headline).accessibilityAddTraits(.isHeader)
            ForEach(sessions) { session in row(session, at: now) }
        }
    }

    private func row(_ session: ClubSession, at now: Date) -> some View {
        let status = session.status(at: now)
        return NavigationLink {
            ClubSessionScreen(store: store, account: account, club: club, sessionID: session.id)
        } label: {
            ClubPanel {
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 6) {
                        ClubSessionStatusLabel(status: status)
                        Text(session.title).font(.headline).multilineTextAlignment(.leading)
                        Text(session.scheduleText).font(.subheadline)
                        Text(status == .live && session.presenceCount > 0
                             ? "\(session.rsvp.summary) · \(session.presenceCount) in the room"
                             : session.rsvp.summary)
                            .font(.caption).foregroundStyle(.secondary)
                        if isMember, let mine = session.myRSVP {
                            Text("Your reply: \(mine.displayName)").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Spacer(minLength: 8)
                    Image(systemName: "chevron.right").accessibilityHidden(true)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("clubs-session-\(session.id)")
    }

    private var pastToggle: some View {
        Button(includePast ? "Hide Past Sessions" : "Show Past Sessions") { includePast.toggle() }
            .frame(minHeight: 44)
            .accessibilityIdentifier("clubs-sessions-past")
    }

    private func load() async {
        guard signedIn else { return }
        let request = UUID()
        let past = includePast
        activeRequest = request
        defer { if activeRequest == request { activeRequest = nil } }
        do {
            let page = try await store.sessions(clubID: club.id, includePast: past)
            guard activeRequest == request, signedIn, past == includePast else { return }
            sessions = page.sessions
            clock = page.clock
            revoked = false
            error = nil
        } catch {
            guard activeRequest == request, !Task.isCancelled, signedIn, let message = error.clubMessage else { return }
            if error.clubRevokesAccess {
                clear()
                revoked = true
            }
            self.error = message
        }
    }

    private func clear() {
        activeRequest = nil
        sessions = []
        clock = nil
        scheduling = false
        notice = nil
        error = nil
    }
}

struct ClubSessionStatusLabel: View {
    let status: ClubSessionStatus
    @Environment(\.hearth) private var hearth

    var body: some View {
        Label(status.displayName, systemImage: icon)
            .font(.caption.weight(.semibold))
            .foregroundStyle(status == .live ? hearth.statusOK : hearth.textSecondary)
    }

    private var icon: String {
        switch status {
        case .live: "dot.radiowaves.left.and.right"
        case .ended: "checkmark.circle"
        case .scheduled, .other: "calendar"
        }
    }
}

extension ClubSession {
    var scheduleText: String {
        (startsAt..<max(startsAt, endsAt)).formatted(date: .abbreviated, time: .shortened)
    }
}

extension ClubRSVPCounts {
    var summary: String {
        var parts: [String] = []
        if going > 0 { parts.append("\(going) going") }
        if maybe > 0 { parts.append("\(maybe) maybe") }
        if declined > 0 { parts.append("\(declined) can’t make it") }
        return parts.isEmpty ? "No replies yet" : parts.joined(separator: " · ")
    }
}
#endif
