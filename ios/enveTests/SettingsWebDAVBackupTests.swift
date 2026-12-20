import Foundation
import Testing

@testable import enve

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct SettingsWebDAVBackupTests {
    private let calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/Los_Angeles")!
        return calendar
    }()

    private func date(_ day: Int, _ hour: Int, _ minute: Int = 0) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: 12, day: day, hour: hour, minute: minute))!
    }

    @Test func firstBackupIsDue() {
        let schedule = SettingsWebDAVBackupSchedule(calendar: calendar)
        #expect(schedule.isDue(now: date(19, 9), lastSuccess: nil, lastAttempt: nil))
    }

    @Test func runsOncePerCalendarDay() {
        let schedule = SettingsWebDAVBackupSchedule(calendar: calendar)
        #expect(!schedule.isDue(now: date(19, 23), lastSuccess: date(19, 8), lastAttempt: date(19, 8)))
        #expect(schedule.isDue(now: date(20, 0, 5), lastSuccess: date(19, 23, 50), lastAttempt: date(19, 23, 50)))
    }

    @Test func failedAttemptsWaitBeforeRetrying() {
        let schedule = SettingsWebDAVBackupSchedule(calendar: calendar)
        #expect(!schedule.isDue(now: date(19, 9, 30), lastSuccess: date(18, 9), lastAttempt: date(19, 9)))
        #expect(schedule.isDue(now: date(19, 10, 1), lastSuccess: date(18, 9), lastAttempt: date(19, 9)))
    }

    @Test func futureTimestampsFromClockChangesDoNotBlockBackups() {
        let schedule = SettingsWebDAVBackupSchedule(calendar: calendar)
        #expect(schedule.isDue(now: date(19, 9), lastSuccess: date(21, 9), lastAttempt: date(21, 9)))
    }

    @Test func fileNamesAreDatedPerDeviceAndRoundTrip() throws {
        let when = Date(timeIntervalSince1970: 1_797_000_000)
        let name = SettingsWebDAVBackupNaming.fileName(device: "iPhone", installID: "1a2b3c4d", date: when)
        #expect(name.hasPrefix("Enve-Backup_iPhone-1a2b3c4d_"))
        #expect(name.hasSuffix("Z.json"))
        #expect(SettingsWebDAVBackupNaming.date(fromFileName: name) == when)
        #expect(SettingsWebDAVBackupNaming.deviceLabel(fromFileName: name) == "iPhone-1a2b3c4d")

        let later = SettingsWebDAVBackupNaming.fileName(device: "iPhone", installID: "1a2b3c4d", date: when + 1)
        let otherDevice = SettingsWebDAVBackupNaming.fileName(device: "iPad", installID: "9f8e7d6c", date: when)
        #expect(Set([name, later, otherDevice]).count == 3)
    }

    @Test func fileNamesStripPathAndSeparatorCharacters() {
        let name = SettingsWebDAVBackupNaming.fileName(device: "../My_iPad/", installID: "ab_cd", date: .now)
        #expect(!name.contains("/"))
        #expect(name.split(separator: "_").count == 3)
        #expect(SettingsWebDAVBackupNaming.date(fromFileName: name) != nil)
    }

    @Test func unrelatedFilesAreNotBackups() {
        #expect(SettingsWebDAVBackupNaming.date(fromFileName: "Enve Settings.json") == nil)
        #expect(SettingsWebDAVBackupNaming.date(fromFileName: "Enve-Backup_iPhone-1_notadate.json") == nil)
        #expect(SettingsWebDAVBackupNaming.date(fromFileName: "book.epub") == nil)
    }

    @Test func originRequiresSameSchemeHostAndPort() throws {
        let origin = try #require(SettingsWebDAVBackupOrigin(URL(string: "https://Files.Example.test/dav/")!))
        #expect(origin.contains(URL(string: "https://files.example.test:443/dav/Enve%20Backups/a.json")!))
        #expect(!origin.contains(URL(string: "http://files.example.test/dav/a.json")!))
        #expect(!origin.contains(URL(string: "https://files.example.test:8443/dav/a.json")!))
        #expect(!origin.contains(URL(string: "https://other.example.test/dav/a.json")!))
        #expect(SettingsWebDAVBackupOrigin(URL(string: "ftp://files.example.test/")!) == nil)
    }

    @Test func hrefParserReadsMultistatusResponses() {
        let xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/dav/Enve%20Backups/</d:href></d:response>
              <d:response><d:href>
                /dav/Enve%20Backups/Enve-Backup_iPhone-1a2b3c4d_2026-12-19T143005Z.json
              </d:href></d:response>
              <d:response><d:href>https://elsewhere.example.test/x.json</d:href></d:response>
            </d:multistatus>
            """
        let hrefs = WebDAVHrefParser.hrefs(in: Data(xml.utf8))
        #expect(hrefs == [
            "/dav/Enve%20Backups/",
            "/dav/Enve%20Backups/Enve-Backup_iPhone-1a2b3c4d_2026-12-19T143005Z.json",
            "https://elsewhere.example.test/x.json",
        ])
    }

    @Test func hrefParserRejectsMalformedXML() {
        #expect(WebDAVHrefParser.hrefs(in: Data("<d:multistatus".utf8)).isEmpty)
    }

    @Test func downloadedEncryptedBackupUsesTheExistingImportPath() throws {
        let sealed = try EncryptedSettingsBackup.seal(Data("{}".utf8), passphrase: "correct horse battery")
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        let file = try SettingsBackupService.shared.importFile(from: encoder.encode(sealed))
        guard case .encrypted(let backup) = file else {
            Issue.record("Expected an encrypted backup")
            return
        }
        #expect(backup.format == EncryptedSettingsBackup.format)
    }

    @Test func importRejectsUnrelatedData() {
        #expect(throws: SettingsBackupError.self) {
            try SettingsBackupService.shared.importFile(from: Data("not a backup".utf8))
        }
    }
}
