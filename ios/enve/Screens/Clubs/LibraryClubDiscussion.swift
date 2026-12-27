#if os(iOS)
import SwiftUI

struct LibraryClubDiscussion: View {
    let model: LibraryClubRoomModel
    let read: LibraryClub.Read

    @Environment(\.hearth) private var hearth
    @State private var draft = ""
    @State private var remove: LibraryClub.Post?

    var body: some View {
        ClubPanel {
            Overline("Discussion")
            Text("Read at your pace").font(.hearthDisplay(22, weight: .semibold)).accessibilityAddTraits(.isHeader)
            ClubNote("Choose a checkpoint. Later conversations unlock as you read or listen.")
            Picker("Discussion checkpoint", selection: Binding(get: { model.checkpoint }, set: { model.select($0) })) {
                ForEach(read.unlocked, id: \.self) { point in
                    Text(point == 0 ? "Start" : "\(point)%").tag(point)
                }
            }
            .pickerStyle(.segmented)
            .onChange(of: model.checkpoint) { _, _ in draft = "" }
            manualProgress
            if model.archivedID == nil { compose }
            if let thread = model.thread {
                if thread.posts.isEmpty { ClubNote("No posts at this checkpoint yet.") }
                if model.older != nil {
                    Button("Latest posts", systemImage: "arrow.up") { model.select(model.checkpoint) }
                        .frame(minHeight: 44)
                }
                ForEach(thread.posts) { post in
                    Divider()
                    VStack(alignment: .leading, spacing: 6) {
                        Text(post.author).font(.hearthUI(16, weight: .semibold))
                        ClubNote(post.postedAt.formatted(date: .abbreviated, time: .shortened))
                        Text(post.body).font(.hearthBody).textSelection(.enabled)
                        if model.host || post.mine {
                            Button("Remove post", role: .destructive) { remove = post }
                                .frame(minHeight: 44)
                        }
                    }
                }
                if thread.next != nil {
                    QuietButton(title: "Older posts", systemImage: "arrow.down") {
                        Task { await model.olderPosts() }
                    }
                }
            }
        }
        .confirmationDialog("Remove this post?", isPresented: Binding(
            get: { remove != nil }, set: { if !$0 { remove = nil } }
        ), titleVisibility: .visible, presenting: remove) { post in
            Button("Remove post", role: .destructive) {
                model.update(.remove(read.id, message: post.id))
            }
        }
    }

    private var manualProgress: some View {
        DisclosureGroup("Reading another edition?") {
            VStack(alignment: .leading, spacing: 7) {
                ClubNote("Set a private checkpoint for this discussion. This won’t move your bookmark or listening position.")
                Picker("Reached", selection: Binding(
                    get: { read.offline },
                    set: { model.update(.checkpoint(read.id, point: $0)) }
                )) {
                    Text("Use saved progress").tag(0)
                    ForEach(LibraryClub.Read.checkpoints.dropFirst(), id: \.self) { point in
                        Text("Through \(point)%").tag(point)
                    }
                }
                .pickerStyle(.menu)
            }
        }
    }

    private var compose: some View {
        VStack(alignment: .leading, spacing: 8) {
            if model.checkpoint == 0 {
                ClubNote("Keep this conversation spoiler-free.")
            } else {
                ClubNote("Discuss only through \(model.checkpoint)%.")
            }
            TextField("Add to the discussion", text: $draft, axis: .vertical)
                .accessibilityIdentifier("library-clubs-post")
                .font(.hearthBody)
                .lineLimit(2...8)
                .padding(12)
                .background(hearth.bg, in: RoundedRectangle(cornerRadius: 12))
            let message = draft.clubTrimmed
            if message.unicodeScalars.count > 2000 { ClubErrorLine(message: "Limit your post to 2,000 characters.") }
            EmberButton(title: "Post", systemImage: "paperplane") {
                model.update(.discuss(read.id, checkpoint: model.checkpoint, body: message)) { draft = "" }
            }
            .clubDisabled(message.isEmpty || message.unicodeScalars.count > 2000)
        }
    }
}
#endif
