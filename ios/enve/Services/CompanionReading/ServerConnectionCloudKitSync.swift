import CloudKit
import Combine
import Foundation
import Logging
import Observation

@MainActor
@Observable
final class ServerConnectionCloudKitSync {
    static let shared = ServerConnectionCloudKitSync()

    enum SyncStatus: Equatable {
        case idle
        case syncing
        case lastSyncedAt(Date)
        case error(String)
    }

    var isEnabled: Bool {
        get {
            if let stored = UserDefaults.standard.object(forKey: enabledKey) as? Bool {
                return stored
            }
#if os(tvOS)
            return true
#else
            return false
#endif
        }
        set {
            UserDefaults.standard.set(newValue, forKey: enabledKey)
            if newValue {
                Task { await syncNow() }
            } else {
                status = .idle
            }
        }
    }

    private(set) var status: SyncStatus = .idle

    private let container = CKContainer(identifier: "iCloud.com.enve.enve")
    private var database: CKDatabase { container.privateCloudDatabase }
    private let zoneID = CKRecordZone.ID(zoneName: "ServerConnections", ownerName: CKCurrentUserDefaultName)
    private let recordType = "ServerConnection"
    private let subscriptionID = "server-connections-changes"
    private let enabledKey = "ServerConnectionCloudKitSync.enabled"
    private let deletedKey = "ServerConnectionCloudKitSync.deletedConnectionIDs"

    private var zoneEnsured = false
    private var isSyncingNow = false

    private init() {}

    func bootstrap() async {
        guard isEnabled else { return }
        await ensureZone()
        await subscribeIfNeeded()
        await pullAll()
    }

    func syncNow() async {
        guard isEnabled, !isSyncingNow else { return }
        isSyncingNow = true
        defer { isSyncingNow = false }
        await bootstrap()
        guard case .lastSyncedAt = status else { return }
        await pushAll()
    }

    func pushChange(_ connection: ServerConnection) async {
        guard isEnabled else { return }
        await ensureZone()
        do {
            let record = makeRecord(for: connection)
            // A freshly built record carries no change tag, so only an all-keys save can replace an existing one.
            let (saveResults, _) = try await database.modifyRecords(saving: [record], deleting: [], savePolicy: .allKeys)
            if case .failure(let error) = saveResults[record.recordID] {
                throw error
            }
            status = .lastSyncedAt(Date())
        } catch {
            AppLogger.sync.warning("[CKSync] Failed to push \(connection.id): \(error.localizedDescription)")
            status = .error(error.localizedDescription)
        }
    }

    func deleteConnection(id: UUID) async {
        // Remembered even while sync is off: other devices keep re-pushing the record until they delete it too.
        deletedConnectionIDs.insert(id)
        guard isEnabled else { return }
        await deleteRecords(for: [id])
    }

    private func deleteRecords(for ids: [UUID]) async {
        let recordIDs = ids.map { CKRecord.ID(recordName: $0.uuidString, zoneID: zoneID) }
        do {
            let (_, deleteResults) = try await database.modifyRecords(saving: [], deleting: recordIDs)
            for (recordID, result) in deleteResults {
                if case .failure(let error) = result, (error as? CKError)?.code != .unknownItem {
                    AppLogger.sync.warning("[CKSync] Failed to delete \(recordID.recordName): \(error.localizedDescription)")
                }
            }
        } catch {
            AppLogger.sync.warning("[CKSync] Failed to delete \(ids.count) connection(s): \(error.localizedDescription)")
        }
    }

    private var deletedConnectionIDs: Set<UUID> {
        get {
            let stored = UserDefaults.standard.stringArray(forKey: deletedKey) ?? []
            return Set(stored.compactMap(UUID.init(uuidString:)))
        }
        set { UserDefaults.standard.set(newValue.map(\.uuidString), forKey: deletedKey) }
    }

    func pushAll() async {
        guard isEnabled else { return }
        await ensureZone()
        status = .syncing
        let connections = AppState.shared.providerConnections.connections
        for connection in connections {
            await pushChange(connection)
            if case .error = status { return }
        }
        if isEnabled { status = .lastSyncedAt(Date()) }
    }

    func pullAll() async {
        guard isEnabled else { return }
        status = .syncing
        do {
            var fetched: [CKRecord.ID: ServerConnection] = [:]
            var changeToken: CKServerChangeToken?
            while true {
                // Zone changes do not require a recordName query index.
                let page = try await database.recordZoneChanges(inZoneWith: zoneID, since: changeToken)
                for (recordID, result) in page.modificationResultsByID {
                    switch result {
                    case .success(let modification):
                        let record = modification.record
                        if record.recordType == recordType, let connection = makeConnection(from: record) {
                            fetched[recordID] = connection
                        }
                    case .failure(let error):
                        AppLogger.sync.warning("[CKSync] Record fetch failed: \(error.localizedDescription)")
                    }
                }
                for deletion in page.deletions {
                    fetched.removeValue(forKey: deletion.recordID)
                }
                changeToken = page.changeToken
                if !page.moreComing { break }
            }
            let deleted = deletedConnectionIDs
            guard isEnabled else { return }
            let resurrected = fetched.values.map(\.id).filter(deleted.contains)
            if !resurrected.isEmpty {
                await deleteRecords(for: resurrected)
            }
            applyPulledConnections(
                fetched.values.filter { !deleted.contains($0.id) },
                to: AppState.shared.providerConnections
            )
            status = .lastSyncedAt(Date())
        } catch {
            AppLogger.sync.warning("[CKSync] pullAll failed: \(error.localizedDescription)")
            status = .error(error.localizedDescription)
        }
    }

    private func ensureZone() async {
        guard !zoneEnsured else { return }
        do {
            let zone = CKRecordZone(zoneID: zoneID)
            _ = try await database.save(zone)
            zoneEnsured = true
        } catch let error as CKError where error.code == .serverRecordChanged || error.code == .zoneNotFound {

            zoneEnsured = true
        } catch {
            AppLogger.sync.warning("[CKSync] ensureZone failed: \(error.localizedDescription)")
        }
    }

    private func subscribeIfNeeded() async {
        do {

            let subscription = CKDatabaseSubscription(subscriptionID: subscriptionID)
            let notificationInfo = CKSubscription.NotificationInfo()
            notificationInfo.shouldSendContentAvailable = true
            subscription.notificationInfo = notificationInfo
            _ = try await database.save(subscription)
        } catch let error as CKError where error.code == .serverRejectedRequest {

        } catch {
            AppLogger.sync.warning("[CKSync] subscribe failed: \(error.localizedDescription)")
        }
    }

    func makeRecord(for connection: ServerConnection) -> CKRecord {
        connection.persistSecretsToSharedKeychain()

        let recordID = CKRecord.ID(recordName: connection.id.uuidString, zoneID: zoneID)
        let record = CKRecord(recordType: recordType, recordID: recordID)
        record["name"] = connection.name as CKRecordValue
        record["url"] = (connection.serverAddresses?.remote ?? connection.url) as CKRecordValue
        record["type"] = connection.type.rawValue as CKRecordValue
        if let username = connection.username { record["username"] = username as CKRecordValue }
        if let userId = connection.userId { record["userId"] = userId as CKRecordValue }
        if let rootPath = connection.rootPath { record["rootPath"] = rootPath as CKRecordValue }
        // A nil value clears an old selection without creating an untyped empty CloudKit array.
        if let libraryIds = connection.selectedLibraryIds, !libraryIds.isEmpty {
            record["selectedLibraryIds"] = Array(libraryIds) as CKRecordValue
        } else {
            record["selectedLibraryIds"] = nil
        }
        let publicCustomHeaders = connection.publicCustomHeadersForPersistence() ?? [:]
        if let data = try? JSONEncoder().encode(publicCustomHeaders) {
            record["customHeadersJSON"] = data as CKRecordValue
        }
        let secretHeaderNames = connection.allSecretCustomHeaderNames().sorted()
        if let data = try? JSONEncoder().encode(secretHeaderNames) {
            record["secretCustomHeaderNamesJSON"] = data as CKRecordValue
        }
        record["authMode"] = connection.authMode.rawValue as CKRecordValue
        if let komgaOAuthProviderId = connection.komgaOAuthProviderId {
            record["komgaOAuthProviderId"] = komgaOAuthProviderId as CKRecordValue
        }
        record["mtlsEnabled"] = (connection.mtlsEnabled ? 1 : 0) as CKRecordValue
        record["isArchived"] = (connection.isArchived ? 1 : 0) as CKRecordValue
        return record
    }

    private func makeConnection(from record: CKRecord) -> ServerConnection? {
        guard let uuid = UUID(uuidString: record.recordID.recordName),
            let name = record["name"] as? String,
            let url = record["url"] as? String,
            let typeRaw = record["type"] as? String,
            let type = ProviderType(rawValue: typeRaw)
        else { return nil }

        var connection = ServerConnection(
            id: uuid,
            name: name,
            url: url,
            type: type
        )
        connection.username = record["username"] as? String
        connection.userId = record["userId"] as? String
        connection.rootPath = record["rootPath"] as? String
        if let libraryIds = record["selectedLibraryIds"] as? [String], !libraryIds.isEmpty {
            connection.selectedLibraryIds = Set(libraryIds)
        }
        if let data = record["customHeadersJSON"] as? Data,
            let headers = try? JSONDecoder().decode([String: String].self, from: data)
        {
            connection.customHeaders = headers.isEmpty ? nil : headers
        }
        if let data = record["secretCustomHeaderNamesJSON"] as? Data,
            let headerNames = try? JSONDecoder().decode([String].self, from: data)
        {
            connection.secretCustomHeaderNames = Set(headerNames)
        } else if let headerNames = record["secretCustomHeaderNames"] as? [String] {
            connection.secretCustomHeaderNames = Set(headerNames)
        }
        if let modeRaw = record["authMode"] as? String,
            let mode = ConnectionAuthMode(rawValue: modeRaw)
        {
            connection.authMode = mode
        }
        connection.komgaOAuthProviderId = record["komgaOAuthProviderId"] as? String
        if let mtls = record["mtlsEnabled"] as? Int {
            connection.mtlsEnabled = (mtls != 0)
        }
        if let archived = record["isArchived"] as? Int {
            connection.isArchived = (archived != 0)
        }

        connection.hydrateSecretsFromSharedKeychain()

        return connection
    }

    func applyPulledConnections(_ fetched: [ServerConnection], to store: any ProviderConnectionEditing) {
        let existing = store.connections
        var remaining = Dictionary(fetched.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var merged = existing.map { local in
            guard let remote = remaining.removeValue(forKey: local.id) else { return local }
            return merge(remote, keepingDeviceStateFrom: local)
        }
        merged.append(contentsOf: remaining.values.sorted { $0.id.uuidString < $1.id.uuidString })
        guard merged != existing else { return }
        store.connections = merged
    }

    private func merge(_ remote: ServerConnection, keepingDeviceStateFrom local: ServerConnection) -> ServerConnection {
        var combined = remote
        if let addresses = local.serverAddresses, ServerAddresses.normalized(remote.url) == addresses.remote,
           remote.type == local.type, remote.username == local.username {
            combined.serverAddresses = addresses
            combined.url = local.url
        }
        combined.isConnected = local.isConnected
        combined.lastVerified = local.lastVerified
        combined.knownLibraryIds = local.knownLibraryIds
        combined.grimmoryOIDCRedirectURI = local.grimmoryOIDCRedirectURI
        combined.plexHomeUserId = local.plexHomeUserId
        combined.plexHomeUserName = local.plexHomeUserName
        combined.plexHomeUserThumb = local.plexHomeUserThumb
        combined.plexHomeUserIsManaged = local.plexHomeUserIsManaged
        if combined.token == nil { combined.token = local.token }
        if combined.password == nil { combined.password = local.password }
        if combined.plexHomeUserToken == nil { combined.plexHomeUserToken = local.plexHomeUserToken }
        if combined.plexOwnerToken == nil { combined.plexOwnerToken = local.plexOwnerToken }

        let secretHeaderNames = combined.allSecretCustomHeaderNames().union(local.allSecretCustomHeaderNames())
        combined.secretCustomHeaderNames = secretHeaderNames
        var headers = combined.customHeaders ?? [:]

        for headerName in secretHeaderNames where ServerConnection.headerValue(in: headers, for: headerName) == nil {
            guard let localValue = ServerConnection.headerValue(in: local.customHeaders, for: headerName) else {
                continue
            }
            ServerConnection.setHeaderValue(localValue, for: headerName, in: &headers)
        }

        combined.customHeaders = headers.isEmpty ? nil : headers
        return combined
    }
}
