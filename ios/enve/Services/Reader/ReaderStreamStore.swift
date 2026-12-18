#if os(iOS)
import Foundation
import Network
import Observation
import UniformTypeIdentifiers

struct ReaderStreamSource: Codable, Identifiable, Hashable, Sendable {
    let id: UUID
    var title: String
    var url: URL

    /// Accepts only plain public HTTPS addresses so no credentials, tokens or private hosts are ever saved.
    static func publicHTTPSURL(from text: String) -> URL? {
        guard let components = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
              components.scheme?.lowercased() == "https",
              components.user == nil, components.password == nil,
              components.query == nil, components.fragment == nil,
              let host = components.host?.lowercased(), isPublicHost(host),
              let url = components.url
        else { return nil }
        return url
    }

    private static func isPublicHost(_ host: String) -> Bool {
        guard host.contains("."), !host.contains(":"), !host.hasSuffix(".") else { return false }
        if host.allSatisfy({ $0.isNumber || $0 == "." }) { return false }
        return ![".local", ".lan", ".internal", ".home", ".localhost"].contains { host.hasSuffix($0) }
    }
}

struct ReaderLocalSound: Codable, Identifiable, Hashable, Sendable {
    let id: UUID
    var title: String
    let fileName: String
}

@MainActor
@Observable
final class ReaderStreamStore {
    static let shared = ReaderStreamStore()

    enum SaveError: LocalizedError, Equatable {
        case invalidAddress, duplicate, unsupportedFile, copyFailed

        var errorDescription: String? {
            switch self {
            case .invalidAddress: "Use a public https:// stream address without a login or query."
            case .duplicate: "That stream is already saved."
            case .unsupportedFile: "Choose an audio file such as MP3, M4A, WAV or AIFF."
            case .copyFailed: "That file couldn’t be saved to this device."
            }
        }
    }

    private static let key = "reader.ambience.streams"
    private static let localKey = "reader.ambience.localSounds"
    private static let titleLimit = 60

    private let resolveDefaults: () -> UserDefaults
    private let resolveDirectory: () -> URL
    private let authorize: () throws -> Void
    private var revision = 0

    init(
        defaults: @escaping () -> UserDefaults = { ProfileSwitchCoordinator.shared.activeSession.defaults },
        directory: @escaping () -> URL = {
            ProfileSwitchCoordinator.shared.activeSession.storage.applicationSupportDirectory
                .appendingPathComponent("Enve/ReaderSounds", isDirectory: true)
        },
        authorize: @escaping () throws -> Void = {
            let profiles = ProfileSwitchCoordinator.shared
            try profiles.authorizeChanges(in: profiles.activeSession)
        }
    ) {
        resolveDefaults = defaults
        resolveDirectory = directory
        self.authorize = authorize
    }

    var localSounds: [ReaderLocalSound] {
        _ = revision
        guard let data = resolveDefaults().data(forKey: Self.localKey) else { return [] }
        return (try? JSONDecoder().decode([ReaderLocalSound].self, from: data)) ?? []
    }

    func localSound(id: UUID) -> ReaderLocalSound? {
        localSounds.first { $0.id == id }
    }

    func fileURL(for sound: ReaderLocalSound) -> URL {
        resolveDirectory().appendingPathComponent(sound.fileName, isDirectory: false)
    }

    func isAvailable(_ sound: ReaderLocalSound) -> Bool {
        FileManager.default.isReadableFile(atPath: fileURL(for: sound).path)
    }

    /// Copies a picked audio file into this profile's storage so it keeps playing offline.
    @discardableResult
    func importLocalSound(from source: URL) throws -> ReaderLocalSound {
        try authorize()
        let fileExtension = source.pathExtension.lowercased()
        guard UTType(filenameExtension: fileExtension)?.conforms(to: .audio) == true else { throw SaveError.unsupportedFile }
        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }

        let id = UUID()
        let fileName = "\(id.uuidString).\(fileExtension)"
        let directory = resolveDirectory()
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try FileManager.default.copyItem(at: source, to: directory.appendingPathComponent(fileName, isDirectory: false))
        } catch {
            throw SaveError.copyFailed
        }
        let title = source.deletingPathExtension().lastPathComponent.trimmingCharacters(in: .whitespacesAndNewlines)
        let sound = ReaderLocalSound(
            id: id,
            title: title.isEmpty ? "Sound" : String(title.prefix(Self.titleLimit)),
            fileName: fileName
        )
        saveLocal(localSounds + [sound])
        return sound
    }

    func removeLocalSound(id: UUID) throws {
        try authorize()
        guard let sound = localSound(id: id) else { return }
        try? FileManager.default.removeItem(at: fileURL(for: sound))
        saveLocal(localSounds.filter { $0.id != id })
    }

    private func saveLocal(_ sounds: [ReaderLocalSound]) {
        resolveDefaults().set(try? JSONEncoder().encode(sounds), forKey: Self.localKey)
        revision += 1
    }

    var streams: [ReaderStreamSource] {
        _ = revision
        guard let data = resolveDefaults().data(forKey: Self.key) else { return [] }
        return (try? JSONDecoder().decode([ReaderStreamSource].self, from: data)) ?? []
    }

    func stream(id: UUID) -> ReaderStreamSource? {
        streams.first { $0.id == id }
    }

    @discardableResult
    func add(title: String, address: String) throws -> ReaderStreamSource {
        try authorize()
        guard let url = ReaderStreamSource.publicHTTPSURL(from: address) else { throw SaveError.invalidAddress }
        var current = streams
        guard !current.contains(where: { $0.url == url }) else { throw SaveError.duplicate }
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = trimmed.isEmpty ? (url.host ?? "Stream") : String(trimmed.prefix(Self.titleLimit))
        let source = ReaderStreamSource(id: UUID(), title: name, url: url)
        current.append(source)
        save(current)
        return source
    }

    func remove(id: UUID) throws {
        try authorize()
        save(streams.filter { $0.id != id })
    }

    private func save(_ streams: [ReaderStreamSource]) {
        resolveDefaults().set(try? JSONEncoder().encode(streams), forKey: Self.key)
        revision += 1
    }
}

@MainActor
@Observable
final class ReaderStreamReachability {
    static let shared = ReaderStreamReachability()

    private(set) var isOnline = true
    @ObservationIgnored private let monitor = NWPathMonitor()

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            let online = path.status == .satisfied
            Task { @MainActor in self?.isOnline = online }
        }
        monitor.start(queue: DispatchQueue(label: "com.enve.reader.stream-reachability"))
    }
}
#endif
