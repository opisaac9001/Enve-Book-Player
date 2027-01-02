import Foundation
import SwiftData

enum BookStoreMigrationPlan: SchemaMigrationPlan {
    static var schemas: [any VersionedSchema.Type] {
        [BookStoreSchemaV1.self, BookStoreSchemaV2.self, BookStoreSchemaV3.self, BookStoreSchemaV4.self]
    }

    static var stages: [MigrationStage] {
        [
            .lightweight(fromVersion: BookStoreSchemaV1.self, toVersion: BookStoreSchemaV2.self),
            .lightweight(fromVersion: BookStoreSchemaV2.self, toVersion: BookStoreSchemaV3.self),
            .lightweight(fromVersion: BookStoreSchemaV3.self, toVersion: BookStoreSchemaV4.self),
        ]
    }
}
