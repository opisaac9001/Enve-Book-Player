import AVFoundation
import Foundation

nonisolated enum ReaderPaperSoundCadence {
    struct Shape: Equatable, Sendable {
        let volume: Double
        let rate: Float
    }

    /// Quick successive turns sound lighter and brisker; an unhurried turn keeps the full rustle.
    static func pageTurn(sincePrevious interval: Duration?) -> Shape {
        guard let interval else { return Shape(volume: 1, rate: 1) }
        let seconds = Double(interval.components.seconds) + Double(interval.components.attoseconds) / 1e18
        let briskness = min(1, max(0, (1.2 - seconds) / 1.0))
        return Shape(volume: 1 - 0.45 * briskness, rate: Float(1 + 0.3 * briskness))
    }

    /// Speed is strip travel per second, where 1.2 strips a second is the fastest riffle.
    static func riffle(speed: Double) -> Shape {
        let normalized = min(1, max(0, speed / 1.2))
        return Shape(volume: 0.35 + 0.65 * normalized, rate: Float(0.8 + 0.7 * normalized))
    }
}

@MainActor
final class ReaderPaperSoundPlayer {
    static let shared = ReaderPaperSoundPlayer()

    enum Availability: Equatable {
        case available, sessionIgnoresSilentSwitch, otherAudioPlaying
    }

    private let store = ReaderPaperSoundStore.shared
    private lazy var turnClips = (1...3).map { ReaderPaperSoundSynth.pageTurn(seed: UInt64($0)) }
    private lazy var riffleClips = (1...4).map { ReaderPaperSoundSynth.riffle(seed: UInt64($0) &* 7919) }
    private var voices: [AVAudioPlayer] = []
    private var lastRiffle = ContinuousClock.now
    private var lastTurn: ContinuousClock.Instant?
    private var travelled = 0.0

    func pageTurn() {
        guard store.pageTurnEnabled else { return }
        let now = ContinuousClock.now
        let shape = ReaderPaperSoundCadence.pageTurn(sincePrevious: lastTurn.map { $0.duration(to: now) })
        lastTurn = now
        play(turnClips, volume: store.pageTurnVolume * shape.volume, rate: shape.rate * .random(in: 0.96...1.04))
    }

    func riffle(travel: Double) {
        guard store.riffleEnabled else { return }
        travelled += travel
        let elapsed = lastRiffle.duration(to: .now)
        guard elapsed >= .milliseconds(70), travelled > 0.002 else { return }
        let seconds = Double(elapsed.components.seconds) + Double(elapsed.components.attoseconds) / 1e18
        let shape = ReaderPaperSoundCadence.riffle(speed: travelled / seconds)
        travelled = 0
        lastRiffle = .now
        play(riffleClips, volume: store.riffleVolume * shape.volume, rate: shape.rate)
    }

    func preview(riffle: Bool) {
        if riffle {
            play(riffleClips, volume: store.riffleVolume, rate: 1.1)
        } else {
            play(turnClips, volume: store.pageTurnVolume, rate: 1)
        }
    }

    // Only ambient categories obey the Ring/Silent switch; the session is never reconfigured here.
    var availability: Availability {
        let session = AVAudioSession.sharedInstance()
        guard [.ambient, .soloAmbient].contains(session.category) else { return .sessionIgnoresSilentSwitch }
        return session.secondaryAudioShouldBeSilencedHint ? .otherAudioPlaying : .available
    }

    private func play(_ clips: [Data], volume: Double, rate: Float) {
        guard volume > 0, availability == .available, let clip = clips.randomElement() else { return }
        voices.removeAll { !$0.isPlaying }
        guard voices.count < 4, let player = try? AVAudioPlayer(data: clip) else { return }
        player.enableRate = true
        player.rate = rate
        player.volume = Float(volume)
        player.play()
        voices.append(player)
    }
}

nonisolated enum ReaderPaperSoundSynth {
    private static let sampleRate = 22_050

    static func pageTurn(seed: UInt64) -> Data {
        var noise = Noise(state: seed)
        let count = Int(Double(sampleRate) * 0.34)
        let flapAt = 0.68 + noise.next() * 0.06
        var low = 0.0
        var band = 0.0
        let samples = (0..<count).map { index -> Double in
            let t = Double(index) / Double(count)
            let n = noise.next()
            low += (0.06 + 0.3 * sin(.pi * t)) * (n - low)
            band += 0.5 * (n - low - band)
            let swish = sin(.pi * pow(t, 0.7)) * pow(1 - t, 1.6)
            let flap = t > flapAt ? exp(-(t - flapAt) * 55) : 0
            return band * swish * 0.6 + low * flap * 1.5
        }
        return wav(samples)
    }

    static func riffle(seed: UInt64) -> Data {
        var noise = Noise(state: seed)
        let count = Int(Double(sampleRate) * 0.12)
        let flicks = (0..<4).map { Double($0) * 0.026 + abs(noise.next()) * 0.008 }
        var low = 0.0
        let samples = (0..<count).map { index -> Double in
            let s = Double(index) / Double(sampleRate)
            let n = noise.next()
            low += 0.18 * (n - low)
            let envelope = flicks.reduce(0) { s >= $1 ? $0 + exp(-(s - $1) / 0.007) : $0 }
            return (n - low) * envelope
        }
        return wav(samples)
    }

    private static func wav(_ samples: [Double]) -> Data {
        let peak = max(samples.map(abs).max() ?? 1, 0.0001)
        var data = Data()
        func put<T: FixedWidthInteger>(_ value: T) {
            withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) }
        }
        let bytes = UInt32(samples.count * 2)
        data.append(contentsOf: Array("RIFF".utf8)); put(36 + bytes)
        data.append(contentsOf: Array("WAVEfmt ".utf8)); put(UInt32(16))
        put(UInt16(1)); put(UInt16(1)); put(UInt32(sampleRate)); put(UInt32(sampleRate * 2))
        put(UInt16(2)); put(UInt16(16))
        data.append(contentsOf: Array("data".utf8)); put(bytes)
        for sample in samples {
            put(Int16(max(-1, min(1, sample / peak * 0.8)) * 32_767))
        }
        return data
    }

    private struct Noise {
        var state: UInt64

        mutating func next() -> Double {
            state &+= 0x9E37_79B9_7F4A_7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            z ^= z >> 31
            return Double(z >> 11) / Double(1 << 53) * 2 - 1
        }
    }
}
