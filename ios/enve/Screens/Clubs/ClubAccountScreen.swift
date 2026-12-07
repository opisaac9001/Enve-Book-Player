#if os(iOS)
import Accessibility
import SwiftUI

struct ClubAccountScreen: View {
    let store: ClubsStore
    let onSessionIssue: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var showRecovery = false
    @State private var action: ClubAccountAction?
    @State private var notice: String?
    @State private var error: String?

    private var hasPassword: Bool { store.profile?.hasPassword ?? (store.account?.username != nil) }

    var body: some View {
        NavigationStack {
            ClubPage {
                ClubHeading(overline: store.origin.displayHost, title: "Clubs Account")
                if let notice {
                    Label(notice, systemImage: "checkmark.circle.fill")
                        .font(.hearthUI(15)).foregroundStyle(hearth.statusOK)
                }
                if let error { ClubErrorLine(message: error) }
                profilePanel
                recoveryPanel
                if store.discovery?.supportsPasswords == true { passwordPanel }
                sessionPanel
                Link("Enve support", destination: URL(string: "https://envemedia.com/community.html")!)
                    .font(.hearthBody)
            }
            .navigationTitle("Clubs Account")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .navigationDestination(item: $action) { action in
                ClubAccountActionScreen(store: store, action: action, onSessionIssue: onSessionIssue) { message in
                    notice = message
                    if action == .recovery { showRecovery = true }
                }
            }
            .task { try? await store.refreshAccount() }
            .onChange(of: store.account == nil) { _, signedOut in
                if signedOut { dismiss() }
            }
        }
        .tint(Hearth.accent)
    }

    private var profilePanel: some View {
        ClubPanel {
            Overline("Profile")
            Text(store.account?.name ?? "Clubs")
                .font(.hearthDisplay(22, weight: .semibold))
                .accessibilityAddTraits(.isHeader)
            if let username = store.account?.username {
                Text("@\(username)").font(.hearthBody).foregroundStyle(hearth.textSecondary)
                    .accessibilityLabel("Username \(username)")
            }
            if let role = store.profile?.role {
                Label(role.title, systemImage: role.symbol).font(.hearthUI(15, weight: .semibold))
                    .accessibilityIdentifier("clubs-account-role")
                ClubNote(role.explanation)
            }
            ClubNote("Signed in to \(store.origin.string)")
        }
    }

    private var recoveryPanel: some View {
        ClubPanel {
            Overline("Recovery key")
            if let key = store.recoveryKey {
                Button(showRecovery ? "Hide Recovery Key" : "Show Recovery Key") { showRecovery.toggle() }
                    .font(.hearthBody).frame(minHeight: 44, alignment: .leading)
                if showRecovery {
                    ClubRecoveryKeyText(key: key)
                    ClubNote("Save this key somewhere private. It restores your club membership on another device.")
                    if hasPassword {
                        QuietButton(title: "I’ve Saved It", systemImage: "checkmark") {
                            do { try store.acknowledgeRecoveryKey() } catch { self.error = error.localizedDescription }
                        }
                    }
                }
            } else {
                ClubNote("Your recovery key isn’t kept on this device. Replace it if you no longer have it saved.")
            }
            Button("Replace Recovery Key") { action = .recovery }
                .font(.hearthBody).frame(minHeight: 44, alignment: .leading)
        }
    }

    private var passwordPanel: some View {
        ClubPanel {
            Overline("Password")
            ClubNote(hasPassword ? "Changing your password signs out your other devices."
                                 : "Add a username and password to sign in on the web or on another device.")
            Button(hasPassword ? "Change Password" : "Add a Password") { action = .password }
                .font(.hearthBody).frame(minHeight: 44, alignment: .leading)
                .accessibilityIdentifier("clubs-account-password")
        }
    }

    private var sessionPanel: some View {
        ClubPanel {
            Overline("Sign-in")
            Button("Sign Out Other Devices") { action = .otherSessions }
                .font(.hearthBody).frame(minHeight: 44, alignment: .leading)
            Button("Sign Out") { action = .signOut }
                .font(.hearthBody).frame(minHeight: 44, alignment: .leading)
                .accessibilityIdentifier("clubs-account-sign-out")
            Button("Delete Clubs Profile", role: .destructive) { action = .delete }
                .font(.hearthBody).frame(minHeight: 44, alignment: .leading)
                .foregroundStyle(hearth.statusError)
                .accessibilityIdentifier("clubs-account-delete")
        }
    }
}

enum ClubAccountAction: String, Identifiable {
    case password, recovery, otherSessions, signOut, delete
    var id: String { rawValue }
}

private struct ClubAccountActionScreen: View {
    let store: ClubsStore
    let action: ClubAccountAction
    let onSessionIssue: (String) -> Void
    let onDone: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var currentPassword = ""
    @State private var recoveryProof = ""
    @State private var usesRecoveryKey = false
    @State private var username = ""
    @State private var newPassword = ""
    @State private var proofRejected = false
    @State private var busy = false
    @State private var error: String?

    private enum ProofEntry { case none, password, recoveryKey }

    private var hasPassword: Bool { store.profile?.hasPassword ?? (store.account?.username != nil) }
    private var changesCredentials: Bool { [.password, .recovery, .delete].contains(action) }
    private var needsUsername: Bool { action == .password && store.account?.username == nil }
    private var recentlyRestored: Bool { changesCredentials && hasPassword && store.profile?.recovered == true && !proofRejected }
    private var usesSavedKey: Bool { action == .password && !hasPassword && !proofRejected && store.recoveryKey != nil }

    // A password profile is proven only by what the member types; a recovery-only profile by the key that signs it in here.
    private var proofEntry: ProofEntry {
        guard changesCredentials, !recentlyRestored else { return .none }
        if hasPassword { return usesRecoveryKey ? .recoveryKey : .password }
        if proofRejected { return .recoveryKey }
        return action == .password && store.recoveryKey == nil ? .recoveryKey : .none
    }

    private var proof: ClubIdentityProof? {
        switch proofEntry {
        case .password: return .currentPassword(currentPassword)
        case .recoveryKey: return .recoveryKey(recoveryProof)
        case .none: return usesSavedKey ? store.recoveryKey.map(ClubIdentityProof.recoveryKey) : nil
        }
    }

    private var incomplete: Bool {
        switch proofEntry {
        case .password: if currentPassword.isEmpty { return true }
        case .recoveryKey: if recoveryProof.clubTrimmed.isEmpty { return true }
        case .none: break
        }
        return action == .password && (newPassword.isEmpty || needsUsername && username.clubTrimmed.isEmpty)
    }

    var body: some View {
        ClubPage {
            ClubHeading(overline: store.origin.displayHost, title: title)
            Text(explanation).font(.hearthBody).foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            if action == .password || proofEntry != .none || recentlyRestored {
                ClubPanel {
                    proofFields
                    if action == .password {
                        if needsUsername {
                            ClubField(label: "Username", text: $username, kind: .username, identifier: "clubs-new-username")
                        }
                        ClubField(label: "New password", text: $newPassword, kind: .newPassword, identifier: "clubs-new-password")
                        ClubNote("Choose a long password or passphrase.")
                    }
                }
                .disabled(busy)
            }
            if let error { ClubErrorLine(message: error) }
            if busy { ProgressView().accessibilityLabel("Working") }
            confirmButton
            QuietButton(title: "Cancel") { dismiss() }.clubDisabled(busy)
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(busy)
    }

    @ViewBuilder private var proofFields: some View {
        switch proofEntry {
        case .password:
            ClubField(label: "Current password", text: $currentPassword, kind: .password, identifier: "clubs-current-password")
            Button("Use my recovery key instead") { usesRecoveryKey = true; error = nil }
                .font(.hearthBody).frame(minHeight: 44, alignment: .leading)
        case .recoveryKey:
            ClubField(label: "Recovery key", text: $recoveryProof, kind: .secret, identifier: "clubs-proof-recovery-key")
            if hasPassword {
                Button("Use my password instead") { usesRecoveryKey = false; error = nil }
                    .font(.hearthBody).frame(minHeight: 44, alignment: .leading)
            }
        case .none:
            if recentlyRestored {
                ClubNote("You restored this profile with its recovery key a moment ago, so the server won’t ask for your old password.")
            } else if usesSavedKey {
                ClubNote("Enve confirms this with the recovery key saved on this device.")
            }
        }
    }

    private var confirmButton: some View {
        EmberButton(title: title, tint: action == .delete ? hearth.statusError : nil) { perform() }
            .clubDisabled(busy || incomplete)
            .accessibilityIdentifier("clubs-account-confirm")
    }

    private var title: String {
        switch action {
        case .password: hasPassword ? "Change Password" : "Add a Password"
        case .recovery: "Replace Recovery Key"
        case .otherSessions: "Sign Out Other Devices"
        case .signOut: "Sign Out"
        case .delete: "Delete Clubs Profile"
        }
    }

    private var explanation: String {
        switch action {
        case .password:
            hasPassword ? "Your other devices will be signed out and need the new password."
                        : "Your recovery key keeps working. Your other devices will be signed out."
        case .recovery: "The old key will stop working and your other devices will be signed out."
        case .otherSessions: "Every other device signed in to this profile will need to sign in again. This device stays signed in."
        case .signOut:
            hasPassword ? "You can sign in again with your username and password. Linked copies stay on this device."
                        : "Save your recovery key before signing out. It’s the only way back into this profile."
        case .delete: "Your posts, progress, and votes will be removed. Clubs with other members pass to another host."
        }
    }

    private func perform() {
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do {
                switch action {
                case .password:
                    try await store.setPassword(username: needsUsername ? username.clubTrimmed : nil, password: newPassword, proof: proof)
                    finish("Password saved.")
                case .recovery:
                    try await store.rotateRecoveryKey(proof: proof)
                    finish("Your new recovery key is below. Save it now.")
                case .otherSessions:
                    try await store.endOtherSessions()
                    finish("Other devices were signed out.")
                case .signOut:
                    try await store.signOut()
                case .delete:
                    try await store.deleteAccount(proof: proof)
                }
            } catch is CancellationError {
            } catch let failure as ClubsResponseError where failure.code == "reauthentication_failed" {
                proofRejected = true
                currentPassword = ""
                report(failure.message)
                try? await store.refreshAccount()
            } catch {
                if store.account != nil {
                    report(error.localizedDescription)
                } else if (error as? ClubsResponseError)?.status == 401 {
                    // This screen closes with the session; a saved sign-in that couldn't be cleared is reported by the store.
                    onSessionIssue(error.localizedDescription)
                }
            }
        }
    }

    private func finish(_ message: String) {
        onDone(message)
        dismiss()
    }

    private func report(_ message: String) {
        error = message
        AccessibilityNotification.Announcement(message).post()
    }
}

private extension ClubRole {
    var symbol: String {
        switch self {
        case .member: "person"
        case .host: "person.badge.key"
        case .admin: "person.badge.shield.checkmark"
        }
    }

    var explanation: String {
        switch self {
        case .member: "You can join clubs you’re invited to. An administrator of this server decides who can host."
        case .host: "You can start clubs and manage the ones you host."
        case .admin: "You administer this server and can manage every club on it."
        }
    }
}
#endif
