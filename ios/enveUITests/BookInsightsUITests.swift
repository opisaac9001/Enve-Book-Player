import XCTest

@MainActor
final class BookInsightsUITests: XCTestCase {
    private func launch(_ route: String, engine: String = "readium") throws -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        let fixtureName = engine == "foliate" ? "reader-scrolling" : "reader-interaction"
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: fixtureName, withExtension: "epub"))
        app.launchEnvironment["ENVE_READER_FIXTURE_BASE64"] = try Data(contentsOf: fixture).base64EncodedString()
        app.launchArguments = ["-imagineScreen", route, "-imagineFixture", "insights-test-\(engine).epub", "--reader-engine=\(engine)"]
        app.launch()
        return app
    }

    private func reveal(_ item: XCUIElement, in container: XCUIElement) {
        for _ in 0..<12 {
            if item.exists && item.isHittable { return }
            container.swipeUp(velocity: .slow)
        }
        XCTAssertTrue(item.isHittable)
    }

    func testExploreDownloadedBook() throws {
        let app = try launch("epubdetailfixture")
        XCTAssertTrue(app.buttons["More"].firstMatch.waitForExistence(timeout: 30))
        let insights = app.buttons["book-insights"].firstMatch
        reveal(insights, in: app)
        insights.tap()
        let explore = app.buttons["Explore vocabulary"].firstMatch
        XCTAssertTrue(explore.waitForExistence(timeout: 45))
        let planner = app.buttons["insights-chapter-planner"].firstMatch
        reveal(planner, in: app)
        planner.tap()
        XCTAssertTrue(app.navigationBars["Reading plan"].waitForExistence(timeout: 10))
        let show = app.switches["Show section titles"].firstMatch
        XCTAssertTrue(show.waitForExistence(timeout: 6))
        show.tap()
        show.tap()
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(explore.waitForExistence(timeout: 8))
        explore.tap()
        XCTAssertTrue(app.navigationBars["Word explorer"].waitForExistence(timeout: 5))
        let common = app.switches["Hide common words"].firstMatch
        XCTAssertTrue(common.waitForExistence(timeout: 8))
        common.tap()
        common.tap()
        app.buttons["Once"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Words found just once'")).firstMatch.waitForExistence(timeout: 5))
    }

    func testReadingFocus() throws { try verifyFocus(engine: "readium") }
    func testFoliateReadingFocus() throws { try verifyFocus(engine: "foliate") }

    private func verifyFocus(engine: String) throws {
        let app = try launch("footnotefixture", engine: engine)
        XCTAssertTrue(app.descendants(matching: .any)["reader-screen"].firstMatch.waitForExistence(timeout: 30))
        let appearance = app.buttons["Appearance"].firstMatch
        if !appearance.isHittable {
            app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45)).tap()
        }
        XCTAssertTrue(appearance.waitForExistence(timeout: 5))
        appearance.tap()
        let sheet = app.scrollViews.containing(.button, identifier: "Smaller text").firstMatch
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        for id in ["reader-ruler-toggle", "reader-dialogue-tint"] {
            let toggle = app.switches[id].firstMatch
            reveal(toggle, in: sheet)
            let original = toggle.value as? String
            toggle.tap()
            XCTAssertNotEqual(toggle.value as? String, original)
            toggle.tap()
        }
        let texture = app.switches["studio-paper-texture"].firstMatch
        reveal(texture, in: sheet)
        let previousTexture = texture.value as? String
        texture.tap()
        XCTAssertNotEqual(previousTexture, texture.value as? String)
        texture.tap()
        let heavier = app.buttons["Heavier text"].firstMatch
        reveal(heavier, in: sheet)
        XCTAssertTrue(heavier.isEnabled)
        heavier.tap()
        app.buttons["Lighter text"].firstMatch.tap()
    }

    func testInsightsDashboard() throws {
        let app = try launch("journal")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Recaps'")).firstMatch.waitForExistence(timeout: 45))
        let dashboard = app.buttons["journal-library-insights"].firstMatch
        reveal(dashboard, in: app)
        dashboard.tap()
        let analysis = app.buttons["Re-analyze all"].firstMatch
        let empty = app.staticTexts["No downloaded EPUBs"].firstMatch
        XCTAssertTrue(analysis.waitForExistence(timeout: 10) || empty.exists)
        if analysis.isHittable {
            analysis.tap()
            XCTAssertTrue(app.buttons["Cancel"].firstMatch.waitForExistence(timeout: 5))
            app.buttons["Cancel"].firstMatch.tap()
        }
    }

    func testDictionaryPacks() throws {
        let app = try launch("settings")
        let category = app.buttons["Reading"].firstMatch
        XCTAssertTrue(category.waitForExistence(timeout: 40))
        category.tap()
        let dictionaries = app.buttons["Dictionaries"].firstMatch
        reveal(dictionaries, in: app)
        dictionaries.tap()
        XCTAssertTrue(app.buttons["dictionary-pack-English"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["dictionary-pack-French"].firstMatch.exists)
    }

    func testStartupAndRewind() throws {
        let app = try launch("settings")
        func row(_ name: String) -> XCUIElement {
            app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
        }
        let category = row("Appearance & navigation")
        XCTAssertTrue(category.waitForExistence(timeout: 30))
        category.tap()
        let home = row("Home & startup")
        XCTAssertTrue(home.waitForExistence(timeout: 5))
        home.tap()
        let reopen = app.switches["home-startup-reopen-toggle"].firstMatch
        XCTAssertTrue(reopen.waitForExistence(timeout: 5))
        let original = reopen.value as? String
        let thumb = reopen.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5))
        if original == "0" { thumb.tap() }
        XCTAssertEqual(reopen.value as? String, "1")
        XCTAssertTrue(app.staticTexts["Format"].firstMatch.waitForExistence(timeout: 5))
        if original == "0" { thumb.tap() }
        app.buttons["Back"].firstMatch.tap()
        app.buttons["Back"].firstMatch.tap()
        let playback = app.buttons["Playback"].firstMatch
        reveal(playback, in: app)
        playback.tap()
        app.buttons["Playback controls"].firstMatch.tap()
        let interruption = app.staticTexts["After an interruption"].firstMatch
        reveal(interruption, in: app)
        let menu = app.buttons.allElementsBoundByIndex.first {
            $0.isHittable && abs($0.frame.midY - interruption.frame.midY) < 12
        }
        try XCTUnwrap(menu).tap()
        XCTAssertTrue(app.buttons["3 seconds"].firstMatch.waitForExistence(timeout: 5))
    }
}
