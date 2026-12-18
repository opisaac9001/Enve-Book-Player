#if os(iOS)
import Observation
import SwiftUI
import Translation

@available(iOS 18.0, *)
@MainActor
@Observable
final class BilingualLanguageCatalog {
    private(set) var supported: [Locale.Language] = []
    private(set) var loaded = false

    @concurrent
    private static func supportedLanguages() async -> [Locale.Language] {
        await LanguageAvailability().supportedLanguages
    }

    func load() async {
        let languages = await Self.supportedLanguages()
        supported = languages.sorted {
            BilingualLanguages.name(of: $0)
                .localizedCaseInsensitiveCompare(BilingualLanguages.name(of: $1)) == .orderedAscending
        }
        loaded = true
    }

    func status(from source: Locale.Language, to target: Locale.Language) async -> LanguageAvailability.Status {
        await LanguageAvailability().status(from: source, to: target)
    }
}

@available(iOS 18.0, *)
enum BilingualLanguages {
    private static let targetKey = "bilingual.targetLanguage"

    static func storedTarget(in defaults: UserDefaults) -> Locale.Language? {
        defaults.string(forKey: targetKey).map(Locale.Language.init(identifier:))
    }

    static func storeTarget(_ language: Locale.Language?, in defaults: UserDefaults) {
        if let language {
            defaults.set(language.maximalIdentifier, forKey: targetKey)
        } else {
            defaults.removeObject(forKey: targetKey)
        }
    }

    static func name(of language: Locale.Language) -> String {
        let identifier = language.minimalIdentifier
        return Locale.current.localizedString(forIdentifier: identifier) ?? identifier
    }

    static func layoutDirection(of language: Locale.Language?) -> LayoutDirection {
        language?.characterDirection == .rightToLeft ? .rightToLeft : .leftToRight
    }

    static func suggestedTarget(for source: Locale.Language?, in supported: [Locale.Language]) -> Locale.Language? {
        for identifier in Locale.preferredLanguages + ["en", "es"] {
            if let language = match(Locale.Language(identifier: identifier), in: supported),
               language.languageCode != source?.languageCode {
                return language
            }
        }
        return nil
    }

    static func match(_ language: Locale.Language?, in supported: [Locale.Language]) -> Locale.Language? {
        guard let language else { return nil }
        if let exact = supported.first(where: { $0 == language }) { return exact }
        return supported.first { candidate in
            candidate.languageCode == language.languageCode
                && (language.script == nil || candidate.script == nil || candidate.script == language.script)
        }
    }
}

@available(iOS 18.0, *)
struct LanguagePairControl: View {
    @Environment(\.hearth) private var hearth

    let supported: [Locale.Language]
    @Binding var source: Locale.Language?
    @Binding var target: Locale.Language?
    var detected: Locale.Language?
    var swapDisabled = false
    let onSwap: () -> Void

    var body: some View {
        HStack(spacing: 8) {
            languageMenu(title: sourceTitle, selection: $source, includesDetected: true, label: "Source language")
            GlyphButton(systemImage: "arrow.left.arrow.right", size: 44, glyphSize: 14, label: "Swap languages") {
                onSwap()
            }
            .disabled(swapDisabled)
            .opacity(swapDisabled ? 0.4 : 1)
            languageMenu(title: targetTitle, selection: $target, includesDetected: false, label: "Translate to")
        }
    }

    private var sourceTitle: String {
        if let source { return BilingualLanguages.name(of: source) }
        if let detected { return BilingualLanguages.name(of: detected) }
        return "Detect"
    }

    private var targetTitle: String {
        target.map(BilingualLanguages.name(of:)) ?? "Choose"
    }

    private func languageMenu(
        title: String,
        selection: Binding<Locale.Language?>,
        includesDetected: Bool,
        label: String
    ) -> some View {
        Menu {
            Picker(label, selection: selection) {
                if includesDetected, let detected {
                    Text("Auto · \(BilingualLanguages.name(of: detected))")
                        .tag(Locale.Language?.none)
                }
                if selection.wrappedValue == nil && (!includesDetected || detected == nil) {
                    Text("Choose language").tag(Locale.Language?.none)
                }
                ForEach(supported, id: \.maximalIdentifier) { language in
                    Text(BilingualLanguages.name(of: language)).tag(Optional(language))
                }
            }
        } label: {
            HStack(spacing: 5) {
                Text(title)
                    .font(.hearthUI(13, weight: .medium))
                    .lineLimit(1)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.hearthUI(9, weight: .semibold))
            }
            .foregroundStyle(hearth.text)
            .padding(.horizontal, 12)
            .frame(minHeight: 44)
            .background {
                Capsule()
                    .fill(hearth.bgElevated)
                    .overlay { Capsule().strokeBorder(hearth.hairline, lineWidth: 1) }
            }
        }
        .disabled(supported.isEmpty)
        .accessibilityLabel(label)
        .accessibilityValue(title)
    }
}
#endif
