import Foundation
import ReadiumNavigator
import ReadiumShared
import ReadiumZIPFoundation
import Testing
import UIKit
import WebKit

@testable import enve

@Suite(.serialized)
@MainActor
struct ReaderOfflineOpeningTests {
    enum ServerMode: String, CaseIterable, Sendable {
        case reachable, refused, nonresponsive, unavailable
    }

    @available(iOS 17.2, *)
    @Test func foliateParsesRefinedEPUBMetadataOnSupportedWebKit() async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let fixture = try Fixture(mode: .reachable)
        let previousWindow = scene.keyWindow
        let window = UIWindow(windowScene: scene)
        var prepared: FoliateReaderEngineAdapter?
        do {
            let file = try await fixture.writeEPUB(metadata: """
                <dc:identifier id="id">grouping-fixture</dc:identifier>
                <dc:title>Alternate title</dc:title><dc:title id="main">The Harbor</dc:title>
                <meta refines="#main" property="title-type">main</meta>
                <dc:language>en</dc:language>
                <dc:creator id="ada">Ada Harbor</dc:creator><dc:creator id="bram">Bram Stone</dc:creator>
                <meta refines="#ada" property="file-as">Harbor, Ada</meta>
                <meta refines="#bram" property="file-as">Stone, Bram</meta>
                <meta property="belongs-to-collection" id="series">Coastal Library</meta>
                <meta refines="#series" property="collection-type">set</meta>
                <meta refines="#series" property="group-position">2</meta>
                <meta property="dcterms:modified">2026-11-04T00:00:00Z</meta>
                """)
            let adapter = try await FoliateReaderEngineAdapter.make(
                source: .file(file, fileExtension: "epub"), initialLocatorJSON: nil, initialProgression: 0,
                appearance: ClassicReaderAppearance(), annotations: [], onPrepared: { adapter in
                    prepared = adapter
                    window.frame = scene.coordinateSpace.bounds
                    window.rootViewController = adapter
                    window.makeKeyAndVisible()
                    window.layoutIfNeeded()
                    adapter.view.layoutIfNeeded()
                }
            )
            let webView = try #require(adapter.view.subviews.compactMap { $0 as? WKWebView }.first)
            let values = try #require(try await webView.callAsyncJavaScript("""
                const { groupObject, groupMap } = await import('./grouping.js');
                const metadata = document.querySelector('foliate-view').book.metadata;
                const groups = groupObject(['__proto__', 'constructor', '__proto__'], value => value);
                const first = document.createElement('meta');
                const second = document.createElement('meta');
                const nodes = groupMap([first, second, first], value => value);
                return {
                    title: metadata.title,
                    authors: metadata.author.map(value => value.name),
                    sortedAuthors: metadata.author.map(value => value.sortAs),
                    collection: metadata.belongsTo.collection.name,
                    position: metadata.belongsTo.collection.position,
                    safeKeys: Object.getPrototypeOf(groups) === null
                        && groups.__proto__.length === 2 && groups.constructor[0] === 'constructor',
                    nodeIdentity: nodes.size === 2 && nodes.get(first).length === 2
                        && nodes.get(second)[0] === second,
                };
                """, arguments: [:], in: nil, contentWorld: .page) as? [String: Any])
            #expect(values["title"] as? String == "The Harbor")
            #expect(values["authors"] as? [String] == ["Ada Harbor", "Bram Stone"])
            #expect(values["sortedAuthors"] as? [String] == ["Harbor, Ada", "Stone, Bram"])
            #expect(values["collection"] as? String == "Coastal Library")
            #expect(values["position"] as? String == "2")
            #expect(values["safeKeys"] as? Bool == true)
            #expect(values["nodeIdentity"] as? Bool == true)
        } catch {
            prepared?.tearDown()
            window.isHidden = true
            window.rootViewController = nil
            previousWindow?.makeKey()
            await fixture.close()
            throw error
        }
        prepared?.tearDown()
        window.isHidden = true
        window.rootViewController = nil
        previousWindow?.makeKey()
        await fixture.close()
    }

    @available(iOS 17.2, *)
    @Test func foliateAppliesLiveLayoutNarrationAndMotionChanges() async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let fixture = try Fixture(mode: .reachable)
        let previousWindow = scene.keyWindow
        let window = UIWindow(windowScene: scene)
        final class Motion { var reduced = true }
        let motion = Motion()
        let book = fixture.book(file: try await fixture.writeEPUB())
        await fixture.session.bookStore.upsertBooks([book])
        fixture.session.appState.hotCache.insert(book)
        let model = ClassicReaderModel(book: book, readerEngineOverride: .foliate, providerResolver: fixture,
            profileSession: fixture.session, reduceMotionEnabled: { motion.reduced })
        do {
            model.startIfNeeded()
            window.frame = scene.coordinateSpace.bounds
            try await waitUntil("Foliate ready for motion preferences", timeout: .seconds(25)) {
                if let adapter = model.activeReaderEngineAdapter, window.rootViewController !== adapter.viewController {
                    window.rootViewController = adapter.viewController
                    window.makeKeyAndVisible()
                    window.layoutIfNeeded()
                    adapter.viewController.view.layoutIfNeeded()
                }
                switch model.state {
                case .readyFoliate: return true
                case .failed(let error): throw error
                default: return false
                }
            }
            let adapter = try #require(model.activeReaderEngineAdapter)
            await model.seek(toProgress: 0.05)
            try await waitUntil("first chapter rendered") {
                await adapter.currentPageText()?.contains("FIRST_CHAPTER_MARKER") == true
            }
            let webView = try #require(adapter.viewController.view.subviews.compactMap { $0 as? WKWebView }.first)
            _ = try await webView.evaluateJavaScript("""
                (() => {
                    const reader = document.querySelector('foliate-view');
                    globalThis.pageTurnAnimations = [];
                    for (const direction of ['next', 'prev']) {
                        const navigate = reader[direction].bind(reader);
                        reader[direction] = async (...args) => {
                            globalThis.pageTurnAnimations.push(reader.renderer.hasAttribute('animated'));
                            return navigate(...args);
                        };
                    }
                })()
                """)
            let before = await adapter.currentPageText()
            await model.pageForward()
            try await waitUntil("forward page rendered") { await adapter.currentPageText() != before }
            await model.pageBackward()
            motion.reduced = false
            await model.pageForward()
            await model.pageBackward()
            let animationFlags = try #require(try await webView.evaluateJavaScript("globalThis.pageTurnAnimations") as? [Bool])
            #expect(animationFlags == [false, false, true, true])

            var appearance = ClassicReaderAppearance()
            appearance.fontSize = 1.25
            appearance.topMargins = 1
            appearance.bottomMargins = 2
            appearance.studio.columnGap = 36
            appearance.readAloudHighlightStyle = .underline
            appearance.readAloudHighlightStrength = 0.65
            await adapter.applyAppearance(appearance)
            let layout = try await webView.evaluateJavaScript("""
                (() => {
                    const frame = document.querySelector('#reader')
                    const renderer = frame.querySelector('foliate-view').renderer
                    const doc = renderer.getContents()[0].doc
                    const style = node => doc.defaultView.getComputedStyle(node)
                    return frame.style.paddingTop === '16px' && frame.style.paddingBottom === '32px'
                        && renderer.getAttribute('max-column-count') === '1'
                        && style(doc.body).fontSize === style(doc.documentElement).fontSize
                })()
                """)
            #expect(layout as? Bool == true)
            let spoken = try #require(await adapter.ttsLocator(at: nil))
            await adapter.applyTTSDecoration(locatorJSON: try spoken.jsonString())
            let underline = try await webView.evaluateJavaScript("""
                (() => {
                    const { overlayer } = document.querySelector('foliate-view').renderer.getContents()[0]
                    const group = overlayer.element.querySelector('g')
                    return group?.style.opacity === '0.65' && group.querySelector('rect')?.getAttribute('height') === '2'
                })()
                """)
            #expect(underline as? Bool == true)
            await adapter.applyTTSDecoration(locatorJSON: nil)
            model.highlightHandoff(spoken)
            try await waitUntil("spoken passage emphasized") {
                try await webView.evaluateJavaScript("""
                    document.querySelector('foliate-view').renderer.getContents()[0]
                        .doc.defaultView.CSS.highlights.has('enve-handoff')
                    """) as? Bool == true
            }

            await model.seek(toProgress: 0.25)
            let results = await adapter.search(query: "synthetic")
            #expect(results.contains { $0.place?.sideOfAnchor == .read })
            #expect(results.contains { $0.place?.sideOfAnchor == .unread })
            await adapter.clearSearch()

            _ = try await webView.evaluateJavaScript("""
                (() => {
                    const frame = document.querySelector('#reader')
                    frame.style.width = '900px'
                    frame.style.height = '440px'
                    const { doc } = frame.querySelector('foliate-view').renderer.getContents()[0]
                    doc.querySelector('#p1').setAttribute('role', 'doc-chapter')
                })()
                """)
            appearance.columnMode = .two
            appearance.startChaptersOnSpread = true
            await adapter.applyAppearance(appearance)
            try await waitUntil("two-column chapter start") {
                try await webView.evaluateJavaScript("""
                    document.querySelector('foliate-view').renderer.heads?.length === 2
                    """) as? Bool == true
            }
            let spread = try await webView.evaluateJavaScript("""
                (() => {
                    const renderer = document.querySelector('foliate-view').renderer
                    const { doc } = renderer.getContents()[0]
                    const style = doc.defaultView.getComputedStyle(doc.documentElement)
                    const chapter = doc.querySelector('#p1')
                    const range = doc.createRange()
                    range.selectNodeContents(chapter)
                    const stride = parseFloat(style.columnWidth) + parseFloat(style.columnGap)
                    const offset = range.getClientRects()[0].left - doc.documentElement.getBoundingClientRect().left
                    return [style.columnGap, String(chapter.hasAttribute('data-enve-spread-start')),
                        String(Math.floor(offset / stride))]
                })()
                """)
            #expect(spread as? [String] == ["36px", "true", "2"])
        } catch {
            await model.retire()
            window.isHidden = true
            window.rootViewController = nil
            previousWindow?.makeKey()
            await fixture.close()
            throw error
        }
        await model.retire()
        window.isHidden = true
        window.rootViewController = nil
        previousWindow?.makeKey()
        await fixture.close()
    }

    @Test(arguments: ["c4NP.xhtml-s225", "other.xhtml-s42", "missing.xhtml-s225"])
    func storytellerPositionSurvivesRepagination(_ fragment: String) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let fixture = try Fixture(mode: .reachable)
        let previous = scene.keyWindow
        let window = UIWindow(windowScene: scene)
        var reader: ClassicReaderModel?
        do {
            let file = try await fixture.writeEPUB(narrated: true)
            var book = fixture.book(file: file, source: .storyteller)
            book.epub3Features = EPUB3Features(hasMediaOverlay: true, smilFileCount: 1)
            book.ebookProgress = 0.72
            book.epubLocator = ##"{"href":"chapter-2.xhtml","type":"application/xhtml+xml","locations":{"progression":0.44,"totalProgression":0.72,"fragments":["\##(fragment)"],"cssSelector":"#\##(fragment)"}}"##
            await fixture.session.bookStore.upsertBooks([book])
            fixture.session.appState.hotCache.insert(book)
            let model = ClassicReaderModel(book: book, providerResolver: fixture, profileSession: fixture.session)
            reader = model
            model.startIfNeeded()
            window.frame = scene.coordinateSpace.bounds
            try await waitUntil("Storyteller chapter rendered", timeout: .seconds(20)) {
                if case .failed(let error) = model.state { throw error }
                guard let adapter = model.activeReaderEngineAdapter else { return false }
                if window.rootViewController !== adapter.viewController {
                    window.rootViewController = adapter.viewController
                    window.makeKeyAndVisible()
                    window.layoutIfNeeded()
                    adapter.viewController.view.layoutIfNeeded()
                }
                return await adapter.currentPageText()?.contains("SECOND_CHAPTER_MARKER") == true
            }
            let adapter = try #require(model.activeReaderEngineAdapter)
            #expect(adapter.kind == .readium)
            let marker = fragment == "other.xhtml-s42" ? "paragraph 60." : "paragraph 35."
            try await Task.sleep(for: .seconds(1))
            let before = try #require(await adapter.currentPageText())
            #expect(before.contains(marker), "Before reflow: \(before.prefix(240))")
            if fragment != "missing.xhtml-s225" {
                let readium = try #require(adapter as? ReadiumReaderEngineAdapter)
                readium.onUserInteraction?()
            }
            model.appearance.fontSize = 1.6
            model.flushPendingAppearanceUpdate()
            try await Task.sleep(for: .seconds(1))
            let after = try #require(await adapter.currentPageText())
            #expect(after != before)
            #expect(after.contains(marker), "After reflow: \(after.prefix(240))")

            if fragment == "other.xhtml-s42" {
                window.frame.size.height *= 0.6
                window.layoutIfNeeded()
                try await Task.sleep(for: .seconds(1))
                let resized = try #require(await adapter.currentPageText())
                #expect(resized != after)
                #expect(resized.contains(marker), "After resize: \(resized.prefix(240))")
            }

            if fragment == "c4NP.xhtml-s225" {
                await model.seek(toProgress: 0.97)
                try await Task.sleep(for: .milliseconds(600))
                let jumped = try #require(await adapter.currentPageText())
                let paragraphs = (0..<80).map { "paragraph \($0)." }.filter { jumped.contains($0) }
                #expect(jumped.contains("SECOND_CHAPTER_MARKER") && !jumped.contains(marker), "After jump: \(jumped.prefix(240))")
                model.appearance.fontSize = 1.15
                model.flushPendingAppearanceUpdate()
                try await Task.sleep(for: .seconds(1))
                let moved = try #require(await adapter.currentPageText())
                #expect(paragraphs.contains { moved.contains($0) }, "From \(paragraphs) to \(moved.prefix(240))")
            }
        } catch {
            await reader?.retire()
            window.isHidden = true
            window.rootViewController = nil
            previous?.makeKey()
            await fixture.close()
            throw error
        }
        await reader?.retire()
        window.isHidden = true
        window.rootViewController = nil
        previous?.makeKey()
        await fixture.close()
    }

    @Test(arguments: [Book.BookSource.bookOrbit, .booklore, .silo, .enveLibrary])
    func providerPercentageResumesBeyondAnOlderBookmark(_ source: Book.BookSource) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previousWindow = scene.keyWindow
        let window = UIWindow(windowScene: scene)
        let fixture = try Fixture(mode: .reachable)
        let file = try await fixture.writeEPUB()
        var book = fixture.book(file: file, source: source)
        let oldDate = Date(timeIntervalSince1970: 100)
        let percentLocator = EpubLocationBridge.readiumLocator(href: nil, fraction: 0.22)
        book.ebookProgress = 0.07
        book.lastUpdate = oldDate
        book.epubLocator = EpubLocationBridge.readiumLocator(
            href: "chapter-1.xhtml", epubCFI: "epubcfi(/6/2!/4/2[p0]/1:0)", fraction: 0.07,
            resourceProgression: 0, sourceEngine: .foliate
        )
        fixture.provider.remoteProgress = (0.22, percentLocator, oldDate.addingTimeInterval(10), false)
        await fixture.session.bookStore.upsertBooks([book])
        fixture.session.appState.hotCache.insert(book)
        let sink = ReaderProgressSink(bookID: book.stableId)
        fixture.session.registry.register(sink: sink)
        let model = ClassicReaderModel(book: book, providerResolver: fixture, profileSession: fixture.session)
        var activeModel = model
        model.startIfNeeded()
        window.frame = scene.coordinateSpace.bounds
        do {
            try await waitUntil("newer server passage is rendered", timeout: .seconds(25)) {
                if case .failed(let error) = model.state { throw error }
                guard let adapter = model.activeReaderEngineAdapter else { return false }
                if window.rootViewController !== adapter.viewController {
                    window.rootViewController = adapter.viewController
                    window.makeKeyAndVisible()
                    window.layoutIfNeeded()
                }
                guard let text = await adapter.currentPageText() else { return false }
                return (22...49).contains { text.contains("paragraph \($0).") }
            }
            let adapter = try #require(model.activeReaderEngineAdapter)
            let expectedEngine: ReaderEngineKind = source == .enveLibrary ? .readium : .foliate
            if #available(iOS 17.2, *) { #expect(adapter.kind == expectedEngine) }
            let before = try #require(await adapter.currentPageText())
            let restored = try #require(await fixture.session.bookStore.book(stableId: book.stableId))
            #expect(restored.ebookProgress == 0.22)
            #expect(EpubLocationBridge.epubCFI(from: restored.epubLocator) == nil)
            await model.saveProgressResolvingVisibleOverlay()
            #expect(sink.updates.isEmpty)
            await model.pageForward()
            try await waitUntil("a page turn changes the passage") {
                guard let after = await adapter.currentPageText(), !after.isEmpty else { return false }
                return after != before
            }
            await model.saveProgressResolvingVisibleOverlay()
            try await waitUntil("a page turn uploads progress") { !sink.updates.isEmpty }
            let update = try #require(sink.updates.last)
            if adapter.kind == .foliate {
                let cfi = try #require(EpubLocationBridge.canonicalFullEPUBCFI(EpubLocationBridge.epubCFI(from: update.locator)))
                let savedPage = try #require(await adapter.currentPageText())
                let passage = savedPage.split(whereSeparator: \.isWhitespace).prefix(12).joined(separator: " ")
                try #require(!passage.isEmpty)
                await model.retire()
                let replay = Book(id: "remote-cfi", title: book.title, source: source, mediaType: .ebook,
                    ebookFormat: "epub", ebookFileURL: file, lastUpdate: oldDate, providerId: book.providerId)
                fixture.provider.remoteProgress = (0.05, EpubLocationBridge.readiumLocator(
                    href: nil, epubCFI: cfi, fraction: 0.05, sourceEngine: .foliate
                ), oldDate.addingTimeInterval(20), false)
                await fixture.session.bookStore.upsertBooks([replay])
                fixture.session.appState.hotCache.insert(replay)
                let reopened = ClassicReaderModel(book: replay, providerResolver: fixture, profileSession: fixture.session)
                activeModel = reopened
                reopened.startIfNeeded()
                try await waitUntil("the server CFI restores the same passage", timeout: .seconds(25)) {
                    if case .failed(let error) = reopened.state { throw error }
                    guard let adapter = reopened.activeReaderEngineAdapter, adapter.kind == .foliate else { return false }
                    if window.rootViewController !== adapter.viewController {
                        window.rootViewController = adapter.viewController
                        window.makeKeyAndVisible()
                        window.layoutIfNeeded()
                    }
                    let page = await adapter.currentPageText()?.split(whereSeparator: \.isWhitespace).joined(separator: " ")
                    return page?.contains(passage) == true
                }
            }
        } catch {
            await activeModel.retire()
            window.isHidden = true
            window.rootViewController = nil
            previousWindow?.makeKey()
            await fixture.close()
            throw error
        }
        await activeModel.retire()
        window.isHidden = true
        window.rootViewController = nil
        previousWindow?.makeKey()
        await fixture.close()
    }

    @available(iOS 17.2, *)
    @Test(arguments: ["epub", "kepub"])
    func largeBookOrbitEPUBRestoresAndPreloadsNextChapterWithFoliate(fileExtension: String) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previousWindow = scene.keyWindow
        let window = UIWindow(windowScene: scene)
        let fixture = try Fixture(mode: .reachable)
        var reader: ClassicReaderModel?
        defer {
            window.isHidden = true
            window.rootViewController = nil
            previousWindow?.makeKey()
        }
        do {
            let original = try await fixture.writeEPUB()
            let file = original.deletingPathExtension().appendingPathExtension(fileExtension)
            if file != original { try FileManager.default.moveItem(at: original, to: file) }
            let archive = try await Archive(url: file, accessMode: .update)
            try await archive.addEntry(with: "padding.bin", type: .file, uncompressedSize: 65 * 1024 * 1024) {
                _, size in Data(count: size)
            }
            var book = fixture.book(file: file, source: .bookOrbit)
            book.ebookProgress = 0.22
            book.epubLocator = EpubLocationBridge.readiumLocator(
                href: nil, epubCFI: "epubcfi(/6/4!/4/72[p35]/1:0)", fraction: 0.22, sourceEngine: .foliate
            )
            await fixture.session.bookStore.upsertBooks([book])
            fixture.session.appState.hotCache.insert(book)
            let model = ClassicReaderModel(book: book, providerResolver: fixture, profileSession: fixture.session)
            reader = model
            model.startIfNeeded()
            window.frame = scene.coordinateSpace.bounds
            try await waitUntil("large BookOrbit EPUB restores to its second chapter", timeout: .seconds(20)) {
                if case .failed(let error) = model.state { throw error }
                guard let adapter = model.activeReaderEngineAdapter else { return false }
                if window.rootViewController !== adapter.viewController {
                    window.rootViewController = adapter.viewController
                    window.makeKeyAndVisible()
                    window.layoutIfNeeded()
                }
                return await adapter.currentPageText()?.contains("SECOND_CHAPTER_MARKER") == true
            }
            let adapter = try #require(model.activeReaderEngineAdapter)
            #expect(adapter.kind == .foliate)
            #expect(fixture.provider.assetRequests == 0)

            let webView = try #require(adapter.viewController.view.subviews.compactMap { $0 as? WKWebView }.first)
            let nearEnd = try #require(EpubLocationBridge.readiumLocator(
                href: "chapter-1.xhtml", epubCFI: "epubcfi(/6/2!/4/160[p79]/1:0)",
                fraction: 0.49, sourceEngine: .foliate
            ))
            #expect(await adapter.restore(locatorJSON: nearEnd, animated: false))
            try await waitUntil("first chapter end is visible") {
                await adapter.currentPageText()?.contains("FIRST_CHAPTER_MARKER paragraph 79.") == true
            }
            try await waitUntil("next chapter is read before the forward turn") {
                try await webView.evaluateJavaScript("""
                    performance.getEntriesByName('enve-next-chapter-ready', 'mark').length === 1
                    """) as? Bool == true
            }
            for _ in 0..<4 {
                #expect(await adapter.pageForward(animated: false))
                if await adapter.currentPageText()?.contains("SECOND_CHAPTER_MARKER") == true { break }
            }
            try await waitUntil("prefetched chapter is visible") {
                await adapter.currentPageText()?.contains("SECOND_CHAPTER_MARKER") == true
            }
        } catch {
            await reader?.retire()
            await fixture.close()
            throw error
        }
        await reader?.retire()
        await fixture.close()
    }

    @Test(arguments: ServerMode.allCases, [ReaderEngineKind.readium, .foliate])
    func downloadedEPUBRendersRestoresNavigatesAndCloses(_ mode: ServerMode, _ engine: ReaderEngineKind) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let fixture = try Fixture(mode: mode)
        let previousWindow = scene.keyWindow
        let window = UIWindow(windowScene: scene)
        var reader: ClassicReaderModel?
        do {
            let file = try await fixture.writeEPUB()
            var book = fixture.book(file: file, source: engine == .foliate ? .booklore : .kavita)
            await fixture.session.bookStore.upsertBooks([book])
            fixture.session.appState.hotCache.insert(book)
            for opening in 0..<2 {
                let model = ClassicReaderModel(book: book,
                    providerResolver: fixture, profileSession: fixture.session)
                reader = model
                let started = ContinuousClock.now
                model.startIfNeeded()
                window.frame = scene.coordinateSpace.bounds
                try await waitUntil("reader engine ready: \(mode.rawValue), \(engine), opening \(opening)", timeout: .seconds(25)) {
                    if let adapter = model.activeReaderEngineAdapter,
                        window.rootViewController !== adapter.viewController {
                        window.rootViewController = adapter.viewController
                        window.makeKeyAndVisible()
                        window.layoutIfNeeded()
                        adapter.viewController.view.layoutIfNeeded()
                    }
                    switch model.state {
                    case .readyEPUB, .readyFoliate: return true
                    case .failed(let error): throw error
                    default: return false
                    }
                }
                let adapter = try #require(model.activeReaderEngineAdapter)
                if #available(iOS 17.2, *) {
                    #expect(adapter.kind == engine)
                } else {
                    #expect(adapter.kind == .readium)
                    if engine == .foliate {
                        #expect(model.readerEngineSelection == ReaderEngineSelection(
                            preferred: .foliate, active: .readium, fallbackReason: .foliateUnavailable))
                    }
                }
                let marker = opening == 0 ? "SECOND_CHAPTER_MARKER" : "FIRST_CHAPTER_MARKER"
                try await waitUntil("restored chapter is rendered") {
                    await adapter.currentPageText()?.contains(marker) == true
                }
                let elapsed = started.duration(to: .now)
                #expect(elapsed < (opening == 0 ? .seconds(20) : .seconds(8)))
                #expect(adapter.viewController.view.window === window)
                #expect(adapter.viewController.view.bounds.width > 0)
                #expect(fixture.provider.assetRequests == 0)
                if mode == .reachable, opening == 1, let foliate = adapter as? FoliateReaderEngineAdapter {
                    let web = try #require(foliate.view.subviews.compactMap { $0 as? WKWebView }.first)
                    _ = try await web.evaluateJavaScript("""
                        document.querySelector('foliate-view').search = async function* () {
                            window.searchStarted = true
                            await new Promise(resolve => setTimeout(resolve, 10000))
                            yield { progress: 1 }
                        }
                        void 0
                        """)
                    let search = Task { await foliate.search(query: "chapter") }
                    try await waitUntil("search started") {
                        try await web.evaluateJavaScript("window.searchStarted === true") as? Bool == true
                    }
                    search.cancel()
                    let cancelled = ContinuousClock.now
                    _ = await search.value
                    #expect(await foliate.currentPageText()?.contains(marker) == true)
                    #expect(cancelled.duration(to: .now) < .seconds(3))
                    foliate.webViewWebContentProcessDidTerminate(web)
                    try await waitUntil("reader recovers from WebKit termination", timeout: .seconds(25)) {
                        guard let next = model.activeReaderEngineAdapter, next.viewController !== foliate else { return false }
                        if window.rootViewController !== next.viewController {
                            window.rootViewController = next.viewController
                            window.layoutIfNeeded()
                        }
                        if case .readyFoliate = model.state {
                            return await next.currentPageText()?.contains(marker) == true
                        }
                        return false
                    }
                }
                if mode == .unavailable {
                    if opening == 0 {
                        model.appearanceOverrides.useForBook(model.appearance, bookID: book.stableId)
                        model.appearance.bionicReading = true
                        model.appearance.dialogueTint = true
                        model.appearance.minimumFontSize = 12
                    }
                    #expect(model.appearance.bionicReading)
                    #expect(model.appearance.dialogueTint)
                    #expect(model.appearanceOverrides.profileDefault?.bionicReading != true)
                    try await waitForReadingEffects(in: model, enabled: true, context: "opening \(opening)")
                    if opening == 1 {
                        model.appearance.bionicReading = false
                        model.appearance.dialogueTint = false
                        model.appearance.minimumFontSize = 0
                        try await waitForReadingEffects(in: model, enabled: false, context: "turned off")
                        await model.seek(toProgress: 0.55)
                        try await waitUntil("next chapter rendered after turning reading effects off") {
                            await adapter.currentPageText()?.contains("SECOND_CHAPTER_MARKER") == true
                        }
                        try await waitForReadingEffects(in: model, enabled: false, context: "preloaded chapter")
                    }
                }
                if opening == 0 {
                    if mode == .nonresponsive {
                        try await waitUntil("hydration request started") { fixture.provider.progressStarted > 0 }
                        #expect(fixture.provider.progressCompleted == 0)
                    }
                    if let navigator = adapter.viewController as? EPUBNavigatorViewController {
                        // Readium preloads the previous chapter at its end before accepting a seek.
                        try await waitUntil("both fixture chapters finished loading") {
                            let chapters = self.chapterWebViews(in: navigator)
                            return chapters.count == 2 && chapters.allSatisfy { $0.scrollView.alpha == 1 }
                        }
                    }
                    await model.seek(toProgress: 0.05)
                    try await waitUntil("backward navigation reached the opening pages") {
                        guard let progress = model.currentProgress, progress < 0.25 else { return false }
                        return await adapter.currentPageText()?.contains("FIRST_CHAPTER_MARKER") == true
                    }
                    if mode == .unavailable {
                        try await waitForReadingEffects(in: model, enabled: true, context: "chapter change")
                    }
                    if mode == .reachable {
                        let original = try #require(await model.bilingualPage())
                        let next = try #require(await model.bilingualPage(turn: true))
                        #expect(!next.sentences.isEmpty)
                        #expect(next.sentences != original.sentences)
                        let previous = try #require(await model.bilingualPage(turn: false))
                        #expect(previous.sentences == original.sentences)
                    }
                    await model.saveProgressResolvingVisibleOverlay()
                    try await waitUntil("position persisted before closing") {
                        guard let saved = await fixture.session.bookStore.book(uniqueId: book.uniqueId) else { return false }
                        return saved.epubLocator?.contains("chapter-1.xhtml") == true
                    }
                    book = try #require(await fixture.session.bookStore.book(uniqueId: book.uniqueId))
                    if adapter.kind == .foliate {
                        #expect(EpubLocationBridge.sourceEngine(from: book.epubLocator) == .foliate)
                        #expect(EpubLocationBridge.epubCFI(from: book.epubLocator) != nil)
                    }
                    if mode == .nonresponsive { #expect(fixture.provider.progressCompleted == 0) }
                }
                let closeStarted = ContinuousClock.now
                await model.retire()
                #expect(closeStarted.duration(to: .now) < .seconds(2))
                window.isHidden = true
                window.rootViewController = nil
                reader = nil
            }
        } catch {
            await reader?.retire()
            window.isHidden = true
            window.rootViewController = nil
            previousWindow?.makeKey()
            await fixture.close()
            throw error
        }
        previousWindow?.makeKey()
        await fixture.close()
    }

    @Test(arguments: ServerMode.allCases)
    func localAssetResolutionNeverRequestsTheProvider(_ mode: ServerMode) async throws {
        let fixture = try Fixture(mode: mode)
        do {
            let session = ReaderPublicationSession(book: fixture.book(file: try await fixture.writeEPUB()),
                providerResolver: fixture, profileSession: fixture.session)
            let started = ContinuousClock.now
            let resolution = await session.resolveAsset { _ in Issue.record("Cached EPUB attempted streaming") }
            if case .file(let url) = resolution { #expect(FileManager.default.fileExists(atPath: url.path)) }
            else { Issue.record("Cached EPUB did not resolve to its local file") }
            #expect(started.duration(to: .now) < .seconds(2))
            #expect(fixture.provider.assetRequests == 0)
            await session.retire()
        } catch {
            await fixture.close()
            throw error
        }
        await fixture.close()
    }

    private func waitForReadingEffects(in model: ClassicReaderModel, enabled: Bool, context: String) async throws {
        if case .readyFoliate(let adapter) = model.state {
            let webView = try #require(adapter.view.subviews.compactMap { $0 as? WKWebView }.first)
            try await waitUntil("Foliate reading effects: \(context)") {
                let script = """
                    (() => {
                        const doc = document.querySelector('foliate-view')?.renderer?.getContents()?.[0]?.doc;
                        if (!doc?.getElementById('p0')) return false;
                        const marks = doc.defaultView.CSS.highlights;
                        return ['enve-bionic', 'enve-dialogue'].every(key => !!marks.get(key)?.size === \(enabled));
                    })()
                    """
                return (try? await webView.evaluateJavaScript(script) as? Bool) == true
                    && webView.configuration.preferences.minimumFontSize == (enabled ? 12 : 0)
            }
            return
        }
        let navigator = try #require(model.activeReaderEngineAdapter?.viewController as? EPUBNavigatorViewController)
        let script = """
            (() => {
                const paragraph = document.getElementById('p0');
                if (!paragraph?.textContent.includes('paragraph 0. A synthetic chapter')) return false;
                const dialogue = CSS.highlights.get('enve-dialogue');
                if (!\(enabled)) return !dialogue && !document.querySelector('.br-bionic-word');
                if (!dialogue?.size) return false;
                const lead = paragraph.querySelector('.br-bionic-focus');
                return lead?.textContent === 'para' && lead.parentElement.textContent === 'paragraph'
                    && getComputedStyle(lead).fontWeight === '700'
                    && getComputedStyle(lead.parentElement).fontWeight === '400';
            })()
            """
        try await waitUntil("Reading effects: \(context)") {
            guard (try? await navigator.evaluateJavaScript(script).get() as? Bool) == true else { return false }
            let chapters = self.chapterWebViews(in: navigator)
            return !chapters.isEmpty && chapters.allSatisfy {
                $0.configuration.preferences.minimumFontSize == (enabled ? 12 : 0)
            }
        }
    }

    private func chapterWebViews(in navigator: EPUBNavigatorViewController) -> [WKWebView] {
        guard let root = navigator.viewIfLoaded else { return [] }
        var views = [root]
        var chapters: [WKWebView] = []
        while let view = views.popLast() {
            if let webView = view as? WKWebView {
                chapters.append(webView)
            } else {
                views.append(contentsOf: view.subviews)
            }
        }
        return chapters
    }

    private func waitUntil(_ description: String, timeout: Duration = .seconds(8), _ condition: () async throws -> Bool) async throws {
        let deadline = ContinuousClock.now.advanced(by: timeout)
        while ContinuousClock.now < deadline {
            if try await condition() { return }
            try await Task.sleep(for: .milliseconds(25))
        }
        throw OpeningError.deadline(description)
    }

    private enum OpeningError: Error { case deadline(String) }

    final class ReaderProgressSink: SyncSink {
        let id = "test.reader-progress"
        let displayName = "Reader progress fixture"
        let bookID: String
        var updates: [ProgressUpdate] = []

        init(bookID: String) { self.bookID = bookID }
        func isApplicable(to book: Book, domain: ProgressSyncDomain) -> Bool { book.stableId == bookID && domain == .ebook }
        func pull(book: Book, domain: ProgressSyncDomain) async throws -> SyncSnapshot? { nil }
        func push(_ update: ProgressUpdate) async throws { updates.append(update) }
    }

    final class Fixture: LibraryProviderResolving {
        let root: URL
        let defaults: UserDefaults
        let domain = "ReaderOfflineOpeningTests.\(UUID().uuidString)"
        let session: ProfileSession
        let provider: Provider

        init(mode: ServerMode) throws {
            root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            defaults = try #require(UserDefaults(suiteName: domain))
            let profile = FamilyProfile(id: UUID().uuidString, name: "Offline fixture", role: .adult)
            let locations = ProfileStorageLocations(profileID: profile.id,
                documentsDirectory: root.appendingPathComponent("Documents"),
                applicationSupportDirectory: root.appendingPathComponent("Support"),
                cachesDirectory: root.appendingPathComponent("Caches"))
            ProfileServerSyncPreferences(defaults: defaults, isOwner: false).isEnabled = true
            session = try ProfileSession(profile: profile, storage: locations, defaults: defaults)
            provider = Provider(mode: mode)
        }

        func provider(for providerId: UUID) -> LibraryProvider? { provider }
        func provider(for book: Book) -> LibraryProvider? { provider }

        func book(file: URL, source: Book.BookSource = .kavita) -> Book {
            Book(id: "offline-opening", title: "Offline EPUB", mediaType: .ebook,
                ebookFormat: "epub",
                epubLocator: #"{"href":"chapter-2.xhtml","type":"application/xhtml+xml","locations":{"progression":0,"totalProgression":0.5}}"#,
                ebookProgress: 0.5, ebookFileURL: file, lastUpdate: .now, libraryId: "fixture",
                providerId: provider.connection.id, source: source)
        }

        func writeEPUB(metadata: String? = nil, narrated: Bool = false) async throws -> URL {
            let contents = root.appendingPathComponent("contents")
            try FileManager.default.createDirectory(at: contents.appendingPathComponent("META-INF"), withIntermediateDirectories: true)
            let packageMetadata = metadata ?? #"<dc:identifier id="id">offline-fixture</dc:identifier><dc:title>Offline fixture</dc:title><dc:language>en</dc:language><meta property="dcterms:modified">2026-10-29T00:00:00Z</meta>"#
            var files = [
                "mimetype": "application/epub+zip",
                "META-INF/container.xml": #"<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#,
                "package.opf": #"<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">\#(packageMetadata)</metadata><manifest><item id="one" href="chapter-1.xhtml" media-type="application/xhtml+xml"/><item id="two" href="chapter-2.xhtml" media-type="application/xhtml+xml"/><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest><spine><itemref idref="one"/><itemref idref="two"/></spine></package>"#,
                "nav.xhtml": #"<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="chapter-1.xhtml">One</a></li><li><a href="chapter-2.xhtml">Two</a></li></ol></nav></body></html>"#,
                "chapter-1.xhtml": chapter("FIRST_CHAPTER_MARKER"),
                "chapter-2.xhtml": chapter("SECOND_CHAPTER_MARKER"),
            ]
            if narrated {
                files["package.opf"] = files["package.opf"]?
                    .replacingOccurrences(of: #"id="two""#, with: #"id="two" media-overlay="smil""#)
                    .replacingOccurrences(of: "</manifest>", with: #"<item id="smil" href="two.smil" media-type="application/smil+xml"/><item id="audio" href="audio.mp3" media-type="audio/mpeg"/></manifest>"#)
                files["chapter-2.xhtml"] = files["chapter-2.xhtml"]?
                    .replacingOccurrences(of: "id='p2'", with: "id='c4NP' class='xhtml-s225'")
                    .replacingOccurrences(of: "paragraph 35.", with: "<span id='c4NP.xhtml-s225'>paragraph 35.</span>")
                    .replacingOccurrences(of: "paragraph 60.", with: "<span id='other.xhtml-s42'>paragraph 60.</span>")
                let clips = (0..<80).map { index in
                    let id = [2: "c4NP", 35: "c4NP.xhtml-s225", 60: "other.xhtml-s42"][index] ?? "p\(index)"
                    return #"<par><text src="chapter-2.xhtml#\#(id)"/><audio src="audio.mp3" clipBegin="\#(index)s" clipEnd="\#(index + 1)s"/></par>"#
                }.joined()
                files["two.smil"] = #"<smil xmlns="http://www.w3.org/ns/SMIL" version="3.0"><body><seq>\#(clips)</seq></body></smil>"#
            }
            for (name, value) in files { try Data(value.utf8).write(to: contents.appendingPathComponent(name)) }
            let file = session.ebooks.serverEbooksRoot.appendingPathComponent("fixture.epub")
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try await FileManager.default.zipItem(at: contents, to: file, shouldKeepParent: false)
            return file
        }

        private func chapter(_ marker: String) -> String {
            let paragraphs = (0..<80).map { "<p id='p\($0)'>\(marker) paragraph \($0). A synthetic chapter for “reader opening” and restoration.</p>" }.joined()
            return "<html xmlns='http://www.w3.org/1999/xhtml'><head><title>\(marker)</title><style>#p0 span {font-weight:normal !important}</style></head><body>\(paragraphs)</body></html>"
        }

        func close() async {
            await session.retire()
            defaults.removePersistentDomain(forName: domain)
            if let preferencesDomain = session.storage.preferencesDomain { defaults.removePersistentDomain(forName: preferencesDomain) }
            try? FileManager.default.removeItem(at: root)
        }
    }

    final class Provider: @MainActor LibraryProvider, @MainActor EbookProgressPulling, @MainActor EbookDownloadProvider {
        var connection = ServerConnection(name: "Synthetic offline fixture", url: "https://example.invalid", type: .kavita)
        var capabilities: ProviderCapabilities { [.downloads, .ebookProgressPull] }
        let mode: ServerMode
        var assetRequests = 0
        var progressStarted = 0
        var progressCompleted = 0
        var remoteProgress: (progress: Double, locator: String?, updatedAt: Date?, isFinished: Bool)?
        init(mode: ServerMode) { self.mode = mode }
        func validateConnection() async throws -> Bool { true }
        func fetchLibraries() async throws -> [Library] { [] }
        func fetchBooks(libraryId: String) async throws -> [Book] { [] }
        func fetchRecentBooks(libraryId: String, limit: Int) async throws -> [Book] { [] }
        func fetchCollections(libraryId: String?) async throws -> [Collection] { [] }
        func fetchSeries(libraryId: String) async throws -> [Series] { [] }
        func fetchUserMediaProgress(libraryId: String) async throws -> [UserMediaProgress] { [] }
        func fetchFullBookDetails(bookId: String, libraryId: String) async throws -> Book {
            assetRequests += 1
            throw URLError(.resourceUnavailable)
        }
        func downloadEbook(for book: Book, onProgress: (@Sendable (Double) -> Void)?) async throws -> URL {
            assetRequests += 1
            throw URLError(.resourceUnavailable)
        }
        func fetchEbookProgress(for book: Book) async throws -> (progress: Double, locator: String?, updatedAt: Date?, isFinished: Bool)? {
            progressStarted += 1
            switch mode {
            case .reachable: progressCompleted += 1; return remoteProgress
            case .refused: throw URLError(.cannotConnectToHost)
            case .unavailable: throw URLError(.notConnectedToInternet)
            case .nonresponsive: try await Task.sleep(for: .seconds(60)); return nil
            }
        }
        func fetchEbookProgressState(for book: Book) async throws -> ProviderEbookProgress? { nil }
    }
}
