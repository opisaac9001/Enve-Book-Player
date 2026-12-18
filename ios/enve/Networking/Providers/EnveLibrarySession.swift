import CryptoKit
import Foundation

struct EnveLibrarySession {
    struct Identity: Decodable {
        let apiVersion: Int
        let product: String
        let features: [String]
    }

    struct Credentials: Decodable {
        struct User: Decodable {
            let id: Int
            let username: String
        }

        let accessToken: String
        let refreshToken: String
        let user: User?
        let mode: String?
    }

    let apiBase: URL
    let session: URLSession
    let headers: [String: String]?

    static func gatewayHeaders(_ headers: [String: String]?) -> [String: String] {
        let reserved: Set<String> = [
            "authorization", "proxy-authorization", "cookie", "host", "content-length", "transfer-encoding",
        ]
        return (headers ?? [:]).filter { !reserved.contains(ServerConnection.normalizedHeaderName($0.key)) }
    }

    static func refreshKey(for connectionID: UUID) -> String {
        "envelibrary_refresh_\(connectionID.uuidString)"
    }

    func discover(timeout: TimeInterval = 10) async throws -> Identity {
        let data = try await send("enve", timeout: timeout)
        guard let identity = try? JSONDecoder().decode(Identity.self, from: data),
            identity.product == "Enve Library", identity.apiVersion == 1,
            identity.features.contains("native-sessions")
        else {
            throw ProviderError.serverError("Check the Enve Library address and server version. This server doesn't support app sign-in.")
        }
        return identity
    }

    func login(username: String, password: String) async throws -> Credentials {
        _ = try await discover()
        let credentials = try await authenticate("login", body: [
            "username": username,
            "password": password,
            "clientKind": "native",
            "deviceLabel": "Enve Book Player",
        ])
        guard credentials.user != nil else { throw ProviderError.invalidResponse }
        return credentials
    }

    private struct Options: Decodable {
        struct Provider: Decodable {
            let slug: String
            let enabled: Bool
            let clientId: String
            let scopes: String
        }
        let oidcProviders: [Provider]
    }

    private struct Challenge: Decodable {
        let state: String
        let authorizationEndpoint: String
    }

    @MainActor
    func signInWithOIDC(
        expectedUserID: String?,
        browser: (URL, String) async throws -> URL
    ) async throws -> Credentials {
        _ = try await discover()
        let options = try JSONDecoder().decode(Options.self, from: await send("auth/login-options"))
        guard let provider = options.oidcProviders.first(where: \.enabled),
            provider.slug.range(of: "^[a-zA-Z0-9_-]+$", options: .regularExpression) != nil
        else { throw ProviderError.serverError("No single sign-on provider is enabled for this library.") }

        let data = try await send("auth/oidc/\(provider.slug)/state", body: [:])
        let challenge = try JSONDecoder().decode(Challenge.self, from: data)
        guard var url = URLComponents(string: challenge.authorizationEndpoint),
            ["http", "https"].contains(url.scheme ?? ""), url.host != nil, url.user == nil, url.password == nil,
            url.fragment == nil, !challenge.state.isEmpty, !provider.clientId.isEmpty
        else { throw OAuthError.invalidConfiguration }
        let verifier = randomSecret()
        let nonce = randomSecret()
        let digest = Data(SHA256.hash(data: Data(verifier.utf8))).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        let fields = [
            "response_type": "code", "client_id": provider.clientId, "scope": provider.scopes,
            "redirect_uri": AppAuthRedirectURI.enveLibrary, "code_challenge": digest,
            "code_challenge_method": "S256", "state": challenge.state, "nonce": nonce,
        ]
        let extra = (url.queryItems ?? []).filter { fields[$0.name] == nil }
        url.queryItems = extra + fields.map { URLQueryItem(name: $0.key, value: $0.value) }
        url.percentEncodedQuery = url.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let authorize = url.url else { throw OAuthError.invalidConfiguration }
        let callback = try await browser(authorize, AppAuthRedirectURI.enveLibraryScheme)
        guard callback.absoluteString.components(separatedBy: "?").first == AppAuthRedirectURI.enveLibrary,
            let components = URLComponents(url: callback, resolvingAgainstBaseURL: false), components.fragment == nil,
            let items = components.queryItems, !items.contains(where: { $0.name == "error" }),
            items.filter({ $0.name == "state" }).map(\.value) == [challenge.state],
            items.filter({ $0.name == "code" }).count == 1,
            let code = items.first(where: { $0.name == "code" })?.value, !code.isEmpty
        else { throw OAuthError.invalidResponse }
        try Task.checkCancellation()
        let credentials = try await authenticate("oidc/callback", body: [
            "code": code, "codeVerifier": verifier, "nonce": nonce, "state": challenge.state,
            "clientKind": "native", "deviceLabel": "Enve Book Player for iOS",
            "redirectUri": AppAuthRedirectURI.enveLibrary,
        ])
        do {
            guard credentials.mode == "login", let user = credentials.user else { throw OAuthError.invalidResponse }
            let response = try await send("auth/me", bearer: credentials.accessToken)
            let account = try JSONDecoder().decode(Credentials.User.self, from: response)
            guard account.id == user.id, expectedUserID == nil || expectedUserID == String(account.id) else {
                throw ProviderError.serverError("Sign in with the original Enve Library account or add a new source.")
            }
            try Task.checkCancellation()
            return credentials
        } catch {
            logout(credentials.refreshToken)
            throw error
        }
    }

    private func randomSecret() -> String {
        let alphabet = Array("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
        return String((0..<64).map { _ in alphabet.randomElement()! })
    }

    func refresh(_ token: String) async throws -> Credentials {
        try await authenticate("refresh", body: ["refreshToken": token])
    }

    private static let noRedirects = NoRedirects()

    func logout(_ token: String) {
        guard let request = try? makeRequest("auth/logout", body: ["refreshToken": token], timeout: 10) else { return }
        // Create the task before the profile can invalidate its session.
        let task = session.dataTask(with: request) { _, _, _ in }
        task.delegate = Self.noRedirects
        task.resume()
    }

    private func authenticate(_ action: String, body: [String: String]) async throws -> Credentials {
        let data = try await send("auth/\(action)", body: body)
        guard let credentials = try? JSONDecoder().decode(Credentials.self, from: data),
            !credentials.accessToken.isEmpty, !credentials.refreshToken.isEmpty
        else { throw ProviderError.invalidResponse }
        return credentials
    }

    private func makeRequest(_ path: String, body: [String: String]?, timeout: TimeInterval) throws -> URLRequest {
        guard ["http", "https"].contains(apiBase.scheme?.lowercased()), apiBase.host != nil,
            apiBase.user == nil, apiBase.password == nil, apiBase.query == nil, apiBase.fragment == nil
        else { throw ProviderError.invalidURL }
        var request = URLRequest(url: apiBase.appendingPathComponent(path), cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        request.httpShouldHandleCookies = false
        for (name, value) in Self.gatewayHeaders(headers) {
            request.setValue(value, forHTTPHeaderField: name)
        }
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let body {
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONEncoder().encode(body)
        }

        return request
    }

    private func send(_ path: String, body: [String: String]? = nil, timeout: TimeInterval = 30, bearer: String? = nil) async throws -> Data {
        var request = try makeRequest(path, body: body, timeout: timeout)
        if let bearer { request.setValue("Bearer \(bearer)", forHTTPHeaderField: "Authorization") }
        let (data, response) = try await session.data(for: request, delegate: Self.noRedirects)
        guard let http = response as? HTTPURLResponse else { throw ProviderError.invalidResponse }
        switch http.statusCode {
        case 200..<300: return data
        case 401: throw ProviderError.unauthorized
        case 301...308: throw ProviderError.serverError("Enter the final Enve Library address after any redirects.")
        case 404 where path == "enve": throw ProviderError.serverError("Enve Library was not found at this address.")
        default: throw ProviderError.serverError("The server returned HTTP \(http.statusCode) during sign-in.")
        }
    }

    private nonisolated final class NoRedirects: NSObject, URLSessionTaskDelegate {
        func urlSession(
            _ session: URLSession,
            task: URLSessionTask,
            willPerformHTTPRedirection response: HTTPURLResponse,
            newRequest request: URLRequest,
            completionHandler: @escaping @Sendable (URLRequest?) -> Void
        ) {
            completionHandler(nil)
        }
    }
}
