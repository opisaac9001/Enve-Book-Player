#if os(iOS)
import SwiftUI

extension EnvironmentValues {
    @Entry var playerTransitionNamespace: Namespace.ID? = nil
}

enum PlayerMotion {
    static let mantelCoverID = "mantel-player-cover"
}

extension View {
    func mantelPlayerSource() -> some View {
        modifier(MantelPlayerSource())
    }

    func mantelPlayerDestination(in namespace: Namespace.ID) -> some View {
        modifier(MantelPlayerDestination(namespace: namespace))
    }
}

private struct MantelPlayerSource: ViewModifier {
    @Environment(\.playerTransitionNamespace) private var namespace

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *), let namespace {
            content.matchedTransitionSource(id: PlayerMotion.mantelCoverID, in: namespace) { source in
                source.clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
            }
        } else {
            content
        }
    }
}

// The zoom cover keeps the system's interactive pull-down, which can be cancelled mid-drag and never touches playback.
private struct MantelPlayerDestination: ViewModifier {
    let namespace: Namespace.ID

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *), !reduceMotion {
            content.navigationTransition(.zoom(sourceID: PlayerMotion.mantelCoverID, in: namespace))
        } else {
            content
        }
    }
}
#endif
