#if os(iOS)
import SwiftUI

struct StorytellerPositionPrompt: ViewModifier {
    let session: ProfileSession
    let book: Book?
    let keep: () -> Void
    let jump: (StorytellerSyncedPosition) async -> Bool

    @Environment(\.scenePhase) private var scenePhase
    @State private var observer = UUID()
    @State private var jumping = false
    @State private var failed: StorytellerSyncedPosition?

    private var enabled: Bool {
        !session.isRetired && session.serverSyncEnabled && session.progress.syncProgressToServer
    }

    func body(content: Content) -> some View {
        let activeBook = book?.source == .storyteller && enabled ? book : nil
        let key = activeBook.map { StorytellerPositionKey(book: $0) }
        let live = session.playback.storytellerPositions.live
        let offer = key.flatMap { live.offer(for: $0, id: observer) }
        content
            .onChange(of: key, initial: true) { old, new in
                if let old { live.stopObserving(old, id: observer) }
                if let new { live.observe(new, id: observer) }
                failed = nil
            }
            .onDisappear {
                if let key { live.stopObserving(key, id: observer) }
            }
            .task(id: scenePhase == .active ? key : nil) {
                guard scenePhase == .active, let activeBook else { return }
                while !Task.isCancelled && enabled {
                    if session.pendingSync.entries[activeBook.stableId] == nil {
                        await session.playback.storytellerPositions.checkLivePosition(for: activeBook)
                    }
                    do { try await Task.sleep(for: .seconds(15)) } catch { return }
                }
            }
            .alert("Newer Storyteller position", isPresented: Binding(
                get: { offer != nil && !jumping && scenePhase == .active }, set: { _ in }
            ), presenting: offer) { position in
                Button("Continue Here", role: .cancel) {
                    guard enabled, live.resolve(position, id: observer) else { return }
                    keep()
                }
                Button(failed == position ? "Retry Jump" : "Jump") {
                    jumping = true
                    Task {
                        defer { jumping = false }
                        guard enabled, live.offer(for: position.key, id: observer) == position else { return }
                        if await jump(position) {
                            _ = live.resolve(position, id: observer)
                        } else {
                            failed = position
                        }
                    }
                }
            } message: { position in
                if failed == position {
                    Text("Couldn’t open that place. Try again or keep your current position.")
                } else {
                    Text("Another device saved a place at \(position.progression.formatted(.percent.precision(.fractionLength(1)))).")
                }
            }
    }
}
#endif
