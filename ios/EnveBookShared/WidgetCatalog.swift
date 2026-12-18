import Foundation
import SQLite3

nonisolated struct WidgetCatalog {
    let url: URL

    static var shared: Self? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: BookWidgetShared.appGroup)
            .map { Self(url: $0.appendingPathComponent("WidgetLibrary.sqlite")) }
    }

    static func normalized(_ string: String) -> String {
        string.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
    }

    func book(id: String) -> WidgetBook? {
        rows("SELECT id,title,author,library,reader,progress,remaining FROM books WHERE id = ?", values: [id]).first
    }

    func search(_ query: String) -> [WidgetBook] {
        let terms = Self.normalized(query).split(whereSeparator: \.isWhitespace).map(String.init)
        let filter = terms.isEmpty ? "" : "WHERE " + terms.map { _ in "instr(terms, ?) > 0" }.joined(separator: " AND ")
        let rank = terms.isEmpty ? "" : "(title = ? COLLATE NOCASE) DESC, "
        let bindings = terms.isEmpty ? [] : terms + [query.trimmingCharacters(in: .whitespacesAndNewlines)]
        return rows("""
            SELECT id, title, author, library, reader, progress, remaining FROM books \(filter)
            ORDER BY \(rank)title COLLATE NOCASE, id LIMIT 100
            """, values: bindings)
    }

    private func rows(_ sql: String, values: [String]) -> [WidgetBook] {
        var db: OpaquePointer?
        defer { sqlite3_close(db) }
        guard sqlite3_open_v2(url.path, &db, SQLITE_OPEN_READONLY, nil) == SQLITE_OK else { return [] }
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        guard sqlite3_prepare_v2(db, sql, -1, &statement, nil) == SQLITE_OK else { return [] }
        for (index, value) in values.enumerated() {
            guard sqlite3_bind_text(statement, Int32(index + 1), value, -1, unsafeBitCast(-1, to: sqlite3_destructor_type.self)) == SQLITE_OK else { return [] }
        }
        func text(_ column: Int32) -> String {
            sqlite3_column_text(statement, column).map { String(cString: $0) } ?? ""
        }
        var books = [WidgetBook]()
        while !Task.isCancelled && sqlite3_step(statement) == SQLITE_ROW {
            let remaining = sqlite3_column_type(statement, 6) == SQLITE_NULL ? nil : sqlite3_column_double(statement, 6)
            books.append(WidgetBook(id: text(0), title: text(1), author: text(2),
                                    isReader: sqlite3_column_int(statement, 4) != 0,
                                    progress: sqlite3_column_double(statement, 5), remaining: remaining,
                                    isPlaying: false, library: text(3)))
        }
        return books
    }
}
