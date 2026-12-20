import Foundation

struct PeekModeStore {
    let defaults: UserDefaults

    static func supports(_ book: Book) -> Bool {
        let format = book.ebookFormat ?? book.ebookFileURL?.pathExtension ?? "epub"
        return book.mediaType == .ebook && !book.isComic && !book.hasEPUB3MediaOverlay
            && book.source != .storyteller && format.lowercased() == "epub"
    }

    func key(for book: Book) -> String {
        "reader.peek." + book.uniqueId
    }

    func isPeeking(_ book: Book) -> Bool {
        Self.supports(book) && defaults.bool(forKey: key(for: book))
    }

    func track(_ book: Book) {
        defaults.removeObject(forKey: key(for: book))
    }
}
