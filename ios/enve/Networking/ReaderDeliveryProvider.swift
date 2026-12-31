import Foundation

protocol ReaderDeliveryProvider: ProviderConnectionHandling {
    func readerDeliveryOptions() async throws -> ReaderDelivery.Options?
    func readerDeliveryFiles(bookID: Int) async throws -> [ReaderDelivery.File]
    func sendToReader(_ items: [ReaderDelivery.Item], destinationID: Int) async throws -> [ReaderDelivery.Outcome]
    func readerDeliveryRequests(bookID: Int?) async throws -> ReaderDelivery.RequestPage
    func updateReaderDelivery(_ requestID: Int, action: ReaderDelivery.Action) async throws
}

enum ReaderDelivery {
    struct Destination: Identifiable, Hashable, Sendable {
        enum Kind: String, Sendable {
            case koreader
        }

        let id: Int
        let label: String
        let kind: Kind
    }

    struct Options: Equatable, Sendable {
        let canSend: Bool
        let destinations: [Destination]
        let maximumItems: Int
        let formats: Set<String>
    }

    struct File: Identifiable, Hashable, Sendable {
        let id: Int
        let format: String
        let filename: String?
    }

    struct Item: Hashable, Sendable {
        let key: UUID
        let bookID: Int
        let fileID: Int
    }

    struct Outcome: Equatable, Sendable {
        enum Status: String, Sendable {
            case queued, duplicate, rejected
        }

        let key: UUID
        let status: Status
        let reason: String?
    }

    enum State: String, Sendable {
        case pending, transferring, acknowledged, failed, cancelled, expired
        case unrecognized
    }

    struct Request: Identifiable, Equatable, Sendable {
        let id: Int
        let device: String?
        let bookID: Int
        let title: String?
        let filename: String?
        let state: State
        let reason: String?
        let isFileAvailable: Bool
        let format: String

        var canCancel: Bool { state == .pending || state == .transferring }
        var canRetry: Bool { isFileAvailable && (state == .failed || state == .expired || state == .cancelled) }
    }

    struct RequestPage: Equatable, Sendable {
        let requests: [Request]
        let hasOlder: Bool
    }

    enum Action: String, Sendable {
        case cancel, retry
    }
}
