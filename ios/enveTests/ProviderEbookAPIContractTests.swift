import Foundation
import Testing

@testable import enve

struct ProviderEbookAPIContractTests {
    @Test @MainActor func providersExposeOnlyImplementedOptionalCapabilities() {
        let opds: any ProviderConnectionHandling = OPDSProvider(connection: connection(type: .opds))
        #expect(opds is any EbookDownloadProvider)
        #expect(opds is any PlaybackSessionProvider)
        #expect(opds is any EbookProgressProvider)
        #expect(opds is any AudiobookProgressProvider)
        #expect(opds.capabilities.contains(.ebookProgressPush))
        #expect(opds.capabilities.contains(.audiobookProgressPull))

        let komga: any ProviderConnectionHandling = KomgaProvider(connection: connection(type: .komga))
        #expect(komga is any EbookDownloadProvider)
        #expect(komga is any EbookProgressPushing)
        #expect(komga is any EbookProgressPulling)
        #expect(komga is any ServerPageProvider)
        #expect(!(komga is any PlaybackSessionProvider))

        let abs: any ProviderConnectionHandling = AudiobookshelfProvider(connection: connection(type: .audiobookshelf))
        #expect(abs is any EbookProgressProvider)
        #expect(abs.capabilities.contains(.ebookProgressPush))
        let plex: any ProviderConnectionHandling = PlexProvider(connection: connection(type: .plex))
        #expect(plex is any AudiobookProgressProvider)
        #expect(plex.capabilities.contains(.audiobookProgressPull))
        let kavita: any ProviderConnectionHandling = KavitaProvider(connection: connection(type: .kavita))
        #expect(kavita is any EbookProgressProvider)
        #expect(kavita.capabilities.contains(.ebookProgressPull))

        let jellyfin: any ProviderConnectionHandling = JellyfinProvider(connection: connection(type: .jellyfin))
        #expect(jellyfin is any AudiobookProgressProvider)
        #expect(jellyfin is any EbookDownloadProvider)
        #expect(!(jellyfin is any EbookProgressProvider))
        #expect(!jellyfin.capabilities.contains(.ebookProgressPush))

        let webDAV: any ProviderConnectionHandling = WebDAVProvider(connection: connection(type: .webdav))
        #expect(webDAV is any PlaybackSessionProvider)
        #expect(webDAV is any EbookDownloadProvider)
        #expect(webDAV is any AudiobookProgressPulling)
        #expect(!webDAV.capabilities.contains(.audiobookProgressPull))
        #expect(!webDAV.capabilities.contains(.audiobookProgressRefreshOnResume))
        #expect(!(webDAV is any AudiobookProgressPushing))
        #expect(!(webDAV is any EbookProgressPulling))
        #expect(!(webDAV is any EbookProgressPushing))

        let booklore: any ProviderConnectionHandling = BookloreProvider(connection: connection(type: .booklore))
        #expect(booklore is any PlaybackSessionProvider)
        #expect(booklore is any AudiobookProgressProvider)
        #expect(booklore is any EbookProgressProvider)
        #expect(booklore is any EbookDownloadProvider)
        #expect(booklore is any PersonalRatingProvider)
    }

    @Test @MainActor func webDAVAudioResumeRequiresAnActiveOptedInProfile() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let suite = "WebDAVResume.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: root)
        }
        let storage = ProfileStorageLocations(
            profileID: FamilyProfile.ownerID, documentsDirectory: root.appendingPathComponent("Documents"),
            applicationSupportDirectory: root.appendingPathComponent("Support"), cachesDirectory: root.appendingPathComponent("Caches")
        )
        let session = try ProfileSession(
            profile: FamilyProfile(id: FamilyProfile.ownerID, name: "Test Owner", role: .adult),
            storage: storage, defaults: defaults
        )
        let provider = WebDAVProvider(connection: connection(type: .webdav), profileSession: session)
        #expect(!provider.capabilities.contains(.audiobookProgressRefreshOnResume))
        defaults.set(true, forKey: "enve.webdav.activity.v1")
        #expect(provider.capabilities.contains(.audiobookProgressPull))
        #expect(provider.capabilities.contains(.audiobookProgressRefreshOnResume))
        defaults.set(false, forKey: "enve.webdav.activity.v1")
        #expect(!provider.capabilities.contains(.audiobookProgressPull))
    }

    @Test func audiobookshelfClassifiesEbookOnlyBookLibraryItemsAsEbooks() {
        let mediaType = ABSMediaTypeClassifier.classify(
            libraryMediaType: "book",
            itemMediaType: "book",
            hasAudio: false,
            ebookFormat: "epub",
            hasEbookFile: false
        )

        #expect(mediaType == .ebook)
    }

    @Test @MainActor func opdsPreservesTrailingSlashInFeedURL() {
        let connection = ServerConnection(
            name: "Project Gutenberg",
            url: "https://www.gutenberg.org/ebooks/search.opds/?sort_order=downloads",
            type: .opds
        )

        let provider = OPDSProvider(connection: connection)

        #expect(
            provider.feedURL().absoluteString
                == "https://www.gutenberg.org/ebooks/search.opds/?sort_order=downloads"
        )
    }

    @Test func audiobookshelfKeepsDualFormatItemsAudiobookFirst() {
        let mediaType = ABSMediaTypeClassifier.classify(
            libraryMediaType: "book",
            itemMediaType: "book",
            hasAudio: true,
            ebookFormat: "epub",
            hasEbookFile: false
        )

        #expect(mediaType == .audiobook)
    }

    @Test func grimmoryProgressPayloadUsesBookAndFileIdentity() throws {
        let request = BookloreProgressClient.EbookProgressRequest(
            bookId: 42,
            fileProgress: .init(
                bookFileId: 107,
                positionData: "epubcfi(/6/4!/4/2:3)",
                positionHref: "chapter.xhtml",
                progressPercent: 42,
                ttsPositionCfi: "epubcfi(/6/4!/4/4:1)",
                contentSourceProgressPercent: 18
            )
        )
        let root = try #require(
            JSONSerialization.jsonObject(with: JSONEncoder().encode(request))
                as? [String: Any]
        )
        #expect(Set(root.keys) == ["bookId", "fileProgress"])
        #expect(root["bookId"] as? Int == 42)

        let fileProgress = try #require(
            root["fileProgress"] as? [String: Any]
        )
        #expect(
            Set(fileProgress.keys) == [
                "bookFileId",
                "positionData",
                "positionHref",
                "progressPercent",
                "ttsPositionCfi",
                "contentSourceProgressPercent",
            ]
        )
        #expect(fileProgress["bookFileId"] as? Int == 107)
        #expect(fileProgress["positionData"] as? String == "epubcfi(/6/4!/4/2:3)")
        #expect(fileProgress["positionHref"] as? String == "chapter.xhtml")
        #expect(fileProgress["progressPercent"] as? Double == 42)
        #expect(fileProgress["contentSourceProgressPercent"] as? Double == 18)
    }

    @Test func siloProgressPayloadUsesServerContract() throws {
        let request = SiloEbookProgressUpdateRequest(
            fileID: "51",
            location: "epubcfi(/6/4!/4/2:3)",
            progress: 0.42,
            updatedAt: "2026-01-02T03:04:05.000Z"
        )
        let root = try #require(
            JSONSerialization.jsonObject(with: JSONEncoder().encode(request))
                as? [String: Any]
        )

        #expect(Set(root.keys) == ["file_id", "location", "progress", "updated_at"])
        #expect(root["file_id"] as? String == "51")
        #expect(root["location"] as? String == "epubcfi(/6/4!/4/2:3)")
        #expect(root["progress"] as? Double == 0.42)
        #expect(root["updated_at"] as? String == "2026-01-02T03:04:05.000Z")
    }

    @MainActor
    private func connection(type: ProviderType) -> ServerConnection {
        ServerConnection(
            name: "Fixture",
            url: "https://provider.example.test",
            type: type
        )
    }
}
