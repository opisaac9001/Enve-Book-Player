import XCTest

final class ReaderBookOpeningUITests: XCTestCase {
    @MainActor
    func testPeekCanBeDiscardedOrTrackedFromTheReader() throws {
        continueAfterFailure = false
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "reader-visual-interactions", withExtension: "epub"))
        let app = XCUIApplication()
        app.launchEnvironment["ENVE_READER_FIXTURE_BASE64"] = try Data(contentsOf: fixture).base64EncodedString()
        app.launchArguments = ["-imagineScreen", "epubdetailfixture", "-imagineFixture", "peek-\(UUID().uuidString.prefix(6)).epub"]
        app.launch()
        let picker = app.segmentedControls.firstMatch
        XCTAssertTrue(picker.waitForExistence(timeout: 35))
        picker.buttons["Peek"].tap()
        for action in ["Discard and close", "Track from here"] {
            let read = app.buttons["detail-primary-read"].firstMatch
            XCTAssertTrue(read.waitForExistence(timeout: 8))
            read.tap()
            let contents = app.buttons["Contents"].firstMatch
            XCTAssertTrue(contents.waitForExistence(timeout: 25))
            if !contents.isHittable {
                app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45)).tap()
            }
            let menu = app.buttons["Peek"].firstMatch
            XCTAssertTrue(menu.waitForExistence(timeout: 5))
            menu.tap()
            let choice = app.buttons[action].firstMatch
            XCTAssertTrue(choice.waitForExistence(timeout: 5))
            choice.tap()
            if action == "Discard and close" {
                XCTAssertTrue(picker.waitForExistence(timeout: 8))
                XCTAssertTrue(picker.buttons["Peek"].isSelected)
                XCTAssertTrue(app.buttons["Mark finished"].exists)
            } else {
                XCTAssertTrue(contents.exists)
                let close = app.buttons["Close"].firstMatch
                XCTAssertTrue(close.waitForExistence(timeout: 5))
                close.tap()
                XCTAssertTrue(picker.waitForExistence(timeout: 8))
                XCTAssertTrue(picker.buttons["Track"].isSelected)
            }
        }
    }

    @MainActor
    func testBooksOpenAndReaderControlsRemainUsable() throws {
        continueAfterFailure = false
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "reader-interaction", withExtension: "epub"))
        let app = XCUIApplication()
        app.launchEnvironment["ENVE_READER_FIXTURE_BASE64"] = try Data(contentsOf: fixture).base64EncodedString()
        app.launchArguments = [
            "-imagineScreen", "footnotefixture", "-imagineFixture", "book-open-check.epub",
            "-ebookTTS.engine", "apple",
        ]
        for _ in 0..<3 {
            app.launch()
            let reader = app.descendants(matching: .any)["reader-screen"].firstMatch
            XCTAssertTrue(reader.waitForExistence(timeout: 30))
            let contents = app.buttons["Contents"].firstMatch
            if !contents.isHittable {
                app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45)).tap()
            }
            XCTAssertTrue(contents.waitForExistence(timeout: 5))
            contents.tap()
            let chapters = app.otherElements["reader-contents-tray"].firstMatch
            XCTAssertTrue(chapters.waitForExistence(timeout: 5))
            let image = XCTAttachment(screenshot: app.screenshot())
            image.name = "book-open-and-reader-controls"
            image.lifetime = .keepAlways
            add(image)
            app.terminate()
        }
    }

    @MainActor
    func testClosingDownloadedEbookReturnsToAnInteractiveLibrary() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        if let stableID = ProcessInfo.processInfo.environment["ENVE_TEST_DOWNLOADED_EBOOK"] {
            app.launchArguments = ["-imagineScreen", "reader", "-imagineOpenBook", stableID]
        } else {
            let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "reader-interaction", withExtension: "epub"))
            app.launchEnvironment["ENVE_READER_FIXTURE_BASE64"] = try Data(contentsOf: fixture).base64EncodedString()
            app.launchArguments = ["-imagineScreen", "footnotefixture", "-imagineFixture", "reader-close-check.epub"]
        }
        app.launch()

        let reader = app.descendants(matching: .any)["reader-screen"].firstMatch
        XCTAssertTrue(reader.waitForExistence(timeout: 20))
        let close = app.buttons["Close"].firstMatch
        if !close.isHittable {
            app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45)).tap()
        }
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        close.tap()

        let library = app.buttons["tab_library"].firstMatch
        XCTAssertTrue(library.waitForExistence(timeout: 5))
        XCTAssertFalse(reader.exists)
        library.tap()
        XCTAssertTrue(app.buttons["library-controls-button"].firstMatch.waitForExistence(timeout: 5))
    }

}
