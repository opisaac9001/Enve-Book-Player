import XCTest

final class SiloBuild2249UITests: XCTestCase {
    private struct Configuration: Decodable {
        let url: String
        let username: String
        let password: String
    }

    @MainActor
    private func app(status: String = "all", media: String = "all", facet: String = "books") throws -> XCUIApplication {
        guard let path = ProcessInfo.processInfo.environment["ENVE_SILO_2249_CONFIG"] else {
            throw XCTSkip("Requires the isolated Silo build-2249 catalog")
        }
        let config = try JSONDecoder().decode(Configuration.self, from: Data(contentsOf: URL(fileURLWithPath: path)))
        let app = XCUIApplication()
        app.launchArguments = [
            "-imagineScreen", "library", "-imagine.library.source", "all",
            "-imagine.library.source.media.all", media, "-imagine.library.status", status,
            "-imagine.library.facet", facet, "-imagine.library.layout", "list",
            "-imagine.library.advancedFilters", "", "-imagine.library.sortDescriptors", "",
            "-imagineSourceType", "silo", "-imagineSourceURL", config.url,
            "-imagineSourceUser", config.username, "-imagineSourcePassword", config.password,
        ]
        return app
    }

    @MainActor
    func testConnectionPaginationAndReading() throws {
        continueAfterFailure = false
        var app = try app()
        app.launch()
        XCTAssertTrue(app.staticTexts["100 loaded"].waitForExistence(timeout: 45))
        let last = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "QA ebook Book 000")).firstMatch
        for _ in 0..<60 {
            if last.exists && last.isHittable { break }
            app.scrollViews["library-screen"].firstMatch.swipeUp(velocity: .fast)
        }
        XCTAssertTrue(last.waitForExistence(timeout: 15))
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Build 2249 all 240 titles"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        app.terminate()
        app = try self.app(status: "reading")
        app.launch()
        XCTAssertTrue(app.staticTexts["30 books"].waitForExistence(timeout: 40))
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "QA ebook Book")).firstMatch.exists)
        app.terminate()
    }

    @MainActor
    func testEbookSeriesWithExplicitMediaScope() throws {
        continueAfterFailure = false
        let app = try app(media: "ebooks", facet: "series")
        app.launch()
        let series = app.buttons["QA Ebook Series"].firstMatch
        XCTAssertTrue(series.waitForExistence(timeout: 40))
        series.tap()
        XCTAssertTrue(app.staticTexts["50 loaded"].waitForExistence(timeout: 20))
        let last = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "QA ebook Book 119")).firstMatch
        for _ in 0..<35 {
            if last.exists && last.isHittable { break }
            app.scrollViews["library-screen"].firstMatch.swipeUp(velocity: .fast)
        }
        XCTAssertTrue(last.waitForExistence(timeout: 15))
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Build 2249 explicit ebook series final page"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        app.terminate()
    }

    @MainActor
    func testEbookSeriesWithAllMediaScope() throws {
        continueAfterFailure = false
        let app = try app(facet: "series")
        app.launch()
        XCTAssertTrue(app.buttons["QA Ebook Series"].firstMatch.waitForExistence(timeout: 30))
        app.terminate()
    }
}
