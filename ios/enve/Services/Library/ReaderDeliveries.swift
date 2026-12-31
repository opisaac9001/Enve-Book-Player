#if os(iOS)
import Foundation

@MainActor
struct ReaderDeliveries {
    struct Scope: Hashable {
        let id: UUID
        private let account: String
        private let endpoint: String

        init?(_ connection: ServerConnection, profileID: String) {
            guard connection.type == .enveLibrary, connection.isConnected, !connection.isArchived else { return nil }
            id = connection.id
            account = ServerMirrorFingerprint.accountKey(for: connection, profileId: profileID)
            endpoint = ServerMirrorFingerprint.cursor(connection.url)
        }

        fileprivate func slot(destinationID: Int, bookID: Int, fileID: Int) -> String {
            ServerMirrorFingerprint.cursor(
                [id.uuidString, account, endpoint, String(destinationID), String(bookID), String(fileID)]
                    .joined(separator: "\u{0}")
            )
        }
    }

    struct Selection: Hashable {
        let bookID: Int
        let fileID: Int
    }

    let scope: Scope
    private let keys: ReaderDeliveryKeyStore
    private let resolve: () -> (any ReaderDeliveryProvider)?

    init?(session: ProfileSession, connectionID: UUID) {
        let isSignedIn = { [weak session] in
            guard let session, !session.isRetired else { return false }
            return !session.providerConnections.connectionsNeedingReauth.contains { $0.id == connectionID }
        }
        guard isSignedIn(),
              let connection = session.providerConnections.connections.first(where: { $0.id == connectionID }),
              let scope = Scope(connection, profileID: session.profile.id) else { return nil }
        let keys = ReaderDeliveryKeyStore(defaults: session.defaults)
        self.init(scope: scope, profileID: session.profile.id, keys: keys) { [weak session] in
            guard isSignedIn() else { return nil }
            return session?.providerConnections.provider(for: connectionID) as? any ReaderDeliveryProvider
        }
    }

    init(
        scope: Scope,
        profileID: String,
        keys: ReaderDeliveryKeyStore,
        resolve: @escaping () -> (any ReaderDeliveryProvider)?
    ) {
        self.scope = scope
        self.keys = keys
        self.resolve = {
            guard let provider = resolve(), Scope(provider.connection, profileID: profileID) == scope else { return nil }
            return provider
        }
    }

    static func available(in session: ProfileSession, for book: Book) async -> ReaderDeliveries? {
        guard let deliveries = ReaderDeliveries(session: session, connectionID: book.providerId),
              deliveries.bookID(for: book) != nil,
              (try? await deliveries.options()) != nil else { return nil }
        return deliveries
    }

    func bookID(for book: Book) -> Int? {
        guard book.source == .enveLibrary, book.providerId == scope.id,
              let remote = Int(LibraryServiceProvider.remoteBookID(book.id)), remote > 0 else { return nil }
        return remote
    }

    func catalogFileID(for book: Book) -> Int? {
        guard bookID(for: book) != nil, book.mediaType == .ebook else { return nil }
        let parts = book.id.components(separatedBy: LibraryServiceProvider.ebookSideIDSeparator)
        let named = parts.count == 2 ? Int(parts[1]) : book.audioFileIno.flatMap(Int.init)
        return named.flatMap { $0 > 0 ? $0 : nil }
    }

    func options() async throws -> ReaderDelivery.Options? {
        try await request { try await $0.readerDeliveryOptions() }
    }

    func files(bookID: Int, accepting formats: Set<String>) async throws -> [ReaderDelivery.File] {
        try await request { try await $0.readerDeliveryFiles(bookID: bookID) }.filter { formats.contains($0.format) }
    }

    func send(_ selections: [Selection], to destination: ReaderDelivery.Destination) async throws -> [ReaderDelivery.Outcome] {
        let slots = selections.map { scope.slot(destinationID: destination.id, bookID: $0.bookID, fileID: $0.fileID) }
        let items = zip(selections, slots).map {
            ReaderDelivery.Item(key: keys.key(for: $1), bookID: $0.bookID, fileID: $0.fileID)
        }
        let outcomes = try await request { try await $0.sendToReader(items, destinationID: destination.id) }
        keys.resolve(slots)
        return outcomes
    }

    func requests(bookID: Int?) async throws -> ReaderDelivery.RequestPage {
        try await request { try await $0.readerDeliveryRequests(bookID: bookID) }
    }

    func update(_ requestID: Int, _ action: ReaderDelivery.Action) async throws {
        try await request { try await $0.updateReaderDelivery(requestID, action: action) }
    }

    private func request<T>(_ operation: (any ReaderDeliveryProvider) async throws -> T) async throws -> T {
        try Task.checkCancellation()
        guard let provider = resolve() else { throw ProviderError.unauthorized }
        let result = try await operation(provider)
        try Task.checkCancellation()
        guard resolve() != nil else { throw CancellationError() }
        return result
    }
}

extension Error {
    var readerDeliveryMessage: String? {
        if self is CancellationError || (self as? URLError)?.code == .cancelled { return nil }
        if let feature = self as? LibraryServiceProvider.FeatureError, case .unavailable = feature {
            return "This reader, file or request is no longer available. Refresh and try again."
        }
        if case .unauthorized = self as? ProviderError {
            return "Sign in to this Enve Library again to send books to a reader."
        }
        if let problem = self as? ProviderError { return problem.errorDescription }
        if self is URLError {
            return "Couldn’t reach Enve Library. Check your connection, then try again. Nothing is sent twice."
        }
        return "Couldn’t load reader delivery. Check your Enve Library connection and try again."
    }
}
#endif
