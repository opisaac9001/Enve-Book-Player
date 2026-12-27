#if os(iOS)
import SwiftUI

struct SettingsWebDAVBackupSection: View {
    static let activitySyncKey = "enve.webdav.activity.v1"

    let session: ProfileSession
    let authorize: () -> Bool
    let onRestoreFile: (SettingsBackupService.ImportFile) -> Void

    @Environment(\.hearth) private var hearth

    @State private var connections: [ServerConnection] = []
    @State private var connectionID: UUID?
    @State private var isEnabled = false
    @State private var hasPassphrase = false
    @State private var status: SettingsWebDAVBackup.Status?
    @State private var activitySync = false
    @State private var passphrase = ""
    @State private var confirmation = ""
    @State private var editingPassphrase = false
    @State private var enableAfterPassphrase = false
    @State private var showingRestore = false
    @State private var pendingRestore: SettingsBackupService.ImportFile?
    @State private var operation: Task<Void, Never>?
    @State private var message: String?
    @State private var error: String?

    private var backup: SettingsWebDAVBackup { SettingsWebDAVBackup(session: session) }

    var body: some View {
        if session.isOwner {
            VStack(alignment: .leading, spacing: 18) {
                backupCard
                activityCard
            }
            .task { reload() }
            .sheet(isPresented: $editingPassphrase) {
                passphraseSheet
                    .enveEnvironment(session: session)
                    .hearthPresentationBackground()
            }
            .sheet(isPresented: $showingRestore, onDismiss: {
                if let pendingRestore {
                    self.pendingRestore = nil
                    onRestoreFile(pendingRestore)
                }
            }) {
                SettingsWebDAVRestoreList(backup: backup) { file in
                    pendingRestore = file
                    showingRestore = false
                }
                .enveEnvironment(session: session)
                .hearthPresentationBackground()
            }
            .onDisappear { operation?.cancel() }
        }
    }

    private var backupCard: some View {
        SourcesCard {
            Text("WebDAV backups")
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
            Text("Encrypted copies of your settings and source list. Sign-ins and tokens are never included, so restored sources ask you to sign in again.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)

            if connections.isEmpty {
                Text("Add a WebDAV source in Sources to back up there.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            } else {
                Picker("Back up to", selection: Binding(
                    get: { connectionID },
                    set: { id in
                        guard authorize() else { return }
                        backup.connectionID = id
                        reload()
                    }
                )) {
                    Text("Choose a source").tag(UUID?.none)
                    ForEach(connections) { connection in
                        Text(connection.name).tag(UUID?.some(connection.id))
                    }
                }
                .tint(hearth.ember)
                .accessibilityIdentifier("settings-webdav-backup-source")

                Toggle(isOn: Binding(get: { isEnabled }, set: { setAutomatic($0) })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Back up automatically")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.text)
                        Text("Once a day when Enve opens on Wi-Fi. Each backup gets a new dated file for this device.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .tint(hearth.ember)
                .disabled(connectionID == nil)
                .accessibilityIdentifier("settings-webdav-backup-automatic")

                if let lastSuccess = status?.lastSuccess {
                    Text("Last backed up \(lastSuccess.formatted(date: .abbreviated, time: .shortened))")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                if isEnabled, let lastAttempt = status?.lastAttempt, lastAttempt > (status?.lastSuccess ?? .distantPast) {
                    Text("The last backup attempt didn't finish. Enve will try again later.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }

                HStack(spacing: 10) {
                    QuietButton(title: hasPassphrase ? "Change passphrase" : "Set passphrase", systemImage: "key") {
                        guard authorize() else { return }
                        enableAfterPassphrase = false
                        editingPassphrase = true
                    }
                    .accessibilityIdentifier("settings-webdav-backup-passphrase")
                }
                HStack(spacing: 10) {
                    QuietButton(title: "Back up now", systemImage: "arrow.up.doc") { backUpNow() }
                        .disabled(connectionID == nil || !hasPassphrase || operation != nil)
                        .accessibilityIdentifier("settings-webdav-backup-now")
                    QuietButton(title: "Restore", systemImage: "arrow.down.doc") {
                        guard authorize() else { return }
                        showingRestore = true
                    }
                    .disabled(connectionID == nil || operation != nil)
                    .accessibilityIdentifier("settings-webdav-backup-restore")
                }
                if operation != nil {
                    ProgressView()
                        .accessibilityLabel("Backing up to WebDAV")
                }
            }
            if let message {
                Text(message)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            if let error { SourcesErrorText(message: error) }
        }
    }

    private var activityCard: some View {
        SourcesCard {
            Toggle(isOn: Binding(
                get: { activitySync },
                set: { enabled in
                    guard authorize() else { return }
                    session.defaults.set(enabled, forKey: Self.activitySyncKey)
                    activitySync = enabled
                }
            )) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Sync WebDAV reading activity")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                    Text("Saves progress, bookmarks, highlights and notes beside your WebDAV books. Anyone with access to that folder can read them.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .tint(hearth.ember)
            .accessibilityIdentifier("settings-webdav-activity-sync")
        }
    }

    private var passphraseSheet: some View {
        NavigationStack {
            SettingsScaffold(overline: "WebDAV backups", title: "Backup passphrase", subtitle: nil) {
                Text("Enve keeps this passphrase in this device's Keychain to encrypt automatic backups. Keep a copy somewhere safe so you can restore on another device.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                SourcesField(label: "Backup passphrase", text: $passphrase, secure: true)
                    .accessibilityIdentifier("settings-webdav-backup-passphrase-field")
                SourcesField(label: "Confirm passphrase", text: $confirmation, secure: true)
                EmberButton(title: "Save passphrase", systemImage: "lock") { savePassphrase() }
                    .disabled(passphrase.count < 12 || passphrase.utf8.count > 1024 || passphrase != confirmation)
                if let error { SourcesErrorText(message: error) }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { closePassphraseSheet() }
                }
            }
        }
        .onDisappear {
            passphrase = ""
            confirmation = ""
        }
    }

    private func reload() {
        let backup = backup
        connections = backup.candidateConnections
        connectionID = backup.selectedConnection?.id
        isEnabled = backup.isEnabled
        hasPassphrase = backup.hasPassphrase
        status = backup.status
        activitySync = session.isOwner && session.defaults.bool(forKey: Self.activitySyncKey)
    }

    private func setAutomatic(_ enabled: Bool) {
        guard authorize() else { return }
        error = nil
        if enabled {
            guard hasPassphrase else {
                enableAfterPassphrase = true
                editingPassphrase = true
                return
            }
            backup.isEnabled = true
        } else {
            backup.disable()
            message = "Automatic backups are off and the stored passphrase was removed from this device."
        }
        reload()
    }

    private func savePassphrase() {
        guard authorize() else { return }
        do {
            try backup.setPassphrase(passphrase)
            if enableAfterPassphrase { backup.isEnabled = true }
            error = nil
            closePassphraseSheet()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func closePassphraseSheet() {
        enableAfterPassphrase = false
        editingPassphrase = false
        reload()
    }

    private func backUpNow() {
        guard authorize(), operation == nil else { return }
        error = nil
        message = nil
        operation = Task {
            defer {
                operation = nil
                reload()
            }
            do {
                _ = try await backup.backUpNow()
                message = "Backed up to WebDAV."
            } catch is CancellationError {
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}

private struct SettingsWebDAVRestoreList: View {
    let backup: SettingsWebDAVBackup
    let onSelect: (SettingsBackupService.ImportFile) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    @State private var backups: [SettingsWebDAVBackup.RemoteBackup]?
    @State private var operation: Task<Void, Never>?
    @State private var error: String?

    var body: some View {
        NavigationStack {
            SettingsScaffold(overline: "WebDAV backups", title: "Restore from WebDAV", subtitle: nil) {
                if let backups {
                    if backups.isEmpty {
                        Text("No Enve backups were found on this source.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    } else {
                        SourcesCard {
                            ForEach(backups) { item in
                                Button { open(item) } label: {
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(item.date.formatted(date: .abbreviated, time: .shortened))
                                            .font(.hearthBody)
                                            .foregroundStyle(hearth.text)
                                        Text(item.device)
                                            .font(.hearthCaption)
                                            .foregroundStyle(hearth.textSecondary)
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                if item != backups.last { Divider().overlay(hearth.hairline) }
                            }
                        }
                        Text("You'll review what to restore and enter the backup passphrase next.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                }
                if let error { SourcesErrorText(message: error) }
                if operation != nil {
                    ProgressView()
                        .accessibilityLabel("Loading WebDAV backups")
                }
            }
            .disabled(operation != nil)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        operation?.cancel()
                        dismiss()
                    }
                }
            }
        }
        .task { load() }
        .onDisappear { operation?.cancel() }
    }

    private func load() {
        run { backups = try await backup.listBackups() }
    }

    private func open(_ item: SettingsWebDAVBackup.RemoteBackup) {
        run { onSelect(try await backup.download(item)) }
    }

    private func run(_ work: @escaping @MainActor () async throws -> Void) {
        guard operation == nil else { return }
        error = nil
        operation = Task {
            defer { operation = nil }
            do {
                try await work()
            } catch is CancellationError {
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}
#endif
