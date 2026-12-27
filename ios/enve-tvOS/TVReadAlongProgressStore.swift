import Foundation

@MainActor
final class TVReadAlongProgressStore {
    struct Position: Codable, Equatable {
        let href: String
        let fragmentID: String
        let offset: TimeInterval
        let observedAt: Date
        var pendingLocator: String?
    }

    static let shared = TVReadAlongProgressStore()
    private let defaults: UserDefaults
    private let key = "storyteller.tv.readAlongPositions.v1"
    private var positions: [String: Position]

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        positions = defaults.data(forKey: key)
            .flatMap { try? JSONDecoder().decode([String: Position].self, from: $0) } ?? [:]
    }

    func position(for bookID: String) -> Position? { positions[bookID] }

    func acknowledge(_ date: Date, for bookID: String) {
        guard var position = positions[bookID], position.observedAt == date, position.pendingLocator != nil else { return }
        position.pendingLocator = nil
        save(position, for: bookID)
    }

    func save(_ position: Position, for bookID: String) {
        positions[bookID] = position
        defaults.set(try? JSONEncoder().encode(positions), forKey: key)
    }
}

nonisolated struct TVReadAlongLocator: Codable, Equatable {
    struct Locations: Codable, Equatable {
        let fragments: [String]?
        let progression: Double?
        let totalProgression: Double?
        let enveNarration: Bool?
        let enveSpokenTime: Double?
    }

    let href: String
    let type: String?
    let locations: Locations

    var json: String? {
        guard let data = try? JSONEncoder().encode(self) else { return nil }
        return String(decoding: data, as: UTF8.self)
    }
}

extension TVStorytellerTimeline {
    nonisolated struct Target: Equatable {
        let index: Int
        let offset: TimeInterval
    }

    func target(for json: String) -> Target? {
        guard !clips.isEmpty,
            let locator = try? JSONDecoder().decode(TVReadAlongLocator.self, from: Data(json.utf8)),
            locator.type?.hasPrefix("audio/") != true
        else { return nil }
        let locations = locator.locations
        if locator.href.isEmpty, locations.fragments?.isEmpty != false {
            if locations.totalProgression == 0 { return Target(index: 0, offset: 0) }
            if locations.totalProgression == 1 {
                return Target(index: clips.count - 1, offset: clips[clips.count - 1].duration)
            }
            return nil
        }
        let parts = locator.href.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false)
        guard let path = parts.first, !path.isEmpty else { return nil }
        let href = TVStorytellerPaths.normalizeHref(String(path))
        let fragments = Set((locations.fragments ?? []) + parts.dropFirst().map(String.init))
        var exact: Int?
        var relative: Int?
        var ambiguous = false
        for index in clips.indices where fragments.isEmpty || fragments.contains(clips[index].fragmentId) {
            let candidate = TVStorytellerPaths.normalizeHref(clips[index].textHref)
            if candidate == href {
                exact = index
                break
            }
            if candidate.hasSuffix("/" + href) || href.hasSuffix("/" + candidate) {
                if let relative, clips[relative].textHref != clips[index].textHref { ambiguous = true }
                if relative == nil { relative = index }
            }
        }
        guard let index = exact ?? (ambiguous ? nil : relative) else { return nil }
        if fragments.isEmpty {
            guard let progress = locations.progression, (0...1).contains(progress) else { return nil }
            let range = chapterRange(at: index)
            let seconds = range.lowerBound + (range.upperBound - range.lowerBound) * progress
            let time = min(seconds, max(range.lowerBound, range.upperBound - 0.001))
            guard let target = clipIndex(at: time) else { return nil }
            return Target(index: target, offset: time - starts[target])
        }
        // A text percentage may describe a different edition. Never cross the anchored passage.
        let elapsed = locations.enveSpokenTime ?? (locations.totalProgression ?? 0) * duration
        let offset = elapsed - starts[index]
        return Target(index: index, offset: (0...clips[index].duration).contains(offset) ? offset : 0)
    }

    private func chapterRange(at index: Int) -> ClosedRange<TimeInterval> {
        let href = clips[index].textHref
        var first = index
        var last = index
        while first > 0 && clips[first - 1].textHref == href { first -= 1 }
        while last + 1 < clips.count && clips[last + 1].textHref == href { last += 1 }
        return starts[first]...(starts[last] + clips[last].duration)
    }

    func locator(at index: Int, elapsed: TimeInterval) -> TVReadAlongLocator? {
        guard clips.indices.contains(index), duration > 0 else { return nil }
        let clip = clips[index]
        let range = chapterRange(at: index)
        let length = range.upperBound - range.lowerBound
        return TVReadAlongLocator(
            href: clip.textHref,
            type: "application/xhtml+xml",
            locations: .init(
                fragments: [clip.fragmentId],
                progression: min(1, max(0, (elapsed - range.lowerBound) / length)),
                totalProgression: min(1, max(0, elapsed / duration)),
                enveNarration: true,
                enveSpokenTime: elapsed
            )
        )
    }
}
