#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct ClubsOriginTests {
    @Test(arguments: [
        ("https://Clubs.Example.COM/", "https://clubs.example.com"),
        ("clubs.example.com", "https://clubs.example.com"),
        ("  clubs.example.com:8443  ", "https://clubs.example.com:8443"),
        ("https://clubs.example.com:443", "https://clubs.example.com"),
        ("https://clubs.example.com./", "https://clubs.example.com"),
        ("http://10.0.0.132:8794/", "http://10.0.0.132:8794"),
        ("http://nas.local:80", "http://nas.local"),
        ("HTTP://[FD7A:115C::1]:8794", "http://[fd7a:115c::1]:8794"),
        ("https://bücher.example", "https://xn--bcher-kva.example"),
    ])
    func addressesAreCanonicalized(input: String, expected: String) throws {
        #expect(try ClubOrigin(validating: input).string == expected)
    }

    @Test(arguments: [
        ("https://user@clubs.example.com", ClubOriginError.containsCredentials),
        ("https://user:pass@clubs.example.com", .containsCredentials),
        ("https://clubs.example.com/v1", .containsPathOrQuery),
        ("https://clubs.example.com/?", .containsPathOrQuery),
        ("https://clubs.example.com/#", .containsPathOrQuery),
        ("https://clubs.example.com/#join=ABCDEFGHJK", .containsPathOrQuery),
        ("https://clubs.example.com?x=1", .containsPathOrQuery),
        ("ftp://clubs.example.com", .unsupportedScheme),
        ("enve-book://club", .unsupportedScheme),
        ("https://clubs.example.com:0", .invalidAddress),
        ("https://clubs.example.com:99999", .invalidAddress),
        ("https://", .invalidAddress),
        ("https://clubs example.com", .invalidAddress),
        ("", .invalidAddress),
        ("http://clubs.example.com", .insecureRemote),
        ("http://8.8.8.8", .insecureRemote),
        ("http://172.32.0.1", .insecureRemote),
        ("http://100.128.0.1", .insecureRemote),
        ("http://[2001:db8::1]", .insecureRemote),
    ])
    func unsafeOrAmbiguousAddressesAreRejected(input: String, expected: ClubOriginError) {
        #expect(throws: expected) { try ClubOrigin(validating: input) }
    }

    @Test(arguments: [
        "http://0x08080808", "https://0x08080808", "http://0x7f000001", "http://2130706433", "http://010.0.0.1",
        "http://0177.0.0.1", "http://192.168.001.5", "http://0x8.0x8.0x8.0x8", "http://10.1", "http://127.1",
        "http://999999999999",
    ])
    func numericIPv4AliasesAreRejectedRatherThanTreatedAsLocalNames(input: String) {
        #expect(throws: ClubOriginError.invalidAddress) { try ClubOrigin(validating: input) }
    }

    @Test(arguments: [
        "http://localhost:8794", "http://127.0.0.1", "http://10.20.30.40", "http://172.16.0.1", "http://172.31.255.255",
        "http://192.168.1.5", "http://169.254.1.1", "http://100.64.0.1", "http://100.114.100.51", "http://[::1]",
        "http://[fd00::1]", "http://[fe80::1]", "http://[::ffff:192.168.1.5]", "http://nas", "http://deadbeef", "http://0xnas", "http://nas.lan",
        "http://router.home.arpa", "http://clubs.internal", "http://box.tailnet-1234.ts.net",
    ])
    func plaintextIsAllowedOnLocalNetworks(input: String) throws {
        #expect(try ClubOrigin(validating: input).isEncrypted == false)
    }

    @Test func linkParametersRequireAnExplicitScheme() {
        #expect(throws: ClubOriginError.unsupportedScheme) { try ClubOrigin(link: "clubs.example.com") }
    }

    @Test func displayHostKeepsUnicodeAndCustomPort() throws {
        #expect(try ClubOrigin(validating: "https://bücher.example:8443").displayHost == "bücher.example:8443")
        #expect(try ClubOrigin(validating: "https://clubs.example.com").displayHost == "clubs.example.com")
    }

    @Test func codableRoundTripsOnlyCanonicalOrigins() throws {
        let origin = try ClubOrigin(validating: "http://192.168.1.5:8794")
        let data = try JSONEncoder().encode([origin])
        #expect(String(decoding: data, as: UTF8.self) == #"["http:\/\/192.168.1.5:8794"]"#)
        #expect(try JSONDecoder().decode([ClubOrigin].self, from: data) == [origin])
        #expect(throws: DecodingError.self) { try JSONDecoder().decode([ClubOrigin].self, from: Data(#"["https://A.example/"]"#.utf8)) }
        #expect(throws: DecodingError.self) { try JSONDecoder().decode([ClubOrigin].self, from: Data(#"["http://a.example"]"#.utf8)) }
    }

    @Test func storageKeysDistinguishLookalikeOrigins() throws {
        let plain = try ClubOrigin(validating: "https://a.example")
        let suffixed = try ClubOrigin(validating: "https://a.example.evil")
        let ported = try ClubOrigin(validating: "https://a.example:8443")
        #expect(plain.storageKey.count == 16)
        #expect(plain.storageKey == (try ClubOrigin(validating: "A.EXAMPLE")).storageKey)
        #expect(Set([plain.storageKey, suffixed.storageKey, ported.storageKey]).count == 3)
        #expect(!plain.storageKey.contains("."))
    }
}
#endif
