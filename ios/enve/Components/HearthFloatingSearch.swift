#if os(iOS)
import SwiftUI

struct HearthSearchActiveKey: PreferenceKey {
    static let defaultValue = false

    static func reduce(value: inout Bool, nextValue: () -> Bool) {
        value = value || nextValue()
    }
}

extension View {
    func hearthSearch(
        text: Binding<String>, prompt: String, aboveMantel: Bool = true,
        enabled: Bool = true, fieldID: String? = nil, initiallyExpanded: Bool = false, onSubmit: (() -> Void)? = nil
    ) -> some View {
        safeAreaInset(edge: .bottom, spacing: 0) {
            if enabled {
                HearthSearchControl(
                    text: text, prompt: prompt, aboveMantel: aboveMantel, fieldID: fieldID,
                    onSubmit: onSubmit, expanded: initiallyExpanded
                )
            }
        }
    }
}

struct HearthSearchControl: View {
    @Environment(\.mantelInset) private var mantelInset
    @Binding var text: String
    let prompt: String
    var aboveMantel = false
    var fieldID: String?
    var onSubmit: (() -> Void)?
    @State var expanded = false
    @FocusState private var focused: Bool

    var body: some View {
        HearthFloatingSearch(
            text: $text, expanded: $expanded, focused: $focused,
            restInset: aboveMantel ? mantelInset : 12, prompt: prompt,
            label: prompt, fieldID: fieldID, onSubmit: onSubmit
        )
    }
}

struct HearthFloatingSearch: View {
    @Binding var text: String
    @Binding var expanded: Bool
    var focused: FocusState<Bool>.Binding

    let restInset: CGFloat
    var prompt = "Find a story…"
    var label = "Search the library"
    var focusOnPresentation = true
    var fieldID: String?
    var onSubmit: (() -> Void)?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 0) {
            if expanded {
                field
            } else {
                Spacer(minLength: 0)
                glass
            }
        }
        // Keep the open field reachable from the trailing edge on wide canvases instead of spanning them.
        .frame(maxWidth: 680)
        .frame(maxWidth: .infinity, alignment: .trailing)
        .padding(.horizontal, 20)
        .padding(.bottom, expanded ? 8 : max(0, restInset))
        .preference(key: HearthSearchActiveKey.self, value: expanded)
        .animation(reduceMotion ? nil : .spring(response: 0.34, dampingFraction: 0.86), value: expanded)
    }

    private var glass: some View {
        Button {
            expanded = true
        } label: {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 19 * Hearth.visionFactor, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .frame(width: 54, height: 54)
                .background {
                    HearthChromeBackground(
                        shape: .circle,
                        fill: hearth.bgElevated,
                        stroke: hearth.hairline,
                        tint: hearth.ember
                    )
                }
                .shadow(color: .black.opacity(hearth.isInk ? 0.55 : 0.18), radius: 12, y: 4)
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(label)
        .accessibilityShowsLargeContentViewer()
        .transition(.scale.combined(with: .opacity))
    }

    private var field: some View {
        HStack(spacing: 11) {
            Image(systemName: "magnifyingglass")
                .font(.hearthUI(16, weight: .medium))
                .foregroundStyle(hearth.textTertiary)
            ZStack(alignment: .leading) {
                if text.isEmpty {
                    Text(prompt)
                        .font(.hearthDisplay(19, weight: .regular))
                        .italic()
                        .foregroundStyle(hearth.textTertiary)
                }
                TextField("", text: $text)
                    .font(.hearthDisplay(19, weight: .regular))
                    .foregroundStyle(hearth.text)
                    .focused(focused)
                    .submitLabel(.search)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .accessibilityLabel(prompt)
                    .accessibilityIdentifier(fieldID ?? prompt)
                    .onSubmit {
                        focused.wrappedValue = false
                        onSubmit?()
                    }
            }
            if !text.isEmpty {
                Button {
                    text = ""
                    focused.wrappedValue = true
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(hearth.textSecondary)
                        .frame(width: 44, height: 44)
                }
                .accessibilityLabel("Clear search")
            }
            Button {
                text = ""
                focused.wrappedValue = false
                expanded = false
            } label: {
                Image(systemName: "xmark")
                    .font(.hearthUI(17))
                    .foregroundStyle(hearth.textTertiary)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Close search")
        }
        .padding(.leading, 16)
        .padding(.trailing, 4)
        .padding(.vertical, 3)
        .background {
            HearthChromeBackground(
                shape: .capsule,
                fill: hearth.bgElevated,
                stroke: hearth.hairline,
                tint: hearth.bgElevated
            )
            .contentShape(Capsule())
        }
        .shadow(color: .black.opacity(hearth.isInk ? 0.55 : 0.18), radius: 14, y: 4)
        .transition(.move(edge: .trailing).combined(with: .opacity))
        .task {
            guard focusOnPresentation else { return }
            await Task.yield()
            if !Task.isCancelled { focused.wrappedValue = true }
        }
    }
}
#endif
