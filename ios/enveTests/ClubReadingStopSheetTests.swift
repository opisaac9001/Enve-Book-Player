import Testing
@testable import enve

@MainActor
struct ClubReadingStopSheetTests {
    @Test func chapterTitlesAheadOfThePlaceStayHidden() {
        let mark = ClubReadingStopMark(title: "The Betrayal", fraction: 0.6)

        #expect(ClubReadingStopSheet.markLabel(mark, number: 3, startFraction: 0.4, currentFraction: 0.5) == "The Betrayal")
        #expect(ClubReadingStopSheet.markLabel(mark, number: 3, startFraction: 0.4, currentFraction: 0.3) == "Chapter 3")
    }

    @Test func untitledChaptersUseTheirNumber() {
        let mark = ClubReadingStopMark(title: "  ", fraction: 0.2)

        #expect(ClubReadingStopSheet.markLabel(mark, number: 1, startFraction: 0, currentFraction: 0.5) == "Chapter 1")
    }
}
