#if os(iOS)
import SwiftUI

struct JournalCollageEditor: View {
    let model: JournalRecapModel
    let session: ProfileSession

    @Environment(\.hearth) private var hearth
    @Environment(\.colorScheme) private var scheme
    @Environment(\.mantelInset) private var mantelInset
    @State private var custom = false
    @State private var start: Date
    @State private var end: Date
    @State private var hidden = Set<String>()
    @State private var appearance = JournalCollageAppearance()
    @AppStorage private var theme: Hearth.Mode
    @State private var page = 0
    @State private var previewArt: [String: JournalCollageArtwork] = [:]
    @State private var loadedArtwork: ArtworkPage?
    @State private var exporting = false
    @State private var exportTask: Task<Void, Never>?
    @State private var exportError: String?
    @State private var share: JournalCollageShare?

    private struct ArtworkPage: Equatable {
        let ids: [String]
        let columns: Int
    }

    init(model: JournalRecapModel, session: ProfileSession) {
        self.model = model
        self.session = session
        let saved = session.defaults.data(forKey: "journal.collage.appearance").flatMap {
            try? JSONDecoder().decode(JournalCollageAppearance.self, from: $0)
        }
        _appearance = State(initialValue: saved ?? JournalCollageAppearance())
        _theme = AppStorage(wrappedValue: .system, "journal.collage.theme", store: session.defaults)
        _start = State(initialValue: model.period.start)
        _end = State(initialValue: min(model.period.end.addingTimeInterval(-1), .now))
    }

    private var dates: ClosedRange<Date> {
        let calendar = Calendar.current
        let lower = calendar.startOfDay(for: custom ? start : model.period.start)
        let upper = calendar.startOfDay(for: custom ? end : min(model.period.end.addingTimeInterval(-1), .now))
        return lower...upper
    }

    private var periodTitle: String {
        custom
            ? dates.lowerBound.formatted(date: .abbreviated, time: .omitted) + " – " + dates.upperBound.formatted(date: .abbreviated, time: .omitted)
            : model.title(for: model.period)
    }

    var body: some View {
        let books = model.collageBooks(from: dates.lowerBound, through: dates.upperBound)
        let visible = books.filter { !hidden.contains($0.id) }
        let columns = appearance.columnCount(for: visible.count)
        let perPage = columns * columns
        let pages = max(1, (visible.count + perPage - 1) / perPage)
        let index = min(page, pages - 1)
        let slice = visible[(index * perPage)..<min((index + 1) * perPage, visible.count)]
        let artworkPage = ArtworkPage(ids: slice.map(\.id), columns: columns)
        let totals = JournalCollageTotals(books: visible)
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if visible.isEmpty {
                    JournalCard {
                        JournalQuietNote(text: books.isEmpty
                            ? "No books with recorded activity in these dates."
                            : "Choose at least one book to share.")
                    }
                } else {
                    JournalCollagePreview(poster: poster(slice, artwork: previewArt, index: index, pages: pages, total: visible.count, totals: totals),
                            titles: slice.map(\.book.title))
                    if pages > 1 {
                        HStack {
                            Button("Previous page") { page = index - 1 }.disabled(index == 0)
                            Spacer()
                            Text("\(index + 1) / \(pages)").font(.hearthCaption)
                            Spacer()
                            Button("Next page") { page = index + 1 }.disabled(index + 1 == pages)
                        }
                    }
                    Button {
                        exportTask = Task { await export(visible, perPage: perPage, pages: pages, totals: totals) }
                    } label: {
                        HStack {
                            if exporting || loadedArtwork != artworkPage { ProgressView() }
                            Label(exporting ? "Preparing poster…" : (loadedArtwork == artworkPage ? "Share poster" : "Loading covers…"), systemImage: "square.and.arrow.up")
                        }
                        .font(.hearthUI(16, weight: .semibold))
                        .padding(.vertical, 14)
                        .frame(maxWidth: .infinity)
                        .foregroundStyle(hearth.readableOnEmber)
                        .background(hearth.ember, in: Capsule())
                    }
                    .accessibilityIdentifier("journal.collage.share")
                    .disabled(loadedArtwork != artworkPage || exporting)
                    if let exportError { Text(exportError).foregroundStyle(hearth.statusError) }
                }
                settings
                if !books.isEmpty {
                    NavigationLink {
                        List(books) { entry in
                            Toggle(isOn: Binding {
                                !hidden.contains(entry.id)
                            } set: { included in
                                if included { hidden.remove(entry.id) } else { hidden.insert(entry.id) }
                            }) {
                                VStack(alignment: .leading) {
                                    Text(entry.book.title)
                                    if let author = entry.book.author { Text(author).font(.caption).foregroundStyle(hearth.textSecondary) }
                                }
                            }
                            .listRowBackground(hearth.bgElevated)
                        }
                        .scrollContentBackground(.hidden)
                        .background(HearthBackground())
                        .navigationTitle("Choose books")
                        .tint(hearth.ember)
                    } label: {
                        JournalLinkRow(glyph: "checklist", title: "Choose books", subtitle: "\(visible.count) of \(books.count) included")
                    }
                }
                Text("Uses books with saved reading or listening sessions in this profile. Older history may be incomplete.")
                    .font(.hearthCaption).foregroundStyle(hearth.textSecondary)
            }
            .padding(.horizontal, 20).padding(.top, 12).padding(.bottom, mantelInset + 16)
        }
        .disabled(exporting)
        .background(HearthBackground())
        .foregroundStyle(hearth.text)
        .tint(hearth.ember)
        .navigationTitle("Cover collage")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: artworkPage) {
            loadedArtwork = nil
            previewArt = [:]
            let loaded = await artwork(for: slice, columns: columns)
            guard !Task.isCancelled else { return }
            previewArt = loaded
            loadedArtwork = artworkPage
        }
        .onChange(of: dates) { page = 0 }
        .onChange(of: appearance) { _, value in
            if let data = try? JSONEncoder().encode(value) {
                session.defaults.set(data, forKey: "journal.collage.appearance")
            }
        }
        .onDisappear { exportTask?.cancel() }
        .sheet(item: $share) { item in
            JournalCollageActivitySheet(share: item)
        }
    }

    private var settings: some View {
        JournalCard {
            LabeledContent("Date range") {
                Picker("Date range", selection: $custom) {
                    Text("Recap").tag(false)
                    Text("Custom").tag(true)
                }
                .labelsHidden()
            }
            if custom {
                DatePicker("From", selection: $start, in: ...end, displayedComponents: .date)
                DatePicker("Through", selection: $end, in: start...max(start, .now), displayedComponents: .date)
            }
            LabeledContent("Artwork") {
                Picker("Artwork", selection: $appearance.crop) {
                    Text("Full cover").tag(false)
                    Text("Square crop").tag(true)
                }
                .labelsHidden()
            }
            LabeledContent("Columns") {
                Picker("Columns", selection: $appearance.columns) {
                    Text("Auto").tag(0)
                    ForEach(2...6, id: \.self) { Text($0.formatted()).tag($0) }
                }
                .labelsHidden()
            }
            LabeledContent("Appearance") {
                Picker("Appearance", selection: $theme) {
                    Text("System").tag(Hearth.Mode.system)
                    Text("Light").tag(Hearth.Mode.paper)
                    Text("Dark").tag(Hearth.Mode.ink)
                }
                .labelsHidden()
            }
            Toggle("Show stats", isOn: $appearance.stats)
            Toggle("Genre breakdown", isOn: $appearance.genres)
            Toggle("Activity heatmap", isOn: $appearance.heatmap)
        }
        .pickerStyle(.menu)
    }

    private func poster(_ slice: ArraySlice<JournalCollageBook>, artwork: [String: JournalCollageArtwork],
                        index: Int, pages: Int, total: Int, totals: JournalCollageTotals) -> JournalCollagePoster {
        JournalCollagePoster(books: slice, artwork: artwork, title: periodTitle, dates: dates, page: index, pages: pages,
                             count: total, totals: totals, appearance: appearance,
                             palette: Hearth.palette(for: theme.preferredColorScheme ?? scheme, accent: hearth.ember))
    }

    private func artwork(for entries: ArraySlice<JournalCollageBook>, columns: Int) async -> [String: JournalCollageArtwork] {
        var result: [String: JournalCollageArtwork] = [:]
        let pixels = 960 / CGFloat(columns)
        let side = CGSize(width: pixels, height: pixels)
        var next = entries.startIndex
        while next < entries.endIndex, !Task.isCancelled, !session.isRetired {
            let chunk = entries[next..<min(next + 4, entries.endIndex)]
            await withTaskGroup(of: (String, UIImage?).self) { group in
                for entry in chunk {
                    let id = entry.id
                    let book = entry.book
                    group.addTask { [session] in
                        guard !Task.isCancelled, let image = await CachedAsyncCoverImage.artwork(for: book, profile: session) else {
                            return (id, nil)
                        }
                        return (id, await image.byPreparingThumbnail(ofSize: side) ?? image)
                    }
                }
                for await (id, image) in group {
                    if let image { result[id] = JournalCollageArtwork(image: image, background: AmbientColorStore.color(from: image)) }
                }
            }
            next = chunk.endIndex
        }
        return result
    }

    private func export(_ visible: [JournalCollageBook], perPage: Int, pages: Int, totals: JournalCollageTotals) async {
        guard !exporting else { return }
        exporting = true
        exportError = nil
        defer { exporting = false }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("Enve-Collage-" + UUID().uuidString, isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            var urls: [URL] = []
            for index in 0..<pages {
                try Task.checkCancellation()
                let slice = visible[(index * perPage)..<min((index + 1) * perPage, visible.count)]
                let columns = appearance.columnCount(for: visible.count)
                let key = ArtworkPage(ids: slice.map(\.id), columns: columns)
                let art = loadedArtwork == key ? previewArt : await artwork(for: slice, columns: columns)
                try Task.checkCancellation()
                guard !session.isRetired else { throw CancellationError() }
                let renderer = ImageRenderer(content: poster(slice, artwork: art, index: index, pages: pages, total: visible.count, totals: totals))
                renderer.scale = 3
                guard let data = renderer.uiImage?.pngData() else { throw CocoaError(.fileWriteUnknown) }
                let url = directory.appendingPathComponent(String(format: "Enve Collage %03d.png", index + 1))
                try await Task.detached(priority: .userInitiated) { try data.write(to: url, options: .atomic) }.value
                urls.append(url)
            }
            try Task.checkCancellation()
            share = JournalCollageShare(urls: urls, directory: directory)
        } catch {
            try? FileManager.default.removeItem(at: directory)
            if !Task.isCancelled && !session.isRetired { exportError = "Couldn’t prepare the poster. Please try again." }
        }
    }
}

private struct JournalCollagePreview: View {
    let poster: JournalCollagePoster
    let titles: [String]
    @State private var height = JournalCollagePoster.width

    var body: some View {
        Color.clear
            .aspectRatio(JournalCollagePoster.width / height, contentMode: .fit)
            .overlay {
                GeometryReader { geometry in
                    poster
                        .fixedSize()
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = max(1, $0) }
                        .scaleEffect(geometry.size.width / JournalCollagePoster.width, anchor: .topLeading)
                }
            }
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Cover collage preview")
            .accessibilityValue(accessibleSummary)
    }

    private var accessibleSummary: String {
        var parts = [poster.title, "Page \(poster.page + 1) of \(poster.pages)"] + titles
        if poster.appearance.stats {
            parts.append("Listening " + HearthFormat.duration(Double(poster.totals.listening)))
            parts.append("Reading " + HearthFormat.duration(Double(poster.totals.reading)))
        }
        if poster.appearance.stats || poster.appearance.heatmap {
            parts.append("Active days: \(poster.totals.daily.count)")
        }
        if poster.appearance.genres {
            parts += poster.totals.genres.prefix(5).map { "\($0.name), \($0.books)" }
        }
        return parts.joined(separator: ". ")
    }
}

private struct JournalCollageShare: Identifiable {
    let urls: [URL]
    let directory: URL
    var id: URL { directory }
}

private struct JournalCollageActivitySheet: UIViewControllerRepresentable {
    let share: JournalCollageShare
    @Environment(\.dismiss) private var dismiss

    func makeCoordinator() -> URL { share.directory }

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: share.urls, applicationActivities: nil)
        controller.completionWithItemsHandler = { _, _, _, _ in
            Task { @MainActor in dismiss() }
        }
        return controller
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}

    static func dismantleUIViewController(_ controller: UIActivityViewController, coordinator: URL) {
        try? FileManager.default.removeItem(at: coordinator)
    }
}
#endif
