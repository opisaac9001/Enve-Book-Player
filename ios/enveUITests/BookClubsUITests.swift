import XCTest

final class BookClubsUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        // Password fields can raise the system's save-password prompt over the app.
        addUIInterruptionMonitor(withDescription: "Save password") { prompt in
            MainActor.assumeIsolated {
                let decline = prompt.buttons["Not Now"]
                guard decline.exists else { return false }
                decline.tap()
                return true
            }
        }
    }

    @MainActor
    func testNativeMomentsNotificationsAndQuietRoom() async throws {
        guard let path = ProcessInfo.processInfo.environment["ENVE_CLUBS_NATIVE_FIXTURE"] else {
            throw XCTSkip("Requires the local native community fixture")
        }
        continueAfterFailure = false
        let fixture = try JSONDecoder().decode(NativeCommunityFixture.self, from: Data(contentsOf: URL(fileURLWithPath: path)))
        let endpoint = fixture.url
        XCTAssertEqual(endpoint, "http://127.0.0.1:8803")
        let app = XCUIApplication()
        app.launchArguments = ["-imagineScreen", "library"]
        app.launchEnvironment["ENVE_CLUBS_SERVICE_URL"] = endpoint
        app.launch()
        let more = app.buttons["library-more-menu"]
        XCTAssertTrue(more.waitForExistence(timeout: 30))
        more.tap()
        app.buttons["Book Clubs"].tap()

        let server = app.buttons["clubs-server-menu"]
        XCTAssertTrue(server.waitForExistence(timeout: 15))
        if !server.label.contains("127.0.0.1:8803") {
            server.tap()
            app.buttons["127.0.0.1:8803"].tap()
        }
        let notifications = app.buttons["clubs-notifications"]
        if app.buttons["clubs-create"].exists {
            signOutNativeFixture(app)
        }
        if !notifications.waitForExistence(timeout: 5) {
            let username = app.textFields["clubs-signin-username"]
            if !username.exists { app.buttons["Sign In"].firstMatch.tap() }
            XCTAssertTrue(username.waitForExistence(timeout: 10))
            username.tap()
            username.typeText(fixture.reader.username)
            let password = app.secureTextFields["clubs-signin-password"]
            password.tap()
            password.typeText(fixture.reader.password)
            app.buttons["clubs-signin-confirm"].tap()
        }
        XCTAssertTrue(notifications.waitForExistence(timeout: 15))
        notifications.tap()
        let notification = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@",
                                                            "clubs-notification-", "scheduled")).firstMatch
        XCTAssertTrue(notification.waitForExistence(timeout: 12))
        notification.tap()
        XCTAssertTrue(app.navigationBars["Session"].waitForExistence(timeout: 12))
        app.navigationBars["Session"].buttons.firstMatch.tap()
        app.navigationBars["Notifications"].buttons.firstMatch.tap()

        let club = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "The Lantern Road Readers")).firstMatch
        XCTAssertTrue(club.waitForExistence(timeout: 12))
        club.tap()
        let momentsLink = app.buttons["clubs-reading-moments"]
        for _ in 0..<4 where !momentsLink.isHittable { app.swipeUp() }
        XCTAssertTrue(momentsLink.exists)
        momentsLink.tap()
        let reveal = app.buttons["clubs-reveal-moment-" + fixture.spoiler.id]
        let spoiler = app.staticTexts["SPOILER: the lantern comes home."]
        let prediction = app.staticTexts["PREDICTION: they will find the river."]
        XCTAssertTrue(reveal.waitForExistence(timeout: 12))
        XCTAssertFalse(spoiler.exists)
        XCTAssertFalse(prediction.exists)
        reveal.tap()
        XCTAssertTrue(spoiler.waitForExistence(timeout: 8))
        XCTAssertFalse(prediction.exists)
        let thread = app.buttons["clubs-moment-replies-" + fixture.spoiler.id]
        for _ in 0..<3 where !thread.isHittable { app.swipeUp() }
        thread.tap()
        XCTAssertTrue(app.navigationBars["Moment"].waitForExistence(timeout: 8))
        app.buttons["clubs-hide-moment-" + fixture.spoiler.id].tap()
        XCTAssertTrue(reveal.waitForExistence(timeout: 8))
        XCTAssertFalse(spoiler.exists)
        app.navigationBars["Moment"].buttons.firstMatch.tap()
        XCTAssertTrue(reveal.waitForExistence(timeout: 8))
        XCTAssertFalse(spoiler.exists)
        let compose = app.buttons["clubs-moments-compose"]
        for _ in 0..<3 where !compose.isHittable { app.swipeDown() }
        compose.tap()
        let body = app.descendants(matching: .any)["clubs-moment-body"].firstMatch
        XCTAssertTrue(body.waitForExistence(timeout: 8))
        body.tap()
        let message = "Reading together from iPhone " + UUID().uuidString.prefix(6)
        body.typeText(message)
        app.buttons["clubs-moment-send"].tap()
        XCTAssertTrue(app.staticTexts[message].waitForExistence(timeout: 12))

        app.navigationBars["Reading Moments"].buttons.firstMatch.tap()
        let sessions = app.buttons["Sessions"]
        for _ in 0..<4 where !sessions.isHittable { app.swipeDown() }
        XCTAssertTrue(sessions.isHittable)
        sessions.tap()
        let event = app.buttons["clubs-session-" + fixture.event.id]
        XCTAssertTrue(event.waitForExistence(timeout: 12))
        event.tap()
        let join = app.buttons["clubs-session-join"]
        XCTAssertTrue(join.waitForExistence(timeout: 12))
        let eventPath = fixture.club.club + "/events/" + fixture.event.id
        func readerIsPresent() async throws -> Bool {
            let detail = try await send(endpoint, eventPath, token: fixture.reader.token)
            return (detail["present"] as? [[String: Any]])?.contains { $0["accountID"] as? String == fixture.reader.id } == true
        }
        let before = try await readerIsPresent()
        XCTAssertFalse(before)
        join.tap()
        let leave = app.buttons["clubs-session-leave"]
        XCTAssertTrue(leave.waitForExistence(timeout: 12))
        XCTAssertTrue(app.descendants(matching: .any)["clubs-session-present"].firstMatch.waitForExistence(timeout: 12))
        let during = try await readerIsPresent()
        XCTAssertTrue(during)
        leave.tap()
        XCTAssertTrue(join.waitForExistence(timeout: 12))
        let after = try await readerIsPresent()
        XCTAssertFalse(after)
    }

    private struct NativeCommunityFixture: Decodable {
        struct Reader: Decodable {
            let id: String
            let username: String
            let password: String
            let token: String
        }
        struct Club: Decodable { let club: String }
        struct Reference: Decodable { let id: String }
        let url: String
        let reader: Reader
        let host: Reader
        let club: Club
        let spoiler: Reference
        let event: Reference
    }

    @MainActor
    func testNativeHostStartsQuietReadingTimer() async throws {
        guard let path = ProcessInfo.processInfo.environment["ENVE_CLUBS_NATIVE_FIXTURE"] else {
            throw XCTSkip("Requires the local native community fixture")
        }
        continueAfterFailure = false
        let fixture = try JSONDecoder().decode(NativeCommunityFixture.self, from: Data(contentsOf: URL(fileURLWithPath: path)))
        XCTAssertEqual(fixture.url, "http://127.0.0.1:8803")
        let app = XCUIApplication()
        app.launchArguments = ["-imagineScreen", "library"]
        app.launchEnvironment["ENVE_CLUBS_SERVICE_URL"] = fixture.url
        app.launch()
        let more = app.buttons["library-more-menu"]
        XCTAssertTrue(more.waitForExistence(timeout: 30))
        more.tap()
        app.buttons["Book Clubs"].tap()
        let server = app.buttons["clubs-server-menu"]
        XCTAssertTrue(server.waitForExistence(timeout: 15))
        if !server.label.contains("127.0.0.1:8803") {
            server.tap()
            app.buttons["127.0.0.1:8803"].tap()
        }

        if !app.buttons["clubs-create"].waitForExistence(timeout: 8) {
            if app.buttons["Clubs account"].exists { signOutNativeFixture(app) }
            let username = app.textFields["clubs-signin-username"]
            if !username.waitForExistence(timeout: 5) { app.buttons["Sign In"].firstMatch.tap() }
            XCTAssertTrue(username.waitForExistence(timeout: 10))
            enter(fixture.host.username, into: username, in: app)
            let password = app.secureTextFields["clubs-signin-password"]
            focus(password, in: app)
            let characters = Array(fixture.host.password)
            for offset in stride(from: 0, to: characters.count, by: 4) {
                password.typeText(String(characters[offset..<min(offset + 4, characters.count)]))
            }
            XCTAssertEqual((password.value as? String)?.count, characters.count)
            app.buttons["clubs-signin-confirm"].tap()
            let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
            let decline = springboard.buttons["Not Now"]
            if decline.waitForExistence(timeout: 3) { decline.tap() }
        }

        let club = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "The Lantern Road Readers")).firstMatch
        XCTAssertTrue(club.waitForExistence(timeout: 20))
        for _ in 0..<3 where !club.isHittable { app.scrollViews.firstMatch.swipeUp() }
        if !club.isHittable {
            let capture = XCTAttachment(screenshot: app.screenshot())
            capture.lifetime = .keepAlways
            add(capture)
        }
        XCTAssertTrue(club.isHittable)
        club.tap()
        let sessions = app.buttons["Sessions"]
        XCTAssertTrue(sessions.waitForExistence(timeout: 12))
        sessions.tap()
        let event = app.buttons["clubs-session-" + fixture.event.id]
        XCTAssertTrue(event.waitForExistence(timeout: 12))
        event.tap()
        let start = app.buttons["clubs-session-room-apply"]
        XCTAssertTrue(start.waitForExistence(timeout: 12))
        for _ in 0..<3 where !start.isHittable { app.swipeUp() }
        start.tap()
        XCTAssertTrue(app.descendants(matching: .any)["clubs-session-room-timer"].firstMatch.waitForExistence(timeout: 12))

        let eventPath = fixture.club.club + "/events/" + fixture.event.id
        let detail = try await send(fixture.url, eventPath, token: fixture.reader.token)
        let room = try XCTUnwrap(detail["room"] as? [String: Any])
        XCTAssertEqual(room["phase"] as? String, "reading")
        XCTAssertNotNil(room["phaseEndsAt"] as? Int64)
        let version = try XCTUnwrap(room["version"] as? Int)
        _ = try await send(fixture.url, eventPath + "/room", method: "PUT", token: fixture.host.token,
                           body: ["phase": "open", "version": version])
    }

    @MainActor
    private func signOutNativeFixture(_ app: XCUIApplication) {
        app.buttons["Clubs account"].tap()
        let signOut = app.buttons["clubs-account-sign-out"]
        for _ in 0..<5 where !signOut.isHittable { app.swipeUp() }
        signOut.tap()
        app.buttons["Sign Out"].tap()
    }

    @MainActor
    func testMemberDownloadsAndOpensHostedEbook() async throws {
        try await exerciseHostedCopy(sourceVariable: "ENVE_CLUBS_UI_TEST_HOSTED_SOURCE", format: "ebook")
    }

    @MainActor
    func testMemberDownloadsHostedAudiobook() async throws {
        try await exerciseHostedCopy(sourceVariable: "ENVE_CLUBS_UI_TEST_AUDIO_SOURCE", format: "audiobook")
    }

    @MainActor
    private func exerciseHostedCopy(sourceVariable: String, format: String) async throws {
        let environment = ProcessInfo.processInfo.environment
        guard let endpoint = environment["ENVE_CLUBS_UI_TEST_URL"], endpoint == "http://127.0.0.1:8794",
              let source = environment[sourceVariable] else {
            throw XCTSkip("Requires the local Book Clubs server with a hosted copy fixture")
        }
        continueAfterFailure = false
        let fixture = try await makeFixture(endpoint, hostName: "Fixture Host", catalog: source)
        let token = fixture.hostToken
        let name = "Hosted Readers " + UUID().uuidString.prefix(6)
        let created = try await send(endpoint, "clubs", method: "POST", token: token, body: [
            "name": name,
            "read": ["title": "Hosted Club Fixture", "checkpoints": []],
        ])
        let club = "clubs/" + (try XCTUnwrap(created["id"] as? String))
        let details = try await send(endpoint, club, token: token)
        let reads = try XCTUnwrap(details["reads"] as? [[String: Any]])
        let read = club + "/reads/" + (try XCTUnwrap(reads.first?["id"] as? String))
        let catalog = try await send(endpoint, club + "/catalog/" + source, token: token)
        let publications = try XCTUnwrap(catalog["publications"] as? [[String: Any]])
        let matchingPublication = publications.first { ($0["shareableFormats"] as? [String])?.contains(format) == true }
        let publication = try XCTUnwrap(matchingPublication?["id"] as? String, "The fixture library must offer a \(format)")
        _ = try await send(endpoint, read + "/copy", method: "POST", token: token, body: [
            "sourceID": source, "publicationID": publication, "format": format,
        ])
        var copy: [String: Any]?
        for _ in 0..<80 {
            let status = try await send(endpoint, read + "/copy", token: token)
            copy = status["copy"] as? [String: Any]
            if copy != nil { break }
            XCTAssertNil(status["error"] as? String)
            try await Task.sleep(for: .milliseconds(150))
        }
        XCTAssertNotNil(copy)
        let invitation = try await send(endpoint, club + "/invite", method: "POST", token: token)
        let code = try XCTUnwrap(invitation["code"] as? String)

        let app = XCUIApplication()
        app.launchArguments = ["-imagineScreen", "library"]
        app.launchEnvironment["ENVE_CLUBS_SERVICE_URL"] = endpoint
        app.launch()
        let more = app.buttons["library-more-menu"]
        XCTAssertTrue(more.waitForExistence(timeout: 30))
        more.tap()
        app.buttons["Book Clubs"].tap()
        try signUpIfNeeded(app, name: "Hosted Reader", invitation: fixture.memberInvitation)
        XCTAssertTrue(app.buttons["clubs-join"].waitForExistence(timeout: 15))
        app.buttons["Done"].tap()
        app.open(try XCTUnwrap(URL(string: "enve-book://club/join?code=" + code)))
        let join = app.buttons["clubs-join-confirm"]
        if !join.waitForExistence(timeout: 3) {
            let open = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"].firstMatch
            if open.exists { open.tap() }
        }
        XCTAssertTrue(join.waitForExistence(timeout: 12))
        join.tap()
        let download = app.buttons["clubs-download-copy"]
        XCTAssertTrue(download.waitForExistence(timeout: 12))
        XCTAssertTrue(app.buttons["Choose My Copy"].exists)
        download.tap()
        let continueBook = app.buttons[format == "ebook" ? "Continue Reading" : "Continue Listening"]
        XCTAssertTrue(continueBook.waitForExistence(timeout: 40), app.debugDescription)
        if format == "ebook" {
            continueBook.tap()
            XCTAssertTrue(app.descendants(matching: .any)["reader-screen"].firstMatch.waitForExistence(timeout: 25))
        }
        try await remove(fixture, clubs: [club])
    }

    @MainActor
    func testMemberJoinsChecksInAndDiscussesWithAnotherAccount() async throws {
        guard let endpoint = ProcessInfo.processInfo.environment["ENVE_CLUBS_UI_TEST_URL"],
              endpoint == "http://127.0.0.1:8794" else { throw XCTSkip("Requires the local Book Clubs worker") }
        continueAfterFailure = false
        let fixture = try await makeFixture(endpoint, hostName: "Club Host")
        let token = fixture.hostToken
        let clubName = "Evening Readers " + UUID().uuidString.prefix(6)
        let created = try await send(endpoint, "clubs", method: "POST", token: token, body: [
            "name": clubName,
            "read": ["title": "Hyperion", "author": "Dan Simmons", "checkpoints": [["label": "Chapter 3", "trackPosition": 0.4]]],
        ])
        let club = "clubs/" + (try XCTUnwrap(created["id"] as? String))
        let details = try await send(endpoint, club, token: token)
        let reads = try XCTUnwrap(details["reads"] as? [[String: Any]])
        let read = club + "/reads/" + (try XCTUnwrap(reads.first?["id"] as? String))
        let plan = try await send(endpoint, read, token: token)
        let checkpoints = try XCTUnwrap(plan["checkpoints"] as? [[String: Any]])
        let checkpoint = try XCTUnwrap(checkpoints.first?["id"] as? String)
        let thread = read + "/threads/" + checkpoint
        _ = try await send(endpoint, thread, method: "POST", token: token, body: ["body": "The host’s chapter thoughts"])
        let invitation = try await send(endpoint, club + "/invite", method: "POST", token: token)
        let code = try XCTUnwrap(invitation["code"] as? String)

        let app = XCUIApplication()
        app.launchArguments = ["-imagineScreen", "library"]
        app.launchEnvironment["ENVE_CLUBS_SERVICE_URL"] = endpoint
        app.launch()
        XCTAssertTrue(app.buttons["library-more-menu"].waitForExistence(timeout: 30))
        app.buttons["library-more-menu"].tap()
        app.buttons["Book Clubs"].tap()
        try signUpIfNeeded(app, name: "Guest Reader", invitation: fixture.memberInvitation)
        let join = app.buttons["clubs-join"]
        XCTAssertTrue(join.waitForExistence(timeout: 20))
        XCTAssertTrue(app.staticTexts["clubs-hosting-note"].waitForExistence(timeout: 15))
        XCTAssertFalse(app.buttons["clubs-create"].exists, "A new profile is a member and must not be offered club creation")
        join.tap()
        let input = app.textFields["clubs-invite-code"]
        let displayName = app.textFields["clubs-join-display-name"]
        let confirmJoin = app.buttons["clubs-join-confirm"]
        XCTAssertTrue(input.waitForExistence(timeout: 8))
        XCTAssertTrue(app.descendants(matching: .any)["clubs-destination-address"].firstMatch.label.contains(endpoint), "Joining must name its server")
        let profileName = try XCTUnwrap(displayName.value as? String)
        XCTAssertFalse(profileName.isEmpty)
        XCTAssertNotEqual(profileName, "Display name")
        XCTAssertFalse(confirmJoin.isEnabled)
        app.buttons["Cancel"].tap()
        app.buttons["Done"].tap()
        let invitationURL = try XCTUnwrap(URL(string: "enve-book://club/join?code=" + code))
        app.open(invitationURL)
        if !input.waitForExistence(timeout: 3) {
            let open = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"].firstMatch
            if open.exists { open.tap() }
        }
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        XCTAssertEqual(input.value as? String, code)
        XCTAssertEqual(displayName.value as? String, profileName)
        clear(displayName, in: app)
        XCTAssertFalse(confirmJoin.isEnabled)
        enter("Night Owl", into: displayName, in: app)
        XCTAssertTrue(confirmJoin.isEnabled)
        let keyboardReturn = app.keyboards.buttons["Return"]
        if keyboardReturn.exists { keyboardReturn.tap() }
        let joinScreen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        joinScreen.name = "Book Clubs join with a display name"
        joinScreen.lifetime = .keepAlways
        add(joinScreen)
        confirmJoin.tap()
        XCTAssertTrue(app.navigationBars[String(clubName)].waitForExistence(timeout: 20))
        XCTAssertTrue(app.staticTexts["Hyperion"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["The Track"].waitForExistence(timeout: 10))
        let joinedClub = try await send(endpoint, club, token: token)
        let members = try XCTUnwrap(joinedClub["members"] as? [[String: Any]])
        XCTAssertTrue(members.contains { $0["name"] as? String == "Night Owl" }, "The host should see the member's club display name")

        let discuss = app.buttons["Discuss Chapter 3"]
        for _ in 0..<6 where !discuss.isHittable { app.swipeUp() }
        XCTAssertTrue(discuss.isHittable)
        discuss.tap()
        XCTAssertTrue(app.buttons["clubs-reveal-spoilers"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["The host’s chapter thoughts"].exists)
        app.navigationBars.buttons.firstMatch.tap()
        let checkIn = app.buttons["Mark Chapter 3 complete"]
        for _ in 0..<5 where !checkIn.isHittable { app.swipeUp() }
        XCTAssertTrue(checkIn.isHittable)
        checkIn.tap()
        let confirm = app.buttons["Confirm Check-in"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 8))
        confirm.tap()
        XCTAssertTrue(app.staticTexts["Reached Chapter 3"].firstMatch.waitForExistence(timeout: 12))
        for _ in 0..<5 where !discuss.isHittable { app.swipeUp() }
        discuss.tap()
        XCTAssertTrue(app.staticTexts["The host’s chapter thoughts"].waitForExistence(timeout: 12))
        XCTAssertFalse(app.buttons["clubs-reveal-spoilers"].exists)
        app.buttons["clubs-write-post"].tap()
        let post = app.textViews["clubs-post-body"].firstMatch
        let field = post.exists ? post : app.textFields["clubs-post-body"].firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 8))
        enter("Looking forward to the next chapter", into: field, in: app)
        app.buttons["clubs-post-confirm"].tap()
        XCTAssertTrue(app.staticTexts["Looking forward to the next chapter"].waitForExistence(timeout: 12))
        let returned = try await send(endpoint, thread, token: token)
        let posts = try XCTUnwrap(returned["posts"] as? [[String: Any]])
        XCTAssertTrue(posts.contains { $0["body"] as? String == "Looking forward to the next chapter" && $0["authorName"] as? String == "Night Owl" })
        let shown = XCTAttachment(screenshot: app.screenshot())
        shown.name = "Book Clubs checkpoint thread with posts from two accounts"
        shown.lifetime = .keepAlways
        add(shown)
        try await remove(fixture, clubs: [club])
    }

    @MainActor
    func testHearthShowsBothJoinedClubsAndOpensTheirDiscussion() async throws {
        guard let endpoint = ProcessInfo.processInfo.environment["ENVE_CLUBS_UI_TEST_URL"],
              endpoint == "http://127.0.0.1:8794" else { throw XCTSkip("Requires the local Book Clubs server") }
        continueAfterFailure = false
        func capture(_ name: String) {
            let image = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            image.name = name
            image.lifetime = .keepAlways
            add(image)
        }

        let fixture = try await makeFixture(endpoint, hostName: "Hearth Host")
        let token = fixture.hostToken
        let prompt = "What drew you into this story?"
        let spoiler = "The last letter is from the narrator."
        var clubs: [(id: String, name: String, code: String, title: String)] = []
        var spoilerID = ""
        var firstRead = ""
        var chapterPostID = ""
        let chapter = "Chapter 6"
        let chapterSpoiler = "The hidden door opens at sunrise."
        let dueAt = Int(Date.now.addingTimeInterval(3 * 86_400).timeIntervalSince1970 * 1000)
        for (name, title) in [("Morning Readers", "The Left Hand of Darkness"), ("Evening Readers", "The Dispossessed")] {
            let created = try await send(endpoint, "clubs", method: "POST", token: token, body: [
                "name": name, "read": ["title": title, "author": "Ursula K. Le Guin",
                                      "checkpoints": clubs.isEmpty ? [] : [["label": chapter, "dueAt": dueAt]]],
            ])
            let id = try XCTUnwrap(created["id"] as? String)
            let base = "clubs/" + id
            let invitation = try await send(endpoint, base + "/invite", method: "POST", token: token)
            let code = try XCTUnwrap(invitation["code"] as? String)
            let details = try await send(endpoint, base, token: token)
            let reads = try XCTUnwrap(details["reads"] as? [[String: Any]])
            let reading = base + "/reads/" + (try XCTUnwrap(reads.first?["id"] as? String))
            if clubs.isEmpty {
                firstRead = reading
                let thread = firstRead + "/threads/general"
                _ = try await send(endpoint, thread + "/prompt", method: "PUT", token: token, body: ["body": prompt])
                let post = try await send(endpoint, thread, method: "POST", token: token, body: ["body": spoiler, "isSpoiler": true])
                spoilerID = try XCTUnwrap(post["id"] as? String)
            } else {
                let plan = try await send(endpoint, reading, token: token)
                let checkpoints = try XCTUnwrap(plan["checkpoints"] as? [[String: Any]])
                let checkpointID = try XCTUnwrap(checkpoints.first?["id"] as? String)
                let post = try await send(endpoint, reading + "/threads/" + checkpointID, method: "POST", token: token,
                                          body: ["body": chapterSpoiler, "isSpoiler": true])
                chapterPostID = try XCTUnwrap(post["id"] as? String)
            }
            clubs.append((id, name, code, title))
        }

        let app = XCUIApplication()
        app.launchArguments = ["-imagineScreen", "library"]
        app.launchEnvironment["ENVE_CLUBS_SERVICE_URL"] = endpoint
        app.launch()
        let more = app.buttons["library-more-menu"]
        XCTAssertTrue(more.waitForExistence(timeout: 30))
        more.tap()
        app.buttons["Book Clubs"].tap()
        try signUpIfNeeded(app, name: "Hearth Reader", invitation: fixture.memberInvitation)
        XCTAssertTrue(app.buttons["clubs-join"].waitForExistence(timeout: 20))
        app.buttons["Done"].tap()
        for club in clubs {
            app.open(try XCTUnwrap(URL(string: "enve-book://club/join?code=" + club.code)))
            let confirm = app.buttons["clubs-join-confirm"]
            if !confirm.waitForExistence(timeout: 3) {
                let open = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"].firstMatch
                if open.exists { open.tap() }
            }
            XCTAssertTrue(confirm.waitForExistence(timeout: 12))
            confirm.tap()
            let navigation = app.navigationBars[club.name]
            XCTAssertTrue(navigation.waitForExistence(timeout: 15))
            navigation.buttons["Book Clubs"].tap()
            app.buttons["Done"].tap()
        }
        app.buttons["tab_hearth"].tap()

        func scrollToHearthItem(_ item: XCUIElement) {
            let visibleArea = app.frame.insetBy(dx: 0, dy: 90)
            for _ in 0..<6 {
                let frame = item.frame
                if !frame.isEmpty, visibleArea.contains(CGPoint(x: frame.midX, y: frame.midY)), item.isHittable { return }
                let upper = app.coordinate(withNormalizedOffset: CGVector(dx: 0.56, dy: 0.4))
                let lower = app.coordinate(withNormalizedOffset: CGVector(dx: 0.56, dy: 0.72))
                if !frame.isEmpty, frame.midY < visibleArea.minY {
                    upper.press(forDuration: 0.08, thenDragTo: lower)
                } else {
                    lower.press(forDuration: 0.08, thenDragTo: upper)
                }
            }
            XCTFail("Hearth item did not scroll into view.")
        }

        let morning = app.buttons["clubs-hearth-book-" + clubs[0].id]
        let evening = app.buttons["clubs-hearth-book-" + clubs[1].id]
        XCTAssertTrue(morning.waitForExistence(timeout: 15))
        XCTAssertTrue(evening.exists)
        XCTAssertTrue(morning.label.contains(clubs[0].title) && morning.label.contains(clubs[0].name))
        XCTAssertTrue(evening.label.contains(clubs[1].title) && evening.label.contains(clubs[1].name))
        XCTAssertTrue(evening.label.contains(chapter) && evening.label.contains("Due"))
        scrollToHearthItem(morning)
        capture("Enve Hearth with current books from two clubs")
        morning.tap()

        XCTAssertTrue(app.navigationBars[clubs[0].name].waitForExistence(timeout: 12))
        let discussion = app.buttons["General Discussion"]
        for _ in 0..<6 where !discussion.isHittable { app.swipeUp() }
        XCTAssertTrue(discussion.isHittable)
        capture("Club reading plan from the Hearth")
        discussion.tap()
        XCTAssertTrue(app.staticTexts[prompt].waitForExistence(timeout: 12))
        XCTAssertFalse(app.staticTexts[spoiler].exists)
        app.buttons["clubs-reveal-post-" + spoilerID].tap()
        XCTAssertTrue(app.staticTexts[spoiler].waitForExistence(timeout: 12))
        capture("Club discussion with pinned prompt and a revealed spoiler")
        app.buttons["clubs-hide-post-" + spoilerID].tap()
        XCTAssertFalse(app.staticTexts[spoiler].exists)

        app.navigationBars["General Discussion"].buttons.firstMatch.tap()
        let notes = app.buttons["clubs-reading-notes"]
        for _ in 0..<6 where !notes.isHittable { app.swipeUp() }
        XCTAssertTrue(notes.isHittable)
        notes.tap()
        let addNote = app.buttons["clubs-add-note"]
        XCTAssertTrue(addNote.waitForExistence(timeout: 8))
        addNote.tap()
        XCTAssertTrue(app.staticTexts["Only you can see this note."].waitForExistence(timeout: 8))
        let note = app.textFields["clubs-note-body"]
        let draft = "The opening is worth a reread."
        enter(draft, into: note, in: app)
        app.buttons["clubs-note-save"].tap()
        XCTAssertTrue(app.staticTexts[draft].waitForExistence(timeout: 8))
        let hostNotes = try await send(endpoint, firstRead + "/notes", token: token)
        XCTAssertTrue(try XCTUnwrap(hostNotes["notes"] as? [[String: Any]]).isEmpty)
        capture("Private reading note in the club")

        app.navigationBars["Reading Notes"].buttons.firstMatch.tap()
        app.buttons["Done"].tap()
        let allClubs = app.buttons["All clubs"]
        scrollToHearthItem(allClubs)
        allClubs.tap()
        let feed = app.buttons["clubs-feed"]
        XCTAssertTrue(feed.waitForExistence(timeout: 12))
        feed.tap()
        let morningActivity = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "started " + clubs[0].title)).firstMatch
        let eveningActivity = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "started " + clubs[1].title)).firstMatch
        XCTAssertTrue(morningActivity.waitForExistence(timeout: 12))
        XCTAssertTrue(eveningActivity.exists)
        XCTAssertFalse(app.staticTexts[draft].exists)
        capture("Club feed with both memberships")
        let chapterEvent = app.buttons["clubs-feed-event-" + chapterPostID]
        XCTAssertTrue(chapterEvent.waitForExistence(timeout: 8))
        chapterEvent.tap()
        XCTAssertTrue(app.navigationBars[chapter].waitForExistence(timeout: 12))
        let revealThread = app.buttons["clubs-reveal-spoilers"]
        XCTAssertTrue(revealThread.waitForExistence(timeout: 8))
        XCTAssertFalse(app.staticTexts[chapterSpoiler].exists)
        revealThread.tap()
        XCTAssertTrue(app.staticTexts["From Club Feed"].waitForExistence(timeout: 12))
        XCTAssertFalse(app.staticTexts[chapterSpoiler].exists)
        let revealPost = app.buttons["clubs-reveal-post-" + chapterPostID]
        XCTAssertTrue(revealPost.waitForExistence(timeout: 8))
        revealPost.tap()
        XCTAssertTrue(app.staticTexts[chapterSpoiler].waitForExistence(timeout: 12))
        capture("Checkpoint discussion opened from the Club Feed")
        app.navigationBars[chapter].buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars[clubs[1].name].waitForExistence(timeout: 12))

        try await remove(fixture, clubs: clubs.map { "clubs/" + $0.id })
    }

    @MainActor
    func testBookClubsOpensWithoutAConfiguredServerAndChecksAddressesFirst() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-imagineScreen", "library"]
        app.launch()
        let more = app.buttons["library-more-menu"]
        XCTAssertTrue(more.waitForExistence(timeout: 30))
        more.tap()
        let bookClubs = app.buttons["Book Clubs"]
        XCTAssertTrue(bookClubs.waitForExistence(timeout: 8), "Book Clubs must be reachable without a build-configured server")
        bookClubs.tap()

        let firstConnection = app.buttons["clubs-connect-first"]
        let serverMenu = app.buttons["clubs-server-menu"]
        for _ in 0..<15 where !(firstConnection.exists || serverMenu.exists) { _ = firstConnection.waitForExistence(timeout: 1) }
        // Unreachable last: nothing listens on the discard port, so the check fails without leaving the simulator.
        for rejected in ["https://reader:secret@clubs.example.com", "http://clubs.example.com", "http://127.0.0.1:9"] {
            if firstConnection.exists {
                firstConnection.tap()
            } else {
                serverMenu.tap()
                app.buttons["Connect Another Server"].tap()
            }
            let address = app.textFields["clubs-server-address"]
            XCTAssertTrue(address.waitForExistence(timeout: 8))
            address.tap()
            address.typeText(rejected)
            app.buttons["clubs-server-check"].tap()
            let problem = app.descendants(matching: .any)["clubs-connect-error"].firstMatch
            XCTAssertTrue(problem.waitForExistence(timeout: 20), "\(rejected) must be refused with an explanation")
            XCTAssertFalse(app.buttons["clubs-connect-confirm"].exists, "\(rejected) must not be offered for connection")
            XCTAssertFalse(app.textFields["clubs-signin-username"].exists)
            app.buttons["Cancel"].tap()
            XCTAssertTrue(firstConnection.waitForExistence(timeout: 8) || serverMenu.waitForExistence(timeout: 8))
        }
    }

    @MainActor
    func testSecondServerSignsInWithPasswordAndKeepsClubsSeparate() async throws {
        let environment = ProcessInfo.processInfo.environment
        guard let endpoint = environment["ENVE_CLUBS_UI_TEST_URL"], endpoint == "http://127.0.0.1:8794",
              let second = environment["ENVE_CLUBS_UI_TEST_SECOND_URL"], second.hasPrefix("http://127.0.0.1:"), second != endpoint,
              let username = environment["ENVE_CLUBS_UI_TEST_SECOND_USERNAME"],
              let password = environment["ENVE_CLUBS_UI_TEST_SECOND_PASSWORD"] else {
            throw XCTSkip("Requires a second local Book Clubs server with password sign-in and a member account on it")
        }
        continueAfterFailure = false
        let secondHost = String(second.dropFirst("http://".count))
        let firstHost = String(endpoint.dropFirst("http://".count))
        let fixture = try await makeFixture(endpoint, hostName: "First Server Host")
        let clubName = "First Server Readers " + UUID().uuidString.prefix(6)
        let created = try await send(endpoint, "clubs", method: "POST", token: fixture.hostToken, body: [
            "name": clubName, "read": ["title": "Piranesi", "author": "Susanna Clarke", "checkpoints": []],
        ])
        let club = "clubs/" + (try XCTUnwrap(created["id"] as? String))
        let invitation = try await send(endpoint, club + "/invite", method: "POST", token: fixture.hostToken)
        let code = try XCTUnwrap(invitation["code"] as? String)

        let app = XCUIApplication()
        app.launchArguments = ["-imagineScreen", "library"]
        app.launchEnvironment["ENVE_CLUBS_SERVICE_URL"] = endpoint
        app.launch()
        XCTAssertTrue(app.buttons["library-more-menu"].waitForExistence(timeout: 30))
        app.buttons["library-more-menu"].tap()
        app.buttons["Book Clubs"].tap()
        try signUpIfNeeded(app, name: "Two Server Reader", invitation: fixture.memberInvitation)
        XCTAssertTrue(app.buttons["clubs-join"].waitForExistence(timeout: 20))
        app.buttons["Done"].tap()
        app.open(try XCTUnwrap(URL(string: "enve-book://club/join?code=" + code)))
        let confirmJoin = app.buttons["clubs-join-confirm"]
        if !confirmJoin.waitForExistence(timeout: 3) {
            let open = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"].firstMatch
            if open.exists { open.tap() }
        }
        XCTAssertTrue(confirmJoin.waitForExistence(timeout: 12))
        XCTAssertTrue(app.descendants(matching: .any)["clubs-destination-address"].firstMatch.label.contains(endpoint), "A link without an address joins on the default server")
        confirmJoin.tap()
        let clubBar = app.navigationBars[String(clubName)]
        XCTAssertTrue(clubBar.waitForExistence(timeout: 15))
        clubBar.buttons["Book Clubs"].tap()

        let serverMenu = app.buttons["clubs-server-menu"]
        XCTAssertTrue(serverMenu.waitForExistence(timeout: 8))
        XCTAssertTrue(serverMenu.label.contains(firstHost))
        let firstClub = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", String(clubName))).firstMatch
        XCTAssertTrue(firstClub.waitForExistence(timeout: 8))
        serverMenu.tap()
        app.buttons["Connect Another Server"].tap()
        let address = app.textFields["clubs-server-address"]
        XCTAssertTrue(address.waitForExistence(timeout: 8))
        address.tap()
        address.typeText(second)
        app.buttons["clubs-server-check"].tap()
        let connect = app.buttons["clubs-connect-confirm"]
        XCTAssertTrue(connect.waitForExistence(timeout: 12))
        XCTAssertEqual(app.descendants(matching: .any)["clubs-destination-address"].firstMatch.label, "Address " + second, "The checked server must be shown before connecting")
        connect.tap()

        XCTAssertTrue(serverMenu.waitForExistence(timeout: 8))
        XCTAssertTrue(serverMenu.label.contains(secondHost), "Servers that share a name are told apart by address")
        XCTAssertFalse(firstClub.exists, "Clubs from the first server must not appear under the second")
        let signInUsername = app.textFields["clubs-signin-username"]
        if !app.buttons["clubs-join"].waitForExistence(timeout: 3) {
            if !signInUsername.waitForExistence(timeout: 8) { app.buttons["Sign In"].firstMatch.tap() }
            XCTAssertTrue(signInUsername.waitForExistence(timeout: 8))
            XCTAssertEqual(app.descendants(matching: .any)["clubs-destination-address"].firstMatch.label, "Address " + second, "Credentials must name their destination")
            signInUsername.tap()
            signInUsername.typeText(username)
            let secret = app.secureTextFields["clubs-signin-password"]
            secret.tap()
            secret.typeText(password)
            let destination = XCTAttachment(screenshot: app.screenshot())
            destination.name = "Password sign-in naming the second server"
            destination.lifetime = .keepAlways
            add(destination)
            app.buttons["clubs-signin-confirm"].tap()
        }
        XCTAssertTrue(app.buttons["clubs-join"].waitForExistence(timeout: 20))
        XCTAssertTrue(serverMenu.label.contains(secondHost))
        XCTAssertFalse(firstClub.exists, "Signing in to the second server must not surface the first server's clubs")

        serverMenu.tap()
        app.buttons[firstHost].tap()
        XCTAssertTrue(firstClub.waitForExistence(timeout: 12), "Switching back shows the first server's clubs again")
        XCTAssertTrue(serverMenu.label.contains(firstHost))

        serverMenu.tap()
        app.buttons["Manage Servers"].tap()
        let actions = app.buttons["Actions for " + secondHost]
        XCTAssertTrue(actions.waitForExistence(timeout: 8))
        actions.tap()
        app.buttons["Remove from This Device"].tap()
        let confirmRemoval = app.buttons["Remove Server"]
        XCTAssertTrue(confirmRemoval.waitForExistence(timeout: 8))
        confirmRemoval.tap()
        let removed = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: actions)
        await fulfillment(of: [removed], timeout: 15)
        XCTAssertTrue(app.buttons["Actions for " + firstHost].exists, "Removing one server keeps the other")

        try await remove(fixture, clubs: [club])
    }

    private struct Fixture {
        let endpoint: String
        let adminToken: String
        let hostToken: String
        let memberInvitation: String?
    }

    // New profiles are members, so the local administrator promotes the fixture host before it creates a club.
    private func makeFixture(_ endpoint: String, hostName: String, catalog: String? = nil) async throws -> Fixture {
        let admin = try await administratorToken(endpoint)
        let discovery = try await send(endpoint, "discovery")
        let registration = discovery["registration"] as? String ?? "open"
        if registration == "closed" { throw XCTSkip("The local server is not accepting new profiles") }
        var invitations: [String] = []
        if registration == "invite" {
            for _ in 0..<2 {
                let invitation = try await send(endpoint, "admin/invitations", method: "POST", token: admin, body: [:])
                invitations.append(try XCTUnwrap(invitation["code"] as? String))
            }
        }
        var profile: [String: Any] = ["name": hostName]
        if let invitation = invitations.first { profile["invitation"] = invitation }
        let host = try await send(endpoint, "accounts", method: "POST", body: profile)
        let hostToken = try XCTUnwrap(host["token"] as? String)
        let hostID = try XCTUnwrap((host["account"] as? [String: Any])?["id"] as? String)
        _ = try await send(endpoint, "admin/accounts/" + hostID, method: "PATCH", token: admin, body: ["role": "host", "canHost": true])
        if let catalog {
            _ = try await send(endpoint, "admin/catalogs/\(catalog)/grants/\(hostID)", method: "PUT", token: admin, body: [:])
        }
        return Fixture(endpoint: endpoint, adminToken: admin, hostToken: hostToken, memberInvitation: invitations.last)
    }

    // A password administrator must be given by username and password: recovery sign-in would rotate its key.
    private func administratorToken(_ endpoint: String) async throws -> String {
        let environment = ProcessInfo.processInfo.environment
        var credentials: [String: Any]?
        if let username = environment["ENVE_CLUBS_UI_TEST_ADMIN_USERNAME"], let password = environment["ENVE_CLUBS_UI_TEST_ADMIN_PASSWORD"] {
            credentials = ["username": username, "password": password]
        } else if let key = environment["ENVE_CLUBS_UI_TEST_ADMIN_RECOVERY_KEY"] {
            credentials = ["recoveryKey": key]
        } else if let path = environment["ENVE_CLUBS_UI_TEST_ADMIN_SEED"],
                  let seed = try JSONSerialization.jsonObject(with: Data(contentsOf: URL(fileURLWithPath: path))) as? [String: Any],
                  let key = seed["recoveryKey"] as? String {
            credentials = ["recoveryKey": key]
        }
        guard let credentials else {
            throw XCTSkip("Requires the local administrator: set ENVE_CLUBS_UI_TEST_ADMIN_SEED, ENVE_CLUBS_UI_TEST_ADMIN_RECOVERY_KEY, or ENVE_CLUBS_UI_TEST_ADMIN_USERNAME and ENVE_CLUBS_UI_TEST_ADMIN_PASSWORD")
        }
        let session = try await send(endpoint, "sessions", method: "POST", body: credentials)
        return try XCTUnwrap(session["token"] as? String)
    }

    private func remove(_ fixture: Fixture, clubs: [String]) async throws {
        for club in clubs {
            _ = try await send(fixture.endpoint, club, method: "DELETE", token: fixture.hostToken)
        }
        _ = try await send(fixture.endpoint, "me", method: "DELETE", token: fixture.hostToken)
        _ = try await send(fixture.endpoint, "me/session", method: "DELETE", token: fixture.adminToken)
    }

    // An empty SwiftUI field reports its placeholder as its value.
    @MainActor
    private func text(in field: XCUIElement) -> String {
        let value = field.value as? String ?? ""
        return value == field.placeholderValue ? "" : value
    }

    @MainActor
    private func waitForText(_ expected: String, in field: XCUIElement, timeout: TimeInterval) -> Bool {
        let shown = expected.isEmpty ? field.placeholderValue ?? "" : expected
        let matched = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@ OR value == %@", expected, shown), object: field)
        return XCTWaiter.wait(for: [matched], timeout: timeout) == .completed
    }

    // Taps the element itself, never a point inside its frame: padding around a field is part of the frame but not of the editor.
    @MainActor
    private func focus(_ field: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        // Focus is reported on the field or on the editor inside it, the same rule typeText applies.
        let hasFocus = NSPredicate(format: "hasKeyboardFocus == true")
        let candidates = app.descendants(matching: .any).matching(identifier: field.identifier)
        let own = candidates.matching(hasFocus).firstMatch
        let inner = candidates.containing(hasFocus).firstMatch
        for _ in 0..<3 where !(own.exists || inner.exists) {
            field.tap()
            _ = own.waitForExistence(timeout: 2) || inner.waitForExistence(timeout: 1)
        }
        XCTAssertTrue(own.exists || inner.exists, "The field must hold keyboard focus before typing", file: file, line: line)
    }

    // Selects the whole line before deleting, so the result does not depend on where the caret landed or how long the text is.
    @MainActor
    private func clear(_ field: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        focus(field, in: app, file: file, line: line)
        for _ in 0..<2 where !text(in: field).isEmpty {
            field.tap(withNumberOfTaps: 3, numberOfTouches: 1)
            field.typeText(XCUIKeyboardKey.delete.rawValue)
            if waitForText("", in: field, timeout: 2) { break }
            field.press(forDuration: 1.2)
            let selectAll = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Select All")).firstMatch
            guard selectAll.waitForExistence(timeout: 3) else { continue }
            selectAll.tap()
            field.typeText(XCUIKeyboardKey.delete.rawValue)
        }
        XCTAssertTrue(waitForText("", in: field, timeout: 3), "The field must be empty before new text is typed", file: file, line: line)
    }

    // Verify the last keystroke reached the field before submitting.
    @MainActor
    private func enter(_ entered: String, into field: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        focus(field, in: app, file: file, line: line)
        field.typeText(entered)
        for _ in 0..<2 where !waitForText(entered, in: field, timeout: 3) {
            let shown = field.value as? String ?? ""
            guard entered.hasPrefix(shown), shown.count < entered.count else { break }
            field.typeText(String(entered.dropFirst(shown.count)))
        }
        XCTAssertEqual(field.value as? String, entered, "The field must show exactly what was typed before it is submitted", file: file, line: line)
    }

    @MainActor
    private func signUpIfNeeded(_ app: XCUIApplication, name: String, invitation: String?) throws {
        let signedIn = app.buttons["clubs-join"]
        let displayName = app.textFields["clubs-display-name"]
        let createProfile = app.buttons["Create Profile"]
        for _ in 0..<20 where !(signedIn.exists || displayName.exists || createProfile.exists) {
            _ = signedIn.waitForExistence(timeout: 1)
        }
        if signedIn.exists { return }
        if !displayName.exists { createProfile.tap() }
        XCTAssertTrue(displayName.waitForExistence(timeout: 8))
        displayName.tap()
        displayName.typeText(name)
        let username = app.textFields["clubs-username"]
        if username.exists {
            username.tap()
            username.typeText("reader-" + UUID().uuidString.prefix(8).lowercased())
            let password = app.secureTextFields["clubs-password"]
            password.tap()
            password.typeText("Fixture " + UUID().uuidString)
        }
        let signupInvitation = app.textFields["clubs-signup-invitation"]
        if signupInvitation.exists {
            signupInvitation.tap()
            signupInvitation.typeText(try XCTUnwrap(invitation, "This server needs a sign-up invitation for the member profile"))
        }
        app.buttons["Create Clubs Profile"].tap()
        let savedKey = app.buttons["clubs-recovery-saved"]
        XCTAssertTrue(savedKey.waitForExistence(timeout: 20), "A new profile must be shown its recovery key")
        savedKey.tap()
    }

    private func send(_ endpoint: String, _ path: String, method: String = "GET", token: String? = nil,
                      body: [String: Any]? = nil) async throws -> [String: Any] {
        var request = URLRequest(
            url: try XCTUnwrap(URL(string: endpoint + "/v1/" + path)),
            cachePolicy: .reloadIgnoringLocalCacheData
        )
        request.httpMethod = method
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        if let body {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = try XCTUnwrap((response as? HTTPURLResponse)?.statusCode)
        XCTAssertTrue((200..<300).contains(status), "\(method) \(path) returned \(status)")
        return try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
    }
}
