import XCTest

final class ReaderTTSControlsUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    @MainActor
    func testBookPronunciationEditor() throws {
        let app = try launchSpeakingReader()
        app.buttons["Voice and speed"].firstMatch.tap()
        let button = app.buttons["Pronunciations"].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        let find = app.buttons["pronunciation-find-names"].firstMatch
        XCTAssertTrue(find.waitForExistence(timeout: 5))
        find.tap()
        XCTAssertTrue(find.waitForNonExistence(timeout: 15))
        let written = app.textFields["As written"].firstMatch
        XCTAssertTrue(written.waitForExistence(timeout: 5))
        written.tap()
        written.typeText("Dr.")
        let spoken = app.textFields["Say as"].firstMatch
        spoken.tap()
        spoken.typeText("Doctor")
        app.buttons["Add rule"].firstMatch.tap()
        app.swipeUp()
        XCTAssertTrue(app.switches["Enable pronunciation for Dr."].firstMatch.waitForExistence(timeout: 5))
        attachScreenshot(app, name: "book-pronunciations")
    }

    @MainActor
    func testCenterTapRestoresReaderControlsDuringSpeech() throws {
        let app = try launchSpeakingReader()
        let center = app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45))
        let contents = app.buttons["Contents"].firstMatch
        if contents.exists {
            center.tap()
            XCTAssertTrue(contents.waitForNonExistence(timeout: 5))
        }

        center.tap()

        XCTAssertTrue(contents.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Appearance"].firstMatch.isHittable)
        XCTAssertTrue(app.buttons["Search"].firstMatch.isHittable)
        let pause = app.buttons["Pause reading aloud"].firstMatch
        XCTAssertTrue(pause.isHittable)
        let disappeared = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: contents)
        disappeared.isInverted = true
        XCTAssertEqual(XCTWaiter.wait(for: [disappeared], timeout: 5), .completed)

        app.buttons["Appearance"].firstMatch.tap()
        let appearance = app.scrollViews.containing(.button, identifier: "Paged").firstMatch
        XCTAssertTrue(appearance.waitForExistence(timeout: 5))
        dismissSheet(appearance, in: app)
        XCTAssertTrue(appearance.waitForNonExistence(timeout: 5))
        if !contents.isHittable { center.tap() }
        XCTAssertTrue(contents.waitForExistence(timeout: 5))
        XCTAssertTrue(pause.exists)

        contents.tap()
        let chapters = app.otherElements["reader-contents-tray"].firstMatch
        XCTAssertTrue(chapters.waitForExistence(timeout: 5))
        dismissSheet(chapters, in: app)
        XCTAssertTrue(chapters.waitForNonExistence(timeout: 5))
        if !pause.isHittable { center.tap() }
        XCTAssertTrue(pause.waitForExistence(timeout: 5))
        attachScreenshot(app, name: "tts-reader-controls-without-stopping")
    }

    @MainActor
    func testCompactControlsOpenSpeechSettingsAndExpandReader() throws {
        let app = try launchSpeakingReader()
        let center = app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45))
        let contents = app.buttons["Contents"].firstMatch
        if contents.exists { center.tap() }
        let controls = app.descendants(matching: .any)["reader-tts-controls"].firstMatch
        XCTAssertTrue(controls.waitForExistence(timeout: 5))
        XCTAssertTrue(controls.buttons["Previous paragraph"].isHittable)
        XCTAssertTrue(controls.buttons["Next paragraph"].isHittable)
        controls.buttons["Next paragraph"].tap()
        controls.buttons["Previous paragraph"].tap()
        let expand = app.buttons["Show reader controls"].firstMatch
        XCTAssertTrue(expand.isHittable)
        attachScreenshot(app, name: "tts-compact-controls")
        expand.tap()
        XCTAssertTrue(contents.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Pause reading aloud"].firstMatch.isHittable)

        app.buttons["Voice and speed"].firstMatch.tap()
        let sheet = app.descendants(matching: .any)["reader-tts-sheet"].firstMatch
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Pause"].firstMatch.exists)
        XCTAssertTrue(app.buttons["Previous paragraph"].firstMatch.exists)
        XCTAssertTrue(app.buttons["Next paragraph"].firstMatch.exists)
        let pace = sheet.sliders.firstMatch
        XCTAssertTrue(pace.isHittable)
        pace.adjust(toNormalizedSliderPosition: 1)
        XCTAssertTrue(sheet.staticTexts["3.00×"].waitForExistence(timeout: 5))
        pace.adjust(toNormalizedSliderPosition: 0.2)
        let chooseVoice = app.buttons["Choose a voice"].firstMatch
        for _ in 0..<4 where !chooseVoice.isHittable { sheet.swipeUp() }
        XCTAssertTrue(chooseVoice.isHittable)
        chooseVoice.tap()
        XCTAssertTrue(app.buttons["Back"].firstMatch.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["tts-engine-apple"].exists)
        XCTAssertTrue(app.buttons["tts-engine-kokoro"].exists)
        XCTAssertTrue(app.buttons["tts-engine-supertonic3"].exists)
        XCTAssertTrue(app.buttons["tts-engine-pocket"].exists)
        let engineCount = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "tts-engine-")).count
        if #available(iOS 18, *) {
            XCTAssertTrue(app.buttons["tts-engine-phonon"].exists)
            XCTAssertEqual(engineCount, 5)
        } else {
            XCTAssertEqual(engineCount, 4)
        }
        attachScreenshot(app, name: "reader-narration-engines")
        app.buttons["Back"].firstMatch.tap()
        XCTAssertTrue(app.buttons["Pause"].firstMatch.waitForExistence(timeout: 5))
        attachScreenshot(app, name: "tts-full-controls-while-playing")
        dismissSheet(sheet, in: app)
        XCTAssertTrue(sheet.waitForNonExistence(timeout: 5))
        if !app.buttons["Pause reading aloud"].firstMatch.isHittable { center.tap() }
        XCTAssertTrue(app.buttons["Pause reading aloud"].firstMatch.waitForExistence(timeout: 5))
    }

    @MainActor
    func testPausedSpeechSettingsKeepTheSessionResumable() throws {
        let app = try launchSpeakingReader()
        let center = app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45))
        app.buttons["Pause reading aloud"].firstMatch.tap()
        let resume = app.buttons["Resume reading aloud"].firstMatch
        XCTAssertTrue(resume.waitForExistence(timeout: 5))

        app.buttons["Voice and speed"].firstMatch.tap()

        let sheet = app.descendants(matching: .any)["reader-tts-sheet"].firstMatch
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Read aloud"].firstMatch.exists)
        XCTAssertTrue(app.buttons["Stop reading"].firstMatch.exists)
        dismissSheet(sheet, in: app)
        XCTAssertTrue(sheet.waitForNonExistence(timeout: 5))
        if !resume.isHittable { center.tap() }
        XCTAssertTrue(resume.waitForExistence(timeout: 5))
        resume.tap()
        XCTAssertTrue(app.buttons["Pause reading aloud"].firstMatch.waitForExistence(timeout: 5))
    }

    @MainActor
    func testVoiceSampleLeavesBookPausedAndResumable() throws {
        let app = try launchSpeakingReader()
        app.buttons["Voice and speed"].firstMatch.tap()
        let sheet = app.descendants(matching: .any)["reader-tts-sheet"].firstMatch
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        let chooseVoice = app.buttons["Choose a voice"].firstMatch
        for _ in 0..<4 where !chooseVoice.isHittable { sheet.swipeUp() }
        chooseVoice.tap()
        let sample = app.buttons["Play sample of Apple voices"].firstMatch
        XCTAssertTrue(sample.waitForExistence(timeout: 5))
        sample.tap()
        let stop = app.buttons["tts-sample-stop"]
        XCTAssertTrue(stop.waitForExistence(timeout: 5))
        attachScreenshot(app, name: "voice-sample-controls")
        if stop.exists { stop.tap() }
        XCTAssertTrue(stop.waitForNonExistence(timeout: 5))
        app.buttons["Back"].firstMatch.tap()
        let resume = app.buttons["Read aloud"].firstMatch
        XCTAssertTrue(resume.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Stop reading"].firstMatch.exists)
        resume.tap()
        XCTAssertTrue(app.buttons["Pause"].firstMatch.waitForExistence(timeout: 10))
    }

    @MainActor
    func testInstalledKokoroSampleUsesNeuralAudioAndLeavesBookPaused() throws {
        let app = try launchSpeakingReader()
        app.buttons["Voice and speed"].firstMatch.tap()
        let sheet = app.descendants(matching: .any)["reader-tts-sheet"].firstMatch
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        let chooseVoice = app.buttons["Choose a voice"].firstMatch
        for _ in 0..<4 where !chooseVoice.isHittable { sheet.swipeUp() }
        chooseVoice.tap()
        let sample = app.buttons["Play sample of Kokoro"].firstMatch
        guard sample.waitForExistence(timeout: 5) else { throw XCTSkip("Requires Kokoro installed on the simulator") }
        sample.tap()
        let playing = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "Playing sample · Kokoro")).firstMatch
        XCTAssertTrue(playing.waitForExistence(timeout: 60))
        attachScreenshot(app, name: "kokoro-voice-sample")
        let stop = app.buttons["tts-sample-stop"]
        if stop.exists { stop.tap() }
        app.buttons["Back"].firstMatch.tap()
        XCTAssertTrue(app.buttons["Read aloud"].firstMatch.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Stop reading"].firstMatch.exists)
    }

    @MainActor
    private func launchSpeakingReader() throws -> XCUIApplication {
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "reader-scrolling", withExtension: "epub"))
        let app = XCUIApplication()
        app.launchEnvironment["ENVE_READER_FIXTURE_BASE64"] = try Data(contentsOf: fixture).base64EncodedString()
        app.launchArguments = [
            "-imagineScreen", "footnotefixture",
            "-imagineFixture", "reader-tts-controls-\(UUID().uuidString).epub",
            "--exercise-tts-play", "-ebookTTS.engine", "apple", "-ebookTTS.rate", "1",
        ]
        if let renderer = ProcessInfo.processInfo.environment["ENVE_READER_ENGINE"] {
            app.launchArguments.append("--reader-engine=\(renderer)")
        }
        app.launch()
        XCTAssertTrue(app.descendants(matching: .any)["reader-screen"].waitForExistence(timeout: 30))
        let pause = app.buttons["Pause reading aloud"].firstMatch
        if !pause.waitForExistence(timeout: 15) {
            app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45)).tap()
        }
        XCTAssertTrue(pause.waitForExistence(timeout: 5))
        return app
    }

    @MainActor
    private func dismissSheet(_ sheet: XCUIElement, in app: XCUIApplication) {
        sheet.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.005)).press(
            forDuration: 0.1,
            thenDragTo: app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.96))
        )
    }

    @MainActor
    private func attachScreenshot(_ app: XCUIApplication, name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
