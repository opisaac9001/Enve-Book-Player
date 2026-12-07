#if os(iOS)
import SwiftUI

struct ClubJoinEditor: View {
    let store: ClubsStore
    let initialCode: String
    let onJoined: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var code = ""
    @State private var name = ""
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ClubPage {
                ClubDestinationCard(origin: store.origin, discovery: store.discovery, overline: "Joining on")
                ClubPanel {
                    ClubField(label: "Invite code", text: $code, prompt: "Invite code", kind: .code, identifier: "clubs-invite-code")
                    ClubNote("Paste the code or the whole invitation link. Club invitations only work on the server that issued them.")
                }
                ClubPanel {
                    ClubField(label: "Your name", text: $name, prompt: "Display name", identifier: "clubs-join-display-name")
                    ClubNote("Members of this club can see this name, your checkpoint check-ins, and anything you choose to share. Automatic progress is a separate choice.")
                }
                if let error { ClubErrorLine(message: error) }
            }
            .disabled(busy)
            .navigationTitle("Join a Club")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(busy) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Join", action: join)
                        .disabled(code.clubTrimmed.isEmpty || name.clubTrimmed.isEmpty || busy)
                        .accessibilityIdentifier("clubs-join-confirm")
                }
            }
            .onAppear {
                if code.isEmpty { code = initialCode }
                if name.isEmpty { name = store.account?.name ?? "" }
            }
            .interactiveDismissDisabled(busy)
        }
        .tint(Hearth.accent)
    }

    private func join() {
        error = nil
        guard let link = ClubInvitationLink(text: code), let clubCode = link.clubCode else {
            error = "Check the invite code and try again."
            return
        }
        if let origin = link.origin, origin != store.origin {
            error = "This invitation is for \(origin.displayHost), not \(store.origin.displayHost). Connect that server from Book Clubs to join."
            return
        }
        let clubName = name.clubTrimmed == store.account?.name ? nil : name.clubTrimmed
        busy = true
        Task {
            defer { busy = false }
            do {
                onJoined(try await store.join(code: clubCode, name: clubName))
            } catch is CancellationError {
            } catch { self.error = error.localizedDescription }
        }
    }
}
#endif
