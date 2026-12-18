import Foundation
import SwiftData

enum BookStoreSchemaV3: VersionedSchema {
    static var versionIdentifier: Schema.Version { Schema.Version(3, 0, 0) }

    static var versionString: String { "3.0.0" }

    static var models: [any PersistentModel.Type] {
        [
            BookRecord.self,
            MediaProgressRecord.self,
            LinkedBookPairRecord.self,
            BookmarkRecord.self,
            AnnotationRecord.self,
            ChapterCacheRecord.self,
            VocabEntryRecord.self,
            LibrarySyncCursor.self,
        ]
    }
}
