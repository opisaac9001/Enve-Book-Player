#if os(iOS)
import Foundation

/// Parsing never touches the network; the member must connect to `origin` first.
struct ClubInvitationLink: Equatable {
    static let clubCodeLength = 10
    static let signupInvitationLength = 12

    let origin: ClubOrigin?
    let clubCode: String?
    let signupInvitation: String?

    init(origin: ClubOrigin?, clubCode: String) {
        self.origin = origin
        self.clubCode = clubCode
        signupInvitation = nil
    }

    init(origin: ClubOrigin, signupInvitation: String, clubCode: String? = nil) {
        self.origin = origin
        self.clubCode = clubCode
        self.signupInvitation = signupInvitation
    }

    init?(url: URL) {
        guard url.scheme == EnveBookLink.scheme, url.host == "club",
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              components.user == nil, components.password == nil, components.port == nil, components.fragment == nil,
              let items = components.queryItems, !items.isEmpty,
              Set(items.map(\.name)).count == items.count,
              items.allSatisfy({ ["origin", "code", "invitation"].contains($0.name) && $0.value != nil })
        else { return nil }
        let values = Dictionary(uniqueKeysWithValues: items.map { ($0.name, $0.value ?? "") })
        var origin: ClubOrigin?
        var code: String?
        var invitation: String?
        if let value = values["origin"] {
            guard let parsed = try? ClubOrigin(link: value), parsed.string == value else { return nil }
            origin = parsed
        }
        if let value = values["code"] {
            guard let valid = Self.strictCode(value, length: Self.clubCodeLength) else { return nil }
            code = valid
        }
        if let value = values["invitation"] {
            guard let valid = Self.strictCode(value, length: Self.signupInvitationLength) else { return nil }
            invitation = valid
        }
        switch (components.path, origin, code, invitation) {
        case ("/join", _, let code?, nil):
            self.init(origin: origin, clubCode: code)
        case ("/join", let origin?, let code?, let invitation?):
            self.init(origin: origin, signupInvitation: invitation, clubCode: code)
        case ("/signup", let origin?, _, let invitation?):
            self.init(origin: origin, signupInvitation: invitation, clubCode: code)
        default:
            return nil
        }
    }

    init?(text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed), url.scheme != nil else {
            guard let code = Self.normalizedCode(trimmed, length: Self.clubCodeLength) else { return nil }
            self.init(origin: nil, clubCode: code)
            return
        }
        if url.scheme == EnveBookLink.scheme {
            self.init(url: url)
            return
        }
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false), url.scheme == "https" || url.scheme == "http",
              let fragment = components.fragment, components.query == nil else { return nil }
        let items = URLComponents(string: "?" + fragment)?.queryItems ?? []
        guard !items.isEmpty, Set(items.map(\.name)).count == items.count,
              items.allSatisfy({ $0.value != nil }) else { return nil }
        let values = Dictionary(uniqueKeysWithValues: items.map { ($0.name, $0.value ?? "") })
        if components.host?.lowercased() == "envemedia.com", components.path == "/books/clubs/join/" {
            guard values.count == 1, let value = values["code"],
                  let code = Self.strictCode(value, length: Self.clubCodeLength) else { return nil }
            self.init(origin: nil, clubCode: code)
            return
        }
        var bare = components
        bare.fragment = nil
        guard Set(values.keys).isSubset(of: ["join", "invite"]),
              let origin = bare.string.flatMap({ try? ClubOrigin(link: $0) }) else { return nil }
        var code: String?
        if let value = values["join"] {
            guard let valid = Self.strictCode(value, length: Self.clubCodeLength) else { return nil }
            code = valid
        }
        if let value = values["invite"] {
            guard let invitation = Self.strictCode(value, length: Self.signupInvitationLength) else { return nil }
            self.init(origin: origin, signupInvitation: invitation, clubCode: code)
        } else if let code {
            self.init(origin: origin, clubCode: code)
        } else {
            return nil
        }
    }

    var url: URL {
        var components = URLComponents()
        components.scheme = EnveBookLink.scheme
        components.host = "club"
        components.path = clubCode == nil ? "/signup" : "/join"
        components.queryItems = [
            origin.map { URLQueryItem(name: "origin", value: $0.string) },
            clubCode.map { URLQueryItem(name: "code", value: $0) },
            signupInvitation.map { URLQueryItem(name: "invitation", value: $0) },
        ].compactMap { $0 }
        // Origins contain ":" and "/", which URLComponents leaves unescaped inside query values.
        components.percentEncodedQuery = components.percentEncodedQuery?
            .replacingOccurrences(of: ":", with: "%3A")
            .replacingOccurrences(of: "/", with: "%2F")
        return components.url!
    }

    static func displayCode(_ code: String) -> String {
        let middle = code.index(code.startIndex, offsetBy: code.count / 2)
        return "\(code[..<middle])-\(code[middle...])"
    }

    static func normalizedCode(_ value: String, length: Int) -> String? {
        strictCode(value.uppercased().filter { $0 != "-" && !$0.isWhitespace }, length: length)
    }

    private static func strictCode(_ value: String, length: Int) -> String? {
        guard value.utf8.count == length,
              value.utf8.allSatisfy({ (65...90).contains($0) && $0 != 73 && $0 != 79 || (50...57).contains($0) })
        else { return nil }
        return value
    }
}
#endif
