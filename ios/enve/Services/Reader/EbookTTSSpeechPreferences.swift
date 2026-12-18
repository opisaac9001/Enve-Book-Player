#if !os(tvOS)
import Foundation

nonisolated struct EbookTTSSpeechPreferences: Codable, Equatable, Sendable {
    static let sentencePauseRange: ClosedRange<Double> = 0...1.5
    static let ellipsisPauseRange: ClosedRange<Double> = 0...2
    static let bufferRange: ClosedRange<Int> = 1...8
    private static let defaultsKey = "ebookTTS.speechPreferences"

    var sentencePause: Double = 0
    var ellipsisPause: Double = 0
    var neuralBuffer = 3
    var preservesPitch = true

    var validated: Self {
        var result = self
        result.sentencePause = Self.clamp(sentencePause, to: Self.sentencePauseRange)
        result.ellipsisPause = Self.clamp(ellipsisPause, to: Self.ellipsisPauseRange)
        result.neuralBuffer = min(max(neuralBuffer, Self.bufferRange.lowerBound), Self.bufferRange.upperBound)
        return result
    }

    static func load(from defaults: UserDefaults) -> Self {
        guard let data = defaults.data(forKey: defaultsKey),
            let stored = try? JSONDecoder().decode(Self.self, from: data)
        else { return Self() }
        return stored.validated
    }

    func save(to defaults: UserDefaults) {
        defaults.set(try? JSONEncoder().encode(validated), forKey: Self.defaultsKey)
    }

    private static func clamp(_ value: Double, to range: ClosedRange<Double>) -> Double {
        value.isFinite ? min(max(value, range.lowerBound), range.upperBound) : range.lowerBound
    }
}

nonisolated enum SpeechPausePlan {
    struct Pause: Equatable, Sendable {
        /// Character offset where speech resumes after the pause.
        let offset: Int
        let duration: TimeInterval
    }

    private static let trailingClosers = CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "\"'”’)]»"))
    private static let midSentenceEllipsis = try! NSRegularExpression(pattern: #"(?:\.\.\.|…)\s+(?=\p{L})"#)

    static func pauses(in text: String, sentence: TimeInterval, ellipsis: TimeInterval) -> [Pause] {
        guard sentence > 0 || ellipsis > 0 else { return [] }
        let length = text.count
        var durations: [Int: TimeInterval] = [:]
        func add(_ index: String.Index, _ duration: TimeInterval) {
            let offset = text.distance(from: text.startIndex, to: index)
            guard duration > 0, offset > 0, offset < length else { return }
            durations[offset] = max(durations[offset] ?? 0, duration)
        }
        text.enumerateSubstrings(
            in: text.startIndex..<text.endIndex,
            options: [.bySentences, .substringNotRequired]
        ) { _, range, enclosing, _ in
            let body = text[range].trimmingCharacters(in: trailingClosers)
            add(enclosing.upperBound, body.hasSuffix("...") || body.hasSuffix("…") ? ellipsis : sentence)
        }
        for match in midSentenceEllipsis.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
            if let range = Range(match.range, in: text) { add(range.upperBound, ellipsis) }
        }
        return durations.sorted { $0.key < $1.key }.map { Pause(offset: $0.key, duration: $0.value) }
    }

    static func chunkEnd(after offset: Int, in pauses: [Pause], length: Int) -> Int {
        pauses.first { $0.offset > offset }?.offset ?? length
    }
}

nonisolated enum NeuralTTSPauseInserter {
    /// Neural engines return one buffer per passage, so each pause is snapped to the quietest nearby window.
    static func insert(
        _ pauses: [SpeechPausePlan.Pause],
        into samples: [Float],
        characterCount: Int,
        sampleRate: Double
    ) -> [Float] {
        guard !pauses.isEmpty, !samples.isEmpty, characterCount > 0 else { return samples }
        let window = max(1, Int(sampleRate * 0.01))
        let reach = Int(sampleRate * 0.3)
        var output: [Float] = []
        output.reserveCapacity(samples.count + pauses.reduce(0) { $0 + Int($1.duration * sampleRate) })
        var cursor = 0
        for pause in pauses {
            let estimate = Int(Double(samples.count) * Double(pause.offset) / Double(characterCount))
            let cut = quietestPoint(in: samples, near: estimate, reach: reach, window: window, after: cursor)
            guard cut > cursor, cut < samples.count else { continue }
            output += samples[cursor..<cut]
            output += repeatElement(0, count: Int(pause.duration * sampleRate))
            cursor = cut
        }
        output += samples[cursor...]
        return output
    }

    private static func quietestPoint(in samples: [Float], near estimate: Int, reach: Int, window: Int, after cursor: Int) -> Int {
        let lower = max(cursor + 1, estimate - reach)
        let upper = min(samples.count - window, estimate + reach)
        guard lower < upper else { return estimate }
        var best = lower
        var bestEnergy = Float.infinity
        for start in stride(from: lower, to: upper, by: window) {
            var energy: Float = 0
            for index in start..<(start + window) { energy += abs(samples[index]) }
            if energy < bestEnergy {
                bestEnergy = energy
                best = start
            }
        }
        return best + window / 2
    }
}
#endif
