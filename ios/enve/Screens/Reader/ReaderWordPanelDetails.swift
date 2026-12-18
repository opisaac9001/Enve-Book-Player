import SwiftUI

struct ReaderWordPanelDetails: View {
    let term: String
    let language: String?
    let usedLocalDictionary: Bool

    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var profileSession
    @ObservedObject private var dictionaries = InstalledDictionariesStore.shared
    @State private var recent: [String] = []
    @State private var translationText: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Label(dictionarySummary, systemImage: "character.book.closed")
                if let languageName {
                    Label("Book language: \(languageName)", systemImage: "globe")
                }
            }
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .accessibilityElement(children: .combine)

            if ReaderTranslationSupport.current != .unavailable {
                QuietButton(title: "Translate", systemImage: "translate") { translationText = term }
            }

            if !recent.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text("Recent lookups")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .accessibilityAddTraits(.isHeader)
                        Spacer()
                        Button("Clear") {
                            history?.clear()
                            recent = []
                        }
                        .font(.hearthCaption)
                        .tint(hearth.ember)
                        .accessibilityLabel("Clear recent lookups")
                    }
                    Text(recent.joined(separator: " · "))
                        .font(.hearthDisplay(15, weight: .regular))
                        .foregroundStyle(hearth.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .modifier(ReaderTranslationPresenter(text: $translationText))
        .task(id: term) {
            guard let history else { return }
            recent = history.record(term).filter { $0.caseInsensitiveCompare(term.trimmingCharacters(in: .whitespacesAndNewlines)) != .orderedSame }
        }
    }

    private var history: ReaderWordHistory? {
        profileSession.map { ReaderWordHistory(defaults: $0.defaults) }
    }

    private var dictionarySummary: String {
        let names = dictionaries.dictionaries.map(\.displayName)
        if names.isEmpty { return "No local dictionary installed" }
        let list = ListFormatter.localizedString(byJoining: names)
        return usedLocalDictionary ? "From \(list)" : "Local: \(list)"
    }

    private var languageName: String? {
        guard let language, !language.isEmpty else { return nil }
        let code = Locale.Language(identifier: language).languageCode?.identifier ?? language
        return Locale.current.localizedString(forLanguageCode: code)
    }
}
