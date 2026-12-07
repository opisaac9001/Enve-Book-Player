#if os(iOS)
import Combine
import Foundation
import Observation
import UserNotifications

@Observable
final class ClubsStore {
    private struct Pending: Codable {
        let update: ClubProgressUpdate
        let completedCheckpointID: String?
    }

    private struct LocalState: Codable {
        var copies: [String: ClubCopy] = [:]
        var pending: [String: Pending] = [:]
        var reminders: Set<String> = []
    }

    private struct CredentialChange: Encodable {
        var password: String?
        var username: String?
        var currentPassword: String?
        var recoveryKey: String?

        init(password: String? = nil, username: String? = nil, proof: ClubIdentityProof?) {
            self.password = password
            self.username = username
            switch proof {
            case .currentPassword(let value): currentPassword = value
            case .recoveryKey(let value): recoveryKey = value
            case nil: break
            }
        }
    }

    private struct NewAccount: Encodable {
        let name: String
        let username: String?
        let password: String?
        let invitation: String?
        let clubCode: String?
    }

    private struct NewAccountResult: Decodable {
        let account: ClubAccount
        let token: String
        let recoveryKey: String?
        let joinedClubID: String?
    }

    let origin: ClubOrigin
    private(set) var discovery: ClubInstanceDiscovery?
    @ObservationIgnored var onDiscoveryChange: ((ClubInstanceDiscovery) -> Void)?
    private let api: ClubsAPI
    private let keychain: ClubCredentialStore
    private let defaults: UserDefaults
    private let storageKey: String
    private let notificationPrefix: String
    private var credentials: ClubCredentials?
    private(set) var account: ClubAccount?
    private(set) var profile: ClubAccountProfile?
    private(set) var clubSummaries: [ClubSummary] = []
    private(set) var storageError: String?
    private var local = LocalState()
    @ObservationIgnored private var playbackSource: (() -> AnyPublisher<PlaybackSnapshot, Never>?)?
    @ObservationIgnored private var playbackObservation: AnyCancellable?
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var lastPosition: [String: ClubProgressUpdate] = [:]
    @ObservationIgnored private var lastChapter: [String: String] = [:]
    @ObservationIgnored private var lastSent: [String: Date] = [:]
    @ObservationIgnored private var retired = false
    @ObservationIgnored private var clubRefreshVersion = 0

    /// `legacyURL`: the former single-instance URL whose saved sign-in, state and reminders move to `instance.origin`.
    init(profileID: String, defaults: UserDefaults, instance: ClubInstance, legacyURL: URL? = nil) {
        origin = instance.origin
        discovery = instance.discovery
        api = ClubsAPI(baseURL: instance.origin.url)
        keychain = ClubCredentialStore(profileID: profileID, service: instance.origin.url)
        self.defaults = defaults
        storageKey = "bookClubs.local.\(instance.origin.string)"
        notificationPrefix = "enve.clubs.\(profileID).\(instance.origin.storageKey)."
        do {
            if let legacyURL {
                try migrateLegacyState(from: legacyURL, profileID: profileID)
            }
            credentials = try keychain.load()
            account = credentials?.account
            if let account { local = loadLocal(accountID: account.id) }
        } catch {
            storageError = error.localizedDescription
        }
        scheduleFlush()
    }

    private func migrateLegacyState(from legacyURL: URL, profileID: String) throws {
        let legacyKey = "bookClubs.local.\(legacyURL.absoluteString)"
        if legacyURL.absoluteString != origin.string {
            let legacy = ClubCredentialStore(profileID: profileID, service: legacyURL)
            if let saved = try legacy.load() {
                if try keychain.load() == nil { try keychain.save(saved) }
                try legacy.remove()
            }
            for (key, value) in defaults.dictionaryRepresentation() where key.hasPrefix(legacyKey + ".") {
                let accountID = key.dropFirst(legacyKey.count + 1)
                guard !accountID.contains("."), defaults.object(forKey: storageKey + "." + accountID) == nil else { continue }
                defaults.set(value, forKey: storageKey + "." + accountID)
                defaults.removeObject(forKey: key)
            }
        }
        let legacyPrefix = "enve.clubs.\(profileID)."
        let prefix = notificationPrefix
        let originKey = origin.storageKey
        Task {
            let center = UNUserNotificationCenter.current()
            let legacy = await center.pendingNotificationRequests().filter {
                $0.identifier.hasPrefix(legacyPrefix) && !$0.identifier.dropFirst(legacyPrefix.count).hasPrefix(originKey + ".")
            }
            for request in legacy {
                guard let due = (request.trigger as? UNTimeIntervalNotificationTrigger)?.nextTriggerDate(),
                      due.timeIntervalSinceNow >= 1 else { continue }
                let trigger = UNTimeIntervalNotificationTrigger(timeInterval: due.timeIntervalSinceNow, repeats: false)
                let identifier = prefix + request.identifier.dropFirst(legacyPrefix.count)
                try? await center.add(UNNotificationRequest(identifier: identifier, content: request.content, trigger: trigger))
            }
            center.removePendingNotificationRequests(withIdentifiers: legacy.map(\.identifier))
        }
    }

    private func loadLocal(accountID: String) -> LocalState {
        guard let data = defaults.data(forKey: storageKey + "." + accountID) else { return LocalState() }
        return (try? JSONDecoder().decode(LocalState.self, from: data)) ?? LocalState()
    }

    func bindPlayback(_ source: @escaping () -> AnyPublisher<PlaybackSnapshot, Never>?) {
        playbackSource = source
        updatePlaybackObservation()
    }

    private func updatePlaybackObservation() {
        guard account != nil, local.copies.values.contains(where: { $0.sharing?.epoch != nil }) else {
            playbackObservation = nil
            return
        }
        guard playbackObservation == nil else { return }
        playbackObservation = playbackSource?()?
            .throttle(for: .seconds(8), scheduler: RunLoop.main, latest: true)
            .sink { [weak self] snapshot in
                guard let book = snapshot.currentBook, book.mediaType == .audiobook,
                      snapshot.isLoaded, !snapshot.isLoading, !snapshot.isOverlayPlaybackActive,
                      snapshot.duration.isFinite, snapshot.duration > 0 else { return }
                self?.record(book: book, fraction: snapshot.position / snapshot.duration,
                             active: snapshot.isPlaying, audioDuration: snapshot.duration)
            }
    }

    var recoveryKey: String? { credentials?.recoveryKey }

    var canCreateClubs: Bool {
        guard account != nil, let profile else { return false }
        if let role = profile.role { return role != .member }
        return discovery?.supportsRoles == false
    }

    var isAdministrator: Bool { account != nil && profile?.role == .admin }

    private var hasPassword: Bool { profile?.hasPassword ?? (credentials?.account.username != nil) }

    func refreshDiscovery() async throws {
        let fresh = try await api.discovery()
        guard !retired, !Task.isCancelled else { throw CancellationError() }
        apply(fresh)
    }

    func apply(_ discovery: ClubInstanceDiscovery) {
        self.discovery = discovery
        onDiscoveryChange?(discovery)
    }

    /// Returns the joined club when `clubCode` was accepted; the server joins atomically with sign-up.
    @discardableResult
    func createAccount(name: String, username: String? = nil, password: String? = nil,
                       invitation: String? = nil, clubCode: String? = nil) async throws -> String? {
        let club = try clubCode.flatMap { $0.clubTrimmed.isEmpty ? nil : $0 }.map { value in
            guard let code = ClubInvitationLink.normalizedCode(value, length: ClubInvitationLink.clubCodeLength) else {
                throw ClubsResponseError(status: 400, message: "Check the club invite code and try again.", code: "club_invitation_invalid")
            }
            return code
        }
        try await refreshDiscovery()
        guard let discovery else { throw CancellationError() }
        if discovery.registration == .closed {
            throw ClubsResponseError(status: 403, message: "This server isn’t accepting new members.", code: "registration_closed")
        }
        let code = try invitation.flatMap { $0.clubTrimmed.isEmpty ? nil : $0 }.map { value in
            guard let code = ClubInvitationLink.normalizedCode(value, length: ClubInvitationLink.signupInvitationLength) else {
                throw ClubsResponseError(status: 400, message: "Check the invitation code and try again.", code: "invitation_invalid")
            }
            return code
        }
        if discovery.registration == .invite && code == nil {
            throw ClubsResponseError(status: 403, message: "Joining this server needs an invitation from its administrator.",
                                     code: "invitation_required")
        }
        guard (username == nil) == (password == nil) else {
            throw ClubsResponseError(status: 400, message: "Enter a username and a password.")
        }
        if username != nil, !discovery.supportsPasswords {
            throw ClubsResponseError(status: 400, message: "This server doesn’t offer password sign-in.", code: "passwords_unavailable")
        }
        let body = NewAccount(name: name, username: username, password: password, invitation: code, clubCode: club)
        let result: NewAccountResult = try await api.request("accounts", method: "POST", token: nil, body: body)
        try await adopt(ClubCredentials(account: result.account, token: result.token, recoveryKey: result.recoveryKey))
        return result.joinedClubID
    }

    func join(code: String, name: String? = nil) async throws -> String {
        guard let code = ClubInvitationLink.normalizedCode(code, length: ClubInvitationLink.clubCodeLength) else {
            throw ClubsResponseError(status: 400, message: "Check the club invite code and try again.")
        }
        var body = ["code": code]
        body["name"] = name
        let joined: ClubsAPI.ID = try await request("clubs/join", method: "POST", body: body)
        return joined.id
    }

    func canManage(_ club: ClubDetails) -> Bool {
        guard let account else { return false }
        return club.ownerID == account.id || isAdministrator
    }

    func signIn(username: String, password: String) async throws {
        try await refreshDiscovery()
        guard discovery?.supportsPasswords == true else {
            throw ClubsResponseError(status: 400, message: "This server doesn’t offer password sign-in.", code: "passwords_unavailable")
        }
        try await adopt(api.request("sessions", method: "POST", token: nil, body: ["username": username, "password": password]))
    }

    func signIn(recoveryKey: String) async throws {
        guard let key = ClubInvitationLink.normalizedCode(recoveryKey, length: 32) else {
            throw ClubsResponseError(status: 400, message: "Check the recovery key and try again.")
        }
        try await refreshDiscovery()
        try await adopt(api.request("sessions", method: "POST", token: nil, body: ["recoveryKey": key]))
    }

    private func adopt(_ new: ClubCredentials) async throws {
        guard !retired, !Task.isCancelled else { throw CancellationError() }
        try keychain.save(new)
        if account?.id != new.account.id {
            lastPosition = [:]
            lastChapter = [:]
            lastSent = [:]
        }
        credentials = new
        clubSummaries = []
        profile = nil
        account = new.account
        storageError = nil
        local = loadLocal(accountID: new.account.id)
        scheduleFlush()
        updatePlaybackObservation()
        try? await refreshAccount()
    }

    func refreshAccount() async throws {
        let me: ClubAccountProfile = try await request("me")
        guard var credentials, me.id == credentials.account.id else { return }
        profile = me
        let updated = ClubAccount(id: me.id, name: me.name, username: me.username)
        guard updated != credentials.account else { return }
        credentials.account = updated
        try keychain.save(credentials)
        self.credentials = credentials
        account = updated
    }

    /// Recovery-only profiles keep their key; password profiles drop it once saved, so it can't bypass password proof.
    func acknowledgeRecoveryKey() throws {
        guard hasPassword, var credentials, credentials.recoveryKey != nil else { return }
        credentials.recoveryKey = nil
        try keychain.save(credentials)
        self.credentials = credentials
    }

    func setPassword(username: String?, password: String, proof: ClubIdentityProof?) async throws {
        try await refreshDiscovery()
        guard discovery?.supportsPasswords == true else {
            throw ClubsResponseError(status: 400, message: "This server doesn’t offer password sign-in.", code: "passwords_unavailable")
        }
        let _: ClubsAPI.OK = try await request("me/password", method: "PUT",
                                               body: CredentialChange(password: password, username: username, proof: proof))
        try await refreshAccount()
    }

    func rotateRecoveryKey(proof: ClubIdentityProof?) async throws {
        let result: ClubsAPI.Recovery = try await request("me/recovery", method: "POST", body: CredentialChange(proof: proof))
        guard var credentials else { return }
        credentials.recoveryKey = result.recoveryKey
        try keychain.save(credentials)
        self.credentials = credentials
    }

    func endOtherSessions() async throws {
        let _: ClubsAPI.OK = try await request("me/sessions", method: "DELETE")
    }

    func signOut() async throws {
        do {
            let _: ClubsAPI.OK = try await request("me/session", method: "DELETE")
        } catch let error as ClubsResponseError where error.status == 401 {}
        await removeAllReminders()
        clearSession(removingLocalState: false)
        try removeSavedSignIn()
    }

    func deleteAccount(proof: ClubIdentityProof?) async throws {
        let _: ClubsAPI.OK = try await request("me", method: "DELETE", body: CredentialChange(proof: proof))
        await removeAllReminders()
        clearSession(removingLocalState: true)
        try removeSavedSignIn()
    }

    /// The server session has already ended, so a surviving item stays reported until signOut() is retried or the server is forgotten.
    private func removeSavedSignIn() throws {
        do {
            try keychain.remove()
            storageError = nil
        } catch {
            storageError = error.localizedDescription
            throw error
        }
    }

    private func clearSession(removingLocalState: Bool) {
        if let account, removingLocalState { defaults.removeObject(forKey: storageKey + "." + account.id) }
        credentials = nil
        clubSummaries = []
        account = nil
        profile = nil
        local = LocalState()
        playbackObservation = nil
        lastPosition = [:]
        lastChapter = [:]
        lastSent = [:]
        worker?.cancel()
        worker = nil
    }

    func removeAllReminders() async {
        let center = UNUserNotificationCenter.current()
        let pending = await center.pendingNotificationRequests().filter { $0.identifier.hasPrefix(notificationPrefix) }
        center.removePendingNotificationRequests(withIdentifiers: pending.map(\.identifier))
    }

    /// Retires the store first; throws before erasing saved state if the Keychain item can't be removed.
    func forgetLocally() throws {
        retire()
        try keychain.remove()
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix(storageKey + ".") {
            if !key.dropFirst(storageKey.count + 1).contains(".") { defaults.removeObject(forKey: key) }
        }
        clearSession(removingLocalState: true)
    }

    func inviteLink(for invite: ClubInvite) -> ClubInvitationLink {
        ClubInvitationLink(origin: origin, clubCode: invite.code)
    }

    func shareText(for invite: ClubInvite) -> String {
        // The envemedia.com page forwards only a code, so it can only serve the build-configured instance.
        if origin == ClubOrigin.buildDefault, origin.isEncrypted {
            var page = URLComponents()
            page.scheme = "https"
            page.host = "envemedia.com"
            page.path = "/books/clubs/join/"
            page.fragment = "code=\(invite.code)"
            if let url = page.url { return "Join my Enve book club: \(url.absoluteString)\nInvite code: \(invite.displayCode)" }
        }
        var lines = ["Join my Enve book club on \(origin.displayHost): \(inviteLink(for: invite).url.absoluteString)"]
        if discovery?.supportsBrowser == true { lines.append("In a web browser: \(origin.string)/#join=\(invite.code)") }
        lines.append("Invite code: \(invite.displayCode)")
        return lines.joined(separator: "\n")
    }

    func request<Value: Decodable>(
        _ path: String,
        method: String = "GET",
        body: (any Encodable)? = nil,
        query: [URLQueryItem] = []
    ) async throws -> Value {
        try await authenticated { token in
            try await api.request(path, method: method, token: token, body: body, query: query)
        }
    }

    private func authenticated<Value>(_ operation: @MainActor (String) async throws -> Value) async throws -> Value {
        guard !retired else { throw CancellationError() }
        guard let credentials, account != nil else { throw ClubsResponseError(status: 401, message: "Sign in to Clubs.") }
        do {
            let result = try await operation(credentials.token)
            guard !retired, !Task.isCancelled, account != nil,
                  self.credentials?.token == credentials.token else { throw CancellationError() }
            return result
        } catch let error as ClubsResponseError where error.status == 401 {
            if self.credentials?.token == credentials.token {
                clubSummaries = []
                account = nil
                profile = nil
                playbackObservation = nil
            }
            throw error
        }
    }

    func refreshClubs() async throws {
        clubRefreshVersion += 1
        let version = clubRefreshVersion
        let summaries: [ClubSummary] = try await request("clubs")
        if version == clubRefreshVersion { clubSummaries = summaries }
        try? await refreshAccount()
    }

    func change(_ path: String, method: String = "PUT", body: (any Encodable)? = nil) async throws {
        let _: ClubsAPI.OK = try await request(path, method: method, body: body)
    }

    func downloadHostedCopy(
        _ hostedCopy: ClubHostedCopy,
        clubID: String,
        read: ClubReadDetails,
        session: ProfileSession,
        progress: (ClubHostedCopyDownloadProgress) -> Void
    ) async throws -> Book {
        let files = hostedCopy.files.sorted { $0.index < $1.index }
        let isAudio = hostedCopy.format == "audiobook"
        guard UUID(uuidString: clubID) != nil, UUID(uuidString: read.read.id) != nil,
              UUID(uuidString: hostedCopy.id) != nil, let firstIndex = files.first?.index, (0...1).contains(firstIndex),
              isAudio || hostedCopy.format == "ebook" && files.count == 1 else {
            throw invalidHostedCopy
        }
        for (index, file) in files.enumerated() {
            let pathExtension = (file.name as NSString).pathExtension.lowercased()
            let supported = isAudio
                ? AudiobookFormat.from(fileExtension: pathExtension) != nil
                : EbookFormat.from(fileExtension: pathExtension) != nil
            guard firstIndex + index == file.index,
                  (1...ImportLimits.maxImportedMediaFileBytes).contains(file.bytes),
                  file.name.utf8.count <= 240, !file.name.hasPrefix("."),
                  file.name.rangeOfCharacter(from: .controlCharacters.union(CharacterSet(charactersIn: "/\\"))) == nil,
                  !file.contentType.isEmpty, file.contentType.utf8.count <= 127,
                  file.contentType.rangeOfCharacter(from: .controlCharacters) == nil,
                  supported else { throw invalidHostedCopy }
        }

        let fileManager = FileManager.default
        let directory = fileManager.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try fileManager.createDirectory(at: directory, withIntermediateDirectories: false)
        defer { try? fileManager.removeItem(at: directory) }

        let readID = read.read.id
        let base = "clubs/\(clubID)/reads/\(readID)"
        let accountID = account?.id
        let downloaded: [URL] = try await authenticated { token in
            var result: [URL] = []
            for file in files {
                try Task.checkCancellation()
                progress(.downloading(completed: result.count, total: files.count))
                // The local importer sorts audio files by filename.
                let name = files.count > 1 ? String(format: "%09d ", file.index) + file.name : file.name
                let destination = directory.appendingPathComponent(name)
                try await api.download("\(base)/copy/\(hostedCopy.id)/files/\(file.index)", token: token, file: file, destination: destination)
                result.append(destination)
            }
            return result
        }

        var fresh: ClubReadDetails = try await request(base)
        guard account?.id == accountID, !session.isRetired else { throw CancellationError() }
        progress(.importing)
        let urls: [URL]
        var audioDestination: URL?
        var didImportAudio = false
        defer {
            if let audioDestination, !didImportAudio {
                try? fileManager.removeItem(at: audioDestination)
            }
        }
        if isAudio {
            let editionID = String(UUID().uuidString.prefix(12))
            let title = "\(audioImportComponent(hostedCopy.title, fallback: fresh.read.title)) (Club Copy \(editionID))"
            let author = audioImportComponent(fresh.read.author ?? "", fallback: "Unknown Author")
            let metadata = LocalBookMetadata(title: title, author: author)
            let encoder = JSONEncoder()
            encoder.dateEncodingStrategy = .iso8601
            try encoder.encode(metadata).write(to: directory.appendingPathComponent("metadata.json"))

            let parent = session.storage.documentsDirectory.appendingPathComponent("Individual_Audiobooks", isDirectory: true)
                .appendingPathComponent(author, isDirectory: true)
            try fileManager.createDirectory(at: parent, withIntermediateDirectories: true)
            let destination = parent.appendingPathComponent(title, isDirectory: true)
            try fileManager.createDirectory(at: destination, withIntermediateDirectories: false)
            audioDestination = destination
            urls = [directory]
        } else {
            urls = downloaded
        }
        let imported = try await session.engine.sources.importFiles(urls: urls, mode: .groupByFolder)
        guard let book = imported.first else {
            throw ClubsResponseError(status: 422, message: "Enve could not import the club copy. Check your free storage or ask the host to try another file.")
        }
        didImportAudio = isAudio
        try Task.checkCancellation()
        guard !retired, account?.id == accountID, !session.isRetired else { throw CancellationError() }
        if let previous = copy(for: readID), previous.bookID != book.uniqueId,
           fresh.read.closedAt == nil, fresh.sharing?.epoch != nil {
            try await setSharing(clubID: clubID, readID: readID, enabled: false, presence: false)
            fresh = try await request(base)
        }
        link(book, clubID: clubID, read: fresh)
        return book
    }

    private var invalidHostedCopy: ClubsResponseError {
        ClubsResponseError(status: 422, message: "This club copy has an unsupported file listing. Ask the host to try another file.")
    }

    private func audioImportComponent(_ name: String, fallback: String) -> String {
        let invalid = CharacterSet.controlCharacters.union(CharacterSet(charactersIn: ":/\\?%*|\"<>"))
        for value in [name, fallback] {
            let shortened = String(decoding: value.utf8.prefix(192), as: UTF8.self)
            let component = shortened.components(separatedBy: invalid).joined(separator: "_").clubTrimmed
            if !component.isEmpty && !component.hasPrefix(".") { return component }
        }
        return "Club Book"
    }

    func copy(for readID: String) -> ClubCopy? { local.copies[readID] }
    func linkedCopies(for book: Book) -> [ClubCopy] { local.copies.values.filter { $0.bookID == book.uniqueId } }

    func link(_ book: Book, clubID: String, read: ClubReadDetails) {
        let readID = read.read.id
        let previous = local.copies[readID]
        if previous?.bookID != book.uniqueId {
            local.pending.removeValue(forKey: readID)
            lastPosition.removeValue(forKey: readID)
            lastChapter.removeValue(forKey: readID)
        }
        var copy = ClubCopy(clubID: clubID, readID: readID, bookID: book.uniqueId,
                            sharing: read.read.closedAt == nil ? read.sharing : nil)
        updateCheckpoints(&copy, book: book, checkpoints: read.checkpoints)
        local.copies[readID] = copy
        save()
        updatePlaybackObservation()
    }

    func syncSettings(with read: ClubReadDetails, clubID: String, book: Book?) async {
        if let book, var copy = local.copies[read.read.id] {
            if copy.sharing?.epoch != read.sharing?.epoch {
                local.pending.removeValue(forKey: read.read.id)
                lastPosition.removeValue(forKey: read.read.id)
                lastChapter.removeValue(forKey: read.read.id)
            }
            copy.sharing = read.read.closedAt == nil ? read.sharing : nil
            updateCheckpoints(&copy, book: book, checkpoints: read.checkpoints)
            local.copies[read.read.id] = copy
            save()
        }
        if local.reminders.contains(clubID), read.read.closedAt == nil {
            await replaceReminders(clubID: clubID, read: read)
        }
    }

    func setSharing(clubID: String, readID: String, enabled: Bool, presence: Bool) async throws {
        let sharing: ClubSharing = try await request("clubs/\(clubID)/reads/\(readID)/sharing", method: "PUT",
                                                     body: ["enabled": enabled, "presence": presence])
        local.copies[readID]?.sharing = sharing.epoch == nil ? nil : sharing
        local.pending.removeValue(forKey: readID)
        lastPosition.removeValue(forKey: readID)
        lastChapter.removeValue(forKey: readID)
        save()
        updatePlaybackObservation()
    }

    func unlink(clubID: String, readID: String) async throws {
        try await setSharing(clubID: clubID, readID: readID, enabled: false, presence: false)
        local.copies.removeValue(forKey: readID)
        save()
    }

    func removeLocalClub(_ clubID: String) async {
        clubRefreshVersion += 1
        clubSummaries.removeAll { $0.id == clubID }
        for copy in local.copies.values.filter({ $0.clubID == clubID }) {
            local.copies.removeValue(forKey: copy.readID)
            local.pending.removeValue(forKey: copy.readID)
            lastPosition.removeValue(forKey: copy.readID)
            lastChapter.removeValue(forKey: copy.readID)
            lastSent.removeValue(forKey: copy.readID)
        }
        local.reminders.remove(clubID)
        await clearReminders(clubID: clubID)
        save()
    }

    func sharesProgress(for book: Book) -> Bool {
        account != nil && local.copies.values.contains { $0.bookID == book.uniqueId && $0.sharing?.epoch != nil }
    }

    func record(book: Book, fraction: Double, at date: Date = .now, active: Bool,
                audioDuration: TimeInterval? = nil, chapter: String? = nil, chapterOrder: [String] = []) {
        guard account != nil, !retired, fraction.isFinite else { return }
        let fraction = min(max(fraction, 0), 1)
        var changed = false
        for copy in local.copies.values where copy.bookID == book.uniqueId {
            guard let epoch = copy.sharing?.epoch else { continue }
            let previous = lastPosition[copy.readID]
            guard previous.map({ date > $0.observedAt }) ?? true else { continue }
            let active = active && copy.sharing?.presence == true
            let update = ClubProgressUpdate(epoch: epoch, fraction: fraction, observedAt: date, active: active)
            lastPosition[copy.readID] = update
            let existing = local.pending[copy.readID]
            var completion = existing?.completedCheckpointID
            var crossed: String?
            if let previous, let audioDuration, audioDuration.isFinite, audioDuration > 0 {
                let elapsed = date.timeIntervalSince(previous.observedAt)
                let advanced = (fraction - previous.fraction) * audioDuration
                if elapsed < 120, advanced > 0, advanced <= elapsed * 4 + 3 {
                    crossed = copy.checkpointOrder.last { id in
                        copy.checkpointEnds[id].map { previous.fraction < $0 && fraction >= $0 } ?? false
                    }
                }
            }
            if let chapter {
                let current = Self.chapterKey(chapter)
                if let previous = lastChapter[copy.readID], previous != current,
                   let index = chapterOrder.firstIndex(of: previous), chapterOrder.lastIndex(of: previous) == index,
                   chapterOrder.indices.contains(index + 1), chapterOrder[index + 1] == current,
                   chapterOrder.firstIndex(of: current) == chapterOrder.lastIndex(of: current) {
                    crossed = copy.checkpointOrder.last { copy.checkpointKeys[$0] == previous }
                }
                lastChapter[copy.readID] = current
            }
            if let crossed, let rank = copy.checkpointOrder.firstIndex(of: crossed),
               rank > (completion.flatMap { copy.checkpointOrder.firstIndex(of: $0) } ?? -1) {
                completion = crossed
            }
            if let previous, fraction == previous.fraction, active == previous.active,
               (!active || date.timeIntervalSince(lastSent[copy.readID] ?? .distantPast) < 30),
               completion == existing?.completedCheckpointID { continue }
            local.pending[copy.readID] = Pending(update: update, completedCheckpointID: completion)
            changed = true
        }
        if changed { save(); scheduleFlush() }
    }

    private func updateCheckpoints(_ copy: inout ClubCopy, book: Book, checkpoints: [ClubCheckpoint]) {
        copy.checkpointOrder = checkpoints.map(\.id)
        copy.checkpointKeys = Dictionary(uniqueKeysWithValues: checkpoints.compactMap { checkpoint in
            let key = checkpoint.chapterKey ?? Self.chapterKey(checkpoint.label)
            return key.isEmpty ? nil : (checkpoint.id, key)
        })
        copy.checkpointEnds = [:]
        guard book.mediaType == .audiobook, let duration = book.duration, duration > 0,
              let chapters = book.chapters else { return }
        let chapterGroups = Dictionary(grouping: chapters, by: { Self.chapterKey($0.title) })
        var previousEnd = 0.0
        for checkpoint in checkpoints {
            guard let key = copy.checkpointKeys[checkpoint.id], let matches = chapterGroups[key], matches.count == 1,
                  let chapter = matches.first, chapter.end > previousEnd, chapter.end <= duration else { continue }
            copy.checkpointEnds[checkpoint.id] = chapter.end / duration
            previousEnd = chapter.end
        }
    }

    static func chapterKey(_ title: String) -> String {
        title.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .split(whereSeparator: { !$0.isLetter && !$0.isNumber }).joined(separator: " ")
    }

    private func scheduleFlush() {
        guard worker == nil, account != nil, !local.pending.isEmpty else { return }
        worker = Task { [weak self] in
            try? await Task.sleep(for: .seconds(4))
            guard let self, !Task.isCancelled else { return }
            await flush()
        }
    }

    private func flush() async {
        var shouldRetry = false
        for (readID, pending) in local.pending {
            guard !Task.isCancelled, !retired, account != nil else { break }
            guard let copy = local.copies[readID], copy.sharing?.epoch == pending.update.epoch else {
                local.pending.removeValue(forKey: readID)
                continue
            }
            if Date.now.timeIntervalSince(lastSent[readID] ?? .distantPast) < 25 { continue }
            let path = "clubs/\(copy.clubID)/reads/\(readID)"
            do {
                try await change(path + "/progress", body: pending.update)
                if let checkpointID = pending.completedCheckpointID,
                   local.copies[readID]?.sharing?.epoch == pending.update.epoch {
                    try await change(path + "/checkpoints/\(checkpointID)/complete", body: ["epoch": pending.update.epoch])
                }
                lastSent[readID] = .now
                if local.pending[readID]?.update.observedAt == pending.update.observedAt { local.pending.removeValue(forKey: readID) }
            } catch let error as ClubsResponseError where [400, 403, 404, 409].contains(error.status) {
                if local.pending[readID]?.update.epoch == pending.update.epoch {
                    local.pending.removeValue(forKey: readID)
                    if error.status != 400 { local.copies[readID]?.sharing = nil }
                }
            } catch {
                shouldRetry = true
            }
        }
        guard !Task.isCancelled, !retired else { return }
        save()
        worker = nil
        guard !retired, account != nil, !local.pending.isEmpty else { return }
        worker = Task { [weak self] in
            try? await Task.sleep(for: .seconds(shouldRetry ? 45 : 25))
            guard !Task.isCancelled else { return }
            await self?.flush()
        }
    }

    func remindersEnabled(clubID: String) -> Bool { local.reminders.contains(clubID) }

    func setReminders(_ enabled: Bool, clubID: String, read: ClubReadDetails) async throws {
        if enabled {
            let allowed = try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])
            guard allowed else { throw ClubsResponseError(status: 0, message: "Allow notifications in Settings to get reading reminders.") }
            local.reminders.insert(clubID)
            await replaceReminders(clubID: clubID, read: read)
        } else {
            local.reminders.remove(clubID)
            await clearReminders(clubID: clubID)
        }
        save()
    }

    private func replaceReminders(clubID: String, read: ClubReadDetails) async {
        guard let account else { return }
        await clearReminders(clubID: clubID)
        let completed = read.completed(by: account.id)
        let center = UNUserNotificationCenter.current()
        for checkpoint in read.checkpoints where !completed.contains(checkpoint.id) {
            guard let due = checkpoint.dueAt, due > .now else { continue }
            let content = UNMutableNotificationContent()
            content.title = "Book club checkpoint"
            content.body = "Your next reading checkpoint is coming up. Open Clubs to see the plan."
            let early = due.addingTimeInterval(-3600)
            let interval = max(1, (early > .now ? early : due).timeIntervalSinceNow)
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: interval, repeats: false)
            try? await center.add(UNNotificationRequest(identifier: "\(notificationPrefix)\(clubID).\(checkpoint.id)", content: content, trigger: trigger))
        }
    }

    private func clearReminders(clubID: String) async {
        let center = UNUserNotificationCenter.current()
        let prefix = notificationPrefix + clubID + "."
        let pending = await center.pendingNotificationRequests().filter { $0.identifier.hasPrefix(prefix) }
        center.removePendingNotificationRequests(withIdentifiers: pending.map(\.identifier))
    }

    private func save() {
        guard let account, let data = try? JSONEncoder().encode(local) else { return }
        defaults.set(data, forKey: storageKey + "." + account.id)
    }

    func retire() {
        retired = true
        clubSummaries = []
        worker?.cancel()
        worker = nil
        playbackObservation = nil
        api.invalidate()
    }
}
#endif
