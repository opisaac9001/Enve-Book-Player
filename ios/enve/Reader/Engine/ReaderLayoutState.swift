#if os(iOS)
@preconcurrency import ReadiumNavigator
import UIKit

struct ReaderLayoutState: Equatable {
    let preferences: EPUBPreferences
    let script: ReaderReadingFocusScript.Configuration
    let minimumSize: Double
    let bionic: Bool
    let chapterSpread: Bool
    let top: Double
    let bottom: Double

    init(_ appearance: ClassicReaderAppearance, preferences: EPUBPreferences) {
        self.preferences = preferences
        script = ReaderReadingFocusScript.configuration(for: appearance)
        minimumSize = appearance.minimumFontSize
        bionic = appearance.bionicReading
        chapterSpread = appearance.startChaptersOnSpread
        top = appearance.topMargins
        bottom = appearance.bottomMargins
    }
}

@MainActor
final class ReaderReflowCover {
    private weak var page: UIView?
    private var timeout: Task<Void, Never>?

    func cover(_ view: UIView, showPage: Bool, untilRestored: Bool = false, recover: @escaping () -> Void) {
        if showPage, page == nil, view.window != nil, let snapshot = view.snapshotView(afterScreenUpdates: false) {
            snapshot.isUserInteractionEnabled = false
            snapshot.accessibilityElementsHidden = true
            snapshot.frame = view.bounds
            snapshot.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            view.addSubview(snapshot)
            page = snapshot
            if !untilRestored {
                Task { [weak snapshot] in
                    try? await Task.sleep(for: .milliseconds(180))
                    snapshot?.removeFromSuperview()
                }
            }
        }
        timeout?.cancel()
        timeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(2))
            guard let self, !Task.isCancelled else { return }
            uncover()
            recover()
        }
    }

    func uncover() {
        timeout?.cancel()
        timeout = nil
        page?.removeFromSuperview()
        page = nil
    }
}
#endif
