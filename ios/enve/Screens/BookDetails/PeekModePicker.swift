import SwiftUI

struct PeekModePicker: View {
    @AppStorage private var peeking: Bool
    @Environment(\.hearth) private var hearth

    init(book: Book, defaults: UserDefaults) {
        let store = PeekModeStore(defaults: defaults)
        _peeking = AppStorage(wrappedValue: false, store.key(for: book), store: defaults)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Picker("Reading progress", selection: $peeking) {
                Text("Track").tag(false)
                Text("Peek").tag(true)
            }
            .pickerStyle(.segmented)
            if peeking {
                Text("Peek keeps your saved place and skips reading history. Bookmarks, notes and highlights still save.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
        }
    }
}
