#if !os(tvOS)
import Foundation

@MainActor
final class ReaderNotebookTrails {
    struct Passage: Codable, Hashable, Identifiable {
        let bookStableID: String
        let annotationID: String
        var bookTitle = ""
        var excerpt = ""
        var locator: String?

        var id: String { "\(bookStableID)/\(annotationID)" }

        func matches(_ other: Passage) -> Bool { id == other.id }
    }

    struct Link: Codable, Hashable, Identifiable {
        let id: UUID
        let first: Passage
        let second: Passage
        let created: Date

        func other(than passage: Passage) -> Passage? {
            if first.matches(passage) { return second }
            if second.matches(passage) { return first }
            return nil
        }
    }

    struct Return: Codable, Hashable {
        let bookStableID: String
        let bookTitle: String
        let label: String
        let locator: String?
    }

    static let returnLimit = 20

    private let defaults: UserDefaults
    private let linksKey = "reader.quotationTrails.links"
    private let pinnedKey = "reader.quotationTrails.pinned"
    private let returnsKey = "reader.quotationTrails.returns"

    init(defaults: UserDefaults) {
        self.defaults = defaults
    }

    var links: [Link] {
        guard let data = defaults.data(forKey: linksKey) else { return [] }
        return (try? JSONDecoder().decode([Link].self, from: data)) ?? []
    }

    var pinned: Passage? {
        guard let data = defaults.data(forKey: pinnedKey) else { return nil }
        return try? JSONDecoder().decode(Passage.self, from: data)
    }

    func pin(_ passage: Passage) {
        defaults.set(try? JSONEncoder().encode(passage), forKey: pinnedKey)
    }

    func clearPin() {
        defaults.removeObject(forKey: pinnedKey)
    }

    func links(for passage: Passage) -> [Link] {
        links.filter { $0.other(than: passage) != nil }
    }

    @discardableResult
    func link(_ first: Passage, to second: Passage, at date: Date = Date()) -> Bool {
        guard !first.matches(second),
            !links.contains(where: { $0.other(than: first)?.matches(second) == true })
        else { return false }
        save(links + [Link(id: UUID(), first: first, second: second, created: date)])
        return true
    }

    func remove(_ link: Link) {
        save(links.filter { $0.id != link.id })
    }

    var returns: [Return] {
        guard let data = defaults.data(forKey: returnsKey) else { return [] }
        return (try? JSONDecoder().decode([Return].self, from: data)) ?? []
    }

    func pushReturn(_ place: Return) {
        var stack = returns
        if stack.last == place { return }
        stack.append(place)
        saveReturns(Array(stack.suffix(Self.returnLimit)))
    }

    @discardableResult
    func popReturn() -> Return? {
        var stack = returns
        let place = stack.popLast()
        saveReturns(stack)
        return place
    }

    func clearReturns() {
        defaults.removeObject(forKey: returnsKey)
    }

    private func saveReturns(_ stack: [Return]) {
        if stack.isEmpty {
            clearReturns()
        } else {
            defaults.set(try? JSONEncoder().encode(stack), forKey: returnsKey)
        }
    }

    private func save(_ links: [Link]) {
        defaults.set(try? JSONEncoder().encode(links), forKey: linksKey)
    }
}
#endif
