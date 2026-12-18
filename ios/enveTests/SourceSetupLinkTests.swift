#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct SourceSetupLinkTests {
    @Test(arguments: [
        ("enve-book://setup/audiobookshelf", ProviderType.audiobookshelf, "https://books.envemedia.com"),
        ("enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com", .audiobookshelf, "https://books.envemedia.com"),
        ("enve-book://setup/grimmory", .booklore, "https://read.envemedia.com"),
        ("enve-book://setup/grimmory?server=https%3A%2F%2Fread.envemedia.com", .booklore, "https://read.envemedia.com"),
    ])
    func acceptsOnlyTheProviderOrigin(link: String, provider: ProviderType, server: String) throws {
        let parsed = try #require(SourceSetupLink(url: URL(string: link)!))
        #expect(parsed.providerType == provider)
        #expect(parsed.serverURL == server)
    }

    @Test(arguments: [
        "enve-book://setup/grimmory?server=https%3A%2F%2Fbooks.envemedia.com",
        "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fread.envemedia.com",
        "enve-book://setup/audiobookshelf?server=http%3A%2F%2Fbooks.envemedia.com",
        "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com%2F",
        "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com%3A443",
        "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fuser%40books.envemedia.com",
        "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com.evil.example",
        "enve-book://setup/audiobookshelf?server=https%3A%2F%2FBOOKS.envemedia.com",
        "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com&server=https%3A%2F%2Fbooks.envemedia.com",
        "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com&username=reader",
        "enve-book://setup/audiobookshelf?password=secret",
        "enve-book://setup/audiobookshelf?",
        "enve-book://setup/audiobookshelf#fragment",
        "enve-book://setup/audiobookshelf/extra",
        "enve-book://setup/audiobookshelf/",
        "enve-book://setup/Audiobookshelf",
        "enve-book://setup/jellyfin",
        "enve-book://setup",
        "enve-book://user:pass@setup/audiobookshelf",
        "enve-book://setup:8080/audiobookshelf",
        "enve-book://club/audiobookshelf",
        "https://setup/audiobookshelf",
    ])
    func rejectsEverythingElse(link: String) {
        #expect(SourceSetupLink(url: URL(string: link)!) == nil)
    }
}
#endif
