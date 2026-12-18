#if os(iOS)
import Foundation
import SQLite3
import SwiftData

extension SwiftDataBookStore.Worker {
    func widgetBook(id: String, stableID: String?, title: String?) throws -> Book? {
        let sid = stableID ?? ""
        let name = title ?? ""
        let descriptor = FetchDescriptor<BookRecord>(predicate: #Predicate {
            !$0.isHidden && !$0.isDeleted && !$0.isPodcastEpisode &&
                ($0.stableId == sid || $0.title == name)
        })
        return try modelContext.fetch(descriptor).first {
            WidgetBookRouter.key(type: $0.mediaType, uniqueID: $0.uniqueId) == id
        }?.toBook()
    }

    func writeWidgetCatalog(to url: URL, reading: Bool) throws {
        guard let store = modelContainer.configurations.first?.url else { throw CocoaError(.fileReadUnknown) }
        try Self.exportWidgetCatalog(from: store, to: url, reading: reading)
    }

    nonisolated private static func exportWidgetCatalog(from store: URL, to url: URL, reading: Bool) throws {
        // Stream the projection without registering an entire library of SwiftData models.
        var source: OpaquePointer?
        defer { sqlite3_close(source) }
        guard sqlite3_open_v2(store.path, &source, SQLITE_OPEN_READONLY, nil) == SQLITE_OK else {
            throw CocoaError(.fileReadUnknown)
        }
        var rows: OpaquePointer?
        defer { sqlite3_finalize(rows) }
        let select = """
            SELECT ZUNIQUEID, ZMEDIATYPE, ZTITLE, ZAUTHOR, ZLIBRARYNAME, ZNARRATOR, ZSERIES,
                   ZPROGRESSSORTVALUE, ZDURATION, ZISFINISHED
            FROM ZBOOKRECORD
            WHERE ZISDELETED = 0 AND ZISHIDDEN = 0 AND ZISPODCASTEPISODE = 0
              AND ZUNIQUEID <> '' AND ZSTABLEID <> ''
              AND (ZMEDIATYPE = 'audiobook' OR (? AND ZMEDIATYPE = 'ebook'))
            """
        guard sqlite3_prepare_v2(source, select, -1, &rows, nil) == SQLITE_OK,
              sqlite3_bind_int(rows, 1, reading ? 1 : 0) == SQLITE_OK else { throw CocoaError(.fileReadUnknown) }
        var db: OpaquePointer?
        defer { sqlite3_close(db) }
        guard sqlite3_open(url.path, &db) == SQLITE_OK,
              sqlite3_exec(db, """
                BEGIN;
                CREATE TABLE books (id TEXT PRIMARY KEY, title TEXT, author TEXT, library TEXT, terms TEXT,
                                    reader INTEGER, progress REAL, remaining REAL) WITHOUT ROWID;
                """, nil, nil, nil) == SQLITE_OK else { throw CocoaError(.fileWriteUnknown) }
        var insert: OpaquePointer?
        defer { sqlite3_finalize(insert) }
        guard sqlite3_prepare_v2(db, "INSERT OR REPLACE INTO books VALUES (?,?,?,?,?,?,?,?)", -1, &insert, nil) == SQLITE_OK
        else { throw CocoaError(.fileWriteUnknown) }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        func text(_ column: Int32) -> String {
            sqlite3_column_text(rows, column).map { String(cString: $0) } ?? ""
        }
        var status = sqlite3_step(rows)
        while status == SQLITE_ROW {
            try Task.checkCancellation()
            try autoreleasepool {
                let type = text(1)
                let id = WidgetBookRouter.key(type: type, uniqueID: text(0))
                let reader = type == "ebook"
                let terms = WidgetCatalog.normalized((2...6).map { text(Int32($0)) }.joined(separator: " "))
                let progress = sqlite3_column_int(rows, 9) == 1 ? 1 : min(1, max(0, sqlite3_column_double(rows, 7)))
                let duration = sqlite3_column_double(rows, 8)
                sqlite3_reset(insert)
                for (offset, value) in [id, text(2), text(3), text(4), terms].enumerated() {
                    guard sqlite3_bind_text(insert, Int32(offset + 1), value, -1, transient) == SQLITE_OK else {
                        throw CocoaError(.fileWriteUnknown)
                    }
                }
                sqlite3_bind_int(insert, 6, reader ? 1 : 0)
                sqlite3_bind_double(insert, 7, progress)
                if !reader && duration > 0 && duration.isFinite {
                    sqlite3_bind_double(insert, 8, duration * (1 - progress))
                } else {
                    sqlite3_bind_null(insert, 8)
                }
                guard sqlite3_step(insert) == SQLITE_DONE else { throw CocoaError(.fileWriteUnknown) }
            }
            status = sqlite3_step(rows)
        }
        guard status == SQLITE_DONE else { throw CocoaError(.fileReadUnknown) }
        guard sqlite3_exec(db, "COMMIT", nil, nil, nil) == SQLITE_OK else { throw CocoaError(.fileWriteUnknown) }
    }
}
#endif
