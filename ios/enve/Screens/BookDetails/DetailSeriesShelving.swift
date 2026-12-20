#if os(iOS)
import SwiftUI

extension EnveEngine {
    func isShelfBookAvailable(_ book: Book) -> Bool {
        if book.source == .local { return true }
        if let source = library.sourceConnection(for: book), source.isConnected && !source.isArchived { return true }
        return downloads.isDownloaded(book) || (book.mediaType == .ebook && readerOpen.hasLocalReaderFile(book))
    }
}

nonisolated enum SeriesVolume {
    private static let maximumGapRun = 12

    static func missingNumbers(in books: [Book]) -> [Int] {
        let wholes = Set(books.compactMap(SeriesVolume.wholeNumber)).sorted()
        let anchors = (wholes.first ?? 0) > 1 ? [0] + wholes : wholes
        return zip(anchors, anchors.dropFirst())
            .filter { lower, upper in upper - lower > 1 && upper - lower <= maximumGapRun }
            .flatMap { lower, upper in Array(lower + 1..<upper) }
    }

    private static let vulgarFractions = CharacterSet(charactersIn: "¼½¾⅐⅑⅒⅓⅔⅕⅖⅗⅘⅙⅚⅛⅜⅝⅞")
    private static let numberStart = CharacterSet.decimalDigits.union(vulgarFractions)

    static func of(_ book: Book) -> Double? {
        book.seriesSequence.flatMap(parse) ?? book.seriesNumber.map(Double.init)
    }

    static func wholeNumber(_ book: Book) -> Int? {
        guard let value = of(book), value == value.rounded(), value >= 0, value < 100_000 else { return nil }
        return Int(value)
    }

    static func sorted(_ books: [Book]) -> [Book] {
        books.sorted(by: precedes)
    }

    static func precedes(_ lhs: Book, _ rhs: Book) -> Bool {
        switch (of(lhs), of(rhs)) {
        case let (l?, r?) where l != r: return l < r
        case (_?, nil): return true
        case (nil, _?): return false
        default:
            let order = lhs.title.localizedStandardCompare(rhs.title)
            return order == .orderedSame ? lhs.uniqueId < rhs.uniqueId : order == .orderedAscending
        }
    }

    static func parse(_ raw: String) -> Double? {
        let normalized = raw.replacingOccurrences(of: ",", with: ".").replacingOccurrences(of: "⁄", with: "/")
        let scanner = Scanner(string: normalized)
        scanner.charactersToBeSkipped = .whitespaces
        _ = scanner.scanUpToCharacters(from: numberStart)
        if let fraction = scanVulgarFraction(scanner) { return fraction }
        guard let lead = scanner.scanDouble() else { return nil }
        guard lead == lead.rounded() else { return lead }
        let afterLead = scanner.currentIndex
        if scanner.scanString("/") != nil, let denominator = scanner.scanInt(), denominator > 0 {
            return lead / Double(denominator)
        }
        scanner.currentIndex = afterLead
        if let fraction = scanSlashFraction(scanner) ?? scanVulgarFraction(scanner), fraction < 1 {
            return lead + fraction
        }
        return lead
    }

    private static func scanSlashFraction(_ scanner: Scanner) -> Double? {
        let start = scanner.currentIndex
        if let numerator = scanner.scanInt(), numerator >= 0,
           scanner.scanString("/") != nil,
           let denominator = scanner.scanInt(), denominator > 0 {
            return Double(numerator) / Double(denominator)
        }
        scanner.currentIndex = start
        return nil
    }

    private static func scanVulgarFraction(_ scanner: Scanner) -> Double? {
        let start = scanner.currentIndex
        if let scalar = scanner.scanCharacter()?.unicodeScalars.first,
           vulgarFractions.contains(scalar),
           let value = scalar.properties.numericValue {
            return value
        }
        scanner.currentIndex = start
        return nil
    }
}

struct SeriesShelfSection: Identifiable {
    let seriesName: String?
    let groups: [TitleGroup]

    var id: String { seriesName.map { "series:\($0)" } ?? "standalone" }

    static func sections(_ groups: [TitleGroup]) -> [SeriesShelfSection] {
        var named: [String: (name: String, groups: [TitleGroup])] = [:]
        var standalone: [TitleGroup] = []
        for group in groups {
            guard let name = seriesName(of: group) else {
                standalone.append(group)
                continue
            }
            let key = name.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: nil)
            named[key, default: (name: name, groups: [])].groups.append(group)
        }
        let series = named.values
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
            .map { entry in
                SeriesShelfSection(
                    seriesName: entry.name,
                    groups: entry.groups.sorted { SeriesVolume.precedes(volumeBook(of: $0), volumeBook(of: $1)) }
                )
            }
        let singles = standalone.sorted {
            LibraryDisplayFormatter.displayTitle($0.representative.title)
                .localizedStandardCompare(LibraryDisplayFormatter.displayTitle($1.representative.title)) == .orderedAscending
        }
        return singles.isEmpty ? series : series + [SeriesShelfSection(seriesName: nil, groups: singles)]
    }

    static func volumeBook(of group: TitleGroup) -> Book {
        if hasSequence(group.representative) { return group.representative }
        return group.members.first(where: hasSequence) ?? group.representative
    }

    private static func seriesName(of group: TitleGroup) -> String? {
        ([group.representative] + group.members).lazy
            .compactMap { $0.series?.trimmingCharacters(in: .whitespacesAndNewlines) }
            .first { !$0.isEmpty }
    }

    private static func hasSequence(_ book: Book) -> Bool {
        guard book.series?.isEmpty == false else { return false }
        return SeriesVolume.of(book) != nil
    }
}

enum RelatedCatalogPhase: Equatable {
    case idle, loading, incomplete
}

/// Inline state for the remote half of a related-books list; local results stay visible above or around it.
struct RelatedCatalogStatusRow: View {
    let phase: RelatedCatalogPhase
    let retry: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        switch phase {
        case .idle:
            EmptyView()
        case .loading:
            HStack(spacing: 10) {
                ProgressView()
                    .controlSize(.small)
                    .tint(hearth.ember)
                Text("Checking your servers for more books…")
                    .font(.hearthUI(13))
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine)
        case .incomplete:
            HStack(alignment: .top, spacing: 10) {
                Image(systemName: "exclamationmark.icloud")
                    .font(.hearthUI(14, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    Text("Some servers didn’t respond, so a few books may be missing.")
                        .font(.hearthUI(13))
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Button {
                        PlatformHaptics.selection()
                        retry()
                    } label: {
                        Text("Try again")
                            .font(.hearthUI(13, weight: .semibold))
                            .foregroundStyle(hearth.ember)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("Checks your servers again")
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 12)
            .padding(.top, 10)
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                    .fill(hearth.bgElevated)
            }
        }
    }
}
#endif
