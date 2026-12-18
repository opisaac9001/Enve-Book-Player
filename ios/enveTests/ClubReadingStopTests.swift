import Foundation
import Testing

@testable import enve

@MainActor
struct ClubReadingStopTests {
    private func makeDefaults() -> UserDefaults {
        let suite = "ClubReadingStopTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        return defaults
    }

    @Test func stopsAreScopedToProfileAndBookAndPersist() {
        let defaults = makeDefaults()
        let store = ClubReadingStopStore(defaults: defaults)
        let stop = ClubReadingStop(fraction: 0.5, label: "50%", pausesPlayback: true)
        store.set(stop, for: "book-a", profileID: "adult")

        #expect(store.stop(for: "book-a", profileID: "adult") == stop)
        #expect(store.stop(for: "book-a", profileID: "other") == nil)
        #expect(store.stop(for: "book-b", profileID: "adult") == nil)
        #expect(ClubReadingStopStore(defaults: defaults).stop(for: "book-a", profileID: "adult") == stop)

        store.set(nil, for: "book-a", profileID: "adult")
        #expect(ClubReadingStopStore(defaults: defaults).stop(for: "book-a", profileID: "adult") == nil)
    }

    @Test func fractionIsClamped() {
        let store = ClubReadingStopStore(defaults: makeDefaults())
        store.set(ClubReadingStop(fraction: 1.4, label: "End", pausesPlayback: false), for: "book", profileID: "adult")
        #expect(store.stop(for: "book", profileID: "adult")?.fraction == 1)
    }

    @Test func onlyContinuousForwardPlaybackReachesTheStop() {
        #expect(ClubReadingStop.reached(previous: 99.5, current: 100.2, stop: 100))
        #expect(!ClubReadingStop.reached(previous: 40, current: 160, stop: 100))
        #expect(!ClubReadingStop.reached(previous: 100.5, current: 101, stop: 100))
        #expect(!ClubReadingStop.reached(previous: 101, current: 99, stop: 100))
    }

    @Test func titlesPastTheStopAreConcealed() {
        let stop = ClubReadingStop(fraction: 0.25, label: "25%", pausesPlayback: true)
        #expect(!stop.conceals(0.25))
        #expect(stop.conceals(0.26))
    }
}
