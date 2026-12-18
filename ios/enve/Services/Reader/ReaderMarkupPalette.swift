#if os(iOS)
import Foundation
import SwiftUI
import UIKit

struct ReaderMarkupInk: Codable, Equatable, Hashable, Identifiable, Sendable {
    var hex: String
    var meaning: String

    var id: String { hex.uppercased() }
    var title: String { meaning.isEmpty ? ReaderInkMeaning.label(forHex: hex) : meaning }
    var shapeSymbol: String { ReaderInkMeaning.shapeSymbol(forHex: hex) }
}

@MainActor
struct ReaderMarkupPalette {
    static let limit = 12
    static let meaningLimit = 40
    private static let key = "reader.markup.palette"

    static let standard: [ReaderMarkupInk] = ReaderInkMeaning.allCases.map { ReaderMarkupInk(hex: $0.hex, meaning: $0.title) }

    let defaults: UserDefaults

    var inks: [ReaderMarkupInk] {
        defaults.data(forKey: Self.key).flatMap { try? JSONDecoder().decode([ReaderMarkupInk].self, from: $0) }
            ?? Self.standard
    }

    func label(forHex hex: String) -> String {
        inks.first { $0.id == hex.uppercased() }?.title ?? ReaderInkMeaning.label(forHex: hex)
    }

    @discardableResult
    func add(_ color: UIColor, meaning: String) -> [ReaderMarkupInk] {
        let hex = Self.hex(for: color)
        var updated = inks
        guard updated.count < Self.limit, !updated.contains(where: { $0.id == hex.uppercased() }) else { return updated }
        updated.append(ReaderMarkupInk(hex: hex, meaning: Self.cleanMeaning(meaning)))
        save(updated)
        return updated
    }

    @discardableResult
    func rename(hex: String, meaning: String) -> [ReaderMarkupInk] {
        var updated = inks
        guard let index = updated.firstIndex(where: { $0.id == hex.uppercased() }) else { return updated }
        updated[index].meaning = Self.cleanMeaning(meaning)
        save(updated)
        return updated
    }

    @discardableResult
    func remove(hex: String) -> [ReaderMarkupInk] {
        var updated = inks.filter { $0.id != hex.uppercased() }
        // Highlighting always needs at least one ink.
        if updated.isEmpty { updated = Self.standard }
        save(updated)
        return updated
    }

    @discardableResult
    func move(fromOffsets source: IndexSet, toOffset destination: Int) -> [ReaderMarkupInk] {
        var updated = inks
        updated.move(fromOffsets: source, toOffset: destination)
        save(updated)
        return updated
    }

    @discardableResult
    func reset() -> [ReaderMarkupInk] {
        defaults.removeObject(forKey: Self.key)
        return Self.standard
    }

    static func hex(for color: UIColor) -> String {
        var red: CGFloat = 0
        var green: CGFloat = 0
        var blue: CGFloat = 0
        var alpha: CGFloat = 0
        color.getRed(&red, green: &green, blue: &blue, alpha: &alpha)
        func channel(_ value: CGFloat) -> Int { Int((min(max(value, 0), 1) * 255).rounded()) }
        return String(format: "#%02X%02X%02X", channel(red), channel(green), channel(blue))
    }

    private static func cleanMeaning(_ meaning: String) -> String {
        String(meaning.trimmingCharacters(in: .whitespacesAndNewlines).prefix(meaningLimit))
    }

    private func save(_ inks: [ReaderMarkupInk]) {
        defaults.set(try? JSONEncoder().encode(inks), forKey: Self.key)
    }
}
#endif
