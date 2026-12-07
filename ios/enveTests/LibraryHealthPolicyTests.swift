import Foundation
import Testing

@testable import enve

struct LibraryHealthPolicyTests {
    @Test func attentionConditionsTakePriority() {
        #expect(
            LibraryHealthPolicy.level(
                sourceHealth: [.ready, .needsSignIn],
                pendingSyncCount: 0,
                failedDownloadCount: 0,
                orphanDownloadCount: 0,
                availableBytes: 10_000_000_000,
                recentSystemIncidentCount: 0
            ) == .attention
        )
        #expect(
            LibraryHealthPolicy.level(
                sourceHealth: [.ready],
                pendingSyncCount: 0,
                failedDownloadCount: 1,
                orphanDownloadCount: 0,
                availableBytes: 10_000_000_000,
                recentSystemIncidentCount: 0
            ) == .attention
        )
    }

    @Test func noticeCoversPendingWorkAndLowStorage() {
        #expect(
            LibraryHealthPolicy.level(
                sourceHealth: [.ready],
                pendingSyncCount: 2,
                failedDownloadCount: 0,
                orphanDownloadCount: 0,
                availableBytes: 10_000_000_000,
                recentSystemIncidentCount: 0
            ) == .notice
        )
        #expect(
            LibraryHealthPolicy.level(
                sourceHealth: [.ready],
                pendingSyncCount: 0,
                failedDownloadCount: 0,
                orphanDownloadCount: 0,
                availableBytes: 500_000_000,
                recentSystemIncidentCount: 0
            ) == .notice
        )
    }

    @Test func readyRequiresConnectedSourcesAndNoOutstandingIssues() {
        #expect(
            LibraryHealthPolicy.level(
                sourceHealth: [.ready],
                pendingSyncCount: 0,
                failedDownloadCount: 0,
                orphanDownloadCount: 0,
                availableBytes: 10_000_000_000,
                recentSystemIncidentCount: 0
            ) == .ready
        )
    }

    @Test func failedSourceCheckNeedsAttention() {
        #expect(
            LibraryHealthPolicy.level(
                sourceHealth: [.ready],
                pendingSyncCount: 0,
                failedDownloadCount: 0,
                orphanDownloadCount: 0,
                availableBytes: 10_000_000_000,
                recentSystemIncidentCount: 0,
                failedSourceCheckCount: 1
            ) == .attention
        )
    }

    @Test func catalogIsNotCheckedWithoutSourceEvidence() {
        #expect(LibraryHealthPolicy.catalogState(needsSignIn: false, failureMessage: nil, lastSuccess: nil) == .notChecked)
    }

    @Test func catalogFailureOutranksAnEarlierSuccess() {
        let success = Date(timeIntervalSince1970: 1_000)
        #expect(
            LibraryHealthPolicy.catalogState(needsSignIn: false, failureMessage: "Couldn't check for new books.", lastSuccess: success)
                == .failed("Couldn't check for new books.")
        )
        #expect(LibraryHealthPolicy.catalogState(needsSignIn: true, failureMessage: "x", lastSuccess: success) == .needsSignIn)
        #expect(LibraryHealthPolicy.catalogState(needsSignIn: false, failureMessage: nil, lastSuccess: success) == .checked(success))
    }

    @Test func progressIsNotCheckedWithoutSourceEvidence() {
        #expect(progress() == .notChecked)
        #expect(progress(syncsProgress: false, failedCount: 2) == .notSynced)
        #expect(progress(syncEnabled: false, waitingCount: 3) == .syncOff)
    }

    @Test func progressReportsTheMostUrgentPendingState() {
        let success = Date(timeIntervalSince1970: 1_000)
        #expect(progress(waitingCount: 2, lastSuccess: success) == .waiting(2))
        #expect(progress(lastSuccess: success) == .checked(success))
        #expect(progress(waitingCount: 1, failedCount: 2, failureMessage: "Server unreachable.") == .failed("Server unreachable.", count: 2))
        #expect(progress(failedCount: 1, conflictCount: 1) == .conflict(1))
        #expect(progress(needsSignIn: true, failedCount: 1, conflictCount: 1) == .needsSignIn)
    }

    private func progress(
        syncsProgress: Bool = true,
        syncEnabled: Bool = true,
        needsSignIn: Bool = false,
        waitingCount: Int = 0,
        failedCount: Int = 0,
        failureMessage: String? = nil,
        conflictCount: Int = 0,
        lastSuccess: Date? = nil
    ) -> LibrarySourceProgressState {
        LibraryHealthPolicy.progressState(
            syncsProgress: syncsProgress,
            syncEnabled: syncEnabled,
            needsSignIn: needsSignIn,
            waitingCount: waitingCount,
            failedCount: failedCount,
            failureMessage: failureMessage,
            conflictCount: conflictCount,
            lastSuccess: lastSuccess
        )
    }
}
