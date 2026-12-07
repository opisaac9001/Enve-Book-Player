#if os(iOS)
import Accessibility
import SwiftUI

struct ClubConnectScreen: View {
    let connections: ClubConnectionStore
    var invitation: ClubInvitationLink? = nil
    var onPastedInvitation: (ClubInvitationLink) -> Void = { _ in }

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var address = ""
    @State private var checking: ClubOrigin?
    @State private var found: Found?
    @State private var pasted: ClubInvitationLink?
    @State private var error: String?
    @FocusState private var addressFocused: Bool

    private struct Found: Equatable {
        let origin: ClubOrigin
        let discovery: ClubInstanceDiscovery
    }

    private var invitedOrigin: ClubOrigin? { invitation?.origin }

    var body: some View {
        NavigationStack {
            ClubPage {
                ClubHeading(overline: invitedOrigin == nil ? "Book Clubs" : "Invitation", title: "Connect a Server")
                if let found {
                    confirmation(found)
                } else {
                    entry
                }
            }
            .navigationTitle("Connect a Server")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
            .task(id: checking) { await check() }
            .onChange(of: address) { _, _ in
                checking = nil
                pasted = nil
                error = nil
            }
            .onAppear {
                if invitedOrigin == nil { addressFocused = true }
            }
        }
        .tint(Hearth.accent)
    }

    @ViewBuilder private var entry: some View {
        if let invitedOrigin {
            Text("This invitation is for the server below. Check that you recognize the address before you continue.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
            ClubDestinationCard(origin: invitedOrigin, overline: "Invitation from")
        } else {
            Text("Enter the address of the book club server you were given, or paste an invitation link. The server can be public or on your home network.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
            ClubField(label: "Server address or invitation link", text: $address, prompt: "clubs.example.com", kind: .address,
                      focus: $addressFocused, identifier: "clubs-server-address")
                .submitLabel(.go)
                .onSubmit(startCheck)
        }
        if let error { ClubErrorLine(message: error).accessibilityIdentifier("clubs-connect-error") }
        if checking != nil {
            HStack(spacing: 10) {
                ProgressView()
                Text("Checking the server…").font(.hearthBody).foregroundStyle(hearth.textSecondary)
            }
            .accessibilityElement(children: .combine)
        } else {
            EmberButton(title: "Check Server", systemImage: "magnifyingglass", action: startCheck)
                .clubDisabled(invitedOrigin == nil && address.clubTrimmed.isEmpty)
                .accessibilityIdentifier("clubs-server-check")
        }
        ClubNote("Checking asks the server to identify itself. Your name, passwords, and library are not sent.")
    }

    @ViewBuilder private func confirmation(_ found: Found) -> some View {
        let saved = connections.store(for: found.origin) != nil
        ClubDestinationCard(origin: found.origin, discovery: found.discovery, overline: "Book club server found")
        ClubPanel {
            Label(found.discovery.supportsPasswords ? "Sign in with a username and password" : "Profiles use a recovery key",
                  systemImage: found.discovery.supportsPasswords ? "person.badge.key" : "key")
                .font(.hearthBody)
            if found.discovery.supportsRoles {
                Label("An administrator decides who can host clubs", systemImage: "person.2.badge.gearshape")
                    .font(.hearthBody)
            }
            ClubNote(saved ? "This server is already saved on this device."
                           : "Connecting saves this address on this device. You choose how to sign in next.")
            if pasted != nil { ClubNote("Your invitation continues after you connect.") }
        }
        EmberButton(title: saved ? "Open Server" : "Connect", systemImage: "checkmark") {
            connections.connect(found.origin, discovery: found.discovery)
            if let pasted { onPastedInvitation(pasted) }
            dismiss()
        }
        .accessibilityIdentifier("clubs-connect-confirm")
        if invitedOrigin == nil {
            QuietButton(title: "Use a Different Address") {
                self.found = nil
                addressFocused = true
            }
        }
    }

    private func startCheck() {
        error = nil
        if let invitedOrigin {
            checking = invitedOrigin
            return
        }
        // A bare code names no server, so only a link that carries its address counts as one here.
        if let link = ClubInvitationLink(text: address), let origin = link.origin {
            pasted = link
            checking = origin
            return
        }
        do {
            checking = try ClubOrigin(validating: address)
        } catch {
            report(error.localizedDescription)
        }
    }

    private func check() async {
        guard let origin = checking else { return }
        do {
            let discovery = try await connections.discover(origin)
            guard !Task.isCancelled else { return }
            found = Found(origin: origin, discovery: discovery)
            AccessibilityNotification.Announcement("Found \(discovery.name) at \(origin.displayHost)").post()
        } catch is CancellationError {
            return
        } catch {
            guard !Task.isCancelled else { return }
            report(error.localizedDescription)
        }
        checking = nil
    }

    private func report(_ message: String) {
        error = message
        AccessibilityNotification.Announcement(message).post()
    }
}
#endif
