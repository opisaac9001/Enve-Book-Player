import CoreGraphics
import Foundation

// `.standard` reproduces the untuned curl exactly; every factor below is 1 at the defaults.
nonisolated struct ReaderCurlTuning: Equatable, Sendable {
    static let speedRange: ClosedRange<Double> = 0.5...2
    static let unitRange: ClosedRange<Double> = 0...1
    static let sensitivityRange: ClosedRange<Double> = 0.5...1.5

    var speed: Double
    var stiffness: Double
    var dragSensitivity: Double
    var cornerLift: Double
    var haptics: Bool
    var reverseTexture: Bool
    var fingerShadow: Bool

    static let standard = ReaderCurlTuning()

    init(
        speed: Double = 1, stiffness: Double = 0.5, dragSensitivity: Double = 1, cornerLift: Double = 0.5,
        haptics: Bool = false, reverseTexture: Bool = true, fingerShadow: Bool = true
    ) {
        self.speed = speed.clamped(to: Self.speedRange)
        self.stiffness = stiffness.clamped(to: Self.unitRange)
        self.dragSensitivity = dragSensitivity.clamped(to: Self.sensitivityRange)
        self.cornerLift = cornerLift.clamped(to: Self.unitRange)
        self.haptics = haptics
        self.reverseTexture = reverseTexture
        self.fingerShadow = fingerShadow
    }

    // Stiff paper settles quicker; soft paper lingers.
    var durationScale: CGFloat { CGFloat((1 + (0.5 - stiffness) * 0.3) / speed) }

    var liftScale: CGFloat { CGFloat((0.4 + 1.2 * cornerLift) * (1 + (0.5 - stiffness) * 0.4)) }

    var rollScale: CGFloat { CGFloat(1 + (0.5 - stiffness) * 0.6) }

    var trackingScale: CGFloat { CGFloat(dragSensitivity) }
}

nonisolated enum ReaderCurlQuality: Int, Comparable, Sendable {
    case full, reduced, minimal

    static func < (lhs: Self, rhs: Self) -> Bool { lhs.rawValue < rhs.rawValue }

    static func resolve(thermal: ProcessInfo.ThermalState, lowPower: Bool, dropRatio: Double) -> ReaderCurlQuality {
        var level: ReaderCurlQuality = .full
        switch thermal {
        case .critical: level = .minimal
        case .serious: level = .reduced
        default: break
        }
        if lowPower { level = max(level, .reduced) }
        if dropRatio > 0.45 {
            level = .minimal
        } else if dropRatio > 0.2 {
            level = max(level, .reduced)
        }
        return level
    }

    var drawsShadows: Bool { self == .full }
    var drawsTexture: Bool { self == .full }
    var drawsRollShade: Bool { self != .minimal }
    var durationScale: CGFloat { self == .minimal ? 0.8 : 1 }

    var frameRate: ReaderCurlFrameRate {
        switch self {
        case .full: ReaderCurlFrameRate(minimum: 60, maximum: 120, preferred: 120)
        case .reduced: ReaderCurlFrameRate(minimum: 60, maximum: 60, preferred: 60)
        case .minimal: ReaderCurlFrameRate(minimum: 30, maximum: 60, preferred: 60)
        }
    }
}

nonisolated struct ReaderCurlFrameRate: Equatable, Sendable {
    let minimum: Float
    let maximum: Float
    let preferred: Float
}

// Shortens each curl while turns arrive back to back so a run of taps or flicks never queues behind animation.
nonisolated struct ReaderCurlCadence: Sendable {
    static let window: Double = 0.7
    static let floor: CGFloat = 0.45

    private var last: Double?
    private(set) var streak = 0

    mutating func pace(at time: Double) -> CGFloat {
        if let last, time - last < Self.window, time >= last {
            streak += 1
        } else {
            streak = 0
        }
        last = time
        return max(Self.floor, pow(0.78, CGFloat(streak)))
    }
}

private extension Double {
    nonisolated func clamped(to range: ClosedRange<Double>) -> Double {
        isFinite ? Swift.min(Swift.max(self, range.lowerBound), range.upperBound) : range.lowerBound
    }
}
