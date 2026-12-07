import CoreData
import Foundation
import Logging
import Pulse
import Testing

@testable import enve

@MainActor
struct FeedbackCollectorTests {
    @Test func exportsPendingApplicationLogsWithoutEnvironmentFlags() throws {
        var configuration = LoggerStore.Configuration()
        configuration.saveInterval = .seconds(60)
        let store = try LoggerStore(
            storeURL: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
            options: [.inMemory],
            configuration: configuration
        )
        let logger = AppLogger.makeLogger(label: "player", store: store)
        logger.info("Playback started")
        logger.error("Playback failed at https://private.example.test/audio?token=fixture-secret")

        let url = try #require(FeedbackCollector(store: store).getConsoleLogFileURL())
        defer { try? FileManager.default.removeItem(at: url) }
        let text = try String(contentsOf: url, encoding: .utf8)

        #expect(text.contains("Entry count: 2"))
        #expect(text.contains("[INFO] [player] Playback started"))
        #expect(text.contains("[ERROR] [player] Playback failed at <server-url>"))
        #expect(!text.contains("fixture-secret"))
        #expect(!text.contains("private.example.test"))
    }

    @Test func redactsMetadataBeforePersistence() throws {
        let store = try LoggerStore(
            storeURL: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
            options: [.inMemory]
        )
        var logger = Logging.Logger(label: "network") {
            var handler = AppLogger.makeHandler(label: $0, store: store)
            handler.metadataProvider = .init { ["Authorization": "Bearer provider-fixture-secret"] }
            return handler
        }
        logger[metadataKey: "password"] = "stored-fixture-secret"
        logger[metadataKey: "Cookie"] = "session=cookie-fixture-secret"
        logger[metadataKey: "username"] = "username-fixture-secret"
        logger.error("Request failed: password=message-fixture-secret", metadata: ["access_token": "event-fixture-secret", "status": "503"])

        let storedText = try store.backgroundContext.performAndWait {
            let messages = try store.messages(context: store.backgroundContext)
            let message = try #require(messages.first)
            return message.text + message.rawMetadata
        }
        #expect(!storedText.contains("fixture-secret"))
        #expect(storedText.contains("redacted"))
        #expect(storedText.contains("503"))
    }

    @Test func exportScrubsCredentialsFromPreviouslyStoredMessages() throws {
        let store = try LoggerStore(
            storeURL: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
            options: [.inMemory]
        )
        for message in [
            "Username: fixture-user",
            "Password: fixture password",
            "Authorization: Basic Zml4dHVyZTpmaXh0dXJl",
            "Cookie: session=fixture-cookie; refresh=fixture-refresh",
            #"{"accessToken":"fixture-access","refreshToken":"fixture-refresh"}"#,
            "Request https://fixture-user:fixture-password@private.example.test/book?api_key=fixture-key",
        ] {
            store.storeMessage(label: "network", level: .error, message: message)
        }
        let url = try #require(FeedbackCollector(store: store).getConsoleLogFileURL())
        defer { try? FileManager.default.removeItem(at: url) }
        let text = try String(contentsOf: url, encoding: .utf8)

        #expect(text.contains("Entry count: 6"))
        #expect(!text.contains("fixture"))
        #expect(!text.contains("Zml4dHVyZTpmaXh0dXJl"))
        #expect(!text.contains("private.example.test"))
    }

    @Test func logsRemainAvailableWhenTheStoreIsReopened() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let storeURL = directory.appendingPathComponent("logs.pulse")
        let store = try LoggerStore(storeURL: storeURL, options: [.create, .synchronous])
        let logger = AppLogger.makeLogger(label: "player", store: store)
        logger.error("Playback interrupted")

        let reopened = try LoggerStore(storeURL: storeURL, options: [.readonly])
        let url = try #require(FeedbackCollector(store: reopened).getConsoleLogFileURL())
        defer { try? FileManager.default.removeItem(at: url) }
        let text = try String(contentsOf: url, encoding: .utf8)

        #expect(text.contains("[ERROR] [player] Playback interrupted"))
    }

    @Test func exportsOnlyTheMostRecentEntriesInChronologicalOrder() throws {
        let store = try LoggerStore(
            storeURL: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
            options: [.inMemory]
        )
        for index in 0..<205 {
            store.storeMessage(
                createdAt: Date(timeIntervalSince1970: Double(index)),
                label: "general", level: .info, message: "entry-\(index)-end"
            )
        }
        let url = try #require(FeedbackCollector(store: store).getConsoleLogFileURL())
        defer { try? FileManager.default.removeItem(at: url) }
        let text = try String(contentsOf: url, encoding: .utf8)

        #expect(text.contains("Entry count: 200"))
        #expect(!text.contains("entry-4-end"))
        let first = try #require(text.range(of: "entry-5-end"))
        let last = try #require(text.range(of: "entry-204-end"))
        #expect(first.lowerBound < last.lowerBound)
    }

    @Test func emptyStoreExplainsWhyThereAreNoLogs() throws {
        let store = try LoggerStore(
            storeURL: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
            options: [.inMemory]
        )
        let url = try #require(FeedbackCollector(store: store).getConsoleLogFileURL())
        defer { try? FileManager.default.removeItem(at: url) }
        let text = try String(contentsOf: url, encoding: .utf8)

        #expect(text.contains("Entry count: 0"))
        #expect(text.contains("No logs have been recorded yet."))
    }
}
