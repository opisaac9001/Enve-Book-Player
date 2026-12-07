import Testing

@testable import enve

struct DownloadProgressPillTests {
    @Test func failedDownloadsStayAnnouncedAfterTransfersEnd() {
        #expect(
            DownloadProgressPill.accessibilityValue(activeCount: 0, transferring: false, fraction: 0, failedCount: 2)
                == "2 downloads failed"
        )
        #expect(DownloadProgressPill.failedLabel(1) == "1 download failed")
    }

    @Test func activeTransfersKeepTheirProgressBesideFailures() {
        #expect(
            DownloadProgressPill.accessibilityValue(activeCount: 3, transferring: true, fraction: 0.42, failedCount: 1)
                == "3 items, 42 percent, 1 download failed"
        )
        #expect(
            DownloadProgressPill.accessibilityValue(activeCount: 1, transferring: false, fraction: 0, failedCount: 0)
                == "1 item queued"
        )
    }
}
