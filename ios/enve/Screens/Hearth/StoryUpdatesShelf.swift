#if os(iOS)
import SwiftUI

struct StoryUpdatesShelf: View {
    let session: ProfileSession
    @Environment(\.hearth) private var hearth
    @State private var presented = false

    var body: some View {
        let service = session.engine.sources.webFollows
        let recent = service.follows.recentStories.filter {
            !service.archivedIDs.contains($0.id) && ($0.badgeCount > 0 || $0.updatedAt != nil)
        }
        Group {
            if session.preferences.readingEnabled, !recent.isEmpty { shelf(recent) }
        }
        .onAppear { service.refreshArchived() }
    }

    private func shelf(_ recent: [WebStoryFollow]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Button { presented = true } label: {
                HStack {
                    Text("Recently updated").font(.hearthDisplay(21))
                    Spacer()
                    Image(systemName: "chevron.right").font(.hearthUI(13))
                }
                .foregroundStyle(hearth.text)
                .padding(.horizontal, 24)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 12) {
                    ForEach(recent.prefix(10)) { story in
                        StoryUpdateCard(story: story) { presented = true }
                    }
                }
                .padding(.horizontal, 24)
            }
        }
        .storyUpdates(isPresented: $presented, session: session)
    }
}

struct StoryUpdatePreview: Equatable {
    let newChapterCount: Int
    let nextTitle: String?

    init?(_ follow: WebStoryFollow) {
        guard follow.newChapterCount > 0, let chapter = follow.firstUnread else { return nil }
        newChapterCount = follow.newChapterCount
        let title = chapter.title.trimmingCharacters(in: .whitespacesAndNewlines)
        nextTitle = title.isEmpty ? nil : title
    }

    var countLabel: String {
        "\(newChapterCount) new chapter\(newChapterCount == 1 ? "" : "s")"
    }
}

private struct StoryUpdateCard: View {
    let story: WebStoryFollow
    let open: () -> Void
    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var peeled = false
    @State private var revealed = false

    var body: some View {
        let preview = StoryUpdatePreview(story)
        Button(action: open) {
            VStack(alignment: .leading, spacing: 5) {
                Text(story.title)
                    .font(.hearthDisplay(17))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2, reservesSpace: true)
                Text(story.updateLabel)
                    .font(.hearthCaption.weight(.semibold))
                    .foregroundStyle(hearth.readableOnEmber)
                    .lineLimit(1)
            }
            .frame(width: 162, alignment: .leading)
            .padding(14)
            .background(hearth.ember.opacity(0.14), in: RoundedRectangle(cornerRadius: 16))
        }
        .accessibilityHint("Show story updates")
        .overlay(alignment: .topTrailing) {
            if let preview {
                if peeled {
                    peelPanel(preview)
                        .transition(reduceMotion ? .opacity : .scale(scale: 0.2, anchor: .topTrailing).combined(with: .opacity))
                }
                Button(action: togglePeel) {
                    StoryPeelCorner()
                        .fill(peeled ? hearth.ember : hearth.emberSoft)
                        .frame(width: 26, height: 26)
                        .clipShape(UnevenRoundedRectangle(topTrailingRadius: 16))
                        .frame(width: 44, height: 44, alignment: .topTrailing)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(peeled ? "Hide update preview" : "Preview update")
                .accessibilityValue(preview.countLabel)
            }
        }
        .onChange(of: story.unreadHrefs) {
            peeled = false
            revealed = false
        }
    }

    private func peelPanel(_ preview: StoryUpdatePreview) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(preview.countLabel)
                .font(.hearthCaption.weight(.semibold))
                .foregroundStyle(hearth.readableOnEmber)
            if let title = preview.nextTitle {
                if revealed {
                    Text(title)
                        .font(.hearthUI(13))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                        .accessibilityLabel("Next unread: \(title)")
                } else {
                    Button("Show next title") { revealed = true }
                        .font(.hearthUI(13).weight(.semibold))
                        .foregroundStyle(hearth.textSecondary)
                        .accessibilityHint("May reveal an upcoming chapter name")
                }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(hearth.hairline))
        .accessibilityElement(children: .contain)
    }

    private func togglePeel() {
        withAnimation(reduceMotion ? nil : .snappy(duration: 0.28)) {
            peeled.toggle()
            if !peeled { revealed = false }
        }
    }
}

private nonisolated struct StoryPeelCorner: Shape {
    func path(in rect: CGRect) -> Path {
        Path { path in
            path.move(to: CGPoint(x: rect.minX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
            path.closeSubpath()
        }
    }
}

private struct StoryUpdatesPresentation: ViewModifier {
    @Binding var isPresented: Bool
    let session: ProfileSession
    @State private var target: (Book, String?)?
    @State private var missing = false
    @State private var opening = false

    func body(content: Content) -> some View {
        content.sheet(isPresented: $isPresented, onDismiss: {
            defer { target = nil }
            guard !session.isRetired, let (book, locator) = target else { return }
            session.engine.playback.openEbook(book, at: locator)
        }) {
            NavigationStack {
                ScrollView {
                    SourcesWebUpdatesSection(service: session.engine.sources.webFollows) { story, locator in
                        guard let id = story.book?.bookID, !opening else { return }
                        opening = true
                        Task {
                            defer { opening = false }
                            let book = await session.bookStore.book(byBookId: id)
                            guard isPresented, !session.isRetired else { return }
                            guard let book, book.source == .local else {
                                missing = true
                                return
                            }
                            target = (book, locator)
                            isPresented = false
                        }
                    }
                    .padding()
                }
                .background(HearthBackground())
                .navigationTitle("Story updates")
                .toolbar { Button("Done") { isPresented = false } }
                .alert("Book unavailable", isPresented: $missing) {
                    Button("OK") {}
                } message: {
                    Text("The local copy is no longer in this library.")
                }
            }
            .enveEnvironment(session: session)
        }
    }
}

extension View {
    func storyUpdates(isPresented: Binding<Bool>, session: ProfileSession) -> some View {
        modifier(StoryUpdatesPresentation(isPresented: isPresented, session: session))
    }
}
#endif
