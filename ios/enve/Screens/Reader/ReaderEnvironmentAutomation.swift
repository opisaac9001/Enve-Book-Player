#if os(iOS)
import SwiftUI
import UIKit

struct ReaderEnvironmentAutomation: ViewModifier {
    let model: ClassicReaderModel

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.scenePhase) private var scenePhase

    private var controller: ReaderEnvironmentController { model.environmentController }

    func body(content: Content) -> some View {
        content
            .onAppear { controller.restoreToolbar() }
            .task(id: controller.settings) { await run() }
            .onChange(of: colorScheme) { evaluate() }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { evaluate() }
            }
    }

    private func run() async {
        evaluate()
        guard controller.settings.isAutomated else { return }
        while !Task.isCancelled {
            // System appearance and Focus filters post no in-process change event, so recheck at least each minute.
            let wait = controller.nextTransition().map { max(1, min($0.timeIntervalSinceNow + 1, 60)) } ?? 60
            try? await Task.sleep(for: .seconds(wait))
            guard !Task.isCancelled else { return }
            evaluate()
        }
    }

    private func evaluate() {
        controller.evaluate(systemColorScheme: Self.systemColorScheme)
    }

    // The reader forces its own scheme for fixed themes, so the view's colorScheme is not the system's.
    static var systemColorScheme: ColorScheme {
        let style = UIApplication.shared.connectedScenes
            .compactMap { ($0 as? UIWindowScene)?.screen.traitCollection.userInterfaceStyle }
            .first ?? .unspecified
        return style == .dark ? .dark : .light
    }
}
#endif
