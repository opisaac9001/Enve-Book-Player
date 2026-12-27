#if os(iOS)
import SwiftUI
import UserNotifications

struct HardcoverInsightsSettingsView: View {
    let store: HardcoverInsightsStore
    let onChange: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var confirmForget = false
    @State private var message: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    toggle("Reading history", detail: "Dates, rereads and books you don't own", \.importHistory)
                    toggle("Ratings", detail: nil, \.importRatings)
                    toggle("Reviews as private notes", detail: "Edits stay on this device. Nothing is published without your confirmation", \.importReviews)
                    toggle("Want to Read", detail: "Available now and wish list", \.importWant)
                    toggle("Custom lists", detail: "Refreshed after each scan", \.importLists)
                    toggle("Reading goals", detail: "This year and archived yearly book goals", \.importGoals)
                    toggle("Series", detail: "Missing volumes and next unread", \.importSeries)
                } header: {
                    Text("Import")
                } footer: {
                    Text("Imported data stays on this device for this profile and Hardcover account. It does not change your listening stats.")
                }
                Section {
                    toggle("From your highest ratings", detail: "Unread books in your library by authors you rate 4 stars or more", \.ownRecommendations)
                    toggle("From people you follow", detail: "Their public ratings of 4 stars or more, matched to books in your library", \.friendRecommendations)
                } header: {
                    Text("Recommendations")
                } footer: {
                    Text("Only ratings people share publicly on Hardcover are read. Nothing about your library is sent to them.")
                }
                Section("Notifications") {
                    Toggle(isOn: Binding(get: { store.preferences.notifyNewlyAvailable }, set: { setNotify($0) })) {
                        label("Newly available books", detail: "When a wanted or listed book appears in your library")
                    }
                    .tint(hearth.ember)
                }
                Section {
                    Button("Forget imported data", role: .destructive) { confirmForget = true }
                } footer: {
                    if let message { Text(message).foregroundStyle(hearth.statusWarn) }
                }
            }
            .scrollContentBackground(.hidden)
            .background(HearthBackground())
            .navigationTitle("Hardcover insights")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .confirmationDialog("Forget imported Hardcover data?", isPresented: $confirmForget, titleVisibility: .visible) {
                Button("Forget", role: .destructive) { apply { try store.forgetImportedData() } }
            } message: {
                Text("Removes history, private notes, goals and friends' picks stored for this profile. Nothing changes on Hardcover.")
            }
        }
    }

    private func toggle(_ title: String, detail: String?, _ path: WritableKeyPath<HardcoverInsightsPreferences, Bool>) -> some View {
        Toggle(isOn: Binding(get: { store.preferences[keyPath: path] }, set: { value in
            var preferences = store.preferences
            preferences[keyPath: path] = value
            apply { try store.setPreferences(preferences) }
        })) {
            label(title, detail: detail)
        }
        .tint(hearth.ember)
    }

    private func label(_ title: String, detail: String?) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.hearthUI(15)).foregroundStyle(hearth.text)
            if let detail { Text(detail).font(.hearthCaption).foregroundStyle(hearth.textSecondary) }
        }
    }

    private func setNotify(_ value: Bool) {
        Task {
            let allowed = value
                ? (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])) ?? false
                : true
            var preferences = store.preferences
            preferences.notifyNewlyAvailable = value && allowed
            if value, !allowed { message = "Allow notifications for Enve in Settings to be told about newly available books." }
            apply { try store.setPreferences(preferences) }
        }
    }

    private func apply(_ change: () throws -> Void) {
        do {
            try change()
            onChange()
        } catch { message = error.localizedDescription }
    }
}

struct HardcoverInsightsNoteEditor: View {
    let store: HardcoverInsightsStore
    let note: HardcoverInsightsNote
    let onChange: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var text: String
    @State private var confirmPublish = false
    @State private var conflict: String??
    @State private var publishing = false
    @State private var message: String?

    init(store: HardcoverInsightsStore, note: HardcoverInsightsNote, onChange: @escaping () -> Void) {
        self.store = store
        self.note = note
        self.onChange = onChange
        _text = State(initialValue: note.text)
    }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 14) {
                Label("Saved privately on this device. Nothing is sent to Hardcover unless you publish and confirm.", systemImage: "lock")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                TextEditor(text: $text)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                    .scrollContentBackground(.hidden)
                    .padding(12)
                    .background(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous).fill(hearth.bgElevated))
                if let message {
                    Text(message).font(.hearthCaption).foregroundStyle(hearth.statusWarn)
                }
                EmberButton(title: publishing ? "Checking Hardcover…" : "Publish review…", systemImage: "paperplane") {
                    guard !publishing else { return }
                    confirmPublish = true
                }
                .disabled(HardcoverInsights.reviewText(text) == nil || publishing)
            }
            .padding(24)
            .background(HearthBackground())
            .navigationTitle(note.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        apply { try store.saveNote(remoteId: note.remoteId, title: note.title, text: text) }
                        if message == nil { dismiss() }
                    }
                }
            }
            .confirmationDialog("Publish this review on Hardcover?", isPresented: $confirmPublish, titleVisibility: .visible) {
                Button("Make Private and Publish") { publish(replacing: nil) }
                Button("Keep on This Device", role: .cancel) {}
            } message: {
                Text("""
                    This replaces your Hardcover review for this book. Hardcover can't hide a review on its own, so Enve \
                    makes the whole book entry private, including its reading status and rating. People who follow you \
                    will no longer see it. Enve checks for newer edits on Hardcover first.
                    """)
            }
            .alert("Hardcover has a newer review", isPresented: Binding(get: { conflict != nil }, set: { if !$0 { conflict = nil } }),
                   presenting: conflict) { remote in
                Button("Replace It") { publish(replacing: .some(remote)) }
                Button("Use Hardcover's") {
                    text = remote ?? ""
                    apply { try store.adoptRemoteReview(remoteId: note.remoteId, review: remote) }
                }
                Button("Keep Editing", role: .cancel) {}
            } message: { remote in
                Text(HardcoverInsights.reviewText(remote) ?? "The review was removed on Hardcover.")
            }
        }
    }

    private func publish(replacing remote: String??) {
        publishing = true
        message = nil
        Task {
            defer { publishing = false }
            do {
                switch try await store.publishReview(remoteId: note.remoteId, text: text, replacing: remote) {
                case .published:
                    onChange()
                    dismiss()
                case .conflict(let latest):
                    conflict = .some(latest)
                }
            } catch {
                message = error.localizedDescription
            }
        }
    }

    private func apply(_ change: () throws -> Void) {
        do {
            try change()
            message = nil
            onChange()
        } catch { message = error.localizedDescription }
    }
}
#endif
