#if os(iOS)
import SwiftUI
import UIKit

nonisolated struct ComicInspectOptions: Equatable, Sendable {
    var holdToInspect = true
    var showsOverviewMap = true
    var isLensPinned = false
    var actualPixels = false
}

nonisolated enum ComicOverviewCorner: Int, CaseIterable, Sendable {
    case topLeading, topTrailing, bottomTrailing, bottomLeading

    var next: ComicOverviewCorner {
        ComicOverviewCorner(rawValue: (rawValue + 1) % Self.allCases.count) ?? .topLeading
    }
}

nonisolated enum ComicInspectGeometry {
    static let lensSize = CGSize(width: 208, height: 124)
    static let lensFingerGap: CGFloat = 40
    static let mapExtent: CGFloat = 116
    static let edgeMargin: CGFloat = 12

    // Relative to the fitted page: the zoom at which one image pixel covers one display pixel.
    static func actualPixelsScale(imagePixels: CGSize, fittedSize: CGSize, displayScale: CGFloat) -> CGFloat {
        guard imagePixels.width > 0, fittedSize.width > 0, displayScale > 0 else { return 1 }
        return imagePixels.width / (fittedSize.width * displayScale)
    }

    // The lens shows native pixels, or doubles the page when the scan is too coarse for that to help.
    static func lensMagnification(actualPixelsScale: CGFloat, zoomScale: CGFloat) -> CGFloat {
        max(actualPixelsScale, zoomScale * 2)
    }

    // The lens sits above the finger and drops below it when the top edge leaves no room.
    static func lensCenter(forTouch touch: CGPoint, in bounds: CGRect, lensSize: CGSize = lensSize) -> CGPoint {
        let halfHeight = lensSize.height / 2
        let above = touch.y - lensFingerGap - halfHeight
        let y = above - halfHeight >= bounds.minY + edgeMargin ? above : touch.y + lensFingerGap + halfHeight
        return clampedLensCenter(CGPoint(x: touch.x, y: y), in: bounds, lensSize: lensSize)
    }

    static func clampedLensCenter(_ center: CGPoint, in bounds: CGRect, lensSize: CGSize = lensSize) -> CGPoint {
        CGPoint(
            x: clamp(
                center.x, low: bounds.minX + edgeMargin + lensSize.width / 2,
                high: bounds.maxX - edgeMargin - lensSize.width / 2),
            y: clamp(
                center.y, low: bounds.minY + edgeMargin + lensSize.height / 2,
                high: bounds.maxY - edgeMargin - lensSize.height / 2)
        )
    }

    // Places magnified content so the focused page point lands on the lens centre.
    static func stageOrigin(focus: CGPoint, magnification: CGFloat, lensSize: CGSize = lensSize) -> CGPoint {
        CGPoint(x: lensSize.width / 2 - focus.x * magnification, y: lensSize.height / 2 - focus.y * magnification)
    }

    static func visibleUnitRect(visible: CGRect, content: CGSize) -> CGRect {
        guard content.width > 0, content.height > 0 else { return CGRect(x: 0, y: 0, width: 1, height: 1) }
        let clipped = visible.intersection(CGRect(origin: .zero, size: content))
        guard !clipped.isNull else { return .zero }
        return CGRect(
            x: clipped.minX / content.width, y: clipped.minY / content.height,
            width: clipped.width / content.width, height: clipped.height / content.height)
    }

    // `point` and `contentSize` are unzoomed page coordinates; insets let the page rest centred, as UIKit allows.
    static func contentOffset(
        centering point: CGPoint,
        zoomScale: CGFloat,
        viewport: CGSize,
        contentSize: CGSize,
        leading: CGPoint = .zero,
        trailing: CGPoint = .zero
    ) -> CGPoint {
        CGPoint(
            x: clamp(
                point.x * zoomScale - viewport.width / 2,
                low: -leading.x, high: contentSize.width * zoomScale + trailing.x - viewport.width),
            y: clamp(
                point.y * zoomScale - viewport.height / 2,
                low: -leading.y, high: contentSize.height * zoomScale + trailing.y - viewport.height)
        )
    }

    static func mapSize(content: CGSize, extent: CGFloat = mapExtent) -> CGSize {
        let longest = max(content.width, content.height)
        guard longest > 0 else { return .zero }
        return CGSize(width: content.width / longest * extent, height: content.height / longest * extent)
    }

    static func mapOrigin(corner: ComicOverviewCorner, mapSize: CGSize, in bounds: CGRect) -> CGPoint {
        let left = bounds.minX + edgeMargin
        let right = bounds.maxX - edgeMargin - mapSize.width
        let top = bounds.minY + edgeMargin
        let bottom = bounds.maxY - edgeMargin - mapSize.height
        switch corner {
        case .topLeading: return CGPoint(x: left, y: top)
        case .topTrailing: return CGPoint(x: right, y: top)
        case .bottomTrailing: return CGPoint(x: right, y: bottom)
        case .bottomLeading: return CGPoint(x: left, y: bottom)
        }
    }

    static func corner(nearest point: CGPoint, in bounds: CGRect) -> ComicOverviewCorner {
        switch (point.x < bounds.midX, point.y < bounds.midY) {
        case (true, true): .topLeading
        case (false, true): .topTrailing
        case (false, false): .bottomTrailing
        case (true, false): .bottomLeading
        }
    }

    private static func clamp(_ value: CGFloat, low: CGFloat, high: CGFloat) -> CGFloat {
        min(max(value, low), max(high, low))
    }
}

// Shared by the pages of one reader so the map and pinned lens stay put across page turns.
final class ComicInspectPlacement {
    var mapCorner = ComicOverviewCorner.bottomTrailing
    var pinnedLens = CGPoint(x: 0.5, y: 0.4)
}

private struct ComicInspectSource {
    let image: UIImage
    let frame: CGRect
}

// Magnifies with image views that share the page's decoded `UIImage`, so nothing is decoded twice.
private final class ComicInspectStage: UIView {
    private var pages: [UIImageView] = []

    func show(_ sources: [ComicInspectSource], scale: CGFloat) {
        while pages.count < sources.count {
            let page = UIImageView()
            page.contentMode = .scaleAspectFit
            addSubview(page)
            pages.append(page)
        }
        for (index, page) in pages.enumerated() {
            guard index < sources.count else {
                page.image = nil
                page.isHidden = true
                continue
            }
            let source = sources[index]
            if page.image !== source.image { page.image = source.image }
            page.isHidden = false
            page.frame = CGRect(
                x: source.frame.minX * scale, y: source.frame.minY * scale,
                width: source.frame.width * scale, height: source.frame.height * scale)
        }
    }

    func clear() {
        for page in pages {
            page.image = nil
            page.isHidden = true
        }
    }
}

private final class ComicLensView: UIView {
    private let stage = ComicInspectStage()

    init() {
        super.init(frame: CGRect(origin: .zero, size: ComicInspectGeometry.lensSize))
        let palette = Hearth.palette(for: .dark)
        clipsToBounds = true
        layer.cornerRadius = 22
        layer.cornerCurve = .continuous
        layer.borderWidth = 2
        layer.borderColor = UIColor(palette.outline).cgColor
        addSubview(stage)
        isAccessibilityElement = true
        accessibilityLabel = "Magnifier"
        accessibilityHint = "Drag to inspect another part of the page."
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    func show(
        _ sources: [ComicInspectSource],
        contentSize: CGSize,
        focus: CGPoint,
        magnification: CGFloat,
        displayScale: CGFloat
    ) {
        stage.show(sources, scale: magnification)
        let origin = ComicInspectGeometry.stageOrigin(focus: focus, magnification: magnification)
        let pixel = max(displayScale, 1)
        stage.frame = CGRect(
            x: (origin.x * pixel).rounded() / pixel, y: (origin.y * pixel).rounded() / pixel,
            width: contentSize.width * magnification, height: contentSize.height * magnification)
    }

    func clear() { stage.clear() }
}

private final class ComicOverviewMapView: UIView {
    static let gripHeight: CGFloat = 18
    private static let padding: CGFloat = 4

    private let stage = ComicInspectStage()
    private let viewport = UIView()
    private let grip = UIView()

    init() {
        super.init(frame: .zero)
        let palette = Hearth.palette(for: .dark)
        backgroundColor = UIColor(palette.bgElevated)
        layer.cornerRadius = 10
        layer.cornerCurve = .continuous
        layer.borderWidth = 1
        layer.borderColor = UIColor(palette.hairline).cgColor
        clipsToBounds = true
        grip.backgroundColor = UIColor(palette.textSecondary)
        grip.layer.cornerRadius = 2
        addSubview(grip)
        stage.clipsToBounds = true
        addSubview(stage)
        viewport.layer.borderWidth = 2
        viewport.layer.borderColor = UIColor(Hearth.accent).cgColor
        viewport.backgroundColor = UIColor(Hearth.accent).withAlphaComponent(0.18)
        viewport.isUserInteractionEnabled = false
        addSubview(viewport)
        isAccessibilityElement = true
        accessibilityLabel = "Page overview"
        accessibilityHint = "Drag inside to move around the page. Drag the handle to move the overview."
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    var thumbnailFrame: CGRect { stage.frame }

    func isGrip(_ point: CGPoint) -> Bool { point.y < Self.gripHeight }

    func show(_ sources: [ComicInspectSource], contentSize: CGSize, visible: CGRect) {
        let thumbnail = ComicInspectGeometry.mapSize(content: contentSize)
        guard thumbnail.width > 0, contentSize.width > 0 else { return }
        bounds.size = CGSize(
            width: thumbnail.width + Self.padding * 2,
            height: thumbnail.height + Self.padding + Self.gripHeight)
        grip.frame = CGRect(x: bounds.midX - 14, y: (Self.gripHeight - 4) / 2, width: 28, height: 4)
        stage.frame = CGRect(origin: CGPoint(x: Self.padding, y: Self.gripHeight), size: thumbnail)
        stage.show(sources, scale: thumbnail.width / contentSize.width)
        viewport.frame = CGRect(
            x: stage.frame.minX + visible.minX * thumbnail.width,
            y: stage.frame.minY + visible.minY * thumbnail.height,
            width: visible.width * thumbnail.width, height: visible.height * thumbnail.height)
        accessibilityValue = "\(Int((visible.width * visible.height * 100).rounded())) percent of the page in view"
    }

    func clear() { stage.clear() }
}

// One page's magnifier, overview map and pixel-exact zoom. The host forwards its scroll view callbacks.
final class ComicInspectController: NSObject, UIGestureRecognizerDelegate {
    var onActualPixelsEnded: (() -> Void)?

    private weak var scrollView: UIScrollView?
    private weak var zoomView: UIView?
    private weak var overlayHost: UIView?
    private let imageViews: [UIImageView]
    private let placement: ComicInspectPlacement

    private var options = ComicInspectOptions()
    private var baseMaximumZoom: CGFloat = 4
    private var holdAllowed = true
    private var holdsActualPixels = false
    private var isHolding = false
    private var isMovingMap = false
    private var mapGrabOffset = CGPoint.zero
    private var lockedPans: [UIGestureRecognizer] = []

    private let lens = ComicLensView()
    private let map = ComicOverviewMapView()
    private let hold = UILongPressGestureRecognizer()
    private let lensDrag = UILongPressGestureRecognizer()
    private let mapDrag = UILongPressGestureRecognizer()

    init(
        scrollView: UIScrollView,
        zoomView: UIView,
        overlayHost: UIView,
        imageViews: [UIImageView],
        placement: ComicInspectPlacement
    ) {
        self.scrollView = scrollView
        self.zoomView = zoomView
        self.overlayHost = overlayHost
        self.imageViews = imageViews
        self.placement = placement
        super.init()

        hold.addTarget(self, action: #selector(handleHold(_:)))
        hold.minimumPressDuration = 0.3
        hold.delegate = self
        scrollView.addGestureRecognizer(hold)

        // A zero-length press claims the touch before any enclosing scroll view starts panning.
        lensDrag.addTarget(self, action: #selector(handleLensDrag(_:)))
        lensDrag.minimumPressDuration = 0
        lens.addGestureRecognizer(lensDrag)
        lens.accessibilityCustomActions = [
            UIAccessibilityCustomAction(name: "Move up") { [weak self] _ in self?.nudgeLens(dx: 0, dy: -1) ?? false },
            UIAccessibilityCustomAction(name: "Move down") { [weak self] _ in self?.nudgeLens(dx: 0, dy: 1) ?? false },
            UIAccessibilityCustomAction(name: "Move left") { [weak self] _ in self?.nudgeLens(dx: -1, dy: 0) ?? false },
            UIAccessibilityCustomAction(name: "Move right") { [weak self] _ in self?.nudgeLens(dx: 1, dy: 0) ?? false },
        ]

        mapDrag.addTarget(self, action: #selector(handleMapDrag(_:)))
        mapDrag.minimumPressDuration = 0
        map.addGestureRecognizer(mapDrag)
        map.accessibilityCustomActions = [
            UIAccessibilityCustomAction(name: "Move overview to the next corner") { [weak self] _ in
                guard let self else { return false }
                self.placement.mapCorner = self.placement.mapCorner.next
                self.refreshMap()
                return true
            }
        ]

        lens.isHidden = true
        map.isHidden = true
        overlayHost.addSubview(map)
        overlayHost.addSubview(lens)
    }

    func apply(_ options: ComicInspectOptions, maximumZoom: CGFloat, holdAllowed: Bool) {
        let previous = self.options
        self.options = options
        self.holdAllowed = holdAllowed
        baseMaximumZoom = maximumZoom
        if options.actualPixels != previous.actualPixels {
            if options.actualPixels {
                enterActualPixels(animated: true)
            } else {
                leaveActualPixels(resettingZoom: true)
            }
        }
        refresh()
    }

    // The host fits the page at zoom 1 on every layout, so the pixel-exact zoom is restored afterwards.
    func contentDidLayout() {
        if options.actualPixels { enterActualPixels(animated: false) }
        refresh()
    }

    func viewportDidChange() {
        refresh()
    }

    // A pinch or double tap away from the exact scale hands the zoom back to the reader.
    func zoomDidSettle() {
        guard holdsActualPixels, let scrollView, let scale = actualPixelsScale() else { return }
        guard abs(scrollView.zoomScale - scale) > max(0.01, scale * 0.01) else { return }
        leaveActualPixels(resettingZoom: false)
        onActualPixelsEnded?()
    }

    func releaseTransientContent() {
        endHold()
        lens.clear()
        map.clear()
        lens.isHidden = true
        map.isHidden = true
    }

    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard gestureRecognizer === hold else { return true }
        return options.holdToInspect && holdAllowed && !options.isLensPinned
            && gestureRecognizer.numberOfTouches == 1 && !sources().isEmpty
    }

    private func sources() -> [ComicInspectSource] {
        guard let zoomView else { return [] }
        return imageViews.compactMap { view in
            guard !view.isHidden, let image = view.image else { return nil }
            return ComicInspectSource(image: image, frame: view.convert(view.bounds, to: zoomView))
        }
    }

    private func refresh() {
        refreshMap()
        if isHolding { return }
        if options.isLensPinned, let overlayHost, !sources().isEmpty {
            let bounds = overlayHost.bounds
            let center = ComicInspectGeometry.clampedLensCenter(
                CGPoint(
                    x: bounds.minX + placement.pinnedLens.x * bounds.width,
                    y: bounds.minY + placement.pinnedLens.y * bounds.height),
                in: bounds)
            showLens(focusingHostPoint: center, center: center)
            lens.isUserInteractionEnabled = true
        } else {
            lens.isHidden = true
        }
    }

    private func showLens(focusingHostPoint point: CGPoint, center: CGPoint) {
        guard let overlayHost, let zoomView, let scrollView else { return }
        let sources = sources()
        guard !sources.isEmpty else {
            lens.isHidden = true
            return
        }
        let focus = overlayHost.convert(point, to: zoomView)
        let source = sources.first { $0.frame.contains(focus) } ?? sources[0]
        let displayScale = overlayHost.traitCollection.displayScale
        let exact = ComicInspectGeometry.actualPixelsScale(
            imagePixels: Self.pixelSize(of: source.image), fittedSize: source.frame.size, displayScale: displayScale)
        lens.backgroundColor = scrollView.backgroundColor
        lens.show(
            sources, contentSize: zoomView.bounds.size, focus: focus,
            magnification: ComicInspectGeometry.lensMagnification(
                actualPixelsScale: exact, zoomScale: scrollView.zoomScale),
            displayScale: displayScale)
        lens.center = center
        lens.isHidden = false
    }

    @objc private func handleHold(_ gesture: UILongPressGestureRecognizer) {
        guard let overlayHost else { return }
        switch gesture.state {
        case .began:
            isHolding = true
            lockScrolling()
            lens.isUserInteractionEnabled = false
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            fallthrough
        case .changed:
            let touch = gesture.location(in: overlayHost)
            showLens(
                focusingHostPoint: touch,
                center: ComicInspectGeometry.lensCenter(forTouch: touch, in: overlayHost.bounds))
        case .ended, .cancelled, .failed:
            endHold()
            refresh()
        default:
            break
        }
    }

    private func endHold() {
        guard isHolding else { return }
        isHolding = false
        unlockScrolling()
    }

    @objc private func handleLensDrag(_ gesture: UILongPressGestureRecognizer) {
        guard let overlayHost else { return }
        switch gesture.state {
        case .began:
            lockScrolling()
        case .changed:
            pinLens(at: gesture.location(in: overlayHost))
        case .ended, .cancelled, .failed:
            unlockScrolling()
        default:
            break
        }
    }

    private func pinLens(at point: CGPoint) {
        guard let overlayHost, overlayHost.bounds.width > 0, overlayHost.bounds.height > 0 else { return }
        let bounds = overlayHost.bounds
        let center = ComicInspectGeometry.clampedLensCenter(point, in: bounds)
        placement.pinnedLens = CGPoint(
            x: (center.x - bounds.minX) / bounds.width, y: (center.y - bounds.minY) / bounds.height)
        showLens(focusingHostPoint: center, center: center)
    }

    private func nudgeLens(dx: CGFloat, dy: CGFloat) -> Bool {
        guard options.isLensPinned else { return false }
        let size = ComicInspectGeometry.lensSize
        pinLens(at: CGPoint(x: lens.center.x + dx * size.width / 2, y: lens.center.y + dy * size.height / 2))
        return true
    }

    private func refreshMap() {
        guard options.showsOverviewMap, let scrollView, let zoomView, let overlayHost else {
            map.isHidden = true
            return
        }
        let sources = sources()
        let content = zoomView.bounds.size
        let visible = ComicInspectGeometry.visibleUnitRect(
            visible: scrollView.convert(scrollView.bounds, to: zoomView), content: content)
        guard !sources.isEmpty, visible.width < 0.99 || visible.height < 0.99 else {
            map.isHidden = true
            return
        }
        map.show(sources, contentSize: content, visible: visible)
        if !isMovingMap {
            map.frame.origin = ComicInspectGeometry.mapOrigin(
                corner: placement.mapCorner, mapSize: map.bounds.size,
                in: overlayHost.bounds.inset(by: overlayHost.safeAreaInsets))
        }
        map.isHidden = false
    }

    @objc private func handleMapDrag(_ gesture: UILongPressGestureRecognizer) {
        guard let overlayHost else { return }
        let inMap = gesture.location(in: map)
        let inHost = gesture.location(in: overlayHost)
        switch gesture.state {
        case .began:
            lockScrolling()
            isMovingMap = map.isGrip(inMap)
            mapGrabOffset = CGPoint(x: inHost.x - map.frame.minX, y: inHost.y - map.frame.minY)
            if !isMovingMap { panPage(toMapPoint: inMap) }
        case .changed:
            if isMovingMap {
                map.frame.origin = CGPoint(x: inHost.x - mapGrabOffset.x, y: inHost.y - mapGrabOffset.y)
            } else {
                panPage(toMapPoint: inMap)
            }
        case .ended, .cancelled, .failed:
            unlockScrolling()
            guard isMovingMap else { return }
            isMovingMap = false
            let region = overlayHost.bounds.inset(by: overlayHost.safeAreaInsets)
            placement.mapCorner = ComicInspectGeometry.corner(nearest: map.center, in: region)
            let origin = ComicInspectGeometry.mapOrigin(
                corner: placement.mapCorner, mapSize: map.bounds.size, in: region)
            if UIAccessibility.isReduceMotionEnabled {
                map.frame.origin = origin
            } else {
                UIView.animate(withDuration: 0.2) { self.map.frame.origin = origin }
            }
        default:
            break
        }
    }

    private func panPage(toMapPoint point: CGPoint) {
        guard let scrollView, let zoomView else { return }
        let thumbnail = map.thumbnailFrame
        guard thumbnail.width > 0, thumbnail.height > 0 else { return }
        let content = zoomView.bounds.size
        let target = CGPoint(
            x: (point.x - thumbnail.minX) / thumbnail.width * content.width,
            y: (point.y - thumbnail.minY) / thumbnail.height * content.height)
        let inset = scrollView.contentInset
        scrollView.contentOffset = ComicInspectGeometry.contentOffset(
            centering: target, zoomScale: scrollView.zoomScale, viewport: scrollView.bounds.size,
            contentSize: content,
            leading: CGPoint(x: inset.left, y: inset.top), trailing: CGPoint(x: inset.right, y: inset.bottom))
    }

    private func actualPixelsScale() -> CGFloat? {
        guard let overlayHost, let source = sources().first else { return nil }
        return ComicInspectGeometry.actualPixelsScale(
            imagePixels: Self.pixelSize(of: source.image), fittedSize: source.frame.size,
            displayScale: overlayHost.traitCollection.displayScale)
    }

    private func enterActualPixels(animated: Bool) {
        guard let scrollView, let zoomView, let scale = actualPixelsScale() else { return }
        holdsActualPixels = true
        scrollView.minimumZoomScale = min(1, scale)
        scrollView.maximumZoomScale = max(baseMaximumZoom, scale)
        // Nearest sampling keeps lettering crisp where a page pixel lands between display pixels.
        for view in imageViews { view.layer.magnificationFilter = .nearest }
        let center = scrollView.convert(CGPoint(x: scrollView.bounds.midX, y: scrollView.bounds.midY), to: zoomView)
        let size = CGSize(width: scrollView.bounds.width / scale, height: scrollView.bounds.height / scale)
        scrollView.zoom(
            to: CGRect(x: center.x - size.width / 2, y: center.y - size.height / 2, width: size.width, height: size.height),
            animated: animated && !UIAccessibility.isReduceMotionEnabled)
    }

    private func leaveActualPixels(resettingZoom: Bool) {
        guard holdsActualPixels, let scrollView else { return }
        holdsActualPixels = false
        for view in imageViews { view.layer.magnificationFilter = .linear }
        scrollView.minimumZoomScale = 1
        scrollView.maximumZoomScale = max(baseMaximumZoom, 1)
        if resettingZoom || scrollView.zoomScale < 1 || scrollView.zoomScale > scrollView.maximumZoomScale {
            scrollView.setZoomScale(1, animated: !UIAccessibility.isReduceMotionEnabled)
        }
    }

    // Inspecting must not turn the page or pan it, so every enclosing scroll view gives up the touch.
    private func lockScrolling() {
        guard lockedPans.isEmpty, let scrollView else { return }
        let scrollViews = sequence(first: scrollView as UIView, next: \.superview).compactMap { $0 as? UIScrollView }
        for candidate in scrollViews where candidate.panGestureRecognizer.isEnabled {
            candidate.panGestureRecognizer.isEnabled = false
            lockedPans.append(candidate.panGestureRecognizer)
        }
    }

    private func unlockScrolling() {
        for pan in lockedPans { pan.isEnabled = true }
        lockedPans.removeAll()
    }

    private static func pixelSize(of image: UIImage) -> CGSize {
        CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
    }
}
#endif
