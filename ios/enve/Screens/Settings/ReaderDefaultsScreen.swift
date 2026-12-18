#if os(iOS)
import SwiftUI

struct ReaderDefaultsScreen: View {
    @Environment(\.profileSession) private var profileSession
    @State private var appearance = ClassicReaderAppearance()

    private var defaults: UserDefaults { profileSession?.defaults ?? .standard }

    var body: some View {
        SettingsScaffold(
            overline: "Reading", title: "Reader defaults",
            subtitle: "Applies to this profile. Books with their own settings keep them."
        ) {
            SourcesCard {
                SourcesToggleRow(title: "Follow system appearance", isOn: Binding(
                    get: { appearance.themeMode == .automatic },
                    set: { preference(\.themeMode).wrappedValue = $0 ? .automatic : .fixed }
                ))
                if appearance.themeMode == .automatic {
                    themeMenu("Light mode", \.lightTheme, \.studio.lightCustomTheme)
                    themeMenu("Dark mode", \.darkTheme, \.studio.darkCustomTheme)
                } else {
                    themeMenu("Theme", \.theme, \.studio.customTheme)
                }
            }
            SourcesCard {
                Stepper("Text size · \(Int((appearance.fontSize * 100).rounded()))%",
                        value: preference(\.fontSize), in: 0.5...3, step: 0.05)
                Stepper("Line spacing · \(appearance.lineHeight, specifier: "%.2f")",
                        value: preference(\.lineHeight), in: 1.1...2, step: 0.05)
                let minimum = appearance.minimumFontSize
                Stepper("Minimum size · \(minimum > 0 ? "\(Int(minimum)) pt" : "Off")") {
                    preference(\.minimumFontSize).wrappedValue = min(24, max(8, minimum + 1))
                } onDecrement: {
                    preference(\.minimumFontSize).wrappedValue = minimum <= 8 ? 0 : minimum - 1
                }
                SourcesToggleRow(title: "Bionic reading", isOn: preference(\.bionicReading))
            }
        }
        .onAppear { appearance = ClassicReaderAppearance.load(defaults: defaults) }
    }

    private func themeMenu(
        _ title: String, _ key: WritableKeyPath<ClassicReaderAppearance, ReaderThemeOption>,
        _ custom: WritableKeyPath<ClassicReaderAppearance, ReaderStudioTheme?>
    ) -> some View {
        let theme = appearance[keyPath: key]
        let label = theme == .eink ? theme.label : appearance[keyPath: custom]?.name ?? theme.label
        return SettingsMenuRow(title: title, value: label) {
            ForEach(ReaderThemeOption.allCases) { option in
                Button(option.label) {
                    update {
                        $0[keyPath: key] = option
                        $0[keyPath: custom] = nil
                    }
                }
            }
        }
    }

    private func preference<Value>(_ key: WritableKeyPath<ClassicReaderAppearance, Value>) -> Binding<Value> {
        Binding(
            get: { appearance[keyPath: key] },
            set: { value in update { $0[keyPath: key] = value } }
        )
    }

    private func update(_ edit: (inout ClassicReaderAppearance) -> Void) {
        var stored = ClassicReaderAppearance.load(defaults: defaults)
        edit(&stored)
        stored.persist(defaults: defaults)
        appearance = stored
    }
}
#endif
