import SwiftUI

enum LibraryShelfAnchor {
    nonisolated static let coordinateSpace = "library-shelf"

    /// The `scrollTo` anchor that puts a tile back at `frame` inside the viewport; nil unless the tile was fully visible.
    static func restoringAnchor(frame: CGRect, viewportHeight: CGFloat) -> UnitPoint? {
        let travel = viewportHeight - frame.height
        guard travel > 0, frame.minY >= 0, frame.maxY <= viewportHeight else { return nil }
        return UnitPoint(x: 0.5, y: frame.minY / travel)
    }
}

struct LibraryShelfOrder: Equatable {
    let leading: [String]
    let anchorIndex: Int?
}

@MainActor
@Observable
final class LibraryShelfContinuity {
    struct Target: Equatable {
        let id: String
        let anchor: UnitPoint
    }

    private(set) var openedID: String?
    var playingID: String?
    @ObservationIgnored var viewportHeight: CGFloat = 0
    @ObservationIgnored private var anchorFrame: (id: String, frame: CGRect)?

    var anchorID: String? { openedID ?? playingID }

    func open(_ id: String) {
        openedID = id
    }

    func record(_ frame: CGRect, for id: String) {
        anchorFrame = (id, frame)
    }

    func restoringTarget() -> Target? {
        guard let id = anchorID, let anchorFrame, anchorFrame.id == id,
            let anchor = LibraryShelfAnchor.restoringAnchor(frame: anchorFrame.frame, viewportHeight: viewportHeight)
        else { return nil }
        return Target(id: id, anchor: anchor)
    }
}

extension EnvironmentValues {
    @Entry var libraryShelfContinuity: LibraryShelfContinuity? = nil
}

extension View {
    func libraryShelfAnchor(_ id: String) -> some View {
        modifier(LibraryShelfAnchorReporter(id: id))
    }
}

extension AnyTransition {
    static func calmRise(reduceMotion: Bool) -> AnyTransition {
        reduceMotion ? .opacity : .offset(y: 10).combined(with: .opacity)
    }
}

private struct LibraryShelfAnchorReporter: ViewModifier {
    let id: String

    @Environment(\.libraryShelfContinuity) private var continuity

    func body(content: Content) -> some View {
        // A background reporter keeps the tile's own identity stable when the anchor changes.
        content.background {
            if let continuity, continuity.anchorID == id {
                Color.clear.onGeometryChange(for: CGRect.self) {
                    $0.frame(in: .named(LibraryShelfAnchor.coordinateSpace))
                } action: { frame in
                    continuity.record(frame, for: id)
                }
            }
        }
    }
}
