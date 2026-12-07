import XCTest

final class SiloCatalogLoadingUITests: XCTestCase {
    @MainActor
    func testRecentPreviewsExpandIntoLiveBrowsingAcrossTabChangesAndRestart() async throws {
        guard let endpoint = ProcessInfo.processInfo.environment["ENVE_SILO_CATALOG_FIXTURE_URL"] else {
            throw XCTSkip("Requires the local Silo catalog fixture")
        }
        continueAfterFailure = false
        try await setMode("ready", endpoint: endpoint)
        let app = XCUIApplication()
        let arguments = [
            "-imagineScreen", "library", "-imagine.library.source", "all",
            "-imagine.library.source.media.all", "all", "-imagine.library.status", "all",
            "-imagine.library.facet", "books", "-imagine.library.layout", "list",
            "-imagine.library.advancedFilters", "", "-imagine.library.sortDescriptors", "",
        ]
        app.launchArguments = arguments + [
            "-imagineSourceType", "silo", "-imagineSourceURL", endpoint,
            "-imagineSourceUser", "fixture", "-imagineSourcePassword", "fixture-password",
        ]
        app.launch()
        let first = bookButton("Silo Fixture 3 Book 000", in: app)
        XCTAssertTrue(first.waitForExistence(timeout: 40))
        XCTAssertTrue(app.staticTexts["100 loaded"].waitForExistence(timeout: 15))

        for _ in 0..<3 {
            app.buttons["tab_journal"].tap()
            XCTAssertTrue(first.waitForNonExistence(timeout: 10))
            app.buttons["tab_library"].tap()
            XCTAssertTrue(first.waitForExistence(timeout: 10))
            XCTAssertTrue(first.isHittable)
        }

        let last = bookButton("Silo Fixture 4 Book 119", in: app)
        for _ in 0..<45 {
            if last.exists && last.isHittable { break }
            app.scrollViews["library-screen"].firstMatch.swipeUp(velocity: .fast)
        }
        XCTAssertTrue(last.waitForExistence(timeout: 10))
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Silo final catalog page beyond the 24 cached previews"
        attachment.lifetime = .keepAlways
        add(attachment)

        app.terminate()
        app.launchArguments = arguments
        app.launch()
        XCTAssertTrue(first.waitForExistence(timeout: 20))
        XCTAssertTrue(app.staticTexts["100 loaded"].waitForExistence(timeout: 15))
        app.buttons["tab_journal"].tap()
        XCTAssertTrue(first.waitForNonExistence(timeout: 10))
        app.buttons["tab_library"].tap()
        XCTAssertTrue(first.waitForExistence(timeout: 10))
        XCTAssertTrue(first.isHittable)

        try await setMode("failure", endpoint: endpoint)
        app.buttons["library-more-menu"].tap()
        app.buttons["Refresh sources"].tap()
        XCTAssertTrue(app.staticTexts["Library refresh failed"].waitForExistence(timeout: 15))

        try await setMode("ready", endpoint: endpoint)
        app.buttons["Retry"].firstMatch.tap()
        XCTAssertTrue(first.waitForExistence(timeout: 20))
        XCTAssertTrue(app.staticTexts["Library refresh failed"].waitForNonExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["100 loaded"].waitForExistence(timeout: 15))

        try await setMode("slow", endpoint: endpoint)
        app.buttons["library-more-menu"].tap()
        app.buttons["Refresh sources"].tap()
        app.buttons["tab_journal"].tap()
        app.buttons["tab_library"].tap()
        XCTAssertTrue(first.waitForExistence(timeout: 20))
        XCTAssertTrue(app.staticTexts["100 loaded"].waitForExistence(timeout: 20))
        try await setMode("ready", endpoint: endpoint)
    }

    @MainActor
    func testServerAuthorSelectionAndReadingStatusFindUncachedBooks() async throws {
        guard let endpoint = ProcessInfo.processInfo.environment["ENVE_SILO_CATALOG_FIXTURE_URL"] else {
            throw XCTSkip("Requires the local Silo catalog fixture")
        }
        continueAfterFailure = false
        try await setMode("ready", endpoint: endpoint, mixed: true)
        let app = fixtureApp(endpoint: endpoint, facet: "authors")
        app.launch()
        let author = app.buttons["Beyond Preview Author"].firstMatch
        XCTAssertTrue(author.waitForExistence(timeout: 40))
        author.tap()
        XCTAssertTrue(bookButton("Silo Fixture 3 Book 060", in: app).waitForExistence(timeout: 20))
        XCTAssertTrue(app.staticTexts["100 loaded"].waitForExistence(timeout: 10))
        let last = bookButton("Silo Fixture 4 Book 119", in: app)
        for _ in 0..<35 {
            if last.exists && last.isHittable { break }
            app.scrollViews["library-screen"].firstMatch.swipeUp(velocity: .fast)
        }
        XCTAssertTrue(last.waitForExistence(timeout: 10))
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Server author filter includes audiobooks and ebooks beyond the cached previews"
        attachment.lifetime = .keepAlways
        add(attachment)
        app.terminate()

        app.launchArguments = fixtureApp(endpoint: endpoint, status: "reading", media: "ebooks").launchArguments
        app.launch()
        XCTAssertTrue(bookButton("Silo Fixture 4 Book 060", in: app).waitForExistence(timeout: 30))
        XCTAssertTrue(app.staticTexts["30 books"].waitForExistence(timeout: 10))
        XCTAssertFalse(bookButton("Silo Fixture 3 Book 060", in: app).exists)
        app.terminate()
    }

    @MainActor
    func testAuthorDirectoryLoadsMoreNamesOnDemandAndRetriesAFailedPage() async throws {
        guard let endpoint = ProcessInfo.processInfo.environment["ENVE_SILO_CATALOG_FIXTURE_URL"] else {
            throw XCTSkip("Requires the local Silo catalog fixture")
        }
        continueAfterFailure = false
        try await setMode("names_page_failure", endpoint: endpoint, mixed: true)
        let app = fixtureApp(endpoint: endpoint, facet: "authors")
        app.launch()
        XCTAssertTrue(app.buttons["Beyond Preview Author"].firstMatch.waitForExistence(timeout: 40))
        XCTAssertTrue(app.buttons["Ebook Author 000"].firstMatch.waitForExistence(timeout: 10))

        // The ebook library lists all 232 names at once; the audiobook library stops at its first 200.
        let loadMore = app.buttons["library-remote-facet-load-more"]
        let lastOfFirstPage = app.buttons["Fixture Author 197"].firstMatch
        let lastName = app.buttons["Fixture Author 229"].firstMatch
        for _ in 0..<90 {
            if loadMore.exists && loadMore.isHittable { break }
            app.scrollViews["library-screen"].firstMatch.swipeUp(velocity: .fast)
        }
        XCTAssertTrue(loadMore.waitForExistence(timeout: 10))
        XCTAssertTrue(lastOfFirstPage.exists)
        XCTAssertFalse(lastName.exists)

        loadMore.tap()
        let retry = app.buttons["Try again"].firstMatch
        XCTAssertTrue(retry.waitForExistence(timeout: 15))
        XCTAssertTrue(lastOfFirstPage.exists)
        XCTAssertFalse(lastName.exists)

        try await setMode("ready", endpoint: endpoint, mixed: true)
        retry.tap()
        for _ in 0..<10 {
            if lastName.exists && lastName.isHittable { break }
            app.scrollViews["library-screen"].firstMatch.swipeUp(velocity: .fast)
        }
        XCTAssertTrue(lastName.waitForExistence(timeout: 10))
        XCTAssertFalse(loadMore.exists)
        XCTAssertFalse(retry.exists)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Silo author directory after loading its second page"
        attachment.lifetime = .keepAlways
        add(attachment)
        app.terminate()
    }

    @MainActor
    func testFailedNextPageRetainsVisibleResultsAndCanRetry() async throws {
        guard let endpoint = ProcessInfo.processInfo.environment["ENVE_SILO_CATALOG_FIXTURE_URL"] else {
            throw XCTSkip("Requires the local Silo catalog fixture")
        }
        continueAfterFailure = false
        try await setMode("page_failure", endpoint: endpoint)
        let app = fixtureApp(endpoint: endpoint)
        app.launch()
        XCTAssertTrue(app.staticTexts["100 loaded"].waitForExistence(timeout: 40))
        let retry = app.buttons["Try again"].firstMatch
        for _ in 0..<30 {
            if retry.exists && retry.isHittable { break }
            app.scrollViews["library-screen"].firstMatch.swipeUp(velocity: .fast)
        }
        XCTAssertTrue(retry.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["100 loaded"].exists)
        XCTAssertFalse(app.staticTexts["Showing books downloaded to this device."].exists)
        try await setMode("ready", endpoint: endpoint)
        retry.tap()
        let last = bookButton("Silo Fixture 4 Book 119", in: app)
        for _ in 0..<35 {
            if last.exists && last.isHittable { break }
            app.scrollViews["library-screen"].firstMatch.swipeUp(velocity: .fast)
        }
        XCTAssertTrue(last.waitForExistence(timeout: 10))
        app.terminate()
    }

    @MainActor
    func testExpiredCursorRestartsVisibleCatalogWithoutManualRefresh() async throws {
        guard let endpoint = ProcessInfo.processInfo.environment["ENVE_SILO_CATALOG_FIXTURE_URL"] else {
            throw XCTSkip("Requires the local Silo catalog fixture")
        }
        continueAfterFailure = false
        try await setMode("ready", endpoint: endpoint)
        let app = fixtureApp(endpoint: endpoint)
        app.launch()
        XCTAssertTrue(app.staticTexts["100 loaded"].waitForExistence(timeout: 40))
        try await setMode("cursor_expired", endpoint: endpoint)
        let updated = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Updated Book")).firstMatch
        for _ in 0..<25 {
            if updated.exists { break }
            app.scrollViews["library-screen"].firstMatch.swipeUp(velocity: .fast)
        }
        XCTAssertTrue(updated.waitForExistence(timeout: 15))
        XCTAssertFalse(app.buttons["Try again"].firstMatch.exists)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Silo catalog automatically restarted after an expired cursor"
        attachment.lifetime = .keepAlways
        add(attachment)
        app.terminate()
    }

    @MainActor
    private func bookButton(_ title: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
    }

    @MainActor
    private func fixtureApp(endpoint: String, facet: String = "books", status: String = "all", media: String = "all") -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = [
            "-imagineScreen", "library", "-imagine.library.source", "all",
            "-imagine.library.source.media.all", media, "-imagine.library.status", status,
            "-imagine.library.facet", facet, "-imagine.library.layout", "list",
            "-imagine.library.advancedFilters", "", "-imagine.library.sortDescriptors", "",
            "-imagineSourceType", "silo", "-imagineSourceURL", endpoint,
            "-imagineSourceUser", "fixture", "-imagineSourcePassword", "fixture-password",
        ]
        return app
    }

    private func setMode(_ mode: String, endpoint: String, mixed: Bool = false) async throws {
        var request = URLRequest(url: URL(string: endpoint + "/__fixture/mode")!)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["mode": mode, "mixed": mixed])
        let (_, response) = try await URLSession.shared.data(for: request)
        XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
    }
}
