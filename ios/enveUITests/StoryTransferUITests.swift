import XCTest

final class StoryTransferUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    @MainActor
    private func openLibrary(largeText: Bool = false) -> XCUIApplication {
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchArguments = [
            "-imagineScreen", "library", "-imagine.library.source", "device",
            "-imagine.library.status", "all", "-imagine.library.media", "all",
            "-imagine.library.source.media.device", "all", "-imagine.library.advancedFilters", "",
            "-imagine.library.facet", "books", "-hearth.mode", "ink",
        ]
        if largeText {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"]
        }
        app.launch()
        let addBooks = app.buttons["Add books"].firstMatch
        XCTAssertTrue(addBooks.waitForExistence(timeout: 75))
        addBooks.tap()
        app.buttons["Import from link"].tap()
        XCTAssertTrue(app.textFields["web-import-url"].waitForExistence(timeout: 10))

        XCTAssertTrue(app.buttons["web-discovery-trending"].firstMatch.exists)
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label == %@", "Add to import list")).firstMatch.exists)
        let library = app.buttons["web-import-story-library"].firstMatch
        for _ in 0..<6 where !library.isHittable { app.scrollViews["web-import-screen"].swipeUp() }
        library.tap()

        XCTAssertTrue(app.scrollViews["story-transfer-screen"].waitForExistence(timeout: 10))
        return app
    }

    @MainActor
    func testLibraryActionsAtAccessibilitySize() {
        let app = openLibrary(largeText: true)
        let screen = app.scrollViews["story-transfer-screen"]
        for name in ["story-nearby-open", "Manage stories", "Story index", "Notebook", "Sync review", "story-transfer-export"] {
            let button = app.buttons[name].firstMatch
            for _ in 0..<6 where !button.isHittable { screen.swipeUp(velocity: .slow) }
            XCTAssertTrue(button.isHittable, name)
            XCTAssertGreaterThanOrEqual(button.frame.height, 44, name)
            XCTAssertLessThanOrEqual(button.frame.maxX, screen.frame.maxX, name)
            if name == "Manage stories" {
                let shot = XCTAttachment(screenshot: app.screenshot())
                shot.name = "Library with accessibility text"
                shot.lifetime = .keepAlways
                add(shot)
            }
        }
    }

    @MainActor
    func testStoryLibraryOpensFromWebImport() throws {
        let app = openLibrary()
        XCTAssertTrue(app.buttons["story-transfer-export"].firstMatch.exists)
        XCTAssertTrue(app.buttons["story-transfer-restore"].firstMatch.exists)
        XCTAssertTrue(app.buttons["story-sync-connect"].firstMatch.exists || app.buttons["story-sync-now"].firstMatch.exists)

        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Story library"
        attachment.lifetime = .keepAlways
        add(attachment)

        app.buttons["story-nearby-open"].firstMatch.tap()
        XCTAssertTrue(app.buttons["story-nearby-send"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["story-nearby-receive"].firstMatch.exists)
        let nearby = XCTAttachment(screenshot: app.screenshot())
        nearby.name = "Share nearby"
        nearby.lifetime = .keepAlways
        add(nearby)
        try dismissTopSheet(in: app)
        for (name, screen) in [
            ("Manage stories", app.scrollViews["story-management-screen"]),
            ("Story index", app.navigationBars["Story index"]),
            ("Notebook", app.navigationBars["Notebook"]),
            ("Sync review", app.scrollViews["story-sync-review-screen"]),
        ] {
            let tool = app.buttons[name].firstMatch
            XCTAssertTrue(tool.waitForExistence(timeout: 10))
            XCTAssertTrue(tool.wait(for: \.isHittable, toEqual: true, timeout: 5))
            tool.tap()
            XCTAssertTrue(screen.firstMatch.waitForExistence(timeout: 10))
            if name == "Manage stories" {
                let archived = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Archived ('")).firstMatch
                XCTAssertTrue(archived.waitForExistence(timeout: 12))
                archived.tap()
                XCTAssertTrue(archived.isSelected)
                app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Active ('")).firstMatch.tap()
            }
            try dismissTopSheet(in: app)
        }
        XCTAssertTrue(app.buttons["story-nearby-open"].firstMatch.waitForExistence(timeout: 10))
    }

    @MainActor
    private func dismissTopSheet(in app: XCUIApplication) throws {
        let buttons = app.buttons.matching(identifier: "Done").allElementsBoundByIndex
        try XCTUnwrap(buttons.last(where: { $0.isHittable })).tap()
        XCTAssertTrue(app.buttons["story-nearby-open"].firstMatch.wait(for: \.isHittable, toEqual: true, timeout: 8))
    }
}
