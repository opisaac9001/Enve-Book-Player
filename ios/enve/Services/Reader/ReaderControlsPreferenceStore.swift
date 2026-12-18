#if os(iOS)
import Foundation
import Observation

nonisolated enum ReaderControlScheme: String, CaseIterable, Identifiable, Sendable {
    case matchPage, light, dark

    var id: String { rawValue }

    var label: String {
        switch self {
        case .matchPage: "Match page"
        case .light: "Light"
        case .dark: "Dark"
        }
    }
}

nonisolated struct ReaderControlContrast: Equatable, Sendable {
    struct RGB: Equatable, Sendable {
        let red: Double
        let green: Double
        let blue: Double

        init(red: Double, green: Double, blue: Double) {
            self.red = red
            self.green = green
            self.blue = blue
        }

        init(hex: Int) {
            self.init(
                red: Double((hex >> 16) & 0xFF) / 255,
                green: Double((hex >> 8) & 0xFF) / 255,
                blue: Double(hex & 0xFF) / 255
            )
        }

        var luminance: Double {
            func linear(_ channel: Double) -> Double {
                channel <= 0.039_28 ? channel / 12.92 : pow((channel + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
        }

        func blended(over background: RGB, alpha: Double) -> RGB {
            RGB(
                red: red * alpha + background.red * (1 - alpha),
                green: green * alpha + background.green * (1 - alpha),
                blue: blue * alpha + background.blue * (1 - alpha)
            )
        }
    }

    enum Rating: Equatable, Sendable {
        case readable, largeTextOnly, low
    }

    static let minimumTextRatio = 4.5
    static let minimumLargeTextRatio = 3.0

    // Reader panels are translucent, so glyphs sit on the panel blended with the page beneath it.
    private static let lightPanel = (color: RGB(hex: 0xFFFFFF), alpha: 0.82, glyph: RGB(hex: 0x1D1D1D))
    private static let darkPanel = (color: RGB(hex: 0x000000), alpha: 0.6, glyph: RGB(hex: 0xFEFEFE))

    let scheme: ReaderControlScheme
    let page: RGB

    var resolvedIsDark: Bool {
        switch scheme {
        case .light: false
        case .dark: true
        case .matchPage: Self.ratio(page: page, dark: true) > Self.ratio(page: page, dark: false)
        }
    }

    var ratio: Double {
        Self.ratio(page: page, dark: resolvedIsDark)
    }

    var rating: Rating {
        if ratio >= Self.minimumTextRatio { return .readable }
        if ratio >= Self.minimumLargeTextRatio { return .largeTextOnly }
        return .low
    }

    static func ratio(page: RGB, dark: Bool) -> Double {
        let panel = dark ? darkPanel : lightPanel
        let surface = panel.color.blended(over: page, alpha: panel.alpha)
        return contrastRatio(panel.glyph, surface)
    }

    static func contrastRatio(_ first: RGB, _ second: RGB) -> Double {
        let lighter = max(first.luminance, second.luminance)
        let darker = min(first.luminance, second.luminance)
        return (lighter + 0.05) / (darker + 0.05)
    }
}

@MainActor
@Observable
final class ReaderControlsPreferenceStore {
    static let shared = ReaderControlsPreferenceStore()

    private enum Key {
        static let scheme = "reader.controls.scheme"
    }

    private let resolveDefaults: () -> UserDefaults
    private var revision = 0

    init(defaults: @escaping () -> UserDefaults = { ProfileSwitchCoordinator.shared.activeSession.defaults }) {
        resolveDefaults = defaults
    }

    private var defaults: UserDefaults {
        _ = revision
        return resolveDefaults()
    }

    var scheme: ReaderControlScheme {
        get { defaults.string(forKey: Key.scheme).flatMap(ReaderControlScheme.init(rawValue:)) ?? .matchPage }
        set { write(newValue.rawValue, Key.scheme) }
    }

    private func write(_ value: Any, _ key: String) {
        resolveDefaults().set(value, forKey: key)
        revision += 1
    }
}
#endif
