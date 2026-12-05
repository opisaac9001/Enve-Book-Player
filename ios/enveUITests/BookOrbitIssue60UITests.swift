import XCTest

final class BookOrbitIssue60UITests: XCTestCase {
    @MainActor
    func testGroupedBookKeepsReadingAndListening() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["ENVE_BOOKORBIT_ISSUE60_UI"] == "1",
                          "Requires the isolated BookOrbit UI profile")
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        openLibrary(app)
        XCTAssertTrue(app.staticTexts["1 book"].waitForExistence(timeout: 30))
        let cards = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Narrated Fixture"))
        XCTAssertEqual(cards.count, 1)
        cards.firstMatch.tap()
        XCTAssertTrue(app.buttons["Listen"].waitForExistence(timeout: 20))
        XCTAssertTrue(app.buttons["Read"].waitForExistence(timeout: 20))
        app.buttons["Listen"].tap()
        let pause = app.buttons["Pause"].firstMatch
        XCTAssertTrue(pause.waitForExistence(timeout: 30))
        pause.tap()
        app.terminate()

        app.launch()
        openLibrary(app)
        let card = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND identifier != %@", "Narrated Fixture", "mantel-pill")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 30))
        card.tap()
        let read = app.buttons["Read"].firstMatch
        XCTAssertTrue(read.waitForExistence(timeout: 20))
        read.tap()
        let passage = app.webViews.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "CHAPTER ONE SENTENCE")).firstMatch
        XCTAssertTrue(passage.waitForExistence(timeout: 45))
        app.terminate()
    }

    @MainActor
    private func openLibrary(_ app: XCUIApplication) {
        let library = app.buttons["tab_library"]
        XCTAssertTrue(library.waitForExistence(timeout: 45))
        library.tap()
    }
}
