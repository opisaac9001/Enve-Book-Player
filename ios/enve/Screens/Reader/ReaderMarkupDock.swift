#if os(iOS)
import SwiftUI

struct ReaderMarkupDock: View {
    let isPenArmed: Bool
    let canUndo: Bool
    let canRedo: Bool
    let onTogglePen: () -> Void
    let onUndo: () -> Void
    let onRedo: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var profileSession
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private static let target: CGFloat = 44

    var body: some View {
        HStack(spacing: 2) {
            Button {
                onTogglePen()
                PlatformHaptics.selection()
            } label: {
                Image(systemName: "highlighter")
                    .font(.hearthUI(16, weight: .medium))
                    .foregroundStyle(isPenArmed ? penColor : hearth.text)
                    .frame(width: Self.target, height: Self.target)
                    .background {
                        if isPenArmed { Circle().fill(hearth.text.opacity(0.08)).padding(4) }
                    }
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("Highlighter")
            .accessibilityValue(isPenArmed ? "On" : "Off")
            .accessibilityHint("When on, selecting text marks it with your last color and style")
            .accessibilityAddTraits(isPenArmed ? .isSelected : [])

            if canUndo || canRedo {
                glyph("arrow.uturn.backward", label: "Undo mark", enabled: canUndo) {
                    onUndo()
                    AccessibilityNotification.Announcement("Mark undone").post()
                }
                glyph("arrow.uturn.forward", label: "Redo mark", enabled: canRedo) {
                    onRedo()
                    AccessibilityNotification.Announcement("Mark redone").post()
                }
            }
        }
        .buttonStyle(PressableStyle())
        .padding(.horizontal, 6)
        .background {
            HearthChromeBackground(
                shape: .capsule,
                fill: hearth.bgElevated,
                stroke: hearth.hairline,
                tint: hearth.bgElevated,
                shadow: true
            )
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.2), value: canUndo || canRedo)
        .animation(reduceMotion ? nil : .snappy(duration: 0.2), value: isPenArmed)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Markup")
    }

    private var penColor: Color {
        let hex = profileSession.map { ReaderMarkupPreferences(defaults: $0.defaults).tool.colorHex } ?? ReaderMarkupTool.standard.colorHex
        return Color(legacyHexString: hex) ?? hearth.ember
    }

    private func glyph(_ systemImage: String, label: String, enabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(enabled ? hearth.text : hearth.textSecondary.opacity(0.5))
                .frame(width: Self.target, height: Self.target)
                .contentShape(Rectangle())
        }
        .disabled(!enabled)
        .accessibilityLabel(label)
    }
}
#endif
