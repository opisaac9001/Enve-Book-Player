import Foundation
import Testing

@testable import enve

struct LibrarianEvidenceTests {
    private func excerpts(_ text: String, _ question: String) throws -> String {
        try LibrarianEvidence.select([text], question: question).map(\.text).joined(separator: "\n")
    }

    @Test func settingQuestionsRetrieveWhereTheStoryHappens() throws {
        let lines = ["Mara lived in Halewick.", "Mara studied at Stonebridge Academy in Halewick.",
                     "They dreamed of living in Berlin.", "He headed back to take census ledgers home."]
        for question in ["Where does this book take place?", "Where is the story set?", "What’s the setting?"] {
            let sources = try LibrarianEvidence.select(lines, question: question).map(\.source)
            #expect(sources.contains(1))
            #expect(!sources.contains(2))
            #expect(!sources.contains(3))
        }
        #expect(try excerpts(lines[3], "Where does this book take place?").isEmpty)
        #expect(LibrarianEvidence.intent("Where did Mara meet Otto?") == .question)
    }

    @Test func expandsPlaceNamesAndSeparatesOffstageReports() throws {
        let passages = [
            "Mara passed the old buildings of Stonebridge Academy.",
            "All the students at Stonebridge gathered on the lawns of Stonebridge Academy.",
            "They say he spent the last two years fighting in Earlswood.",
            "They asked what was happening in Earlswood."
        ]
        let places = try StorySetting.places(in: passages)
        #expect(places.map(\.name) == ["Stonebridge Academy"])
        #expect(StorySetting.supports("The story takes place at Stonebridge Academy.", places: places, citing: passages))
        #expect(!StorySetting.supports("The story takes place in Earlswood.", places: places, citing: passages))
    }

    @Test func generatedAnswersCannotInventNamesOrMeetingDetails() {
        let evidence = ["Mara met Otto at the store on Monday while buying bread."]
        #expect(LibrarianEvidence.supported("Mara met Otto on Monday.", by: evidence))
        #expect(!LibrarianEvidence.supported("Mara met Felix at the store on Monday while buying bread.", by: evidence))
        #expect(!LibrarianEvidence.supported("Mara met Otto at the store on Friday.", by: evidence))
        #expect(!LibrarianEvidence.supported("Mara met Otto at the station on Monday.", by: evidence))
        #expect(!LibrarianEvidence.supported("ZORBAX", by: evidence))
    }

    @Test @MainActor func unsupportedAnswerKeepsTheReasonBetweenCitedLines() throws {
        let evidence = ["Matthew went to Bright River.", "A boy from the orphan asylum was arriving by train.", "Matthew went to meet him."]
            .enumerated().map { LibrarianReadingCitation(id: $0.offset + 1, excerpt: $0.element, locatorJSON: "source") }
        let answer = try EnveLibrarianService.validatedReadingAnswer(
            #"{"answer":"Matthew went to collect a parcel.","sources":[1,3]}"#, evidence: evidence
        )
        #expect(answer.text.contains("orphan asylum"))
        #expect(answer.citations == evidence)
    }

    @Test func questionsUseWholeWordsAndRejectUnknownPeople() throws {
        let text = "Mara said good morning. Alan was a doctor. The lantern was hidden in the gallery."
        #expect(try excerpts(text, "Who is Alan?").contains("doctor"))
        #expect(try excerpts(text, "Who is Lan?").isEmpty)
        #expect(try excerpts(text, "Where did Zorbax hide the lantern?").isEmpty)
        #expect(try excerpts(text, "How did Zorbax meet Mara?").isEmpty)
    }

    @Test func answersKeepTheExplanationAndTheReply() throws {
        let scene = "Matthew went to Bright River. We’re getting a little boy from an orphan asylum in Nova Scotia and he’s coming on the train tonight."
        #expect(try excerpts(scene, "Why did Matthew go to Bright River?").contains("orphan asylum"))
        let letting = "Netherfield is taken by a young man of large fortune. “What is his name?”\n“Bingley.”"
        #expect(try excerpts(letting, "Who rented Netherfield Park?").contains("Bingley"))
    }

    @Test func differentPromptsPullDifferentEvidenceAndAvoidResolvedQuestions() throws {
        let text = "Mara waved. Mara rescued Otto from the river. The missing ledger was still unexplained."
        #expect(try excerpts(text, "Who was involved?").contains("rescued Otto"))
        #expect(try excerpts(text, "Important details").contains("rescued Otto"))
        #expect(try !excerpts(text, "Important details").contains("waved"))
        #expect(try excerpts(text, "Open threads").contains("ledger"))
        #expect(try excerpts(text + " Mara found out where the missing ledger was.", "Open threads").isEmpty)
        #expect(try excerpts("Otto opened the window but it was still cold.", "Open threads").isEmpty)
    }

    @Test func openThreadsIncludeTheQuestionsThemselves() throws {
        let text = "What caused the man's death? Whose blood was on the floor? There was no sign of a struggle. These questions were unsolved."
        let result = try excerpts(text, "Open threads")
        #expect(result.contains("Whose blood"))
        #expect(result.contains("death"))
    }

    @Test func distinguishesSeparateScenesAndSpeakers() {
        let evidence = ["Anne had been at Green Gables for a fortnight before Mrs. Lynde arrived to inspect her.",
                        "Matthew and Marilla adopted a child.", "Diana saw an island in the brook."]
        #expect(!LibrarianEvidence.supported("Anne arrived at Green Gables to inspect her.", by: evidence))
        #expect(!LibrarianEvidence.supported("Anne adopted an island in the brook.", by: evidence))
        #expect(LibrarianEvidence.supported("Mrs. Lynde arrived to inspect Anne.", by: evidence))
    }

    @Test func summariesDrawOnTheBeginningAndEnd() throws {
        let opening = "Mara discovered a sealed letter hidden behind a loose stone near the entrance to the library."
        let ending = "Otto confessed that he wrote the letter and gave up his claim to the estate."
        let result = try excerpts(opening + String(repeating: " The birds flew above the hills.", count: 60) + " " + ending, "Summary")
        #expect(result.contains("sealed letter"))
        #expect(result.contains("confessed"))
    }
}
