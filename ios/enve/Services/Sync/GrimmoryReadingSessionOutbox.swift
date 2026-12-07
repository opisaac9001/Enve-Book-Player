import Foundation
import Logging

@MainActor
protocol GrimmoryReadingSessionEndpoint: AnyObject {
    var acceptsReadingSessions: Bool { get }
    var readingSessionServerKey: String { get }
    func readingSessionAccount() async throws -> (id: String, username: String)
    func uploadEbookReadingSession(_ session: GrimmoryEbookReadingSession) async throws
    func containsEbookReadingSession(_ session: GrimmoryEbookReadingSession) async throws -> Bool
}

struct GrimmoryReadingSessionEvent: Codable, Equatable, Identifiable, Sendable {
    let id: UUID
    let connectionId: UUID
    let serverKey: String
    let accountID: String?
    let username: String?
    let bookStableId: String
    let session: GrimmoryEbookReadingSession
    var attempts = 0
    var nextAttemptAt = Date.distantPast
    /// Set when a previous send may have reached the server without a response.
    var deliveryUncertain = false

    init(
        connectionId: UUID, serverKey: String, accountID: String?, username: String?,
        bookStableId: String, session: GrimmoryEbookReadingSession
    ) {
        id = UUID()
        self.connectionId = connectionId
        self.serverKey = serverKey
        self.accountID = accountID?.isEmpty == false ? accountID : nil
        let trimmed = username?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.username = trimmed?.isEmpty == false ? trimmed : nil
        self.bookStableId = bookStableId
        self.session = session
    }

    var retryDelay: TimeInterval {
        min(pow(2, Double(attempts)) * 30, 6 * 3_600)
    }
}

@MainActor
final class GrimmoryReadingSessionOutbox {
    enum EndpointResolution {
        case available(any GrimmoryReadingSessionEndpoint)
        /// The connection exists but its provider isn't ready; keep the event without counting an attempt.
        case unavailable
        case removed
    }

    enum FailureDisposition: Equatable {
        case discard
        /// The server can't be reached or needs sign-in; wait for the next foreground, reconnect, or launch without backoff.
        case deferred
        case retry(deliveryUncertain: Bool)
    }

    private let fileURL: URL
    private let resolveEndpoint: (UUID) -> EndpointResolution
    private let isEnabled: () -> Bool
    private let now: () -> Date
    private(set) var events: [GrimmoryReadingSessionEvent]
    private var drainTask: Task<Void, Never>?
    private var needsAnotherPass = false
    private var isRetired = false

    init(
        fileURL: URL,
        resolveEndpoint: @escaping (UUID) -> EndpointResolution,
        isEnabled: @escaping () -> Bool,
        now: @escaping () -> Date = Date.init
    ) {
        self.fileURL = fileURL
        self.resolveEndpoint = resolveEndpoint
        self.isEnabled = isEnabled
        self.now = now
        events = (try? Data(contentsOf: fileURL))
            .flatMap { try? JSONDecoder().decode([GrimmoryReadingSessionEvent].self, from: $0) } ?? []
    }

    func enqueue(_ event: GrimmoryReadingSessionEvent) {
        guard !isRetired, isEnabled(), event.accountID != nil || event.username != nil else { return }
        events.append(event)
        persist()
    }

    func flush() async {
        guard !isRetired else { return }
        if let drainTask {
            needsAnotherPass = true
            await drainTask.value
            return
        }
        // Cleared inside the task so a flush arriving after the last pass starts a new drain instead of joining a finished one.
        let task = Task {
            await drain()
            drainTask = nil
        }
        drainTask = task
        await task.value
    }

    func retire() async {
        isRetired = true
        drainTask?.cancel()
        await drainTask?.value
    }

    private func drain() async {
        repeat {
            needsAnotherPass = false
            await deliverReadyEvents()
        } while needsAnotherPass && !isRetired && !Task.isCancelled
    }

    private func deliverReadyEvents() async {
        let ready = events
            .filter { $0.nextAttemptAt <= now() }
            .sorted { $0.session.startTime < $1.session.startTime }
        var verifiedAccounts: [UUID: (id: String, username: String)] = [:]
        var deferredConnections: Set<UUID> = []

        for event in ready {
            guard !isRetired, !Task.isCancelled, isEnabled() else { return }
            guard events.contains(where: { $0.id == event.id }),
                !deferredConnections.contains(event.connectionId)
            else { continue }

            let endpoint: any GrimmoryReadingSessionEndpoint
            switch resolveEndpoint(event.connectionId) {
            case .removed:
                remove(event, reason: "source removed")
                continue
            case .unavailable:
                deferredConnections.insert(event.connectionId)
                continue
            case .available(let resolved):
                endpoint = resolved
            }
            // A legacy or Komga-compatible tier can upgrade later, so wait instead of discarding.
            guard endpoint.acceptsReadingSessions else {
                deferredConnections.insert(event.connectionId)
                continue
            }

            guard endpoint.readingSessionServerKey == event.serverKey else {
                remove(event, reason: "server changed")
                continue
            }

            let account: (id: String, username: String)
            if let verified = verifiedAccounts[event.connectionId] {
                account = verified
            } else {
                do {
                    account = try await endpoint.readingSessionAccount()
                    verifiedAccounts[event.connectionId] = account
                } catch {
                    deferredConnections.insert(event.connectionId)
                    continue
                }
            }
            let matches = event.accountID.map { $0 == account.id }
                ?? (event.username?.caseInsensitiveCompare(account.username) == .orderedSame)
            guard matches else {
                remove(event, reason: "account changed")
                continue
            }
            guard !isRetired, !Task.isCancelled, isEnabled() else { return }
            if await deliver(event, to: endpoint) == .deferred {
                deferredConnections.insert(event.connectionId)
            }
        }
    }

    private func deliver(
        _ event: GrimmoryReadingSessionEvent,
        to endpoint: any GrimmoryReadingSessionEndpoint
    ) async -> FailureDisposition? {
        if event.deliveryUncertain {
            do {
                if try await endpoint.containsEbookReadingSession(event.session) {
                    remove(event, reason: "already recorded")
                    return nil
                }
            } catch {
                if Self.disposition(for: error) != .deferred {
                    scheduleRetry(event, deliveryUncertain: true)
                }
                return .deferred
            }
        }
        guard !isRetired, !Task.isCancelled, isEnabled(),
            case .available(let current) = resolveEndpoint(event.connectionId), current === endpoint,
            endpoint.readingSessionServerKey == event.serverKey,
            let index = events.firstIndex(where: { $0.id == event.id })
        else { return .deferred }

        // A termination between a POST and its acknowledgement also needs the history check.
        events[index].deliveryUncertain = true
        guard persist() else {
            events[index].deliveryUncertain = event.deliveryUncertain
            return .deferred
        }
        do {
            try await endpoint.uploadEbookReadingSession(event.session)
            remove(event, reason: "uploaded")
            return nil
        } catch is CancellationError {
            return .deferred
        } catch {
            let disposition = Self.disposition(for: error)
            switch disposition {
            case .discard:
                remove(event, reason: "rejected")
            case .deferred:
                if let index = events.firstIndex(where: { $0.id == event.id }) {
                    events[index].deliveryUncertain = false
                    persist()
                }
            case .retry(let uncertain):
                scheduleRetry(event, deliveryUncertain: uncertain)
            }
            return disposition
        }
    }

    static func disposition(for error: Error) -> FailureDisposition {
        if let status = (error as? BookloreReadingSessionClient.HTTPStatusError)?.statusCode {
            switch status {
            case 401: return .deferred
            case 408, 425, 429: return .retry(deliveryUncertain: false)
            case 400..<500: return .discard
            default: return .retry(deliveryUncertain: status >= 500)
            }
        }
        if let urlError = error as? URLError {
            switch urlError.code {
            case .notConnectedToInternet, .dataNotAllowed, .internationalRoamingOff, .cannotFindHost,
                .cannotConnectToHost, .dnsLookupFailed, .secureConnectionFailed, .serverCertificateUntrusted,
                .serverCertificateHasBadDate, .serverCertificateNotYetValid, .serverCertificateHasUnknownRoot,
                .clientCertificateRejected, .clientCertificateRequired, .appTransportSecurityRequiresSecureConnection:
                return .deferred
            default:
                return .retry(deliveryUncertain: true)
            }
        }
        switch error as? ProviderError {
        case .unauthorized, .serverError:
            return .deferred
        case .rateLimited, .invalidURL:
            return .retry(deliveryUncertain: false)
        default:
            return .retry(deliveryUncertain: true)
        }
    }

    private func scheduleRetry(_ event: GrimmoryReadingSessionEvent, deliveryUncertain: Bool) {
        guard let index = events.firstIndex(where: { $0.id == event.id }) else { return }
        events[index].attempts = min(events[index].attempts + 1, 16)
        events[index].nextAttemptAt = now().addingTimeInterval(events[index].retryDelay)
        events[index].deliveryUncertain = deliveryUncertain
        persist()
        AppLogger.sync.debug(
            "[GrimmorySessions] Retrying bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: event.bookStableId)) attempt=\(events[index].attempts)"
        )
    }

    private func remove(_ event: GrimmoryReadingSessionEvent, reason: String) {
        guard let index = events.firstIndex(where: { $0.id == event.id }) else { return }
        events.remove(at: index)
        persist()
        AppLogger.sync.debug(
            "[GrimmorySessions] Removed bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: event.bookStableId)) reason=\(reason)"
        )
    }

    @discardableResult
    private func persist() -> Bool {
        do {
            let data = try JSONEncoder().encode(events)
            try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
            try data.write(to: fileURL, options: .atomic)
            return true
        } catch {
            AppLogger.sync.error("[GrimmorySessions] Could not save the reading session queue")
            return false
        }
    }
}
