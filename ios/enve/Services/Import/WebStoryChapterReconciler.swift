#if !os(tvOS)
import Foundation

nonisolated enum WebStoryUpdateRejection: LocalizedError, Equatable {
    case emptySource
    case untrustedChapter
    case duplicateChapters
    case missingChapters(Int)
    case reorderedChapters
    case insertedChapters
    case tooManyNewChapters
    case truncatedChapter

    var errorDescription: String? {
        switch self {
        case .emptySource: "The story's chapter list came back empty. Your saved copy wasn't changed."
        case .untrustedChapter: "The chapter list pointed somewhere unexpected. Your saved copy wasn't changed."
        case .duplicateChapters: "The chapter list repeats a chapter. Your saved copy wasn't changed."
        case .missingChapters(let count): "\(count) saved chapter\(count == 1 ? " is" : "s are") no longer listed. Your saved copy wasn't changed."
        case .reorderedChapters: "The author reordered chapters. Your saved copy wasn't changed."
        case .insertedChapters: "A chapter was added before the newest one you have. Your saved copy wasn't changed."
        case .tooManyNewChapters: "Too many new chapters to add at once. Import the story again instead."
        case .truncatedChapter: "A chapter came back empty or much shorter than your copy. Your saved copy wasn't changed."
        }
    }
}

nonisolated enum WebStoryChapterReconciler {
    static let maxNewChapters = 500

    static func newChapters(
        saved: [String],
        remote: [WebStoryChapter],
        isTrusted: (URL) -> Bool
    ) throws -> [WebStoryChapter] {
        guard !remote.isEmpty else { throw WebStoryUpdateRejection.emptySource }
        guard remote.allSatisfy({ isTrusted($0.url) }) else { throw WebStoryUpdateRejection.untrustedChapter }
        let remoteIDs = remote.map(\.id)
        guard Set(remoteIDs).count == remoteIDs.count else { throw WebStoryUpdateRejection.duplicateChapters }
        let listed = Set(remoteIDs)
        let missing = saved.filter { !listed.contains($0) }.count
        guard missing == 0 else { throw WebStoryUpdateRejection.missingChapters(missing) }
        let prefix = Array(remoteIDs.prefix(saved.count))
        guard prefix == saved else {
            throw Set(prefix) == Set(saved) ? WebStoryUpdateRejection.reorderedChapters : WebStoryUpdateRejection.insertedChapters
        }
        let additions = Array(remote.dropFirst(saved.count))
        guard additions.count <= maxNewChapters else { throw WebStoryUpdateRejection.tooManyNewChapters }
        return additions
    }

    static func newChapters(
        saved: [String],
        remoteTail: [WebStoryChapter],
        offset: Int,
        isTrusted: (URL) -> Bool
    ) throws -> [WebStoryChapter] {
        guard offset >= 0, offset <= saved.count else { throw WebStoryUpdateRejection.missingChapters(saved.count - offset) }
        return try newChapters(saved: Array(saved.dropFirst(offset)), remote: remoteTail, isTrusted: isTrusted)
    }
}

nonisolated enum WebStorySourceTrust {
    static let royalRoadHosts: Set<String> = ["royalroad.com", "www.royalroad.com"]

    static func royalRoadFictionID(_ url: URL) -> String? {
        guard url.scheme?.lowercased() == "https", url.user == nil, url.password == nil, url.port == nil,
            let host = url.host?.lowercased(), royalRoadHosts.contains(host),
            let match = url.path.wholeMatch(of: /\/fiction\/([1-9]\d{0,14})(?:\/[^\/]+)?\/?/)
        else { return nil }
        return String(match.1)
    }

    static func isRoyalRoadChapter(_ url: URL, fictionID: String) -> Bool {
        guard url.scheme?.lowercased() == "https", url.user == nil, url.password == nil, url.port == nil,
            let host = url.host?.lowercased(), royalRoadHosts.contains(host)
        else { return false }
        if let match = url.path.wholeMatch(of: /\/fiction\/([1-9]\d{0,14})\/[^\/]+\/chapter\/[1-9]\d{0,14}(?:\/[^\/]*)?\/?/) {
            return String(match.1) == fictionID
        }
        return url.path.wholeMatch(of: /\/fiction\/chapter\/[1-9]\d{0,14}\/?/) != nil
    }

    static func isRoyalRoadCover(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", url.user == nil, url.password == nil, url.port == nil,
            let host = url.host?.lowercased()
        else { return false }
        return host == "royalroadcdn.com" || host.hasSuffix(".royalroadcdn.com")
            || (royalRoadHosts.contains(host) && url.path.hasPrefix("/public/covers"))
    }

    static func isWebLink(_ url: URL) -> Bool {
        guard let scheme = url.scheme?.lowercased(), ["http", "https"].contains(scheme),
            let host = url.host, !host.isEmpty, url.user == nil, url.password == nil
        else { return false }
        return true
    }

    static func isTrusted(_ url: URL, for source: WebStoryFollowSource) -> Bool {
        switch source {
        case .ao3(let workURL):
            guard let work = AO3Source(url: workURL), work.workURL == workURL else { return false }
            return url == workURL || work.chapterURL(url) == url
        case .royalRoad(let fictionURL):
            guard let fictionID = royalRoadFictionID(fictionURL) else { return false }
            return isRoyalRoadChapter(url, fictionID: fictionID)
        case .forum(let thread, _):
            guard url.scheme == "https", url.host?.lowercased() == thread.host else { return false }
            return url.path.wholeMatch(of: /\/posts\/\d{1,12}\//) != nil
        case .feed:
            return isWebLink(url)
        }
    }
}
#endif
