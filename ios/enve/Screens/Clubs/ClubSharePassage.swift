#if os(iOS)
import SwiftUI

struct ClubSharePassage: View {
    let connections: ClubConnectionStore
    let book: Book
    let annotation: ReaderAnnotation
    @Environment(\.dismiss) private var dismiss
    @State private var targets: [Target] = []
    @State private var selectedTarget = ""
    @State private var selectedThread = "general"
    @State private var read: ClubReadDetails?
    @State private var comment = ""
    @State private var excerpt = ""
    @State private var busy = false
    @State private var loaded = false
    @State private var error: String?

    private struct Target: Identifiable {
        let store: ClubsStore
        let club: ClubSummary
        var id: String { store.origin.id + "|" + club.id }
    }

    private var target: Target? { targets.first { $0.id == selectedTarget } }
    private var spansServers: Bool { Set(targets.map { $0.store.origin }).count > 1 }

    var body: some View {
        NavigationStack {
            Form {
                Section("Passage") {
                    TextField("Excerpt", text: $excerpt, axis: .vertical).lineLimit(2...5)
                    TextField("Add a comment (optional)", text: $comment, axis: .vertical)
                    Text("The excerpt and your comment will be visible to club members.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                if !targets.isEmpty {
                    Picker("Club", selection: $selectedTarget) {
                        ForEach(targets) { target in
                            Text(spansServers ? "\(target.club.name) · \(target.store.origin.displayHost)" : target.club.name)
                                .tag(target.id)
                        }
                    }
                    if let read {
                        Picker("Discussion", selection: $selectedThread) {
                            Text("General Discussion").tag("general")
                            ForEach(read.checkpoints) { checkpoint in Text(checkpoint.label).tag(checkpoint.id) }
                        }
                        if selectedThread == "general" {
                            Text("General discussion is visible immediately. Choose a checkpoint for a spoiler reveal.")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                } else if loaded && error == nil {
                    Text("Choose this copy in a club’s current reading plan before sharing a passage.")
                        .foregroundStyle(.secondary)
                }
                if let error { ClubErrorLine(message: error) }
            }
            .navigationTitle("Share with a Club")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Share") { share() }
                        .disabled(busy || read == nil || excerpt.clubOptional == nil || excerpt.count > 600)
                }
            }
            .task {
                excerpt = String(annotation.text.prefix(600))
                await loadTargets()
            }
            .task(id: selectedTarget) { await readPlan() }
        }
    }

    private func loadTargets() async {
        let linked = connections.linkedCopies(for: book)
        var found: [Target] = []
        for store in connections.signedInStores {
            let clubIDs = Set(linked.filter { $0.store === store }.map { $0.copy.clubID })
            guard !clubIDs.isEmpty else { continue }
            do {
                let all: [ClubSummary] = try await store.request("clubs")
                found += all.filter { clubIDs.contains($0.id) && $0.currentTitle != nil }.map { Target(store: store, club: $0) }
            } catch is CancellationError {
                return
            } catch {
                self.error = "\(store.origin.displayHost): \(error.localizedDescription)"
            }
        }
        targets = found
        selectedTarget = found.first?.id ?? ""
        loaded = true
    }

    private func readPlan() async {
        read = nil
        selectedThread = "general"
        guard let target else { return }
        let store = target.store
        let clubID = target.club.id
        do {
            let club: ClubDetails = try await store.request("clubs/\(clubID)")
            guard let current = club.currentRead, store.copy(for: current.id)?.bookID == book.uniqueId else { return }
            let detail: ClubReadDetails = try await store.request("clubs/\(clubID)/reads/\(current.id)")
            guard target.id == selectedTarget else { return }
            read = detail
            if let chapter = annotation.chapterTitle {
                let key = ClubsStore.chapterKey(chapter)
                selectedThread = detail.checkpoints.first { $0.chapterKey == key || ClubsStore.chapterKey($0.label) == key }?.id ?? "general"
            }
        } catch is CancellationError {
        } catch { self.error = error.localizedDescription }
    }

    private func share() {
        guard let read, let target else { return }
        busy = true
        let path = "clubs/\(target.club.id)/reads/\(read.read.id)/threads/\(selectedThread)"
        Task {
            defer { busy = false }
            do {
                let _: ClubsAPI.ID = try await target.store.request(path, method: "POST", body: [
                    "body": comment.clubOptional, "passage": excerpt.clubOptional, "passageChapter": annotation.chapterTitle,
                ])
                dismiss()
            } catch { self.error = error.localizedDescription }
        }
    }
}
#endif
