import Foundation
import Testing

@testable import enve

@MainActor
struct StoryCompanionTests {
    @Test func listeningUsesOnlyCompletedLinesAndKeepsSixSentences() throws {
        let snapshot = StorySnapshot.listening(
            lines: [(0, 5, "First. Second. Third. Fourth. Fifth. Sixth. Seventh."), (6, 10, "Eighth."), (10, 13, "Secret.")],
            chapters: [Chapter(id: "1", start: 0, end: 6, title: "River"), Chapter(id: "2", start: 6, end: 40, title: "Bridge")],
            position: 11
        )
        #expect(snapshot.lastChapter?.chapter == "River")
        #expect(snapshot.passage == "Third. Fourth. Fifth. Sixth. Seventh. Eighth.")
        #expect(!snapshot.highlights.contains("Eighth"))
        #expect(!snapshot.sections.contains { $0.text.contains("Secret") })
    }

    @Test func oldBooksOfferReminderUntilFinished() {
        var book = Book(id: "paused", title: "Paused", duration: 100)
        book.currentTime = 30
        book.lastUpdate = Date(timeIntervalSinceNow: -73 * 3600)
        #expect(book.needsStoryReminder)
        book.isFinished = true
        #expect(!book.needsStoryReminder)
    }

    @Test func chatHidesBothSidesOfLaterExchangesWithoutDeletingThem() throws {
        var book = Book(id: UUID().uuidString, title: "Story", duration: 100)
        book.currentTime = 15
        let store = LibrarianConversationStore.shared
        defer { store.clear(bookStableId: book.stableId) }
        store.saveMessages([
            LibrarianMessage(role: .user, text: "Early", position: 12),
            LibrarianMessage(role: .user, text: "Later", position: 50),
            LibrarianMessage(role: .assistant, text: "Reply", position: 50),
            LibrarianMessage(role: .assistant, text: "Legacy")
        ], bookStableId: book.stableId)
        #expect(LibrarianChatModel(book: book).messages.map(\.text) == ["Early"])
        book.currentTime = 50
        #expect(LibrarianChatModel(book: book).messages.count == 3)
        book.currentTime = 100
        #expect(LibrarianChatModel(book: book).messages.count == 4)
    }

    @Test func onlyDirectEvidenceConnectsPeople() async throws {
        let sections = [
            StoryGuideSection(chapter: "Bridge", text: "Mara said hello to Otto. Otto waved. Mara asked Otto about his sister. Mara did not betray Otto. Mara rescued Otto?"),
            StoryGuideSection(chapter: "Storm", text: "Mara, also known as Wren, met her brother Otto. Wren rescued Otto from the river."),
            StoryGuideSection(chapter: "Home", text: "Otto is Mara’s brother. Otto nodded to Mara.")
        ]
        let initial = try await StoryEncyclopedia.build(Array(sections.prefix(1)))
        #expect(initial.allSatisfy { $0.connections.isEmpty })
        let entries = try await StoryEncyclopedia.build(sections)
        let mara = try #require(entries.first { $0.name == "Mara" })
        #expect(mara.aliases == ["Wren"])
        let link = try #require(mara.connections.first)
        #expect(link.name == "Otto")
        #expect(link.relationship == "Otto · brother of Mara")
        #expect(link.evidence?.chapter == "Home")
        #expect(link.event?.chapter == "Storm")
        #expect(link.event?.text.contains("rescued") == true)
        #expect(!mara.timeline.contains { $0.text.contains("hello") })
    }

    @Test func firstMeetingKeepsItsSettingWhenNewEvidenceArrives() async throws {
        let sections = [
            StoryGuideSection(chapter: "Errands", text: "It was Monday morning. Mara was looking for a gift. Mara met Otto at the store. He was stocking shelves. Otto waved."),
            StoryGuideSection(chapter: "River", text: "Mara and Otto met again at the dock. Otto is Mara’s brother. Mara rescued Otto.")
        ]
        let first = try await StoryEncyclopedia.build([sections[0]])
        let initial = try #require(first.first { $0.name == "Mara" }?.connections.first)
        #expect(initial.meeting?.text == "It was Monday morning. Mara was looking for a gift. Mara met Otto at the store. He was stocking shelves.")
        #expect(initial.relationship == nil)
        let later = try await StoryEncyclopedia.build(sections)
        let link = try #require(later.first { $0.name == "Otto" }?.connections.first)
        #expect(link.meeting == initial.meeting)
        #expect(link.relationship == "Otto · brother of Mara")
        #expect(link.action == "Mara rescued Otto")
    }

    @Test func meetingLinksThePairOnly() async throws {
        let scene = "On Monday, Mara first met Otto at Grey Market while buying bread."
        let entries = try await StoryEncyclopedia.build([StoryGuideSection(chapter: "Town", text: scene)])
        let mara = try #require(entries.first { $0.name == "Mara" })
        #expect(mara.connections.map(\.name) == ["Otto"])
        #expect(mara.connections.first?.meeting?.text == scene)
    }

    @Test func introductionInAStudyInScarletKeepsPriorContext() async throws {
        let location = "Near the further end a low arched passage branched away from it and led to the chemical laboratory."
        let work = "I’ve found it,” he shouted to my companion, running towards us with a test-tube in his hand."
        let introduction = "“Dr. Watson, Mr. Sherlock Holmes,” said Stamford, introducing us."
        let text = "\(location) \(work) \(introduction) Holmes replied. Oh! Oh! Mr. Holmes laughed."
        let entries = try await StoryEncyclopedia.build([.init(chapter: "Chapter I", text: text)])
        let profile = try #require(entries.first { $0.name == "Sherlock Holmes" })
        #expect(profile.aliases.contains("Holmes"))
        #expect(!entries.contains { ["Oh", "Dr", "Mr", "Holmes"].contains($0.name) })
        #expect(profile.connections.map(\.name) == ["Watson"])
        #expect(profile.connections.first?.meeting?.text == "\(location) … \(work) … \(introduction)")
    }

    @Test func pronounsRequireOneSubjectAndASetting() async throws {
        let context = "Mara went shopping on Monday. She met Otto at the store while buying bread."
        let entries = try await StoryEncyclopedia.build([.init(chapter: "Town", text: context)])
        #expect(entries.first { $0.name == "Mara" }?.connections.first?.meeting?.text == context)
        let unclear = "Mara and Ada went shopping on Monday. She met Otto at the store. Ada thought Mara rescued Otto."
        let ambiguous = try await StoryEncyclopedia.build([.init(chapter: "Town", text: unclear)])
        #expect(ambiguous.allSatisfy { $0.connections.isEmpty })
    }

    @Test func keepsDialogueDistinctFromAConfirmedRelationship() async throws {
        let dialogue = "“We are going to be the best of friends,” said Gilbert, jubilantly. “We were born to be good friends, Anne."
        let text = "Anne replied. Anne stood up. Gilbert laughed. Gilbert looked at her. \(dialogue)"
        let entries = try await StoryEncyclopedia.build([.init(chapter: "Chapter XXXVIII", text: text)])
        let link = try #require(entries.first { $0.name == "Anne" }?.connections.first)
        #expect(link.relationship == nil)
        #expect(link.event?.text == dialogue)
    }

    @Test func separatesChaptersAndSkipsEditorialSpoilers() {
        let body = "Preface\nThe ending is revealed here.\nCHAPTER I.\n" + String(repeating: "Mara walked home. ", count: 6)
            + "\nCHAPTER II.\nOtto arrived.\n*** END OF THE PROJECT GUTENBERG EBOOK ***"
        let sections = StoryChapters.sections("Volume", body)
        #expect(sections.map(\.chapter) == ["Chapter I.", "Chapter II."])
        #expect(!sections.contains { $0.text.contains("ending") })
        #expect(sections.last?.text == "Otto arrived.")
    }

    @Test func breakfastInPrideAndPrejudiceKeepsTimeAndPurpose() async throws {
        let scene = "ON Saturday morning Elizabeth and Mr. Collins met for breakfast a few minutes before the others appeared; and he took the opportunity of paying the parting civilities which he deemed indispensably necessary."
        let entries = try await StoryEncyclopedia.build([.init(chapter: "Rosings", text: scene)])
        let link = try #require(entries.first { $0.name == "Elizabeth" }?.connections.first)
        #expect(link.name == "Collins")
        #expect(link.meeting?.text == scene)
        #expect(link.relationship == nil)
    }
}
