import Foundation

extension Notification.Name {

    static let bookStoreDidChange = Notification.Name("bookStoreDidChange")
}

enum BookStoreChangeNotifier {
    private static let coalesceWindow: TimeInterval = 0.5
    nonisolated(unsafe) private static var nextPostAt: Date = .distantPast
    nonisolated(unsafe) private static var pending = false
    nonisolated(unsafe) private static var quietDepth = 0
    nonisolated(unsafe) private static var deferredWhileQuiet = false

    private(set) static var catalogRevision = 0

    static func notify(progressOnly: Bool = false) {
        if !progressOnly { catalogRevision &+= 1 }
        scheduleNotification()
    }

    private static func scheduleNotification() {
        guard quietDepth == 0 else {
            deferredWhileQuiet = true
            return
        }
        guard !pending else { return }
        let now = Date()
        if now >= nextPostAt {
            nextPostAt = now.addingTimeInterval(coalesceWindow)
            postNow()
        } else {
            pending = true
            DispatchQueue.main.asyncAfter(deadline: .now() + nextPostAt.timeIntervalSince(now)) {
                pending = false
                scheduleNotification()
            }
        }
    }

    /// While a reader is presented, library-wide refreshes wait so page turns don't reload the screens underneath it.
    @MainActor
    static func beginQuietPeriod() {
        quietDepth += 1
    }

    @MainActor
    static func endQuietPeriod() {
        guard quietDepth > 0 else { return }
        quietDepth -= 1
        guard quietDepth == 0 else { return }
        nextPostAt = Date().addingTimeInterval(coalesceWindow)
        guard deferredWhileQuiet else { return }
        deferredWhileQuiet = false
        scheduleNotification()
    }

    private static func postNow() {
        if Thread.isMainThread {
            NotificationCenter.default.post(name: .bookStoreDidChange, object: nil)
        } else {
            DispatchQueue.main.async {
                NotificationCenter.default.post(name: .bookStoreDidChange, object: nil)
            }
        }
    }
}
