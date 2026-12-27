import CloudKit
import Foundation
import Testing

@testable import enve

@MainActor
struct ServerConnectionCloudKitRecordTests {
    @Test func allLibrariesDoesNotCreateAnEmptyCloudKitField() {
        let record = ServerConnectionCloudKitSync.shared.makeRecord(for: connection())

        #expect(record["selectedLibraryIds"] == nil)
        #expect(record.changedKeys().contains("selectedLibraryIds"))
    }

    @Test func emptyLibrarySelectionUsesTheAllLibrariesRepresentation() {
        let record = ServerConnectionCloudKitSync.shared.makeRecord(for: connection(libraryIds: []))

        #expect(record["selectedLibraryIds"] == nil)
        #expect(record.changedKeys().contains("selectedLibraryIds"))
    }

    @Test func clearingASelectionDeletesTheFieldOnTheSameServerRecord() throws {
        var connection = connection(libraryIds: ["books", "audiobooks"])
        let selected = ServerConnectionCloudKitSync.shared.makeRecord(for: connection)
        let libraryIds = try #require(selected["selectedLibraryIds"] as? [String])
        #expect(Set(libraryIds) == ["books", "audiobooks"])

        connection.selectedLibraryIds = nil
        let cleared = ServerConnectionCloudKitSync.shared.makeRecord(for: connection)
        #expect(cleared.recordID == selected.recordID)
        #expect(cleared["selectedLibraryIds"] == nil)
        #expect(cleared.changedKeys().contains("selectedLibraryIds"))
    }

    @Test func homeAddressStaysLocalWhenConnectionsSync() throws {
        let pair = try #require(ServerAddresses(home: "http://books.local", remote: "https://books.example"))
        var local = connection()
        local.url = pair.home
        local.serverAddresses = pair
        let record = ServerConnectionCloudKitSync.shared.makeRecord(for: local)
        #expect(record["url"] as? String == pair.remote)

        var remote = connection()
        remote.id = local.id
        remote.url = pair.remote
        let store = ConnectionStore(connections: [local])
        ServerConnectionCloudKitSync.shared.applyPulledConnections([remote], to: store)
        #expect(store.connections.first?.url == pair.home)
        #expect(store.connections.first?.serverAddresses == pair)
    }

    @Test func unchangedCloudPullDoesNotSaveConnectionsAgain() {
        let first = connection()
        let second = connection(libraryIds: ["audiobooks"])
        var local = second
        local.isConnected = true
        local.lastVerified = Date()
        local.knownLibraryIds = ["audiobooks", "ebooks"]
        local.plexHomeUserId = "local-profile"
        let store = ConnectionStore(connections: [first, local])

        ServerConnectionCloudKitSync.shared.applyPulledConnections([second, first], to: store)

        #expect(store.saveCount == 0)
        #expect(store.connections == [first, local])
    }

    @Test func cloudPullAppliesEditsAndNewConnectionsWhilePreservingLocalState() {
        let localOnly = connection()
        let added = connection()
        var local = connection()
        local.lastVerified = Date()
        local.knownLibraryIds = ["books"]
        local.token = UUID().uuidString
        var edited = connection(libraryIds: ["books"])
        edited.id = local.id
        edited.name = "Renamed server"
        let store = ConnectionStore(connections: [local, localOnly])

        ServerConnectionCloudKitSync.shared.applyPulledConnections([added, edited], to: store)
        ServerConnectionCloudKitSync.shared.applyPulledConnections([edited, added], to: store)

        #expect(store.saveCount == 1)
        #expect(store.connections.map(\.id) == [local.id, localOnly.id, added.id])
        #expect(store.connections.first?.name == edited.name)
        #expect(store.connections.first?.selectedLibraryIds == edited.selectedLibraryIds)
        #expect(store.connections.first?.lastVerified == local.lastVerified)
        #expect(store.connections.first?.knownLibraryIds == local.knownLibraryIds)
        #expect(store.connections.first?.token == local.token)
    }

    private final class ConnectionStore: ProviderConnectionEditing {
        let isConfigurationAuthoritative = true
        private(set) var saveCount = 0
        var connections: [ServerConnection] {
            didSet { saveCount += 1 }
        }

        init(connections: [ServerConnection]) {
            self.connections = connections
        }
    }

    private func connection(libraryIds: Set<String>? = nil) -> ServerConnection {
        var connection = ServerConnection(
            name: "CloudKit fixture", url: "https://example.invalid", type: .audiobookshelf
        )
        connection.selectedLibraryIds = libraryIds
        return connection
    }
}
