#if !os(tvOS)
import Foundation
#if os(iOS)
import BackgroundTasks
import Logging
import UserNotifications
#endif

nonisolated struct WebStoryBackgroundPreferences: Codable, Equatable, Sendable {
    var periodicChecks = false
    var notifications = false
}

nonisolated struct WebStoryUpdateNotice: Equatable, Sendable {
    let title: String
    let newChapters: Int
}

nonisolated struct WebStoryBackgroundPreferencesStore: Sendable {
    let url: URL

    init(storage: ProfileStorageLocations) {
        url = storage.applicationSupportDirectory.appendingPathComponent("Enve/WebStoryBackground.json")
    }

    func load() -> WebStoryBackgroundPreferences {
        (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode(WebStoryBackgroundPreferences.self, from: $0) } ?? .init()
    }

    func save(_ preferences: WebStoryBackgroundPreferences) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(preferences).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}

#if os(iOS)
enum WebStoryBackgroundRefresh {
    static let identifier = "com.enve.enve.web-story-updates"
    static let minimumInterval: TimeInterval = 15 * 60

    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: .main) { task in
            MainActor.assumeIsolated { handle(task) }
        }
    }

    static func schedule(for service: WebStoryFollowService) {
        service.refreshArchived()
        guard service.backgroundPreferences.periodicChecks, let next = service.nextAutomaticCheck else {
            cancel()
            return
        }
        let request = BGAppRefreshTaskRequest(identifier: identifier)
        request.earliestBeginDate = max(next, Date().addingTimeInterval(minimumInterval))
        do {
            try BGTaskScheduler.shared.submit(request)
        } catch {
            AppLogger.library.debug("Web story refresh wasn't scheduled: \(error.localizedDescription)")
        }
    }

    static func cancel() {
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: identifier)
    }

    private static func handle(_ task: BGTask) {
        let coordinator = ProfileSwitchCoordinator.shared
        let session = coordinator.activeSession
        guard !coordinator.isLocked, !session.isRetired else {
            task.setTaskCompleted(success: false)
            return
        }
        let service = session.engine.sources.webFollows
        guard service.backgroundPreferences.periodicChecks else {
            task.setTaskCompleted(success: true)
            return
        }
        // BGTask is not Sendable; it is only touched on the main queue it was delivered on.
        nonisolated(unsafe) let refreshTask = task
        let work = Task { @MainActor in
            let notices = await service.checkDueFollows()?.value ?? []
            if service.backgroundPreferences.notifications { await notify(notices) }
            schedule(for: service)
            refreshTask.setTaskCompleted(success: !Task.isCancelled)
        }
        task.expirationHandler = {
            work.cancel()
            Task { @MainActor in service.cancelChecks() }
        }
    }

    private static func notify(_ notices: [WebStoryUpdateNotice]) async {
        guard !notices.isEmpty else { return }
        let center = UNUserNotificationCenter.current()
        guard [.authorized, .provisional, .ephemeral].contains(await center.notificationSettings().authorizationStatus) else { return }
        let content = UNMutableNotificationContent()
        let total = notices.reduce(0) { $0 + $1.newChapters }
        if notices.count == 1 {
            content.title = notices[0].title
            content.body = "\(total) new chapter\(total == 1 ? "" : "s") added."
        } else {
            content.title = "Story updates"
            content.body = "\(total) new chapters across \(notices.count) stories."
        }
        content.threadIdentifier = identifier
        try? await center.add(UNNotificationRequest(identifier: "\(identifier).\(UUID().uuidString)", content: content, trigger: nil))
    }
}
#endif
#endif
