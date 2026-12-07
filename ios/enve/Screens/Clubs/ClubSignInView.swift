#if os(iOS)
import Accessibility
import SwiftUI

struct ClubSignInView: View {
    enum SignUp {
        case started, failed
        case finished(joinedClubID: String?)
    }

    let store: ClubsStore
    var invitation: ClubInvitationLink? = nil
    let onSignUp: (SignUp) -> Void

    @Environment(\.hearth) private var hearth
    @State private var chosenMode: Mode?
    @State private var name = ""
    @State private var username = ""
    @State private var password = ""
    @State private var recoveryKey = ""
    @State private var signupInvitation = ""
    @State private var busy = false
    @State private var error: String?
    @State private var serverIssue: String?

    private enum Mode: String, Identifiable {
        case signIn = "Sign In", create = "Create Profile", restore = "Recovery Key"
        var id: String { rawValue }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            ClubDestinationCard(origin: store.origin, discovery: store.discovery, overline: "Signing in to")
            if let issue = store.storageError { ClubErrorLine(message: issue) }
            if let discovery = store.discovery {
                let available = modes(discovery)
                let mode = chosenMode.flatMap { available.contains($0) ? $0 : nil } ?? preferredMode(available)
                if available.count > 1 { picker(available, selected: mode) }
                ClubPanel {
                    form(mode, discovery: discovery)
                    if let error { ClubErrorLine(message: error) }
                    submitButton(mode, discovery: discovery)
                }
                .disabled(busy)
            } else if let serverIssue {
                ClubErrorLine(message: serverIssue)
                QuietButton(title: "Check Server Again", systemImage: "arrow.clockwise") { Task { await verify() } }
            } else {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Checking the server…").font(.hearthBody).foregroundStyle(hearth.textSecondary)
                }
                .accessibilityElement(children: .combine)
            }
        }
        .task(id: store.origin) { await verify() }
        .task(id: invitation?.signupInvitation) {
            if let code = invitation?.signupInvitation { signupInvitation = ClubInvitationLink.displayCode(code) }
        }
    }

    private func modes(_ discovery: ClubInstanceDiscovery) -> [Mode] {
        var modes: [Mode] = []
        if discovery.supportsPasswords { modes.append(.signIn) }
        if discovery.registration != .closed { modes.append(.create) }
        modes.append(.restore)
        return modes
    }

    private func preferredMode(_ available: [Mode]) -> Mode {
        if invitation?.signupInvitation != nil, available.contains(.create) { return .create }
        return available.first ?? .restore
    }

    private func picker(_ available: [Mode], selected: Mode) -> some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(available) { mode in
                    HearthChip(title: mode.rawValue, isSelected: mode == selected) {
                        chosenMode = mode
                        password = ""
                        error = nil
                    }
                }
            }
        }
        .scrollIndicators(.hidden)
        .disabled(busy)
        .accessibilityLabel("Ways to sign in")
    }

    @ViewBuilder private func form(_ mode: Mode, discovery: ClubInstanceDiscovery) -> some View {
        switch mode {
        case .signIn:
            title("Sign in to your profile")
            ClubField(label: "Username", text: $username, kind: .username, identifier: "clubs-signin-username")
            ClubField(label: "Password", text: $password, kind: .password, identifier: "clubs-signin-password")
        case .create:
            title(invitation == nil ? "Read the same book with friends" : "You’re invited to an Enve book club")
            ClubNote("Members see your display name and what you share in the club. Use any copy of the book.")
            ClubField(label: "Display name", text: $name, prompt: "Display name", identifier: "clubs-display-name")
            if discovery.supportsPasswords {
                ClubField(label: "Username", text: $username, kind: .username, identifier: "clubs-username")
                ClubField(label: "Password", text: $password, kind: .newPassword, identifier: "clubs-password")
                ClubNote("Choose a long password or passphrase. You’ll also get a recovery key in case you forget it.")
            }
            if discovery.registration == .invite {
                ClubField(label: "Sign-up invitation", text: $signupInvitation, kind: .code, identifier: "clubs-signup-invitation")
                ClubNote("Sign-up invitations come from this server’s administrator. A club invitation alone doesn’t create a profile.")
            }
        case .restore:
            title("Restore your profile")
            ClubField(label: "Recovery key", text: $recoveryKey, kind: .secret, identifier: "clubs-recovery-input")
            if discovery.supportsPasswords {
                ClubNote("If this profile has a password, restoring signs out its other devices and replaces the recovery key.")
            }
        }
    }

    private func title(_ text: String) -> some View {
        Text(text).font(.hearthUI(17, weight: .semibold)).foregroundStyle(hearth.text)
            .accessibilityAddTraits(.isHeader)
    }

    @ViewBuilder private func submitButton(_ mode: Mode, discovery: ClubInstanceDiscovery) -> some View {
        switch mode {
        case .signIn:
            EmberButton(title: "Sign In") { submit(mode) }
                .clubDisabled(busy || username.clubTrimmed.isEmpty || password.isEmpty)
                .accessibilityIdentifier("clubs-signin-confirm")
        case .create:
            let missingLogin = discovery.supportsPasswords && (username.clubTrimmed.isEmpty || password.isEmpty)
            let missingInvitation = discovery.registration == .invite && signupInvitation.clubTrimmed.isEmpty
            EmberButton(title: "Create Clubs Profile") { submit(mode) }
                .clubDisabled(busy || name.clubTrimmed.isEmpty || missingLogin || missingInvitation)
        case .restore:
            EmberButton(title: "Restore Clubs Profile") { submit(mode) }
                .clubDisabled(busy || recoveryKey.clubTrimmed.isEmpty)
        }
    }

    private func verify() async {
        serverIssue = nil
        do {
            try await store.refreshDiscovery()
        } catch is CancellationError {
        } catch {
            if !Task.isCancelled, store.discovery == nil { serverIssue = error.localizedDescription }
        }
    }

    private func submit(_ mode: Mode) {
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do {
                switch mode {
                case .signIn:
                    try await store.signIn(username: username.clubTrimmed, password: password)
                case .create:
                    let passwords = store.discovery?.supportsPasswords == true
                    onSignUp(.started)
                    let joined = try await store.createAccount(
                        name: name.clubTrimmed,
                        username: passwords ? username.clubTrimmed : nil,
                        password: passwords ? password : nil,
                        invitation: store.discovery?.registration == .invite ? signupInvitation : nil,
                        clubCode: invitation?.clubCode)
                    onSignUp(.finished(joinedClubID: joined))
                case .restore:
                    try await store.signIn(recoveryKey: recoveryKey)
                }
                password = ""
                recoveryKey = ""
            } catch {
                if mode == .create { onSignUp(.failed) }
                if error is CancellationError { return }
                self.error = error.localizedDescription
                AccessibilityNotification.Announcement(error.localizedDescription).post()
            }
        }
    }
}
#endif
