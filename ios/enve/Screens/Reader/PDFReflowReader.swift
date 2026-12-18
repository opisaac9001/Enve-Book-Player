#if os(iOS)
import PDFKit
import SwiftUI
import UIKit

struct PDFReflowReader: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.profileSession) private var capturedSession
    @Environment(\.hearth) private var hearth
    @State private var session: PDFReflowSession?

    init(model: ClassicReaderModel) {
        _model = ObservedObject(wrappedValue: model)
    }

    var body: some View {
        ZStack {
            hearth.bg.ignoresSafeArea()
            if let session, let document {
                PDFReflowWorkspace(model: model, session: session, document: document)
            } else {
                ProgressView()
                    .tint(hearth.ember)
            }
        }
        .task { await prepare() }
        .onDisappear { session?.close() }
    }

    private var document: PDFDocument? {
        if case .readyPDF(let document) = model.state { return document }
        return nil
    }

    private func prepare() async {
        guard session == nil, let document else { return }
        let profileSession = capturedSession ?? .owner
        let session = PDFReflowSession(
            bookID: model.book.stableId,
            pageCount: document.pageCount,
            originPage: model.progressStablePDFPageIndex,
            store: PDFReflowStore(defaults: profileSession.defaults)
        )
        self.session = session
        await session.start(
            document: document,
            fileURL: document.documentURL ?? model.pagedPublicationFileURL,
            cachesDirectory: profileSession.storage.cachesDirectory
        )
    }
}

private struct PDFReflowWorkspace: View {
    typealias ViewMode = PDFReflowStore.ViewMode

    private struct ReturnPoint: Equatable {
        var anchor: PDFReflowAnchor
        var mode: ViewMode
    }

    private struct JumpRequest: Equatable {
        var anchor: PDFReflowAnchor
        var token = UUID()
    }

    private struct HighlightKey: Equatable {
        var loadedPages: [Int]
        var marks: [PDFReflowMark]
        var resolved: [String: PDFReflowAnchor]
    }

    private struct NoteDraft: Identifiable {
        enum Target {
            case new(page: Int, text: String)
            case existing(ReaderAnnotation)
        }

        var target: Target
        let id = UUID()
    }

    private static let markColorHex = "#FFF59D"
    private static let originalLeadInterval: TimeInterval = 0.8

    struct RegionItem: Identifiable, Equatable {
        var page: Int
        var region: PDFReflowRegion
        var id: String { region.imageName ?? "\(page)-\(region.kind.rawValue)" }
    }

    private enum Route: Identifiable {
        case sample, conversion, cleanup(Int), marks

        var id: String {
            switch self {
            case .sample: "sample"
            case .conversion: "conversion"
            case .cleanup(let page): "cleanup-\(page)"
            case .marks: "marks"
            }
        }
    }

    private enum Row: Identifiable {
        case header(Int)
        case block(PDFReflowAnchor, PDFReflowBlock)
        case pending(Int)
        case empty(Int)

        var id: PDFReflowAnchor {
            switch self {
            case .header(let page): .header(page)
            case .block(let anchor, _): anchor
            case .pending(let page): PDFReflowAnchor(page: page, block: -2)
            case .empty(let page): PDFReflowAnchor(page: page, block: -3)
            }
        }
    }

    @ObservedObject var model: ClassicReaderModel
    let session: PDFReflowSession
    let document: PDFDocument

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var mode: ViewMode = .reflow
    @State private var position: PDFReflowAnchor?
    @State private var jumpRequest: JumpRequest?
    @State private var restoreAnchor: PDFReflowAnchor?
    @State private var originalPage = 0
    @State private var originalTarget: PDFReflowOriginalTarget?
    @State private var returnPoint: ReturnPoint?
    @State private var pinned: RegionItem?
    @State private var pinnedExpanded = true
    @State private var pinnedHeight: CGFloat = 220
    @State private var paneFraction: CGFloat = 0.5
    @State private var paneDragStart: CGFloat?
    @State private var zoomed: RegionItem?
    @State private var route: Route?
    @State private var highlights: [PDFReflowAnchor: [PDFReflowMark]] = [:]
    @State private var confirmation: Task<Void, Never>?
    @State private var hasRestored = false
    @State private var noteDraft: NoteDraft?
    @State private var noteText = ""
    @State private var noteAfterSheet: String?
    @State private var originalLeadsUntil = Date.distantPast

    private var isWide: Bool { sizeClass == .regular }
    private var modes: [ViewMode] { isWide ? ViewMode.allCases : [.reflow, .original] }
    private var effectiveMode: ViewMode { mode == .sideBySide && !isWide ? .reflow : mode }
    private var currentPage: Int { effectiveMode == .original ? originalPage : (position?.page ?? originalPage) }

    var body: some View {
        VStack(spacing: 0) {
            toolbar
            Rectangle().fill(hearth.hairline).frame(height: 1)
            statusStrip
            content
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .background(hearth.bg.ignoresSafeArea())
        .overlay(alignment: .bottom) { returnControl }
        .environment(\.openURL, OpenURLAction { handleLink($0) })
        .sheet(item: $route, onDismiss: {
            guard let id = noteAfterSheet else { return }
            noteAfterSheet = nil
            editNote(id)
        }) { route in
            sheet(for: route)
                .enveEnvironment()
        }
        .fullScreenCover(item: $zoomed) { item in
            PDFReflowZoomScreen(
                region: item.region,
                pageLabel: pageLabel(item.page),
                url: item.region.imageName.flatMap(session.imageURL(for:))
            ) {
                openOriginal(item.page, returningTo: position)
            }
            .enveEnvironment()
        }
        .alert(
            noteTitle,
            isPresented: Binding(get: { noteDraft != nil }, set: { if !$0 { noteDraft = nil } }),
            presenting: noteDraft
        ) { draft in
            TextField("Note", text: $noteText)
            Button("Save") { saveNote(draft) }
            Button("Cancel", role: .cancel) {}
        }
        .onAppear(perform: restore)
        .onDisappear { confirmation?.cancel() }
        .onChange(of: position) { _, anchor in reflowMoved(to: anchor) }
        .onChange(of: mode) { _, mode in modeChanged(to: mode) }
        .onChange(of: session.availability) { _, availability in offerSample(availability) }
        .onChange(of: restoreAnchor.map { session.pages[$0.page] != nil } ?? false) { _, loaded in
            guard loaded, let anchor = restoreAnchor else { return }
            restoreAnchor = nil
            let blocks = session.pages[anchor.page]?.blocks.count ?? 0
            jumpRequest = JumpRequest(anchor: anchor.block < blocks ? anchor : .header(anchor.page))
        }
        .onChange(of: highlightKey, initial: true) { _, _ in recomputeHighlights() }
    }

    private var toolbar: some View {
        HStack(spacing: 12) {
            Button("Done", action: finish)
                .font(.hearthUI(17, weight: .semibold))
            Spacer(minLength: 0)
            Picker("View", selection: $mode) {
                ForEach(modes) { mode in
                    Text(mode.title).tag(mode)
                }
            }
            .pickerStyle(.segmented)
            .frame(maxWidth: isWide ? 380 : 220)
            .disabled(session.availability != .ready)
            Spacer(minLength: 0)
            if effectiveMode != .original {
                Menu {
                    Button("Larger Text", systemImage: "textformat.size.larger") {
                        session.setFontScale(session.fontScale + 0.1)
                    }
                    .disabled(session.fontScale >= PDFReflowStore.fontScaleRange.upperBound)
                    Button("Smaller Text", systemImage: "textformat.size.smaller") {
                        session.setFontScale(session.fontScale - 0.1)
                    }
                    .disabled(session.fontScale <= PDFReflowStore.fontScaleRange.lowerBound)
                    Button("Reset Text Size", systemImage: "arrow.counterclockwise") {
                        session.setFontScale(1)
                    }
                } label: {
                    Image(systemName: "textformat.size")
                        .frame(minWidth: 44, minHeight: 44)
                }
                .accessibilityLabel("Text size")
                .accessibilityValue("\(Int((session.fontScale * 100).rounded())) percent")
            }
            moreMenu
        }
        .tint(hearth.ember)
        .foregroundStyle(hearth.ember)
        .padding(.horizontal, 16)
        .padding(.vertical, 6)
    }

    private var moreMenu: some View {
        Menu {
            if returnPoint != nil {
                Button("Back to Previous Paragraph", systemImage: "arrow.uturn.backward", action: goBack)
            }
            Button("Return to Page \(pageLabel(session.originPage))", systemImage: "bookmark") {
                returnPoint = nil
                originalTarget = PDFReflowOriginalTarget(page: session.originPage)
                jump(to: .header(session.originPage))
            }
            if !session.outline.isEmpty {
                Menu("Contents") {
                    ForEach(session.outline.indices, id: \.self) { index in
                        let entry = session.outline[index]
                        Button(entry.title) {
                            originalTarget = PDFReflowOriginalTarget(page: entry.page)
                            jump(to: .header(entry.page))
                        }
                    }
                }
            }
            if session.availability == .ready {
                Divider()
                Button("Sample Pages", systemImage: "doc.text.magnifyingglass") { route = .sample }
                Button("Conversion and Storage", systemImage: "internaldrive") { route = .conversion }
                Button("Clean Up Scanned Pages", systemImage: "wand.and.stars") { route = .cleanup(currentPage) }
                Button("Review Marks", systemImage: "highlighter") { route = .marks }
            }
        } label: {
            Image(systemName: "ellipsis.circle")
                .frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel("More")
    }

    @ViewBuilder
    private var statusStrip: some View {
        if session.isConvertingAll || !session.failures.isEmpty {
            HStack(spacing: 12) {
                if session.isConvertingAll {
                    ProgressView(value: session.convertedFraction)
                        .tint(hearth.ember)
                        .frame(maxWidth: 160)
                    Text("\(session.convertedPages.count) of \(session.pageCount) pages ready")
                        .foregroundStyle(hearth.textSecondary)
                    Button("Cancel") { session.cancelConversion() }
                }
                Spacer(minLength: 0)
                if !session.failures.isEmpty {
                    Text(session.failures.count == 1 ? "1 page failed" : "\(session.failures.count) pages failed")
                        .foregroundStyle(hearth.statusWarn)
                    Button("Retry") { session.retryFailures() }
                }
            }
            .font(.hearthCaption)
            .tint(hearth.ember)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .background(hearth.bgElevated)
            .accessibilityElement(children: .contain)
        }
    }

    @ViewBuilder
    private var content: some View {
        switch session.availability {
        case .preparing:
            ProgressView()
                .tint(hearth.ember)
        case .unavailable(let message):
            VStack(spacing: 0) {
                Label(message, systemImage: "lock.doc")
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textSecondary)
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(hearth.bgElevated)
                originalPane
            }
        case .ready:
            GeometryReader { geometry in
                panes(in: geometry.size)
            }
        }
    }

    private func panes(in size: CGSize) -> some View {
        let split = effectiveMode == .sideBySide || (effectiveMode == .reflow && isWide && pinned != nil)
        let facingWidth = split ? (size.width * paneFraction).rounded() : size.width
        let reflowWidth = split ? size.width - facingWidth : size.width
        let showsFacing = split || effectiveMode == .original
        let showsReflow = effectiveMode != .original

        return ZStack(alignment: .topLeading) {
            reflowPane
                .frame(width: reflowWidth, height: size.height)
                .offset(x: split ? facingWidth : 0)
                .opacity(showsReflow ? 1 : 0)
                .allowsHitTesting(showsReflow)
                .accessibilityHidden(!showsReflow)
                .overlay(alignment: .topTrailing) {
                    if showsReflow, !isWide, let pinned {
                        compactPinned(pinned)
                    }
                }

            ZStack {
                originalPane
                if isWide, effectiveMode != .original, let pinned {
                    PDFReflowPinnedPanel(
                        region: pinned.region,
                        url: pinned.region.imageName.flatMap(session.imageURL(for:)),
                        isCompact: false,
                        isExpanded: .constant(true),
                        height: $pinnedHeight,
                        onZoom: { zoomed = pinned },
                        onUnpin: unpin
                    )
                    .padding(16)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                    .background(hearth.bg)
                }
            }
            .frame(width: facingWidth, height: size.height)
            .opacity(showsFacing ? 1 : 0)
            .allowsHitTesting(showsFacing)
            .accessibilityHidden(!showsFacing)

            if split {
                paneDivider(totalWidth: size.width)
                    .frame(height: size.height)
                    .offset(x: facingWidth - 8)
            }
        }
    }

    private var originalPane: some View {
        PDFReflowOriginalView(
            document: document,
            target: originalTarget,
            marks: marks,
            markFallbackColor: hearth.ember,
            onPageChange: originalMoved,
            onInteraction: { session.noteOriginalActivity() },
            onVisibleTop: originalScrolled,
            onMark: session.availability == .ready ? { page, text, withNote in mark(text, page: page, withNote: withNote) } : nil
        )
        .background(hearth.bgSunken)
    }

    private var reflowPane: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 16) {
                    ForEach(rows) { row in
                        rowView(row)
                    }
                }
                .scrollTargetLayout()
                .frame(maxWidth: 680)
                .padding(.horizontal, 20)
                .padding(.top, 16)
                .padding(.bottom, 96)
                .frame(maxWidth: .infinity)
            }
            .scrollPosition(id: $position, anchor: .top)
            .onChange(of: jumpRequest) { _, request in
                guard let request else { return }
                proxy.scrollTo(request.anchor, anchor: .top)
            }
        }
    }

    private var rows: [Row] {
        var rows: [Row] = []
        rows.reserveCapacity(session.pageCount * 2)
        for page in 0..<session.pageCount {
            rows.append(.header(page))
            guard let converted = session.pages[page] else {
                rows.append(.pending(page))
                continue
            }
            if converted.blocks.isEmpty { rows.append(.empty(page)) }
            for (offset, block) in converted.blocks.enumerated() {
                rows.append(.block(PDFReflowAnchor(page: page, block: offset), block))
            }
        }
        return rows
    }

    @ViewBuilder
    private func rowView(_ row: Row) -> some View {
        switch row {
        case .header(let page):
            pageHeader(page)
        case .block(let anchor, let block):
            PDFReflowBlockView(
                block: block,
                fontScale: session.fontScale,
                highlights: highlights[anchor] ?? [],
                imageURL: { session.imageURL(for: $0) },
                markActions: PDFReflowMarkActions(
                    add: { text, withNote in mark(text, page: anchor.page, withNote: withNote) },
                    editNote: editNote,
                    remove: removeMarks
                ),
                onZoom: { zoomed = RegionItem(page: anchor.page, region: $0) },
                onPin: { pin(RegionItem(page: anchor.page, region: $0)) },
                onOpenOriginal: { openOriginal(anchor.page, returningTo: anchor) }
            )
        case .pending(let page):
            pendingRow(page)
                .onAppear { session.request(page) }
        case .empty(let page):
            noticeRow(page, systemImage: "doc", text: "This page has no text or images.")
        }
    }

    private func pageHeader(_ page: Int) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Button {
                openOriginal(page, returningTo: position)
            } label: {
                HStack(spacing: 10) {
                    Rectangle().fill(hearth.hairline).frame(height: 1)
                    Label("Page \(pageLabel(page))", systemImage: "doc.viewfinder")
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(hearth.textTertiary)
                        .fixedSize()
                    Rectangle().fill(hearth.hairline).frame(height: 1)
                }
                .frame(minHeight: 32)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Page \(pageLabel(page))")
            .accessibilityHint("Opens the original page.")
            .accessibilityAddTraits(.isHeader)

            if let flags = session.pages[page]?.flags {
                if flags.contains(.needsOCR) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text("This scanned page is shown as the original image.")
                            .foregroundStyle(hearth.textSecondary)
                        Button("Recognize Text") { route = .cleanup(page) }
                            .foregroundStyle(hearth.ember)
                    }
                    .font(.hearthCaption)
                }
                if flags.contains(.columnOrderUncertain) {
                    Text("The column order on this page couldn't be confirmed, so it keeps its original layout.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                if flags.contains(.recognizedText) {
                    Text("Text recognized from a scan. Check the original for accuracy.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
            }
        }
    }

    private func pendingRow(_ page: Int) -> some View {
        HStack(spacing: 12) {
            if let failure = session.failures[page] {
                Image(systemName: "exclamationmark.triangle")
                    .foregroundStyle(hearth.statusWarn)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Page \(pageLabel(page)) couldn't be converted.")
                        .font(.hearthUI(15, weight: .semibold))
                        .foregroundStyle(hearth.text)
                    Text(failure)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                Spacer(minLength: 0)
                Button("Retry") { session.retry(page) }
                    .foregroundStyle(hearth.ember)
            } else {
                ProgressView()
                    .tint(hearth.ember)
                Text(session.converting.contains(page) ? "Converting page \(pageLabel(page))…" : "Preparing page \(pageLabel(page))…")
                    .font(.hearthUI(15))
                    .foregroundStyle(hearth.textSecondary)
                Spacer(minLength: 0)
            }
            Button("Original") { openOriginal(page, returningTo: position) }
                .foregroundStyle(hearth.ember)
        }
        .font(.hearthUI(15))
        .padding(14)
        .frame(minHeight: 120)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous))
        .accessibilityElement(children: .contain)
    }

    private func noticeRow(_ page: Int, systemImage: String, text: String) -> some View {
        HStack(spacing: 12) {
            Label(text, systemImage: systemImage)
                .font(.hearthUI(15))
                .foregroundStyle(hearth.textSecondary)
            Spacer(minLength: 0)
            Button("Original") { openOriginal(page, returningTo: position) }
                .foregroundStyle(hearth.ember)
        }
        .padding(14)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous))
    }

    private func compactPinned(_ item: RegionItem) -> some View {
        PDFReflowPinnedPanel(
            region: item.region,
            url: item.region.imageName.flatMap(session.imageURL(for:)),
            isCompact: true,
            isExpanded: $pinnedExpanded,
            height: $pinnedHeight,
            onZoom: { zoomed = item },
            onUnpin: unpin
        )
        .frame(maxWidth: pinnedExpanded ? 420 : nil)
        .padding(12)
    }

    private func paneDivider(totalWidth: CGFloat) -> some View {
        Rectangle()
            .fill(hearth.hairline)
            .frame(width: 1)
            .frame(width: 16)
            .contentShape(Rectangle())
            .gesture(
                DragGesture()
                    .onChanged { value in
                        let start = paneDragStart ?? paneFraction
                        paneDragStart = start
                        paneFraction = min(max(start + value.translation.width / max(totalWidth, 1), 0.3), 0.7)
                    }
                    .onEnded { _ in paneDragStart = nil }
            )
            .accessibilityElement()
            .accessibilityLabel("Pane divider")
            .accessibilityValue("\(Int((paneFraction * 100).rounded())) percent original")
            .accessibilityAdjustableAction { direction in
                switch direction {
                case .increment: paneFraction = min(paneFraction + 0.05, 0.7)
                case .decrement: paneFraction = max(paneFraction - 0.05, 0.3)
                @unknown default: break
                }
            }
    }

    @ViewBuilder
    private var returnControl: some View {
        if returnPoint != nil {
            HStack(spacing: 4) {
                Button(action: goBack) {
                    Label("Back to Paragraph", systemImage: "arrow.uturn.backward")
                        .font(.hearthUI(15, weight: .semibold))
                        .padding(.leading, 16)
                        .padding(.vertical, 12)
                }
                Button {
                    returnPoint = nil
                } label: {
                    Image(systemName: "xmark")
                        .font(.hearthUI(13, weight: .bold))
                        .frame(width: 44, height: 44)
                }
                .accessibilityLabel("Dismiss")
            }
            .foregroundStyle(hearth.readableOnEmber)
            .background(hearth.ember, in: Capsule())
            .padding(.bottom, 20)
            .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
        }
    }

    @ViewBuilder
    private func sheet(for route: Route) -> some View {
        switch route {
        case .sample:
            PDFReflowSampleSheet(session: session, pageLabel: pageLabel) { page in
                self.route = .cleanup(page)
            }
        case .conversion:
            PDFReflowConversionSheet(session: session, pageLabel: pageLabel)
        case .cleanup(let page):
            PDFReflowCleanupSheet(session: session, initialPage: page, pageLabel: pageLabel)
        case .marks:
            PDFReflowMarksSheet(
                session: session,
                results: session.markResults(for: marks),
                pageLabel: pageLabel,
                onShowOriginal: { page in
                    self.route = nil
                    openOriginal(page, returningTo: position)
                },
                onShowInText: { anchor in
                    self.route = nil
                    if effectiveMode == .original { mode = .reflow }
                    jump(to: anchor)
                },
                onEditNote: { id in
                    noteAfterSheet = id
                    self.route = nil
                },
                onRemove: { removeMarks([$0]) }
            )
        }
    }

    private var marks: [PDFReflowMark] {
        model.annotationController.annotations.compactMap { annotation in
            guard let page = ReaderLocatorProgress.parsePDFLocator(annotation.locator),
                  !annotation.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            return PDFReflowMark(id: annotation.id, pageIndex: page, text: annotation.text, colorHex: annotation.colorHex, note: annotation.note)
        }
    }

    private var highlightKey: HighlightKey {
        HighlightKey(loadedPages: session.pages.keys.sorted(), marks: marks, resolved: session.resolvedMarkAnchors)
    }

    private var noteTitle: String {
        if case .existing = noteDraft?.target { return "Edit Note" }
        return "Add Note"
    }

    private func mark(_ text: String, page: Int, withNote: Bool) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if withNote {
            noteText = ""
            noteDraft = NoteDraft(target: .new(page: page, text: trimmed))
        } else {
            addAnnotation(trimmed, page: page, note: nil)
        }
    }

    // The annotation controller stamps new marks with the reader's current PDF page, so it is moved there first.
    private func addAnnotation(_ text: String, page: Int, note: String?) {
        confirmation?.cancel()
        model.progressRestorePDFPage(page)
        model.annotationController.addAnnotation(text: text, note: note, style: .highlight, colorHex: Self.markColorHex)
        UIAccessibility.post(notification: .announcement, argument: note == nil ? "Highlighted" : "Note added")
    }

    private func editNote(_ id: String) {
        guard let annotation = model.annotationController.annotations.first(where: { $0.id == id }) else { return }
        noteText = annotation.note ?? ""
        noteDraft = NoteDraft(target: .existing(annotation))
    }

    private func saveNote(_ draft: NoteDraft) {
        let trimmed = noteText.trimmingCharacters(in: .whitespacesAndNewlines)
        let note = trimmed.isEmpty ? nil : trimmed
        switch draft.target {
        case .new(let page, let text):
            addAnnotation(text, page: page, note: note)
        case .existing(let annotation):
            model.annotationController.updateAnnotation(annotation, note: note, replaceNote: true)
        }
        noteDraft = nil
    }

    private func removeMarks(_ ids: [String]) {
        let removed = model.annotationController.annotations.filter { ids.contains($0.id) }
        for annotation in removed {
            model.annotationController.removeAnnotation(annotation)
            session.forgetMark(annotation.id)
        }
        if !removed.isEmpty {
            UIAccessibility.post(notification: .announcement, argument: removed.count == 1 ? "Highlight removed" : "\(removed.count) highlights removed")
        }
    }

    private func recomputeHighlights() {
        var map: [PDFReflowAnchor: [PDFReflowMark]] = [:]
        for result in session.markResults(for: marks) {
            if case .matched(let anchor) = result.status {
                map[anchor, default: []].append(result.mark)
            }
        }
        highlights = map
    }

    private func pageLabel(_ page: Int) -> String {
        document.page(at: page)?.label ?? "\(page + 1)"
    }

    private func restore() {
        guard !hasRestored else { return }
        hasRestored = true
        let stored = session.store.viewMode(forBookID: session.bookID)
        mode = !isWide && stored == .sideBySide ? .reflow : stored
        let origin = session.originPage
        originalPage = origin
        originalTarget = PDFReflowOriginalTarget(page: origin)
        if let saved = session.store.location(forBookID: session.bookID), saved.page == origin, saved.block >= 0 {
            restoreAnchor = saved
        }
        jump(to: .header(origin))
        offerSample(session.availability)
    }

    private func offerSample(_ availability: PDFReflowSession.Availability) {
        guard availability == .ready, route == nil, !session.store.hasReviewedSample(forBookID: session.bookID) else { return }
        route = .sample
    }

    private func jump(to anchor: PDFReflowAnchor) {
        if anchor.block >= 0, session.pages[anchor.page] == nil {
            restoreAnchor = anchor
            session.request(anchor.page)
            jumpRequest = JumpRequest(anchor: .header(anchor.page))
        } else {
            jumpRequest = JumpRequest(anchor: anchor)
        }
        position = jumpRequest?.anchor
    }

    private func reflowMoved(to anchor: PDFReflowAnchor?) {
        guard let anchor else { return }
        session.focus(on: anchor.page)
        if anchor.block >= 0 { session.store.setLocation(anchor, forBookID: session.bookID) }
        if effectiveMode != .original { scheduleConfirmation(anchor.page) }
        guard effectiveMode == .sideBySide, pinned == nil, Date() >= originalLeadsUntil,
              session.pages[anchor.page]?.isMappingReliable ?? true else { return }
        if let frame = session.pages[anchor.page]?.frame(of: anchor.block) {
            originalTarget = PDFReflowOriginalTarget(page: anchor.page, frame: frame)
        } else if anchor.page != originalPage {
            originalTarget = PDFReflowOriginalTarget(page: anchor.page)
        }
    }

    private func originalMoved(to page: Int, byUser: Bool) {
        originalPage = page
        session.store.setOriginalPage(page, forBookID: session.bookID)
        guard byUser else { return }
        if effectiveMode == .original { scheduleConfirmation(page) }
        guard effectiveMode == .sideBySide, position?.page != page,
              session.pages[page]?.isMappingReliable ?? true,
              session.pages[page]?.hasBlockFrames != true else { return }
        originalLeadsUntil = Date().addingTimeInterval(Self.originalLeadInterval)
        jump(to: .header(page))
    }

    private func originalScrolled(to page: Int, normalizedY: CGFloat) {
        guard effectiveMode == .sideBySide, pinned == nil,
              let block = session.pages[page]?.block(atVisibleTop: normalizedY) else { return }
        let anchor = PDFReflowAnchor(page: page, block: block)
        guard anchor != position else { return }
        originalLeadsUntil = Date().addingTimeInterval(Self.originalLeadInterval)
        jump(to: anchor)
    }

    private func modeChanged(to mode: ViewMode) {
        session.store.setViewMode(mode, forBookID: session.bookID)
        guard mode == .sideBySide, let page = position?.page, page != originalPage,
              session.pages[page]?.isMappingReliable ?? true else { return }
        originalTarget = PDFReflowOriginalTarget(page: page)
    }

    private func openOriginal(_ page: Int, returningTo anchor: PDFReflowAnchor?) {
        if effectiveMode != .original {
            returnPoint = ReturnPoint(anchor: anchor ?? position ?? .header(page), mode: mode)
        }
        originalTarget = PDFReflowOriginalTarget(page: page)
        if effectiveMode == .reflow {
            mode = isWide && pinned == nil ? .sideBySide : .original
        }
        UIAccessibility.post(notification: .announcement, argument: "Original page \(pageLabel(page))")
    }

    private func goBack() {
        guard let point = returnPoint else { return }
        returnPoint = nil
        mode = point.mode
        jump(to: point.anchor)
    }

    private func pin(_ item: RegionItem) {
        pinned = item
        pinnedExpanded = true
        UIAccessibility.post(notification: .announcement, argument: "\(PDFReflowBlockView.title(for: item.region.kind)) pinned")
    }

    private func unpin() {
        pinned = nil
        originalTarget = PDFReflowOriginalTarget(page: originalPage)
    }

    private func handleLink(_ url: URL) -> OpenURLAction.Result {
        guard url.scheme == PDFReflowBlockView.citationScheme else { return .systemAction }
        let label = String(url.absoluteString.dropFirst(PDFReflowBlockView.citationScheme.count + 1))
        let index = (0..<document.pageCount).first { document.page(at: $0)?.label == label }
            ?? Int(label).map { $0 - 1 }.flatMap { (0..<document.pageCount).contains($0) ? $0 : nil }
        if let index { openOriginal(index, returningTo: position) }
        return .handled
    }

    private func scheduleConfirmation(_ page: Int) {
        guard returnPoint == nil else { return }
        confirmation?.cancel()
        confirmation = Task {
            try? await Task.sleep(for: .seconds(2))
            guard !Task.isCancelled else { return }
            model.progressRestorePDFPage(page)
        }
    }

    private func finish() {
        confirmation?.cancel()
        let page = returnPoint.map { $0.mode == .original ? originalPage : $0.anchor.page } ?? currentPage
        model.progressRestorePDFPage(page)
        dismiss()
    }
}
#endif
