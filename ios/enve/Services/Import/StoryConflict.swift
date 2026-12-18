#if os(iOS)
import Foundation

nonisolated struct StoryConflict: Codable, Equatable, Identifiable, Sendable {
    nonisolated enum Kind: String, Codable, Sendable {
        case story
        case note
        case progress
    }

    var id: String
    var book: String
    var title: String
    var kind: Kind
    var detail: String
    var created: Int64
}
#endif
