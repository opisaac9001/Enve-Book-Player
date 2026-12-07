#if os(iOS)
import SwiftUI
import UIKit

struct ClubSessionScreen: View {
    let store: ClubsStore
    let account: ClubAccount
    let club: ClubDetails
    let sessionID: String

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @Environment(\.scenePhase) private var scenePhase
    @FocusState private var minutesFocused: Bool
    @State private var presence: ClubSessionPresenceController
    @State private var session: ClubSession?
    @State private var participants: [ClubSessionParticipant] = []
    @State private var present: [ClubSessionPresence] = []
    @State private var room: ClubRoom?
    @State private var clock: ClubServerClock?
    @State private var activeRequest: UUID?
    @State private var visible = false
    @State private var unavailable: String?
    @State private var error: String?
    @State private var notice: String?
    @State private var rsvpSaving = false
    @State private var rsvpError: String?
    // What the host has chosen but not yet applied. Refreshes never touch these.
    @State private var roomPhase = ClubRoomPhase.reading
    @State private var roomMinutes = "25"
    @State private var roomSaving = false
    @State private var roomError: String?
    @State private var editing: ClubSession?
    @State private var confirmingCancel = false
    @State private var cancelling = false
    @State private var manageError: String?
    @State private var managerDenied = false
    @State private var memberDenied = false
    @State private var timelineStart = Date.now

    init(store: ClubsStore, account: ClubAccount, club: ClubDetails, sessionID: String) {
        self.store = store
        self.account = account
        self.club = club
        self.sessionID = sessionID
        _presence = State(initialValue: ClubSessionPresenceController(store: store, accountID: account.id, clubID: club.id,
                                                                      sessionID: sessionID))
    }

    private var isMember: Bool { !memberDenied && club.members.contains { $0.id == account.id } }
    private var canManage: Bool { !managerDenied && store.canManage(club) }
    private var signedIn: Bool { store.account?.id == account.id }
    private var loading: Bool { activeRequest != nil }
    private var earlyMinutes: Int { Int(ClubSession.earlyJoin / 60) }

    private var isOver: Bool {
        guard let session, let clock else { return false }
        return session.status(at: clock.now()) == .ended
    }

    var body: some View {
        ClubPage {
            ClubHeading(overline: club.name, title: session?.title ?? "Reading Session")
            if !signedIn {
                ClubNote("You’re no longer signed in to this server.")
            } else if let unavailable {
                ClubPanel { Text(unavailable).foregroundStyle(.secondary) }
            } else {
                if let notice { Label(notice, systemImage: "checkmark.circle").font(.callout) }
                if let error { ClubErrorLine(message: error) }
                if let session, let clock {
                    TimelineView(.periodic(from: timelineStart, by: 1)) { context in
                        sections(session, now: clock.now(at: context.date))
                    }
                } else if loading || error == nil {
                    ProgressView().accessibilityLabel("Loading session")
                } else {
                    Button("Try Again") { Task { await load() } }
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("clubs-session-retry")
                }
            }
        }
        .navigationTitle("Session")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: [scenePhase == .active, signedIn, unavailable == nil, isOver]) {
            guard scenePhase == .active, signedIn, unavailable == nil, !isOver else { return }
            while !Task.isCancelled {
                await load()
                if isOver { return }
                try? await Task.sleep(for: .seconds(20))
            }
        }
        .refreshable { await load() }
        .onAppear { visible = true }
        .onDisappear {
            visible = false
            presence.leave(because: "You left the room when you moved to another screen. Join again when you’re ready.")
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background {
                presence.leave(because: "You left the room when Enve went to the background. Join again when you’re ready.")
            }
        }
        .onChange(of: signedIn) { _, signedIn in
            guard !signedIn else { return }
            clear()
            presence.leave()
        }
        .onChange(of: presence.state) { _, state in
            guard state == .present || state == .away, visible, scenePhase == .active else { return }
            Task { await load() }
        }
        .onChange(of: presence.denial) { _, denial in
            guard let denial, signedIn, unavailable == nil else { return }
            Task { await handleDenial(status: denial.status, code: denial.code, message: denial.message) }
        }
        .sheet(item: $editing) { session in
            ClubSessionEditor(store: store, clubID: club.id, session: session) {
                guard signedIn, unavailable == nil else { return }
                notice = "Session updated."
                Task { await load() }
            }
        }
        .alert(isOver ? "Delete this session?" : "Cancel this session?", isPresented: $confirmingCancel) {
            Button(isOver ? "Delete Session" : "Cancel Session", role: .destructive) { cancelSession() }
            Button("Keep Session", role: .cancel) {}
        } message: {
            Text("It’s removed for everyone in the club, along with its RSVPs. This can’t be undone.")
        }
    }

    private func sections(_ session: ClubSession, now: Date) -> some View {
        let status = session.status(at: now)
        return VStack(alignment: .leading, spacing: 20) {
            overview(session, status: status, now: now)
            if status == .live, let room { roomPanel(room.resolved(at: now, in: session), now: now) }
            presencePanel(status: status, now: now)
            rsvpPanel(session, status: status)
            if let discussion = session.discussion { discussionPanel(discussion) }
            if canManage { managePanel(session, status: status) }
        }
        .onChange(of: status) { _, _ in
            // The local clock crossed a boundary; the server decides what that means for the room and for presence.
            if visible { Task { await load() } }
        }
    }

    private func overview(_ session: ClubSession, status: ClubSessionStatus, now: Date) -> some View {
        ClubPanel {
            ClubSessionStatusLabel(status: status)
                .accessibilityIdentifier("clubs-session-status")
            Text(session.scheduleText).font(.headline)
            Text(Duration.seconds(session.durationMinutes * 60).formatted(.units(allowed: [.hours, .minutes], width: .wide)))
                .font(.subheadline).foregroundStyle(.secondary)
            if let timing = timing(session, status: status, now: now) {
                Text(timing).font(.subheadline.monospacedDigit())
                    .accessibilityAddTraits(.updatesFrequently)
            }
            if let description = session.description {
                Text(description).textSelection(.enabled)
            }
        }
    }

    private func timing(_ session: ClubSession, status: ClubSessionStatus, now: Date) -> String? {
        switch status {
        case .scheduled:
            let opens = session.startsAt.addingTimeInterval(-ClubSession.earlyJoin)
            return "The room opens in \(countdown(opens.timeIntervalSince(now)))."
        case .live where now < session.startsAt:
            return "Starts in \(countdown(session.startsAt.timeIntervalSince(now))). The room is open early."
        case .live:
            return "\(countdown(session.endsAt.timeIntervalSince(now))) left in this session."
        case .ended, .other:
            return nil
        }
    }

    private func countdown(_ interval: TimeInterval) -> String {
        let duration = Duration.seconds(Int(max(0, interval).rounded(.up)))
        if interval < 3600 { return duration.formatted(.time(pattern: .minuteSecond)) }
        return duration.formatted(.units(allowed: [.days, .hours, .minutes], width: .abbreviated, maximumUnitCount: 2))
    }

    private func roomPanel(_ room: ClubRoom, now: Date) -> some View {
        ClubPanel {
            Text("Quiet Room").font(.headline).accessibilityAddTraits(.isHeader)
            Label(room.phase.displayName, systemImage: icon(for: room.phase))
                .font(.title3.weight(.semibold))
                .accessibilityIdentifier("clubs-session-room-phase")
            if let remaining = room.remaining(at: now) {
                Text(countdown(remaining))
                    .font(.title.weight(.semibold).monospacedDigit())
                    .accessibilityLabel("Time left")
                    .accessibilityValue(Duration.seconds(Int(remaining.rounded(.up)))
                        .formatted(.units(allowed: [.hours, .minutes, .seconds], width: .wide)))
                    .accessibilityAddTraits(.updatesFrequently)
                    .accessibilityIdentifier("clubs-session-room-timer")
                if let next = room.nextPhase {
                    Text("Then: \(next.displayName)").font(.subheadline).foregroundStyle(.secondary)
                }
            }
            Text(explanation(of: room.phase)).foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            if canManage {
                Divider()
                roomControls
            }
        }
    }

    private func icon(for phase: ClubRoomPhase) -> String {
        switch phase {
        case .reading: "book"
        case .discussion: "bubble.left.and.bubble.right"
        case .open, .ended, .other: "door.left.hand.open"
        }
    }

    private func explanation(of phase: ClubRoomPhase) -> String {
        switch phase {
        case .open: "The room is open. Read at your own pace and say hello."
        case .reading: "Everyone reads quietly until the timer runs out. Save the talk for the discussion."
        case .discussion: "Time to talk about what you’ve read."
        case .ended: "This session has ended."
        case .other: "The host has set up this room in a way this version of Enve doesn’t know yet."
        }
    }

    @ViewBuilder private var roomControls: some View {
        Text("Host Controls").font(.subheadline.weight(.semibold)).accessibilityAddTraits(.isHeader)
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(ClubRoomPhase.settable, id: \.self) { phase in
                    HearthChip(title: phase.displayName, isSelected: roomPhase == phase) { roomPhase = phase }
                        .accessibilityIdentifier("clubs-session-room-set-\(phase.rawValue)")
                }
            }
        }
        .scrollIndicators(.hidden)
        .accessibilityLabel("Room phase")
        if roomPhase != .open {
            let label = roomPhase == .reading ? "Minutes" : "Minutes (optional)"
            VStack(alignment: .leading, spacing: 7) {
                Overline(label).accessibilityHidden(true)
                TextField("", text: $roomMinutes)
                    .keyboardType(.numberPad)
                    .focused($minutesFocused)
                    .font(.hearthBody)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 11)
                    .frame(minHeight: 44)
                    .background {
                        HearthChromeBackground(shape: .rounded(12), fill: hearth.bg, stroke: hearth.hairline, tint: hearth.bgElevated)
                    }
                    .accessibilityLabel(label)
                    .accessibilityIdentifier("clubs-session-room-minutes")
            }
        }
        ClubNote(roomProblem ?? roomChoiceNote)
        Button(roomActionTitle) { setRoom() }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
            .disabled(roomSaving || roomProblem != nil)
            .accessibilityIdentifier("clubs-session-room-apply")
        if let roomError { ClubErrorLine(message: roomError) }
    }

    private var roomActionTitle: String {
        switch roomPhase {
        case .reading: "Start Quiet Reading"
        case .discussion: "Start Discussion"
        default: "Open the Room"
        }
    }

    private var roomChoiceNote: String {
        let range = "\(ClubRoomChange.minuteRange.lowerBound) to \(ClubRoomChange.minuteRange.upperBound)"
        switch roomPhase {
        case .reading: return "Quiet reading runs on a timer of \(range) minutes, then the room moves to discussion on its own."
        case .discussion: return "Leave the minutes empty for an open-ended discussion, or set \(range) and the room reopens when they run out."
        default: return "An open room has no timer."
        }
    }

    private var roomMinuteCount: Int? { try? Int(roomMinutes.clubTrimmed, format: .number) }

    private var roomProblem: String? {
        if roomPhase != .open, !roomMinutes.clubTrimmed.isEmpty, roomMinuteCount == nil { return "Enter the minutes as a whole number." }
        return roomChange(version: 0).problem
    }

    private func roomChange(version: Int) -> ClubRoomChange {
        ClubRoomChange(phase: roomPhase, minutes: roomPhase == .open ? nil : roomMinuteCount, version: version)
    }

    private func presencePanel(status: ClubSessionStatus, now: Date) -> some View {
        let here = present.filter { $0.expiresAt > now }
        return ClubPanel {
            Text("In the Room").font(.headline).accessibilityAddTraits(.isHeader)
            switch status {
            case .live:
                if here.isEmpty { Text("Nobody is in the room right now.").foregroundStyle(.secondary) }
                ForEach(here) { person in
                    HStack {
                        ClubAvatar(name: person.name, isYou: person.accountID == account.id)
                        Text(person.accountID == account.id ? "\(person.name) (you)" : person.name)
                    }
                }
            case .scheduled:
                Text("The room opens \(earlyMinutes) minutes before the start.").foregroundStyle(.secondary)
            case .ended:
                Text("This session has ended.").foregroundStyle(.secondary)
            case .other:
                Text("The room isn’t open right now.").foregroundStyle(.secondary)
            }
            if isMember {
                presenceControls(status: status)
            } else {
                ClubNote("You’re viewing this club as an administrator. You can manage this session; joining the room and RSVPs are for members.")
            }
        }
    }

    @ViewBuilder private func presenceControls(status: ClubSessionStatus) -> some View {
        switch presence.state {
        case .away:
            if status == .live {
                Button("Join the Room", systemImage: "person.badge.plus") { presence.join() }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .accessibilityIdentifier("clubs-session-join")
                ClubNote("Opening this page doesn’t show you as here. Joining does, and only while this page stays open: you leave when you close it or leave Enve.")
            }
        case .joining:
            HStack(spacing: 10) {
                ProgressView()
                Text("Joining the room…")
            }
            .accessibilityElement(children: .combine)
            Button("Cancel") { presence.leave() }
                .buttonStyle(.bordered)
                .controlSize(.large)
                .accessibilityIdentifier("clubs-session-leave")
        case .present:
            Label("You’re in the room", systemImage: "checkmark.circle.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(hearth.statusOK)
                .accessibilityIdentifier("clubs-session-present")
            Button("Leave the Room", systemImage: "rectangle.portrait.and.arrow.right") { presence.leave() }
                .buttonStyle(.bordered)
                .controlSize(.large)
                .accessibilityIdentifier("clubs-session-leave")
        case .leaving:
            HStack(spacing: 10) {
                ProgressView()
                Text("Leaving the room…")
            }
            .accessibilityElement(children: .combine)
        }
        if let notice = presence.notice {
            ClubNote(notice).accessibilityIdentifier("clubs-session-presence-notice")
        }
        if let error = presence.error { ClubErrorLine(message: error) }
    }

    private func rsvpPanel(_ session: ClubSession, status: ClubSessionStatus) -> some View {
        ClubPanel {
            Text("RSVPs").font(.headline).accessibilityAddTraits(.isHeader)
            Text(session.rsvp.summary).foregroundStyle(.secondary)
                .accessibilityIdentifier("clubs-session-rsvp-summary")
            if isMember, status != .ended {
                Text(session.myRSVP.map { "Your reply: \($0.displayName)" } ?? "Let the club know if you’ll be there.")
                    .font(.subheadline)
                ScrollView(.horizontal) {
                    HStack(spacing: 8) {
                        ForEach(ClubRSVPStatus.allCases, id: \.self) { choice in
                            HearthChip(title: choice.displayName, isSelected: session.myRSVP == choice) { setRSVP(choice) }
                                .accessibilityIdentifier("clubs-session-rsvp-\(choice.rawValue)")
                        }
                    }
                }
                .scrollIndicators(.hidden)
                .clubDisabled(rsvpSaving)
                if session.myRSVP != nil {
                    Button("Clear My Reply") { setRSVP(nil) }
                        .frame(minHeight: 44)
                        .disabled(rsvpSaving)
                        .accessibilityIdentifier("clubs-session-rsvp-clear")
                }
            } else if isMember, let mine = session.myRSVP {
                Text("Your reply: \(mine.displayName)").font(.subheadline)
            }
            if let rsvpError { ClubErrorLine(message: rsvpError) }
            ForEach(ClubRSVPStatus.allCases, id: \.self) { choice in
                let names = participants.filter { $0.status == choice }.map(\.name)
                if !names.isEmpty {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(choice.displayName).font(.subheadline.weight(.semibold))
                        Text(names.formatted(.list(type: .and))).foregroundStyle(.secondary)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
    }

    private func discussionPanel(_ discussion: ClubSessionDiscussion) -> some View {
        ClubPanel {
            Text("Discussion").font(.headline).accessibilityAddTraits(.isHeader)
            NavigationLink {
                ClubSessionDiscussionScreen(store: store, account: account, club: club, discussion: discussion)
            } label: {
                Label("Open General Discussion", systemImage: "bubble.left.and.bubble.right")
                    .frame(minHeight: 44)
            }
            .accessibilityIdentifier("clubs-session-discussion")
            ClubNote(presence.isActive
                     ? "Opening the discussion takes you out of the room, because you’re only shown here while this page is open. Join again when you come back."
                     : "The club’s general discussion for the book you’re reading now.")
        }
    }

    private func managePanel(_ session: ClubSession, status: ClubSessionStatus) -> some View {
        ClubPanel {
            Text("Manage Session").font(.headline).accessibilityAddTraits(.isHeader)
            Button("Edit Session", systemImage: "pencil") { editing = session }
                .buttonStyle(.bordered)
                .controlSize(.large)
                .disabled(cancelling)
                .accessibilityIdentifier("clubs-session-edit")
            Button(status == .ended ? "Delete Session" : "Cancel Session", systemImage: "trash", role: .destructive) {
                confirmingCancel = true
            }
            .buttonStyle(.bordered)
            .controlSize(.large)
            .disabled(cancelling)
            .accessibilityIdentifier("clubs-session-cancel")
            if status == .live {
                ClubNote("Changing the start or the length while the session is live reopens the room and clears its timer.")
            }
            if let manageError { ClubErrorLine(message: manageError) }
        }
    }

    private func load() async {
        guard signedIn else { return }
        let request = UUID()
        activeRequest = request
        defer { if activeRequest == request { activeRequest = nil } }
        do {
            let detail = try await store.session(clubID: club.id, sessionID: sessionID)
            guard activeRequest == request, signedIn else { return }
            session = detail.session
            participants = detail.participants
            present = detail.present
            room = detail.room
            clock = detail.clock
            unavailable = nil
            error = nil
            if !detail.session.isLive(at: detail.clock.serverTime) {
                presence.leave(because: "This session isn’t live anymore, so you’ve left the room.")
            }
        } catch {
            guard activeRequest == request, !Task.isCancelled, signedIn, let message = error.clubMessage else { return }
            if error.clubRevokesAccess { lose(message) } else { self.error = message }
        }
    }

    private func setRSVP(_ status: ClubRSVPStatus?) {
        guard !rsvpSaving else { return }
        rsvpSaving = true
        rsvpError = nil
        Task {
            defer { rsvpSaving = false }
            do {
                try await store.setRSVP(clubID: club.id, sessionID: sessionID, status: status)
                await load()
            } catch {
                if let message = await respond(to: error) { rsvpError = message }
            }
        }
    }

    private func setRoom() {
        guard !roomSaving, roomProblem == nil, let room else { return }
        let change = roomChange(version: room.version)
        minutesFocused = false
        roomSaving = true
        roomError = nil
        Task {
            defer { roomSaving = false }
            do {
                let update = try await store.setRoom(clubID: club.id, sessionID: sessionID, change: change)
                guard signedIn, unavailable == nil else { return }
                self.room = update.room
                clock = update.clock
                await load()
            } catch {
                guard let message = await respond(to: error) else { return }
                roomError = (error as? ClubsResponseError)?.code == "room_changed"
                    ? "Someone else changed the room just now. It’s up to date here and your choice is still selected, so check it and tap again."
                    : message
            }
        }
    }

    private func cancelSession() {
        guard !cancelling else { return }
        cancelling = true
        manageError = nil
        presence.leave()
        Task {
            defer { cancelling = false }
            do {
                try await store.cancelSession(clubID: club.id, sessionID: sessionID)
                guard signedIn else { return }
                clear()
                unavailable = "This session was removed."
                dismiss()
            } catch {
                if let message = await respond(to: error) { manageError = message }
            }
        }
    }

    /// Returns what to show beside the control that failed, or nil when the failure took the page's content away.
    private func respond(to error: any Error) async -> String? {
        guard signedIn, let message = error.clubMessage else { return nil }
        if let response = error as? ClubsResponseError {
            await handleDenial(status: response.status, code: response.code, message: message)
        }
        return unavailable == nil ? message : nil
    }

    private func handleDenial(status: Int, code: String?, message: String) async {
        switch status {
        case 404:
            lose(message)
        case 403:
            if code == "host_required" { managerDenied = true }
            if code == "membership_required" {
                memberDenied = true
                presence.leave()
            }
            // A viewer who lost the club altogether gets 404 here, which clears the page.
            await load()
        case 409:
            await load()
        default:
            break
        }
    }

    private func lose(_ message: String) {
        clear()
        unavailable = message
        presence.leave()
    }

    private func clear() {
        activeRequest = nil
        session = nil
        participants = []
        present = []
        room = nil
        clock = nil
        editing = nil
        confirmingCancel = false
        notice = nil
        error = nil
        rsvpError = nil
        roomError = nil
        manageError = nil
    }
}

/// Owns one member's presence lease for one session. Presence starts only from `join()`; opening a page never calls it.
@Observable
final class ClubSessionPresenceController {
    enum State {
        case away, joining, present, leaving
    }

    struct Denial: Equatable {
        let status: Int
        let code: String?
        let message: String
    }

    private(set) var state = State.away
    private(set) var notice: String?
    private(set) var error: String?
    private(set) var denial: Denial?

    private let store: ClubsStore
    private let accountID: String
    private let clubID: String
    private let sessionID: String
    @ObservationIgnored private var heartbeats: Task<Void, Never>?
    @ObservationIgnored private var pause: Task<Void, Never>?
    @ObservationIgnored private var leaseEnd = Date.distantPast
    @ObservationIgnored private var backgroundTask = UIBackgroundTaskIdentifier.invalid

    init(store: ClubsStore, accountID: String, clubID: String, sessionID: String) {
        self.store = store
        self.accountID = accountID
        self.clubID = clubID
        self.sessionID = sessionID
    }

    var isActive: Bool { state == .joining || state == .present }
    private var isSameAccount: Bool { store.account?.id == accountID }

    func join() {
        guard state == .away, isSameAccount else { return }
        state = .joining
        notice = nil
        error = nil
        denial = nil
        // Weak, so a controller that is dropped without leave() stops renewing and the server lets the lease lapse.
        heartbeats = Task { [weak self] in
            while await self?.beat() == true {
                guard let pause = self?.startPause() else { return }
                await pause.value
            }
        }
    }

    func leave(because notice: String? = nil) {
        guard isActive else { return }
        self.notice = notice
        error = nil
        depart()
    }

    private func beat() async -> Bool {
        guard isActive else { return false }
        guard isSameAccount else {
            settle()
            return false
        }
        do {
            let lease = try await store.sendPresenceHeartbeat(clubID: clubID, sessionID: sessionID)
            // A leave that arrived while this was in flight owns the state now; it sends the DELETE once this returns.
            guard isActive else { return false }
            guard isSameAccount else {
                settle()
                return false
            }
            leaseEnd = lease.clock.receivedAt.addingTimeInterval(lease.expiresAt.timeIntervalSince(lease.clock.serverTime))
            state = .present
            error = nil
            return true
        } catch {
            guard isActive else { return false }
            return recover(from: error)
        }
    }

    private func recover(from error: any Error) -> Bool {
        guard isSameAccount, let message = error.clubMessage else {
            settle()
            return false
        }
        if let response = error as? ClubsResponseError {
            // The server refused outright, so there is no lease to take back.
            if response.code == "session_not_live" {
                notice = "This session isn’t live right now, so you’re not in the room."
                settle()
                return false
            }
            if error.clubRevokesAccess {
                self.error = message
                denial = Denial(status: response.status, code: response.code, message: message)
                settle()
                return false
            }
        }
        if state == .present, Date.now < leaseEnd {
            self.error = "Enve couldn’t reach the server just now. You’re still shown in the room, and Enve will check in again shortly."
            return true
        }
        // The request may have reached the server without an answer coming back, so the lease is taken back if possible.
        self.error = state == .joining ? message
            : "Enve lost touch with the server, so you’re no longer in the room. Join again when you’re back online."
        depart()
        return false
    }

    private func startPause() -> Task<Void, Never>? {
        guard isActive else { return nil }
        let pause = Task<Void, Never> {
            _ = try? await Task.sleep(for: .seconds(ClubPresenceLease.heartbeatInterval))
        }
        self.pause = pause
        return pause
    }

    private func settle() {
        state = .away
        heartbeats = nil
        pause = nil
    }

    private func depart() {
        state = .leaving
        pause?.cancel()
        pause = nil
        let heartbeats = heartbeats
        self.heartbeats = nil
        beginBackgroundTask()
        // Strong, so the leave still goes out after the page that owned this controller is gone.
        Task {
            // The heartbeat is not cancelled: it finishes first, so the DELETE reaches the server after any PUT.
            _ = await heartbeats?.value
            await sendLeave()
            state = .away
            endBackgroundTask()
        }
    }

    private func sendLeave() async {
        guard isSameAccount else { return }
        do {
            try await store.leaveSessionPresence(clubID: clubID, sessionID: sessionID)
        } catch {
            guard isSameAccount, let message = error.clubMessage else { return }
            if let response = error as? ClubsResponseError, error.clubRevokesAccess {
                denial = Denial(status: response.status, code: response.code, message: message)
            } else if self.error == nil {
                self.error = "Enve couldn’t confirm with the server that you left. Your place in the room clears by itself in about a minute and a half."
            }
        }
    }

    private func beginBackgroundTask() {
        guard backgroundTask == .invalid else { return }
        backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "Leave reading session") { [weak self] in
            self?.endBackgroundTask()
        }
    }

    private func endBackgroundTask() {
        guard backgroundTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
    }
}

/// Opens the session's discussion thread in the existing thread screen, once the read it belongs to is loaded.
private struct ClubSessionDiscussionScreen: View {
    let store: ClubsStore
    let account: ClubAccount
    let club: ClubDetails
    let discussion: ClubSessionDiscussion

    @Environment(\.profileSession) private var profileSession
    @State private var details: ClubReadDetails?
    @State private var missing = false
    @State private var error: String?

    private var signedIn: Bool { store.account?.id == account.id }

    var body: some View {
        if signedIn, !missing, let details, let profileSession {
            // No local copy is passed: the thread's jump-into-my-copy actions need to close Clubs, which this route can't do.
            ClubThreadScreen(store: store, session: profileSession, account: account, club: club, details: details,
                             checkpoint: details.checkpoints.first { $0.id == discussion.threadID }, book: nil, closeClubs: {})
        } else {
            ClubPage {
                if !signedIn {
                    ClubNote("You’re no longer signed in to this server.")
                } else if missing || profileSession == nil {
                    ClubPanel {
                        Text("This discussion isn’t available from here. Open it from the club’s Now Reading section.")
                            .foregroundStyle(.secondary)
                    }
                } else if let error {
                    ClubErrorLine(message: error)
                    Button("Try Again") { Task { await load() } }
                        .frame(minHeight: 44)
                } else {
                    ProgressView().accessibilityLabel("Loading discussion")
                }
            }
            .navigationTitle("Discussion")
            .navigationBarTitleDisplayMode(.inline)
            .task { await load() }
            .onChange(of: signedIn) { _, signedIn in
                if !signedIn { details = nil }
            }
        }
    }

    private func load() async {
        guard signedIn, details == nil else { return }
        // The pointer comes from the server; only a read of this club with a well-formed ID is requested.
        guard discussion.clubID == club.id, UUID(uuidString: discussion.readID) != nil else {
            missing = true
            return
        }
        error = nil
        do {
            let fresh: ClubReadDetails = try await store.request("clubs/\(club.id)/reads/\(discussion.readID)")
            guard signedIn else { return }
            if discussion.threadID != "general", !fresh.checkpoints.contains(where: { $0.id == discussion.threadID }) {
                missing = true
            } else {
                details = fresh
            }
        } catch {
            guard !Task.isCancelled, signedIn, let message = error.clubMessage else { return }
            if error.clubRevokesAccess { missing = true } else { self.error = message }
        }
    }
}
#endif
