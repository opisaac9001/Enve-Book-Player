#if os(iOS)
import Foundation
import MetricKit
import Pulse
import Testing

@testable import enve

@MainActor
struct RuntimeDiagnosticsStoreTests {
    private let image = "C4A44A77-B80D-4580-8A96-0EDA73B9A17E"

    @Test func restoresPreviousCountsAndBoundsRetainedDetails() throws {
        let suiteName = "RuntimeDiagnosticsStoreTests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let date = Date.now.addingTimeInterval(-60)
        let old = """
            {"events":[{"kind":"hang","occurredAt":\(date.timeIntervalSinceReferenceDate)}]}
            """
        defaults.set(Data(old.utf8), forKey: "runtime")
        let store = RuntimeDiagnosticsStore(defaults: defaults, storageKey: "runtime")
        store.record([.init(kind: .hang, occurredAt: date), .init(kind: .crash, occurredAt: date)])
        #expect(store.snapshot.count(.hang, since: .distantPast) == 2)
        #expect(store.snapshot.count(.crash, since: .distantPast) == 1)
        #expect(store.snapshot.recentIncidentCount(since: .distantPast) == 3)
        #expect(store.snapshot.lastIncidentAt == date)

        let frame = RuntimeStackFrame(thread: 0, binary: UUID(), offset: 42)
        store.record(Array(repeating: .init(kind: .crash, occurredAt: date, frames: [frame]), count: 105))
        for day in 0...8 {
            let end = date.addingTimeInterval(-86400 * Double(day))
            let metric = RuntimeMetricSummary(start: end.addingTimeInterval(-86400), end: end)
            store.recordMetricReport(metric)
            store.recordMetricReport(metric)
        }
        #expect(store.snapshot.events.count == 100)
        #expect(store.snapshot.events.compactMap(\.frames).count == 10)
        #expect(store.snapshot.metrics?.count == 7)
        #expect(store.snapshot.metrics?.first?.end == date.addingTimeInterval(-6 * 86400))
        #expect(store.snapshot.lastMetricReportAt == date)
        let restored = RuntimeDiagnosticsStore(defaults: defaults, storageKey: "runtime")
        #expect(restored.snapshot == store.snapshot)
    }

    @Test func legacyStackUsesOnlyAttributedEnveOffsets() throws {
        let app = #"{"binaryName":"enve","binaryUUID":"\#(image)","offsetIntoBinaryTextSegment":342}"#
        let tree = """
            {"callStackTree":{"callStacks":[
              {"threadAttributed":false,"callStackRootFrames":[\(app)]},
              {"threadAttributed":true,"callStackRootFrames":[
                {"binaryName":"Other","binaryUUID":"\(image)","offsetIntoBinaryTextSegment":11,"subFrames":[\(app)]}
              ]}
            ]}}
            """
        let binary = try #require(UUID(uuidString: image))
        #expect(RuntimeStackFrame.legacyFrames(from: Data(tree.utf8)) == [.init(thread: 1, binary: binary, offset: 342)])
        let roots = Array(repeating: app, count: 50).joined(separator: ",")
        let sampled = #"{"callStacks":[{"callStackRootFrames":[\#(roots)]}]}"#
        #expect(RuntimeStackFrame.legacyFrames(from: Data(sampled.utf8)).count == 24)
        #expect(RuntimeStackFrame.legacyFrames(from: Data("bad input".utf8)).isEmpty)
    }

    @Test func exportsDebugDetailsWithoutAddingExitsToIncidentCounts() throws {
        let suiteName = "RuntimeDiagnosticsStoreTests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let store = RuntimeDiagnosticsStore(defaults: defaults)
        let logs = try LoggerStore(
            storeURL: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
            options: [.inMemory]
        )
        let collector = FeedbackCollector(store: logs, diagnostics: store)
        #expect(store.snapshot.feedbackSummary.contains("No recent reports"))
        let date = Date.now
        store.recordMetricReport(.init(
            start: date.addingTimeInterval(-86400), end: date, build: 375, peakMemoryMB: 512,
            foreground: .init(memoryLimit: 1, watchdog: 2, abnormal: 0),
            background: .init(memoryLimit: 0, watchdog: 1, abnormal: 1), memoryPressure: 4, taskTimeouts: 3
        ))
        let frame = RuntimeStackFrame(thread: 0, binary: try #require(UUID(uuidString: image)), offset: 342)
        store.record([
            .init(kind: .hang, occurredAt: date, build: 375, hangSeconds: 1.5),
            .init(kind: .crash, occurredAt: date, build: 375, signal: 11, frames: [frame]),
            .init(kind: .crash, occurredAt: date.addingTimeInterval(-31 * 86400), build: 300),
        ])
        let report = DiagnosticLogSanitizer.sanitize(collector.generateDebugReport(userMessage: "Sync stopped"))
        #expect(store.snapshot.recentIncidentCount(since: .distantPast) == 2)
        #expect(report.contains("peak memory 512"))
        #expect(report.contains("Foreground exits: memory limit 1, watchdog 2"))
        #expect(report.contains("memory pressure 4, task timeout 3"))
        #expect(report.contains("hang build 375 duration 1.5s"))
        #expect(report.contains("crash build 375 signal 11"))
        #expect(report.contains("C4A44A77B80D45808A960EDA73B9A17E] +0x156"))
        #expect(!report.contains("build 300"))
    }

    #if compiler(>=6.4)
    @Test @available(iOS 27.0, *)
    func extractsTypedReportsWithoutStoringRawMetadata() throws {
        let diagnostic = """
            {
              "timeRange":{"begin":1234,"end":86400},
              "environment":{
                "regionFormat":"US","osVersion":{"platform":"iOS","number":"27.0","buildNumber":"123"},
                "deviceType":"test","platformArchitecture":"arm64","lowPowerModeEnabled":false,
                "isTestFlightApp":true,"applicationVersion":"1.2.91","applicationBuildVersion":"378",
                "bundleIdentifier":"com.enve.enve","states":[],"signpostData":[]
              },
              "crashDiagnostic":{
                "signal":11,"exceptionType":1,"virtualMemoryRegionInfo":"sensitive fixture",
                "callStackTree":{
                  "callStackPerThread":true,"binaryInfo":[{"uuid":"\(image)","name":"enve"}],
                  "callStackThreads":[{"threadAttributed":true,"rootFrames":[
                    {"binaryUUID":"\(image)","offsetIntoBinaryTextSegment":342,"subFrames":[]}
                  ]}]
                }
              }
            }
            """
        let decoded = try JSONDecoder().decode(DiagnosticReport.self, from: Data(diagnostic.utf8))
        let event = try #require(RuntimeDiagnosticEvent(decoded))
        #expect(event.kind == .crash)
        #expect(event.signal == 11)
        #expect(event.exceptionType == 1)
        #expect(event.build == 378)
        #expect(event.frames?.first?.offset == 342)
        let saved = try JSONEncoder().encode(event)
        #expect(!String(decoding: saved, as: UTF8.self).contains("sensitive fixture"))

        let daily = """
            {"timeRange":{"begin":1234,"end":86400},"stateEntries":[],"intervalEntries":[
              {"states":[],"duration":{"value":86400,"unit":"s"},"values":[
                {"foregroundTerminationMetric":{"normalTerminationCount":0,"memoryLimitTerminationCount":2,
                  "badAccessTerminationCount":0,"abnormalTerminationCount":1,"illegalInstructionTerminationCount":0,
                  "watchdogTerminationCount":3}}
              ]}
            ]}
            """
        let metric = try RuntimeMetricSummary(JSONDecoder().decode(MetricReport.self, from: Data(daily.utf8)))
        #expect(metric.foreground == .init(memoryLimit: 2, watchdog: 3, abnormal: 1))
        #expect(metric.background == nil)
    }
    #endif
}
#endif
