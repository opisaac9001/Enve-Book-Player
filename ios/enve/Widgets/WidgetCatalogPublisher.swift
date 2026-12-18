#if os(iOS)
import Foundation
import WidgetKit

@MainActor
final class WidgetCatalogPublisher {
    private var task: Task<Void, Never>?
    private var pending = false
    private var nextUpdate = Date.distantPast
    private var readingEnabled: Bool?
    private var revision: Int?

    func refresh(_ session: ProfileSession) {
        guard session.allowsSystemAccess, session.appState.isBootstrapComplete,
              let store = session.bookStore as? SwiftDataBookStore,
              let destination = WidgetCatalog.shared?.url else { return }
        let reading = session.preferences.readingEnabled
        if reading != readingEnabled {
            cancel()
            readingEnabled = reading
            if !reading { try? FileManager.default.removeItem(at: destination) }
        }
        guard revision != BookStoreChangeNotifier.catalogRevision else { return }
        pending = true
        guard task == nil else { return }
        task = Task(priority: .utility) { [weak self, weak session] in
            guard let self, let session else { return }
            defer { if !Task.isCancelled { task = nil } }
            while pending && !Task.isCancelled {
                let delay = nextUpdate.timeIntervalSinceNow
                if delay > 0 { try? await Task.sleep(for: .seconds(delay)) }
                guard !Task.isCancelled, session.allowsSystemAccess else { return }
                pending = false
                revision = BookStoreChangeNotifier.catalogRevision
                let worker = await store.makeBackgroundWorker()
                let temporary = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                defer { try? FileManager.default.removeItem(at: temporary) }
                do {
                    try await worker.writeWidgetCatalog(to: temporary, reading: reading)
                    guard !Task.isCancelled, session.allowsSystemAccess, WidgetBookRouter.permitted(session),
                          session.preferences.readingEnabled == reading else { return }
                    if FileManager.default.fileExists(atPath: destination.path) {
                        _ = try FileManager.default.replaceItemAt(destination, withItemAt: temporary)
                    } else {
                        try FileManager.default.moveItem(at: temporary, to: destination)
                    }
                    WidgetCenter.shared.reloadTimelines(ofKind: WidgetBooks.coverKind)
                    WidgetCenter.shared.reloadTimelines(ofKind: WidgetBooks.shelfKind)
                } catch {
                    if Task.isCancelled { return }
                    revision = nil
                }
                nextUpdate = Date().addingTimeInterval(30)
            }
        }
    }

    func cancel() {
        revision = nil
        task?.cancel()
        task = nil
        pending = false
        nextUpdate = .distantPast
    }
}
#endif
