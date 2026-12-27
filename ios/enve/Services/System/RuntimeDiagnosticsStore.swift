#if os(iOS)
import Foundation
import MetricKit
import Observation

nonisolated enum RuntimeDiagnosticKind: String, Codable, CaseIterable, Sendable {
    case crash
    case hang
    case cpuException
    case diskWriteException
    case appLaunch
    case memoryException
}

struct RuntimeDiagnosticsSnapshot: Codable, Equatable, Sendable {
    var events: [RuntimeDiagnosticEvent] = []
    var lastMetricReportAt: Date?
    var metrics: [RuntimeMetricSummary]?

    func count(_ kind: RuntimeDiagnosticKind, since date: Date) -> Int {
        events.count { $0.kind == kind && $0.occurredAt >= date }
    }

    func recentIncidentCount(since date: Date) -> Int {
        events.count {
            $0.occurredAt >= date && $0.kind != .appLaunch
        }
    }

    var lastIncidentAt: Date? {
        events.lazy
            .filter { $0.kind != .appLaunch }
            .map(\.occurredAt)
            .max()
    }
}

@MainActor
@Observable
final class RuntimeDiagnosticsStore {
    static let shared = RuntimeDiagnosticsStore()

    private let defaults: UserDefaults
    private let storageKey: String
    private(set) var snapshot: RuntimeDiagnosticsSnapshot

    init(
        defaults: UserDefaults = .standard,
        storageKey: String = "enve.runtimeDiagnostics.v1"
    ) {
        self.defaults = defaults
        self.storageKey = storageKey
        if let data = defaults.data(forKey: storageKey),
            let stored = try? JSONDecoder().decode(RuntimeDiagnosticsSnapshot.self, from: data)
        {
            snapshot = stored
        } else {
            snapshot = RuntimeDiagnosticsSnapshot()
        }
        prune()
    }

    func record(_ events: [RuntimeDiagnosticEvent]) {
        guard !events.isEmpty else { return }
        snapshot.events.append(contentsOf: events)
        prune()
        persist()
    }

    func recordMetricReport(_ metric: RuntimeMetricSummary) {
        snapshot.lastMetricReportAt = max(snapshot.lastMetricReportAt ?? .distantPast, metric.end)
        var metrics = snapshot.metrics ?? []
        metrics.removeAll { $0.start == metric.start && $0.end == metric.end }
        metrics.append(metric)
        snapshot.metrics = metrics
        prune()
        persist()
    }

    private func prune(now: Date = .now) {
        let cutoff = now.addingTimeInterval(-30 * 24 * 60 * 60)
        var events = Array(snapshot.events.filter { $0.occurredAt >= cutoff }.sorted { $0.occurredAt < $1.occurredAt }.suffix(100))
        for index in events.indices.dropLast(10) { events[index].frames = nil }
        snapshot.events = events
        if let metrics = snapshot.metrics {
            snapshot.metrics = Array(metrics.filter { $0.end >= cutoff }.sorted { $0.end < $1.end }.suffix(7))
        }
    }

    private func persist() {
        guard let data = try? JSONEncoder().encode(snapshot) else { return }
        defaults.set(data, forKey: storageKey)
    }
}

@MainActor
final class RuntimeDiagnosticsCollector {
    static let shared = RuntimeDiagnosticsCollector()

    private var reportTasks: [Task<Void, Never>] = []
    private var currentManager: AnyObject?
    private var legacySubscriber: AnyObject?
    private var hasStarted = false

    func start() {
        guard !hasStarted else { return }
        hasStarted = true

        #if compiler(>=6.4)
        if #available(iOS 27.0, *) {
            startCurrentReports()
        } else {
            startLegacyReports()
        }
        #else
        startLegacyReports()
        #endif
    }

    #if compiler(>=6.4)
    @available(iOS 27.0, *)
    private func startCurrentReports() {
        let manager = MetricManager()
        currentManager = manager

        reportTasks.append(
            Task { @MainActor in
                for await report in manager.diagnosticReports {
                    if let event = RuntimeDiagnosticEvent(report) {
                        RuntimeDiagnosticsStore.shared.record([event])
                    }
                }
            }
        )
        reportTasks.append(
            Task { @MainActor in
                for await report in manager.metricReports {
                    RuntimeDiagnosticsStore.shared.recordMetricReport(RuntimeMetricSummary(report))
                }
            }
        )
    }
    #endif

    @available(iOS, introduced: 17.0, obsoleted: 27.0)
    private func startLegacyReports() {
        let subscriber = LegacyRuntimeDiagnosticsSubscriber()
        legacySubscriber = subscriber
        MXMetricManager.shared.add(subscriber)
    }
}

@available(iOS, introduced: 17.0, obsoleted: 27.0)
private nonisolated final class LegacyRuntimeDiagnosticsSubscriber: NSObject, MXMetricManagerSubscriber, Sendable {
    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        for payload in payloads {
            let date = payload.timeStampEnd
            var events: [RuntimeDiagnosticEvent] = []
            for crash in payload.crashDiagnostics ?? [] {
                events.append(RuntimeDiagnosticEvent(
                    kind: .crash, occurredAt: date, build: Int(crash.metaData.applicationBuildVersion),
                    signal: crash.signal?.intValue, exceptionType: crash.exceptionType?.intValue,
                    frames: RuntimeStackFrame.legacyFrames(from: crash.callStackTree.jsonRepresentation())
                ))
            }
            for hang in payload.hangDiagnostics ?? [] {
                events.append(RuntimeDiagnosticEvent(
                    kind: .hang, occurredAt: date, build: Int(hang.metaData.applicationBuildVersion),
                    hangSeconds: hang.hangDuration.converted(to: .seconds).value,
                    frames: RuntimeStackFrame.legacyFrames(from: hang.callStackTree.jsonRepresentation())
                ))
            }
            for (kind, diagnostics): (RuntimeDiagnosticKind, [MXDiagnostic]) in [
                (.cpuException, payload.cpuExceptionDiagnostics ?? []),
                (.diskWriteException, payload.diskWriteExceptionDiagnostics ?? []),
                (.appLaunch, payload.appLaunchDiagnostics ?? []),
            ] {
                for diagnostic in diagnostics {
                    events.append(RuntimeDiagnosticEvent(kind: kind, occurredAt: date, build: Int(diagnostic.metaData.applicationBuildVersion)))
                }
            }
            Task { @MainActor [events] in RuntimeDiagnosticsStore.shared.record(events) }
        }
    }

    func didReceive(_ payloads: [MXMetricPayload]) {
        for payload in payloads {
            var metric = RuntimeMetricSummary(start: payload.timeStampBegin, end: payload.timeStampEnd)
            if !payload.includesMultipleApplicationVersions {
                metric.build = payload.metaData.flatMap { Int($0.applicationBuildVersion) }
            }
            metric.peakMemoryMB = payload.memoryMetrics?.peakMemoryUsage.converted(to: .megabytes).value
            if let exits = payload.applicationExitMetrics {
                let fg = exits.foregroundExitData
                metric.foreground = .init(
                    memoryLimit: Int(fg.cumulativeMemoryResourceLimitExitCount),
                    watchdog: Int(fg.cumulativeAppWatchdogExitCount),
                    abnormal: Int(fg.cumulativeAbnormalExitCount)
                )
                let bg = exits.backgroundExitData
                metric.background = .init(
                    memoryLimit: Int(bg.cumulativeMemoryResourceLimitExitCount),
                    watchdog: Int(bg.cumulativeAppWatchdogExitCount),
                    abnormal: Int(bg.cumulativeAbnormalExitCount)
                )
                metric.memoryPressure = Int(bg.cumulativeMemoryPressureExitCount)
                metric.taskTimeouts = Int(bg.cumulativeBackgroundTaskAssertionTimeoutExitCount)
            }
            Task { @MainActor [metric] in RuntimeDiagnosticsStore.shared.recordMetricReport(metric) }
        }
    }
}

#if compiler(>=6.4)
@available(iOS 27.0, *)
extension RuntimeDiagnosticEvent {
    init?(_ report: DiagnosticReport) {
        let date = report.timeRange.end
        let build = Int(report.environment.applicationBuildVersion)
        switch report.result {
        case .crash(let crash):
            self.init(
                kind: .crash, occurredAt: date, build: build,
                signal: crash.signal, exceptionType: crash.exceptionType,
                frames: RuntimeStackFrame.frames(from: crash.callStackTree)
            )
        case .hang(let hang):
            self.init(
                kind: .hang, occurredAt: date, build: build,
                hangSeconds: hang.hangDuration.converted(to: .seconds).value,
                frames: RuntimeStackFrame.frames(from: hang.callStackTree)
            )
        case .cpuException: self.init(kind: .cpuException, occurredAt: date, build: build)
        case .diskWriteException: self.init(kind: .diskWriteException, occurredAt: date, build: build)
        case .appLaunch: self.init(kind: .appLaunch, occurredAt: date, build: build)
        case .memoryException(let memory):
            self.init(kind: .memoryException, occurredAt: date, build: build, frames: RuntimeStackFrame.frames(from: memory.callStackTree))
        @unknown default: return nil
        }
    }
}

@available(iOS 27.0, *)
extension RuntimeMetricSummary {
    init(_ report: MetricReport) {
        self.init(start: report.timeRange.start, end: report.timeRange.end)
        if let environment = report.environment, !environment.includesMultipleApplicationVersions {
            build = Int(environment.applicationBuildVersion)
        }
        for value in report.intervalEntries.fullDayEntry.values {
            switch value {
            case .peakMemory(let peak):
                peakMemoryMB = peak.value.converted(to: .megabytes).value
            case .foregroundTermination(let exits):
                foreground = Exits(
                    memoryLimit: exits.memoryLimitTerminationCount,
                    watchdog: exits.watchdogTerminationCount,
                    abnormal: exits.abnormalTerminationCount
                )
            case .backgroundTermination(let exits):
                background = Exits(
                    memoryLimit: exits.memoryLimitTerminationCount,
                    watchdog: exits.watchdogTerminationCount,
                    abnormal: exits.abnormalTerminationCount
                )
                memoryPressure = exits.systemPressureTerminationCount
                taskTimeouts = exits.taskTimeoutTerminationCount
            default: continue
            }
        }
    }
}
#endif
#endif
