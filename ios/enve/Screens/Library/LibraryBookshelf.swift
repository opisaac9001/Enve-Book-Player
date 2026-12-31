import SwiftUI

struct LibraryBookshelfActions {
    var membersFor: (Book) -> [Book]
    var workRefFor: (Book) -> LibraryWorkRef?
    var isDownloaded: (Book) -> Bool
    var offlineGap: (Book) -> String?
    var isSelected: (Book) -> Bool
    var onToggleSelect: (Book) -> Void
    var onHide: (Book) -> Void
    var onSetFeatured: (Book, Bool) -> Void
    var onRowAppear: (Book) -> Void
    var onOpen: ((Book, LibraryWorkRef?) -> Void)?
}

struct LibraryBookshelf: View {
    let books: [Book]
    let boxes: [String: BookshelfSeries]
    let width: CGFloat
    let style: LibraryBookshelfStyle
    let featuredIDs: [String]
    var isSelecting = false
    let actions: LibraryBookshelfActions

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let metrics = LibraryBookshelfMetrics(width: width, isAccessibilitySize: dynamicTypeSize.isAccessibilitySize)
        let capacity = metrics.capacity(for: style)
        let wood = LibraryBookshelfWood(hearth: hearth)
        LazyVStack(spacing: 0) {
            LibraryBookshelfLedge(wood: wood)
                .frame(height: metrics.ledgeHeight)
                .padding(.horizontal, -metrics.stileWidth)
            ForEach(LibraryBookshelfPlan.rows(of: books, capacity: capacity)) { span in
                LibraryBookshelfRow(
                    books: Array(books[span.range]),
                    boxes: boxes,
                    capacity: capacity,
                    metrics: metrics,
                    style: style,
                    featuredIDs: featuredIDs,
                    isSelecting: isSelecting,
                    wood: wood,
                    actions: actions
                )
                .id("bookshelf-row-" + span.id)
            }
        }
        .padding(.horizontal, metrics.stileWidth)
        .background(wood.frame)
        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        .hearthOutlined(RoundedRectangle(cornerRadius: 10, style: .continuous))
        .padding(.horizontal, metrics.outerPadding)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("library-bookshelf")
    }
}

private struct LibraryBookshelfRow: View {
    let books: [Book]
    let boxes: [String: BookshelfSeries]
    let capacity: Int
    let metrics: LibraryBookshelfMetrics
    let style: LibraryBookshelfStyle
    let featuredIDs: [String]
    let isSelecting: Bool
    let wood: LibraryBookshelfWood
    let actions: LibraryBookshelfActions

    var body: some View {
        let faceOutID = style == .mixed
            ? LibraryBookshelfPlan.faceOutID(in: books, featuredIDs: featuredIDs, members: actions.membersFor)
            : nil
        let spines = books.filter { $0.uniqueId != faceOutID }
        let spineStyles = spines.map { LibraryBookshelfSpineStyle(seed: $0.uniqueId) }
        let widths = metrics.spineWidths(
            weights: spineStyles.map(\.widthWeight),
            slots: faceOutID == nil ? capacity : capacity - 1,
            available: metrics.interiorWidth - (faceOutID == nil ? 0 : metrics.coverSlotSpan + metrics.spineGap)
        )
        let spineIndex = Dictionary(spines.enumerated().map { ($1.uniqueId, $0) }, uniquingKeysWith: { first, _ in first })
        VStack(spacing: 0) {
            HStack(alignment: .bottom, spacing: metrics.spineGap) {
                ForEach(books, id: \.uniqueId) { book in
                    if let box = boxes[book.uniqueId] {
                        let index = spineIndex[book.uniqueId]
                        BookshelfSlipcase(box: box, width: index.map { widths[$0] } ?? metrics.coverSlotSpan,
                                          height: metrics.coverHeight, faceOut: index == nil)
                            .id(book.uniqueId)
                            .libraryShelfAnchor(book.uniqueId)
                    } else {
                        LibraryBookshelfBook(
                            book: book,
                            progress: LibraryBookshelfProgress(members: actions.membersFor(book)),
                            presentation: presentation(at: spineIndex[book.uniqueId], styles: spineStyles, widths: widths),
                            isFeatured: featuredIDs.contains(book.uniqueId),
                            offersFeaturing: style == .mixed,
                            isSelecting: isSelecting,
                            actions: actions
                        )
                        .id(book.uniqueId)
                        .libraryShelfAnchor(book.uniqueId)
                    }
                }
            }
            .padding(.horizontal, metrics.interiorInset)
            .frame(maxWidth: .infinity, alignment: .bottomLeading)
            .frame(height: metrics.bayHeight, alignment: .bottom)
            .background {
                LibraryBookshelfBay(wood: wood, seed: books.first?.uniqueId ?? "")
            }
            LibraryBookshelfLedge(wood: wood)
                .frame(height: metrics.ledgeHeight)
                .padding(.horizontal, -metrics.stileWidth)
        }
        .onAppear {
            if let last = books.last {
                actions.onRowAppear(last)
            }
        }
    }

    private func presentation(
        at spineIndex: Int?,
        styles: [LibraryBookshelfSpineStyle],
        widths: [CGFloat]
    ) -> LibraryBookshelfBook.Presentation {
        guard let spineIndex else { return .faceOut(metrics) }
        let style = styles[spineIndex]
        return .spine(style, CGSize(width: widths[spineIndex], height: (metrics.spineHeight * style.heightFraction).rounded()))
    }
}

private struct LibraryBookshelfBook: View {
    enum Presentation {
        case spine(LibraryBookshelfSpineStyle, CGSize)
        case faceOut(LibraryBookshelfMetrics)
    }

    let book: Book
    let progress: LibraryBookshelfProgress
    let presentation: Presentation
    let isFeatured: Bool
    let offersFeaturing: Bool
    let isSelecting: Bool
    let actions: LibraryBookshelfActions

    @Environment(EnveEngine.self) private var engine
    @Environment(\.libraryShelfContinuity) private var shelfContinuity
    @State private var confirmDelete = false

    var body: some View {
        let workRef = actions.workRefFor(book)
        let isDownloaded = actions.isDownloaded(book)
        let isSelected = actions.isSelected(book)
        if isSelecting {
            Button {
                PlatformHaptics.selection()
                actions.onToggleSelect(book)
            } label: {
                volume(isDownloaded: isDownloaded, workRef: workRef)
                    .overlay(alignment: .top) {
                        LibrarySelectionCircle(isSelected: isSelected)
                            .scaleEffect(0.82)
                            .padding(.top, 3)
                    }
                    .opacity(isSelected ? 0.85 : 1)
            }
            .buttonStyle(PressableStyle())
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(accessibilityLabel(isDownloaded: isDownloaded, workRef: workRef))
            .accessibilityValue(isSelected ? "Selected" : "Not selected")
            .accessibilityHint("Double tap to change selection")
        } else {
            opener(workRef: workRef) {
                volume(isDownloaded: isDownloaded, workRef: workRef)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(accessibilityLabel(isDownloaded: isDownloaded, workRef: workRef))
            }
            .buttonStyle(LibraryBookshelfPullStyle())
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(accessibilityLabel(isDownloaded: isDownloaded, workRef: workRef))
            .accessibilityHint("Double tap to view details")
            .contextMenu {
                if offersFeaturing {
                    Button {
                        PlatformHaptics.impact(.light)
                        actions.onSetFeatured(book, !isFeatured)
                    } label: {
                        Label(
                            isFeatured ? "Stop featuring on shelf" : "Feature on shelf",
                            systemImage: isFeatured ? "star.slash" : "star"
                        )
                    }
                    Divider()
                }
                LibraryBookContextMenu(
                    book: book,
                    onHide: actions.onHide,
                    onDelete: { _ in confirmDelete = true }
                )
            }
            .alert("Delete local book?", isPresented: $confirmDelete) {
                Button("Delete", role: .destructive) {
                    engine.library.permanentlyDelete(book)
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Removes \"\(book.title)\" from Enve and deletes its imported files from this device.")
            }
        }
    }

    private var transitionID: String { "library|\(book.uniqueId)" }

    @ViewBuilder
    private func opener<Content: View>(workRef: LibraryWorkRef?, @ViewBuilder label: () -> Content) -> some View {
        if let onOpen = actions.onOpen {
            Button {
                shelfContinuity?.open(book.uniqueId)
                onOpen(book, workRef)
            } label: {
                label()
            }
        } else {
            NavigationLink {
                Group {
                    if let workRef {
                        WorkHubScreen(workKey: workRef.key, seed: book)
                    } else {
                        BookDetailScreen(book: book)
                    }
                }
                .coverTransitionDestination(transitionID)
                .onAppear { shelfContinuity?.open(book.uniqueId) }
                .environment(\.libraryShelfContinuity, nil)
            } label: {
                label()
            }
        }
    }

    @ViewBuilder
    private func volume(isDownloaded: Bool, workRef: LibraryWorkRef?) -> some View {
        switch presentation {
        case .spine(let style, let size):
            LibraryBookshelfSpine(
                title: LibraryDisplayFormatter.displayTitle(book.title),
                author: book.authors?.first ?? book.author,
                style: style,
                size: size,
                progress: progress,
                isDownloaded: isDownloaded
            )
            .coverTransitionSource(transitionID, corner: 3)
            .contentShape(Rectangle())
        case .faceOut(let metrics):
            LibraryBookshelfFaceOut(
                book: book,
                metrics: metrics,
                progress: progress,
                isFeatured: isFeatured,
                isDownloaded: isDownloaded,
                workRef: workRef,
                transitionID: transitionID
            )
        }
    }

    private func accessibilityLabel(isDownloaded: Bool, workRef: LibraryWorkRef?) -> String {
        var details = [book.title]
        if let author = book.author, !author.isEmpty {
            details.append(author)
        }
        if let progress = progress.accessibilityLabel {
            details.append(progress)
        }
        if isFeatured, offersFeaturing {
            details.append("Featured on shelf")
        }
        if isDownloaded {
            details.append("Downloaded")
        }
        if let offlineGap = actions.offlineGap(book) {
            details.append("Partly offline: \(offlineGap)")
        }
        if let workRef, workRef.count > 1 {
            details.append("\(workRef.count) matching copies")
        }
        return details.joined(separator: ", ")
    }
}

private struct LibraryBookshelfPullStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        let pulled = configuration.isPressed && !reduceMotion
        configuration.label
            .offset(y: pulled ? -6 : 0)
            .opacity(configuration.isPressed && reduceMotion ? 0.85 : 1)
            .animation(reduceMotion ? nil : .snappy(duration: 0.18), value: configuration.isPressed)
    }
}

private struct LibraryBookshelfSpine: View {
    let title: String
    let author: String?
    let style: LibraryBookshelfSpineStyle
    let size: CGSize
    let progress: LibraryBookshelfProgress
    let isDownloaded: Bool

    private var stripWidth: CGFloat {
        progress.kind == .both ? min(11, (size.width - 8) / 2) : min(13, size.width - 10)
    }

    private var ribbonLength: CGFloat {
        LibraryBookshelfRibbon.length(for: progress, stripWidth: stripWidth, maximum: size.height * 0.3)
    }

    var body: some View {
        let cloth = LibraryBookshelfCloth(index: style.clothIndex)
        let topInset = ribbonLength > 0 ? ribbonLength + 5 : 9
        let bottomInset: CGFloat = isDownloaded ? 20 : 9
        let labelLength = max(size.height - topInset - bottomInset, 0)
        let shape = UnevenRoundedRectangle(topLeadingRadius: 3, topTrailingRadius: 3, style: .continuous)
        ZStack(alignment: .top) {
            Canvas { context, canvasSize in
                Self.draw(style: style, cloth: cloth, in: &context, size: canvasSize)
            }
            label(cloth: cloth)
                .frame(width: labelLength, height: max(size.width - 5, 0))
                .rotationEffect(.degrees(90))
                .frame(width: size.width, height: labelLength)
                .padding(.top, topInset)
            LibraryBookshelfRibbon(progress: progress, stripWidth: stripWidth, maximumLength: size.height * 0.3)
        }
        .frame(width: size.width, height: size.height, alignment: .top)
        .overlay(alignment: .bottom) {
            if isDownloaded {
                Image(systemName: "arrow.down.circle.fill")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 10, height: 10)
                    .foregroundStyle(cloth.ink.opacity(0.8))
                    .padding(.bottom, 6)
            }
        }
        .clipShape(shape)
    }

    private func label(cloth: LibraryBookshelfCloth) -> some View {
        let fontSize = min(max(size.width * 0.42, 11), 17)
        let titleText = Text(title)
            .font(.hearthDisplay(fontSize, weight: .semibold))
            .foregroundStyle(cloth.ink)
        let surname = LibraryBookshelfAuthorMark.surname(author)
        let initials = LibraryBookshelfAuthorMark.initials(author)
        return ViewThatFits(in: .horizontal) {
            if let surname {
                labelRow(titleText.fixedSize(), mark: surname, cloth: cloth, fontSize: fontSize)
            }
            if let initials {
                labelRow(titleText.fixedSize(), mark: initials, cloth: cloth, fontSize: fontSize)
            }
            labelRow(titleText.minimumScaleFactor(0.8), mark: initials, cloth: cloth, fontSize: fontSize)
        }
        .lineLimit(1)
        // The spine grows for accessibility sizes; unbounded type would outgrow any spine that still fits a shelf.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    private func labelRow(_ title: some View, mark: String?, cloth: LibraryBookshelfCloth, fontSize: CGFloat) -> some View {
        HStack(spacing: 6) {
            title
            Spacer(minLength: 0)
            if let mark {
                Text(mark.uppercased())
                    .font(.hearthUI(fontSize * 0.68, weight: .semibold))
                    .kerning(0.6)
                    .foregroundStyle(cloth.ink.opacity(0.78))
                    .fixedSize()
            }
        }
    }

    private static func draw(
        style: LibraryBookshelfSpineStyle,
        cloth: LibraryBookshelfCloth,
        in context: inout GraphicsContext,
        size: CGSize
    ) {
        let bounds = CGRect(origin: .zero, size: size)
        context.fill(Path(bounds), with: .color(cloth.fill))

        var weave = Path()
        var y: CGFloat = 1.5
        while y < size.height {
            weave.move(to: CGPoint(x: 0, y: y))
            weave.addLine(to: CGPoint(x: size.width, y: y))
            y += 3
        }
        context.stroke(weave, with: .color(.black.opacity(0.08)), lineWidth: 0.5)

        func band(_ y: CGFloat, height: CGFloat = 1.5) {
            context.fill(Path(CGRect(x: 0, y: y, width: size.width, height: height)), with: .color(cloth.gilt.opacity(0.85)))
        }
        switch style.ornament {
        case .bands:
            band(6)
            band(size.height - 8)
        case .doubleBands:
            band(5)
            band(9, height: 0.8)
            band(size.height - 10, height: 0.8)
            band(size.height - 7)
        case .panel:
            let foot = CGRect(x: 0, y: size.height * 0.86, width: size.width, height: size.height * 0.14)
            context.fill(Path(foot), with: .color(.black.opacity(0.22)))
            band(foot.minY - 1.5)
        case .plain:
            break
        }

        context.fill(
            Path(bounds),
            with: .linearGradient(
                Gradient(stops: [
                    .init(color: .black.opacity(0.36), location: 0),
                    .init(color: .white.opacity(0.12), location: 0.26),
                    .init(color: .clear, location: 0.56),
                    .init(color: .black.opacity(0.32), location: 1),
                ]),
                startPoint: .zero,
                endPoint: CGPoint(x: size.width, y: 0)
            )
        )
        context.fill(
            Path(CGRect(x: 0, y: 0, width: size.width, height: 3)),
            with: .linearGradient(
                Gradient(colors: [.white.opacity(0.22), .clear]),
                startPoint: .zero,
                endPoint: CGPoint(x: 0, y: 3)
            )
        )
    }
}

private struct LibraryBookshelfFaceOut: View {
    let book: Book
    let metrics: LibraryBookshelfMetrics
    let progress: LibraryBookshelfProgress
    let isFeatured: Bool
    let isDownloaded: Bool
    let workRef: LibraryWorkRef?
    let transitionID: String

    var body: some View {
        let width = min(metrics.coverSlotWidth, metrics.coverHeight / book.hearthCoverRatio)
        CoverTile(book: book, width: width, showsProgress: false, corner: 4)
            .coverTransitionSource(transitionID, corner: 4)
            .overlay(alignment: .topLeading) {
                LibraryBookshelfRibbon(progress: progress, stripWidth: 16, maximumLength: metrics.coverHeight * 0.42)
                    .padding(.leading, 8)
            }
            .overlay(alignment: .topTrailing) {
                if let workRef {
                    LibraryClusterBadge(count: workRef.count)
                        .padding(5)
                }
            }
            .overlay(alignment: .bottomLeading) {
                if isFeatured {
                    badge("star.fill")
                }
            }
            .overlay(alignment: .bottomTrailing) {
                if isDownloaded {
                    badge("arrow.down.circle.fill")
                }
            }
            .shadow(color: .black.opacity(0.5), radius: 5, x: 2, y: 3)
            .frame(width: metrics.coverSlotSpan, alignment: .bottom)
            .contentShape(Rectangle())
    }

    private func badge(_ systemImage: String) -> some View {
        Image(systemName: systemImage)
            .resizable()
            .scaledToFit()
            .frame(width: 11, height: 11)
            .foregroundStyle(.white)
            .padding(5)
            .background(Circle().fill(Color.black.opacity(0.55)))
            .padding(5)
    }
}

struct LibraryBookshelfRibbon: View {
    let progress: LibraryBookshelfProgress
    let stripWidth: CGFloat
    let maximumLength: CGFloat

    @Environment(\.hearth) private var hearth

    private struct Strip: Identifiable {
        let id: String
        let fraction: Double
        let color: Color
    }

    static func length(for progress: LibraryBookshelfProgress, stripWidth: CGFloat, maximum: CGFloat) -> CGFloat {
        fractions(for: progress).map {
            LibraryBookshelfRibbonMetrics.length(fraction: $0.fraction, stripWidth: stripWidth, maximum: maximum)
        }.max() ?? 0
    }

    private static func fractions(for progress: LibraryBookshelfProgress) -> [(symbol: String, fraction: Double)] {
        switch progress.kind {
        case .unstarted: []
        // The check mark carries a finished book, so its ribbon stays short and leaves the title its room.
        case .finished: [("checkmark", 0)]
        case .reading: [("book.fill", progress.reading ?? 0)]
        case .listening: [("headphones", progress.listening ?? 0)]
        case .both: [("book.fill", progress.reading ?? 0), ("headphones", progress.listening ?? 0)]
        }
    }

    private var strips: [Strip] {
        Self.fractions(for: progress).map { symbol, fraction in
            let color: Color = switch symbol {
            case "checkmark": .green
            case "headphones": progress.kind == .both ? .purple : .blue
            default: progress.kind == .both ? .purple : .red
            }
            return Strip(id: symbol, fraction: fraction, color: color)
        }
    }

    var body: some View {
        HStack(alignment: .top, spacing: 2) {
            ForEach(strips) { strip in
                let length = LibraryBookshelfRibbonMetrics.length(fraction: strip.fraction, stripWidth: stripWidth, maximum: maximumLength)
                Image(systemName: strip.id)
                    .resizable()
                    .scaledToFit()
                    .fontWeight(.bold)
                    .frame(width: stripWidth * 0.62, height: stripWidth * 0.62)
                    .foregroundStyle(HearthPalette.readableForeground(on: strip.color))
                    .padding(.bottom, stripWidth * 0.62)
                    .frame(width: stripWidth, height: length, alignment: .bottom)
                    .background {
                        LibraryBookshelfRibbonShape()
                            .fill(strip.color)
                            .shadow(color: .black.opacity(0.35), radius: 1, x: 0.5, y: 0.5)
                    }
            }
        }
        .accessibilityHidden(true)
    }
}

nonisolated private struct LibraryBookshelfRibbonShape: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
        path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY - rect.width * 0.42))
        path.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
        path.closeSubpath()
        return path
    }
}

private struct LibraryBookshelfCloth {
    let fill: Color
    let ink: Color
    let gilt: Color

    private static let dyes: [(fill: Int, isLight: Bool)] = [
        (0x6E2B2B, false), (0x1F3A4D, false), (0x2F4A3A, false), (0x5B3F6B, false),
        (0x7A4A22, false), (0x23464A, false), (0x3D3F47, false), (0x75581F, false),
        (0xC9B68F, true), (0x8C3B2A, false), (0x4A5A2C, false), (0xA9B5A6, true),
    ]

    init(index: Int) {
        let dye = Self.dyes[index % Self.dyes.count]
        fill = Color(hexValue: dye.fill)
        ink = Color(hexValue: dye.isLight ? 0x2A1E16 : 0xF3E3BE)
        gilt = Color(hexValue: dye.isLight ? 0x5A3A26 : 0xD9B36A)
    }
}

private struct LibraryBookshelfWood {
    let walnut: Color
    let warmth: Color

    init(hearth: HearthPalette) {
        // Classic palettes leave `wood` clear, and a bookcase still needs timber.
        walnut = hearth.decorated ? hearth.wood : Color(hexValue: 0x6B4530)
        warmth = hearth.statusWarn
    }

    var frame: some View {
        walnut.overlay(Color.black.opacity(0.18))
    }
}

private struct LibraryBookshelfBay: View {
    let wood: LibraryBookshelfWood
    let seed: String

    var body: some View {
        Canvas { context, size in
            let bounds = CGRect(origin: .zero, size: size)
            context.fill(Path(bounds), with: .color(wood.walnut))
            context.fill(Path(bounds), with: .color(.black.opacity(0.52)))

            var state = LibraryBookshelfPlan.stableHash(seed) | 1
            func next() -> CGFloat {
                state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
                return CGFloat(state >> 40) / CGFloat(1 << 24)
            }
            for _ in 0..<9 {
                let y = next() * size.height
                let drift = (next() - 0.5) * 14
                var grain = Path()
                grain.move(to: CGPoint(x: 0, y: y))
                grain.addCurve(
                    to: CGPoint(x: size.width, y: y + drift),
                    control1: CGPoint(x: size.width * 0.3, y: y + (next() - 0.5) * 10),
                    control2: CGPoint(x: size.width * 0.7, y: y + drift + (next() - 0.5) * 10)
                )
                context.stroke(grain, with: .color(.black.opacity(0.1 + next() * 0.12)), lineWidth: 0.6 + next())
            }

            context.fill(
                Path(CGRect(x: 0, y: 0, width: size.width, height: 26)),
                with: .linearGradient(
                    Gradient(colors: [.black.opacity(0.62), .clear]),
                    startPoint: .zero,
                    endPoint: CGPoint(x: 0, y: 26)
                )
            )
            for (edge, toward) in [(CGFloat(0), CGFloat(12)), (size.width, size.width - 12)] {
                context.fill(
                    Path(CGRect(x: min(edge, toward), y: 0, width: 12, height: size.height)),
                    with: .linearGradient(
                        Gradient(colors: [.black.opacity(0.45), .clear]),
                        startPoint: CGPoint(x: edge, y: 0),
                        endPoint: CGPoint(x: toward, y: 0)
                    )
                )
            }
            context.fill(
                Path(CGRect(x: 0, y: size.height - 10, width: size.width, height: 10)),
                with: .linearGradient(
                    Gradient(colors: [.clear, .black.opacity(0.4)]),
                    startPoint: CGPoint(x: 0, y: size.height - 10),
                    endPoint: CGPoint(x: 0, y: size.height)
                )
            )
        }
        .accessibilityHidden(true)
    }
}

private struct LibraryBookshelfLedge: View {
    let wood: LibraryBookshelfWood

    var body: some View {
        Rectangle()
            .fill(wood.walnut)
            .overlay(wood.warmth.opacity(0.2))
            .overlay {
                LinearGradient(
                    stops: [
                        .init(color: .white.opacity(0.3), location: 0),
                        .init(color: .white.opacity(0.08), location: 0.14),
                        .init(color: .clear, location: 0.6),
                        .init(color: .black.opacity(0.45), location: 1),
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
            }
            .accessibilityHidden(true)
    }
}
