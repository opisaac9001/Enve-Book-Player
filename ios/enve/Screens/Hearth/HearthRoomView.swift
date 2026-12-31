#if os(iOS)
import SwiftUI

struct HearthRoomRows {
    var desk: [Book] = []
    var arrivals: [Book] = []
    var finished: [Book] = []

    subscript(row: HearthRoom.Placement.Row) -> [Book] {
        switch row {
        case .desk: desk
        case .arrivals: arrivals
        case .finished: finished
        }
    }

    var token: String {
        [desk, arrivals, finished].map { $0.map(\.stableId).joined(separator: ",") }.joined(separator: "|")
    }

    static func unique(_ books: [Book]) -> [Book] {
        var seen = Set<String>()
        return books.filter { seen.insert($0.stableId).inserted }
    }

    static func recentlyFinished(session: ProfileSession) async -> [Book] {
        let library = session.preferences
        let hidden = library.loadPreferences().hiddenBookIds.union(session.deletedBooks.allDeleted)
        return await session.engine.journal.recentlyFinishedBooks(limit: 12)
            .filter { library.includesLibraryBook($0) && !hidden.contains($0.stableId) }
    }

    static func load(session: ProfileSession) async -> HearthRoomRows {
        let library = session.preferences
        let feed = await session.engine.library.hearthFeed(
            dismissedStableIds: session.dismissedShelves.stableIds, currentStableId: nil
        )
        return HearthRoomRows(
            desk: unique((library.readingEnabled ? feed.reading : []) + feed.listening),
            arrivals: feed.fresh.filter(library.includesLibraryBook),
            finished: await recentlyFinished(session: session)
        )
    }
}

struct HearthRoomPassage: Equatable {
    let book: Book
    let annotation: ReaderAnnotation

    static func verified(_ reference: HearthRoomDevicePreferences.PassageReference, session: ProfileSession) async -> HearthRoomPassage? {
        let library = session.preferences
        guard library.readingEnabled,
            let book = await session.bookStore.book(stableId: reference.bookStableId),
            book.mediaType == .ebook, library.includesLibraryBook(book),
            !library.loadPreferences().hiddenBookIds.contains(book.stableId),
            !session.deletedBooks.allDeleted.contains(book.stableId)
        else { return nil }
        var annotations = session.readerArtifacts.loadAnnotations(bookId: book.stableId)
        if book.stableId != book.id {
            annotations += session.readerArtifacts.loadAnnotations(bookId: book.id)
        }
        guard let annotation = annotations.first(where: { $0.id == reference.annotationId }),
            !annotation.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { return nil }
        return HearthRoomPassage(book: book, annotation: annotation)
    }
}

struct HearthRoomStatus {
    var queueCount = 0
    var goal: ReadingGoalProgress?
    var milestone: HearthRoomMilestone?
    var passage: HearthRoomPassage?
    var offersInbox = false
}

enum HearthRoomAction {
    case object(HearthRoom.Object)
    case appearance
    case customize
}

enum HearthRoomLayout {
    static let collapseWidth: CGFloat = 500

    static func collapses(width: CGFloat, dynamicTypeSize: DynamicTypeSize) -> Bool {
        width < collapseWidth || dynamicTypeSize.isAccessibilitySize
    }
}

struct HearthRoomView<MenuItems: View>: View {
    let room: HearthRoom
    let device: HearthRoomDevicePreferences
    let rows: HearthRoomRows
    let width: CGFloat
    var status = HearthRoomStatus()
    var isPreview = false
    let timer: HearthFocusTimer
    let onAction: (HearthRoomAction) -> Void
    @ViewBuilder let menu: (Book) -> MenuItems

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    private var scale: CGFloat { CGFloat(device.size.scale) }
    private var collapsed: Bool { HearthRoomLayout.collapses(width: width, dynamicTypeSize: dynamicTypeSize) }
    private var season: HearthRoom.Season? { room.season.resolved(on: .now, calendar: .current) }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            header
            if collapsed, !room.visibleObjects.isEmpty {
                deskTools
            }
            ForEach(HearthRoom.Placement.Row.allCases) { row in
                shelf(row)
            }
        }
        .padding(.vertical, 16)
        .background { wall }
        .clipShape(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
        .hearthOutlined(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous), raised: true)
        .padding(.horizontal, 24)
        .accessibilityIdentifier("hearth-room")
    }

    private var header: some View {
        HStack(alignment: .center, spacing: 10) {
            VStack(alignment: .leading, spacing: 4) {
                Overline("Reading room")
                if let season {
                    Label(season.title, systemImage: seasonGlyph(season))
                        .font(.hearthUI(11, weight: .medium))
                        .foregroundStyle(seasonTint(season))
                        .accessibilityLabel("\(season.title) decorations")
                }
            }
            Spacer(minLength: 8)
            toolsMenu
        }
        .padding(.horizontal, 16)
    }

    // Every object's action stays reachable here when its decoration is hidden, cleared or collapsed.
    private var toolsMenu: some View {
        Menu {
            ForEach(HearthRoom.Object.available) { object in
                Button {
                    onAction(.object(object))
                } label: {
                    Label(toolTitle(object), systemImage: object.systemImage)
                }
            }
            if status.offersInbox {
                Button { onAction(.object(.envelope)) } label: {
                    Label("Reader deliveries", systemImage: "envelope")
                }
            }
            Divider()
            Button {
                onAction(.appearance)
            } label: {
                Label("Appearance", systemImage: "paintpalette")
            }
            Button {
                onAction(.customize)
            } label: {
                Label("Customize room", systemImage: "slider.horizontal.3")
            }
        } label: {
            Label("Desk tools", systemImage: "tray.full")
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(hearth.text)
                .padding(.horizontal, 14)
                .frame(minHeight: 44)
                .background {
                    HearthChromeBackground(shape: .capsule, fill: hearth.bgElevated, stroke: hearth.hairline, tint: hearth.bgElevated)
                }
        }
        .accessibilityIdentifier("hearth-room-tools")
    }

    private var deskTools: some View {
        ScrollView(.horizontal) {
            HStack(alignment: .bottom, spacing: 10) {
                ForEach(room.visibleObjects) { object in
                    objectButton(object, captioned: true)
                }
            }
            .padding(.horizontal, 16)
        }
        .scrollIndicators(.hidden)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Desk tools")
    }

    private func shelf(_ row: HearthRoom.Placement.Row) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Overline(row.title, color: hearth.textTertiary)
                .padding(.horizontal, 16)
                .padding(.bottom, 8)
            HStack(alignment: .bottom, spacing: 8) {
                if !collapsed {
                    cluster(room.objects(in: row, side: .left))
                }
                spines(rows[row], row: row)
                if !collapsed {
                    cluster(room.objects(in: row, side: .right))
                }
            }
            .padding(.horizontal, 14)
            HearthRoomShelfBoard(style: room.shelves)
                .padding(.horizontal, 8)
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(row.title)
    }

    @ViewBuilder
    private func cluster(_ objects: [HearthRoom.Object]) -> some View {
        if !objects.isEmpty {
            HStack(alignment: .bottom, spacing: 4) {
                ForEach(objects) { object in
                    objectButton(object, captioned: false)
                }
            }
        }
    }

    private func spines(_ books: [Book], row: HearthRoom.Placement.Row) -> some View {
        ScrollView(.horizontal) {
            HStack(alignment: .bottom, spacing: 3) {
                if books.isEmpty {
                    Text(emptyLine(row))
                        .font(.hearthUI(12))
                        .foregroundStyle(hearth.textTertiary)
                        .frame(minHeight: 72 * scale, alignment: .bottomLeading)
                        .padding(.bottom, 8)
                }
                ForEach(books, id: \.stableId) { book in
                    spine(book)
                }
            }
        }
        .scrollIndicators(.hidden)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private func spine(_ book: Book) -> some View {
        let binding = HearthRoomSpine(book: book, material: room.material, scale: scale, concealed: device.privacy)
        if isPreview {
            binding
        } else {
            NavigationLink {
                BookDetailScreen(book: book)
            } label: {
                binding
            }
            .buttonStyle(PressableStyle())
            .contextMenu { menu(book) }
            .accessibilityLabel(spineLabel(book))
            .accessibilityHint("Opens book details")
        }
    }

    private func spineLabel(_ book: Book) -> String {
        if device.privacy { return "Book, title hidden" }
        guard let author = book.author, !author.isEmpty else { return book.title }
        return "\(book.title), \(author)"
    }

    @ViewBuilder
    private func objectButton(_ object: HearthRoom.Object, captioned: Bool) -> some View {
        let button = Button {
            onAction(.object(object))
        } label: {
            HearthRoomObjectView(object: object, device: device, status: status, timer: timer, scale: scale, caption: captioned ? object.title : nil)
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(object.title)
        .accessibilityValue(objectValue(object))
        .accessibilityHint(objectHint(object))
        .accessibilityIdentifier("hearth-room-\(object.rawValue)")

        if object == .lamp {
            button
                .contextMenu {
                    Button {
                        onAction(.appearance)
                    } label: {
                        Label("Appearance", systemImage: "paintpalette")
                    }
                }
                .accessibilityAction(named: "Open Appearance") { onAction(.appearance) }
        } else {
            button
        }
    }

    private var wall: some View {
        ZStack {
            hearth.bgElevated.opacity(0.82)
            switch device.lighting {
            case .lamplight:
                if device.effects {
                    EmberGlow(tint: hearth.ember, isBreathing: !device.stillness, intensity: 0.22)
                }
            case .daylight:
                (hearth.decorated ? hearth.pageEdge : hearth.text).opacity(0.05)
            case .embers:
                hearth.bgSunken.opacity(0.45)
                if device.effects {
                    EmberGlow(tint: hearth.ember, isBreathing: !device.stillness, intensity: 0.1)
                }
            }
        }
        .allowsHitTesting(false)
    }

    private func toolTitle(_ object: HearthRoom.Object) -> String {
        switch object {
        case .lamp: "Lighting: \(device.lighting.title)"
        case .stack: status.queueCount == 0 ? "Up next" : "Up next (\(status.queueCount))"
        case .hourglass: timer.isActive ? "Focus timer, in progress" : "Focus timer"
        case .calendar: "Journal day"
        case .plant: "Reading goal"
        case .trophy: "Milestones"
        case .quote: "Framed passage"
        case .envelope: object.title
        }
    }

    private func objectValue(_ object: HearthRoom.Object) -> String {
        switch object {
        case .lamp:
            return device.lighting.title
        case .stack:
            return status.queueCount == 1 ? "1 book up next" : "\(status.queueCount) books up next"
        case .hourglass:
            switch timer.phase {
            case .idle: return "Not running"
            case .running: return "\(Int(ceil(timer.remaining() / 60))) minutes left"
            case .paused: return "Paused with \(Int(ceil(timer.remaining() / 60))) minutes left"
            }
        case .calendar:
            return Date.now.formatted(date: .complete, time: .omitted)
        case .plant:
            guard let goal = status.goal else { return "No reading goal selected" }
            return goal.isComplete ? "Goal met" : "\(goal.completedMinutes) of \(goal.targetMinutes) minutes"
        case .trophy:
            return status.milestone?.title ?? "No milestone chosen"
        case .quote:
            guard let passage = status.passage else { return "Empty" }
            return device.privacy ? "Hidden for privacy" : passage.annotation.text
        case .envelope:
            return ""
        }
    }

    private func objectHint(_ object: HearthRoom.Object) -> String {
        switch object {
        case .lamp: "Changes the room's lighting"
        case .stack: "Shows and reorders Up next"
        case .hourglass: "Opens the focus timer"
        case .calendar: "Opens this day in your journal"
        case .plant: "Shows your reading goal"
        case .trophy: "Chooses a milestone to display"
        case .quote: "Opens your framed highlight"
        case .envelope: ""
        }
    }

    private func emptyLine(_ row: HearthRoom.Placement.Row) -> String {
        switch row {
        case .desk: "Books you start gather here."
        case .arrivals: "New books arrive here."
        case .finished: "Finished books rest here."
        }
    }

    private func seasonGlyph(_ season: HearthRoom.Season) -> String {
        switch season {
        case .spring: "leaf"
        case .summer: "sun.max"
        case .autumn: "leaf.fill"
        default: "snowflake"
        }
    }

    private func seasonTint(_ season: HearthRoom.Season) -> Color {
        switch season {
        case .spring: hearth.statusOK
        case .summer: hearth.ember
        case .autumn: hearth.statusWarn
        default: hearth.textSecondary
        }
    }
}

struct HearthRoomShelfBoard: View {
    let style: HearthRoom.Shelves

    @Environment(\.hearth) private var hearth

    private var timber: Color { hearth.decorated ? hearth.wood : hearth.hairline }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 3, style: .continuous)
        shape
            .fill(base)
            .overlay { shape.fill(tone) }
            .overlay(alignment: .top) {
                Rectangle()
                    .fill((hearth.decorated ? hearth.pageEdge : hearth.text).opacity(style == .glass ? 0.4 : 0.2))
                    .frame(height: 1.5)
                    .padding(.horizontal, 3)
                    .padding(.top, 1.5)
            }
            .hearthOutlined(shape)
            .frame(height: style == .glass ? 6 : 10)
            .accessibilityHidden(true)
    }

    private var base: Color {
        switch style {
        case .walnut, .oak: timber
        case .glass: hearth.bgElevated.opacity(0.55)
        case .ebony: hearth.bgSunken
        }
    }

    private var tone: Color {
        switch style {
        case .oak: (hearth.decorated ? hearth.pageEdge : hearth.bgElevated).opacity(0.34)
        case .walnut, .glass, .ebony: .clear
        }
    }
}

struct HearthRoomSpine: View {
    let book: Book
    let material: HearthRoom.Material
    let scale: CGFloat
    let concealed: Bool

    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var profileSession
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var ambient: Color?

    // Stable across launches so a shelf keeps its silhouette.
    private var seed: Int {
        book.stableId.unicodeScalars.reduce(0) { ($0 &* 31 &+ Int($1.value)) & 0xFFFF }
    }

    private var thickness: CGFloat {
        (dynamicTypeSize.isAccessibilitySize ? 54 : 32) * scale * (0.86 + CGFloat(seed % 4) * 0.08)
    }

    private var height: CGFloat {
        126 * scale * (0.86 + CGFloat((seed / 4) % 5) * 0.035)
    }

    private var tint: Color { ambient ?? hearth.ember }

    private var ink: Color {
        switch material {
        case .cloth, .leather: HearthPalette.readableForeground(on: tint, dark: hearth.onEmber)
        case .paper: hearth.decorated ? hearth.onEmber : hearth.text
        case .vintage: hearth.decorated ? hearth.pageEdge : hearth.text
        }
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 3, style: .continuous)
        ZStack {
            cover
            bands
            if !concealed {
                Text(book.title)
                    .font(.hearthDisplay(11, weight: .semibold))
                    .foregroundStyle(ink)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? 2 : 1)
                    .minimumScaleFactor(0.8)
                    .frame(width: height - 24, height: thickness - 6)
                    .rotationEffect(.degrees(-90))
                    .accessibilityHidden(true)
            }
        }
        .frame(width: thickness, height: height)
        .clipShape(shape)
        .hearthOutlined(shape)
        .contentShape(Rectangle())
        .task(id: book.stableId) {
            ambient = await (profileSession ?? .owner).ambientColors.resolve(for: book)
        }
    }

    @ViewBuilder
    private var cover: some View {
        switch material {
        case .cloth:
            hearth.bgSunken
            tint.opacity(0.88)
        case .leather:
            hearth.bgSunken
            LinearGradient(colors: [tint, tint.opacity(0.7), tint], startPoint: .leading, endPoint: .trailing)
        case .paper:
            hearth.decorated ? hearth.pageEdge : hearth.bgElevated
        case .vintage:
            hearth.decorated ? hearth.wood : hearth.bgSunken
            tint.opacity(0.3)
        }
    }

    private var bands: some View {
        VStack(spacing: 0) {
            band
            Spacer(minLength: 0)
            band
        }
        .padding(.vertical, material == .paper ? 0 : 9)
    }

    @ViewBuilder
    private var band: some View {
        switch material {
        case .cloth:
            Rectangle().fill(ink.opacity(0.35)).frame(height: 1.5)
        case .leather:
            VStack(spacing: 3) {
                Rectangle().fill(hearth.outline.opacity(0.32)).frame(height: 2.5)
                Rectangle().fill(hearth.outline.opacity(0.32)).frame(height: 2.5)
            }
        case .paper:
            Rectangle().fill(tint).frame(height: 9)
        case .vintage:
            VStack(spacing: 2) {
                Rectangle().fill(hearth.ember.opacity(0.85)).frame(height: 1.5)
                Rectangle().fill(hearth.ember.opacity(0.85)).frame(height: 1.5)
            }
        }
    }
}

struct HearthRoomObjectView: View {
    let object: HearthRoom.Object
    let device: HearthRoomDevicePreferences
    let status: HearthRoomStatus
    let timer: HearthFocusTimer
    let scale: CGFloat
    var caption: String?

    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(spacing: 4) {
            art
                .frame(width: 52 * scale, height: 58 * scale, alignment: .bottom)
            if let caption {
                Text(caption)
                    .font(.hearthUI(10, weight: .semibold))
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(1)
            }
        }
        .frame(minWidth: 44, minHeight: 44)
        .contentShape(Rectangle())
    }

    @ViewBuilder
    private var art: some View {
        switch object {
        case .lamp: lamp
        case .stack: stack
        case .hourglass: hourglass
        case .calendar: calendar
        case .plant: plant
        case .trophy: glyph(status.milestone?.systemImage ?? "trophy", lit: status.milestone != nil)
        case .quote: pictureFrame
        case .envelope: EmptyView()
        }
    }

    private func glyph(_ name: String, lit: Bool, size: CGFloat = 32) -> some View {
        Image(systemName: name)
            .font(.system(size: size * scale, weight: .medium))
            .foregroundStyle(lit ? hearth.ember : hearth.textTertiary)
    }

    private var lamp: some View {
        ZStack(alignment: .bottom) {
            if device.effects, device.lighting != .daylight {
                Circle()
                    .fill(hearth.ember.opacity(device.lighting == .lamplight ? 0.3 : 0.14))
                    .blur(radius: 10)
                    .frame(width: 46 * scale, height: 46 * scale)
                    .offset(y: -10 * scale)
            }
            glyph(device.lighting == .daylight ? "lamp.desk" : "lamp.desk.fill", lit: device.lighting != .embers, size: 34)
        }
    }

    private var stack: some View {
        glyph("books.vertical.fill", lit: status.queueCount > 0)
            .overlay(alignment: .topTrailing) {
                if status.queueCount > 0 {
                    Text("\(min(status.queueCount, 99))")
                        .font(.hearthUI(10, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(hearth.readableOnEmber)
                        .padding(.horizontal, 5)
                        .padding(.vertical, 1)
                        .background(hearth.ember, in: Capsule())
                        .offset(x: 8, y: -6)
                }
            }
    }

    @ViewBuilder
    private var hourglass: some View {
        switch timer.phase {
        case .idle:
            glyph("hourglass", lit: false)
        case .paused(let remaining):
            sand("hourglass", remaining: remaining, lit: false)
        case .running:
            TimelineView(.periodic(from: .now, by: 1)) { context in
                let remaining = timer.remaining(at: context.date)
                sand(
                    remaining > timer.plannedSeconds / 2 ? "hourglass.tophalf.filled" : "hourglass.bottomhalf.filled",
                    remaining: remaining, lit: true
                )
            }
        }
    }

    private func sand(_ name: String, remaining: TimeInterval, lit: Bool) -> some View {
        VStack(spacing: 2) {
            glyph(name, lit: lit, size: 26)
            Text(HearthFormat.clock(remaining))
                .font(.hearthUI(10, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(hearth.textSecondary)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
        }
    }

    private var calendar: some View {
        let shape = RoundedRectangle(cornerRadius: 6, style: .continuous)
        return VStack(spacing: 0) {
            Text(Date.now.formatted(.dateTime.month(.abbreviated)).uppercased())
                .font(.hearthUI(8, weight: .bold))
                .foregroundStyle(hearth.readableOnEmber)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 2)
                .background(hearth.ember)
            Text(Date.now.formatted(.dateTime.day()))
                .font(.hearthDisplay(18, weight: .bold))
                .foregroundStyle(hearth.text)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .frame(width: 40 * scale, height: 44 * scale)
        .background(hearth.bgElevated)
        .clipShape(shape)
        .hearthOutlined(shape)
    }

    // The plant grows with the selected goal's period and flowers once the goal is met.
    private var plant: some View {
        let fraction = status.goal?.fraction
        let stage: (name: String, size: CGFloat) = switch fraction {
        case nil: ("leaf", 18)
        case let value? where value >= 1: ("tree.fill", 32)
        case let value? where value >= 0.5: ("tree", 28)
        case let value? where value > 0: ("leaf.fill", 22)
        default: ("leaf", 20)
        }
        let pot = RoundedRectangle(cornerRadius: 3, style: .continuous)
        return VStack(spacing: 0) {
            Image(systemName: stage.name)
                .font(.system(size: stage.size * scale, weight: .medium))
                .foregroundStyle(fraction == nil ? hearth.textTertiary : (status.goal?.isComplete == true ? hearth.statusOK : hearth.ember))
            pot
                .fill(hearth.decorated ? hearth.wood : hearth.bgSunken)
                .hearthOutlined(pot)
                .frame(width: 24 * scale, height: 13 * scale)
        }
    }

    private var pictureFrame: some View {
        let shape = RoundedRectangle(cornerRadius: 4, style: .continuous)
        return Image(systemName: "quote.opening")
            .font(.system(size: 16 * scale, weight: .semibold))
            .foregroundStyle(status.passage == nil ? hearth.textTertiary : hearth.ember)
            .frame(width: 42 * scale, height: 46 * scale)
            .background(hearth.decorated ? hearth.pageEdge.opacity(0.9) : hearth.bgElevated)
            .clipShape(shape)
            .overlay {
                shape.strokeBorder(hearth.decorated ? hearth.wood : hearth.hairline, lineWidth: 3.5)
            }
    }
}
#endif
