import Foundation
import Testing
@testable import enve

// A store per test races asynchronous store setup on iOS 17.
struct PassageDatabase: SuiteTrait, TestScoping {
    @TaskLocal private static var current: BookStoreManager?

    static var shared: BookStoreManager {
        get throws { try #require(current) }
    }

    func provideScope(for test: Test, testCase: Test.Case?, performing function: @concurrent @Sendable () async throws -> Void) async throws {
        let id = UUID().uuidString
        let domain = "PassageDatabase.\(id)"
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(domain)
        defer {
            UserDefaults.standard.removePersistentDomain(forName: domain)
            try? FileManager.default.removeItem(at: directory)
        }
        let store = try await MainActor.run {
            let storage = ProfileStorageLocations(profileID: id,
                documentsDirectory: directory.appendingPathComponent("Documents"),
                applicationSupportDirectory: directory.appendingPathComponent("ApplicationSupport"),
                cachesDirectory: directory.appendingPathComponent("Caches"))
            guard let defaults = UserDefaults(suiteName: domain) else { throw CocoaError(.featureUnsupported) }
            return try BookStoreManager(storage: storage, defaults: defaults)
        }
        try await Self.$current.withValue(store) { try await function() }
    }
}
