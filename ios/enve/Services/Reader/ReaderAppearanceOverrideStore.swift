#if os(iOS)
import Foundation
import Observation

struct ReaderAppearanceDifference: Identifiable, Equatable {
    let key: String
    let label: String
    let bookValue: String
    let defaultValue: String

    var id: String { key }
}

enum ReaderAppearanceDiff {
    private static let ignoredKeys: Set<String> = ["restReminderIntroShown"]

    static func differences(book: ClassicReaderAppearance, profile: ClassicReaderAppearance) -> [ReaderAppearanceDifference] {
        guard book != profile else { return [] }
        let bookFields = fields(of: book)
        let profileFields = fields(of: profile)
        return Set(bookFields.keys).union(profileFields.keys)
            .subtracting(ignoredKeys)
            .compactMap { key -> ReaderAppearanceDifference? in
                let bookValue = bookFields[key]
                let profileValue = profileFields[key]
                guard bookValue != profileValue else { return nil }
                return ReaderAppearanceDifference(
                    key: key,
                    label: label(for: key),
                    bookValue: display(bookValue),
                    defaultValue: display(profileValue)
                )
            }
            .sorted { $0.label.localizedStandardCompare($1.label) == .orderedAscending }
    }

    private static func fields(of appearance: ClassicReaderAppearance) -> [String: NSObject] {
        guard let data = try? JSONEncoder().encode(appearance),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return [:] }
        return object.compactMapValues { $0 as? NSObject }
    }

    static func label(for key: String) -> String {
        var words = ""
        for character in key {
            if character.isUppercase, !words.isEmpty { words.append(" ") }
            words.append(contentsOf: character.lowercased())
        }
        return words.prefix(1).uppercased() + words.dropFirst()
    }

    private static func display(_ value: NSObject?) -> String {
        switch value {
        case nil, is NSNull:
            return "Not set"
        case let number as NSNumber:
            if CFGetTypeID(number) == CFBooleanGetTypeID() { return number.boolValue ? "On" : "Off" }
            let double = number.doubleValue
            return double.rounded() == double ? String(Int(double)) : String(format: "%.2f", double)
        case let string as NSString:
            return label(for: string as String)
        default:
            return "Custom"
        }
    }
}

/// The profile's default reader look and the books that keep their own.
@MainActor
@Observable
final class ReaderAppearanceOverrideStore {
    private static let overridesKey = "reader.appearance.bookOverrides"

    private let resolveDefaults: () -> UserDefaults
    private var revision = 0

    init(defaults: @escaping () -> UserDefaults) {
        resolveDefaults = defaults
    }

    private var defaults: UserDefaults {
        _ = revision
        return resolveDefaults()
    }

    var profileDefault: ClassicReaderAppearance? {
        ClassicReaderAppearance.stored(defaults: defaults)
    }

    func override(forBook bookID: String) -> ClassicReaderAppearance? {
        overrides[bookID].flatMap { try? JSONDecoder().decode(ClassicReaderAppearance.self, from: $0) }
    }

    func hasOverride(forBook bookID: String) -> Bool {
        overrides[bookID] != nil
    }

    func appearanceToOpen(bookID: String, fallback: ClassicReaderAppearance) -> ClassicReaderAppearance {
        override(forBook: bookID) ?? profileDefault ?? fallback
    }

    func seedDefaultIfNeeded(_ appearance: ClassicReaderAppearance) {
        guard profileDefault == nil else { return }
        storeDefault(appearance)
    }

    func save(_ appearance: ClassicReaderAppearance, forBook bookID: String) {
        if hasOverride(forBook: bookID) {
            useForBook(appearance, bookID: bookID)
        } else {
            storeDefault(appearance)
        }
    }

    func useForBook(_ appearance: ClassicReaderAppearance, bookID: String) {
        var current = overrides
        current[bookID] = try? JSONEncoder().encode(appearance)
        storeOverrides(current)
    }

    func makeDefault(_ appearance: ClassicReaderAppearance, bookID: String) {
        storeDefault(appearance)
        var current = overrides
        current[bookID] = nil
        storeOverrides(current)
    }

    @discardableResult
    func resetBook(_ bookID: String, fallback: ClassicReaderAppearance) -> ClassicReaderAppearance {
        var current = overrides
        current[bookID] = nil
        storeOverrides(current)
        return profileDefault ?? fallback
    }

    private var overrides: [String: Data] {
        defaults.dictionary(forKey: Self.overridesKey)?.compactMapValues { $0 as? Data } ?? [:]
    }

    private func storeDefault(_ appearance: ClassicReaderAppearance) {
        appearance.persist(defaults: resolveDefaults())
        revision += 1
    }

    private func storeOverrides(_ overrides: [String: Data]) {
        resolveDefaults().set(overrides, forKey: Self.overridesKey)
        revision += 1
    }
}
#endif
