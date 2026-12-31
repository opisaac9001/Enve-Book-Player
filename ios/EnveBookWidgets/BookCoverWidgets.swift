import AppIntents
import SwiftUI
import WidgetKit

struct BookCoverWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: WidgetBooks.coverKind, intent: BookCoverConfiguration.self,
                               provider: CoverProvider<BookCoverConfiguration>()) { entry in
            WidgetCovers(entry: entry)
        }
        .configurationDisplayName("Book Cover")
        .description("Tap to play, pause or read. Edit to pin a book or show controls.")
        .supportedFamilies([.systemSmall, .systemMedium])
        .contentMarginsDisabled()
    }
}

struct BookshelfWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: WidgetBooks.shelfKind, intent: BookshelfConfiguration.self,
                               provider: CoverProvider<BookshelfConfiguration>()) { entry in
            WidgetCovers(entry: entry)
        }
        .configurationDisplayName("Bookshelf")
        .description("Pick up a recent book with a tap. Edit to show your reading goal or daily highlight instead.")
        .supportedFamilies([.systemMedium, .systemLarge])
        .contentMarginsDisabled()
    }
}

private protocol CoverOptions: WidgetConfigurationIntent {
    var book: WidgetBookChoice? { get }
    var progress: Bool { get }
    var percentage: Bool { get }
    var remaining: Bool { get }
}

extension BookCoverConfiguration: CoverOptions {}
extension BookshelfConfiguration: CoverOptions {}

private struct CoverEntry: TimelineEntry {
    var date = Date()
    let options: any CoverOptions
    let books: [WidgetBook]
    let images: [String: UIImage]
    var content = BookshelfContent.shelf
    var journal: WidgetJournalSnapshot?
}

private struct CoverProvider<Intent: CoverOptions>: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> CoverEntry {
        let books = (0..<6).map {
            WidgetBook(id: "\($0)", title: "Enve", author: "", isReader: false,
                       progress: 0.32, remaining: 2300, isPlaying: false)
        }
        return entry(Intent(), family: context.family, books: books)
    }

    func snapshot(for configuration: Intent, in context: Context) async -> CoverEntry {
        let books = WidgetBooks.books
        if books.isEmpty && context.isPreview { return placeholder(in: context) }
        return entry(configuration, family: context.family, books: books)
    }

    func timeline(for configuration: Intent, in context: Context) async -> Timeline<CoverEntry> {
        let value = entry(configuration, family: context.family, books: WidgetBooks.books)
        let calendar = Calendar.current
        guard value.content != .shelf,
              let midnight = calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: value.date))
        else { return Timeline(entries: [value], policy: .never) }
        // A goal or passage belongs to one local day. The app publishes the next one when it runs; nothing here refreshes it.
        var expired = value
        expired.date = midnight
        expired.journal = nil
        return Timeline(entries: [value, expired], policy: .never)
    }

    private func entry(_ options: Intent, family: WidgetFamily, books: [WidgetBook]) -> CoverEntry {
        if let content = (options as? BookshelfConfiguration)?.content, content != .shelf {
            let saved = WidgetBooks.journal
            let journal = saved?.dayKey == WidgetJournalSnapshot.dayKey(for: .now) ? saved : nil
            return CoverEntry(options: options, books: [], images: [:], content: content, journal: journal)
        }
        let count = options is BookshelfConfiguration ? (family == .systemLarge ? 6 : 3) : 1
        let selected = WidgetBook.selection(from: books, pin: options.book?.id, limit: count)
        var images = [String: UIImage]()
        for book in selected {
            if let url = WidgetBooks.directory?.appendingPathComponent(book.id) {
                images[book.id] = UIImage(contentsOfFile: url.path)
            }
        }
        return CoverEntry(options: options, books: selected, images: images)
    }
}

private struct WidgetCovers: View {
    let entry: CoverEntry
    @Environment(\.colorScheme) private var scheme
    @Environment(\.widgetFamily) private var family
    private var palette: HearthWidgetPalette { .resolve(scheme) }
    private var single: BookCoverConfiguration? { entry.options as? BookCoverConfiguration }

    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size
            if entry.content != .shelf {
                WidgetJournalPanel(content: entry.content, journal: entry.journal, palette: palette)
                    .frame(width: size.width, height: size.height)
            } else if let book = entry.books.first {
                if let single {
                    if family == .systemSmall {
                        cover(book, size: size)
                            .overlay(alignment: .topTrailing) {
                                if !book.isReader && single.openPlayer { open(book).padding(9) }
                            }
                            .overlay(alignment: .topLeading) {
                                if !book.isReader && single.controls { play(book).padding(9) }
                            }
                    } else {
                        HStack(spacing: 12) {
                            cover(book, size: CGSize(width: size.height, height: size.height))
                            VStack(alignment: .leading, spacing: 4) {
                                Text(book.title).font(.system(.headline, design: .serif)).lineLimit(2)
                                Text(book.author).font(.caption).lineLimit(1).foregroundStyle(palette.secondary)
                                if !book.isReader && (single.controls || single.openPlayer) {
                                    Spacer(minLength: 0)
                                    HStack(spacing: 4) {
                                        if single.controls {
                                            if book.isCurrent { skip(book, back: true) }
                                            play(book)
                                            if book.isCurrent { skip(book, back: false) }
                                        }
                                        if single.openPlayer { open(book) }
                                    }
                                }
                            }
                            .padding(.vertical, 14)
                            .padding(.trailing, 10)
                        }
                    }
                } else {
                    let rows = family == .systemLarge ? 2 : 1
                    let width = max(1, (size.width - 32) / 3)
                    let height = max(1, (size.height - 16 - CGFloat(rows - 1) * 8) / CGFloat(rows))
                    let nextUp = (entry.options as? BookshelfConfiguration)?.nextUp == true ? WidgetBook.nextUpID(in: entry.books) : nil
                    VStack(alignment: .leading, spacing: 8) {
                        ForEach(0..<rows, id: \.self) { row in
                            HStack(spacing: 8) {
                                ForEach(Array(entry.books.dropFirst(row * 3).prefix(3))) { item in
                                    cover(item, size: CGSize(width: width, height: height), isNextUp: item.id == nextUp)
                                        .clipShape(.rect(cornerRadius: 10))
                                }
                            }
                        }
                    }
                    .padding(8)
                    .frame(width: size.width, height: size.height)
                }
            } else {
                VStack(spacing: 8) {
                    Image(systemName: "books.vertical.fill").font(.title2).foregroundStyle(palette.ember)
                    Text(entry.options.book == nil ? "Open a book in Enve" : "Pinned book unavailable")
                        .font(.system(.subheadline, design: .serif)).multilineTextAlignment(.center)
                }
                .padding()
                .frame(width: size.width, height: size.height)
            }
        }
        .foregroundStyle(palette.text)
        .buttonStyle(.plain)
        .containerBackground(palette.background, for: .widget)
    }

    @ViewBuilder private func cover(_ book: WidgetBook, size: CGSize, isNextUp: Bool = false) -> some View {
        let prefix = isNextUp ? "Next up. " : ""
        let art = ZStack(alignment: .bottom) {
            if let image = entry.images[book.id] {
                Image(uiImage: image).resizable().scaledToFill()
                    .frame(width: size.width, height: size.height).clipped()
            } else {
                VStack(spacing: 6) {
                    Image(systemName: book.isReader ? "book" : "headphones").foregroundStyle(palette.ember)
                    Text(book.title).font(.system(.subheadline, design: .serif)).lineLimit(3)
                        .multilineTextAlignment(.center)
                }
                .padding(8)
                .frame(width: size.width, height: size.height)
                .background(palette.elevated)
            }
            VStack(spacing: 4) {
                if entry.options.percentage || (entry.options.remaining && book.remaining != nil) {
                    HStack(spacing: 4) {
                        if entry.options.percentage { Text(book.progress, format: .percent.precision(.fractionLength(0))) }
                        if entry.options.remaining, let seconds = book.remaining {
                            Text("\(Duration.seconds(seconds).formatted(.units(allowed: [.hours, .minutes], width: .narrow))) left")
                        }
                    }
                    .font(.caption2.bold().monospacedDigit()).lineLimit(1).minimumScaleFactor(0.7)
                    .foregroundStyle(.white).padding(.horizontal, 7).padding(.vertical, 4)
                    .background(.black.opacity(0.74), in: Capsule())
                }
                if entry.options.progress {
                    GeometryReader { proxy in
                        Capsule().fill(.black.opacity(0.65))
                            .overlay(alignment: .leading) {
                                Capsule().fill(palette.ember).frame(width: proxy.size.width * book.progress)
                            }
                    }
                    .frame(height: 5)
                }
            }
            .padding(10)
        }
        .frame(width: size.width, height: size.height).contentShape(Rectangle())
        .overlay(alignment: .topLeading) {
            if isNextUp {
                Text("Next up").font(.caption2.bold()).lineLimit(1).minimumScaleFactor(0.7)
                    .foregroundStyle(palette.onEmber).padding(.horizontal, 7).padding(.vertical, 3)
                    .background(palette.ember, in: Capsule()).padding(6)
            }
        }

        if book.isReader, let url = book.link {
            Link(destination: url) { art }.accessibilityLabel("\(prefix)Read \(book.title)")
        } else {
            Button(intent: BookCoverAction(book, "toggle")) { art }
                .accessibilityLabel("\(prefix)\(book.isPlaying ? "Pause" : "Play") \(book.title)")
        }
    }

    @ViewBuilder private func open(_ book: WidgetBook) -> some View {
        if let url = book.link {
            Link(destination: url) { icon("arrow.up.right") }.accessibilityLabel("Open player")
        }
    }

    private func play(_ book: WidgetBook) -> some View {
        Button(intent: BookCoverAction(book, "toggle")) {
            icon(book.isPlaying ? "pause.fill" : "play.fill")
        }.accessibilityLabel(book.isPlaying ? "Pause" : "Play")
    }

    private func skip(_ book: WidgetBook, back: Bool) -> some View {
        Button(intent: BookCoverAction(book, back ? "backward" : "forward")) {
            icon(back ? "gobackward" : "goforward")
        }.accessibilityLabel(back ? "Skip back" : "Skip forward")
    }

    private func icon(_ name: String) -> some View {
        Image(systemName: name).font(.subheadline.bold())
            .frame(width: 32, height: 32).foregroundStyle(.white)
            .background(.black.opacity(0.76), in: Circle())
    }
}

private struct WidgetJournalPanel: View {
    let content: BookshelfContent
    let journal: WidgetJournalSnapshot?
    let palette: HearthWidgetPalette

    @Environment(\.redactionReasons) private var redaction
    @Environment(\.widgetFamily) private var family

    // Only the built-in quotes are public. Anything else, including a snapshot that could not be read, is treated as private.
    private var isPrivate: Bool {
        content == .goal || journal?.highlight?.isPersonal != false
    }

    var body: some View {
        Group {
            if isPrivate && redaction.contains(.privacy) {
                generic("Unlock to see your journal")
            } else if content == .goal, let goal = journal?.goal {
                goalPanel(goal).privacySensitive()
            } else if content == .highlight, let highlight = journal?.highlight {
                highlightPanel(highlight).privacySensitive(highlight.isPersonal)
            } else {
                generic(content == .goal ? "Open Enve to see your reading goal" : "Open Enve for today’s highlight")
            }
        }
        .padding(16)
    }

    private func generic(_ message: String) -> some View {
        VStack(spacing: 8) {
            Image(systemName: "books.vertical.fill").font(.title2).foregroundStyle(palette.ember)
            Text(message).font(.system(.subheadline, design: .serif)).multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func goalPanel(_ goal: WidgetJournalSnapshot.Goal) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(goal.title.uppercased()).font(.caption2.bold()).foregroundStyle(palette.secondary).lineLimit(1)
            Text("\(goal.completedMinutes) of \(goal.targetMinutes) min")
                .font(.system(.title2, design: .serif).bold()).monospacedDigit().lineLimit(1).minimumScaleFactor(0.7)
            ProgressView(value: goal.fraction).tint(palette.ember)
            if goal.isPaused {
                Text("Paused").font(.caption).foregroundStyle(palette.secondary)
            } else if goal.streak > 0 {
                Label(goal.streak == 1 ? "1 in a row" : "\(goal.streak) in a row", systemImage: "flame.fill")
                    .font(.caption).foregroundStyle(palette.secondary)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    private func highlightPanel(_ highlight: WidgetJournalSnapshot.Highlight) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("\u{201C}\(highlight.text)\u{201D}")
                .font(.system(.body, design: .serif)).lineLimit(family == .systemLarge ? 11 : 4).minimumScaleFactor(0.8)
            Text(highlight.attribution).font(.caption).foregroundStyle(palette.secondary).lineLimit(1)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}
