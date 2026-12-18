#if os(iOS)
import Combine
import Foundation
import Observation

@Observable
final class ClubConnectionStore {
    private struct Saved: Codable {
        var instances: [ClubInstance] = []
        var selected: ClubOrigin?
        var seededDefault: ClubOrigin?
    }

    private static let storageKey = "bookClubs.instances"

    private let profileID: String
    private let defaults: UserDefaults
    @ObservationIgnored private var playbackSource: (() -> AnyPublisher<PlaybackSnapshot, Never>?)?
    private(set) var instances: [ClubInstance] = []
    private(set) var selectedOrigin: ClubOrigin?
    private(set) var agendaRevision = 0
    private var storesByOrigin: [ClubOrigin: ClubsStore] = [:]
    @ObservationIgnored private var seededDefault: ClubOrigin?
    @ObservationIgnored private var retired = false
    @ObservationIgnored private var passageSearch: (bookID: String, text: String, expires: Date)?
    @ObservationIgnored private var pendingBook: (Book, position: TimeInterval?, passage: String?)?

    init(profileID: String, defaults: UserDefaults) {
        self.profileID = profileID
        self.defaults = defaults
        let saved = defaults.data(forKey: Self.storageKey).flatMap { try? JSONDecoder().decode(Saved.self, from: $0) } ?? Saved()
        instances = saved.instances
        selectedOrigin = saved.selected
        seededDefault = saved.seededDefault
        // The build-configured server is offered once; removing it afterwards is respected.
        var legacyURL: URL?
        if let url = ClubsAPI.configuredURL, let origin = ClubOrigin.buildDefault, seededDefault != origin {
            seededDefault = origin
            if !instances.contains(where: { $0.origin == origin }) {
                instances.insert(ClubInstance(origin: origin), at: 0)
                legacyURL = url
            }
        }
        #if DEBUG
        if ProcessInfo.processInfo.environment["ENVE_CLUBS_SERVICE_URL"] != nil, let origin = ClubOrigin.buildDefault,
           !instances.contains(where: { $0.origin == origin }) {
            instances.insert(ClubInstance(origin: origin), at: 0)
        }
        #endif
        for instance in instances {
            makeStore(for: instance, legacyURL: instance.isBuildDefault ? legacyURL : nil)
        }
        save()
    }

    func bindPlayback(_ source: @escaping () -> AnyPublisher<PlaybackSnapshot, Never>?) {
        playbackSource = source
        for store in storesByOrigin.values { store.bindPlayback(source) }
    }

    var stores: [ClubsStore] { instances.compactMap { storesByOrigin[$0.origin] } }
    var signedInStores: [ClubsStore] { stores.filter { $0.account != nil } }
    var hasSignedInInstance: Bool { stores.contains { $0.account != nil } }
    var hasQueuedBook: Bool { pendingBook != nil }

    var selected: ClubsStore? {
        selectedOrigin.flatMap { storesByOrigin[$0] } ?? stores.first
    }

    func select(_ origin: ClubOrigin) {
        guard storesByOrigin[origin] != nil, selectedOrigin != origin else { return }
        selectedOrigin = origin
        save()
    }

    func store(for origin: ClubOrigin) -> ClubsStore? { storesByOrigin[origin] }

    /// Legacy links carry no origin and belong to the build-configured instance, or to the only connected one.
    func store(for link: ClubInvitationLink) -> ClubsStore? {
        if let origin = link.origin { return storesByOrigin[origin] }
        if let origin = ClubOrigin.buildDefault, let store = storesByOrigin[origin] { return store }
        return stores.count == 1 ? stores.first : nil
    }

    /// Sends no credentials and saves nothing.
    func discover(_ origin: ClubOrigin) async throws -> ClubInstanceDiscovery {
        let api = ClubsAPI(baseURL: origin.url)
        defer { api.invalidate() }
        let discovery = try await api.discovery()
        guard !retired else { throw CancellationError() }
        return discovery
    }

    /// Call only after the member has confirmed the discovered server.
    @discardableResult
    func connect(_ origin: ClubOrigin, discovery: ClubInstanceDiscovery) -> ClubsStore {
        selectedOrigin = origin
        if let store = storesByOrigin[origin] {
            store.apply(discovery)
            return store
        }
        let instance = ClubInstance(origin: origin, discovery: discovery, verifiedAt: .now)
        instances.append(instance)
        save()
        return makeStore(for: instance, legacyURL: nil)
    }

    func remove(_ origin: ClubOrigin) async throws {
        guard let store = storesByOrigin[origin] else { return }
        if store.account != nil { try await store.signOut() }
        try await forget(origin)
    }

    /// Sync stops before anything is erased; if the Keychain item survives, the instance stays connected with a fresh store.
    func forget(_ origin: ClubOrigin) async throws {
        guard let store = storesByOrigin[origin], let instance = instances.first(where: { $0.origin == origin }) else { return }
        do {
            try store.forgetLocally()
        } catch {
            if !retired { makeStore(for: instance, legacyURL: nil) }
            throw error
        }
        storesByOrigin.removeValue(forKey: origin)
        instances.removeAll { $0.origin == origin }
        if selectedOrigin == origin { selectedOrigin = nil }
        save()
        await store.removeAllReminders()
    }

    func refreshSignedInClubs() async {
        agendaRevision += 1
        for store in signedInStores {
            try? await store.refreshClubs()
        }
    }

    func queueBook(_ book: Book, position: TimeInterval? = nil, passage: String? = nil) {
        pendingBook = (book, position, passage)
    }

    func openQueuedBook(using playback: PlaybackEngine) {
        guard let (book, position, passage) = pendingBook, !retired else { return }
        pendingBook = nil
        if let passage {
            passageSearch = (book.uniqueId, passage, .now.addingTimeInterval(90))
            playback.openEbook(book)
        } else if book.mediaType == .ebook {
            playback.openEbook(book)
        } else {
            playback.play(book, from: position)
        }
    }

    func consumePassageSearch(for book: Book) -> String? {
        guard let passageSearch, passageSearch.bookID == book.uniqueId else { return nil }
        self.passageSearch = nil
        return passageSearch.expires > .now ? passageSearch.text : nil
    }

    func sharesProgress(for book: Book) -> Bool {
        stores.contains { $0.sharesProgress(for: book) }
    }

    func record(book: Book, fraction: Double, at date: Date = .now, active: Bool,
                audioDuration: TimeInterval? = nil, chapter: String? = nil, chapterOrder: [String] = []) {
        for store in stores {
            store.record(book: book, fraction: fraction, at: date, active: active,
                         audioDuration: audioDuration, chapter: chapter, chapterOrder: chapterOrder)
        }
    }

    func linkedCopies(for book: Book) -> [ClubLinkedCopy] {
        signedInStores.flatMap { store in store.linkedCopies(for: book).map { ClubLinkedCopy(store: store, copy: $0) } }
    }

    func retire() {
        retired = true
        pendingBook = nil
        passageSearch = nil
        for store in storesByOrigin.values { store.retire() }
    }

    @discardableResult
    private func makeStore(for instance: ClubInstance, legacyURL: URL?) -> ClubsStore {
        let store = ClubsStore(profileID: profileID, defaults: defaults, instance: instance, legacyURL: legacyURL)
        let origin = instance.origin
        store.onDiscoveryChange = { [weak self] discovery in
            guard let self, let index = instances.firstIndex(where: { $0.origin == origin }) else { return }
            instances[index].discovery = discovery
            instances[index].verifiedAt = .now
            save()
        }
        if let playbackSource { store.bindPlayback(playbackSource) }
        storesByOrigin[origin] = store
        return store
    }

    private func save() {
        let saved = Saved(instances: instances, selected: selectedOrigin, seededDefault: seededDefault)
        guard let data = try? JSONEncoder().encode(saved) else { return }
        defaults.set(data, forKey: Self.storageKey)
    }
}
#endif
