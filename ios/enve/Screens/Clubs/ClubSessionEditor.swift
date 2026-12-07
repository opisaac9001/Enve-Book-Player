#if os(iOS)
import SwiftUI

/// A failed request leaves the sheet open with everything typed; nothing is sent again unless the host taps the action.
struct ClubSessionEditor: View {
    let store: ClubsStore
    let clubID: String
    let session: ClubSession?
    let onSaved: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var draft: ClubSessionDraft
    @State private var saving = false
    @State private var error: String?
    private let original: ClubSessionDraft

    init(store: ClubsStore, clubID: String, session: ClubSession?, onSaved: @escaping () -> Void) {
        self.store = store
        self.clubID = clubID
        self.session = session
        self.onSaved = onSaved
        let initial = session.map(ClubSessionDraft.init(session:)) ?? ClubSessionDraft(startsAt: Self.suggestedStart)
        original = initial
        _draft = State(initialValue: initial)
    }

    private static var suggestedStart: Date {
        let nextHour = Calendar.current.nextDate(after: .now, matching: DateComponents(minute: 0), matchingPolicy: .nextTime)
        return nextHour ?? Date.now.addingTimeInterval(3600)
    }

    private var change: ClubSessionChange? { session.flatMap { draft.change(from: $0) } }
    private var changesTiming: Bool { change?.startsAt != nil || change?.durationMinutes != nil }
    private var canSave: Bool { !saving && draft.problem == nil && (session == nil || change != nil) }

    private var lengthText: String {
        Duration.seconds(draft.durationMinutes * 60).formatted(.units(allowed: [.hours, .minutes], width: .wide))
    }

    var body: some View {
        NavigationStack {
            Form {
                detailsSection
                timeSection
                if let error {
                    Section {
                        ClubErrorLine(message: error)
                        Text("Everything you entered is still here. Enve won’t send it again on its own.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
            .navigationTitle(session == nil ? "Schedule a Session" : "Edit Session")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(saving) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(session == nil ? "Schedule" : "Save") { save() }
                        .disabled(!canSave)
                        .accessibilityIdentifier("clubs-session-save")
                }
            }
        }
        .interactiveDismissDisabled(saving || draft != original)
    }

    private var detailsSection: some View {
        Section {
            TextField("Title", text: $draft.title)
                .accessibilityIdentifier("clubs-session-title")
            TextField("What’s the plan? (optional)", text: $draft.description, axis: .vertical)
                .lineLimit(2...6)
                .accessibilityIdentifier("clubs-session-description")
            counter(draft.description, limit: ClubSessionDraft.descriptionLimit)
            if let problem = draft.problem, draft.title.clubCharacterCount > 0 {
                Text(problem).font(.footnote).foregroundStyle(.secondary)
            }
        } header: {
            Text("Session")
        }
    }

    private var timeSection: some View {
        Section {
            DatePicker("Starts", selection: $draft.startsAt)
                .accessibilityIdentifier("clubs-session-start")
            Stepper(value: $draft.durationMinutes, in: ClubSessionDraft.durationRange, step: 15) {
                LabeledContent("Length", value: lengthText)
            }
            .accessibilityValue(lengthText)
            .accessibilityIdentifier("clubs-session-length")
        } header: {
            Text("When")
        } footer: {
            Text(timeNote)
        }
    }

    private var timeNote: String {
        let early = Int(ClubSession.earlyJoin / 60)
        let base = "Shown in your time zone; each member sees their own. The room opens \(early) minutes before the start and closes when the session ends."
        guard session != nil else { return base }
        return changesTiming
            ? base + " Saving a new start or length reopens the room and clears a running timer."
            : base + " Only what you change is sent, so fixing the title or the plan leaves a running room timer alone."
    }

    private func counter(_ text: String, limit: Int) -> some View {
        Text("\(text.clubCharacterCount) of \(limit)")
            .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            .accessibilityLabel("\(text.clubCharacterCount) of \(limit) characters")
    }

    private func save() {
        guard canSave else { return }
        saving = true
        error = nil
        Task {
            defer { saving = false }
            do {
                if let session {
                    guard let change = draft.change(from: session) else { return }
                    try await store.updateSession(clubID: clubID, sessionID: session.id, change: change)
                } else {
                    try await store.createSession(clubID: clubID, draft: draft)
                }
                onSaved()
                dismiss()
            } catch {
                if let message = error.clubMessage { self.error = message }
            }
        }
    }
}
#endif
