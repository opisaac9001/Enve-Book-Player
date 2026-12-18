import Foundation
import Testing

@testable import enve

@MainActor
struct StartupReopenPreferencesTests {
    private let ebook = Book(id: "startup-ebook", title: "Startup", mediaType: .ebook, providerId: UUID(), libraryId: "tests")
    private let audiobook = Book(id: "startup-audiobook", title: "Startup", providerId: UUID(), libraryId: "tests")

    private func makeDefaults() -> UserDefaults {
        UserDefaults(suiteName: "StartupReopenPreferencesTests.\(UUID().uuidString)")!
    }

    private func target(
        last: Book,
        counterpart: Book?,
        format: StartupReopenFormat,
        readable: Set<String>,
        restored: String?
    ) -> StartupReopenTarget? {
        StartupReopenPreferences.target(
            lastOpened: last,
            counterpart: counterpart,
            format: format,
            canRead: { readable.contains($0.stableId) },
            canPresentPlayer: { $0.stableId == restored }
        )
    }

    @Test func defaultsToDisabledLastUsed() {
        let preferences = StartupReopenPreferences(defaults: makeDefaults())
        #expect(!preferences.isEnabled)
        #expect(preferences.format == .lastUsed)
    }

    @Test func persistsPerDefaultsDomain() {
        let defaults = makeDefaults()
        let preferences = StartupReopenPreferences(defaults: defaults)
        preferences.isEnabled = true
        preferences.format = .audiobook

        let reloaded = StartupReopenPreferences(defaults: defaults)
        #expect(reloaded.isEnabled)
        #expect(reloaded.format == .audiobook)
        #expect(!StartupReopenPreferences(defaults: makeDefaults()).isEnabled)
    }

    @Test func lastUsedFormatWinsWhenAvailable() {
        let result = target(
            last: ebook, counterpart: audiobook, format: .lastUsed,
            readable: [ebook.stableId], restored: audiobook.stableId
        )
        #expect(result == .reader(ebook))
    }

    @Test func preferredFormatOverridesLastUsed() {
        let audio = target(
            last: ebook, counterpart: audiobook, format: .audiobook,
            readable: [ebook.stableId], restored: audiobook.stableId
        )
        #expect(audio == .player(audiobook))

        let reader = target(
            last: audiobook, counterpart: ebook, format: .ebook,
            readable: [ebook.stableId], restored: audiobook.stableId
        )
        #expect(reader == .reader(ebook))
    }

    @Test func fallsBackWhenPreferredFormatIsUnavailable() {
        let result = target(
            last: audiobook, counterpart: ebook, format: .ebook,
            readable: [], restored: audiobook.stableId
        )
        #expect(result == .player(audiobook))
    }

    @Test func audiobookRequiresTheRestoredPlayerBook() {
        let result = target(
            last: audiobook, counterpart: nil, format: .audiobook,
            readable: [], restored: "another-book"
        )
        #expect(result == nil)
    }

    @Test func readAloudBookOpensInTheReader() {
        let readAloud = Book(
            id: "startup-read-aloud", title: "Startup", readAloudSourceStableId: ebook.stableId,
            providerId: UUID(), libraryId: "tests"
        )
        let result = target(
            last: readAloud, counterpart: nil, format: .audiobook,
            readable: [readAloud.stableId], restored: nil
        )
        #expect(result == .reader(readAloud))
    }

    @Test func unsettledAttemptSkipsOneLaunch() {
        let defaults = makeDefaults()
        let first = StartupReopenPreferences(defaults: defaults)
        #expect(first.beginAttempt(stableId: ebook.stableId))

        let relaunch = StartupReopenPreferences(defaults: defaults)
        #expect(!relaunch.beginAttempt(stableId: ebook.stableId))
        #expect(relaunch.beginAttempt(stableId: ebook.stableId))
        relaunch.finishAttempt()
        #expect(StartupReopenPreferences(defaults: defaults).beginAttempt(stableId: ebook.stableId))
    }
}
