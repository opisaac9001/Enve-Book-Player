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
}
