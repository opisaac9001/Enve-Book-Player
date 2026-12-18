#if os(iOS)
import SwiftUI

struct FollowSavedStoryButton: View {
    let preview: WebStoryPreview
    let storage: ProfileStorageLocations
    let alreadyFollowed: Set<String>
    let follow: (SavedRoyalRoadStory) throws -> Void
    @Environment(\.hearth) private var hearth
    @State private var checking = false
    @State private var matches: [SavedRoyalRoadStory] = []
    @State private var message: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if checking {
                ProgressView("Checking saved chapters…")
            } else if matches.isEmpty && message == nil {
                QuietButton(title: "Find a saved copy", systemImage: "books.vertical") { checking = true }
            } else {
                ForEach(matches, id: \.file) { copy in
                    Button {
                        do {
                            try follow(copy)
                            matches = []
                            message = "Following your saved copy. Check Updates for new chapters."
                        } catch {
                            message = error.localizedDescription
                        }
                    } label: {
                        Label("Follow \(copy.file.deletingPathExtension().lastPathComponent) · \(copy.manifest.chapters.count) chapters",
                              systemImage: "arrow.triangle.2.circlepath")
                    }
                    .foregroundStyle(hearth.ember)
                }
            }
            if let message { Text(message).font(.hearthCaption).foregroundStyle(hearth.textSecondary) }
        }
        .task(id: checking) {
            guard checking else { return }
            defer { checking = false }
            let map = WebStoryRevisionIDMap(storage: storage)
            do {
                let files = try FileManager.default.contentsOfDirectory(at: map.ebooksRoot, includingPropertiesForKeys: nil, options: .skipsHiddenFiles)
                var found: [SavedRoyalRoadStory] = []
                for file in files.sorted(by: { $0.lastPathComponent < $1.lastPathComponent }) {
                    try Task.checkCancellation()
                    guard let name = map.relativePath(of: file), !alreadyFollowed.contains(name),
                        let story = try? await SavedRoyalRoadStory.read(file: file, preview: preview)
                    else { continue }
                    found.append(story)
                }
                try Task.checkCancellation()
                matches = found
                if matches.isEmpty { message = "No matching unfollowed copy with the same chapter order." }
            } catch is CancellationError {
                return
            } catch {
                message = "Couldn’t check your saved books."
            }
        }
    }
}
#endif
