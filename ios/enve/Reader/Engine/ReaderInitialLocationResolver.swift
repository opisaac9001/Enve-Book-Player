import Foundation
import Logging
@preconcurrency import ReadiumShared

struct ReaderInitialLocation: Equatable {
    let locator: Locator?
    let locatorJSON: String?

    static let unresolved = ReaderInitialLocation(locator: nil, locatorJSON: nil)
}

@MainActor
final class ReaderInitialLocationResolver {
    struct BridgeCheckpoint {
        let observedAt: Date?
        let locatorJSON: String?
    }

    struct Request {
        let publication: Publication
        let pendingSelection: EbookReaderInitialSelection?
        let bridge: BridgeCheckpoint?
        let engineKind: ReaderEngineKind
        let usesMediaOverlayPosition: Bool
        var epubFileURL: URL? = nil
    }

    private let book: Book
    private let libraryCache: LibraryBookCache
    private let tocIndex: ReaderTOCIndex
    private let readAloud: ReaderReadAloudController

    private let profileSession: ProfileSession

    init(
        book: Book,
        libraryCache: LibraryBookCache,
        tocIndex: ReaderTOCIndex,
        readAloud: ReaderReadAloudController,
        profileSession: ProfileSession = .owner
    ) {
        self.profileSession = profileSession
        self.book = book
        self.libraryCache = libraryCache
        self.tocIndex = tocIndex
        self.readAloud = readAloud
    }

    func resolve(_ request: Request) async -> ReaderInitialLocation {
        let hrefs = request.publication.readingOrder.map(\.href)
        if let selection = request.pendingSelection {
            let selected = await selectedLocation(for: selection, in: request.publication)
            let target = Self.validating(selected, readingOrderHrefs: hrefs)
            if target.locator != nil { return target }
        }
        let restored = await restoredLocation(request)
        let target = Self.validating(restored, readingOrderHrefs: hrefs)
        if book.source == .storyteller, target.locator == nil {
            let current = libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book
            let publication = request.publication
            if let recovered = await ReaderMarkRecovery.resolve(locatorJSON: current.epubLocator, in: publication) {
                return ReaderInitialLocation(locator: recovered, locatorJSON: nil)
            }
            if current.canonicalEbookProgress > 0,
                let locator = await publication.locate(progression: current.canonicalEbookProgress) {
                return ReaderInitialLocation(locator: locator, locatorJSON: nil)
            }
        }
        guard book.source == .bookOrbit else { return target }
        let current = libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book
        return await Self.bookOrbitResume(target, progress: current.canonicalEbookProgress, in: request.publication)
    }

    static func bookOrbitResume(
        _ target: ReaderInitialLocation, progress: Double, in publication: Publication
    ) async -> ReaderInitialLocation {
        guard progress.isFinite, progress > 0, progress <= 1 else { return target }
        if EpubLocationBridge.canonicalFullEPUBCFI(EpubLocationBridge.epubCFI(from: target.locatorJSON)) != nil {
            return target
        }
        if let saved = target.locator {
            let isStart = saved.href.string == publication.readingOrder.first?.href
                && (saved.locations.totalProgression ?? 0) == 0
                && (saved.locations.progression ?? 0) == 0
                && saved.locations.fragments.isEmpty
                && saved.text.highlight?.isEmpty != false
                && saved.locations.otherLocations["cssSelector"] == nil
            guard isStart, progress > 0.02 else { return target }
        }
        guard let locator = await publication.locate(progression: progress) else { return target }
        return validating(ReaderInitialLocation(locator: locator, locatorJSON: nil),
                          readingOrderHrefs: publication.readingOrder.map(\.href))
    }

    static func selectedLocation(from selection: EbookReaderInitialSelection) -> ReaderInitialLocation? {
        guard let locatorJSON = selection.locatorJSON,
            let locator = try? Locator(jsonString: locatorJSON)
        else { return nil }
        return ReaderInitialLocation(locator: locator, locatorJSON: locatorJSON)
    }

    static func validating(
        _ location: ReaderInitialLocation,
        readingOrderHrefs: [String]
    ) -> ReaderInitialLocation {
        guard let locator = location.locator else {
            guard EpubLocationBridge.sourceEngine(from: location.locatorJSON) == .foliate,
                EpubLocationBridge.canonicalFullEPUBCFI(
                    EpubLocationBridge.epubCFI(from: location.locatorJSON)
                ) != nil
            else { return .unresolved }
            return location
        }

        let targetHref = ReaderLocationController.normalizedHref(locator.href.string)
        if !targetHref.isEmpty,
            !readingOrderHrefs.contains(where: { ReaderLocationController.normalizedHref($0) == targetHref })
        {
            AppLogger.library.warning("Ignoring stale initial locator href: \(locator.href.string)")
            return .unresolved
        }

        return ReaderInitialLocation(
            locator: locator,
            locatorJSON: location.locatorJSON ?? (try? locator.jsonString())
        )
    }

    private func selectedLocation(
        for selection: EbookReaderInitialSelection,
        in publication: Publication
    ) async -> ReaderInitialLocation {
        if let selected = Self.selectedLocation(from: selection) {
            return selected
        }
        if let entry = tocIndex.matchingEntry(for: selection),
            let link = entry.link,
            let locator = await publication.locate(link)
        {
            return ReaderInitialLocation(locator: locator, locatorJSON: nil)
        }
        return ReaderInitialLocation(
            locator: tocIndex.positionLocator(atChapter: selection.chapterIndex),
            locatorJSON: nil
        )
    }

    private func restoredLocation(_ request: Request) async -> ReaderInitialLocation {
        let freshestBook = libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book
        if let shared = await Self.sharedLocation(
            locatorJSON: freshestBook.epubLocator,
            syncedProgress: freshestBook.canonicalEbookProgress,
            in: request.publication,
            epubFileURL: request.epubFileURL
        ) {
            return shared
        }
        let freshlyReset = (freshestBook.source == .booklore || freshestBook.source == .enveLibrary) && freshestBook.serverReadStatus == "UNREAD"
            && freshestBook.canonicalEbookProgress == 0 && freshestBook.epubLocator == nil
        if !(freshlyReset && freshestBook.source == .enveLibrary),
            ReaderInitialLocationPolicy.bridgeCheckpointIsCurrent(
                observedAt: request.bridge?.observedAt,
                bookLastUpdate: freshestBook.lastUpdate,
                requireNewer: freshlyReset || (freshestBook.isStorytellerReadAloud && freshestBook.epubLocator != nil)
            ),
            let bridgeLocatorJSON = request.bridge?.locatorJSON,
            let bridgeLocator = try? Locator(jsonString: bridgeLocatorJSON)
        {
            return ReaderInitialLocation(locator: bridgeLocator, locatorJSON: bridgeLocatorJSON)
        }

        if freshlyReset, freshestBook.source == .booklore { return .unresolved }
        if freshestBook.source == .bookOrbit, request.engineKind == .readium, !request.usesMediaOverlayPosition,
            let locator = await Self.readiumLocatorFromCFI(
                freshestBook.epubLocator, epubFileURL: request.epubFileURL, publication: request.publication
            )
        {
            return ReaderInitialLocation(locator: locator, locatorJSON: nil)
        }
        if freshestBook.source == .enveLibrary, request.engineKind == .readium, !request.usesMediaOverlayPosition,
            let locator = await Self.libraryReadiumLocator(
                freshestBook.epubLocator, progress: freshestBook.canonicalEbookProgress,
                publication: request.publication
            )
        {
            return ReaderInitialLocation(locator: locator, locatorJSON: nil)
        }
        let preferred = await preferredLocation(in: request.publication, epubFileURL: request.epubFileURL)
        let latestBook = libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book
        guard !request.usesMediaOverlayPosition,
            request.engineKind == .foliate,
            let rawLocatorJSON = latestBook.epubLocator,
            !rawLocatorJSON.isEmpty,
            EpubLocationBridge.canStoreAlongsidePercentageSync(rawLocatorJSON)
        else {
            return ReaderInitialLocation(locator: preferred, locatorJSON: nil)
        }

        let rawLocator = try? Locator(jsonString: rawLocatorJSON)
        let rawProgress =
            EpubLocationBridge.totalProgression(from: rawLocatorJSON)
            ?? rawLocator?.locations.progression
            ?? 0
        guard ReaderInitialLocationPolicy.acceptsRawEngineLocator(
            canonicalProgress: latestBook.canonicalEbookProgress,
            rawProgress: rawProgress
        ) else {
            return ReaderInitialLocation(locator: preferred, locatorJSON: nil)
        }
        return ReaderInitialLocation(locator: rawLocator ?? preferred, locatorJSON: rawLocatorJSON)
    }

    static func readiumLocatorFromCFI(_ raw: String?, epubFileURL: URL?, publication: Publication?) async -> Locator? {
        guard let raw, let epubFileURL, let publication,
            let cfi = EpubLocationBridge.canonicalFullEPUBCFI(EpubLocationBridge.epubCFI(from: raw)),
            let converted = await EpubCFI.readiumLocatorJSON(
                forCFI: cfi,
                totalProgression: EpubLocationBridge.totalProgression(from: raw) ?? 0,
                preferTextAnchor: true,
                epubFileURL: epubFileURL
            ),
            let locator = try? Locator(jsonString: converted)
        else { return nil }
        return validating(
            ReaderInitialLocation(locator: locator, locatorJSON: converted),
            readingOrderHrefs: publication.readingOrder.map(\.href)
        ).locator
    }

    static func libraryReadiumLocator(
        _ raw: String?, progress: Double, publication: Publication?
    ) async -> Locator? {
        if let raw, EpubLocationBridge.canRestoreDirectly(raw),
            ReaderInitialLocationPolicy.acceptsRawEngineLocator(
                canonicalProgress: progress,
                rawProgress: EpubLocationBridge.totalProgression(from: raw) ?? progress
            ),
            let exact = try? Locator(jsonString: raw)
        {
            return exact
        }
        guard progress > 0 else { return nil }
        return await publication?.locate(progression: progress)
    }

    static func sharedLocation(
        locatorJSON: String?,
        syncedProgress: Double,
        in publication: Publication,
        epubFileURL: URL? = nil
    ) async -> ReaderInitialLocation? {
        guard let inputJSON = locatorJSON, let data = inputJSON.data(using: .utf8),
            var object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            let marker = object["enveSharedPosition"] as? NSNumber,
            CFGetTypeID(marker) == CFBooleanGetTypeID(), marker.boolValue,
            var locations = object["locations"] as? [String: Any],
            let total = locations["totalProgression"] as? NSNumber,
            CFGetTypeID(total) != CFBooleanGetTypeID(),
            total.doubleValue.isFinite, (0...1).contains(total.doubleValue),
            abs(syncedProgress - total.doubleValue) <= 0.000_001
        else { return nil }

        var locatorJSON = inputJSON
        let hasPortableAnchor = locations["cssSelector"] != nil || locations["domRange"] != nil ||
            (object["text"] as? [String: Any])?["highlight"] != nil ||
            (locations["fragments"] as? [String])?.contains(where: { !$0.contains("=") && !$0.hasPrefix("epubcfi(") }) == true
        if !hasPortableAnchor, let epubFileURL, let cfi = locations["cfi"] as? String,
            SharedReadingLocator.validCFI(cfi),
            let convertedJSON = await EpubCFI.readiumLocatorJSON(forCFI: cfi, totalProgression: total.doubleValue, epubFileURL: epubFileURL),
            var converted = SharedReadingLocator.object(convertedJSON),
            var convertedLocations = converted["locations"] as? [String: Any] {
            convertedLocations["cfi"] = cfi
            convertedLocations["enveSourceEngine"] = "foliate"
            converted["locations"] = convertedLocations
            converted["enveSharedPosition"] = true
            object = converted
            locations = convertedLocations
            locatorJSON = SharedReadingLocator.encoded(converted)
        }

        let readingOrderHrefs = publication.readingOrder.map(\.href)
        if let href = object["href"] as? String,
            ListeningPositionReadingLocation.validHref(href),
            let locator = try? Locator(jsonString: locatorJSON)
        {
            let location = Self.validating(
                ReaderInitialLocation(locator: locator, locatorJSON: locatorJSON),
                readingOrderHrefs: readingOrderHrefs
            )
            if location.locator != nil { return location }
        }

        guard let locator = await publication.locate(progression: total.doubleValue) else { return nil }
        var fallbackJSON: String?
        if let cfi = locations["cfi"] as? String, SharedReadingLocator.validCFI(cfi),
            var fallback = (try? locator.jsonString()).flatMap(SharedReadingLocator.object) {
            var fallbackLocations = fallback["locations"] as? [String: Any] ?? [:]
            fallbackLocations["cfi"] = cfi
            fallbackLocations["enveSourceEngine"] = "foliate"
            fallback["locations"] = fallbackLocations
            fallbackJSON = SharedReadingLocator.encoded(fallback)
        }
        let location = Self.validating(
            ReaderInitialLocation(locator: locator, locatorJSON: fallbackJSON),
            readingOrderHrefs: readingOrderHrefs
        )
        return location.locator == nil ? nil : location
    }

    private func preferredLocation(in publication: Publication, epubFileURL: URL?) async -> Locator? {
        profileSession.playback.mediaOverlay.syncCurrentPlaybackPositionIfActive(for: book)
        let freshestBook = libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book
        let isReadAloudLike = freshestBook.hasEPUB3MediaOverlay || readAloud.hasMediaOverlay
        let rawLocator = freshestBook.epubLocator.flatMap { $0.isEmpty ? nil : $0 }
        var parsed = rawLocator.flatMap { try? Locator(jsonString: $0) }
        if !isReadAloudLike, freshestBook.source == .storyteller, !freshestBook.epubLocatorIsAudio {
            if let exact = await Self.readiumLocatorFromCFI(
                rawLocator, epubFileURL: epubFileURL, publication: publication
            ) {
                return exact
            }
            if let parsed {
                if let recovered = await ReaderMarkRecovery.resolve(locatorJSON: rawLocator, in: publication) {
                    return recovered
                }
                return ReaderLocationController.strippingCFIFragments(parsed)
            }
        }
        if !isReadAloudLike, freshestBook.source == .booklore, freshestBook.isFinished, let saved = parsed {
            let validated = Self.validating(
                ReaderInitialLocation(locator: saved, locatorJSON: rawLocator),
                readingOrderHrefs: publication.readingOrder.map(\.href)
            )
            if let locator = validated.locator { return locator }
            parsed = nil
        }

        if !isReadAloudLike, let rawLocator, let parsed,
            await isPreparedPassageLocator(rawLocator, for: freshestBook, epubFileURL: epubFileURL)
        {
            return parsed
        }

        if !isReadAloudLike, rawLocator == nil,
            let calibrated = await calibratedLinkedAudioLocation(for: freshestBook, in: publication, epubFileURL: epubFileURL)
        {
            return calibrated
        }

        let progressLocation = tocIndex.locatorAtOrBefore(progression: freshestBook.canonicalEbookProgress)
        let ranking = ReaderInitialLocationPolicy.storedRanking(
            isReadAloudLike: isReadAloudLike,
            syncedProgress: freshestBook.canonicalEbookProgress,
            hasProgressLocator: progressLocation != nil,
            storedProgress: parsed.map { $0.locations.totalProgression ?? $0.locations.progression ?? 0 },
            highlight: parsed?.text.highlight
        )

        for step in ranking {
            switch step {
            case .overlayRestore:
                if let rawLocator,
                    let overlayLocation = await readAloud.resolvedInitialLocation(
                        rawLocator: rawLocator,
                        parsed: parsed,
                        publication: publication
                    )
                {
                    return overlayLocation
                }
            case .progressLocator:
                if let progressLocation { return progressLocation }
            case .snippetSearch:
                if let parsed,
                    let highlight = parsed.text.highlight,
                    let resolved = await resolveLocatorBySnippet(
                        highlight: highlight,
                        preferredHref: parsed.href.string,
                        in: publication
                    )
                {
                    return resolved
                }
            case .storedLocator:
                if let parsed { return ReaderLocationController.strippingCFIFragments(parsed) }
            }
        }
        return nil
    }

    /// A saved locator that is exactly a prepared passage of this reading revision opens by its quote and
    /// context, so a repeated sentence cannot resolve to its first occurrence.
    private func isPreparedPassageLocator(_ locatorJSON: String, for ebook: Book, epubFileURL: URL?) async -> Bool {
        guard let epubFileURL, let quote = PassageLocatorQuote(locatorJSON: locatorJSON),
            let audiobook = profileSession.playback.linker.linkedAudiobook(for: ebook)
        else { return false }
        let passages = profileSession.passageAlignment
        guard await passages.isPreparedReadingRevision(ebook: ebook, audiobook: audiobook, openedFileURL: epubFileURL),
            case .matched(let mapping) = await passages.textResolution(
                ebook: ebook, audiobook: audiobook, href: quote.href, quote: quote.highlight, chapterProgression: quote.progression
            )
        else { return false }
        return mapping.locatorJSON == locatorJSON
    }

    private func calibratedLinkedAudioLocation(
        for freshestBook: Book,
        in publication: Publication,
        epubFileURL: URL?
    ) async -> Locator? {
        guard let linkedBook = profileSession.playback.linker.linkedAudiobook(for: freshestBook) else {
            return nil
        }
        let linked = libraryCache.bookInMemory(stableId: linkedBook.stableId) ?? linkedBook
        let stored = profileSession.bookProgress.loadProgress(for: linked)
        let duration = max(linked.duration ?? 0, stored?.duration ?? 0)
        let linkedDate = linked.lastUpdate
        let storedDate = stored.map { Date(timeIntervalSince1970: $0.lastUpdated) } ?? .distantPast
        let audioDate = max(linkedDate, storedDate)
        let audioTime = storedDate > linkedDate ? (stored?.progress ?? 0) : linked.currentTime
        guard duration > 0, audioDate >= freshestBook.lastUpdate else { return nil }
        let passages = profileSession.passageAlignment
        if let epubFileURL,
            await passages.isPreparedReadingRevision(ebook: freshestBook, audiobook: linked, openedFileURL: epubFileURL),
            let mapping = await passages.audioResolution(ebook: freshestBook, audiobook: linked, bookTime: audioTime).handoffMapping,
            let locator = try? Locator(jsonString: mapping.locatorJSON)
        {
            return locator
        }
        guard let hint = profileSession.linkedProgress.calibratedLocatorHint(
            ebookStableId: freshestBook.stableId,
            audiobookStableId: linked.stableId,
            audioProgress: min(max(audioTime / duration, 0), 1)
        ) else { return nil }

        return await resolveLocatorBySnippet(
            highlight: hint.quote,
            preferredHref: hint.href ?? "",
            in: publication
        )
    }

    private func resolveLocatorBySnippet(
        highlight: String,
        preferredHref: String,
        in publication: Publication
    ) async -> Locator? {
        switch await publication.search(query: highlight, options: nil) {
        case .success(let iterator):
            var fallbackMatch: Locator?
            while case .success(let collection) = await iterator.next(), let collection {
                for locator in collection.locators {
                    if locator.href.string == preferredHref { return locator }
                    if fallbackMatch == nil { fallbackMatch = locator }
                }
            }
            return fallbackMatch
        case .failure(let error):
            AppLogger.library.warning("Snippet search failed: \(error.localizedDescription)")
            return nil
        }
    }
}
