#if os(iOS)
import SwiftUI

struct ReaderEnvironmentControls: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    @State private var showsSheet = false

    private var controller: ReaderEnvironmentController { model.environmentController }

    var body: some View {
        let active = controller.activeEnvironment
        Button { showsSheet = true } label: {
            HStack(spacing: 12) {
                Image(systemName: active?.systemImage ?? "circle.dashed")
                    .font(.hearthUI(17, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Environment")
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Text(statusText(active))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                Image(systemName: "chevron.right")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Reading environment")
        .accessibilityValue(statusText(active))
        .accessibilityHint("Opens environment and automation settings.")
        .accessibilityIdentifier("reader-environment-entry")
        .sheet(isPresented: $showsSheet) {
            ReaderEnvironmentSheet(model: model, controller: controller)
                .presentationDetents([.medium, .large])
        }
    }

    private func statusText(_ active: ReaderEnvironment?) -> String {
        let name = active?.label ?? "None"
        return controller.settings.isAutomated ? "\(name) · Automatic" : name
    }
}

private struct ReaderEnvironmentSheet: View {
    @ObservedObject var model: ClassicReaderModel
    let controller: ReaderEnvironmentController

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .body) private var tileMinimum: CGFloat = 150

    private var settings: ReaderEnvironmentSettings { controller.settings }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                Overline("Environment")
                environmentGrid
                automationSection
                limitations
            }
            .padding(.horizontal, 20)
            .padding(.top, 26)
            .padding(.bottom, 30)
        }
        .scrollIndicators(.hidden)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(hearth.bg)
        .hearthPresentationBackground()
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: controller.activeEnvironment)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: settings)
        .accessibilityIdentifier("reader-environment-sheet")
    }

    private var environmentGrid: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: tileMinimum), spacing: 10)], spacing: 10) {
            tile(nil)
            ForEach(ReaderEnvironment.allCases) { tile($0) }
        }
    }

    private func tile(_ environment: ReaderEnvironment?) -> some View {
        let selected = controller.activeEnvironment == environment
        return Button { controller.select(environment) } label: {
            VStack(alignment: .leading, spacing: 6) {
                Label(environment?.label ?? "None", systemImage: environment?.systemImage ?? "circle.dashed")
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(selected ? hearth.ember : hearth.text)
                Text(environment?.summary ?? "Your own settings, without an environment.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .topLeading)
            .padding(12)
            .background {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .strokeBorder(selected ? hearth.ember : hearth.hairline, lineWidth: selected ? 2 : 1)
                    }
            }
            .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("reader-environment-\(environment?.rawValue ?? "none")")
    }

    private var automationSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Switch automatically")
            Picker("Switch automatically", selection: binding(\.mode)) {
                ForEach(ReaderEnvironmentSettings.Mode.allCases) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("reader-environment-mode")

            if settings.mode != .off {
                environmentPicker(settings.mode == .schedule ? "Day" : "Light appearance", selection: binding(\.dayEnvironment))
                environmentPicker(settings.mode == .schedule ? "Night" : "Dark appearance", selection: binding(\.nightEnvironment))
            }
            if settings.mode == .schedule {
                timePicker("Day starts", minute: binding(\.dayStartMinute))
                timePicker("Night starts", minute: binding(\.nightStartMinute))
            }

            Toggle(isOn: binding(\.followsFocus)) {
                Text("Follow iOS Focus")
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
            }
            .tint(hearth.ember)
            .accessibilityIdentifier("reader-environment-focus")

            caption(focusCaption)
            caption("A manual pick stays until the next automatic change. Turning automation off returns your own settings, keeping anything you adjusted.")
        }
    }

    private var focusCaption: String {
        if controller.isFocusFilterActive {
            return "A Focus filter is choosing the environment now."
        }
        return "Add Enve's Reading Environment filter to a Focus in Settings › Focus to pick a look for it. Without a filter, Enve can't tell which Focus is on."
    }

    private var limitations: some View {
        caption("Times follow this device's clock; sunrise and sunset aren't used because Enve doesn't request your location. Settings apply to this profile; the current environment is kept per book.")
    }

    private func environmentPicker(_ title: String, selection: Binding<ReaderEnvironment?>) -> some View {
        Picker(selection: selection) {
            Text("None").tag(ReaderEnvironment?.none)
            ForEach(ReaderEnvironment.allCases) { Text($0.label).tag(Optional($0)) }
        } label: {
            Text(title)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
        }
        .tint(hearth.ember)
    }

    private func timePicker(_ title: String, minute: Binding<Int>) -> some View {
        DatePicker(
            title,
            selection: Binding(
                get: { Calendar.current.startOfDay(for: .now).addingTimeInterval(TimeInterval(minute.wrappedValue * 60)) },
                set: {
                    let parts = Calendar.current.dateComponents([.hour, .minute], from: $0)
                    minute.wrappedValue = (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
                }
            ),
            displayedComponents: .hourAndMinute
        )
        .font(.hearthUI(15, weight: .medium))
        .foregroundStyle(hearth.text)
        .tint(hearth.ember)
    }

    private func caption(_ text: String) -> some View {
        Text(text)
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func binding<Value>(_ keyPath: WritableKeyPath<ReaderEnvironmentSettings, Value>) -> Binding<Value> {
        Binding(
            get: { controller.settings[keyPath: keyPath] },
            set: { value in
                controller.updateSettings({ $0[keyPath: keyPath] = value }, systemColorScheme: ReaderEnvironmentAutomation.systemColorScheme)
            }
        )
    }
}
#endif
