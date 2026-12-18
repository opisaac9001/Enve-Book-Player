import SwiftUI

struct SettingsScaffold<Content: View>: View {
    let overline: String
    let title: String
    var subtitle: String? = nil
    @ViewBuilder var content: Content

    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                HStack(alignment: .top, spacing: 14) {
                    SettingsBackButton()
                    VStack(alignment: .leading, spacing: 6) {
                        Overline(overline)
                        Text(title)
                            .font(.hearthScreenTitle)
                            .foregroundStyle(hearth.text)
                        if let subtitle {
                            Text(subtitle)
                                .font(.hearthBody)
                                .foregroundStyle(hearth.textSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    Spacer(minLength: 0)
                }
                content
            }
            .padding(.horizontal, 24)
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
    }
}

// Isolate dismiss from the navigation tree to avoid an iOS 17 update loop.
struct SettingsBackButton: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        GlyphButton(systemImage: "chevron.left", size: 40, glyphSize: 15, label: "Back") { dismiss() }
    }
}

struct SettingsLinkRow: View {
    let title: String
    var subtitle: String? = nil
    var detail: String? = nil
    var systemImage: String? = nil

    @Environment(\.hearth) private var hearth

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let largeText = dynamicTypeSize.isAccessibilitySize
        HStack(spacing: 10) {
            if let systemImage, !largeText {
                Image(systemName: systemImage)
                    .font(.system(size: 15 * Hearth.visionFactor, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .frame(width: 34, height: 34)
                    .background(Circle().fill(hearth.emberSoft).hearthOutlined(Circle()))
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.hearthBody.weight(.medium))
                    .foregroundStyle(hearth.text)
                    .accessibilityHidden(true)
                if let subtitle {
                    Text(subtitle)
                        .font(.hearthCaption.weight(.medium))
                        .foregroundStyle(hearth.text)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityHidden(true)
                }
                if largeText, let detail {
                    Text(detail)
                        .font(.hearthCaption.weight(.medium))
                        .foregroundStyle(hearth.textSecondary)
                }
            }
            .fixedSize(horizontal: false, vertical: true)
            .layoutPriority(1)
            .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
            if let detail, !largeText {
                Text(detail)
                    .font(.hearthCaption.weight(.medium))
                    .lineLimit(1)
                    .layoutPriority(2)
                    .minimumScaleFactor(0.85)
                    .foregroundStyle(hearth.text)
                    .accessibilityHidden(true)
            }
            Image(systemName: "chevron.right")
                .font(.hearthUI(12, weight: .semibold))
                .foregroundStyle(hearth.textTertiary)
        }
        .frame(minHeight: 44)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title)
        .accessibilityValue(accessibilityValue)
    }

    private var accessibilityValue: String {
        [subtitle, detail].compactMap { $0 }.joined(separator: ". ")
    }
}

struct SettingsChoiceRow: View {
    let title: String
    var caption: String? = nil
    var systemImage: String? = nil
    let isSelected: Bool
    let action: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                if let systemImage {
                    Image(systemName: systemImage)
                        .font(.system(size: 13 * Hearth.visionFactor, weight: .medium))
                        .foregroundStyle(isSelected ? hearth.ember : hearth.textSecondary)
                        .frame(width: 30, height: 30)
                        .background(Circle().fill(isSelected ? hearth.emberSoft : hearth.bgElevated).hearthOutlined(Circle()))
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                    if let caption {
                        Text(caption)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textTertiary)
                    }
                }
                Spacer()
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isSelected ? hearth.ember : hearth.textTertiary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
    }
}

struct SettingsMenuRow<Choices: View>: View {
    let title: String
    let value: String
    @ViewBuilder var choices: Choices

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack {
            Text(title)
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
            Spacer()
            Menu {
                choices
            } label: {
                HStack(spacing: 5) {
                    Text(value)
                        .font(.hearthUI(15, weight: .medium))
                    Image(systemName: "chevron.up.chevron.down")
                        .font(.hearthUI(10, weight: .semibold))
                }
                .foregroundStyle(hearth.ember)
            }
        }
    }
}

struct SettingsParentGate<Content: View>: View {
    private let content: () -> Content

    @Environment(ProfileSwitchCoordinator.self) private var profiles
    @Environment(\.hearth) private var hearth
    @State private var pin = ""
    @State private var failed = false

    init(@ViewBuilder content: @escaping () -> Content) {
        self.content = content
    }

    var body: some View {
        if profiles.isParentAuthorizationRequired && !profiles.isParentAuthorized {
            SettingsScaffold(
                overline: "Adult controls",
                title: "Ask an adult",
                subtitle: "Enter the adult PIN to manage sources, keys, and data on this device."
            ) {
                SourcesCard {
                    SourcesField(label: "Adult PIN", text: $pin, secure: true)
                        .keyboardType(.numberPad)
                        .accessibilityIdentifier("settings-parent-pin")
                    EmberButton(title: "Unlock", systemImage: "lock.open") { unlock() }
                        .disabled(pin.isEmpty)
                }
                if failed {
                    Text("That PIN didn't work. Too many incorrect attempts temporarily lock adult controls.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.statusError)
                }
            }
        } else {
            content()
        }
    }

    private func unlock() {
        do {
            try profiles.authorizeParent(pin: pin)
            failed = false
        } catch {
            failed = true
        }
        pin = ""
    }
}

enum SettingsPrefs {
    @discardableResult
    static func mutate(
        in store: LibraryDisplayPreferencesStore = .shared,
        _ change: (inout UserPreferences) -> Void
    ) -> UserPreferences {
        var prefs = store.loadPreferences()
        change(&prefs)
        store.savePreferences(prefs)
        return prefs
    }
}
