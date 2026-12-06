import Foundation
import Testing
import UIKit

@testable import enve

@MainActor
@Suite(.serialized)
struct DownloadCoverTests {
    private static func jpeg(width: Int, height: Int) -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format).image { ctx in
            UIColor.systemTeal.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        }
        return image.jpegData(compressionQuality: 0.9)!
    }

    /// The library already cached the cover (downsampled to 1000 px) and saved the full-size original.
    @Test func downloadKeepsTheSavedFullSizeCover() async throws {
        let fixture = try DownloadLifecycleFixture()
        let url = try #require(URL(string: "https://img.example.invalid/download-cover.jpg"))
        let book = Book(id: "download-cover", title: "Cover", coverURL: url, mediaType: .ebook, providerId: UUID(), source: .plex)
        let original = Self.jpeg(width: 944, height: 1387)
        let saved = fixture.session.localStorage.coverOverridePath(for: book.downloadKey)
        try FileManager.default.createDirectory(at: saved.deletingLastPathComponent(), withIntermediateDirectories: true)
        try original.write(to: saved)
        let cache = fixture.session.downloads.imageCache
        cache.save(try #require(DiskImageCache.decodeDownsampled(original)), for: url)
        for _ in 0..<100 where !cache.hasImage(for: url) { try await Task.sleep(for: .milliseconds(20)) }
        #expect(cache.hasImage(for: url))

        await fixture.session.downloads.cacheAssetsForOffline(book: book)

        let kept = try #require(DiskImageCache.decodeDownsampled(Data(contentsOf: saved), maxPixelSize: 4000))
        #expect(kept.size.height * kept.scale == 1387)
        await fixture.close()
    }

    @Test func downloadReplacesArtworkWhenItsSourceChanges() async throws {
        let fixture = try DownloadLifecycleFixture()
        let old = try #require(URL(string: "https://img.example.invalid/previous-art.jpg"))
        let url = try #require(URL(string: "https://img.example.invalid/replacement.jpg"))
        let book = Book(id: "replacement", title: "Cover", coverURL: url, mediaType: .ebook, providerId: UUID(), source: .plex)
        let storage = fixture.session.localStorage
        let saved = try storage.saveCoverOverride(for: book.downloadKey, imageData: Self.jpeg(width: 944, height: 1387), sourceURL: old)
        let cache = fixture.session.downloads.imageCache
        let replacement = Self.jpeg(width: 400, height: 600)
        cache.save(try #require(UIImage(data: replacement)), for: url)
        _ = await cache.diskBytes()

        await fixture.session.downloads.cacheAssetsForOffline(book: book)

        let image = try #require(UIImage(contentsOfFile: saved.path))
        #expect(image.cgImage?.height == 600)
        #expect(CachedAsyncCoverImage.coverOverrideIsCurrent(at: saved, for: url))
        #expect(!CachedAsyncCoverImage.coverOverrideIsCurrent(at: saved, for: old))
        await fixture.close()
    }

    @Test func cachePromotionPreservesFullSizeArtworkAcrossTokenRotationAndManualReplacements() async throws {
        let fixture = try DownloadLifecycleFixture()
        let old = try #require(URL(string: "https://img.example.invalid/cover?v=2&token=first"))
        let refreshed = try #require(URL(string: "https://img.example.invalid/cover?token=second&v=2"))
        let book = Book(id: "rotation", title: "Cover", coverURL: refreshed, mediaType: .ebook, providerId: UUID(), source: .plex)
        let storage = fixture.session.localStorage
        let original = Self.jpeg(width: 944, height: 1387)
        let saved = try storage.saveCoverOverride(for: book.downloadKey, imageData: original, sourceURL: old)
        let cache = fixture.session.downloads.imageCache
        cache.save(try #require(DiskImageCache.decodeDownsampled(original)), for: refreshed)
        _ = await cache.diskBytes()
        await fixture.session.downloads.cacheAssetsForOffline(book: book)
        #expect(try Data(contentsOf: saved) == original)

        let manual = Self.jpeg(width: 301, height: 450)
        try storage.saveCoverOverride(for: book.downloadKey, imageData: manual)
        await fixture.session.downloads.cacheAssetsForOffline(book: book)
        #expect(try Data(contentsOf: saved) == manual)
        await fixture.close()
    }
}
