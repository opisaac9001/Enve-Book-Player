#if os(iOS)
import SwiftUI

struct ReaderRulerOverlay: View {
    let settings: ReaderRulerSettings
    let lineHeight: CGFloat

    var body: some View {
        GeometryReader { geometry in
            let layout = ReaderRulerLayout(
                settings: settings,
                containerHeight: geometry.size.height,
                lineHeight: lineHeight
            )
            switch settings.style {
            case .line:
                Rectangle()
                    .fill(settings.tint.color.opacity(settings.opacity))
                    .frame(height: layout.height)
                    .offset(y: layout.top)
            case .band:
                let shade = Color.black.opacity(settings.opacity * 0.6)
                VStack(spacing: 0) {
                    shade.frame(height: layout.top)
                    (settings.tint == .neutral ? Color.clear : settings.tint.color.opacity(0.18))
                        .frame(height: layout.height)
                    shade
                }
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}
#endif
