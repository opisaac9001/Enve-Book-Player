import SwiftUI

struct HearthTabStack<Content: View>: View {
    let isActive: Bool
    let resetToken: UUID?
    @ViewBuilder let content: () -> Content
    @State private var hasMounted = false

    var body: some View {
        // Defer navigation construction to a child body so keyboard updates have enough stack space.
        if isActive || hasMounted {
            NavigationStack {
                content()
                    .clearsNavigationContainerBackground()
                    .accessibilityHidden(!isActive)
            }
            .id(resetToken)
            .opacity(isActive ? 1 : 0)
            .allowsHitTesting(isActive)
            .accessibilityHidden(!isActive)
            .onAppear { hasMounted = true }
        }
    }
}
