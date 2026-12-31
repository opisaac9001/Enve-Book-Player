#if os(iOS)
import SwiftUI

struct QuietDisplaySettingsCard: View {
    private let store: QuietDisplayStore
    @State private var preferences: QuietDisplayPreferences
    @State private var passageText: String

    @Environment(\.hearth) private var hearth

    init(session: ProfileSession) {
        let store = QuietDisplayStore(defaults: session.defaults)
        let preferences = store.load()
        self.store = store
        _preferences = State(initialValue: preferences)
        _passageText = State(initialValue: preferences.idlePassage?.text ?? "")
    }

    var body: some View {
        SourcesCard {
            Overline("Quiet display")
            caption(
                "A still, high-contrast page with Resume, shelves, a calendar and manual sync. Open it from the Library's More menu."
            )

            SourcesToggleRow(
                title: "Show recent highlights",
                subtitle: "Adds passages you marked on this device.",
                isOn: Binding(
                    get: { preferences.showsHighlights },
                    set: { enabled in update { $0.showsHighlights = enabled } }
                )
            )

            Divider().overlay(hearth.hairline)

            SourcesToggleRow(
                title: "Idle screen",
                subtitle: "After a pause on the quiet display, show cover art, a calendar or a passage.",
                isOn: Binding(
                    get: { preferences.idleContent != nil },
                    set: { enabled in update { $0.idleContent = enabled ? .calendar : nil } }
                )
            )
            .accessibilityIdentifier("quiet-display-idle-toggle")

            if let content = preferences.idleContent {
                SettingsMenuRow(title: "Shows", value: content.title) {
                    ForEach(QuietIdleContent.allCases) { choice in
                        Button(choice.title) { update { $0.idleContent = choice } }
                    }
                }
                SettingsMenuRow(title: "Appears after", value: preferences.idleDelay.title) {
                    ForEach(QuietIdleDelay.allCases) { delay in
                        Button(delay.title) { update { $0.idleDelay = delay } }
                    }
                }
                if content == .passage {
                    passageField
                }
                caption(
                    "Enve never keeps the screen awake for this, so your device locks on its usual schedule. The idle screen closes when you leave the app, lock the device or switch profiles, and idle time is not counted as reading."
                )
            }
        }
    }

    private var passageField: some View {
        VStack(alignment: .leading, spacing: 7) {
            Overline("Passage")
            TextField("Type a passage, or pick a highlight on the quiet display", text: $passageText, axis: .vertical)
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
                .lineLimit(2...8)
                .padding(.horizontal, 14)
                .padding(.vertical, 11)
                .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(hearth.bg))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(hearth.hairline, lineWidth: 1))
                .accessibilityLabel("Idle screen passage")
                .onChange(of: passageText) { _, text in
                    guard text.trimmingCharacters(in: .whitespacesAndNewlines) != preferences.idlePassage?.text else { return }
                    // Typed text replaces a picked highlight, so the book it was attributed to no longer applies.
                    update { $0.idlePassage = QuietIdlePassage(text: text) }
                }
            if preferences.idlePassage == nil {
                caption("Until a passage is chosen, the idle screen shows the calendar.")
            }
        }
    }

    private func caption(_ text: String) -> some View {
        Text(text)
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func update(_ change: (inout QuietDisplayPreferences) -> Void) {
        preferences = store.update(change)
    }
}
#endif
