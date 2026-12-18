#if os(iOS)
import SwiftUI
import UIKit

struct JournalRecapScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(EnveEngine.self) private var engine

    private let profileSession: ProfileSession
    @State private var model: JournalRecapModel
    @State private var shareImage: UIImage?
    @State private var shareImageText: String?
    @Environment(\.scenePhase) private var scenePhase

    init(profileSession: ProfileSession) {
        self.profileSession = profileSession
        _model = State(initialValue: JournalRecapModel(profileSession: profileSession))
    }

    var body: some View {
        let title = model.title(for: model.period)
        let shareText = model.shareText()
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                JournalScreenHeader(overline: "Looking back", title: "Recaps")

                scopePicker
                periodNavigator(title: title)

                if !model.isLoaded {
                    JournalLoadingNote(text: "Gathering the pages…")
                } else if model.recap.isEmpty {
                    JournalCard {
                        JournalQuietNote(
                            text: model.recap.isInProgress
                                ? "Nothing recorded yet in \(title)."
                                : "No listening or reading was recorded in \(title)."
                        )
                    }
                } else {
                    totalsCard
                    if hasLeaders {
                        leadersCard
                    }
                    if !model.moments.isEmpty {
                        momentsCard
                    }
                    shareCard(title: title, text: shareText)
                }

                if model.isLoaded {
                    NavigationLink {
                        JournalCollageEditor(model: model, session: profileSession)
                    } label: {
                        Label("Share cover collage", systemImage: "square.grid.3x3.fill")
                            .font(.hearthUI(16, weight: .semibold))
                            .foregroundStyle(hearth.text)
                            .frame(maxWidth: .infinity, minHeight: 52)
                            .background(HearthChromeBackground(shape: .capsule, fill: hearth.bgElevated, stroke: hearth.hairline, tint: hearth.bgElevated))
                    }
                    .accessibilityIdentifier("journal.collage.open")

                    Text("Based on this profile’s saved sessions, grouped by the day they ended. Listening includes podcasts. Older history may be incomplete. Completion counts aren’t available because finish dates weren’t recorded.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .hearthBackBar()
        .toolbarBackground(.hidden, for: .navigationBar)
        .refreshable { await model.refresh() }
        .task { await model.refresh() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { Task { await model.refresh() } }
        }
        .task(id: shareText) {
            shareImage = model.isLoaded && !model.recap.isEmpty ? renderShareImage(title: title) : nil
            shareImageText = shareText
        }
    }

    private var scopePicker: some View {
        HStack(spacing: 8) {
            ForEach(JournalRecapScope.allCases) { scope in
                HearthChip(title: scope.title, isSelected: model.scope == scope) {
                    model.scope = scope
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Recap length")
    }

    private func periodNavigator(title: String) -> some View {
        let unit = model.scope.title.lowercased()
        return HStack(spacing: 12) {
            GlyphButton(systemImage: "chevron.left", label: "Previous \(unit)") {
                model.showPrevious()
            }
            .disabled(!model.canShowPrevious)
            .opacity(model.canShowPrevious ? 1 : 0.35)

            VStack(spacing: 4) {
                Text(title)
                    .font(.hearthDisplay(24, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)
                if let context = model.dateContext() {
                    Text(context)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .multilineTextAlignment(.center)
                }
            }
            .frame(maxWidth: .infinity)

            GlyphButton(systemImage: "chevron.right", label: "Next \(unit)") {
                model.showNext()
            }
            .disabled(!model.canShowNext)
            .opacity(model.canShowNext ? 1 : 0.35)
        }
    }

    private var totalsCard: some View {
        let activity = model.recap.activity
        return JournalCard("Reading & listening") {
            JournalAllTimeFigure(seconds: activity.totalSeconds)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Total time, \(HearthFormat.duration(activity.totalSeconds))")

            LazyVGrid(columns: columns, alignment: .leading, spacing: 18) {
                JournalStatTile(value: HearthFormat.duration(activity.listeningSeconds), label: "Listening")
                JournalStatTile(value: HearthFormat.duration(activity.readingSeconds), label: "Reading")
                JournalStatTile(value: activity.activeDays.formatted(), label: "Active days")
                JournalStatTile(value: activity.sessions.formatted(), label: "Sessions")
                if activity.pagesRead > 0 {
                    JournalStatTile(value: activity.pagesRead.formatted(), label: "Pages turned")
                }
            }

            if let day = model.recap.busiestDay {
                HStack(alignment: .firstTextBaseline) {
                    Text("Busiest day")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                    Spacer()
                    Text("\(day.date.formatted(.dateTime.month(.wide).day())) · \(HearthFormat.duration(day.seconds))")
                        .font(.hearthUI(14, weight: .medium))
                        .foregroundStyle(hearth.text)
                        .multilineTextAlignment(.trailing)
                }
                .accessibilityElement(children: .combine)
            }
        }
    }

    private var hasLeaders: Bool {
        let activity = model.recap.activity
        return activity.topBook != nil || activity.topAuthor != nil || activity.topNarrator != nil
    }

    private var leadersCard: some View {
        let activity = model.recap.activity
        return JournalCard("Most time with") {
            if let entry = activity.topBook {
                NavigationLink {
                    BookDetailScreen(book: entry.book)
                } label: {
                    HStack(spacing: 12) {
                        CoverTile(book: entry.book, width: 44)
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Overline("Top title", color: hearth.textTertiary)
                            Text(entry.book.title)
                                .font(.hearthUI(16, weight: .medium))
                                .foregroundStyle(hearth.text)
                                .lineLimit(2)
                            if let author = entry.book.author?.trimmingCharacters(in: .whitespacesAndNewlines), !author.isEmpty {
                                Text(author)
                                    .font(.hearthCaption)
                                    .foregroundStyle(hearth.textSecondary)
                                    .lineLimit(1)
                            }
                        }
                        Spacer(minLength: 8)
                        Text(HearthFormat.duration(entry.seconds))
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityElement(children: .combine)
            }
            if let author = activity.topAuthor {
                leader(label: "Top author", entry: author)
            }
            if let narrator = activity.topNarrator {
                leader(label: "Top narrator", entry: narrator)
            }
        }
    }

    private var momentsCard: some View {
        JournalCard("Moments to revisit") {
            Text("Private to you. Shared summaries and images include only the moments you turn on.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            ForEach(model.moments) { moment in
                VStack(alignment: .leading, spacing: 10) {
                    momentLink(moment)
                    Toggle(isOn: sharesBinding(moment.kind)) {
                        Text("Include in share")
                            .font(.hearthUI(14, weight: .medium))
                            .foregroundStyle(hearth.textSecondary)
                    }
                    .tint(hearth.ember)
                    .accessibilityLabel("Include \(moment.label.lowercased()) in share")
                }
                if moment.kind != model.moments.last?.kind {
                    Rectangle()
                        .fill(hearth.hairline)
                        .frame(height: 1)
                        .accessibilityHidden(true)
                }
            }
        }
    }

    @ViewBuilder
    private func momentLink(_ moment: JournalRecapMoment) -> some View {
        switch moment.kind {
        case .bookmark:
            if let book = moment.book, let position = moment.position {
                Button {
                    engine.playback.play(book, from: position)
                } label: {
                    momentRow(moment, glyph: "play.circle")
                }
                .buttonStyle(PressableStyle())
                .accessibilityHint("Plays from this bookmark")
            } else {
                momentRow(moment, glyph: nil)
            }
        case .passage:
            if let book = moment.book, let locator = moment.readerLocator {
                reopenButton(book: book, locator: locator, moment: moment, hint: "Opens the book at this passage")
            } else if let book = moment.book {
                NavigationLink {
                    BookDetailScreen(book: book)
                } label: {
                    momentRow(moment, glyph: "chevron.right")
                }
                .buttonStyle(PressableStyle())
                .accessibilityHint("Opens the book")
            } else {
                momentRow(moment, glyph: nil)
            }
        case .word:
            if let book = moment.book, let locator = moment.readerLocator {
                reopenButton(book: book, locator: locator, moment: moment, hint: "Opens the book where you saved this word")
            } else {
                NavigationLink {
                    VocabularyHubScreen()
                } label: {
                    momentRow(moment, glyph: "chevron.right")
                }
                .buttonStyle(PressableStyle())
                .accessibilityHint("Opens your vocabulary")
            }
        }
    }

    private func reopenButton(book: Book, locator: String, moment: JournalRecapMoment, hint: String) -> some View {
        Button {
            engine.playback.openEbook(book, at: locator)
        } label: {
            momentRow(moment, glyph: "book")
        }
        .buttonStyle(PressableStyle())
        .accessibilityHint(hint)
    }

    private func momentRow(_ moment: JournalRecapMoment, glyph: String?) -> some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Overline(moment.label, color: hearth.textTertiary)
                Text(moment.kind == .passage ? "\u{201C}\(moment.text)\u{201D}" : moment.text)
                    .font(moment.kind == .bookmark ? .hearthUI(16, weight: .medium) : .hearthDisplay(17, weight: .regular))
                    .foregroundStyle(hearth.text)
                    .lineLimit(moment.kind == .passage ? 5 : 2)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
                if let detail = momentDetail(moment) {
                    Text(detail)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                }
            }
            Spacer(minLength: 8)
            if let glyph {
                Image(systemName: glyph)
                    .font(.hearthUI(14, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .accessibilityHidden(true)
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }

    private func momentDetail(_ moment: JournalRecapMoment) -> String? {
        let note = moment.note?.trimmingCharacters(in: .whitespacesAndNewlines)
        let parts = [
            moment.book?.title,
            moment.position.map { PlaybackTime.clock($0) },
            note?.isEmpty == false ? note : nil,
        ].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private func sharesBinding(_ kind: JournalRecapMoment.Kind) -> Binding<Bool> {
        Binding {
            model.sharedMoments.contains(kind)
        } set: { included in
            if included {
                model.sharedMoments.insert(kind)
            } else {
                model.sharedMoments.remove(kind)
            }
        }
    }

    private func shareCard(title: String, text: String) -> some View {
        JournalCard("Share") {
            Text(text)
                .font(.hearthUI(14))
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
                .background {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(hearth.bgSunken)
                }
                .textSelection(.enabled)

            Text(model.selectedMoments.isEmpty
                ? "Share this summary or an image of its totals and leading titles. Your moments stay private."
                : "Share this summary or an image of its totals, leading titles and the moments you included.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)

            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) { shareButtons(title: title, text: text) }
                VStack(alignment: .leading, spacing: 12) { shareButtons(title: title, text: text) }
            }
        }
    }

    @ViewBuilder
    private func shareButtons(title: String, text: String) -> some View {
        ShareLink(
            item: text,
            subject: Text("\(title) reading recap"),
            preview: SharePreview("\(title) reading recap (text)")
        ) {
            Label("Share summary", systemImage: "square.and.arrow.up")
                .font(.hearthUI(16, weight: .semibold))
                .foregroundStyle(HearthPalette.readableForeground(on: hearth.ember, dark: hearth.onEmber))
                .padding(.horizontal, 24)
                .padding(.vertical, 14)
                .frame(minHeight: 52)
                .background {
                    HearthChromeBackground(shape: .capsule, fill: hearth.ember, tint: hearth.ember)
                }
        }
        .buttonStyle(PressableStyle())

        if let shareImage, shareImageText == text {
            let image = Image(uiImage: shareImage)
            ShareLink(
                item: image,
                preview: SharePreview("\(title) reading recap (image)", image: image)
            ) {
                Label("Share image", systemImage: "photo")
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 12)
                    .frame(minHeight: 48)
                    .background {
                        HearthChromeBackground(shape: .capsule, fill: hearth.bgElevated, stroke: hearth.hairline, tint: hearth.bgElevated)
                    }
            }
            .buttonStyle(PressableStyle())
        }
    }

    private func leader(label: String, entry: JournalInsightNamedEntry) -> some View {
        HStack(alignment: .firstTextBaseline) {
            VStack(alignment: .leading, spacing: 2) {
                Overline(label, color: hearth.textTertiary)
                Text(entry.name)
                    .font(.hearthUI(16, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
            }
            Spacer()
            Text(HearthFormat.duration(entry.seconds))
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .accessibilityElement(children: .combine)
    }

    private var columns: [GridItem] {
        Array(
            repeating: GridItem(.flexible(), spacing: 14, alignment: .leading),
            count: dynamicTypeSize.isAccessibilitySize ? 1 : 2
        )
    }

    private func renderShareImage(title: String) -> UIImage? {
        let renderer = ImageRenderer(
            content: JournalRecapCard(
                title: title,
                context: model.dateContext(),
                activity: model.recap.activity,
                tint: Hearth.accent,
                moments: model.selectedMoments
            )
        )
        renderer.scale = 3
        return renderer.uiImage
    }
}
#endif
