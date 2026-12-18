#if os(iOS)
import PDFKit
import SwiftUI
import UIKit

struct PDFReflowMarkActions {
    var add: (_ text: String, _ withNote: Bool) -> Void
    var editNote: (_ markID: String) -> Void
    var remove: (_ markIDs: [String]) -> Void
}

struct PDFReflowBlockView: View {
    static let citationScheme = "enve-reflow-page"

    let block: PDFReflowBlock
    let fontScale: Double
    let highlights: [PDFReflowMark]
    let imageURL: (String) -> URL?
    var markActions: PDFReflowMarkActions?
    var onZoom: ((PDFReflowRegion) -> Void)?
    var onPin: ((PDFReflowRegion) -> Void)?
    var onOpenOriginal: (() -> Void)?

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        switch block {
        case .heading(let text):
            Text(text)
                .font(.hearthDisplay(17 * 1.3 * fontScale, weight: .semibold))
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 8)
                .accessibilityAddTraits(.isHeader)
        case .paragraph(let text):
            PDFReflowParagraphText(
                content: PDFReflowParagraphText.Content(
                    text: text,
                    pointSize: Hearth.scaled(17 * fontScale),
                    highlights: highlights,
                    textColor: hearth.text,
                    accent: hearth.ember
                ),
                actions: markActions
            )
            .id(dynamicTypeSize)
        case .region(let region):
            regionView(region)
        }
    }

    private func regionView(_ region: PDFReflowRegion) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Button {
                onZoom?(region)
            } label: {
                PDFReflowRegionImage(url: region.imageName.flatMap(imageURL), aspectRatio: region.aspectRatio)
            }
            .buttonStyle(.plain)
            .disabled(onZoom == nil)
            .accessibilityLabel(Self.accessibilityLabel(for: region))
            .accessibilityHint("Opens a zoomable view of the original.")
            .accessibilityAction(named: "Pin") { onPin?(region) }
            .accessibilityAction(named: "Open original page") { onOpenOriginal?() }

            if let caption = region.caption {
                Text(caption)
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .textSelection(.enabled)
            }

            HStack(spacing: 12) {
                Overline(Self.title(for: region.kind))
                Spacer(minLength: 0)
                if let onPin {
                    Button { onPin(region) } label: {
                        Image(systemName: "pin")
                            .frame(minWidth: 44, minHeight: 32)
                    }
                    .accessibilityLabel("Pin \(Self.title(for: region.kind).lowercased())")
                }
                if let onOpenOriginal {
                    Button(action: onOpenOriginal) {
                        Image(systemName: "doc.viewfinder")
                            .frame(minWidth: 44, minHeight: 32)
                    }
                    .accessibilityLabel("Open original page")
                }
            }
            .foregroundStyle(hearth.ember)
            .font(.hearthUI(15, weight: .medium))
        }
        .padding(10)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous).strokeBorder(hearth.hairline)
        }
    }

    static func title(for kind: PDFReflowRegion.Kind) -> String {
        switch kind {
        case .figure: "Figure"
        case .table: "Table"
        case .equation: "Equation"
        case .columns: "Original layout"
        case .scan: "Scanned page"
        }
    }

    static func accessibilityLabel(for region: PDFReflowRegion) -> String {
        [title(for: region.kind), region.caption, region.altText].compactMap { $0 }.joined(separator: ". ")
    }
}

/// UITextView exposes the selected range, which SwiftUI's selectable `Text` does not.
struct PDFReflowParagraphText: UIViewRepresentable {
    struct Content: Equatable {
        var text: String
        var pointSize: CGFloat
        var highlights: [PDFReflowMark]
        var textColor: Color
        var accent: Color
    }

    let content: Content
    let actions: PDFReflowMarkActions?

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.isEditable = false
        view.isSelectable = true
        view.isScrollEnabled = false
        view.backgroundColor = .clear
        view.textContainerInset = .zero
        view.textContainer.lineFragmentPadding = 0
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.delegate = context.coordinator
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        let coordinator = context.coordinator
        coordinator.actions = actions
        coordinator.openURL = context.environment.openURL
        guard coordinator.content != content else { return }
        coordinator.content = content
        let rendered = Self.render(content)
        coordinator.markRanges = rendered.markRanges
        view.attributedText = rendered.text
        view.linkTextAttributes = [
            .foregroundColor: UIColor(content.accent),
            .underlineStyle: NSUnderlineStyle.single.rawValue,
        ]
        let count = rendered.markRanges.count
        view.accessibilityHint = count == 0 ? nil : count == 1 ? "Contains a highlight." : "Contains \(count) highlights."
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        guard let width = proposal.width, width.isFinite, width > 0 else { return nil }
        let height = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
        return CGSize(width: width, height: ceil(height))
    }

    private static func render(_ content: Content) -> (text: NSAttributedString, markRanges: [(id: String, range: NSRange)]) {
        var font = UIFont.systemFont(ofSize: content.pointSize)
        if let serif = font.fontDescriptor.withDesign(.serif) {
            font = UIFont(descriptor: serif, size: content.pointSize)
        }
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineSpacing = content.pointSize * 0.3
        let text = content.text
        let result = NSMutableAttributedString(string: text, attributes: [
            .font: font,
            .foregroundColor: UIColor(content.textColor),
            .paragraphStyle: paragraph,
        ])
        for citation in PDFReflowLayoutAnalyzer.citations(in: text) {
            guard let url = URL(string: "\(PDFReflowBlockView.citationScheme):\(citation.label)") else { continue }
            result.addAttribute(.link, value: url, range: NSRange(citation.range, in: text))
        }
        var markRanges: [(id: String, range: NSRange)] = []
        for mark in content.highlights {
            let needle = PDFReflowMarkMatcher.normalized(mark.text)
            guard let found = PDFReflowMarkMatcher.occurrences(of: needle, in: text).first else { continue }
            let range = NSRange(found, in: text)
            let color = UIColor(Color(hexString: mark.colorHex) ?? content.accent).withAlphaComponent(0.4)
            result.addAttribute(.backgroundColor, value: color, range: range)
            if mark.note?.isEmpty == false {
                result.addAttribute(.underlineStyle, value: NSUnderlineStyle.single.union(.patternDot).rawValue, range: range)
            }
            markRanges.append((mark.id, range))
        }
        return (result, markRanges)
    }

    @MainActor
    final class Coordinator: NSObject, UITextViewDelegate {
        var content: Content?
        var actions: PDFReflowMarkActions?
        var openURL: OpenURLAction?
        var markRanges: [(id: String, range: NSRange)] = []

        func textView(_ textView: UITextView, editMenuForTextIn range: NSRange, suggestedActions: [UIMenuElement]) -> UIMenu? {
            guard let actions, range.length > 0, let content else { return nil }
            let selected = (content.text as NSString).substring(with: range).trimmingCharacters(in: .whitespacesAndNewlines)
            guard !selected.isEmpty else { return nil }
            let overlapping = markRanges.filter { NSIntersectionRange($0.range, range).length > 0 }.map { $0.id }
            let clear: (UITextView?) -> Void = { $0?.selectedRange = NSRange(location: 0, length: 0) }
            var items: [UIMenuElement] = []
            if overlapping.isEmpty {
                items.append(UIAction(title: "Highlight", image: UIImage(systemName: "highlighter")) { [weak textView] _ in
                    actions.add(selected, false)
                    clear(textView)
                })
                items.append(UIAction(title: "Add Note…", image: UIImage(systemName: "note.text.badge.plus")) { [weak textView] _ in
                    actions.add(selected, true)
                    clear(textView)
                })
            } else {
                if overlapping.count == 1 {
                    items.append(UIAction(title: "Edit Note…", image: UIImage(systemName: "note.text")) { [weak textView] _ in
                        actions.editNote(overlapping[0])
                        clear(textView)
                    })
                }
                items.append(UIAction(title: "Remove Highlight", image: UIImage(systemName: "trash"), attributes: .destructive) { [weak textView] _ in
                    actions.remove(overlapping)
                    clear(textView)
                })
            }
            return UIMenu(children: [UIMenu(options: .displayInline, children: items)] + suggestedActions)
        }

        func textView(_ textView: UITextView, primaryActionFor textItem: UITextItem, defaultAction: UIAction) -> UIAction? {
            guard case .link(let url) = textItem.content, url.scheme == PDFReflowBlockView.citationScheme, let openURL else {
                return defaultAction
            }
            return UIAction { _ in openURL(url) }
        }
    }
}

struct PDFReflowRegionImage: View {
    let url: URL?
    let aspectRatio: Double

    @State private var image: UIImage?
    @State private var failed = false
    @Environment(\.hearth) private var hearth

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .interpolation(.high)
                    .aspectRatio(contentMode: .fit)
            } else if failed {
                Label("Original crop unavailable", systemImage: "exclamationmark.triangle")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            } else {
                ProgressView()
                    .tint(hearth.ember)
            }
        }
        .frame(maxWidth: .infinity)
        .aspectRatio(max(aspectRatio, 0.15), contentMode: .fit)
        .background(hearth.bgSunken, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .task(id: url) {
            guard let url else {
                failed = true
                return
            }
            let loaded = await Task.detached(priority: .utility) { UIImage(contentsOfFile: url.path) }.value
            image = loaded
            failed = loaded == nil
        }
    }
}

struct PDFReflowOriginalTarget: Equatable {
    var page: Int
    /// Normalized source frame of a block; scrolls within the page instead of to its top.
    var frame: CGRect?
    var token = UUID()
}

final class PDFReflowMarkingPDFView: PDFView {
    var onMark: ((PDFSelection, Bool) -> Void)?

    override func buildMenu(with builder: any UIMenuBuilder) {
        super.buildMenu(with: builder)
        guard let onMark, let selection = currentSelection,
              selection.string?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false else { return }
        builder.insertChild(UIMenu(options: .displayInline, children: [
            UIAction(title: "Highlight", image: UIImage(systemName: "highlighter")) { _ in onMark(selection, false) },
            UIAction(title: "Add Note…", image: UIImage(systemName: "note.text.badge.plus")) { _ in onMark(selection, true) },
        ]), atStartOfMenu: .root)
    }
}

struct PDFReflowOriginalView: UIViewRepresentable {
    let document: PDFDocument
    let target: PDFReflowOriginalTarget?
    let marks: [PDFReflowMark]
    let markFallbackColor: Color
    let onPageChange: (_ page: Int, _ byUser: Bool) -> Void
    let onInteraction: () -> Void
    var onVisibleTop: ((_ page: Int, _ normalizedY: CGFloat) -> Void)?
    var onMark: ((_ page: Int, _ text: String, _ withNote: Bool) -> Void)?

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func makeUIView(context: Context) -> PDFReflowMarkingPDFView {
        let view = PDFReflowMarkingPDFView()
        view.displayMode = .singlePageContinuous
        view.displayDirection = .vertical
        view.autoScales = true
        view.backgroundColor = .clear
        view.document = document
        context.coordinator.attach(to: view)
        return view
    }

    func updateUIView(_ view: PDFReflowMarkingPDFView, context: Context) {
        let coordinator = context.coordinator
        coordinator.onPageChange = onPageChange
        coordinator.onInteraction = onInteraction
        coordinator.onVisibleTop = onVisibleTop
        if let onMark {
            view.onMark = { [weak view] selection, withNote in
                guard let page = selection.pages.first, let document = view?.document, let text = selection.string else { return }
                let index = document.index(for: page)
                guard index != NSNotFound else { return }
                view?.clearSelection()
                onMark(index, text, withNote)
            }
        } else {
            view.onMark = nil
        }
        if coordinator.appliedMarks != marks {
            coordinator.appliedMarks = marks
            view.highlightedSelections = Self.selections(for: marks, in: document, fallback: UIColor(markFallbackColor))
        }
        guard let target, target != coordinator.appliedTarget else { return }
        coordinator.appliedTarget = target
        Task { @MainActor [weak view] in
            guard let view, let page = view.document?.page(at: target.page) else { return }
            guard let frame = target.frame else {
                if view.currentPage != page { view.go(to: page) }
                return
            }
            let rect = PDFReflowLayoutAnalyzer.pageRect(frame, bounds: page.bounds(for: .cropBox), rotation: page.rotation)
            if page.rotation.isMultiple(of: 360) {
                view.go(to: PDFDestination(page: page, at: CGPoint(x: rect.minX, y: rect.maxY)))
            } else {
                view.go(to: rect, on: page)
            }
        }
    }

    static func dismantleUIView(_ view: PDFReflowMarkingPDFView, coordinator: Coordinator) {
        coordinator.detach()
    }

    private static func selections(for marks: [PDFReflowMark], in document: PDFDocument, fallback: UIColor) -> [PDFSelection]? {
        var pageTexts: [Int: String] = [:]
        let selections = marks.compactMap { mark -> PDFSelection? in
            guard let page = document.page(at: mark.pageIndex) else { return nil }
            if pageTexts[mark.pageIndex] == nil { pageTexts[mark.pageIndex] = page.string ?? "" }
            guard let pageText = pageTexts[mark.pageIndex],
                  let range = PDFReflowMarkMatcher.range(of: mark.text, inPageText: pageText),
                  let selection = page.selection(for: range) else { return nil }
            selection.color = (Color(hexString: mark.colorHex).map { UIColor($0) } ?? fallback).withAlphaComponent(0.45)
            return selection
        }
        return selections.isEmpty ? nil : selections
    }

    @MainActor
    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var onPageChange: ((Int, Bool) -> Void)?
        var onInteraction: (() -> Void)?
        var onVisibleTop: ((Int, CGFloat) -> Void)?
        var appliedTarget: PDFReflowOriginalTarget?
        var appliedMarks: [PDFReflowMark]?
        private weak var view: PDFView?
        private var observer: NSObjectProtocol?
        private var offsetObservation: NSKeyValueObservation?
        private var pendingReport: Task<Void, Never>?
        private var lastInteraction = Date.distantPast

        private var isUserDriven: Bool { Date().timeIntervalSince(lastInteraction) < 1.5 }

        func attach(to view: PDFView) {
            self.view = view
            let gesture = UIPanGestureRecognizer(target: self, action: #selector(interacted))
            gesture.cancelsTouchesInView = false
            gesture.delegate = self
            view.addGestureRecognizer(gesture)
            let pinch = UIPinchGestureRecognizer(target: self, action: #selector(interacted))
            pinch.cancelsTouchesInView = false
            pinch.delegate = self
            view.addGestureRecognizer(pinch)
            observer = NotificationCenter.default.addObserver(forName: .PDFViewPageChanged, object: view, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.pageChanged() }
            }
            offsetObservation = Self.scrollView(in: view)?.observe(\.contentOffset, options: [.new]) { [weak self] _, _ in
                MainActor.assumeIsolated { self?.scrolled() }
            }
        }

        func detach() {
            if let observer { NotificationCenter.default.removeObserver(observer) }
            observer = nil
            offsetObservation?.invalidate()
            offsetObservation = nil
            pendingReport?.cancel()
        }

        @objc private func interacted() {
            lastInteraction = Date()
            onInteraction?()
        }

        private func pageChanged() {
            guard let view, let page = view.currentPage, let document = view.document else { return }
            let index = document.index(for: page)
            guard index != NSNotFound else { return }
            onPageChange?(index, isUserDriven)
        }

        private func scrolled() {
            guard onVisibleTop != nil, isUserDriven else { return }
            pendingReport?.cancel()
            pendingReport = Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(150))
                guard !Task.isCancelled else { return }
                self?.reportVisibleTop()
            }
        }

        private func reportVisibleTop() {
            guard let view, let document = view.document else { return }
            let probe = CGPoint(x: view.bounds.midX, y: view.bounds.minY + view.safeAreaInsets.top + 8)
            guard let page = view.page(for: probe, nearest: true) else { return }
            let index = document.index(for: page)
            guard index != NSNotFound else { return }
            let point = PDFReflowLayoutAnalyzer.normalizedPoint(
                view.convert(probe, to: page),
                bounds: page.bounds(for: .cropBox),
                rotation: page.rotation
            )
            onVisibleTop?(index, min(max(point.y, 0), 1))
        }

        private static func scrollView(in view: UIView) -> UIScrollView? {
            for subview in view.subviews {
                if let found = subview as? UIScrollView ?? Self.scrollView(in: subview) { return found }
            }
            return nil
        }

        func gestureRecognizer(
            _ gestureRecognizer: UIGestureRecognizer,
            shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
        ) -> Bool {
            true
        }
    }
}

struct PDFReflowZoomView: UIViewRepresentable {
    let image: UIImage

    func makeUIView(context: Context) -> UIScrollView {
        let scrollView = UIScrollView()
        scrollView.minimumZoomScale = 1
        scrollView.maximumZoomScale = PDFPageAdjust.maximumZoom
        scrollView.bouncesZoom = true
        scrollView.showsHorizontalScrollIndicator = false
        scrollView.showsVerticalScrollIndicator = false
        scrollView.delegate = context.coordinator
        let imageView = UIImageView(image: image)
        imageView.contentMode = .scaleAspectFit
        imageView.isAccessibilityElement = false
        imageView.translatesAutoresizingMaskIntoConstraints = false
        scrollView.addSubview(imageView)
        NSLayoutConstraint.activate([
            imageView.leadingAnchor.constraint(equalTo: scrollView.contentLayoutGuide.leadingAnchor),
            imageView.trailingAnchor.constraint(equalTo: scrollView.contentLayoutGuide.trailingAnchor),
            imageView.topAnchor.constraint(equalTo: scrollView.contentLayoutGuide.topAnchor),
            imageView.bottomAnchor.constraint(equalTo: scrollView.contentLayoutGuide.bottomAnchor),
            imageView.widthAnchor.constraint(equalTo: scrollView.frameLayoutGuide.widthAnchor),
            imageView.heightAnchor.constraint(equalTo: scrollView.frameLayoutGuide.heightAnchor),
        ])
        context.coordinator.imageView = imageView
        return scrollView
    }

    func updateUIView(_ scrollView: UIScrollView, context: Context) {
        context.coordinator.imageView?.image = image
    }

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    @MainActor
    final class Coordinator: NSObject, UIScrollViewDelegate {
        weak var imageView: UIImageView?

        func viewForZooming(in scrollView: UIScrollView) -> UIView? {
            imageView
        }
    }
}

struct PDFReflowZoomScreen: View {
    let region: PDFReflowRegion
    let pageLabel: String
    let url: URL?
    let onOpenOriginal: () -> Void

    @State private var image: UIImage?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button("Done") { dismiss() }
                    .font(.hearthUI(17, weight: .semibold))
                Spacer()
                Text("\(PDFReflowBlockView.title(for: region.kind)) · Page \(pageLabel)")
                    .font(.hearthUI(15, weight: .semibold))
                    .foregroundStyle(hearth.text)
                Spacer()
                Button("Original") {
                    dismiss()
                    onOpenOriginal()
                }
                .font(.hearthUI(17))
            }
            .foregroundStyle(hearth.ember)
            .padding(.horizontal, 16)
            .padding(.vertical, 12)

            Group {
                if let image {
                    PDFReflowZoomView(image: image)
                        .accessibilityElement()
                        .accessibilityLabel(PDFReflowBlockView.accessibilityLabel(for: region))
                        .accessibilityAddTraits(.isImage)
                } else {
                    ProgressView().tint(hearth.ember)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            if let caption = region.caption {
                Text(caption)
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textSecondary)
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .background(hearth.bg.ignoresSafeArea())
        .task(id: url) {
            guard let url else { return }
            image = await Task.detached(priority: .userInitiated) { UIImage(contentsOfFile: url.path) }.value
        }
    }
}

struct PDFReflowPinnedPanel: View {
    let region: PDFReflowRegion
    let url: URL?
    let isCompact: Bool
    @Binding var isExpanded: Bool
    @Binding var height: CGFloat
    let onZoom: () -> Void
    let onUnpin: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var dragStartHeight: CGFloat?

    var body: some View {
        if isCompact && !isExpanded {
            Button {
                withAnimation(reduceMotion ? nil : .snappy) { isExpanded = true }
            } label: {
                PDFReflowRegionImage(url: url, aspectRatio: region.aspectRatio)
                    .frame(width: 72, height: 72)
                    .overlay(alignment: .bottomTrailing) {
                        Image(systemName: "pin.fill")
                            .font(.hearthUI(11, weight: .bold))
                            .padding(4)
                            .background(hearth.ember, in: Circle())
                            .foregroundStyle(hearth.readableOnEmber)
                            .padding(4)
                    }
            }
            .buttonStyle(.plain)
            .shadow(color: .black.opacity(0.2), radius: 6, y: 2)
            .accessibilityLabel("Pinned \(PDFReflowBlockView.title(for: region.kind).lowercased())")
            .accessibilityHint("Expands the pinned panel.")
        } else {
            VStack(spacing: 8) {
                HStack {
                    Overline("Pinned \(PDFReflowBlockView.title(for: region.kind))")
                    Spacer()
                    if isCompact {
                        Button {
                            withAnimation(reduceMotion ? nil : .snappy) { isExpanded = false }
                        } label: {
                            Image(systemName: "chevron.up").frame(minWidth: 44, minHeight: 32)
                        }
                        .accessibilityLabel("Collapse pinned panel")
                    }
                    Button(action: onUnpin) {
                        Image(systemName: "pin.slash").frame(minWidth: 44, minHeight: 32)
                    }
                    .accessibilityLabel("Unpin")
                }
                .foregroundStyle(hearth.ember)

                Button(action: onZoom) {
                    PDFReflowRegionImage(url: url, aspectRatio: region.aspectRatio)
                        .frame(maxHeight: isCompact ? height : .infinity)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(PDFReflowBlockView.accessibilityLabel(for: region))
                .accessibilityHint("Opens a zoomable view of the original.")

                if let caption = region.caption {
                    Text(caption)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(isCompact ? 2 : nil)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }

                if isCompact {
                    Capsule()
                        .fill(hearth.textTertiary)
                        .frame(width: 36, height: 5)
                        .frame(maxWidth: .infinity, minHeight: 24)
                        .contentShape(Rectangle())
                        .gesture(
                            DragGesture()
                                .onChanged { value in
                                    let start = dragStartHeight ?? height
                                    dragStartHeight = start
                                    height = min(max(start + value.translation.height, 120), 520)
                                }
                                .onEnded { _ in dragStartHeight = nil }
                        )
                        .accessibilityElement()
                        .accessibilityLabel("Panel height")
                        .accessibilityValue("\(Int(height)) points")
                        .accessibilityAdjustableAction { direction in
                            switch direction {
                            case .increment: height = min(height + 40, 520)
                            case .decrement: height = max(height - 40, 120)
                            @unknown default: break
                            }
                        }
                }
            }
            .padding(12)
            .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous).strokeBorder(hearth.hairline)
            }
        }
    }
}
#endif
