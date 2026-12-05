import Foundation
import ReadiumShared
import Testing
import UIKit

@testable import enve

@Suite(.serialized)
@MainActor
struct BookOrbitIssue60LiveTests {
    private struct Configuration: Decodable {
        let base_url: String
        let username: String
        let password: String
        let library_id: Int
        let book_id: Int
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["ENVE_BOOKORBIT_ISSUE60_CONFIG"] != nil
        && ProcessInfo.processInfo.environment["ENVE_BOOKORBIT_ISSUE60_UI"] == nil))
    func twoDevicesRestoreNarrationAndReadingThroughTheServer() async throws {
        let config = try configuration()
        let firstProfile = try SyncTestProfile()
        let secondProfile = try SyncTestProfile()
        let first = firstProfile.session
        let second = secondProfile.session
        do {
            let (a, firstBook) = try await connect(config, session: first)
            let (b, secondBook) = try await connect(config, session: second)
            let firstFile = try await a.downloadEbook(for: firstBook, onProgress: nil)
            let secondFile = try await b.downloadEbook(for: secondBook, onProgress: nil)
            #expect(firstFile != secondFile)
            let prepared = try await first.playback.mediaOverlay.prepareAudioTracks(for: firstBook)
            let clip = try #require(prepared.timeline.clips.firstIndex { $0.textHref.hasSuffix("two.xhtml") && $0.fragmentId == "s5" })
            let time = try #require(prepared.timeline.audioTime(forClipIndex: clip)) + 2.5
            let locator = try #require(prepared.timeline.textLocatorJSONString(clipIndex: clip, audioTime: time, totalProgression: 0.85, isNarration: true))
            try await a.updateEbookProgress(for: firstBook, progress: 0.85, epubLocator: locator)
            let remote = try #require(await b.fetchEbookProgress(for: secondBook))
            let raw = try #require(remote.locator)
            let resolved = try #require(await EpubCFI.resolvingMediaOverlayLocator(raw, epubFileURL: secondFile))
            #expect(try Locator(jsonString: resolved).href.string.hasSuffix("two.xhtml"))

            var resumed = secondBook
            resumed.epubLocator = raw
            resumed.ebookProgress = remote.progress
            resumed.lastUpdate = remote.updatedAt ?? .distantPast
            let secondPrepared = try await second.playback.mediaOverlay.prepareAudioTracks(for: resumed)
            #expect(abs(await second.playback.mediaOverlay.resumeTime(for: resumed, result: secondPrepared) - time) < 0.1)
            try await second.playback.mediaOverlay.play(secondBook, presentPlayer: false)
            #expect(second.playback.controller.snapshot.isOverlayPlaybackActive)
            #expect(abs(second.playback.controller.snapshot.position - time) < 2)
            second.playback.controller.pause()

            try await verifyReader(secondBook, session: second, expected: "CHAPTER TWO SENTENCE 5", audioTime: time)
            let committed = try #require(await a.fetchEbookProgress(for: firstBook))
            let committedLocations = committed.locator.flatMap(EpubCFI.jsonObject)?["locations"] as? [String: Any]
            #expect((committedLocations?["enveSpokenTime"] as? Double ?? 0) >= 100)

            let reading = #"{"href":"EPUB/one.xhtml","type":"application/xhtml+xml","locations":{"fragments":["s3","t=20"],"totalProgression":0.2,"enveNarration":false}}"#
            try await a.updateEbookProgress(for: firstBook, progress: 0.2, epubLocator: reading)
            let text = try #require(await b.fetchEbookProgress(for: secondBook))
            #expect(EpubLocationBridge.narratedAudioTime(from: text.locator) == nil)
            let textRaw = try #require(text.locator)
            let textLocator = try #require(await EpubCFI.resolvingMediaOverlayLocator(textRaw, epubFileURL: secondFile))
            #expect(try Locator(jsonString: textLocator).href.string.hasSuffix("one.xhtml"))
            #expect(try Locator(jsonString: textLocator).locations.fragments.contains("s3"))
            let advancedText = #"{"href":"EPUB/two.xhtml","type":"application/xhtml+xml","locations":{"cfi":"epubcfi(/6/4!/4/14[s6]/1:50)","totalProgression":0.95}}"#
            try await a.updateEbookProgress(for: firstBook, progress: 0.95, epubLocator: advancedText)
            let syncedText = try #require(await b.fetchEbookProgress(for: secondBook))
            let tied = try #require(syncedText.locator)
            let exact = try #require(await EpubCFI.resolvingExactTextBookmark(tied, epubFileURL: secondFile))
            let passage = try Locator(jsonString: exact)
            #expect(passage.href.string.hasSuffix("two.xhtml"))
            #expect(passage.text.highlight?.isEmpty == false)
            let followingClip = try #require(prepared.timeline.clips.firstIndex { $0.textHref.hasSuffix("two.xhtml") && $0.fragmentId == "s6" })
            let followingTime = try #require(prepared.timeline.audioTime(forClipIndex: followingClip))
            try await verifyReader(secondBook, session: second, expected: "CHAPTER TWO SENTENCE 6", audioTime: followingTime)
            await firstProfile.tearDown()
            await secondProfile.tearDown()
        } catch {
            await firstProfile.tearDown()
            await secondProfile.tearDown()
            throw error
        }
    }

    private func connect(_ config: Configuration, session: ProfileSession) async throws -> (BookOrbitProvider, Book) {
        let provider = BookOrbitProvider(connection: ServerConnection(name: "BookOrbit Verification", url: config.base_url,
            type: .bookOrbit, username: config.username, password: config.password), profileSession: session)
        #expect(try await provider.validateConnection())
        #expect(try await provider.currentUserIsAdmin() == false)
        session.providerConnections.connections = [provider.connection]
        let books = try await provider.fetchBooks(libraryId: String(config.library_id))
        #expect(books.count == 2)
        await session.bookStore.upsertBooks(books)
        for book in books { session.appState.hotCache.insert(book) }
        let library = LibraryModel(profileSession: session)
        await library.bootstrap()
        #expect(library.displayBooks.count == 1)
        let ebook = try #require(books.first { $0.mediaType == .ebook })
        #expect(ebook.hasEPUB3MediaOverlay)
        #expect(await session.playback.linker.linkedAudiobookAsync(for: ebook) != nil)
        return (provider, ebook)
    }

    private func verifyReader(_ book: Book, session: ProfileSession, expected: String, audioTime: TimeInterval? = nil) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previous = scene.keyWindow
        let window = UIWindow(windowScene: scene)
        let reader = ClassicReaderModel(book: book, providerResolver: session.providerConnections, profileSession: session)
        reader.startIfNeeded()
        window.frame = scene.coordinateSpace.bounds
        do {
            let deadline = ContinuousClock.now.advanced(by: .seconds(45))
            var rendered = false
            while ContinuousClock.now < deadline {
                if let adapter = reader.activeReaderEngineAdapter {
                    if window.rootViewController !== adapter.viewController {
                        window.rootViewController = adapter.viewController
                        window.makeKeyAndVisible()
                        window.layoutIfNeeded()
                        adapter.viewController.view.layoutIfNeeded()
                    }
                    if await adapter.currentPageText()?.contains(expected) == true { rendered = true; break }
                }
                if case .failed(let error) = reader.state { throw error }
                try await Task.sleep(for: .milliseconds(150))
            }
            #expect(rendered, "The second device should render the saved sentence")
            if rendered, let audioTime {
                reader.toggleReadAloud()
                let playbackDeadline = ContinuousClock.now.advanced(by: .seconds(15))
                while reader.overlayPlayer?.isPlaying != true, ContinuousClock.now < playbackDeadline {
                    try await Task.sleep(for: .milliseconds(100))
                }
                let player = try #require(reader.overlayPlayer)
                #expect(player.isPlaying)
                let seekDeadline = ContinuousClock.now.advanced(by: .seconds(1))
                while player.currentTime < audioTime - 0.25, ContinuousClock.now < seekDeadline {
                    try await Task.sleep(for: .milliseconds(25))
                }
                let resumedTime = player.currentTime
                #expect(resumedTime >= audioTime - 0.25 && resumedTime < audioTime + 1.5)
                try await Task.sleep(for: .milliseconds(500))
                reader.toggleReadAloudPlayback()
                let saved = try #require(session.appState.libraryCache.bookInMemory(uniqueId: book.uniqueId)?.epubLocator)
                #expect((EpubCFI.jsonObject(saved)?["locations"] as? [String: Any])?["enveNarration"] as? Bool == true)
            }
            await reader.retire()
            window.isHidden = true
            window.rootViewController = nil
            previous?.makeKeyAndVisible()
        } catch {
            await reader.retire()
            window.isHidden = true
            window.rootViewController = nil
            previous?.makeKeyAndVisible()
            throw error
        }
    }

    private func configuration() throws -> Configuration {
        let path = try #require(ProcessInfo.processInfo.environment["ENVE_BOOKORBIT_ISSUE60_CONFIG"])
        return try JSONDecoder().decode(Configuration.self, from: Data(contentsOf: URL(fileURLWithPath: path)))
    }
}
