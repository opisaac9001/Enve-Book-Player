import Foundation
import Logging
import Pulse
import PulseLogHandler

enum AppLogger {
    nonisolated static let player = makeLogger(label: "player")
    nonisolated static let network = makeLogger(label: "network")
    nonisolated static let sync = makeLogger(label: "sync")
    nonisolated static let library = makeLogger(label: "library")
    nonisolated static let general = makeLogger(label: "general")
    nonisolated static let carplay = makeLogger(label: "carplay")
    nonisolated static let stats = makeLogger(label: "stats")
    nonisolated static let feedback = makeLogger(label: "feedback")

    static func bootstrap() {
        #if DEBUG
        configureNetworkLogger()
        #endif
        LoggingSystem.bootstrap { makeHandler(label: $0, store: .shared) }
    }

    nonisolated static func makeLogger(label: String, store: LoggerStore = .shared) -> Logging.Logger {
        // Startup services can create these loggers before the global logging bootstrap.
        Logging.Logger(label: label) { makeHandler(label: $0, store: store) }
    }

    nonisolated static func makeHandler(label: String, store: LoggerStore) -> PrivacyRedactingLogHandler {
        let persistent = PersistentLogHandler(label: label, store: store)
        #if DEBUG
        return PrivacyRedactingLogHandler(MultiplexLogHandler([
            StreamLogHandler.standardOutput(label: label),
            persistent,
        ]))
        #else
        return PrivacyRedactingLogHandler(persistent)
        #endif
    }

    private static func configureNetworkLogger() {
        NetworkLogger.shared = NetworkLogger { config in
            config.sensitiveHeaders = [
                "Authorization",
                "X-Plex-Token",
                "x-refresh-token",
                "x-goog-api-key",
                "X-Emby-Token",
                "X-MediaBrowser-Token",
            ]
            config.sensitiveQueryItems = [
                "token",
                "X-Plex-Token",
                "api_key",
                "apikey",
                "ApiKey",
            ]
            config.sensitiveDataFields = [
                "accessToken",
                "token",
                "refreshToken",
                "password",
                "email",
                "username",
                "secret",
            ]
            config.willHandleEvent = { $0.redacted }
        }
    }
}

extension LoggerStore.Event {
    nonisolated var redacted: Self {
        switch self {
        case .messageStored, .networkTaskProgressUpdated:
            return self
        case .networkTaskCreated(let event):
            var event = event
            event.originalRequest = event.originalRequest.redacted
            event.currentRequest = event.currentRequest?.redacted
            return .networkTaskCreated(event)
        case .networkTaskCompleted(let event):
            var event = event
            event.originalRequest = event.originalRequest.redacted
            event.currentRequest = event.currentRequest?.redacted
            return .networkTaskCompleted(event)
        }
    }
}

extension NetworkLogger.Request {
    nonisolated var redacted: Self {
        var copy = self
        copy.url = url?.redacted
        return copy
    }
}

extension URL {
    nonisolated var redacted: Self {
        var components = URLComponents(url: self, resolvingAgainstBaseURL: false)
        components?.host = "server.redacted"
        components?.port = nil
        components?.user = nil
        components?.password = nil
        components?.query = nil
        components?.fragment = nil
        return components?.url ?? self
    }
}
