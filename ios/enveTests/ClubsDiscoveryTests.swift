#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct ClubsDiscoveryTests {
    private func discovery(_ json: String) throws -> ClubInstanceDiscovery {
        try ClubInstanceDiscovery.validated(Data(json.utf8))
    }

    @Test func currentServerAdvertisesPoliciesAndFeatures() throws {
        let result = try discovery("""
            {"name":"book club: by Enve","protocol":"book-club","version":"1.0-draft","api":"/v1","registration":"invite",
             "source":"https://github.com/example/server","features":["clubs","roles","password-accounts","browser-sessions","signup-invitations"]}
            """)
        #expect(result.registration == .invite)
        #expect(result.supportsPasswords && result.supportsRoles && result.supportsBrowser && result.supportsSignupInvitations)
        #expect(!result.supportsHostedCopies)
        #expect(result.sourceURL?.host == "github.com")
    }

    @Test func legacyServerWithoutRegistrationAcceptsEveryone() throws {
        let result = try discovery(#"{"name":"book club: by Enve","protocol":"book-club","version":"1.0-draft","api":"/v1","features":["clubs"]}"#)
        #expect(result.registration == .open)
        #expect(!result.supportsRoles)
    }

    @Test func unknownRegistrationPolicyRequiresAnInvitation() throws {
        #expect(try discovery(#"{"protocol":"book-club","api":"/v1","registration":"waitlist"}"#).registration == .invite)
    }

    @Test(arguments: [
        #"{"protocol":"book-shelf","api":"/v1"}"#,
        #"{"protocol":"book-club","api":"/v2"}"#,
        #"{"api":"/v1"}"#,
        #"{"protocol":"book-club","api":"/v1","features":"clubs"}"#,
        #"<html>Sign in</html>"#,
    ])
    func nonBookClubResponsesAreRejected(json: String) {
        #expect(throws: (any Error).self) { try discovery(json) }
    }

    @Test func untrustedTextIsSanitized() throws {
        let longName = String(repeating: "n", count: 200)
        let result = try discovery("""
            {"name":"\\u0007 \(longName)","protocol":"book-club","api":"/v1","source":"javascript:alert(1)",
             "features":["clubs","\\u0000bad","\(String(repeating: "f", count: 80))","password-accounts"]}
            """)
        #expect(result.name.count == 60)
        #expect(result.name.unicodeScalars.allSatisfy { !CharacterSet.controlCharacters.contains($0) })
        #expect(result.sourceURL == nil)
        #expect(result.features == ["clubs", "password-accounts"])
        #expect(try discovery(#"{"protocol":"book-club","api":"/v1","name":"  "}"#).name == "Book club server")
    }
}
#endif
