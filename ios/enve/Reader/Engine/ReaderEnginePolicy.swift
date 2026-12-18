import Foundation

/// `.foliate` survives only as a value in persisted checkpoints and locator JSON written
/// before the Foliate engine was removed; the runtime renders exclusively through Readium.
enum ReaderEngineKind: String, Codable, Sendable {
    case readium
    case foliate
}
