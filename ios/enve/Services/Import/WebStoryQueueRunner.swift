#if !os(tvOS)
import Foundation
import Network
import Observation

@MainActor
@Observable
final class WebStoryQueueRunner {
    private(set) var queue: WebStoryQueue
    private(set) var isRunning = false
    private(set) var isOnline = true
    private(set) var lastAdd: WebStoryQueue.AddResult?
    var errorMessage: String?

    @ObservationIgnored private lazy var service = WebStoryImportService()
    @ObservationIgnored private let store: WebStoryQueueStore
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var monitor: NWPathMonitor?

    init(store: WebStoryQueueStore) {
        self.store = store
        queue = store.load()
    }

    var canStart: Bool { !isRunning && queue.nextIndex != nil }

    func startMonitoring() {
        guard monitor == nil else { return }
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let online = path.status == .satisfied
            Task { @MainActor [weak self] in self?.pathChanged(online: online) }
        }
        monitor.start(queue: DispatchQueue(label: "com.enve.web-story-queue.network"))
        self.monitor = monitor
    }

    func add(_ text: String, savedKeys: Set<String>) {
        lastAdd = queue.add(text, savedKeys: savedKeys)
        persist()
    }

    func start(using engine: EnveEngine) {
        guard canStart else { return }
        guard isOnline else {
            errorMessage = Self.offlineMessage
            return
        }
        errorMessage = nil
        isRunning = true
        task = Task { await run(using: engine) }
    }

    func pause() {
        task?.cancel()
        service.cancel()
    }

    func retryFailed() {
        queue.retryFailed()
        persist()
    }

    func remove(_ id: UUID) {
        queue.remove(id)
        persist()
    }

    func clearFinished() {
        queue.clearFinished()
        persist()
    }

    private func run(using engine: EnveEngine) async {
        defer {
            isRunning = false
            task = nil
        }
        while let index = queue.nextIndex, !Task.isCancelled {
            let item = queue.items[index]
            queue.markImporting(item.id)
            persist()
            do {
                let title = try await importItem(item.url, using: engine)
                queue.markFinished(item.id, title: title)
            } catch where Task.isCancelled || SourcesWebImportModel.isCancellation(error) {
                queue.markPending(item.id)
                persist()
                return
            } catch where Self.isOffline(error) {
                queue.markPending(item.id)
                errorMessage = Self.offlineMessage
                persist()
                return
            } catch {
                queue.markFailed(item.id, message: error.localizedDescription)
            }
            persist()
            if queue.nextIndex != nil {
                try? await Task.sleep(for: WebStoryImportService.chapterDelay)
            }
        }
    }

    private func importItem(_ url: URL, using engine: EnveEngine) async throws -> String {
        let preview = try await service.preview(url: url)
        let staging = try await service.stage(preview: preview, chapters: 0..<preview.chapters.count)
        defer { staging.remove() }
        try Task.checkCancellation()
        let books = try await engine.sources.importFiles(urls: [staging.url], mode: .groupByFolder)
        guard !books.isEmpty else { throw WebStoryImportError.unreadablePage }
        return preview.title
    }

    private func pathChanged(online: Bool) {
        isOnline = online
        if !online, isRunning {
            pause()
            errorMessage = Self.offlineMessage
        } else if online, errorMessage == Self.offlineMessage {
            errorMessage = nil
        }
    }

    private func persist() {
        do {
            try store.save(queue)
        } catch {
            errorMessage = "Enve couldn’t save the import list."
        }
    }

    func cancelAll() {
        if isRunning { pause() }
        monitor?.cancel()
        monitor = nil
    }

    static let offlineMessage = "You’re offline. The list is saved; resume when you’re connected."

    static func isOffline(_ error: Error) -> Bool {
        guard let error = error as? URLError else { return false }
        return [.notConnectedToInternet, .networkConnectionLost, .dataNotAllowed, .internationalRoamingOff].contains(error.code)
    }
}
#endif
