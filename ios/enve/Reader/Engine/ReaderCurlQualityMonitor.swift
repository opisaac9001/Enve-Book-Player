import Foundation

// Thermal state and Low Power Mode are read when a curl starts; dropped frames from earlier curls
// decay so one stutter does not degrade every later turn.
@MainActor
final class ReaderCurlQualityMonitor {
    static let shared = ReaderCurlQualityMonitor()

    private(set) var dropRatio: Double = 0

    var level: ReaderCurlQuality {
        let info = ProcessInfo.processInfo
        return ReaderCurlQuality.resolve(thermal: info.thermalState, lowPower: info.isLowPowerModeEnabled, dropRatio: dropRatio)
    }

    func record(dropped: Int, frames: Int) {
        guard frames >= 4 else { return }
        let ratio = Double(min(dropped, frames)) / Double(frames)
        dropRatio = dropRatio * 0.6 + ratio * 0.4
    }

    func reset() {
        dropRatio = 0
    }
}
