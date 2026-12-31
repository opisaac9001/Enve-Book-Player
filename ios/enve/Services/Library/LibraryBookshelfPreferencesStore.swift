import Foundation
import Observation

enum LibraryBookshelfStyle: String, CaseIterable {
    case mixed, spines

    var title: String {
        switch self {
        case .mixed: "Covers and spines"
        case .spines: "Spines only"
        }
    }
}

@Observable
final class LibraryBookshelfPreferencesStore {
    var groupSeries: Bool {
        didSet { defaults.set(groupSeries, forKey: Self.groupKey) }
    }
    private static let groupKey = "library.bookshelf.groupSeries"
    private(set) var style: LibraryBookshelfStyle
    private(set) var featuredIDs: [String]

    @ObservationIgnored private let defaults: UserDefaults

    private static let styleKey = "library.bookshelf.style"
    private static let featuredKey = "library.bookshelf.featured"

    init(defaults: UserDefaults) {
        self.defaults = defaults
        groupSeries = defaults.bool(forKey: Self.groupKey)
        style = LibraryBookshelfStyle(rawValue: defaults.string(forKey: Self.styleKey) ?? "") ?? .mixed
        featuredIDs = Array((defaults.stringArray(forKey: Self.featuredKey) ?? []).suffix(500))
    }

    func select(_ style: LibraryBookshelfStyle) {
        guard style != self.style else { return }
        self.style = style
        defaults.set(style.rawValue, forKey: Self.styleKey)
    }

    func isFeatured(_ bookID: String) -> Bool {
        featuredIDs.contains(bookID)
    }

    func setFeatured(_ featured: Bool, bookID: String) {
        guard featured != featuredIDs.contains(bookID) else { return }
        if featured {
            featuredIDs.append(bookID)
            if featuredIDs.count > 500 { featuredIDs.removeFirst() }
        } else {
            featuredIDs.removeAll { $0 == bookID }
        }
        defaults.set(featuredIDs, forKey: Self.featuredKey)
    }
}
