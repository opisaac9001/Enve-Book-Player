#if !os(tvOS)
import Foundation

@MainActor
final class ReaderRecentPlaces {
    struct Place: Codable, Identifiable, Equatable {
        let locator: String
        let chapter: String?
        let progress: Double?
        let visited: Date
        var id: String { locator }
    }

    private let defaults: UserDefaults
    private let key: String

    init(bookID: String, defaults: UserDefaults) {
        self.defaults = defaults
        key = "reader.recentPlaces." + bookID
    }

    var places: [Place] {
        guard let data = defaults.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([Place].self, from: data)) ?? []
    }

    func record(_ place: Place) {
        let history = [place] + places.filter { $0.locator != place.locator }.prefix(7)
        replace(Array(history))
    }

    func replace(_ history: [Place]) {
        if let data = try? JSONEncoder().encode(Array(history.prefix(8))) { defaults.set(data, forKey: key) }
    }
}
#endif
