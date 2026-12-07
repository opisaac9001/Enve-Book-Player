#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct ClubsInvitationLinkTests {
    private let club = "ABCDEFGHJK"
    private let signup = "ABCDEFGHJKLM"

    @Test func legacySingleInstanceLinkStillParses() throws {
        let link = try #require(ClubInvitationLink(url: URL(string: "enve-book://club/join?code=\(club)")!))
        #expect(link.origin == nil)
        #expect(link.clubCode == club)
        #expect(link.signupInvitation == nil)
    }

    @Test func clubLinkCarriesOriginAndRoundTrips() throws {
        let origin = try ClubOrigin(validating: "http://192.168.1.5:8794")
        let link = ClubInvitationLink(origin: origin, clubCode: club)
        #expect(!link.url.absoluteString.contains("origin=http://"))
        #expect(ClubInvitationLink(url: link.url) == link)
    }

    @Test func compoundSignupLinkRoundTrips() throws {
        let origin = try ClubOrigin(validating: "https://clubs.example.com")
        let both = ClubInvitationLink(origin: origin, signupInvitation: signup, clubCode: club)
        #expect(both.url.path == "/join")
        #expect(ClubInvitationLink(url: both.url) == both)
        let signupOnly = ClubInvitationLink(origin: origin, signupInvitation: signup)
        #expect(signupOnly.url.path == "/signup")
        #expect(ClubInvitationLink(url: signupOnly.url) == signupOnly)
    }

    @Test(arguments: [
        "enve-book://club/join?code=ABCDEFGHJK&extra=1",
        "enve-book://club/join?code=ABCDEFGHJK&code=ABCDEFGHJK",
        "enve-book://club/join?code=ABCDEFGHJI",
        "enve-book://club/join?code=abcdefghjk",
        "enve-book://club/join?code=ABCDEFGHJ",
        "enve-book://club/join?code",
        "enve-book://club/join?code=ABCDEFGHJK#x",
        "enve-book://club:80/join?code=ABCDEFGHJK",
        "enve-book://club/join?code=ABCDEFGHJK&invitation=ABCDEFGHJKLM",
        "enve-book://club/signup?invitation=ABCDEFGHJKLM",
        "enve-book://club/signup?origin=https%3A%2F%2Fclubs.example.com&code=ABCDEFGHJK",
        "enve-book://club/join?origin=https%3A%2F%2FClubs.example.com&code=ABCDEFGHJK",
        "enve-book://club/join?origin=https%3A%2F%2Fclubs.example.com%2F&code=ABCDEFGHJK",
        "enve-book://club/join?origin=https%3A%2F%2Fclubs.example.com%2Fv1&code=ABCDEFGHJK",
        "enve-book://club/join?origin=http%3A%2F%2Fclubs.example.com&code=ABCDEFGHJK",
        "enve-book://club/join?origin=clubs.example.com&code=ABCDEFGHJK",
        "enve-book://club/leave?code=ABCDEFGHJK",
        "enve-book://reader/join?code=ABCDEFGHJK",
        "https://clubs.example.com/join?code=ABCDEFGHJK",
    ])
    func malformedAppLinksAreRejected(text: String) throws {
        #expect(ClubInvitationLink(url: try #require(URL(string: text))) == nil)
    }

    @Test func browserLinksCarryTheirInstanceOrigin() throws {
        let origin = try ClubOrigin(validating: "https://clubs.example.com")
        #expect(ClubInvitationLink(text: "https://clubs.example.com/#join=\(club)") == ClubInvitationLink(origin: origin, clubCode: club))
        #expect(ClubInvitationLink(text: "https://clubs.example.com/#invite=\(signup)")
            == ClubInvitationLink(origin: origin, signupInvitation: signup))
        let compound = ClubInvitationLink(origin: origin, signupInvitation: signup, clubCode: club)
        #expect(ClubInvitationLink(text: "https://clubs.example.com/#invite=\(signup)&join=\(club)") == compound)
        #expect(ClubInvitationLink(text: "https://clubs.example.com/#join=\(club)&invite=\(signup)") == compound)
        let lan = try ClubOrigin(validating: "http://10.0.0.132:8794")
        #expect(ClubInvitationLink(text: "http://10.0.0.132:8794/#join=\(club)") == ClubInvitationLink(origin: lan, clubCode: club))
    }

    @Test(arguments: [
        "https://clubs.example.com/#join=ABCDEFGHJK&join=ABCDEFGHJK",
        "https://clubs.example.com/#join=ABCDEFGHJK&next=1",
        "https://clubs.example.com/#invite=ABCDEFGHJK",
        "https://clubs.example.com/#join=ABCDEFGHJKLM",
        "https://clubs.example.com/#join",
        "https://clubs.example.com/club#join=ABCDEFGHJK",
        "https://clubs.example.com/?a=1#join=ABCDEFGHJK",
        "https://user@clubs.example.com/#join=ABCDEFGHJK",
        "http://clubs.example.com/#join=ABCDEFGHJK",
        "https://clubs.example.com/",
        "https://envemedia.com/books/clubs/join/#code=ABCDEFGHJK&origin=https%3A%2F%2Fevil.example",
        "clubs.example.com",
        "ABCDE-FGHJ",
    ])
    func malformedPastedLinksAreRejected(text: String) {
        #expect(ClubInvitationLink(text: text) == nil)
    }

    @Test func legacyWebPageAndBareCodesMapToLegacyLinks() {
        let legacy = ClubInvitationLink(origin: nil, clubCode: club)
        #expect(ClubInvitationLink(text: "https://envemedia.com/books/clubs/join/#code=\(club)") == legacy)
        #expect(ClubInvitationLink(text: " abcde-fghjk ") == legacy)
        #expect(ClubInvitationLink(text: "enve-book://club/join?code=\(club)") == legacy)
    }

    @Test func codesNormalizeUserInput() {
        #expect(ClubInvitationLink.normalizedCode("abcd efgh-jklm", length: 12) == signup)
        #expect(ClubInvitationLink.normalizedCode("ABCDEFGHJO", length: 10) == nil)
        #expect(ClubInvitationLink.displayCode(club) == "ABCDE-FGHJK")
        #expect(ClubInvitationLink.displayCode(signup) == "ABCDEF-GHJKLM")
    }
}
#endif
