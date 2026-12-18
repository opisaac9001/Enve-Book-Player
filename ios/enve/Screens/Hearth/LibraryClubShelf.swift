#if os(iOS)
import SwiftUI

struct LibraryClubShelf: View {
    let sources: [LibraryClubSource]
    let session: ProfileSession
    let revision: Int
    let open: (HearthClubDestination) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.scenePhase) private var scenePhase
    @State private var entries: [Entry] = []

    private struct Scope: Equatable {
        let sources: [LibraryClubSource]
        let revision: Int
        let active: Bool
    }

    private struct Entry: Identifiable {
        let source: LibraryClubSource
        let read: LibraryClub.Agenda
        let cover: Book?
        var id: String { "\(source.id)_\(read.id)" }
    }

    var body: some View {
        let scope = Scope(sources: sources, revision: revision, active: scenePhase == .active)
        let visible = entries.filter { sources.contains($0.source) }
        VStack(alignment: .leading, spacing: 12) {
            ShelfHeader(title: "Book Clubs", actionTitle: "All clubs") { open(.all) }
            if !visible.isEmpty {
                ScrollView(.horizontal) {
                    LazyHStack(alignment: .top, spacing: 14) {
                        ForEach(visible) { entry in
                            Button { open(.library(entry.source, entry.read.clubId)) } label: {
                                card(entry)
                            }
                            .buttonStyle(PressableStyle())
                            .accessibilityElement(children: .combine)
                        }
                    }
                    .padding(.horizontal, 24)
                }
                .scrollIndicators(.hidden)
            }
        }
        .accessibilityIdentifier("hearth-library-clubs")
        .task(id: scope) {
            guard scope.active else { return }
            var agenda = [Entry]()
            for source in sources {
                let api = LibraryClubsAPI(source: source, session: session)
                guard let reads = try? await api.agenda(), !reads.isEmpty else { continue }
                let ids = Set(reads.map { "\(source.id)_\($0.bookId)" })
                let covers = await session.bookStore.booksByAnyIds(ids)
                guard !Task.isCancelled else { return }
                for read in reads {
                    let candidate = covers["\(source.id)_\(read.bookId)"]
                    let cover = candidate.flatMap { source.bookID(for: $0) == read.bookId ? $0 : nil }
                    agenda.append(Entry(source: source, read: read, cover: cover))
                }
            }
            if !Task.isCancelled { entries = agenda }
        }
    }

    private func card(_ entry: Entry) -> some View {
        HStack(spacing: 14) {
            if let book = entry.cover {
                ShelfCoverCell(book: book, width: 60, cellRatio: 1.45, showsProgress: false)
                    .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(entry.read.name).font(.hearthUI(13, weight: .semibold)).foregroundStyle(hearth.ember)
                Text(entry.read.title).font(.hearthDisplay(18, weight: .medium)).foregroundStyle(hearth.text)
                    .lineLimit(2)
                if let date = entry.read.startsAt {
                    ClubNote("Meeting · \(date.formatted(date: .abbreviated, time: .shortened))")
                } else if let date = entry.read.finishBy {
                    ClubNote("Finish by \(date.formatted(date: .abbreviated, time: .omitted))")
                }
                if sources.count > 1 { ClubNote(entry.source.label) }
            }
            .multilineTextAlignment(.leading)
        }
        .padding(14)
        .frame(width: 298, alignment: .leading)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusInner))
    }
}
#endif
