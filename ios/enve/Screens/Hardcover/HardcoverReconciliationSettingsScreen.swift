#if os(iOS)
import SwiftUI

struct HardcoverReconciliationSettingsScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    @State private var coordinator = HardcoverReconciliationCoordinator.shared
    @State private var automaticConfirmShown = false

    private var settings: HardcoverReconciliationSettings { coordinator.state.settings }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                HardcoverScreenHeader(overline: "Compare libraries", title: "Sync rules",
                    line: "Choose what is compared and which side wins. Outgoing reading progress keeps syncing on its own.")
                ForEach(HardcoverReconciliationField.allCases) { field in
                    fieldCard(field).padding(.horizontal, 24)
                }
                automaticCard.padding(.horizontal, 24)
            }
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
        .onAppear { coordinator.activate() }
        .confirmationDialog("Fill missing data automatically?", isPresented: $automaticConfirmShown, titleVisibility: .visible) {
            Button("Turn On") { coordinator.updateSettings { $0.automatic = true } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("When you open or refresh Hardcover, Enve scans at most every 15 minutes and writes only values that are empty on one side, with approved links and no warnings. This can change your Hardcover account.")
        }
    }

    private func fieldCard(_ field: HardcoverReconciliationField) -> some View {
        HardcoverCard {
            Toggle(isOn: Binding(
                get: { settings.isEnabled(field) },
                set: { enabled in coordinator.updateSettings { $0.setEnabled(enabled, for: field) } }
            )) {
                Text("Compare \(field.title.lowercased())")
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
            }
            .tint(hearth.ember)
            if settings.isEnabled(field) {
                Picker("When they differ", selection: Binding(
                    get: { settings.policy(field) },
                    set: { policy in coordinator.updateSettings { $0.setPolicy(policy, for: field) } }
                )) {
                    ForEach(HardcoverReconciliationPolicy.allCases) { Text($0.title).tag($0) }
                }
                .font(.hearthUI(13))
                .tint(hearth.ember)
            }
        }
        .disabled(coordinator.phase != .idle)
    }

    private var automaticCard: some View {
        HardcoverCard {
            Toggle("Scan when Hardcover opens", isOn: Binding(
                get: { settings.automaticScan },
                set: { enabled in
                    coordinator.updateSettings {
                        $0.automaticScan = enabled
                        if !enabled { $0.automatic = false }
                    }
                }
            ))
            .font(.hearthUI(15, weight: .medium))
            .tint(hearth.ember)
            Text("Scans at most every 15 minutes while opening or refreshing Hardcover. Scanning alone never writes to either library.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            Toggle(isOn: Binding(
                get: { settings.automatic },
                set: { enabled in
                    if enabled { automaticConfirmShown = true } else { coordinator.updateSettings { $0.automatic = false } }
                }
            )) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Fill missing data automatically")
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Text("Off by default. Everything else always waits for your confirmation.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
            }
            .tint(hearth.ember)
            .disabled(!settings.automaticScan)
        }
    }
}
#endif
