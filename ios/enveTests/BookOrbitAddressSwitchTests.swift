import Foundation
import Testing
import UIKit

@testable import enve

@MainActor
struct BookOrbitAddressSwitchTests {
    @Test
    func serverAddressesNormalizeAndPersistWithTheSameConnection() throws {
        let addresses = try #require(ServerAddresses(home: "http://home.example:3000/library/", remote: "HTTPS://Away.example:443/"))
        #expect(addresses.home == "http://home.example:3000/library")
        #expect(addresses.remote == "https://away.example")
        #expect(ServerAddresses(home: "http://user@home.example", remote: addresses.remote) == nil)
        #expect(ServerAddresses(home: addresses.remote + "/", remote: addresses.remote) == nil)
        var source = ServerConnection(name: "BookOrbit", url: addresses.home, type: .bookOrbit, serverAddresses: addresses)
        source.selectedLibraryIds = ["4"]
        let copy = try JSONDecoder().decode(ServerConnection.self, from: JSONEncoder().encode(source))
        #expect(copy.id == source.id)
        #expect(copy.serverAddresses == addresses)
        #expect(copy.selectedLibraryIds == source.selectedLibraryIds)
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["ENVE_BOOKORBIT_ADDRESS_LAB"] != nil))
    func realBookReopensOnTheOtherAddressWithItsReadingPosition() async throws {
        let path = try #require(ProcessInfo.processInfo.environment["ENVE_BOOKORBIT_ADDRESS_LAB"])
        let lines = try String(contentsOfFile: path, encoding: .utf8).components(separatedBy: .newlines)
        let base = try #require(lines.first { $0.hasPrefix("| BookOrbit |") && !$0.contains("Username") })
        let auth = try #require(lines.first { $0.hasPrefix("| BookOrbit | Username") })
        let tailscale = try #require(lines.first { $0.hasPrefix("| Tailscale address |") })
        let home = try #require(fields(base).first)
        let remoteHost = try #require(fields(tailscale).first)
        var remote = try #require(URLComponents(string: home))
        remote.host = remoteHost
        let pair = try #require(ServerAddresses(home: home, remote: remote.string ?? ""))
        let credentials = fields(auth)
        guard credentials.count >= 2 else { throw LabFailure.missingCredentials }

        let testProfile = try SyncTestProfile()
        let session = testProfile.session
        do {
            let initial = ServerConnection(
                name: "BookOrbit address switch lab", url: pair.home, type: .bookOrbit,
                serverAddresses: pair, username: credentials[0], password: credentials[1], selectedLibraryIds: ["2", "4"]
            )
            let provider = BookOrbitProvider(connection: initial, profileSession: session)
            #expect(try await provider.validateConnection())
            session.providerConnections.connections = [provider.connection]
            let libraries = try await provider.fetchLibraries()
            #expect(libraries.contains { $0.id == "4" })
            let books = try await provider.fetchBooks(libraryId: "4")
            let book = try #require(books.first { $0.title == "Den of Liars" })
            let audio = try #require(try await provider.fetchBooks(libraryId: "2").first { $0.title.hasPrefix("Alice in Wonderland") })
            let listening = try #require(await provider.fetchAudiobookProgress(for: audio))
            await session.bookStore.upsertBooks([book, audio])
            session.appState.hotCache.insert(book)
            session.appState.hotCache.insert(audio)

            let saved = try await withReader(book, session: session) { reader, adapter in
                let initial = reader.currentProgress ?? 0
                let target = abs(initial - 0.43) < 0.04 ? 0.57 : 0.43
                await reader.seek(toProgress: target)
                let deadline = ContinuousClock.now.advanced(by: .seconds(8))
                while abs((reader.currentProgress ?? 0) - target) > 0.04 {
                    guard ContinuousClock.now < deadline else { throw LabFailure.readerDidNotRender }
                    try await Task.sleep(for: .milliseconds(100))
                }
                let before = await adapter.currentPageText()
                await reader.pageForward()
                try await waitForPageChange(adapter, from: before)
                await reader.saveProgressResolvingVisibleOverlay()
                let page = try #require(await adapter.currentPageText())
                let progress = try #require(reader.currentProgress)
                let locator = try #require(reader.lastKnownLocatorJSON)
                try await provider.updateEbookProgress(for: book, progress: progress, epubLocator: locator)
                return (page: page, progress: progress, engine: adapter.kind)
            }

            var switched = try #require(session.providerConnections.connections.first)
            switched.url = pair.remote
            session.providerConnections.connections = [switched]
            let awayProvider = try #require(session.providerConnections[initial.id] as? BookOrbitProvider)
            #expect(awayProvider.connection.url == pair.remote)
            #expect(awayProvider.connection.selectedLibraryIds == ["2", "4"])
            let away = try #require(await awayProvider.fetchEbookProgress(for: book))
            let awayAudio = try #require(await awayProvider.fetchAudiobookProgress(for: audio))
            #expect(abs(away.progress - saved.progress) < 0.01)
            #expect(away.locator != nil)
            #expect(abs(awayAudio.positionSeconds - listening.positionSeconds) <= 1)

            try await withReader(book, session: session) { reader, adapter in
                let words = normalizePage(saved.page).split(separator: " ")
                let passage = words.dropFirst(min(10, words.count / 4)).prefix(12).joined(separator: " ")
                #expect(!passage.isEmpty)
                let deadline = ContinuousClock.now.advanced(by: .seconds(12))
                var samePage = false
                while ContinuousClock.now < deadline {
                    if let page = await adapter.currentPageText(), normalizePage(page).contains(passage) {
                        samePage = true
                        break
                    }
                    try await Task.sleep(for: .milliseconds(150))
                }
                #expect(samePage, "The saved passage should still be visible on the new address")
                if !samePage { print("Reader engines before and after: \(saved.engine), \(adapter.kind)") }
                let reopened = try #require(reader.currentProgress)
                #expect(abs(reopened - saved.progress) < 0.015)
            }

            switched = awayProvider.connection
            switched.url = pair.home
            session.providerConnections.connections = [switched]
            let homeProvider = try #require(session.providerConnections[initial.id] as? BookOrbitProvider)
            let homePosition = try #require(await homeProvider.fetchEbookProgress(for: book))
            #expect(abs(homePosition.progress - saved.progress) < 0.01)
            await testProfile.tearDown()
        } catch {
            await testProfile.tearDown()
            throw error
        }
    }

    private func withReader<Value>(
        _ book: Book,
        session: ProfileSession,
        operation: (ClassicReaderModel, any ReaderEngineAdapter) async throws -> Value
    ) async throws -> Value {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previous = scene.keyWindow
        let window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        session.appState.presentation.selectedEbookForDetail = nil
        session.playback.readerOpen.open(book)
        let preparationDeadline = ContinuousClock.now.advanced(by: .seconds(30))
        while session.appState.presentation.selectedEbookForDetail == nil, ContinuousClock.now < preparationDeadline {
            try await Task.sleep(for: .milliseconds(150))
        }
        let prepared = try #require(session.appState.presentation.selectedEbookForDetail)
        let reader = ClassicReaderModel(book: prepared, providerResolver: session.providerConnections, profileSession: session)
        reader.startIfNeeded()
        defer {
            window.isHidden = true
            window.rootViewController = nil
            previous?.makeKeyAndVisible()
        }
        do {
            let deadline = ContinuousClock.now.advanced(by: .seconds(35))
            while ContinuousClock.now < deadline {
                if let adapter = reader.activeReaderEngineAdapter {
                    if window.rootViewController !== adapter.viewController {
                        window.rootViewController = adapter.viewController
                        window.makeKeyAndVisible()
                        window.layoutIfNeeded()
                    }
                    if let text = await adapter.currentPageText(), !text.isEmpty {
                        let result = try await operation(reader, adapter)
                        await reader.retire()
                        return result
                    }
                }
                if case .failed(let error) = reader.state { throw error }
                try await Task.sleep(for: .milliseconds(150))
            }
            throw LabFailure.readerDidNotRender
        } catch {
            await reader.retire()
            throw error
        }
    }

    private func waitForPageChange(_ adapter: any ReaderEngineAdapter, from previous: String?) async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(8))
        while ContinuousClock.now < deadline {
            if let text = await adapter.currentPageText(), !text.isEmpty, text != previous { return }
            try await Task.sleep(for: .milliseconds(100))
        }
        throw LabFailure.readerDidNotRender
    }

    private func fields(_ line: String) -> [String] {
        line.split(separator: "`", omittingEmptySubsequences: false).enumerated().compactMap {
            $0.offset.isMultiple(of: 2) ? nil : String($0.element)
        }
    }

    private func normalizePage(_ page: String) -> String {
        page.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    private enum LabFailure: Error {
        case missingCredentials
        case readerDidNotRender
    }
}
