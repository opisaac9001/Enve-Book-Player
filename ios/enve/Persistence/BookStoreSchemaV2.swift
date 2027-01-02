import Foundation
import SwiftData

enum BookStoreSchemaV2: VersionedSchema {
    static var versionIdentifier: Schema.Version { Schema.Version(2, 0, 0) }

    static var versionString: String { "2.0.0" }

    static var models: [any PersistentModel.Type] {
        [
            BookStoreSchemaV3.BookRecord.self,
            MediaProgressRecord.self,
            LinkedBookPairRecord.self,
            BookmarkRecord.self,
            AnnotationRecord.self,
            ChapterCacheRecord.self,
            VocabEntryRecord.self,
            LibrarySyncCursor.self,
        ]
    }

    @Model
    final class VocabEntryRecord {
        var id: String = ""
        var bookStableId: String = ""
        var word: String = ""
        var sentence: String = ""
        var sentenceBefore: String = ""
        var sentenceAfter: String = ""
        var locator: String?
        var position: Double = 0
        var chapterTitle: String?
        var definitionSnapshot: String?
        var userNote: String?
        var lookedUpAt: Date = Date()
        var tags: String = ""
        var sourceLanguage: String?

        var studyBox: Int = 0
        var nextReviewAt: Date?
        var lastReviewedAt: Date?
        var reviewStreak: Int = 0

        init() {}
    }
}
