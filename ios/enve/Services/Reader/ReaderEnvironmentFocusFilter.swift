#if os(iOS)
import AppIntents
import Foundation

enum ReaderEnvironmentFocusSignal {
    // Focus is device-wide, so the filter's choice lives outside profile storage.
    private static let storageKey = "reader.environment.focusFilter.v1"

    static func current(defaults: UserDefaults = .standard) -> ReaderEnvironment? {
        defaults.string(forKey: storageKey).flatMap(ReaderEnvironment.init(rawValue:))
    }

    static func store(_ environment: ReaderEnvironment?, defaults: UserDefaults = .standard) {
        defaults.set(environment?.rawValue, forKey: storageKey)
    }
}

enum ReaderEnvironmentFocusChoice: String, AppEnum {
    case bedtime, daylight, oled, focus, study, oneHanded, comfort, eink

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Reading Environment"
    static let caseDisplayRepresentations: [ReaderEnvironmentFocusChoice: DisplayRepresentation] = [
        .bedtime: "Bedtime",
        .daylight: "Daylight",
        .oled: "OLED",
        .focus: "Focus",
        .study: "Study",
        .oneHanded: "One-Handed",
        .comfort: "Comfort",
        .eink: "E-Ink",
    ]
}

struct ReaderEnvironmentFocusFilter: SetFocusFilterIntent {
    static let title: LocalizedStringResource = "Reading Environment"
    static let description: IntentDescription? = IntentDescription(
        "Choose how Enve's reader looks while this Focus is on. Turn on Follow iOS Focus in the reader's Environment settings."
    )

    @Parameter(title: "Environment")
    var environment: ReaderEnvironmentFocusChoice?

    var displayRepresentation: DisplayRepresentation {
        let label = environment.flatMap { ReaderEnvironment(rawValue: $0.rawValue)?.label }
        return DisplayRepresentation(title: LocalizedStringResource(stringLiteral: label.map { "Reader: \($0)" } ?? "Reader unchanged"))
    }

    func perform() async throws -> some IntentResult {
        await ReaderEnvironmentFocusSignal.store(environment.flatMap { ReaderEnvironment(rawValue: $0.rawValue) })
        return .result()
    }
}
#endif
