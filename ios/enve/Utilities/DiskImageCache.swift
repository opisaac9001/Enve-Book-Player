import Combine
import CryptoKit
import ImageIO
import Logging
import SwiftUI

#if canImport(UIKit)
import UIKit
#elseif canImport(AppKit)
import AppKit

extension NSImage {
    func jpegData(compressionQuality: Double) -> Data? {
        guard let tiffRepresentation = tiffRepresentation,
            let bitmapImage = NSBitmapImageRep(data: tiffRepresentation)
        else { return nil }
        return bitmapImage.representation(using: .jpeg, properties: [.compressionFactor: compressionQuality])
    }
}
#endif

class DiskImageCache {
    static let shared = DiskImageCache()
    private static let remoteFailureTTL: TimeInterval = 300

    private let cacheDirectory: URL
    private let memoryCache = NSCache<NSString, UIImage>()
    private let failedRemoteURLs = NSCache<NSString, NSDate>()

    private let diskQueue = DispatchQueue(label: "com.enve.cover-cache")

    init(cacheDirectory: URL = URL.cachesDirectory.appendingPathComponent("BookCovers")) {
        self.cacheDirectory = cacheDirectory

        try? FileManager.default.createDirectory(at: cacheDirectory, withIntermediateDirectories: true)

        memoryCache.countLimit = 200
        memoryCache.totalCostLimit = 96 * 1024 * 1024
    }

    private static func cost(of image: UIImage) -> Int {
        if let cg = image.cgImage {
            return cg.bytesPerRow * cg.height
        }
        let size = image.size
        let scale = image.scale
        return Int(size.width * scale * size.height * scale * 4)
    }

    nonisolated static let coverMaxPixelSize: CGFloat = 1000

    nonisolated static func decodeDownsampled(_ data: Data, maxPixelSize: CGFloat = coverMaxPixelSize) -> UIImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else {
            return UIImage(data: data)
        }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            return UIImage(data: data)
        }
        #if canImport(UIKit)
        return UIImage(cgImage: cg)
        #else
        return NSImage(cgImage: cg, size: NSSize(width: cg.width, height: cg.height))
        #endif
    }

    func memoryImage(for url: URL?) -> UIImage? {
        guard let url = url else { return nil }
        return memoryCache.object(forKey: cacheKey(for: url) as NSString)
    }

    func image(for url: URL?) async -> UIImage? {
        guard let url = url else { return nil }
        let key = cacheKey(for: url) as NSString
        if let cached = memoryCache.object(forKey: key) {
            return cached
        }
        let fileURL = cacheDirectory.appendingPathComponent(key as String)

        let diskQueue = self.diskQueue
        let image: UIImage? = await Task.detached(priority: .userInitiated) {
            let data = diskQueue.sync { try? Data(contentsOf: fileURL) }
            guard let data else { return nil }
            return Self.decodeDownsampled(data)
        }.value
        if let image {
            memoryCache.setObject(image, forKey: key, cost: Self.cost(of: image))
        }
        return image
    }

    func save(_ image: UIImage, for url: URL?) {
        guard let url = url else { return }
        let key = cacheKey(for: url) as NSString

        memoryCache.setObject(image, forKey: key, cost: Self.cost(of: image))

        let cacheDir = self.cacheDirectory
        let keyString = key as String
        guard let data = image.jpegData(compressionQuality: 0.8) else { return }

        diskQueue.async {
            let fileURL = cacheDir.appendingPathComponent(keyString)
            try? data.write(to: fileURL, options: .atomic)
        }
    }

    func removeImage(for url: URL?) {
        guard let url = url else { return }
        let key = cacheKey(for: url) as NSString
        memoryCache.removeObject(forKey: key)
        let fileURL = cacheDirectory.appendingPathComponent(key as String)
        diskQueue.sync { try? FileManager.default.removeItem(at: fileURL) }
    }

    private func cacheKey(for url: URL) -> String {
        return Self.stableCacheKeyURLString(for: url).addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? UUID().uuidString
    }

    private static func stableCacheKeyURLString(for url: URL) -> String {
        guard var components = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            return url.absoluteString
        }

        if let queryItems = components.queryItems {
            let stableItems = queryItems.filter { !volatileQueryNames.contains($0.name.lowercased()) }
            components.queryItems = stableItems.isEmpty ? nil : stableItems
        }
        components.fragment = nil
        let stableURL = components.string ?? url.absoluteString
        if components.path.contains("/api/v1/media/book/") {
            return "grimmory-cover-v3|\(stableURL)"
        }
        return stableURL
    }

    func hasImage(for url: URL?) -> Bool {
        guard let url = url else { return false }
        let key = cacheKey(for: url)
        let fileURL = cacheDirectory.appendingPathComponent(key)
        return FileManager.default.fileExists(atPath: fileURL.path)
    }

    nonisolated static func artworkIdentifier(for url: URL) -> String {
        let identity: String
        if var components = URLComponents(url: url, resolvingAgainstBaseURL: true) {
            components.scheme = components.scheme?.lowercased()
            components.host = components.host?.lowercased()
            if (components.scheme == "https" && components.port == 443) || (components.scheme == "http" && components.port == 80) {
                components.port = nil
            }
            components.user = nil
            components.password = nil
            components.fragment = nil
            let stableItems = components.queryItems?.filter { !isAuthorizationParameter($0.name) }
                .sorted { $0.name < $1.name }
            components.queryItems = stableItems?.isEmpty == false ? stableItems : nil
            identity = components.string ?? url.absoluteString
        } else {
            identity = url.absoluteString
        }
        return SHA256.hash(data: Data(identity.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    nonisolated private static func isAuthorizationParameter(_ name: String) -> Bool {
        let key = name.lowercased()
        return volatileQueryNames.contains(key) || key.hasPrefix("x-amz-") || key.hasPrefix("x-goog-")
            || ["x-emby-token", "x-mediabrowser-token", "x-api-key", "refresh_token", "key-pair-id", "policy",
                "awsaccesskeyid", "googleaccessid", "credential", "password"].contains(key)
    }

    nonisolated private static let volatileQueryNames: Set<String> = [
        "token", "access_token", "auth", "authorization", "api_key", "apikey",
        "key", "signature", "sig", "expires", "expiry", "x-plex-token",
    ]

    func shouldSkipRemoteFetch(for url: URL) -> Bool {
        let key = cacheKey(for: url) as NSString
        guard let expiry = failedRemoteURLs.object(forKey: key) as Date? else {
            return false
        }
        if expiry > Date() {
            return true
        }
        failedRemoteURLs.removeObject(forKey: key)
        return false
    }

    func markRemoteFetchFailure(for url: URL) {
        let key = cacheKey(for: url) as NSString
        failedRemoteURLs.setObject(NSDate(timeIntervalSinceNow: Self.remoteFailureTTL), forKey: key)
    }

    func clearRemoteFetchFailure(for url: URL) {
        let key = cacheKey(for: url) as NSString
        failedRemoteURLs.removeObject(forKey: key)
    }

    func diskBytes() async -> Int64 {
        let directory = cacheDirectory
        let diskQueue = self.diskQueue
        return await Task.detached(priority: .utility) {
            diskQueue.sync { Self.directorySize(at: directory) }
        }.value
    }

    nonisolated private static func directorySize(at directory: URL) -> Int64 {
        guard let enumerator = FileManager.default.enumerator(
            at: directory,
            includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey],
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }

        var total: Int64 = 0
        for case let url as URL in enumerator {
            guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]),
                values.isRegularFile == true,
                let fileSize = values.fileSize
            else {
                continue
            }
            total += Int64(fileSize)
        }
        return total
    }

    func clearAllCache() async {
        memoryCache.removeAllObjects()
        failedRemoteURLs.removeAllObjects()

        let directory = cacheDirectory
        let diskQueue = self.diskQueue
        await Task.detached(priority: .background) {
            diskQueue.sync {
                do {
                    let fileManager = FileManager.default
                    if fileManager.fileExists(atPath: directory.path) {
                        let contents = try fileManager.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
                        for file in contents {
                            try fileManager.removeItem(at: file)
                        }
                    }
                    AppLogger.library.info("All cache cleared (memory + disk)")
                } catch {
                    AppLogger.library.error("Error clearing disk cache: \(error)")
                }
            }
        }.value
    }
}

#if os(iOS) || os(tvOS)
struct CachedAsyncCoverImage: View {
    private static let remoteSession: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 10
        config.timeoutIntervalForResource = 15
        config.waitsForConnectivity = false
        config.httpAdditionalHeaders = [
            "User-Agent":
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
        ]
        return URLSession(configuration: config)
    }()

    let url: URL?
    let fallbackColor: String
    var headers: [String: String] = [:]

    var book: Book? = nil
    var onImageSizeChange: ((CGSize?) -> Void)? = nil
    var contentMode: ContentMode = .fill
    var onImageChange: ((UIImage?) -> Void)? = nil
    @State private var image: UIImage?
    @State private var isLoading = false

    private var reloadKey: String {
        let urlKey = url?.absoluteString ?? "<nil-url>"
        let thumbKey = book?.thumb ?? "<nil-thumb>"
        let bookKey = book?.downloadKey ?? "<nil-book>"
        return [urlKey, thumbKey, bookKey].joined(separator: "|")
    }

    var body: some View {
        Group {
            if let image = image {
                #if os(macOS)
                Image(nsImage: image)
                    .resizable()
                    .scaledToFill()
                #else
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: contentMode)
                #endif
            } else if url != nil {
                ZStack {
                    CoverImage(colorName: fallbackColor)
                    if isLoading {
                        ProgressView()
                            .controlSize(.small)
                            .tint(.white)
                    }
                }
            } else if book != nil {
                ZStack {
                    CoverImage(colorName: fallbackColor)
                }
            } else {
                CoverImage(colorName: fallbackColor)
            }
        }
        .onChange(of: image?.size) { _, size in
            onImageSizeChange?(size)
        }
        .onChange(of: image) { _, image in
            onImageChange?(image)
        }
        .task(id: reloadKey) {
            image = nil
            isLoading = url != nil && DiskImageCache.shared.memoryImage(for: url) == nil
            let loaded = await Self.loadImage(url: url, book: book, headers: headers)
            guard !Task.isCancelled else { return }
            image = loaded
            isLoading = false
        }
    }

    static func artwork(for book: Book, profile: ProfileSession) async -> UIImage? {
        guard !profile.isRetired else { return nil }
        var url = book.coverURL
        if !profile.isOwner, let candidate = url, candidate.isFileURL,
           book.thumb != candidate.path, book.thumb != candidate.absoluteString {
            url = nil
        }
        let headers = url.map { artworkHeaders(for: $0, book: book, profile: profile) } ?? [:]
        return await loadImage(url: url, book: book, headers: headers, profile: profile)
    }

    private static func artworkHeaders(for url: URL, book: Book, profile: ProfileSession) -> [String: String] {
        guard let connection = profile.providerConnections.connections.first(where: { $0.id == book.providerId }),
              let server = URL(string: connection.url),
              server.scheme?.lowercased() == url.scheme?.lowercased(),
              server.host?.lowercased() == url.host?.lowercased(),
              resolvedPort(for: server) == resolvedPort(for: url) else { return [:] }
        return authHeaders(for: connection, coverURL: url, keychain: profile.keychain)
    }

    private static func persistentImage(for book: Book, storage: LocalStorageManager) async -> UIImage? {
        let coverPath = storage.coverOverridePath(for: book.downloadKey)
        return await Task.detached(priority: .userInitiated) {
            guard let data = try? Data(contentsOf: coverPath) else { return nil }
            return DiskImageCache.decodeDownsampled(data)
        }.value
    }

    private static func loadImage(url: URL?, book identityBook: Book?, headers: [String: String], profile: ProfileSession? = nil) async -> UIImage? {
        let storage = profile?.localStorage ?? LocalStorageManager.shared
        guard let url else {
            guard let identityBook else { return nil }
            return await persistentImage(for: identityBook, storage: storage)
        }
        if let book = identityBook {
            let coverPath = storage.coverOverridePath(for: book.downloadKey)
            let manual: UIImage? = await Task.detached(priority: .userInitiated) {
                guard LocalStorageManager.CoverOverride(at: coverPath).isManual,
                    let data = try? Data(contentsOf: coverPath) else { return nil }
                return DiskImageCache.decodeDownsampled(data)
            }.value
            guard !Task.isCancelled else { return nil }
            if let manual {
                return manual
            }
        }
        let cache = profile?.imageCache ?? DiskImageCache.shared
        if let cached = cache.memoryImage(for: url) {
            return cached
        }

        if let cached = await cache.image(for: url) {
            return cached
        }

        let assets = profile?.appCache ?? AppCache.shared
        if let identityBook {
            let coverPath = storage.coverOverridePath(for: identityBook.downloadKey)
            let decoded: UIImage? = await Task.detached(priority: .userInitiated) {
                guard Self.coverOverrideIsCurrent(at: coverPath, for: url) else { return nil }
                guard let data = try? Data(contentsOf: coverPath) else { return nil }
                return DiskImageCache.decodeDownsampled(data)
            }.value
            if let img = decoded {
                cache.save(img, for: url)
                if let data = img.jpegData(compressionQuality: 0.9) {
                    await assets.setCoverData(data, for: identityBook)
                }
                return img
            }
        }

        let isLocalPath = url.isFileURL || (url.scheme == nil && url.path.hasPrefix("/"))
        if isLocalPath {
            let fileURL = url.isFileURL ? url : URL(fileURLWithPath: url.path)
            let decoded: UIImage? = await Task.detached(priority: .userInitiated) {
                guard let data = try? Data(contentsOf: fileURL) else { return nil }
                return DiskImageCache.decodeDownsampled(data)
            }.value
            if let img = decoded {
                cache.save(img, for: url)
                if let bookRef = identityBook, let data = img.jpegData(compressionQuality: 0.9) {
                    await assets.setCoverData(data, for: bookRef)
                }
                return img
            }
            return nil
        }

        let state = profile?.appState ?? AppState.shared
        if let identityBook, identityBook.source == .storyteller {
            let provider = state.getProvider(identityBook.providerId) as? StorytellerProvider
            if let provider {
                do {
                    if let data = try await provider.fetchCoverImage(for: identityBook),
                        let img = await Self.decodeOffMain(data)
                    {
                        cache.save(img, for: url)
                        cache.clearRemoteFetchFailure(for: url)
                        await assets.setCoverData(data, for: identityBook)
                        guard !Task.isCancelled else { return nil }
                        _ = try? storage.saveCoverOverride(for: identityBook.downloadKey, imageData: data, sourceURL: url)
                        return img
                    } else {
                        cache.markRemoteFetchFailure(for: url)
                    }
                } catch {
                    if Self.isCancellationError(error) {
                        return nil
                    }
                    AppLogger.library.error(
                        "[CoverImage] Storyteller cover fetch failed for \(identityBook.id): \(error.localizedDescription)"
                    )
                    cache.markRemoteFetchFailure(for: url)
                }
                return nil
            }
        }

        if let identityBook, identityBook.source == .kavita {
            let provider = state.getProvider(identityBook.providerId) as? KavitaProvider
            if let provider {
                do {
                    let data = try await provider.fetchCoverImage(url: url)
                    if let img = await Self.decodeOffMain(data) {
                        cache.save(img, for: url)
                        cache.clearRemoteFetchFailure(for: url)
                        await assets.setCoverData(data, for: identityBook)
                        guard !Task.isCancelled else { return nil }
                        _ = try? storage.saveCoverOverride(for: identityBook.downloadKey, imageData: data, sourceURL: url)
                        return img
                    } else {
                        cache.markRemoteFetchFailure(for: url)
                    }
                } catch {
                    if Self.isCancellationError(error) {
                        return nil
                    }
                    AppLogger.library.error("[CoverImage] Kavita cover fetch failed for \(identityBook.id): \(error.localizedDescription)")
                    cache.markRemoteFetchFailure(for: url)
                    return await persistentImage(for: identityBook, storage: storage)
                }
                return nil
            }
        }

        if cache.shouldSkipRemoteFetch(for: url) {
            return nil
        }

        let bookloreProvider = state.providerConnections.bookloreProvider(for: url)
        if let provider = bookloreProvider {
            do {
                let (data, httpStatus) = try await provider.fetchImageData(url: url)
                if let img = await Self.decodeOffMain(data) {
                    cache.save(img, for: url)
                    if let bookRef = identityBook {
                        await assets.setCoverData(data, for: bookRef)
                        guard !Task.isCancelled else { return nil }
                        _ = try? storage.saveCoverOverride(for: bookRef.downloadKey, imageData: data, sourceURL: url)
                    }
                    return img
                } else {
                    AppLogger.library.info("[CoverImage] Booklore non-image (HTTP \(httpStatus), \(data.count) bytes) for \(url.redacted)")
                }
            } catch {
                if Self.isCancellationError(error) {
                    return nil
                }
                AppLogger.library.error("[CoverImage] Booklore fetch failed for \(url.redacted): \(error.localizedDescription)")
            }
            return nil
        }

        let opdsConnection = state.opdsConnection(for: url)
        if let conn = opdsConnection {
            let provider = OPDSProvider(connection: conn, profileSession: profile)
            do {
                let data = try await provider.fetchCoverImage(url: url)
                if let img = await Self.decodeOffMain(data) {
                    cache.save(img, for: url)
                    if let bookRef = identityBook {
                        await assets.setCoverData(data, for: bookRef)
                        guard !Task.isCancelled else { return nil }
                        _ = try? storage.saveCoverOverride(for: bookRef.downloadKey, imageData: data, sourceURL: url)
                    }
                    return img
                }
            } catch {
                if Self.isCancellationError(error) {
                    return nil
                }
                AppLogger.library.error("[CoverImage] OPDS fetch failed for \(url.redacted): \(error.localizedDescription)")
            }
            return nil
        }

        let network = profile?.networkSession ?? Self.remoteSession
        let candidateURLs = Self.remoteCandidateURLs(for: url, connections: state.providerConnections.connections)
        for attempt in 0..<2 {
            guard !Task.isCancelled else { return nil }
            if attempt == 1 {
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
            let currentHeaders: [String: String]
            if attempt == 0 {
                currentHeaders = headers
            } else if let profile, let identityBook {
                guard !profile.isRetired else { return nil }
                currentHeaders = artworkHeaders(for: url, book: identityBook, profile: profile)
            } else {
                currentHeaders = Self.freshHeaders(for: url, fallback: headers)
            }

            for candidateURL in candidateURLs {
                do {
                    var request = URLRequest(url: candidateURL)
                    if profile != nil { request.timeoutInterval = 10 }
                    for (key, value) in currentHeaders {
                        request.setValue(value, forHTTPHeaderField: key)
                    }

                    let (data, response) = try await network.data(for: request)
                    let httpStatus = (response as? HTTPURLResponse)?.statusCode ?? 0

                    if httpStatus == 401 && attempt == 0 {
                        break
                    }

                    if httpStatus == 404 && candidateURL != candidateURLs.last {
                        continue
                    }

                    if let downloadedImage = await Self.decodeOffMain(data) {
                        cache.save(downloadedImage, for: url)
                        if candidateURL != url {
                            cache.save(downloadedImage, for: candidateURL)
                        }
                        cache.clearRemoteFetchFailure(for: url)
                        cache.clearRemoteFetchFailure(for: candidateURL)
                        if let bookRef = identityBook {
                            await assets.setCoverData(data, for: bookRef)
                            guard !Task.isCancelled else { return nil }
                            _ = try? storage.saveCoverOverride(for: bookRef.downloadKey, imageData: data, sourceURL: url)
                        }
                        return downloadedImage
                    }

                    if candidateURL != candidateURLs.last {
                        continue
                    }

                    AppLogger.library.info(
                        "[CoverImage] Non-image response (HTTP \(httpStatus), \(data.count) bytes) for \(candidateURL.redacted)"
                    )
                    cache.markRemoteFetchFailure(for: url)
                    cache.markRemoteFetchFailure(for: candidateURL)
                    return nil
                } catch {
                    if Self.isCancellationError(error) {
                        return nil
                    }
                    if candidateURL != candidateURLs.last {
                        continue
                    }
                    AppLogger.library.error("[CoverImage] Download failed for \(candidateURL.redacted): \(error.localizedDescription)")
                    cache.markRemoteFetchFailure(for: url)
                    cache.markRemoteFetchFailure(for: candidateURL)
                    return nil
                }
            }
        }
        cache.markRemoteFetchFailure(for: url)
        return nil
    }

    nonisolated static func coverOverrideIsCurrent(at fileURL: URL, for sourceURL: URL) -> Bool {
        LocalStorageManager.CoverOverride(at: fileURL).isCurrent(for: sourceURL)
    }

    @MainActor
    private static func remoteCandidateURLs(for url: URL, connections: [ServerConnection]) -> [URL] {
        guard let fallback = storytellerAudioFallbackURL(from: url, connections: connections), fallback != url else {
            return [url]
        }
        return [url, fallback]
    }

    @MainActor
    private static func storytellerAudioFallbackURL(from url: URL, connections: [ServerConnection]) -> URL? {
        guard let host = url.host?.lowercased(),
            connections.contains(where: {
                $0.type == .storyteller && URL(string: $0.url)?.host?.lowercased() == host
            }),
            var components = URLComponents(url: url, resolvingAgainstBaseURL: false),
            components.path.contains("/api/v2/books/"),
            components.path.hasSuffix("/cover")
        else {
            return nil
        }

        var queryItems = components.queryItems ?? []
        if queryItems.contains(where: { $0.name == "audio" && $0.value == "true" }) {
            return nil
        }
        if !queryItems.contains(where: { $0.name == "w" }) {
            queryItems.append(URLQueryItem(name: "w", value: "400"))
        }
        if !queryItems.contains(where: { $0.name == "h" }) {
            queryItems.append(URLQueryItem(name: "h", value: "640"))
        }
        queryItems.append(URLQueryItem(name: "audio", value: "true"))
        components.queryItems = queryItems
        return components.url
    }

    @MainActor
    static func authHeaders(for book: Book) -> [String: String] {
        guard let connection = AppState.shared.providerConnections.connections.first(where: { $0.id == book.providerId }) else {
            return [:]
        }
        return authHeaders(for: connection, coverURL: book.coverURL)
    }

    @MainActor
    static func authHeaders(for connection: ServerConnection, coverURL: URL? = nil, keychain: SharedKeychainStore = .shared) -> [String: String] {
        if connection.type == .silo, let coverURL {
            guard let serverURL = URL(string: connection.url),
                coverURL.scheme?.lowercased() == serverURL.scheme?.lowercased(),
                coverURL.host?.lowercased() == serverURL.host?.lowercased(),
                resolvedPort(for: coverURL) == resolvedPort(for: serverURL)
            else { return [:] }
        }
        var headers: [String: String] = [:]

        if let custom = connection.customHeaders {
            for (key, value) in custom {
                headers[key] = value
            }
        }

        let token =
            connection.token
            ?? (connection.type == .silo ? keychain.token(forConnectionId: connection.id.uuidString) : nil)

        if connection.type == .jellyfin, let token, !token.isEmpty {
            return jellyfinCoverHeaders(token: token, customHeaders: headers)
        }

        if connection.type == .silo,
            let token,
            !token.isEmpty
        {
            headers["Authorization"] = token.hasPrefix("Bearer ") ? token : "Bearer \(token)"
        } else if connection.authMode == .usernamePassword || connection.authMode == .auto,
            let username = connection.username,
            let password = connection.password,
            !username.isEmpty
        {
            let credentials = "\(username):\(password)"
            if let data = credentials.data(using: .utf8) {
                headers["Authorization"] = "Basic \(data.base64EncodedString())"
            }
        } else if let token, !token.isEmpty {
            if token.hasPrefix("Basic ") || token.hasPrefix("Bearer ") {
                headers["Authorization"] = token
            } else if connection.type == .emby {
                headers["X-Emby-Token"] = token
            } else if connection.type == .audiobookshelf || connection.type == .booklore || connection.type == .storyteller
                || connection.type.usesLibraryAPI || connection.type == .silo || connection.authMode == .sso
            {
                headers["Authorization"] = "Bearer \(token)"
            } else {
                headers["X-API-Key"] = token
            }
        }

        return headers
    }

    @MainActor
    static func freshHeaders(for url: URL, fallback: [String: String]) -> [String: String] {
        guard let host = url.host?.lowercased() else { return fallback }
        let port = resolvedPort(for: url)
        guard
            let connection = AppState.shared.providerConnections.connections.first(where: {
                guard let connectionURL = URL(string: $0.url) else { return false }
                return connectionURL.host?.lowercased() == host && resolvedPort(for: connectionURL) == port
            })
        else { return fallback }

        if connection.type == .silo {
            return authHeaders(for: connection, coverURL: url)
        }

        var headers: [String: String] = [:]
        if let custom = connection.customHeaders {
            for (key, value) in custom { headers[key] = value }
        }
        let token =
            connection.token
            ?? (connection.type == .silo ? SharedKeychainStore.shared.token(forConnectionId: connection.id.uuidString) : nil)
        if connection.type == .jellyfin, let token, !token.isEmpty {
            return jellyfinCoverHeaders(token: token, customHeaders: headers)
        }
        if let token, !token.isEmpty {
            if token.hasPrefix("Basic ") {
                headers["Authorization"] = token
            } else if connection.type == .emby {
                headers["X-Emby-Token"] = token
            } else if connection.type == .audiobookshelf || connection.type == .booklore || connection.type == .storyteller
                || connection.type.usesLibraryAPI || connection.type == .silo
            {
                headers["Authorization"] = "Bearer \(token)"
            } else {
                headers["X-API-Key"] = token
            }
        } else if let username = connection.username, let password = connection.password, !username.isEmpty {
            let credentials = "\(username):\(password)"
            if let data = credentials.data(using: .utf8) {
                headers["Authorization"] = "Basic \(data.base64EncodedString())"
            }
        }
        return headers
    }

    private static func jellyfinCoverHeaders(token: String, customHeaders: [String: String]) -> [String: String] {
        let replaced = Set(["authorization", "x-emby-authorization", "x-emby-token", "x-mediabrowser-token"])
        var headers = customHeaders.filter { !replaced.contains($0.key.lowercased()) }
        headers["Authorization"] = MediaBrowserClient.authorizationHeader(token: token)
        return headers
    }

    private static func resolvedPort(for url: URL) -> Int {
        if let port = url.port { return port }
        return url.scheme?.lowercased() == "https" ? 443 : 80
    }

    private static func decodeOffMain(_ data: Data) async -> UIImage? {
        await Task.detached(priority: .userInitiated) {
            DiskImageCache.decodeDownsampled(data)
        }.value
    }

    private static func isCancellationError(_ error: Error) -> Bool {
        if error is CancellationError {
            return true
        }

        let nsError = error as NSError
        if nsError.domain == NSURLErrorDomain && nsError.code == NSURLErrorCancelled {
            return true
        }

        if let urlError = error as? URLError, urlError.code == .cancelled {
            return true
        }

        return false
    }
}
#endif
