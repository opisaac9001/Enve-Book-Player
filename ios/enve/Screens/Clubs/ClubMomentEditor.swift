#if os(iOS)
import SwiftUI

// A failed request keeps the sheet and its text; nothing is resent unless the member taps the action again.
struct ClubMomentEditor: View {
    enum Mode {
        case new(checkpoints: [ClubCheckpoint])
        case reply(to: ClubMoment)
        case edit(ClubMoment)
    }

    let store: ClubsStore
    let clubID: String
    let readID: String
    let mode: Mode
    let onSaved: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var draft: ClubMomentDraft
    @State private var saving = false
    @State private var error: String?
    private let original: ClubMomentDraft

    init(store: ClubsStore, clubID: String, readID: String, mode: Mode, onSaved: @escaping () -> Void) {
        self.store = store
        self.clubID = clubID
        self.readID = readID
        self.mode = mode
        self.onSaved = onSaved
        var initial = ClubMomentDraft()
        if case .edit(let moment) = mode {
            initial.body = moment.body ?? ""
            initial.quote = moment.quote ?? ""
        }
        original = initial
        _draft = State(initialValue: initial)
    }

    private var checkpoints: [ClubCheckpoint] {
        if case .new(let checkpoints) = mode { return checkpoints }
        return []
    }

    private var edited: ClubMoment? {
        if case .edit(let moment) = mode { return moment }
        return nil
    }

    private var showsQuote: Bool {
        switch mode {
        case .new: draft.kind == .quote
        case .reply: false
        case .edit(let moment): !moment.isReply && (moment.kind == .quote || !original.quote.isEmpty)
        }
    }

    // A quote typed under another kind is not sent, and a prediction is gated by its kind alone.
    private var outgoing: ClubMomentDraft {
        var outgoing = draft
        if outgoing.kind != .quote { outgoing.quote = "" }
        if outgoing.kind == .prediction { outgoing.isSpoiler = false }
        return outgoing
    }

    private var outgoingEdit: ClubMomentEdit {
        ClubMomentEdit(body: draft.body, quote: showsQuote ? draft.quote : "")
    }

    private var problem: String? {
        switch mode {
        case .new:
            if let problem = outgoing.problem { return problem }
            return draft.kind == .quote && draft.quote.clubCharacterCount == 0 ? "Add the words you’re quoting." : nil
        case .reply:
            return ClubMomentEdit(body: draft.body).problem
        case .edit:
            return outgoingEdit.problem
        }
    }

    private var title: String {
        switch mode {
        case .new: "Share a Moment"
        case .reply: "Reply"
        case .edit(let moment): moment.isReply ? "Edit Reply" : "Edit Moment"
        }
    }

    private var actionTitle: String {
        switch mode {
        case .new: "Share"
        case .reply: "Reply"
        case .edit: "Save"
        }
    }

    var body: some View {
        NavigationStack {
            Form {
                if case .new = mode { kindSection }
                if showsQuote { quoteSection }
                messageSection
                if case .new = mode { audienceSection }
                if let error {
                    Section {
                        ClubErrorLine(message: error)
                        Text("Your words are still here. Enve won’t send them again on its own.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(saving) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(actionTitle) { submit() }
                        .disabled(saving || problem != nil || (edited != nil && draft == original))
                        .accessibilityIdentifier("clubs-moment-send")
                }
            }
        }
        .interactiveDismissDisabled(saving || draft != original)
    }

    private var kindSection: some View {
        Section {
            Picker("Kind", selection: $draft.kind) {
                ForEach(ClubMomentKind.composable, id: \.self) { kind in
                    Text(kind.displayName).tag(kind)
                }
            }
            .accessibilityIdentifier("clubs-moment-kind")
        } footer: {
            Text(kindNote)
        }
    }

    private var kindNote: String {
        switch draft.kind {
        case .quote: "A line from the book, with what you make of it."
        case .reaction: "How a scene landed, in a few words."
        case .prediction: "A guess about what’s coming. It stays sealed until its checkpoint and can’t be changed later."
        default: "Something you noticed or want to talk about."
        }
    }

    private var quoteSection: some View {
        Section {
            if edited?.passage != nil {
                Text(draft.quote).font(.body.italic()).textSelection(.enabled)
                Text("This quote is tied to a passage in the club’s shared copy, so it stays as it is.")
                    .font(.footnote).foregroundStyle(.secondary)
            } else {
                TextField("The words from the book", text: $draft.quote, axis: .vertical)
                    .lineLimit(2...6)
                    .accessibilityIdentifier("clubs-moment-quote")
                counter(draft.quote, limit: ClubMomentDraft.quoteLimit)
            }
        } header: {
            Text("Quote")
        }
    }

    private var messageSection: some View {
        Section {
            TextField(prompt, text: $draft.body, axis: .vertical)
                .lineLimit(3...8)
                .accessibilityIdentifier("clubs-moment-body")
            counter(draft.body, limit: ClubMomentDraft.bodyLimit)
            if let problem, draft.body.clubCharacterCount > 0 {
                Text(problem).font(.footnote).foregroundStyle(.secondary)
            }
        } header: {
            switch mode {
            case .reply(let parent): Text("Reply to \(parent.authorName)")
            default: Text("Your words")
            }
        } footer: {
            switch mode {
            case .new:
                EmptyView()
            case .reply(let parent):
                Text(parent.gate == .none ? "Everyone who can see the moment can see your reply."
                                          : "Your reply is hidden the same way as the moment it answers.")
            case .edit:
                Text("Editing changes the words only. The kind, checkpoint and spoiler setting stay as they were.")
            }
        }
    }

    private var prompt: String {
        switch mode {
        case .reply: "Write a reply"
        case .new where draft.kind == .quote: "What do you make of it?"
        case .new where draft.kind == .prediction: "What do you think will happen?"
        default: "Write a thought"
        }
    }

    private var audienceSection: some View {
        Section {
            if checkpoints.isEmpty {
                Text("This read has no checkpoints, so spoilers and predictions can’t be shared yet.")
                    .font(.footnote).foregroundStyle(.secondary)
            } else {
                Picker(draft.kind == .prediction ? "Reveal at" : "Checkpoint", selection: $draft.checkpointID) {
                    Text("None").tag(nil as String?)
                    ForEach(checkpoints) { checkpoint in
                        Text(checkpoint.label).tag(Optional(checkpoint.id))
                    }
                }
                .accessibilityIdentifier("clubs-moment-checkpoint")
                if draft.kind != .prediction {
                    Toggle("Mark as Spoiler", isOn: $draft.isSpoiler)
                        .accessibilityIdentifier("clubs-moment-spoiler")
                }
            }
        } header: {
            Text("Who sees it")
        } footer: {
            Text(audience).accessibilityIdentifier("clubs-moment-audience")
        }
    }

    private var audience: String {
        let place = checkpoints.first { $0.id == draft.checkpointID }.map { "“\($0.label)”" }
        if draft.kind == .prediction {
            guard let place else { return "Choose the checkpoint that reveals this prediction. Until then only you can see it." }
            return "Only you can see this until a member checks in at \(place) or the read ends. Nobody can open it early, hosts included."
        }
        if draft.isSpoiler {
            guard let place else { return "Choose the checkpoint this spoils. Members who haven’t reached it see only that a spoiler is hidden." }
            return "Members who have checked in at \(place) see this. Everyone else sees that a spoiler is hidden and can choose to reveal it."
        }
        if let place {
            return "Everyone in the club sees this right away, labelled \(place). Mark it as a spoiler to hide it from members who haven’t got there."
        }
        return "Everyone in the club sees this right away."
    }

    private func counter(_ text: String, limit: Int) -> some View {
        Text("\(text.clubCharacterCount) of \(limit)")
            .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            .accessibilityLabel("\(text.clubCharacterCount) of \(limit) characters")
    }

    private func submit() {
        guard !saving, problem == nil else { return }
        saving = true
        error = nil
        Task {
            defer { saving = false }
            do {
                switch mode {
                case .new:
                    try await store.createMoment(clubID: clubID, readID: readID, draft: outgoing)
                case .reply(let parent):
                    try await store.replyToMoment(clubID: clubID, readID: readID, momentID: parent.id, body: draft.body)
                case .edit(let moment):
                    try await store.editMoment(clubID: clubID, readID: readID, momentID: moment.id, edit: outgoingEdit)
                }
                onSaved()
                dismiss()
            } catch {
                guard let message = error.clubMessage else { return }
                if edited == nil, !(error is ClubsResponseError) {
                    self.error = "The server didn’t confirm the post. It may already be in the discussion. Check before sending it again."
                } else {
                    self.error = message
                }
            }
        }
    }
}

struct ClubMomentReportEditor: View {
    let store: ClubsStore
    let clubID: String
    let readID: String
    let moment: ClubMoment
    let onSent: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var reason = ""
    @State private var sending = false
    @State private var error: String?

    private var length: Int { reason.clubCharacterCount }
    private var tooLong: Bool { length > ClubsStore.momentReportReasonLimit }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("What’s wrong with it?", text: $reason, axis: .vertical)
                        .lineLimit(2...6)
                        .accessibilityIdentifier("clubs-moment-report-reason")
                    if tooLong {
                        Text("Use \(ClubsStore.momentReportReasonLimit) characters or fewer.").font(.footnote).foregroundStyle(.secondary)
                    }
                } header: {
                    Text("Report \(moment.authorName)’s \(moment.kind.displayName.lowercased())")
                } footer: {
                    Text("The club’s host and the server’s administrators review reports and can see who sent them.")
                }
                if let error { ClubErrorLine(message: error) }
            }
            .navigationTitle("Report")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(sending) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Send Report") { send() }
                        .disabled(sending || length == 0 || tooLong)
                        .accessibilityIdentifier("clubs-moment-report-confirm")
                }
            }
        }
        .interactiveDismissDisabled(sending)
    }

    private func send() {
        guard !sending else { return }
        sending = true
        error = nil
        Task {
            defer { sending = false }
            do {
                try await store.reportMoment(clubID: clubID, readID: readID, momentID: moment.id, reason: reason)
                onSent()
                dismiss()
            } catch {
                if let message = error.clubMessage { self.error = message }
            }
        }
    }
}
#endif
