#if os(iOS)
import SwiftUI

struct StoryCompanionButton: View {
    let book: Book
    let session: ProfileSession
    @State private var presented = false

    var body: some View {
        if session.isOwner, !session.isRetired, !book.isComic, !book.isPodcastEpisode,
           book.mediaType == .ebook || book.mediaType == .audiobook {
            Button {
                presented = true
            } label: {
                Label(book.needsStoryReminder ? "Where was I?" : "Story Guide", systemImage: "book.pages")
                    .font(.hearthBody)
                    .padding(.vertical, 10)
            }
            .sheet(isPresented: $presented) { StoryCompanionSheet(book: book, session: session) }
        }
    }
}

struct StoryCompanionSheet: View {
    let book: Book
    let session: ProfileSession
    var reading: LibrarianReadingContext?
    @State private var snapshot: StorySnapshot?
    @State private var loading = true
    @State private var exploring = false
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                HStack {
                    Overline("Story Guide", color: hearth.ember)
                    Spacer()
                    GlyphButton(systemImage: "xmark", label: "Close Story Guide") { dismiss() }
                }
                Text("Where was I?").font(.hearthDisplay(28, weight: .semibold))
                Text(book.title).font(.hearthBody).foregroundStyle(hearth.textSecondary)
                if loading {
                    ProgressView("Checking earlier passages…")
                } else if session.isOwner && !session.isRetired {
                    if let chapter = snapshot?.lastChapter {
                        Overline("Last completed chapter")
                        Text(chapter.chapter).font(.hearthDisplay(21, weight: .semibold))
                        if let lines = snapshot?.highlights, !lines.isEmpty { Text(lines) }
                    }
                    if let snapshot, !snapshot.passage.isEmpty {
                        if snapshot.passage != snapshot.highlights {
                            Overline("Where you left off")
                            Text(snapshot.passage)
                        }
                        Button {
                            exploring = true
                        } label: {
                            Label("Explore the encyclopedia", systemImage: "books.vertical")
                        }
                        .foregroundStyle(hearth.ember)
                    } else {
                        Text("No earlier passages available yet. Open the guide in the reader or use a timed transcript for audio.")
                            .foregroundStyle(hearth.textSecondary)
                    }
                    if book.mediaType == .audiobook, session.playback.controller.snapshot.currentBook?.stableId == book.stableId {
                        Button {
                            let controller = session.playback.controller
                            guard controller.snapshot.currentBook?.stableId == book.stableId else { return }
                            controller.seek(to: max(0, controller.snapshot.position - 30))
                            dismiss()
                        } label: {
                            Label("Go back 30 seconds", systemImage: "gobackward.30")
                        }
                        .foregroundStyle(hearth.ember)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .font(.hearthBody)
            .foregroundStyle(hearth.text)
            .padding(24)
        }
        .task(id: book.stableId) {
            snapshot = try? await StorySnapshot.load(book: book, session: session, reading: reading)
            loading = false
        }
        .sheet(isPresented: $exploring) {
            if let snapshot { StoryEncyclopediaSheet(sections: snapshot.sections) }
        }
    }
}

struct StoryEncyclopediaSheet: View {
    let sections: [StoryGuideSection]
    @State private var query: String
    @State private var filter = "All"
    @State private var entries: [StoryEntry]?
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    init(sections: [StoryGuideSection], initialQuery: String = "") {
        self.sections = sections
        _query = State(initialValue: initialQuery)
    }

    private var matches: [StoryEntry] {
        (entries ?? []).filter { entry in
            (filter == "All" || filter == entry.kind || (filter == "Recent" && entry.recent))
                && (query.isEmpty || ([entry.name] + entry.aliases).contains { $0.localizedCaseInsensitiveContains(query) })
        }
    }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading) {
                ScrollView(.horizontal) {
                    HStack {
                        ForEach(["All", "Recent", "People", "Places", "Groups", "Terms"], id: \.self) { category in
                            Button(category) { filter = category }
                                .font(.hearthBody)
                                .foregroundStyle(filter == category ? hearth.ember : hearth.textSecondary)
                                .padding(10)
                                .background(hearth.bgElevated, in: Capsule())
                                .accessibilityAddTraits(filter == category ? .isSelected : [])
                        }
                    }.padding(.horizontal)
                }.scrollIndicators(.hidden)
                if entries == nil {
                    ProgressView("Finding names…").frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    let results = matches
                    List(results) { entry in
                        NavigationLink(value: entry.name) {
                            VStack(alignment: .leading) {
                                Text(entry.name).font(.hearthDisplay(19, weight: .semibold))
                                Text(entry.kind).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                            }
                        }
                    }
                    .listStyle(.plain)
                    .overlay {
                        if results.isEmpty { ContentUnavailableView("No earlier matches", systemImage: "book.closed") }
                    }
                }
            }
            .navigationTitle("Encyclopedia")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, prompt: "Names and aliases")
            .toolbar { Button("Done") { dismiss() } }
            .navigationDestination(for: String.self) { name in
                if let entry = entries?.first(where: { $0.name == name }) { detail(entry) }
            }
        }
        .tint(hearth.ember)
        .task { entries = try? await StoryEncyclopedia.build(sections) }
    }

    private func detail(_ entry: StoryEntry) -> some View {
        let linked = Set(entry.connections.flatMap(\.passages))
        let history = entry.timeline.filter { $0 != entry.portrait && !linked.contains($0) }
        return ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Overline(entry.kind)
                if !entry.aliases.isEmpty { Text("Also known as " + entry.aliases.joined(separator: ", ")) }
                if let portrait = entry.portrait, !linked.contains(portrait) {
                    Overline("Description")
                    evidence(portrait)
                }
                if !entry.connections.isEmpty {
                    Overline("Connections")
                    ForEach(entry.connections, id: \.name) { link in
                        NavigationLink(value: link.name) {
                            Label(link.name, systemImage: "arrow.up.right")
                        }
                        if let meeting = link.meeting {
                            Overline("When they met")
                            evidence(meeting)
                        }
                        if let role = link.relationship, let passage = link.evidence {
                            Text(role).font(.hearthBody)
                            evidence(passage)
                        }
                        if let action = link.action, let passage = link.event {
                            Text(action).font(.hearthBody)
                            evidence(passage)
                        }
                    }
                }
                if !history.isEmpty {
                    Overline("Other chapters")
                    ForEach(history.indices, id: \.self) { index in evidence(history[index]) }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(24)
        }
        .navigationTitle(entry.name)
    }

    private func evidence(_ section: StoryGuideSection) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(section.chapter).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
            Text(section.text).font(.hearthBody)
        }
    }
}
#endif
