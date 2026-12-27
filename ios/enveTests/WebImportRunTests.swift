import Foundation
import Testing
@testable import enve

@MainActor
struct WebImportRunTests {
    private let page = URL(string: "https://forums.spacebattles.com/threads/rivers.123/reader/page-2")!

    @Test func waitsAreBoundedAcrossPages() {
        let run = WebImportRun()
        let delays = (0...3).map { run.retrySeconds(url: page, header: nil, attempt: $0) }
        #expect(delays == [15, 30, 60, nil])
        #expect(run.retrySeconds(url: page, header: "180", attempt: 0) == 180)
        #expect(run.retrySeconds(url: page, header: "180", attempt: 1) == nil)
        #expect(run.retrySeconds(url: page, header: "0", attempt: 0) == 2)
        #expect(run.retrySeconds(url: page, header: "9999999999999999999999", attempt: 0) == nil)
        let date = Date(timeIntervalSince1970: 0)
        let seconds = run.retrySeconds(url: page, header: "Thu, 01 Jan 1970 00:00:04 GMT", attempt: 0, now: date)
        #expect(seconds == 4)
        #expect(WebImportRun().retrySeconds(url: page, header: "301", attempt: 0) == nil)
    }

    @Test func ao3OnlyRetriesEntireWorkOnce() throws {
        let run = WebImportRun()
        let whole = try #require(URL(string: "https://archiveofourown.org/works/42?view_full_work=true"))
        let chapter = try #require(URL(string: "https://archiveofourown.org/works/42/chapters/123"))
        #expect(run.retrySeconds(url: whole, header: "1", attempt: 0) == 60)
        #expect(run.retrySeconds(url: whole, header: "90", attempt: 0) == 90)
        #expect(run.retrySeconds(url: whole, header: "90", attempt: 1) == nil)
        #expect(run.retrySeconds(url: chapter, header: "90", attempt: 0) == nil)
        #expect(!WebStoryPageCache.eligible(whole))
    }

    @Test func cancellationClearsWaitingMessage() async {
        var notices: [String?] = []
        let run = WebImportRun { notices.append($0) }
        let wait = Task { try await run.pause(180) }
        wait.cancel()
        do {
            try await wait.value
            Issue.record("Cancelled delay completed")
        } catch {
            #expect(error is CancellationError)
        }
        #expect(notices == ["The site asked Enve to wait. Retrying in 180 seconds.", nil])
    }

    @Test func rejectsPrivateResponsesAndUnrecognizedQueries() throws {
        for headers in [
            ["Cache-Control": "private"], ["Cache-Control": "no-store"], ["Set-Cookie": "session=test"],
            ["Vary": "Accept-Encoding, Cookie"]
        ] {
            let response = try #require(HTTPURLResponse(url: page, statusCode: 200, httpVersion: nil, headerFields: headers))
            #expect(!WebStoryPageCache.isPublic(response, for: page))
        }
        let signed = try #require(URL(string: page.absoluteString + "?token=test"))
        let chapter = try #require(URL(string: "https://www.royalroad.com/fiction/42/book/chapter/22/name"))
        #expect(!WebStoryPageCache.eligible(signed))
        #expect(WebStoryPageCache.eligible(chapter))
    }

    @Test func resumeSurvivesRelaunchButStaysWithinOneSourceAndProfile() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let profile = root.appendingPathComponent("one")
        let cache = WebStoryPageCache(root: profile, source: "item-1")
        let chapter = try #require(URL(string: "https://www.royalroad.com/fiction/42/book/chapter/22/name"))
        let page = WebStoryPage(
            url: chapter, title: "River", storyTitle: "Way home", author: nil, siteName: "Royal Road",
            language: "en", excerpt: "", html: "<p>The river rose.</p>", wordCount: 3, storyURL: nil, chapters: []
        )
        await cache.save(.page(page), url: chapter, script: nil)
        let restored = WebStoryPageCache(root: profile, source: "item-1")
        guard case .page(let result) = await restored.load(chapter, script: nil) else {
            Issue.record("Public page was not restored")
            return
        }
        #expect(result.html == page.html)
        let different = WebStoryPageCache(root: profile, source: "item-2")
        let other = WebStoryPageCache(root: root.appendingPathComponent("two"), source: "item-1")
        #expect(await different.load(chapter, script: nil) == nil)
        #expect(await other.load(chapter, script: nil) == nil)
        let files = FileManager.default.enumerator(at: profile, includingPropertiesForKeys: [.isRegularFileKey])
        while let file = files?.nextObject() as? URL {
            try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -7200)], ofItemAtPath: file.path)
        }
        #expect(await restored.load(chapter, script: nil) == nil)
        await cache.save(.page(page), url: chapter, script: nil)
        await cache.clear()
        #expect(await restored.load(chapter, script: nil) == nil)
    }
}
