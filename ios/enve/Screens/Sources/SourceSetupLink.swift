#if os(iOS)
import Foundation

/// Accepts only Enve-hosted origins and never touches the network; the user still signs in through the normal form.
struct SourceSetupLink: Equatable, Identifiable {
    let providerType: ProviderType
    let serverURL: String

    var id: String { serverURL }

    init?(url: URL) {
        guard url.scheme == EnveBookLink.scheme, url.host == "setup",
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              components.user == nil, components.password == nil, components.port == nil, components.fragment == nil
        else { return nil }
        switch components.percentEncodedPath {
        case "/audiobookshelf":
            providerType = .audiobookshelf
            serverURL = "https://books.envemedia.com"
        case "/grimmory":
            providerType = .booklore
            serverURL = "https://read.envemedia.com"
        default:
            return nil
        }
        if let items = components.queryItems, items != [URLQueryItem(name: "server", value: serverURL)] {
            return nil
        }
    }
}
#endif
