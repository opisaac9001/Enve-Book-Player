#if os(iOS)
import SwiftUI

struct LibraryClubBallot: View {
    let model: LibraryClubRoomModel
    let room: LibraryClub.Room
    let initialBook: Book?

    @State private var query = ""
    @State private var results: [LibraryClub.Candidate]?
    @State private var searchError: String?
    @State private var start: LibraryClub.Nomination?
    @State private var useDeadline = false
    @State private var finishBy = Date.now.addingTimeInterval(14 * 86400)

    var body: some View {
        ClubPanel {
            Overline("Up next")
            Text("Choose a book").font(.hearthDisplay(22, weight: .semibold)).accessibilityAddTraits(.isHeader)
            if room.ballot.isEmpty {
                ClubNote("Nominate a title from this library to get the vote started.")
            } else {
                ClubNote("Each reader has one vote. Choose another book to move yours.")
            }
            ForEach(room.ballot) { nomination in
                Divider()
                Text(nomination.title).font(.hearthUI(17, weight: .semibold))
                ClubNote("\(nomination.votes) \(nomination.votes == 1 ? "vote" : "votes")")
                ViewThatFits(in: .horizontal) {
                    HStack { controls(nomination) }
                    VStack(alignment: .leading) { controls(nomination) }
                }
            }
            if room.ballot.count < 50 {
                Divider()
                nominationForm
            } else {
                ClubNote("The ballot is full.")
            }
        }
        .sheet(item: $start) { pick in
            NavigationStack {
                ClubPage {
                    ClubHeading(overline: "Start reading", title: pick.title)
                    if room.current != nil || room.restricted {
                        ClubNote("Starting this book will close the current discussion and reset the vote.")
                    } else {
                        ClubNote("Starting this book will reset the vote.")
                    }
                    Toggle("Set a finish date", isOn: $useDeadline)
                    if useDeadline {
                        DatePicker("Finish by", selection: $finishBy, in: Date.now..., displayedComponents: .date)
                    }
                    EmberButton(title: "Start reading", systemImage: "book") {
                        let end = Calendar.current.dateInterval(of: .day, for: finishBy)?.end.addingTimeInterval(-1)
                        start = nil
                        model.update(.start(pick.id, finishBy: useDeadline ? end : nil))
                    }
                }
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { start = nil } }
                }
            }
            .presentationDetents([.medium, .large])
            .hearthPresentationBackground()
        }
    }

    @ViewBuilder private func controls(_ nomination: LibraryClub.Nomination) -> some View {
        QuietButton(title: nomination.mine ? "Your vote" : "Vote", systemImage: nomination.mine ? "checkmark.circle" : "circle") {
            model.update(.vote(nomination.id))
        }
        .disabled(nomination.mine)
        if room.host {
            QuietButton(title: "Start read", systemImage: "book") { start = nomination }
        }
    }

    private func available(_ bookID: Int) -> Bool {
        room.current?.bookId != bookID && !room.ballot.contains { $0.bookId == bookID }
    }

    @ViewBuilder private var nominationForm: some View {
        if let initialBook, let id = model.api.source.bookID(for: initialBook), available(id) {
            Text(initialBook.title).font(.hearthUI(17, weight: .medium))
            EmberButton(title: "Nominate this book", systemImage: "plus") {
                model.update(.nominate(id))
            }
        }
        Text("Search books to nominate")
            .font(.hearthCaption)
        HearthSearchControl(text: $query, prompt: "Title, author or series", fieldID: "library-clubs-search")
            .task(id: query) { await search(query.clubTrimmed) }
        if let searchError {
            ClubErrorLine(message: searchError)
        } else if let results {
            if results.isEmpty { ClubNote("No matching books in this library.") }
            ForEach(results) { book in
                VStack(alignment: .leading, spacing: 4) {
                    Text(book.title ?? "Untitled").font(.hearthUI(16, weight: .medium))
                    if !book.authors.isEmpty { ClubNote(book.authors.joined(separator: ", ")) }
                    ClubNote(([book.libraryName] + book.formats.map { $0.uppercased() }).joined(separator: " · "))
                    if available(book.id) {
                        Button("Nominate", systemImage: "plus.circle") {
                            model.update(.nominate(book.id)) { query = "" }
                        }
                        .frame(minHeight: 44)
                        .accessibilityLabel("Nominate \(book.title ?? "Untitled")")
                    } else {
                        ClubNote("Already selected")
                    }
                }
            }
        } else if !query.clubTrimmed.isEmpty {
            ProgressView()
        }
    }

    private func search(_ value: String) async {
        results = nil
        searchError = nil
        guard !value.isEmpty else { return }
        guard value.unicodeScalars.count <= 500 else {
            searchError = "Search with up to 500 characters."
            return
        }
        do {
            try await Task.sleep(for: .milliseconds(320))
            let matches = try await model.api.search(value)
            if query.clubTrimmed == value { results = matches }
        } catch {
            if query.clubTrimmed == value { searchError = error.libraryClubMessage }
        }
    }
}
#endif
