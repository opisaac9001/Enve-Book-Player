#if os(iOS)
import Foundation
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared

nonisolated struct SpeechCues: Codable, Equatable, Sendable {
    enum Mode: String, Codable, CaseIterable { case off = "Off", speak = "Speak", pause = "Pause" }
    enum Scope: String, Codable, CaseIterable { case all = "All", single = "Lines", paragraph = "Paragraphs" }
    enum Action: Equatable { case speak(String), pause(Int) }
    struct Passage: Equatable {
        var href: String
        var selector: String?
        var progression: Double?
        var box: String?
        var closes = false
        var single: Bool?
    }

    var boxes = Mode.off
    var opening = "Start of text box"
    var closing = "End of text box"
    var boxPause = 1500
    var breaks = Mode.off
    var line = "Line break"
    var linePause = 1500
    var scope = Scope.all

    var active: Bool { boxes != .off || breaks != .off }

    var validated: Self {
        func duration(_ value: Int) -> Int { (min(5000, max(250, value)) + 125) / 250 * 250 }
        func phrase(_ value: String) -> String {
            var result = ""
            for character in value.prefix(80) {
                guard result.utf16.count + character.utf16.count <= 80 else { break }
                result.append(character.isNewline || character.isWhitespace ? " " : character)
            }
            return result.components(separatedBy: .controlCharacters).joined(separator: " ").trimmingCharacters(in: .whitespaces)
        }
        var copy = self
        copy.opening = phrase(opening)
        copy.closing = phrase(closing)
        copy.line = phrase(line)
        if copy.line.isEmpty { copy.line = "Line break" }
        copy.boxPause = duration(boxPause)
        copy.linePause = duration(linePause)
        return copy
    }

    func before(_ current: Passage, after previous: Passage?) -> [Action] {
        let sameResource = previous?.href == current.href
        let changesBox = !sameResource || previous?.box != current.box
        var result: [Action] = []
        if changesBox {
            if let previous, !previous.closes, previous.box != nil, let cue = action(boxes, closing, boxPause) {
                result.append(cue)
            }
            if current.box != nil, let cue = action(boxes, opening, boxPause) { result.append(cue) }
        }
        guard result.isEmpty, let previous, after(previous) == nil else { return result }
        if sameResource, previous.progression != nil, previous.progression == current.progression { return [] }
        let single = sameResource && (current.single ?? (current.selector != nil && previous.selector == current.selector))
        guard scope == .all || scope == (single ? .single : .paragraph) else { return [] }
        return action(breaks, line, linePause).map { [$0] } ?? []
    }

    func after(_ current: Passage) -> Action? {
        current.closes ? action(boxes, closing, boxPause) : nil
    }

    private func action(_ mode: Mode, _ phrase: String, _ duration: Int) -> Action? {
        switch mode {
        case .off: nil
        case .speak: phrase.isEmpty ? nil : .speak(phrase)
        case .pause: .pause(duration)
        }
    }
}

@MainActor
final class SpeechCueReader {
    var settings = SpeechCues()
    weak var publication: Publication?
    weak var synthesizer: PublicationSpeechSynthesizer?
    var previous: SpeechCues.Passage?
    private var href: String?
    private let markup = SpeechMarkup()

    func passage(for text: String) async -> SpeechCues.Passage? {
        guard settings.active, case .playing(let utterance, _) = synthesizer?.state,
            utterance.text == text else { return nil }
        let locator = utterance.locator
        let resourceHref = locator.href.string
        if href != resourceHref {
            var lines: [SpeechMarkup.Line] = []
            if let resource = publication?.get(locator.href),
               let data = try? await resource.read(range: 0..<UInt64(SpeechMarkup.byteLimit + 1)).get() {
                lines = await Task.detached(priority: .userInitiated) { SpeechMarkup.parse(data) }.value
            }
            guard !Task.isCancelled else { return nil }
            markup.index(lines)
            href = resourceHref
        }
        let selector = locator.locations.cssSelector
        let line = markup.match(text, progression: locator.locations.progression)
        let parts = selector?.components(separatedBy: " > ") ?? []
        let block = parts.firstIndex { $0 == "blockquote" || $0.hasPrefix("blockquote:") || $0.hasPrefix("blockquote.") }
        let fallback = block.map { parts[...$0].joined(separator: ">") }
        return SpeechCues.Passage(
            href: resourceHref, selector: selector, progression: locator.locations.progression,
            box: line?.box.map(String.init) ?? fallback, closes: line?.closes ?? false, single: line?.single
        )
    }

    func reset() {
        href = nil
        previous = nil
        markup.index([])
    }

    func play(
        _ text: String,
        slice: SpokenTextSlice,
        onSpeakRange: @escaping (Range<String.Index>) -> Void,
        render: (SpokenTextSlice, @escaping (Range<String.Index>) -> Void) async -> Result<Void, ReadiumNavigator.TTSError>
    ) async -> Result<Void, ReadiumNavigator.TTSError> {
        let cues = settings
        let current = await passage(for: text)
        guard !Task.isCancelled else { return .success(()) }
        guard let current else { return await render(slice, onSpeakRange) }

        func perform(_ action: SpeechCues.Action) async -> Result<Void, ReadiumNavigator.TTSError> {
            switch action {
            case .speak(let phrase):
                return await render(SpokenTextSlice(original: phrase)) { _ in }
            case .pause(let duration):
                try? await Task.sleep(for: .milliseconds(duration))
                return .success(())
            }
        }

        for cue in cues.before(current, after: previous) {
            if case .failure(let error) = await perform(cue) { return .failure(error) }
            guard !Task.isCancelled else { return .success(()) }
        }
        let result = await render(slice, onSpeakRange)
        guard !Task.isCancelled, case .success = result else { return result }
        if let cue = cues.after(current) {
            if case .failure(let error) = await perform(cue) { return .failure(error) }
        }
        if !Task.isCancelled { previous = current }
        return result
    }
}
#endif
