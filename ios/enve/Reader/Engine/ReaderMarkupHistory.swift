#if os(iOS)
import Foundation

enum ReaderMarkupEdit: Equatable, Sendable {
    case added(ReaderAnnotation)
    case removed(ReaderAnnotation)
    case changed(before: ReaderAnnotation, after: ReaderAnnotation)

    var annotationID: String {
        switch self {
        case .added(let annotation), .removed(let annotation): annotation.id
        case .changed(_, let after): after.id
        }
    }

    var inverse: ReaderMarkupEdit {
        switch self {
        case .added(let annotation): .removed(annotation)
        case .removed(let annotation): .added(annotation)
        case .changed(let before, let after): .changed(before: after, after: before)
        }
    }
}

struct ReaderMarkupHistory: Equatable, Sendable {
    static let limit = 50

    private(set) var undoStack: [ReaderMarkupEdit] = []
    private(set) var redoStack: [ReaderMarkupEdit] = []

    var canUndo: Bool { !undoStack.isEmpty }
    var canRedo: Bool { !redoStack.isEmpty }

    mutating func record(_ edit: ReaderMarkupEdit) {
        undoStack.append(edit)
        if undoStack.count > Self.limit { undoStack.removeFirst(undoStack.count - Self.limit) }
        redoStack.removeAll()
    }

    /// Returns the edit that must be applied to revert the most recent change.
    mutating func popUndo() -> ReaderMarkupEdit? {
        guard let edit = undoStack.popLast() else { return nil }
        redoStack.append(edit)
        return edit.inverse
    }

    mutating func popRedo() -> ReaderMarkupEdit? {
        guard let edit = redoStack.popLast() else { return nil }
        undoStack.append(edit)
        return edit
    }

    /// Drops the entry most recently moved by `popUndo`/`popRedo` when it could not be applied.
    mutating func discardLastMove(wasUndo: Bool) {
        if wasUndo { _ = redoStack.popLast() } else { _ = undoStack.popLast() }
    }

    mutating func forget(annotationID: String) {
        undoStack.removeAll { $0.annotationID == annotationID }
        redoStack.removeAll { $0.annotationID == annotationID }
    }
}
#endif
