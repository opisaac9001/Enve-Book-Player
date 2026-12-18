#if os(iOS)
import Foundation

@MainActor
struct LibraryClubsAPI {
    let source: LibraryClubSource
    private let resolve: () -> EnveLibraryProvider?

    init(source: LibraryClubSource, session: ProfileSession) {
        self.init(source: source, profileID: session.profile.id) { [weak session] in
            guard let session, LibraryClubSource.available(in: session).contains(source) else { return nil }
            return session.providerConnections.provider(for: source.id) as? EnveLibraryProvider
        }
    }

    init(source: LibraryClubSource, profileID: String, resolve: @escaping () -> EnveLibraryProvider?) {
        self.source = source
        self.resolve = {
            guard let provider = resolve(),
                  LibraryClubSource(provider.connection, profileID: profileID) == source else { return nil }
            return provider
        }
    }

    private func request<T>(_ operation: (EnveLibraryProvider) async throws -> T) async throws -> T {
        try Task.checkCancellation()
        guard let provider = resolve() else { throw ProviderError.unauthorized }
        let result = try await operation(provider)
        try Task.checkCancellation()
        guard resolve() != nil else { throw CancellationError() }
        return result
    }

    func memberships() async throws -> [LibraryClub] {
        try await request { try await $0.requestJSON("clubs") }
    }

    func agenda() async throws -> [LibraryClub.Agenda] {
        try await request { try await $0.requestJSON("clubs/agenda") }
    }

    func room(_ id: Int) async throws -> LibraryClub.Room {
        try await request { try await $0.requestJSON("clubs/\(id)") }
    }

    func search(_ term: String) async throws -> [LibraryClub.Candidate] {
        let query = [URLQueryItem(name: "q", value: term), URLQueryItem(name: "limit", value: "20")]
        return try await request { try await $0.requestJSON("books/search", query: query) }
    }

    func archive(_ club: Int, before: Int?) async throws -> LibraryClub.Archive {
        let query = before.map { [URLQueryItem(name: "before", value: String($0))] }
        return try await request { try await $0.requestJSON("clubs/\(club)/archive", query: query) }
    }

    func past(_ club: Int, pick: Int) async throws -> LibraryClub.Read {
        try await request { try await $0.requestJSON("clubs/\(club)/archive/\(pick)") }
    }

    func posts(_ club: Int, pick: Int, checkpoint: Int, before: Int) async throws -> LibraryClub.Thread {
        let query = [
            URLQueryItem(name: "checkpoint", value: String(checkpoint)),
            URLQueryItem(name: "before", value: String(before)),
        ]
        return try await request {
            try await $0.requestJSON("clubs/\(club)/reads/\(pick)/posts", query: query)
        }
    }

    private struct Membership: Decodable { let id: Int }
    private struct Invitation: Decodable { let code: String }

    func enter(_ entry: Entry) async throws -> Int {
        let (path, fields) = switch entry {
        case .create(let name): ("clubs", ["name": name])
        case .join(let code): ("clubs/join", ["code": code.lowercased()])
        }
        let body = try JSONEncoder().encode(fields)
        let membership: Membership = try await request { try await $0.requestJSON(path, method: "POST", body: body) }
        return membership.id
    }

    func invite(_ club: Int) async throws -> String {
        let invitation: Invitation = try await request {
            try await $0.requestJSON("clubs/\(club)/invite", method: "POST", body: Data("{}".utf8))
        }
        return invitation.code
    }

    func update(_ club: Int, _ action: Action) async throws {
        let (path, fields) = action.payload
        let body = try JSONSerialization.data(withJSONObject: fields)
        try await request { try await $0.requestVoid("clubs/\(club)/\(path)", method: "POST", body: body) }
    }

    enum Entry {
        case create(String), join(String)
    }

    enum Action {
        case nominate(Int)
        case vote(Int)
        case start(Int, finishBy: Date?)
        case finish(Int)
        case discuss(Int, checkpoint: Int, body: String)
        case remove(Int, message: Int)
        case checkpoint(Int, point: Int)
        case plan(Int, startsAt: Date, checkpoint: Int)
        case attend(Int, meeting: Int, attending: Bool)
        case cancel(Int, meeting: Int)
        case leave

        fileprivate var payload: (String, [String: Any]) {
            switch self {
            case .nominate(let id): return ("nominate", ["bookId": id])
            case .vote(let id): return ("vote", ["pickId": id])
            case .start(let id, let finishBy):
                var fields: [String: Any] = ["pickId": id]
                fields["finishBy"] = finishBy?.ISO8601Format()
                return ("start", fields)
            case .finish(let id): return ("finish", ["pickId": id])
            case .discuss(let id, let point, let body):
                return ("discuss", ["pickId": id, "checkpoint": point, "body": body])
            case .remove(let id, let message):
                return ("remove-post", ["pickId": id, "messageId": message])
            case .checkpoint(let id, let point):
                return ("checkpoint", ["pickId": id, "checkpoint": point])
            case .plan(let id, let date, let point):
                return ("meeting", ["pickId": id, "checkpoint": point, "startsAt": date.ISO8601Format()])
            case .attend(let id, let meeting, let attending):
                return ("attend", ["pickId": id, "meetingId": meeting, "attending": attending])
            case .cancel(let id, let meeting):
                return ("cancel", ["pickId": id, "meetingId": meeting])
            case .leave: return ("leave", [:])
            }
        }
    }
}

extension Error {
    var libraryClubMessage: String? {
        if self is CancellationError || (self as? URLError)?.code == .cancelled { return nil }
        if let feature = self as? EnveLibraryProvider.FeatureError, case .unavailable = feature {
            return "This club, invitation or book is unavailable. Check your library and refresh."
        }
        if let problem = self as? ProviderError { return problem.errorDescription }
        return "Couldn’t load Book Clubs. Check your Enve Library connection and try again."
    }
}
#endif
