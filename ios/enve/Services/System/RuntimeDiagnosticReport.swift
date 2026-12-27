#if os(iOS)
import Foundation
import MetricKit

nonisolated struct RuntimeDiagnosticEvent: Codable, Equatable, Sendable {
    let kind: RuntimeDiagnosticKind
    let occurredAt: Date
    var build: Int?
    var signal: Int?
    var exceptionType: Int?
    var hangSeconds: Double?
    var frames: [RuntimeStackFrame]?
}

nonisolated struct RuntimeStackFrame: Codable, Equatable, Sendable {
    let thread: Int
    let binary: UUID
    let offset: UInt64

    static func legacyFrames(from data: Data) -> [Self] {
        typealias Object = [String: Any]
        guard let root = try? JSONSerialization.jsonObject(with: data) as? Object,
            let threads = (root["callStackTree"] as? Object ?? root)["callStacks"] as? [Object]
        else { return [] }

        var frames: [Self] = []
        let hasAttributedThread = threads.contains { $0["threadAttributed"] as? Bool == true }
        for (index, thread) in threads.enumerated() {
            if hasAttributedThread && thread["threadAttributed"] as? Bool != true { continue }
            collect(
                thread["callStackRootFrames"] as? [Object] ?? [], thread: index, into: &frames,
                children: { $0["subFrames"] as? [Object] ?? [] }
            ) { frame in
                guard let id = frame["binaryUUID"] as? String else { return nil }
                return (frame["binaryName"] as? String, UUID(uuidString: id), frame["offsetIntoBinaryTextSegment"] as? UInt64)
            }
        }
        return frames
    }

    #if compiler(>=6.4)
    @available(iOS 27.0, *)
    static func frames(from tree: CallStackTree) -> [Self] {
        var frames: [Self] = []
        let hasAttributedThread = tree.callStackThreads.contains { $0.threadAttributed == true }
        for (index, thread) in tree.callStackThreads.enumerated() {
            if hasAttributedThread && thread.threadAttributed != true { continue }
            collect(thread.rootFrames, thread: index, into: &frames, children: \.subFrames) { frame in
                (frame.binaryName(from: tree), frame.binaryUUID, frame.offsetIntoBinaryTextSegment)
            }
        }
        return frames
    }
    #endif

    private static func collect<Frames: RandomAccessCollection>(
        _ roots: Frames, thread: Int, into result: inout [Self],
        children: (Frames.Element) -> Frames,
        details: (Frames.Element) -> (String?, UUID?, UInt64?)?
    ) {
        var pending = Array(roots.reversed())
        while result.count < 24, let frame = pending.popLast() {
            pending.append(contentsOf: children(frame).reversed())
            guard let (name, id, offset) = details(frame), let id, let offset,
                name == "enve" || name == "enve.debug.dylib"
            else { continue }
            result.append(Self(thread: thread, binary: id, offset: offset))
        }
    }
}

nonisolated struct RuntimeMetricSummary: Codable, Equatable, Sendable {
    let start: Date
    let end: Date
    var build: Int?
    var peakMemoryMB: Double?
    var foreground: Exits?
    var background: Exits?
    var memoryPressure: Int?
    var taskTimeouts: Int?

    nonisolated struct Exits: Codable, Equatable, Sendable {
        let memoryLimit: Int
        let watchdog: Int
        let abnormal: Int

        var description: String {
            "memory limit \(memoryLimit), watchdog \(watchdog), abnormal \(abnormal)"
        }
    }
}

extension RuntimeDiagnosticsSnapshot {
    var feedbackSummary: String {
        var lines = ["=== MetricKit (report intervals in UTC) ==="]
        for metric in metrics ?? [] {
            var line = "\(metric.start.ISO8601Format()) – \(metric.end.ISO8601Format())"
            if let build = metric.build { line += " build \(build)" }
            if let peak = metric.peakMemoryMB { line += ", peak memory \(peak.formatted(.number.precision(.fractionLength(1)))) MB" }
            if let exits = metric.foreground { line += "\n  Foreground exits: \(exits.description)" }
            if let exits = metric.background { line += "\n  Background exits: \(exits.description)" }
            if let pressure = metric.memoryPressure { line += ", memory pressure \(pressure)" }
            if let timeouts = metric.taskTimeouts { line += ", task timeout \(timeouts)" }
            lines.append(line)
        }
        for event in events.suffix(10) {
            var line = "Report ending \(event.occurredAt.ISO8601Format()) \(event.kind.rawValue)"
            if let build = event.build { line += " build \(build)" }
            if let signal = event.signal { line += " signal \(signal)" }
            if let type = event.exceptionType { line += " exception \(type)" }
            if let duration = event.hangSeconds { line += " duration \(duration)s" }
            for frame in event.frames ?? [] {
                let image = frame.binary.uuidString.replacingOccurrences(of: "-", with: "")
                line += "\n  Thread \(frame.thread) enve [\(image)] +0x\(String(frame.offset, radix: 16))"
            }
            lines.append(line)
        }
        if lines.count == 1 { lines.append("No recent reports available.") }
        return lines.joined(separator: "\n") + "\n"
    }
}
#endif
