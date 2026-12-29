import Logging
import SwiftUI
import UIKit
import UniformTypeIdentifiers

extension ServerConnection {
    var usesOPDSPassword: Bool {
        switch authMode {
        case .usernamePassword: return true
        case .auto:
            return (token ?? "").isEmpty || !(username ?? "").isEmpty || password != nil
        case .token, .sso: return false
        }
    }

    var opdsSourceSecret: String? {
        get { usesOPDSPassword ? password : token }
        set {
            if usesOPDSPassword {
                password = newValue
                token = nil
            } else {
                token = newValue
                password = nil
            }
        }
    }
}

struct SourceDetailScreen: View {
    let connectionId: UUID

    @Environment(AppState.self) private var appState
    @Environment(\.profileSession) private var capturedSession
    private var profileSession: ProfileSession { capturedSession ?? .owner }
    @Environment(ProfileSwitchCoordinator.self) private var profiles
    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.mantelInset) private var mantelInset
    @Environment(\.dismiss) private var dismiss

    @State private var name = ""
    @State private var url = ""
    @State private var homeAddress = ""
    @State private var remoteAddress = ""
    @State private var username = ""
    @State private var secret = ""
    @State private var cloudflareClientId = ""
    @State private var cloudflareClientSecret = ""
    @State private var cloudflareSingleHeaderName = ""
    @State private var cloudflareBrowserHeaders: [String: String]?
    @State private var showingCloudflareLogin = false

    @State private var availableLibraries: [Library] = []
    @State private var isLoadingLibraries = false
    @State private var libraryError: String?
    @State private var draftSelectedLibraryIds: Set<String>?
    @State private var librarySelectionDirty = false
    @State private var librarySelectionStatus: String?

    @State private var plexHomeUsers: [PlexHomeUser] = []
    @State private var showingPlexUserPicker = false
    @State private var isLoadingPlexUsers = false

    @State private var webdavRootPath = "/"
    @State private var webdavIndexedPaths: [String] = ["/"]
    @State private var showingRootPicker = false
    @State private var showingOneDriveFolderPicker = false

    @State private var isVerifying = false
    @State private var isReauthenticating = false
    @State private var statusMessage: String?
    @State private var errorMessage: String?
    @State private var showingDeleteConfirm = false
    @State private var loaded = false

    @State private var mtlsEnabled = false
    @State private var showingCertPicker = false
    @State private var mtlsCertName: String?
    @State private var mtlsCertPassword = ""
    @State private var mtlsCertError: String?

    @State private var calibreProgressEnabled = false
    @State private var koreaderEnabled = false
    @State private var koreaderUsername = ""
    @State private var koreaderPassword = ""
    @State private var koreaderAuthState: SourceKOReaderAuthState = .unknown
    @State private var isTestingKoreaderAuth = false

    private enum SourceKOReaderAuthState { case unknown, saved, ok, failed, incomplete }

    private var connection: ServerConnection? {
        appState.providerConnections.connections.first { $0.id == connectionId }
    }

    var body: some View {
        ScrollView {
            if let connection {
                VStack(alignment: .leading, spacing: 22) {
                    header(connection)
                    if appState.providerConnections.connectionsNeedingReauth.contains(where: { $0.id == connectionId }) {
                        reauthBanner
                    }
                    connectionCard(connection)
                    if ServerAddresses.supports(connection.type) {
                        serverAddressesCard(connection)
                    }
                    if connection.type == .opds, let provider = appState.getProvider(connection.id) as? OPDSProvider,
                       let account = CalibreReadingPosition.accountKey(feedURL: provider.feedURL(), username: connection.username) {
                        SourcesCard {
                            SourcesToggleRow(
                                title: "Sync Calibre reading position",
                                subtitle: "Share EPUB positions with the Calibre content server. Saving requires a writable account.",
                                isOn: Binding(
                                    get: { calibreProgressEnabled },
                                    set: { value in
                                        if provider.setCalibreReadingPositionsEnabled(value) {
                                            calibreProgressEnabled = value
                                        }
                                    }
                                )
                            )
                        }
                        .task(id: account) { calibreProgressEnabled = provider.calibreReadingPositionsEnabled }
                    }
                    if supportsInteractiveSSO(connection) {
                        ssoCard(connection)
                    }
                    if connection.type != .oneDrive {
                        cloudflareCard
                        mtlsCard
                    }
                    if isWebDAVLike(connection) { webdavCard }
                    if connection.type == .plex { plexCard(connection) }
                    if profileSession.isOwner && connection.type == .booklore { koreaderCard }
                    if connection.type == .oneDrive {
                        SourcesCard {
                            Overline("Library folders")
                            Text("Choose which OneDrive folders appear as Enve libraries.")
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                            QuietButton(title: "Choose folders", systemImage: "folder") {
                                showingOneDriveFolderPicker = true
                            }
                        }
                    }
                    librariesCard(connection)
                    dangerCard(connection)
                }
                .padding(.horizontal, 24)
                .padding(.top, 8)
                .padding(.bottom, mantelInset + 16)
            }
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
        .onAppear {
            guard !loaded, let connection else { return }
            loaded = true
            initializeFields(from: connection)
            restoreCachedLibraries()
            loadLibraries()
        }
        .fileImporter(
            isPresented: $showingCertPicker,
            allowedContentTypes: [
                UTType(filenameExtension: "p12") ?? .data,
                UTType(filenameExtension: "pfx") ?? .data,
            ]
        ) { result in
            handleCertImport(result)
        }
        .sheet(isPresented: $showingCloudflareLogin) {
            if let loginURL = URL(string: normalizedURL()) {
                BrowserSessionLoginView(url: loginURL) { headers in
                    cloudflareBrowserHeaders = headers
                }
                .enveEnvironment()
            }
        }
        .sheet(isPresented: $showingRootPicker) {
            if let server = webdavBrowseServer() {
                SourcesWebDAVBrowser(server: server) { selectedPaths in
                    let normalized = normalizedWebDAVPaths(selectedPaths)
                    webdavIndexedPaths = normalized.isEmpty ? ["/"] : normalized
                    webdavRootPath = webdavIndexedPaths.first ?? "/"
                    persistWebDAVServerChanges()
                    mutateConnection { $0.rootPath = webdavRootPath }
                    Task { await profileSession.catalog.refreshConnectionLibraries(providerId: connectionId) }
                }
                .enveEnvironment()
            }
        }
        .sheet(isPresented: $showingOneDriveFolderPicker) {
            if let connection, connection.type == .oneDrive {
                SourcesOneDriveLibraryPicker(connection: connection) { selectedIds in
                    mutateConnection { $0.selectedLibraryIds = selectedIds }
                    draftSelectedLibraryIds = selectedIds
                    Task {
                        await profileSession.catalog.refreshConnectionLibraries(
                            providerId: connectionId,
                            forceFullReconciliation: true
                        )
                        loadLibraries()
                    }
                }
                .enveEnvironment()
            }
        }
        .sheet(isPresented: $showingPlexUserPicker) {
            if let connection {
                SourcesPlexUserPicker(
                    users: plexHomeUsers,
                    ownerToken: connection.plexOwnerToken ?? profileSession.plexAuth.loadToken() ?? connection.token ?? "",
                    onSelect: { user, effectiveToken in
                        showingPlexUserPicker = false
                        applyPlexUserSwitch(user: user, effectiveToken: effectiveToken)
                    },
                    onSkip: { showingPlexUserPicker = false }
                )
                .enveEnvironment()
            }
        }
    }

    private func header(_ connection: ServerConnection) -> some View {
        HStack(spacing: 14) {
            GlyphButton(systemImage: "chevron.left", size: 40, glyphSize: 15, label: "Back") { dismiss() }
            SourcesProviderLogo(assetName: connection.iconAssetName, systemName: connection.iconSystemName, size: 52)
            VStack(alignment: .leading, spacing: 4) {
                Overline(connection.isArchived ? "Archived source" : "Source")
                Text(connection.name)
                    .font(.hearthDisplay(26))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                Text(URL(string: connection.url)?.host ?? connection.url)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
        }
    }

    private var reauthBanner: some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.circle")
                .foregroundStyle(hearth.statusWarn)
            Text("This source needs you to sign in again.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
    }

    private func connectionCard(_ connection: ServerConnection) -> some View {
        SourcesCard {
            SourcesField(label: "Name", text: $name)
            if connection.type == .oneDrive {
                HStack(spacing: 8) {
                    Image(systemName: "person.crop.circle.fill")
                        .foregroundStyle(hearth.ember)
                    Text(connection.username ?? "Microsoft account")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                }
            } else {
                if connection.serverAddresses == nil {
                    SourcesField(label: "Address", text: $url, keyboard: .URL)
                        .disabled(connection.type == .enveLibrary)
                }
                if !isTorBoxConnection(connection) {
                    SourcesField(label: "Username", text: $username)
                        .disabled(connection.type == .enveLibrary)
                }
                if !isKomgaSSO(connection) && !(connection.type == .enveLibrary && connection.authMode == .sso) {
                    SourcesField(label: secretLabel(for: connection), text: $secret, secure: true)
                }
            }

            if let statusMessage {
                HStack(spacing: 6) {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(hearth.statusOK)
                    Text(statusMessage)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
            }
            if let errorMessage { SourcesErrorText(message: errorMessage) }

            if (connection.type == .enveLibrary || connection.type == .silo) && connection.authMode != .sso {
                QuietButton(title: isReauthenticating ? "Signing in…" : "Sign in again", systemImage: "person.crop.circle.badge.checkmark") {
                    reauthenticateSSO(connection)
                }
                .disabled(isReauthenticating || (connection.type == .enveLibrary && secret.isEmpty))
            }
            HStack(spacing: 10) {
                QuietButton(title: isVerifying ? "Checking…" : "Verify", systemImage: nil) { verify() }
                    .disabled(isVerifying)
                EmberButton(title: "Save", systemImage: nil, tint: nil) {
                    saveChanges()
                }
            }
        }
    }

    private func ssoCard(_ connection: ServerConnection) -> some View {
        SourcesCard {
            Overline("Single sign-on")
            Text("Signed in through your identity provider.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            QuietButton(
                title: isReauthenticating ? "Waiting for the browser…" : "Sign in again",
                systemImage: "person.crop.circle.badge.checkmark"
            ) {
                reauthenticateSSO(connection)
            }
            .disabled(isReauthenticating)
        }
    }

    private var cloudflareCard: some View {
        SourcesCard {
            Overline("Browser session")
            if cloudflareBrowserHeaders != nil {
                HStack(spacing: 6) {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(hearth.statusOK)
                    Text("Browser session captured. Save to apply.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                    Spacer()
                    Button("Clear") { cloudflareBrowserHeaders = nil }
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.ember)
                }
            } else {
                QuietButton(title: "Sign in with browser", systemImage: "globe") {
                    showingCloudflareLogin = true
                }
            }
            Overline("Cloudflare service token")
            SourcesField(label: "Client ID", text: $cloudflareClientId)
            SourcesField(label: "Client secret", text: $cloudflareClientSecret, secure: true)
            SourcesField(label: "Single header name", text: $cloudflareSingleHeaderName, placeholder: "Optional")
        }
    }

    private var mtlsCard: some View {
        SourcesCard {
            Overline("Client certificate")
            SourcesToggleRow(
                title: "Use mTLS",
                subtitle: "Present a client certificate when this server asks for one",
                isOn: Binding(
                    get: { mtlsEnabled },
                    set: { value in
                        mtlsEnabled = value
                        mutateConnection { $0.mtlsEnabled = value }
                    }
                )
            )
            if mtlsEnabled {
                if let mtlsCertName {
                    HStack(spacing: 6) {
                        Image(systemName: "checkmark.seal.fill")
                            .foregroundStyle(hearth.statusOK)
                        Text(mtlsCertName)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .lineLimit(1)
                    }
                } else {
                    SourcesField(label: "Certificate password", text: $mtlsCertPassword, secure: true)
                }
                QuietButton(
                    title: mtlsCertName == nil ? "Import .p12 / .pfx certificate" : "Import a different certificate",
                    systemImage: "key"
                ) {
                    if mtlsCertName != nil {
                        mtlsCertName = nil
                        mtlsCertPassword = ""
                    }
                    showingCertPicker = true
                }
                if let mtlsCertError { SourcesErrorText(message: mtlsCertError) }
            }
        }
    }

    private var koreaderCard: some View {
        SourcesCard {
            Overline("KOReader sync")
            SourcesToggleRow(
                title: "Sync with KOReader",
                subtitle: "For books from this Grimmory server. Use the KOReader account from your e-reader. You only need to set it up here.",
                isOn: Binding(
                    get: { koreaderEnabled },
                    set: { value in
                        guard (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
                        koreaderEnabled = value
                        koreaderAuthState = .unknown
                        if !value, var saved = profileSession.koreaderSink.credentials(for: connectionId) {
                            saved.enabled = false
                            profileSession.koreaderSink.setCredentials(saved, for: connectionId)
                        }
                    }
                )
            )
            if koreaderEnabled {
                SourcesField(label: "KOReader username", text: $koreaderUsername, placeholder: "KOReader username")
                    .onChange(of: koreaderUsername) { _, _ in koreaderAuthState = .unknown }
                SourcesField(label: "KOReader password", text: $koreaderPassword, placeholder: "KOReader password", secure: true)
                    .onChange(of: koreaderPassword) { _, _ in koreaderAuthState = .unknown }
                QuietButton(
                    title: isTestingKoreaderAuth ? "Verifying…" : "Verify and save",
                    systemImage: koreaderAuthGlyph
                ) {
                    testKoreaderAuth()
                }
                .disabled(isTestingKoreaderAuth || koreaderUsername.isEmpty)
                Group {
                    switch koreaderAuthState {
                    case .unknown: Text("Verify and save to enable sync. Use the same EPUB file on both devices.")
                    case .saved: Text("Sync is on. Leave the password blank to keep the saved password.")
                    case .ok: Text("Credentials verified and saved. Sync is on for this source.")
                    case .failed: SourcesErrorText(message: "Couldn’t verify the KOReader account. Check the server and credentials. No changes were saved to KOReader.")
                    case .incomplete: SourcesErrorText(message: "Enter your KOReader username and password to enable sync.")
                    }
                }
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private var koreaderAuthGlyph: String {
        switch koreaderAuthState {
        case .unknown, .incomplete: "person.badge.key"
        case .ok, .saved: "checkmark.circle"
        case .failed: "xmark.circle"
        }
    }

    private var webdavCard: some View {
        SourcesCard {
            HStack {
                Overline(webdavIndexedPaths.count > 1 ? "Root folders" : "Root folder")
                Spacer()
                QuietButton(title: "Browse", systemImage: "folder") {
                    showingRootPicker = true
                }
                .disabled(webdavBrowseServer() == nil)
            }
            VStack(alignment: .leading, spacing: 6) {
                ForEach(webdavIndexedPaths.isEmpty ? [webdavRootPath] : webdavIndexedPaths, id: \.self) { path in
                    Text(path)
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                        .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                        .truncationMode(.middle)
                }
            }
        }
    }

    private func plexCard(_ connection: ServerConnection) -> some View {
        SourcesCard {
            Overline("Plex account")
            HStack(spacing: 12) {
                Image(systemName: "person.crop.circle")
                    .font(.hearthUI(28))
                    .foregroundStyle(hearth.ember)
                VStack(alignment: .leading, spacing: 2) {
                    Text(connection.plexHomeUserName ?? "Owner account")
                        .font(.hearthBody.weight(.medium))
                        .foregroundStyle(hearth.text)
                    Text(
                        connection.plexHomeUserName == nil
                            ? "Signed in as the server owner"
                            : (connection.plexHomeUserIsManaged == true ? "Managed user" : "Home user")
                    )
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                }
                Spacer()
            }
            QuietButton(title: isLoadingPlexUsers ? "Looking…" : "Switch user", systemImage: "person.2") {
                fetchPlexUsers(connection)
            }
            .disabled(isLoadingPlexUsers)
        }
    }

    private func serverAddressesCard(_ connection: ServerConnection) -> some View {
        let pair = connection.serverAddresses
        let edited = ServerAddresses(home: homeAddress, remote: remoteAddress)
        let usingHome = pair.map { ServerAddresses.normalized(connection.url) == $0.home } ?? false

        return SourcesCard {
            Overline("Server addresses")
            Text(usingHome ? "Using home address" : "Using remote address")
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
                .accessibilityIdentifier("source-active-address")
            Text("Use two addresses for the same server and account. Your library and reading position stay with this source.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            SourcesField(label: "Home address", text: $homeAddress, keyboard: .URL)
            SourcesField(label: "Remote address", text: $remoteAddress, keyboard: .URL)
            if !homeAddress.isEmpty && edited == nil {
                SourcesErrorText(message: "Enter two different HTTP or HTTPS addresses.")
            }
            if let edited, edited != pair {
                QuietButton(title: "Save addresses", systemImage: nil) {
                    let useHome = usingHome || ServerAddresses.normalized(connection.url) == edited.home
                    applyServerAddresses(edited, active: useHome ? edited.home : edited.remote)
                }
            }
            if let pair, edited == pair {
                QuietButton(title: usingHome ? "Use remote address" : "Use home address", systemImage: "arrow.left.arrow.right") {
                    applyServerAddresses(pair, active: usingHome ? pair.remote : pair.home)
                }
                .accessibilityIdentifier("source-switch-address")
            }
            if pair != nil {
                QuietButton(title: "Use a single address", systemImage: nil) {
                    applyServerAddresses(nil, active: connection.url)
                }
            }
        }
    }

    private func applyServerAddresses(_ addresses: ServerAddresses?, active: String) {
        guard (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
        mutateConnection {
            $0.serverAddresses = addresses
            $0.url = active
        }
        url = active
        homeAddress = addresses?.home ?? ""
        remoteAddress = addresses?.remote ?? active
        statusMessage = nil
        errorMessage = nil
    }

    private func librariesCard(_ connection: ServerConnection) -> some View {
        SourcesCard {
            HStack {
                Overline("Libraries")
                Spacer()
                if !availableLibraries.isEmpty {
                    Button(isAllSelected() ? "Choose some" : "All") {
                        toggleAllLibraries()
                    }
                    .font(.hearthCaption.weight(.medium))
                    .foregroundStyle(hearth.ember)
                    .frame(minWidth: 72, minHeight: 44, alignment: .trailing)
                    .contentShape(Rectangle())
                }
            }

            if isLoadingLibraries {
                HStack(spacing: 8) {
                    ProgressView().tint(hearth.ember)
                    Text("Asking the server…")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
            } else if let libraryError {
                SourcesErrorText(message: libraryError)
                QuietButton(title: "Try again", systemImage: nil) { loadLibraries() }
            } else if availableLibraries.isEmpty {
                Text("No libraries to choose from.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            } else {
                ForEach(availableLibraries, id: \.id) { library in
                    Button {
                        toggleLibrary(library.id)
                    } label: {
                        HStack(spacing: 10) {
                            Image(systemName: iconForLibraryType(library.type))
                                .font(.hearthUI(14))
                                .foregroundStyle(hearth.ember)
                                .frame(width: 22)
                            Text(library.name)
                                .font(.hearthBody)
                                .foregroundStyle(hearth.text)
                            Spacer()
                            Image(systemName: isLibrarySelected(library.id) ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(isLibrarySelected(library.id) ? hearth.ember : hearth.textTertiary)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableStyle())
                }
                if librarySelectionDirty {
                    HStack(spacing: 10) {
                        QuietButton(title: "Reset", systemImage: nil) {
                            resetLibraryDraft(from: connection)
                        }
                        EmberButton(title: "Apply", systemImage: nil, tint: nil) {
                            applyLibrarySelection()
                        }
                    }
                }
                if let librarySelectionStatus {
                    Text(librarySelectionStatus)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                Text("Everything is included unless you choose otherwise.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
            }
        }
    }

    private func dangerCard(_ connection: ServerConnection) -> some View {
        SourcesCard {
            if connection.isArchived {
                Button {
                    let requiresReauthentication = profileSession.authenticationFailures.isBlocked(
                        connectionId: connectionId
                    )
                    mutateConnection { $0.isArchived = false }
                    if !requiresReauthentication {
                        Task { await SourcesFinalizer.importAndSync(providerId: connectionId) }
                    }
                    dismiss()
                } label: {
                    Label("Restore this source", systemImage: "arrow.uturn.backward")
                        .font(.hearthBody.weight(.medium))
                        .foregroundStyle(hearth.ember)
                }
            } else {
                Button {
                    showingDeleteConfirm = true
                } label: {
                    Label("Remove this source", systemImage: "trash")
                        .font(.hearthBody.weight(.medium))
                        .foregroundStyle(hearth.statusError)
                }
                .confirmationDialog("Remove this source?", isPresented: $showingDeleteConfirm, titleVisibility: .visible) {
                    Button("Archive source") { archive() }
                    Button("Remove completely", role: .destructive) { delete() }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Archiving keeps your sign-in for later. Removing deletes everything.")
                }
            }
        }
    }

    private func initializeFields(from connection: ServerConnection) {
        name = connection.name
        url = connection.url
        homeAddress = connection.serverAddresses?.home ?? ""
        remoteAddress = connection.serverAddresses?.remote ?? connection.url
        username = isTorBoxConnection(connection) ? "" : (connection.username ?? "")
        webdavRootPath = connection.rootPath ?? "/"
        if isWebDAVLike(connection) {
            let existing = profileSession.remoteImport.webDAVServers.first { $0.id == connection.id.uuidString }
            webdavIndexedPaths = normalizedWebDAVPaths(
                existing?.indexedPaths.isEmpty == false ? existing?.indexedPaths ?? [] : [webdavRootPath]
            )
        }

        if connection.type == .enveLibrary {
            secret = ""
        } else if connection.type == .opds {
            secret = connection.opdsSourceSecret ?? ""
        } else if isWebDAVLike(connection) {
            secret = connection.password ?? connection.token ?? ""
        } else if connection.type == .audiobookshelf && connection.username != nil {
            secret = connection.password ?? connection.token ?? ""
        } else {
            secret = connection.token ?? ""
        }

        if let config = CloudflareAccessHeaders.detectedServiceTokenConfiguration(from: connection.customHeaders) {
            cloudflareClientId = config.clientId
            cloudflareClientSecret = config.clientSecret
            cloudflareSingleHeaderName = config.singleHeaderName ?? ""
        }
        let detectedBrowserHeaders = CloudflareAccessHeaders.detectedBrowserHeaders(from: connection.customHeaders)
        cloudflareBrowserHeaders =
            isKomgaSSO(connection)
            ? removingCookie(named: "KOMGA-SESSION", from: detectedBrowserHeaders)
            : detectedBrowserHeaders

        mtlsEnabled = connection.mtlsEnabled
        if connection.mtlsEnabled,
            let certData = profileSession.legacyKeychain.getData(MTLSManager.certKey(for: connection.id))
        {
            let storedPassword = profileSession.legacyKeychain.get(MTLSManager.certPassKey(for: connection.id)) ?? ""
            if storedPassword == "__keychain_identity__" {
                mtlsCertName = "Keychain identity"
            } else if let name = try? profileSession.mtls.validatePKCS12(certData, password: storedPassword) {
                mtlsCertName = name
            } else {
                mtlsCertName = "Certificate installed"
            }
        }

        if connection.type == .booklore,
            let creds = profileSession.isOwner ? profileSession.koreaderSink.credentials(for: connection.id) : nil
        {
            koreaderUsername = creds.username
            koreaderEnabled = creds.isActive
            if creds.isActive { koreaderAuthState = .saved }
        }
        resetLibraryDraft(from: connection)
    }

    private func handleCertImport(_ result: Result<URL, any Error>) {
        switch result {
        case .success(let url):
            guard url.startAccessingSecurityScopedResource() else {
                mtlsCertError = "Couldn't open the selected file."
                return
            }
            defer { url.stopAccessingSecurityScopedResource() }
            do {
                let data = try Data(contentsOf: url)
                let certName = try profileSession.mtls.validatePKCS12(data, password: mtlsCertPassword)
                profileSession.legacyKeychain.set(data, key: MTLSManager.certKey(for: connectionId))
                if !mtlsCertPassword.isEmpty {
                    profileSession.legacyKeychain.set(mtlsCertPassword, key: MTLSManager.certPassKey(for: connectionId))
                }
                mtlsCertName = certName
                mtlsCertError = nil
                mutateConnection { $0.mtlsEnabled = true }
                PlatformHaptics.notification(.success)
            } catch {
                mtlsCertError = error.localizedDescription
            }
        case .failure(let error):
            mtlsCertError = error.localizedDescription
        }
    }

    private var koreaderDraft: BookloreKoreaderCredentials? {
        BookloreKoreaderCredentials.draft(
            username: koreaderUsername, password: koreaderPassword,
            saved: profileSession.koreaderSink.credentials(for: connectionId)
        )
    }

    private func testKoreaderAuth() {
        guard profileSession.isOwner, !profileSession.isRetired, !isTestingKoreaderAuth,
            (try? profiles.authorizeChanges(in: profileSession)) != nil,
            let connection, let baseURL = URL(string: connection.url) else { return }
        guard let draft = koreaderDraft else {
            koreaderAuthState = .incomplete
            return
        }
        isTestingKoreaderAuth = true
        Task {
            defer { isTestingKoreaderAuth = false }
            let ok = (try? await profileSession.koreaderSink.testAuth(draft, baseURL: baseURL)) == true
            guard !profileSession.isRetired, !Task.isCancelled, koreaderEnabled,
                self.connection?.url == connection.url, koreaderDraft == draft,
                (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
            guard ok else {
                koreaderAuthState = .failed
                return
            }
            profileSession.koreaderSink.setCredentials(draft, for: connectionId)
            koreaderAuthState = .ok
            PlatformHaptics.notification(.success)
        }
    }

    private func secretLabel(for connection: ServerConnection) -> String {
        switch connection.type {
        case .opds: return connection.usesOPDSPassword ? "Password" : "Token"
        case .webdav where !isTorBoxConnection(connection): return "Password"
        case .webdav, .torbox: return "API Token"
        case .audiobookshelf: return connection.username == nil ? "Token" : "Password"
        default: return connection.authMode == .usernamePassword ? "Password" : "Token"
        }
    }

    private func applyEdits(to conn: inout ServerConnection) {
        let komgaSessionCookie =
            isKomgaSSO(conn)
            ? cookiePair(named: "KOMGA-SESSION", in: conn.customHeaders)
            : nil

        conn.name = name
        if conn.serverAddresses == nil { conn.url = normalizedURL() }
        if conn.type == .opds {
            conn.opdsSourceSecret = secret.isEmpty ? nil : secret
        } else if conn.type == .enveLibrary {
            conn.password = nil
        } else if isTorBoxConnection(conn) {
            conn.password = nil
            conn.token = secret.isEmpty ? nil : secret
        } else if conn.type == .webdav {
            conn.password = secret.isEmpty ? nil : secret
            conn.token = nil
        } else if conn.authMode == .token || conn.authMode == .sso {
            conn.token = secret.isEmpty ? nil : secret
            conn.password = nil
        } else if conn.type == .audiobookshelf && !username.isEmpty && !secret.isEmpty {
            conn.password = secret
            if conn.token?.contains(".") != true { conn.token = nil }
        } else {
            conn.token = secret.isEmpty ? nil : secret
        }

        conn.username = isTorBoxConnection(conn) || username.isEmpty ? nil : username

        var existingHeaders = conn.customHeaders
        existingHeaders = existingHeaders?.filter {
            $0.key.caseInsensitiveCompare(CloudflareAccessHeaders.cookieHeader) != .orderedSame
        }
        var mergedHeaders = CloudflareAccessHeaders.mergedHeaders(
            existingHeaders: existingHeaders,
            browserHeaders: cloudflareBrowserHeaders,
            clientId: cloudflareClientId,
            clientSecret: cloudflareClientSecret,
            singleHeaderName: cloudflareSingleHeaderName
        )
        if let komgaSessionCookie {
            mergedHeaders = addingCookiePair(
                komgaSessionCookie,
                named: "KOMGA-SESSION",
                to: mergedHeaders
            )
        }
        conn.customHeaders = mergedHeaders
    }

    private func saveChanges() {
        let previousURL = connection?.url
        let previousUsername = connection?.username
        mutateConnection { applyEdits(to: &$0) }

        if let conn = connection, conn.type == .booklore,
            conn.url != previousURL || conn.username != previousUsername
        {
            profileSession.defaults.removeObject(forKey: "BookloreTier-\(connectionId.uuidString)")
        }
        if let connection, isWebDAVLike(connection) {
            persistWebDAVServerChanges()
        }
        if profileSession.isOwner, connection?.type == .booklore, koreaderEnabled,
            koreaderDraft == nil || koreaderDraft != profileSession.koreaderSink.credentials(for: connectionId)
        {
            statusMessage = "Source saved. Check KOReader sync below."
            testKoreaderAuth()
        } else {
            statusMessage = "Saved."
            PlatformHaptics.notification(.success)
        }
    }

    private func verify() {
        guard (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
        guard let connection else { return }
        isVerifying = true
        errorMessage = nil
        statusMessage = nil
        Task {
            do {
                var candidate = connection
                applyEdits(to: &candidate)
                let credentialsMatchSaved =
                    candidate.url == connection.url
                    && candidate.username == connection.username
                    && candidate.password == connection.password
                    && candidate.token == connection.token
                    && candidate.customHeaders == connection.customHeaders
                let (isValid, validatedConnection) = try await appState.validateConnection(candidate)
                if isValid {
                    if credentialsMatchSaved {
                        appState.providerConnections.updateToken(validatedConnection)
                        mutateConnection {
                            $0.isConnected = true
                            $0.lastVerified = Date()
                        }
                        profileSession.authenticationFailures.clear(connectionId: connection.id)
                        appState.providerConnections.clearReauthentication(connectionId: connection.id)
                    }
                    statusMessage = "Connection looks good."
                    PlatformHaptics.notification(.success)
                } else {
                    errorMessage = "The server didn't accept these credentials."
                }
            } catch {
                errorMessage = error.localizedDescription
            }
            isVerifying = false
        }
    }

    private func reauthenticateSSO(_ connection: ServerConnection) {
        guard (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
        isReauthenticating = true
        errorMessage = nil
        Task {
            defer { isReauthenticating = false }
            do {
                if connection.type == .oneDrive {
                    let provider = OneDriveProvider(connection: connection)
                    let account = try await provider.authenticate()
                    mutateConnection {
                        $0.username = account.displayName
                        $0.userId = account.driveId
                        $0.isConnected = true
                        $0.lastVerified = Date()
                    }
                    profileSession.authenticationFailures.clear(connectionId: connection.id)
                    appState.providerConnections.clearReauthentication(connectionId: connection.id)
                    username = account.displayName
                    statusMessage = "Signed in again."
                    PlatformHaptics.notification(.success)
                    return
                }

                let fresh: ServerConnection
                let refreshKeyPrefix: String
                if connection.type == .audiobookshelf {
                    fresh = try await AudiobookshelfLoginDelegate(profileSession: profileSession).authenticateWithOIDC(
                        serverURL: connection.url,
                        redirectURIOverride: nil,
                        customHeaders: connection.customHeaders
                    )
                    refreshKeyPrefix = "abs_refresh_"
                } else if connection.type == .enveLibrary {
                    var candidate = connection
                    applyEdits(to: &candidate)
                    if connection.authMode == .sso {
                        let login = ValidatedConnectionLoginDelegate(
                            appState: appState, providerType: .enveLibrary, defaultName: connection.name, profileSession: profileSession
                        )
                        fresh = try await login.authenticateLibrary(candidate)
                    } else {
                        candidate.token = nil
                        candidate.password = secret
                        let (valid, authenticated) = try await appState.validateConnection(candidate)
                        guard valid else { throw ProviderError.unauthorized }
                        fresh = authenticated
                    }
                    refreshKeyPrefix = ""
                } else if connection.type == .bookOrbit {
                    fresh = try await BookOrbitLoginDelegate(appState: appState, profileSession: profileSession).authenticateWithOIDC(
                        serverURL: connection.url,
                        redirectURIOverride: nil,
                        customHeaders: connection.customHeaders
                    )
                    refreshKeyPrefix = "bookorbit_refresh_"
                } else if connection.type == .silo {
                    let login = SiloLoginDelegate(appState: appState, profileSession: profileSession, reauthenticating: connection)
                    if connection.authMode == .sso {
                        fresh = try await login.authenticateWithOIDC(serverURL: connection.url, redirectURIOverride: nil, customHeaders: connection.customHeaders)
                    } else if connection.authMode == .token {
                        fresh = try await login.authenticateWithToken(serverURL: connection.url, token: secret, customHeaders: connection.customHeaders)
                    } else {
                        fresh = try await login.authenticate(serverURL: connection.url, username: username, password: secret, customHeaders: connection.customHeaders)
                    }
                    refreshKeyPrefix = "silo_refresh_"
                } else if connection.type == .komga {
                    fresh = try await KomgaLoginDelegate(appState: appState, profileSession: profileSession).authenticateWithOIDC(
                        serverURL: connection.url,
                        preferredProviderId: connection.komgaOAuthProviderId,
                        customHeaders: connection.customHeaders
                    )
                    refreshKeyPrefix = ""
                } else {
                    fresh = try await GrimmoryLoginDelegate(appState: appState, profileSession: profileSession).authenticateWithOIDC(
                        serverURL: connection.url,
                        redirectURIOverride: connection.grimmoryOIDCRedirectURI,
                        customHeaders: connection.customHeaders
                    )
                    refreshKeyPrefix = "booklore_refresh_"
                }

                if !refreshKeyPrefix.isEmpty,
                    let refresh = profileSession.legacyKeychain.get(refreshKeyPrefix + fresh.id.uuidString)
                {
                    profileSession.legacyKeychain.set(refresh, key: refreshKeyPrefix + connection.id.uuidString)
                    profileSession.legacyKeychain.delete(refreshKeyPrefix + fresh.id.uuidString)
                }

                mutateConnection {
                    $0.token = fresh.token
                    $0.userId = fresh.userId ?? $0.userId
                    $0.username = fresh.username ?? $0.username
                    $0.customHeaders = fresh.customHeaders
                    $0.authMode = fresh.authMode
                    $0.komgaOAuthProviderId = fresh.komgaOAuthProviderId ?? $0.komgaOAuthProviderId
                    $0.isConnected = true
                    $0.lastVerified = Date()
                }
                profileSession.authenticationFailures.clear(connectionId: connection.id)
                appState.providerConnections.clearReauthentication(connectionId: connection.id)
                if connection.type == .enveLibrary {
                    secret = ""
                } else {
                    secret = connection.type == .silo && fresh.authMode == .usernamePassword ? (fresh.password ?? "") : (fresh.token ?? "")
                }
                let detectedBrowserHeaders = CloudflareAccessHeaders.detectedBrowserHeaders(from: fresh.customHeaders)
                cloudflareBrowserHeaders =
                    isKomgaSSO(fresh)
                    ? removingCookie(named: "KOMGA-SESSION", from: detectedBrowserHeaders)
                    : detectedBrowserHeaders
                statusMessage = "Signed in again."
                PlatformHaptics.notification(.success)
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }

    private func supportsInteractiveSSO(_ connection: ServerConnection) -> Bool {
        guard connection.authMode == .sso else { return false }
        return connection.type == .audiobookshelf
            || connection.type == .booklore
            || connection.type == .enveLibrary
            || connection.type == .bookOrbit
            || connection.type == .komga
            || connection.type == .silo
            || connection.type == .oneDrive
    }

    private func isKomgaSSO(_ connection: ServerConnection) -> Bool {
        connection.type == .komga && connection.authMode == .sso
    }

    private func cookiePair(named name: String, in headers: [String: String]?) -> String? {
        guard let cookieHeader = ServerConnection.headerValue(in: headers, for: "Cookie") else {
            return nil
        }
        return
            cookieHeader
            .split(separator: ";")
            .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
            .first { pair in
                pair.split(separator: "=", maxSplits: 1).first?
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                    .caseInsensitiveCompare(name) == .orderedSame
            }
    }

    private func removingCookie(
        named name: String,
        from headers: [String: String]?
    ) -> [String: String]? {
        guard var headers,
            let cookieHeader = ServerConnection.headerValue(in: headers, for: "Cookie")
        else {
            return headers
        }

        let remaining =
            cookieHeader
            .split(separator: ";")
            .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { pair in
                pair.split(separator: "=", maxSplits: 1).first?
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                    .caseInsensitiveCompare(name) != .orderedSame
            }
            .joined(separator: "; ")

        let cookieKeys = headers.keys.filter {
            $0.caseInsensitiveCompare("Cookie") == .orderedSame
        }
        for key in cookieKeys {
            headers.removeValue(forKey: key)
        }
        if !remaining.isEmpty {
            headers["Cookie"] = remaining
        }
        return headers.isEmpty ? nil : headers
    }

    private func addingCookiePair(
        _ pair: String,
        named name: String,
        to headers: [String: String]?
    ) -> [String: String] {
        var result = removingCookie(named: name, from: headers) ?? [:]
        let existing = ServerConnection.headerValue(in: result, for: "Cookie")
        let cookieHeader = [existing, pair]
            .compactMap { $0 }
            .filter { !$0.isEmpty }
            .joined(separator: "; ")
        ServerConnection.setHeaderValue(cookieHeader, for: "Cookie", in: &result)
        return result
    }

    private func isAllSelected() -> Bool {
        guard let selected = draftSelectedLibraryIds else { return true }
        return selected.count == availableLibraries.count
    }

    private func isLibrarySelected(_ id: String) -> Bool {
        guard let selected = draftSelectedLibraryIds else { return true }
        return selected.contains(id)
    }

    private func toggleLibrary(_ id: String) {
        let allLibraryIds = Set(availableLibraries.map(\.id))
        var updated = draftSelectedLibraryIds ?? allLibraryIds
        if updated.contains(id) {
            updated.remove(id)
        } else {
            updated.insert(id)
        }
        draftSelectedLibraryIds = updated.count == allLibraryIds.count ? nil : updated
        librarySelectionDirty = true
        librarySelectionStatus = "Library choices ready to apply."
    }

    private func toggleAllLibraries() {
        if let selected = draftSelectedLibraryIds, selected.count != availableLibraries.count {
            draftSelectedLibraryIds = nil
        } else {
            draftSelectedLibraryIds = []
        }
        librarySelectionDirty = true
        librarySelectionStatus = "Library choices ready to apply."
    }

    private func applyLibrarySelection() {
        guard (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
        mutateConnection {
            $0.selectedLibraryIds = draftSelectedLibraryIds
            $0.knownLibraryIds = ($0.knownLibraryIds ?? []).union(availableLibraries.map(\.id))
        }
        librarySelectionDirty = false
        librarySelectionStatus = "Library choices saved."
        PlatformHaptics.notification(.success)
    }

    private func resetLibraryDraft(from connection: ServerConnection) {
        draftSelectedLibraryIds = connection.selectedLibraryIds
        librarySelectionDirty = false
        librarySelectionStatus = nil
    }

    private func restoreCachedLibraries() {
        let cached = profileSession.catalog.libraries
            .filter { $0.providerId == connectionId }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
        if !cached.isEmpty { availableLibraries = cached }
    }

    private func loadLibraries() {
        guard let connection, !connection.isArchived else { return }
        isLoadingLibraries = availableLibraries.isEmpty
        libraryError = nil
        Task {
            do {
                guard let provider = ProviderFactory.create(for: connection) else {
                    libraryError = "This source doesn't list libraries."
                    isLoadingLibraries = false
                    return
                }
                availableLibraries = try await provider.fetchLibraries()
            } catch {
                if availableLibraries.isEmpty {
                    libraryError = error.localizedDescription
                }
            }
            isLoadingLibraries = false
        }
    }

    private func iconForLibraryType(_ type: String) -> String {
        switch type.lowercased() {
        case "book": return "book"
        case "podcast": return "mic"
        default: return "folder"
        }
    }

    private func fetchPlexUsers(_ connection: ServerConnection) {
        isLoadingPlexUsers = true
        errorMessage = nil
        Task {
            do {
                let ownerToken = connection.plexOwnerToken ?? profileSession.plexAuth.loadToken() ?? ""
                plexHomeUsers = try await PlexService().getPlexHomeUsers(token: ownerToken)
                isLoadingPlexUsers = false
                showingPlexUserPicker = true
            } catch {
                isLoadingPlexUsers = false
                errorMessage = "Couldn't load accounts: \(error.localizedDescription)"
            }
        }
    }

    private func applyPlexUserSwitch(user: PlexHomeUser, effectiveToken: String) {
        guard let connection else { return }
        Task {
            let ownerToken = connection.plexOwnerToken ?? profileSession.plexAuth.loadToken() ?? connection.token ?? ""
            let resolvedServerToken: String? =
                user.isAdmin
                ? nil
                : await PlexService().resolveServerAccessToken(
                    userToken: effectiveToken,
                    serverUrl: connection.url,
                    ownerToken: ownerToken,
                    switchedUserId: user.id
                )

            mutateConnection { conn in
                if user.isAdmin {
                    conn.plexHomeUserId = nil
                    conn.plexHomeUserName = nil
                    conn.plexHomeUserThumb = nil
                    conn.plexHomeUserToken = nil
                    conn.plexHomeUserIsManaged = nil
                } else {
                    conn.plexHomeUserId = user.id
                    conn.plexHomeUserName = user.displayName
                    conn.plexHomeUserThumb = user.thumb
                    conn.plexHomeUserToken = resolvedServerToken
                    conn.plexHomeUserIsManaged = user.isManaged
                    if conn.plexOwnerToken == nil { conn.plexOwnerToken = ownerToken }
                }
            }
            availableLibraries = []
            await profileSession.catalog.refreshConnectionLibraries(providerId: connectionId)
            loadLibraries()
        }
    }

    private func webdavBrowseServer() -> WebDAVServerConfig? {
        guard let connection else { return nil }
        let baseURL: URL
        if isTorBoxConnection(connection) {
            baseURL = URL(string: "https://webdav.torbox.app")!
        } else {
            guard let resolved = URL(string: normalizedURL()) else { return nil }
            baseURL = resolved
        }
        let existing = profileSession.remoteImport.webDAVServers.first { $0.id == connectionId.uuidString }
        return WebDAVServerConfig(
            id: existing?.id ?? connectionId.uuidString,
            name: name.isEmpty ? (isTorBoxConnection(connection) ? "TorBox" : "WebDAV Server") : name,
            baseURL: baseURL,
            username: isTorBoxConnection(connection) ? "torbox" : (username.isEmpty ? nil : username),
            password: secret.isEmpty ? nil : secret,
            rootPath: webdavRootPath,
            indexedPaths: webdavIndexedPaths
        )
    }

    private func persistWebDAVServerChanges() {
        guard (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
        guard let connection, isWebDAVLike(connection), var server = webdavBrowseServer() else { return }
        server.rootPath = webdavRootPath
        server.indexedPaths = webdavIndexedPaths
        profileSession.remoteImport.saveWebDAVServer(server)
    }

    private func isTorBoxConnection(_ connection: ServerConnection) -> Bool {
        if connection.type == .torbox { return true }
        guard let host = URL(string: connection.url)?.host?.lowercased() else { return false }
        return host.contains("torbox")
    }

    private func isWebDAVLike(_ connection: ServerConnection) -> Bool {
        connection.type == .webdav || connection.type == .torbox || isTorBoxConnection(connection)
    }

    private func normalizedWebDAVPaths(_ paths: [String]) -> [String] {
        var seen = Set<String>()
        var result: [String] = []
        for path in paths {
            let trimmed = path.trimmingCharacters(in: .whitespacesAndNewlines)
            var normalized = trimmed.isEmpty ? "/" : trimmed
            if !normalized.hasPrefix("/") { normalized = "/" + normalized }
            if normalized.count > 1 && normalized.hasSuffix("/") { normalized.removeLast() }
            guard !seen.contains(normalized) else { continue }
            seen.insert(normalized)
            result.append(normalized)
        }
        return result
    }

    private func archive() {
        guard (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
        mutateConnection { $0.isArchived = true }
        dismiss()
    }

    private func delete() {
        guard (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
        guard let connection else { return }
        if connection.type == .plex {
            profileSession.plexAuth.saveServerUrl("")
        }
        if connection.mtlsEnabled {
            profileSession.mtls.deleteCert(for: connection.id)
        }
        if connection.type == .oneDrive {
            try? profileSession.tokenStorage.deleteToken(forProvider: OneDriveProvider.tokenStorageKey(connectionId: connection.id))
        }
        if let index = appState.providerConnections.connections.firstIndex(where: { $0.id == connectionId }) {
            appState.providerConnections.connections.remove(at: index)
        }
        profileSession.authenticationFailures.clear(connectionId: connectionId)
        appState.providerConnections.clearReauthentication(connectionId: connectionId)
        dismiss()
    }

    private func mutateConnection(_ mutate: (inout ServerConnection) -> Void) {
        guard (try? profiles.authorizeChanges(in: profileSession)) != nil else { return }
        guard let index = appState.providerConnections.connections.firstIndex(where: { $0.id == connectionId }) else { return }
        var updated = appState.providerConnections.connections[index]
        mutate(&updated)
        appState.providerConnections.connections[index] = updated
    }

    private func normalizedURL() -> String {
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return trimmed }
        return trimmed.hasPrefix("http") ? trimmed : "https://" + trimmed
    }
}
