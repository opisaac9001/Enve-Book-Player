#if os(iOS)
import SwiftUI

struct JournalCollageAppearance: Equatable, Codable {
    var columns = 0
    var crop = false
    var stats = false
    var genres = false
    var heatmap = false

    func columnCount(for count: Int) -> Int {
        columns == 0 ? min(6, max(1, Int(ceil(sqrt(Double(count)))))) : columns
    }
}

struct JournalCollageArtwork {
    let image: UIImage
    let background: Color
}

struct JournalCollagePoster: View {
    let books: ArraySlice<JournalCollageBook>
    let artwork: [String: JournalCollageArtwork]
    let title: String
    let dates: ClosedRange<Date>
    let page: Int
    let pages: Int
    let count: Int
    let totals: JournalCollageTotals
    let appearance: JournalCollageAppearance
    let palette: HearthPalette

    static let width: CGFloat = 360
    private var columns: Int { appearance.columnCount(for: count) }
    private var tileSize: CGFloat { (Self.width - 40 - CGFloat(columns - 1) * 3) / CGFloat(columns) }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 3) {
                Text("BOOKS I SPENT TIME WITH")
                    .font(.hearthUI(9, weight: .semibold)).tracking(1.4)
                    .foregroundStyle(palette.textSecondary)
                Text(title)
                    .font(.hearthDisplay(27, weight: .semibold))
                    .lineLimit(2).minimumScaleFactor(0.8)
            }
            VStack(alignment: .leading, spacing: 3) {
                ForEach(Array(stride(from: books.startIndex, to: books.endIndex, by: columns)), id: \.self) { row in
                    HStack(spacing: 3) {
                        ForEach(books[row..<min(row + columns, books.endIndex)]) { entry in
                            ZStack {
                                if let art = artwork[entry.id] {
                                    art.background
                                    Image(uiImage: art.image)
                                        .resizable()
                                        .aspectRatio(contentMode: appearance.crop ? .fill : .fit)
                                        .frame(width: tileSize, height: tileSize)
                                } else {
                                    palette.bgElevated
                                    Text(verbatim: entry.book.title)
                                        .font(.hearthDisplay(min(22, tileSize * 0.17), weight: .semibold))
                                        .multilineTextAlignment(.center)
                                        .lineLimit(5).minimumScaleFactor(0.65)
                                        .padding(4)
                                }
                            }
                            .frame(width: tileSize, height: tileSize)
                            .clipped()
                        }
                    }
                }
            }
            if appearance.stats {
                HStack(spacing: 18) {
                    metric("Listening", HearthFormat.duration(Double(totals.listening)))
                    metric("Reading", HearthFormat.duration(Double(totals.reading)))
                    metric("Active days", totals.daily.count.formatted())
                }
            }
            if appearance.heatmap {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Activity").font(.hearthUI(11, weight: .semibold))
                    heatmap
                }
            }
            if appearance.genres {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Top genres by book count").font(.hearthUI(11, weight: .semibold))
                    if totals.genres.isEmpty {
                        Text("Genre information unavailable").font(.hearthUI(10))
                    } else {
                        ForEach(Array(totals.genres.prefix(5)), id: \.name) { genre in
                            HStack(spacing: 6) {
                                Text(verbatim: genre.name).lineLimit(1).frame(width: 108, alignment: .leading)
                                Capsule().fill(palette.ember)
                                    .frame(width: 110 * CGFloat(genre.books) / CGFloat(totals.genres[0].books), height: 4)
                                Text(genre.books.formatted())
                            }
                            .font(.hearthUI(10))
                        }
                    }
                }
            }
            HStack {
                Text("Enve").font(.hearthDisplay(14, weight: .semibold))
                Spacer()
                if pages > 1 {
                    Text("Page \(page + 1) of \(pages)").font(.hearthUI(10))
                }
            }
            .foregroundStyle(palette.textSecondary)
        }
        .frame(width: Self.width - 40, alignment: .leading)
        .padding(20)
        .background(palette.bg)
        .foregroundStyle(palette.text)
        .environment(\.dynamicTypeSize, .large)
    }

    private func metric(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(value).font(.hearthDisplay(18, weight: .semibold))
            Text(title).font(.hearthUI(10)).foregroundStyle(palette.textSecondary)
        }
    }

    private var heatmap: some View {
        let calendar = Calendar.current
        let start = calendar.startOfDay(for: dates.lowerBound)
        let end = calendar.startOfDay(for: dates.upperBound)
        let dayCount = max(1, (calendar.dateComponents([.day], from: start, to: end).day ?? 0) + 1)
        let daysPerCell = (dayCount + 370) / 371
        let cells = (dayCount + daysPerCell - 1) / daysPerCell
        let columns = (cells + 6) / 7
        let values = totals.daily.reduce(into: [Int: Int]()) { result, item in
            let day = calendar.dateComponents([.day], from: start, to: item.key).day ?? 0
            result[day / daysPerCell, default: 0] += item.value
        }
        let maximum = Double(values.values.max() ?? 1)
        let cell = min(8, (Self.width - 40) / CGFloat(columns))
        return VStack(alignment: .leading, spacing: 3) {
            Canvas { context, _ in
                for index in 0..<cells {
                    let rect = CGRect(x: CGFloat(index / 7) * cell, y: CGFloat(index % 7) * cell,
                                      width: cell - 1, height: cell - 1)
                    let strength = Double(values[index, default: 0]) / maximum
                    let color = strength > 0 ? palette.ember.opacity(0.3 + 0.7 * strength) : palette.hairline
                    context.fill(Path(roundedRect: rect, cornerRadius: 1), with: .color(color))
                }
            }
            .frame(width: cell * CGFloat(columns), height: cell * 7)
            Text(daysPerCell == 1 ? "One square per day" : "\(daysPerCell) days per square")
                .font(.hearthUI(9)).foregroundStyle(palette.textSecondary)
        }
    }
}
#endif
