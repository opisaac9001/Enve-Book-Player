import XCTest

final class HardcoverComparisonUITests: XCTestCase {
    @MainActor
    func testOpenComparisonWithoutWriting() {
        let app = XCUIApplication()
        app.launchArguments = ["-imagineScreen", "hardcover"]
        app.launch()
        let link = app.buttons["hardcover.compare"].firstMatch
        XCTAssertTrue(link.waitForExistence(timeout: 20))
        link.tap()
        let header = app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "Preview differences before")).firstMatch
        XCTAssertTrue(header.waitForExistence(timeout: 8))
    }
}
