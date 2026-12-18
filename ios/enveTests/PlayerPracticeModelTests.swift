import Foundation
import Testing

@testable import enve

@MainActor
struct PlayerPracticeModelTests {
    private let chapters = [
        Chapter(id: "c1", start: 0, end: 600, title: "One", index: 0),
        Chapter(id: "c2", start: 600, end: 1200, title: "Two", index: 1),
        Chapter(id: "c3", start: 1200, end: 1800, title: "Three", index: 2),
    ]

    @Test func loopWrapsOnlyOutsideMarkedSpan() {
        var session = PlayerPracticeSession(bookStableId: "b", entryPosition: 900, entrySpeed: 1.5, rate: 1.5)
        session.markStart(100)
        session.markEnd(110)
        #expect(session.loop == 100...110)
        #expect(session.wrappedPosition(for: 105) == nil)
        #expect(session.wrappedPosition(for: 110) == 100)
        #expect(session.wrappedPosition(for: 50) == 100)
    }

    @Test func endBeforeStartIsRejectedAndRestartClearsStaleEnd() {
        var session = PlayerPracticeSession(bookStableId: "b", entryPosition: 0, entrySpeed: 1, rate: 1)
        session.markStart(200)
        session.markEnd(150)
        #expect(session.loopEnd == nil)
        session.markEnd(260)
        session.markStart(300)
        #expect(session.loopEnd == nil)
        #expect(session.loop == nil)
    }

    @Test func chapterStepsUseBoundariesAndTimeStepsClamp() {
        let starts = chapters.map(\.start)
        #expect(PlayerSkipStep.available(narration: nil, chapters: chapters, fallback: 15) == [.chapter, .seconds(15)])
        #expect(PlayerSkipStep.available(narration: nil, chapters: [], fallback: 15) == [.seconds(15)])
        #expect(PlayerSkipStep.target(from: 700, forward: true, step: .chapter, boundaries: starts, duration: 1800) == 1200)
        #expect(PlayerSkipStep.target(from: 700, forward: false, step: .chapter, boundaries: starts, duration: 1800) == 600)
        #expect(PlayerSkipStep.target(from: 601, forward: false, step: .chapter, boundaries: starts, duration: 1800) == 0)
        #expect(PlayerSkipStep.target(from: 10, forward: false, step: .seconds(15), boundaries: [], duration: 1800) == 0)
        #expect(PlayerSkipStep.target(from: 1795, forward: true, step: .seconds(15), boundaries: [], duration: 1800) == 1800)
    }

    @Test func sentenceAndParagraphStepsUseNarrationBoundaries() {
        let map = PlayerNarrationMap(sentences: [
            .init(start: 0, end: 4, paragraph: "a|1", text: "One."),
            .init(start: 4, end: 9, paragraph: "a|1", text: "Two."),
            .init(start: 9, end: 15, paragraph: "a|2", text: "Three."),
            .init(start: 15, end: 20, paragraph: nil, text: nil),
        ])
        #expect(PlayerSkipStep.available(narration: map, chapters: chapters, fallback: 15) == [.sentence, .paragraph, .chapter, .seconds(15)])
        #expect(map.paragraphs.map(\.start) == [0, 9])
        #expect(PlayerSkipStep.target(from: 5, forward: true, step: .sentence, boundaries: map.boundaries(for: .sentence), duration: 20) == 9)
        #expect(PlayerSkipStep.target(from: 6, forward: false, step: .sentence, boundaries: map.boundaries(for: .sentence), duration: 20) == 4)
        #expect(PlayerSkipStep.target(from: 4.5, forward: false, step: .sentence, boundaries: map.boundaries(for: .sentence), duration: 20) == 0)
        #expect(PlayerSkipStep.target(from: 5, forward: true, step: .paragraph, boundaries: map.boundaries(for: .paragraph), duration: 20) == 9)
        #expect(PlayerSkipStep.target(from: 13, forward: false, step: .paragraph, boundaries: map.boundaries(for: .paragraph), duration: 20) == 9)
        #expect(PlayerSkipStep.target(from: 11, forward: false, step: .paragraph, boundaries: map.boundaries(for: .paragraph), duration: 20) == 0)
        let timedOnly = PlayerNarrationMap(sentences: [.init(start: 0, end: 4, paragraph: nil, text: nil)])
        #expect(PlayerSkipStep.available(narration: timedOnly, chapters: [], fallback: 30) == [.sentence, .seconds(30)])
    }

    @Test func lastCompletedParagraphNeverIncludesTextPastSavedPoint() {
        let map = PlayerNarrationMap(sentences: [
            .init(start: 0, end: 4, paragraph: "a|1", text: "One."),
            .init(start: 4, end: 9, paragraph: "a|1", text: "Two."),
            .init(start: 9, end: 15, paragraph: "a|2", text: "Three."),
        ])
        #expect(map.lastCompletedParagraph(before: 12) == PlayerNarrationMap.Passage(start: 0, end: 9, text: "One. Two."))
        #expect(map.lastCompletedParagraph(before: 8) == nil)
        #expect(map.sentence(at: 10) == PlayerNarrationMap.Passage(start: 9, end: 15, text: "Three."))
        #expect(map.paragraph(at: 10)?.start == 9)

        let now = Date(timeIntervalSince1970: 100_000)
        let choices = PlayerResumePlanner.choices(
            savedPosition: 12,
            lastListened: now.addingTimeInterval(-PlayerResumePlanner.longBreak),
            now: now,
            chapters: [],
            sleep: nil,
            lastParagraph: map.lastCompletedParagraph(before: 12)
        )
        #expect(choices.first { $0.kind == .lastParagraph }?.excerpt == "One. Two.")
        #expect(choices.allSatisfy { $0.position <= 12 })
    }

    @Test func paragraphIndexGroupsSentencesByInnermostBlock() {
        let html = """
        <html><body><section><h1 id="t">Title</h1>
        <p><span id="s1">One.</span> <span id="s2">Two<br/>more.</span></p>
        <div><p id="s3">Three.</p><span id="s4">Loose.</span></div>
        <!-- <p id="ignored"> --><p data-id="x"><span xml:id="y">Four.</span></p></section></body></html>
        """
        let blocks = PlayerParagraphIndex.blocks(inHTML: html)
        #expect(blocks["s1"] != nil)
        #expect(blocks["s1"] == blocks["s2"])
        #expect(blocks["s3"] != blocks["s1"])
        #expect(blocks["s4"] != blocks["s3"])
        #expect(blocks["t"] != blocks["s1"])
        #expect(blocks["x"] == nil)
    }

    @Test func sleepRecoveryReportsWhereTheTimerStarted() {
        let state = SleepTimerState(
            isActive: false, isPaused: false, endDate: nil, remainingSeconds: 0,
            lastDurationMinutes: 30, lastEndedByExpiry: true,
            timerStartedDate: nil,
            timerFiredDate: Date(timeIntervalSince1970: 5000),
            timerFiredPosition: 1000,
            timerFiredBookId: "book"
        )
        let starts = [
            PlayerSleepStart(position: 200, date: Date(timeIntervalSince1970: 1000)),
            PlayerSleepStart(position: 700, date: Date(timeIntervalSince1970: 3000)),
            PlayerSleepStart(position: 1200, date: Date(timeIntervalSince1970: 6000)),
        ]
        let recovery = PlayerResumePlanner.sleepRecovery(state: state, bookIds: ["book"], bookmarks: [], sleepStarts: starts)
        #expect(recovery?.startedPosition == 700)
        #expect(recovery?.startedAt == Date(timeIntervalSince1970: 3000))
        let choices = PlayerResumePlanner.choices(
            savedPosition: 1100, lastListened: Date(), now: Date(), chapters: [], sleep: recovery
        )
        #expect(choices.map(\.kind) == [.savedPoint, .sleepStop, .sleepStart])
    }

    @Test func crowdedTimelineDropsWholeCategoriesButKeepsBookmarks() {
        var marks: [PlayerLandmark] = []
        for index in 0..<10 {
            let position = Double(index * 10)
            marks.append(PlayerLandmark(id: "b\(index)", kind: .bookmark, position: position))
            marks.append(PlayerLandmark(id: "n\(index)", kind: .note, position: position + 1))
            marks.append(PlayerLandmark(id: "s\(index)", kind: .sleepStart, position: position + 2))
        }
        let roomy = PlayerLandmarkLayout.visible(marks, in: 0...100, width: 400)
        #expect(roomy.count == 30)
        let tight = PlayerLandmarkLayout.visible(marks, in: 0...100, width: 160)
        #expect(Set(tight.map(\.kind)) == Set<PlayerLandmark.Kind>([.bookmark, .note]))
        let cramped = PlayerLandmarkLayout.visible(marks, in: 0...100, width: 40)
        #expect(Set(cramped.map(\.kind)) == Set<PlayerLandmark.Kind>([.bookmark]))
        #expect(PlayerLandmarkLayout.visible(marks, in: 0...25, width: 400).count == 9)
    }

    @Test func landmarksClassifyClipsNotesAndBookmarks() {
        let marks = [
            Bookmark(id: "a", bookId: "book", position: 10, title: "Plain", mediaType: .audiobook),
            Bookmark(id: "b", bookId: "book", position: 20, title: "Noted", note: "Remember", mediaType: .audiobook),
            Bookmark(id: "c", bookId: "book", position: 30, title: "Clip", mediaType: .audiobook),
            Bookmark(id: "d", bookId: "book", position: 0.4, title: "Ebook", mediaType: .ebook),
        ]
        let landmarks = PlayerLandmark.make(
            bookmarks: marks,
            clips: ["c": 28...40],
            sleepStarts: [PlayerSleepStart(position: 15, date: Date(timeIntervalSince1970: 0))]
        )
        #expect(landmarks.map(\.kind) == [.bookmark, .sleepStart, .note, .clip])
        #expect(landmarks.last?.position == 28)
        #expect(landmarks.last?.end == 40)
    }

    @Test func returnChoicesAppearOnlyAfterNarrationMovesOn() {
        #expect(PlayerReturnPlanner.destinations(held: 100, live: 102, browsing: true).map(\.kind) == [.live])
        #expect(PlayerReturnPlanner.destinations(held: 100, live: 160, browsing: true).map(\.kind) == [.held, .live])
        #expect(PlayerReturnPlanner.destinations(held: 100, live: 160, browsing: false).map(\.kind) == [.held])
        #expect(PlayerReturnPlanner.destinations(held: nil, live: 160, browsing: false).isEmpty)
    }

    @Test func listeningStoreKeepsHeldPlacesAndSleepStartsPerProfile() throws {
        let suite = "PlayerListeningStoreTests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = PlayerListeningStore(defaults: defaults)
        store.setHeldPosition(120, for: "book", profileID: "p1")
        for index in 0..<(PlayerListeningStore.sleepStartLimit + 2) {
            store.recordSleepStart(at: Double(index) * 60, date: Date(timeIntervalSince1970: Double(index)), for: "book", profileID: "p1")
        }
        store.recordSleepStart(at: 62, date: Date(timeIntervalSince1970: 99), for: "book", profileID: "p1")
        store.setLandmarkKind(.clip, visible: false, profileID: "p1")

        let reopened = PlayerListeningStore(defaults: defaults)
        #expect(reopened.heldPosition(for: "book", profileID: "p1") == 120)
        #expect(reopened.heldPosition(for: "book", profileID: "p2") == nil)
        #expect(reopened.sleepStarts(for: "book", profileID: "p1").count == PlayerListeningStore.sleepStartLimit)
        #expect(reopened.sleepStarts(for: "book", profileID: "p1").last?.position == 62)
        #expect(reopened.hiddenLandmarkKinds(profileID: "p1") == [.clip])
        #expect(reopened.hiddenLandmarkKinds(profileID: "p2").isEmpty)

        reopened.setHeldPosition(nil, for: "book", profileID: "p1")
        #expect(PlayerListeningStore(defaults: defaults).heldPosition(for: "book", profileID: "p1") == nil)
    }

    @Test func sleepRecoveryFindsNearestEarlierAudioBookmark() {
        let state = SleepTimerState(
            isActive: false, isPaused: false, endDate: nil, remainingSeconds: 0,
            lastDurationMinutes: 30, lastEndedByExpiry: true,
            timerStartedDate: Date(timeIntervalSince1970: 0),
            timerFiredDate: Date(timeIntervalSince1970: 1800),
            timerFiredPosition: 1000,
            timerFiredBookId: "book"
        )
        let marks = [
            Bookmark(id: "a", bookId: "book", position: 400, title: "Early", mediaType: .audiobook),
            Bookmark(id: "b", bookId: "book", position: 900, title: "Near", mediaType: .audiobook),
            Bookmark(id: "c", bookId: "book", position: 1100, title: "Later", mediaType: .audiobook),
            Bookmark(id: "d", bookId: "book", position: 0.95, title: "Ebook", mediaType: .ebook),
        ]
        let recovery = PlayerResumePlanner.sleepRecovery(state: state, bookIds: ["book"], bookmarks: marks)
        #expect(recovery?.stoppedPosition == 1000)
        #expect(recovery?.bookmarkPosition == 900)
        #expect(PlayerResumePlanner.sleepRecovery(state: state, bookIds: ["other"], bookmarks: marks) == nil)
    }

    @Test func choicesNeverPointAheadOfSavedPoint() {
        let now = Date(timeIntervalSince1970: 100_000)
        let sleep = PlayerSleepRecovery(startedAt: nil, stoppedAt: nil, stoppedPosition: 1500, bookmarkTitle: "Near", bookmarkPosition: 650)
        let choices = PlayerResumePlanner.choices(
            savedPosition: 1000,
            lastListened: now.addingTimeInterval(-PlayerResumePlanner.longBreak),
            now: now,
            chapters: chapters,
            sleep: sleep
        )
        #expect(choices.allSatisfy { $0.position <= 1000 })
        #expect(choices.map(\.kind) == [.savedPoint, .bookmark, .briefRewind, .chapterStart])
        #expect(choices.first { $0.kind == .briefRewind }?.position == 970)
        #expect(choices.first { $0.kind == .chapterStart }?.position == 600)
    }

    @Test func recentListeningOffersOnlySavedPoint() {
        let now = Date()
        let choices = PlayerResumePlanner.choices(
            savedPosition: 1000, lastListened: now.addingTimeInterval(-60), now: now, chapters: chapters, sleep: nil
        )
        #expect(choices.map(\.kind) == [.savedPoint])
    }
}
