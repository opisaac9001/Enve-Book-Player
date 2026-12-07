#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct ClubsConnectionStoreTests {
    private let profileID = "clubs-tests-\(UUID().uuidString)"
    private let discovery: ClubInstanceDiscovery

    init() throws {
        discovery = try ClubInstanceDiscovery.validated(Data(
            #"{"name":"Lab","protocol":"book-club","api":"/v1","registration":"invite","features":["password-accounts"]}"#.utf8))
    }

    private func withDefaults(_ body: (UserDefaults) async throws -> Void) async throws {
        let suiteName = "ClubsConnectionStoreTests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        try await body(defaults)
    }

    @Test func connectedInstancesAndSelectionPersistPerProfile() async throws {
        try await withDefaults { defaults in
            let home = try ClubOrigin(validating: "http://192.168.1.5:8794")
            let hosted = try ClubOrigin(validating: "https://clubs.example.com")
            let connections = ClubConnectionStore(profileID: profileID, defaults: defaults)
            #expect(connections.instances.isEmpty)
            #expect(connections.selected == nil)

            let first = connections.connect(home, discovery: discovery)
            connections.connect(hosted, discovery: discovery)
            #expect(connections.stores.map(\.origin) == [home, hosted])
            #expect(connections.selected?.origin == hosted)
            #expect(first.discovery == discovery)
            #expect(first.account == nil && !connections.hasSignedInInstance)
            connections.select(home)
            connections.retire()

            let restored = ClubConnectionStore(profileID: profileID, defaults: defaults)
            defer { restored.retire() }
            #expect(restored.instances.map(\.origin) == [home, hosted])
            #expect(restored.instances.allSatisfy { $0.discovery == discovery && $0.verifiedAt != nil })
            #expect(restored.selected?.origin == home)
        }
    }

    @Test func reconnectingAnInstanceKeepsOneStoreAndPersistsSelection() async throws {
        try await withDefaults { defaults in
            let origin = try ClubOrigin(validating: "https://clubs.example.com")
            let other = try ClubOrigin(validating: "http://192.168.1.5:8794")
            let connections = ClubConnectionStore(profileID: profileID, defaults: defaults)
            let first = connections.connect(origin, discovery: discovery)
            connections.connect(other, discovery: discovery)
            let second = connections.connect(origin, discovery: discovery)
            #expect(first === second)
            #expect(connections.instances.map(\.origin) == [origin, other])
            #expect(connections.selected === first)
            connections.retire()

            let restored = ClubConnectionStore(profileID: profileID, defaults: defaults)
            defer { restored.retire() }
            #expect(restored.selectedOrigin == origin)
        }
    }

    @Test func invitationLinksResolveOnlyToTheirInstance() async throws {
        try await withDefaults { defaults in
            let home = try ClubOrigin(validating: "http://192.168.1.5:8794")
            let other = try ClubOrigin(validating: "https://other.example.com")
            let connections = ClubConnectionStore(profileID: profileID, defaults: defaults)
            defer { connections.retire() }
            let legacy = ClubInvitationLink(origin: nil, clubCode: "ABCDEFGHJK")
            #expect(connections.store(for: legacy) == nil)

            let store = connections.connect(home, discovery: discovery)
            #expect(connections.store(for: legacy) === store)
            #expect(connections.store(for: ClubInvitationLink(origin: home, clubCode: "ABCDEFGHJK")) === store)
            #expect(connections.store(for: ClubInvitationLink(origin: other, clubCode: "ABCDEFGHJK")) == nil)

            connections.connect(other, discovery: discovery)
            #expect(connections.store(for: legacy) == nil)
        }
    }

    @Test func forgettingAnInstanceRemovesOnlyItsOwnState() async throws {
        try await withDefaults { defaults in
            let home = try ClubOrigin(validating: "http://192.168.1.5:8794")
            let hosted = try ClubOrigin(validating: "https://clubs.example.com")
            let connections = ClubConnectionStore(profileID: profileID, defaults: defaults)
            connections.connect(home, discovery: discovery)
            let forgotten = connections.connect(hosted, discovery: discovery)
            let own = "bookClubs.local.https://clubs.example.com.account-1"
            let lookalike = "bookClubs.local.https://clubs.example.com.evil.example.account-2"
            let neighbor = "bookClubs.local.\(home.string).account-3"
            for key in [own, lookalike, neighbor] { defaults.set(Data("{}".utf8), forKey: key) }

            try await connections.forget(hosted)
            await #expect(throws: CancellationError.self) { try await forgotten.refreshClubs() }
            #expect(connections.instances.map(\.origin) == [home])
            #expect(connections.store(for: hosted) == nil)
            #expect(connections.selected?.origin == home)
            #expect(defaults.object(forKey: own) == nil)
            #expect(defaults.object(forKey: lookalike) != nil)
            #expect(defaults.object(forKey: neighbor) != nil)
            connections.retire()

            let restored = ClubConnectionStore(profileID: profileID, defaults: defaults)
            defer { restored.retire() }
            #expect(restored.instances.map(\.origin) == [home])
        }
    }
}
#endif
