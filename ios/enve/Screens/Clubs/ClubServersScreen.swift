#if os(iOS)
import SwiftUI

struct ClubServersScreen: View {
    let connections: ClubConnectionStore

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var connecting = false
    @State private var removal: ClubInstance?
    @State private var unreachable: ClubInstance?
    @State private var working: ClubOrigin?
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ClubPage {
                ClubHeading(overline: "Book Clubs", title: "Servers")
                Text("Each server keeps its own profiles, clubs, and invitations. Nothing is shared between them.")
                    .font(.hearthBody).foregroundStyle(hearth.textSecondary)
                if let error { ClubErrorLine(message: error) }
                if connections.instances.isEmpty {
                    ClubPanel {
                        Text("No servers yet").font(.hearthUI(17, weight: .semibold))
                        ClubNote("Connect the server your book club uses to get started.")
                    }
                }
                ForEach(connections.instances) { instance in
                    row(instance)
                }
                QuietButton(title: "Connect a Server", systemImage: "plus") { connecting = true }
                    .accessibilityIdentifier("clubs-add-server")
            }
            .navigationTitle("Servers")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .sheet(isPresented: $connecting) {
                ClubConnectScreen(connections: connections)
                    .hearthPresentationBackground()
            }
            .confirmationDialog("Remove this server?", isPresented: Binding(get: { removal != nil }, set: { if !$0 { removal = nil } }),
                                titleVisibility: .visible, presenting: removal) { instance in
                Button("Remove Server", role: .destructive) { remove(instance) }
            } message: { instance in
                Text("You’ll be signed out of \(instance.origin.displayHost) on this device. Your profile and clubs stay on the server. Linked copies, unsent shared progress, and reminders for it are removed from this device.")
            }
            .alert("Couldn’t sign out of \(unreachable?.origin.displayHost ?? "the server")",
                   isPresented: Binding(get: { unreachable != nil }, set: { if !$0 { unreachable = nil } }), presenting: unreachable) { instance in
                Button("Remove Anyway", role: .destructive) { forget(instance) }
                Button("Cancel", role: .cancel) {}
            } message: { _ in
                Text("The server didn’t confirm the sign-out. You can still remove it from this device. That sign-in stays valid on the server until it expires or you sign out other devices from another one.")
            }
        }
        .tint(Hearth.accent)
    }

    private func row(_ instance: ClubInstance) -> some View {
        let store = connections.store(for: instance.origin)
        let selected = connections.selected?.origin == instance.origin
        return ClubPanel {
            HStack(alignment: .top, spacing: 12) {
                Button {
                    connections.select(instance.origin)
                    dismiss()
                } label: {
                    HStack(alignment: .top, spacing: 12) {
                        Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                            .font(.hearthUI(20))
                            .foregroundStyle(selected ? hearth.ember : hearth.textTertiary)
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(instance.origin.displayHost).font(.hearthUI(17, weight: .semibold)).foregroundStyle(hearth.text)
                            if let name = instance.discovery?.name {
                                Text(name).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                            }
                            Text(status(store)).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                            if !instance.origin.isEncrypted {
                                Label("Not encrypted", systemImage: "lock.open")
                                    .font(.hearthCaption).foregroundStyle(hearth.statusWarn)
                            }
                        }
                        .multilineTextAlignment(.leading)
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(selected ? .isSelected : [])
                .accessibilityHint("Shows this server’s clubs")
                .accessibilityIdentifier("clubs-server-\(instance.origin.displayHost)")
                if working == instance.origin {
                    ProgressView().frame(width: 44, height: 44)
                } else {
                    Menu {
                        Button("Check Server Again", systemImage: "arrow.clockwise") { recheck(instance) }
                        Button("Remove from This Device", systemImage: "trash", role: .destructive) { removal = instance }
                    } label: {
                        Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
                    }
                    .accessibilityLabel("Actions for \(instance.origin.displayHost)")
                }
            }
        }
    }

    private func status(_ store: ClubsStore?) -> String {
        guard let account = store?.account else { return "Not signed in" }
        if let role = store?.profile?.role { return "Signed in as \(account.name) · \(role.title)" }
        return "Signed in as \(account.name)"
    }

    private func recheck(_ instance: ClubInstance) {
        guard let store = connections.store(for: instance.origin) else { return }
        run(instance) {
            do {
                try await store.refreshDiscovery()
            } catch is CancellationError {
            } catch { self.error = error.localizedDescription }
        }
    }

    private func remove(_ instance: ClubInstance) {
        let store = connections.store(for: instance.origin)
        run(instance) {
            do {
                try await connections.remove(instance.origin)
            } catch is CancellationError {
            } catch {
                // The same store, still signed in, means the server never confirmed; anything else failed on this device.
                if let store, connections.store(for: instance.origin) === store, store.account != nil {
                    unreachable = instance
                } else {
                    reportKept(instance, error)
                }
            }
        }
    }

    private func forget(_ instance: ClubInstance) {
        run(instance) {
            do {
                try await connections.forget(instance.origin)
            } catch is CancellationError {
            } catch { reportKept(instance, error) }
        }
    }

    private func reportKept(_ instance: ClubInstance, _ error: any Error) {
        self.error = "\(instance.origin.displayHost) is still saved on this device. \(error.localizedDescription) Try removing it again."
    }

    private func run(_ instance: ClubInstance, _ operation: @escaping () async -> Void) {
        guard working == nil else { return }
        working = instance.origin
        error = nil
        Task {
            await operation()
            working = nil
        }
    }
}
#endif
