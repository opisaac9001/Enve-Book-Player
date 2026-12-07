import Foundation
import Logging
import Security

final class BookloreTransport: @unchecked Sendable {
    private let session: URLSession
    private let requests: ProviderURLSession
    private let authDelegate: BookloreAuthDelegate

    var credential: URLCredential { authDelegate.credential }
    var sessionHeaders: [AnyHashable: Any]? { session.configuration.httpAdditionalHeaders }

    init(connection: ServerConnection, profileSession: ProfileSession? = nil) {
        let configuration: URLSessionConfiguration = profileSession?.isOwner == false ? .ephemeral : .default
        configuration.timeoutIntervalForRequest = 60
        configuration.waitsForConnectivity = false
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.urlCache = nil
        configuration.httpAdditionalHeaders = [
            "User-Agent":
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
        ]
        authDelegate = BookloreAuthDelegate(
            username: connection.username ?? "",
            password: connection.password ?? "",
            origin: Self.origin(for: connection.url),
            certificateTransport: profileSession?.transport ?? .delegateInstance
        )
        session = URLSession(configuration: configuration, delegate: authDelegate, delegateQueue: nil)
        requests = ProviderURLSession(session)
    }

    func invalidate() { requests.invalidateAndCancel() }

    func setCustomHeadersProvider(_ provider: @escaping () -> [String: String]?) {
        authDelegate.customHeadersProvider = provider
    }

    func makeRequest(
        connection: ServerConnection,
        path: String,
        method: String = "GET",
        queryItems: [URLQueryItem] = [],
        body: Data? = nil,
        contentType: String? = nil,
        includeAuth: Bool = true,
        allowBasicFallback: Bool = false
    ) throws -> URLRequest {
        let base = BookloreBookMapper.normalizedBaseURL(connection.url)
        guard var components = URLComponents(string: "\(base)\(path)") else {
            throw ProviderError.invalidURL
        }
        if !queryItems.isEmpty { components.queryItems = queryItems }
        guard let url = components.url else { throw ProviderError.invalidURL }

        var request = URLRequest(url: url)
        request.httpMethod = method
        request.httpBody = body
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let contentType { request.setValue(contentType, forHTTPHeaderField: "Content-Type") }
        if includeAuth {
            addAuthHeaders(to: &request, connection: connection, allowBasicFallback: allowBasicFallback)
        } else {
            for (key, value) in connection.customHeaders ?? [:]
            where key.caseInsensitiveCompare("Authorization") != .orderedSame {
                request.setValue(value, forHTTPHeaderField: key)
            }
        }
        return request
    }

    func addAuthHeaders(
        to request: inout URLRequest,
        connection: ServerConnection,
        allowBasicFallback: Bool = false
    ) {
        for (key, value) in connection.customHeaders ?? [:] {
            request.setValue(value, forHTTPHeaderField: key)
        }
        if let token = connection.token, !token.isEmpty {
            if token.hasPrefix("Basic ") {
                request.setValue(token, forHTTPHeaderField: "Authorization")
            } else {
                request.setValue(
                    "Bearer \(BookloreJWT.normalizedToken(token) ?? token)",
                    forHTTPHeaderField: "Authorization"
                )
            }
        } else if allowBasicFallback,
            let username = connection.username,
            let password = connection.password,
            !username.isEmpty,
            let data = "\(username):\(password)".data(using: .utf8)
        {
            request.setValue("Basic \(data.base64EncodedString())", forHTTPHeaderField: "Authorization")
        }
    }

    func data(for request: URLRequest) async throws -> (Data, URLResponse) {
        try await requests.data(for: request)
    }

    func upload(for request: URLRequest, fromFile file: URL) async throws -> (Data, URLResponse) {
        try await requests.upload(for: request, fromFile: file)
    }

    static func origin(for serverURL: String) -> HTTPOrigin? {
        ServerURLNormalizer.normalize(rawURL: serverURL, providerType: .booklore).map(HTTPOrigin.init(url:))
    }
}

final class BookloreAuthDelegate: NSObject, URLSessionTaskDelegate, URLSessionDelegate, @unchecked Sendable {
    let credential: URLCredential
    private let origin: HTTPOrigin?
    private let certificateTransport: InsecureURLSession
    private var challengeCount = 0
    var customHeadersProvider: (() -> [String: String]?)?

    init(username: String, password: String, origin: HTTPOrigin?, certificateTransport: InsecureURLSession = .delegateInstance) {
        credential = URLCredential(user: username, password: password, persistence: .forSession)
        self.origin = origin
        self.certificateTransport = certificateTransport
        super.init()
    }

    @objc func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        if task is URLSessionUploadTask {
            completionHandler(nil)
            return
        }
        guard let url = request.url, HTTPRedirectPolicy.isFollowable(url, from: response.url),
            !(url.host?.lowercased().contains("cloudflareaccess.com") == true || url.path.hasPrefix("/cdn-cgi/access/"))
        else {
            completionHandler(nil)
            return
        }
        let original = task.originalRequest
        let requestOrigin = HTTPRedirectPolicy.origin(ofOriginalRequestIn: task)
        let customNames = Set((customHeadersProvider?() ?? [:]).keys)
        // A setting may change while this request is in flight.
        let publicHeaders = ["accept", "accept-language", "content-type", "range", "user-agent"]
        let originalNames = (original?.allHTTPHeaderFields ?? [:]).keys.filter { !publicHeaders.contains($0.lowercased()) }
        var redirected = HTTPRedirectPolicy.sanitized(request, keepingCredentialsFor: requestOrigin, alsoStripping: customNames.union(originalNames))
        if requestOrigin?.matches(url) == true {
            for name in customNames where redirected.value(forHTTPHeaderField: name) == nil {
                redirected.setValue(original?.value(forHTTPHeaderField: name), forHTTPHeaderField: name)
            }
        } else if let originalURL = task.originalRequest?.url,
            let token = URLComponents(url: originalURL, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "token" })?.value,
            URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.contains(where: { $0.value == token }) == true
        {
            // A redirected cover can carry the server token in its URL as well as its headers.
            completionHandler(nil)
            return
        }
        completionHandler(redirected)
    }

    @objc nonisolated func urlSession(
        _ session: URLSession,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping @Sendable (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        let method = challenge.protectionSpace.authenticationMethod
        let host = challenge.protectionSpace.host
        if method == NSURLAuthenticationMethodClientCertificate, origin?.matches(challenge.protectionSpace) == true {
            certificateTransport.urlSession(session, didReceive: challenge, completionHandler: completionHandler)
        } else if method == NSURLAuthenticationMethodServerTrust,
            let trust = challenge.protectionSpace.serverTrust,
            NetworkHostUtils.isLocalNetworkHost(host)
        {
            completionHandler(.useCredential, URLCredential(trust: trust))
        } else {
            completionHandler(.performDefaultHandling, nil)
        }
    }

    @objc func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping @Sendable (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        let method = challenge.protectionSpace.authenticationMethod
        AppLogger.network.debug("Booklore auth challenge method=\(method) attempt=\(challengeCount + 1)")
        if method == NSURLAuthenticationMethodClientCertificate, origin?.matches(challenge.protectionSpace) == true {
            certificateTransport.urlSession(session, didReceive: challenge, completionHandler: completionHandler)
        } else if (method == NSURLAuthenticationMethodHTTPBasic || method == NSURLAuthenticationMethodHTTPDigest)
            && challengeCount < 2 && origin?.matches(challenge.protectionSpace) == true
        {
            challengeCount += 1
            completionHandler(.useCredential, credential)
        } else if method == NSURLAuthenticationMethodServerTrust,
            let trust = challenge.protectionSpace.serverTrust,
            NetworkHostUtils.isLocalNetworkHost(challenge.protectionSpace.host)
        {
            completionHandler(.useCredential, URLCredential(trust: trust))
        } else {
            completionHandler(.performDefaultHandling, nil)
        }
    }
}
