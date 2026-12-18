import Foundation
import Testing

@testable import enve

@MainActor
struct SettingsNavigationTests {
    @Test func everyDestinationHasOneEntry() {
        #expect(Set(SettingsSearchItem.all.map(\.destination)) == Set(SettingsSearchDestination.allCases))
        #expect(SettingsSearchItem.all.count == SettingsSearchDestination.allCases.count)
    }

    @Test func settingsAliases() {
        let examples: [(String, SettingsSearchDestination)] = [
            ("dark mode", .appearance), ("player background", .appearance),
            ("KoKoRo", .narratorModels), ("auto-download", .storage),
            ("QR transfer", .settingsBackup), ("book sync", .bookSync),
            ("bionic reading", .readerDefaults), ("librarian", .librarian),
            ("External services", .externalServices), ("Move your podcasts", .podcastTransfer)
        ]
        for (query, expected) in examples {
            #expect(SettingsSearchItem.matches(query, owner: true, clubs: true).contains { $0.destination == expected })
        }
    }

    @Test func ownerAndClubRestrictionsApplyToSearch() {
        let restricted: [SettingsSearchDestination] = [
            .sync, .metadataKeys, .settingsBackup, .koReader, .hardcover, .obsidian, .librarian, .bookClubs
        ]
        for item in SettingsSearchItem.all where restricted.contains(item.destination) {
            let results = SettingsSearchItem.matches(item.title, owner: false, clubs: false)
            #expect(!results.contains { $0.destination == item.destination })
        }
        #expect(SettingsSearchItem.matches("Book clubs", owner: false, clubs: true).contains { $0.destination == .bookClubs })
    }

    @Test func playerBackgroundPrefersTheAppearanceChoiceAndReadsOlderBackups() throws {
        let decoder = JSONDecoder()
        let old = try decoder.decode(UserPreferences.self, from: Data(#"{"useBlurredPlayerBackground":false}"#.utf8))
        #expect(old.playerBackgroundStyle == .solid)
        let both = try decoder.decode(UserPreferences.self, from: Data(#"{"playerBackgroundStyle":"solid","useBlurredPlayerBackground":true}"#.utf8))
        #expect(both.playerBackgroundStyle == .solid)
        let saved = try JSONEncoder().encode(both)
        #expect(try decoder.decode(UserPreferences.self, from: saved).playerBackgroundStyle == .solid)
        #expect(!String(decoding: saved, as: UTF8.self).contains("useBlurredPlayerBackground"))
    }
}
