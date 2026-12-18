#if os(iOS)
import Foundation

struct ReaderToolbarOptions: RawRepresentable, Equatable {
    enum Mode: String { case oneHanded, focus, study, restore }

    enum Hand: String, Codable, CaseIterable {
        case automatic = "Automatic", left = "Left", right = "Right"
    }

    enum Action: String, Codable, CaseIterable {
        case previous = "Back", tools = "Tools", next = "Forward"
    }

    enum Indicator: String, Codable, CaseIterable {
        case off = "Off", clock = "Clock", battery = "Battery", chapter = "Chapter progress"
        case remaining = "Time to next chapter", page = "Printed page"
    }

    struct Layout: Codable, Equatable {
        var order: [ReaderDockTool] = []
        var hidden: [ReaderDockTool] = []
        var hand: Hand = .automatic
        var edgeWidth = 0.13
        var left: Action = .previous
        var center: Action = .tools
        var right: Action = .next
        var opacity = 1.0
        var minimalProgress = false
        var quiet = false
        var edgeShadow = false
        var indicator: Indicator = .off
        var showPrintedPages = true

        init() {}

        init(from decoder: Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            order = try values.decodeIfPresent([ReaderDockTool].self, forKey: .order) ?? order
            hidden = try values.decodeIfPresent([ReaderDockTool].self, forKey: .hidden) ?? hidden
            hand = try values.decodeIfPresent(Hand.self, forKey: .hand) ?? hand
            edgeWidth = try values.decodeIfPresent(Double.self, forKey: .edgeWidth) ?? edgeWidth
            left = try values.decodeIfPresent(Action.self, forKey: .left) ?? left
            center = try values.decodeIfPresent(Action.self, forKey: .center) ?? center
            right = try values.decodeIfPresent(Action.self, forKey: .right) ?? right
            opacity = try values.decodeIfPresent(Double.self, forKey: .opacity) ?? opacity
            minimalProgress = try values.decodeIfPresent(Bool.self, forKey: .minimalProgress) ?? minimalProgress
            quiet = try values.decodeIfPresent(Bool.self, forKey: .quiet) ?? quiet
            edgeShadow = try values.decodeIfPresent(Bool.self, forKey: .edgeShadow) ?? edgeShadow
            indicator = try values.decodeIfPresent(Indicator.self, forKey: .indicator) ?? indicator
            showPrintedPages = try values.decodeIfPresent(Bool.self, forKey: .showPrintedPages) ?? showPrintedPages
        }

        var orderedTools: [ReaderDockTool] {
            order + ReaderDockTool.allCases.filter { !order.contains($0) }
        }

        func action(at x: Double, reversed: Bool) -> Action {
            if x < edgeWidth { return reversed && hand == .automatic ? right : left }
            if x > 1 - edgeWidth { return reversed && hand == .automatic ? left : right }
            return center
        }

        mutating func reach(_ side: Hand) {
            hand = side
            edgeWidth = side == .automatic ? 0.13 : 0.32
            left = side == .left ? .next : .previous
            right = side == .left ? .previous : .next
            center = .tools
        }
    }

    static let key = "reader.toolbar.v1"
    private static let backup = "reader.toolbar.beforeEnvironment"
    var layout = Layout()

    init() {}

    init?(rawValue: String) {
        guard let value = try? JSONDecoder().decode(Layout.self, from: Data(rawValue.utf8)),
              Set(value.order).count == value.order.count,
              [value.left, value.center, value.right].contains(.tools)
        else { return nil }
        layout = value
    }

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.layout == rhs.layout
    }

    var rawValue: String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        guard let data = try? encoder.encode(layout) else { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    private static let appliedKey = "reader.toolbar.applied"
    private static let modeKey = "reader.toolbar.mode"

    static func apply(_ mode: Mode, defaults: UserDefaults) {
        let prior = defaults.string(forKey: modeKey).flatMap(Mode.init(rawValue:))
        guard (prior ?? .restore) != mode else { return }
        var value = defaults.string(forKey: key).flatMap(Self.init(rawValue:)) ?? Self()
        if let original = defaults.string(forKey: backup).flatMap(Self.init(rawValue:)),
           let applied = defaults.string(forKey: appliedKey).flatMap(Self.init(rawValue:)) {
            func restore<T: Equatable>(_ path: WritableKeyPath<Layout, T>) {
                if value.layout[keyPath: path] == applied.layout[keyPath: path] {
                    value.layout[keyPath: path] = original.layout[keyPath: path]
                }
            }
            restore(\.quiet)
            restore(\.order)
            restore(\.hidden)
            restore(\.indicator)
            restore(\.hand)
            restore(\.edgeWidth)
            // Keep a usable Tools zone even when two zones were swapped manually.
            if value.layout.left == applied.layout.left && value.layout.center == applied.layout.center &&
                value.layout.right == applied.layout.right {
                value.layout.left = original.layout.left
                value.layout.center = original.layout.center
                value.layout.right = original.layout.right
            }
        }
        let baseline = value.rawValue
        switch mode {
        case .restore:
            defaults.set(baseline, forKey: key)
            for name in [modeKey, appliedKey, backup] { defaults.removeObject(forKey: name) }
            return
        case .oneHanded:
            value.layout.reach(value.layout.hand == .left || (value.layout.hand == .automatic && defaults.integer(forKey: "reader.dockSide") < 0) ? .left : .right)
        case .focus:
            value.layout.quiet = true
        case .study:
            value.layout.quiet = false
            value.layout.order = [.contents, .search, .appearance, .librarian]
            value.layout.hidden = []
            value.layout.indicator = .chapter
        }
        defaults.set(baseline, forKey: backup)
        defaults.set(mode.rawValue, forKey: modeKey)
        defaults.set(value.rawValue, forKey: appliedKey)
        defaults.set(value.rawValue, forKey: key)
    }
}
#endif
