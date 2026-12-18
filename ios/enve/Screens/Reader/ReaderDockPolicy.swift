#if os(iOS)
import Foundation

enum ReaderDockTool: String, Codable, CaseIterable, Identifiable {
    case contents, appearance, search, librarian
    var id: String { rawValue }
}

struct ReaderDockPolicy {
    var uses: [String: Int] = [:]
    var side: Int

    init(defaults: UserDefaults) {
        uses = defaults.dictionary(forKey: "reader.toolUses") as? [String: Int] ?? [:]
        side = defaults.integer(forKey: "reader.dockSide")
    }

    mutating func record(_ action: ReaderDockTool, defaults: UserDefaults) {
        uses[action.rawValue, default: 0] += 1
        defaults.set(uses, forKey: "reader.toolUses")
    }

    func tools(appearance: Bool, search: Bool, librarian: Bool) -> [ReaderDockTool] {
        let available = ReaderDockTool.allCases.filter {
            switch $0 {
            case .contents: true
            case .appearance: appearance
            case .search: search
            case .librarian: librarian
            }
        }
        guard side != 0 else { return available }
        let ordered = available.sorted { uses[$0.rawValue, default: 0] > uses[$1.rawValue, default: 0] }
        return side < 0 ? ordered : Array(ordered.reversed())
    }
}
#endif
