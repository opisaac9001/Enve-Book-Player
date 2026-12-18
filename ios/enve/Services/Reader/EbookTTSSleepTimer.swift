#if os(iOS)
import Foundation

nonisolated struct EbookTTSSleepTimer: Equatable, Sendable {
    enum Mode: Hashable, Sendable {
        case endOfParagraph
        case chapters(Int)

        static let chapterRange = 1...10

        var title: String {
            switch self {
            case .endOfParagraph: "End of paragraph"
            case .chapters(1): "End of chapter"
            case .chapters(let count): "After \(count) chapters"
            }
        }
    }

    let mode: Mode
    private var paragraphsAllowed: Int
    private var chaptersRemaining: Int
    private var currentHref: String?
    private var currentParagraphKey: String?

    init(mode: Mode, currentHref: String?, currentParagraphKey: String?) {
        self.mode = mode
        self.currentHref = currentHref
        self.currentParagraphKey = currentParagraphKey
        switch mode {
        case .endOfParagraph:
            paragraphsAllowed = currentParagraphKey == nil ? 1 : 0
            chaptersRemaining = 0
        case .chapters(let count):
            paragraphsAllowed = 0
            chaptersRemaining = min(max(count, Mode.chapterRange.lowerBound), Mode.chapterRange.upperBound)
        }
    }

    var chaptersLeft: Int? {
        if case .chapters = mode { chaptersRemaining } else { nil }
    }

    mutating func shouldPause(beforeParagraph key: String, in href: String) -> Bool {
        // A rebuilt synthesizer restarts the paragraph it was speaking; that is not a new boundary.
        guard key != currentParagraphKey else { return false }
        currentParagraphKey = key
        switch mode {
        case .endOfParagraph:
            guard paragraphsAllowed == 0 else {
                paragraphsAllowed -= 1
                currentHref = href
                return false
            }
            return true
        case .chapters:
            defer { currentHref = href }
            guard let currentHref, currentHref != href else { return false }
            chaptersRemaining -= 1
            return chaptersRemaining <= 0
        }
    }
}
#endif
