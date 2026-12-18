import CoreGraphics

// Coordinates are canonical left-to-right: the turning edge is always at maxX and the binding at minX.
nonisolated struct ReaderCurlGeometry: Equatable, Sendable {
    enum Corner: Equatable, Sendable {
        case top
        case bottom
    }

    let size: CGSize
    let corner: Corner
    let tip: CGPoint

    init(size: CGSize, corner: Corner, tip proposed: CGPoint) {
        self.size = size
        self.corner = corner
        self.tip = Self.clamped(proposed, size: size, corner: corner)
    }

    static func flat(size: CGSize, corner: Corner) -> ReaderCurlGeometry {
        ReaderCurlGeometry(size: size, corner: corner, tip: cornerPoint(size: size, corner: corner))
    }

    static func turned(size: CGSize, corner: Corner) -> ReaderCurlGeometry {
        let origin = cornerPoint(size: size, corner: corner)
        return ReaderCurlGeometry(size: size, corner: corner, tip: CGPoint(x: origin.x - 2 * size.width, y: origin.y))
    }

    static func cornerPoint(size: CGSize, corner: Corner) -> CGPoint {
        CGPoint(x: size.width, y: corner == .top ? 0 : size.height)
    }

    static func corner(forTouchAt point: CGPoint, in size: CGSize) -> Corner {
        point.y < size.height / 2 ? .top : .bottom
    }

    // A shallow arc lifts even a perfectly horizontal swipe, with no tilt at either resting edge.
    static func lifted(size: CGSize, corner: Corner, progress: CGFloat, lift: CGFloat) -> ReaderCurlGeometry {
        let p = min(max(progress, 0), 1)
        let arc = 4 * p * (1 - p)
        let rise = lift * arc * arc
        let y = corner == .top ? rise : size.height - rise
        return ReaderCurlGeometry(size: size, corner: corner, tip: CGPoint(x: size.width * (1 - 2 * p), y: y))
    }

    var cornerPoint: CGPoint { Self.cornerPoint(size: size, corner: corner) }

    var progress: CGFloat {
        guard size.width > 0 else { return 0 }
        return min(max((cornerPoint.x - tip.x) / (2 * size.width), 0), 1)
    }

    var isFolded: Bool { foldDistance > 0.5 }

    var foldMidpoint: CGPoint {
        CGPoint(x: (cornerPoint.x + tip.x) / 2, y: (cornerPoint.y + tip.y) / 2)
    }

    var foldNormal: CGPoint {
        let distance = foldDistance
        guard distance > 0 else { return CGPoint(x: 1, y: 0) }
        return CGPoint(x: (cornerPoint.x - tip.x) / distance, y: (cornerPoint.y - tip.y) / distance)
    }

    // Half the corner-to-tip distance: how far the crease sits from the lifted corner.
    var foldDepth: CGFloat { foldDistance / 2 }

    var frontPolygon: [CGPoint] {
        guard isFolded else { return pageCorners }
        return clip(pageCorners, keepingCornerSide: false)
    }

    var foldedPolygon: [CGPoint] {
        guard isFolded else { return [] }
        return clip(pageCorners, keepingCornerSide: true)
    }

    var flapPolygon: [CGPoint] { foldedPolygon.map(reflected) }

    var reflection: CGAffineTransform {
        let normal = foldNormal
        let offset = 2 * (foldMidpoint.x * normal.x + foldMidpoint.y * normal.y)
        return CGAffineTransform(
            a: 1 - 2 * normal.x * normal.x,
            b: -2 * normal.x * normal.y,
            c: -2 * normal.x * normal.y,
            d: 1 - 2 * normal.y * normal.y,
            tx: offset * normal.x,
            ty: offset * normal.y
        )
    }

    private var foldDistance: CGFloat {
        hypot(cornerPoint.x - tip.x, cornerPoint.y - tip.y)
    }

    private var pageCorners: [CGPoint] {
        [.zero, CGPoint(x: size.width, y: 0), CGPoint(x: size.width, y: size.height), CGPoint(x: 0, y: size.height)]
    }

    private func signedDistance(_ point: CGPoint) -> CGFloat {
        let normal = foldNormal
        let midpoint = foldMidpoint
        return (point.x - midpoint.x) * normal.x + (point.y - midpoint.y) * normal.y
    }

    private func reflected(_ point: CGPoint) -> CGPoint {
        let distance = signedDistance(point)
        let normal = foldNormal
        return CGPoint(x: point.x - 2 * distance * normal.x, y: point.y - 2 * distance * normal.y)
    }

    private func clip(_ polygon: [CGPoint], keepingCornerSide: Bool) -> [CGPoint] {
        func keeps(_ value: CGFloat) -> Bool { keepingCornerSide ? value > 0 : value <= 0 }
        var result: [CGPoint] = []
        for index in polygon.indices {
            let current = polygon[index]
            let next = polygon[(index + 1) % polygon.count]
            let currentDistance = signedDistance(current)
            let nextDistance = signedDistance(next)
            if keeps(currentDistance) { result.append(current) }
            if keeps(currentDistance) != keeps(nextDistance) {
                let t = currentDistance / (currentDistance - nextDistance)
                result.append(CGPoint(x: current.x + (next.x - current.x) * t, y: current.y + (next.y - current.y) * t))
            }
        }
        return result.count >= 3 ? result : []
    }

    // A paper leaf cannot stretch past the binding: the tip stays within one page width of the
    // binding point on its own edge and within the page diagonal of the opposite binding point.
    private static func clamped(_ point: CGPoint, size: CGSize, corner: Corner) -> CGPoint {
        let nearY: CGFloat = corner == .top ? 0 : size.height
        let farY: CGFloat = corner == .top ? size.height : 0
        var tip = point
        tip = limit(tip, around: CGPoint(x: 0, y: nearY), radius: size.width)
        tip = limit(tip, around: CGPoint(x: 0, y: farY), radius: hypot(size.width, size.height))
        return tip
    }

    private static func limit(_ point: CGPoint, around center: CGPoint, radius: CGFloat) -> CGPoint {
        let dx = point.x - center.x
        let dy = point.y - center.y
        let distance = hypot(dx, dy)
        guard distance > radius, distance > 0 else { return point }
        return CGPoint(x: center.x + dx * radius / distance, y: center.y + dy * radius / distance)
    }
}

// Places a leaf in a view: a single page turns about the view's binding edge, a spread's leaf about its spine.
// Canonical x runs from the binding edge; right-to-left books mirror it in display coordinates.
nonisolated struct ReaderCurlLeafLayout: Equatable, Sendable {
    let size: CGSize
    let spine: CGFloat
    let isRightToLeft: Bool
    let startsTurned: Bool
    let tuning: ReaderCurlTuning

    init(size: CGSize, spine: CGFloat = 0, isRightToLeft: Bool, forward: Bool = true, tuning: ReaderCurlTuning = .standard) {
        self.size = size
        self.tuning = tuning
        self.spine = min(max(spine, 0), max(size.width - 1, 0))
        // On a single page, peel from the edge the reader grabbed. Spreads have a fixed binding.
        startsTurned = self.spine > 0 && !forward
        self.isRightToLeft = self.spine == 0 && !forward ? !isRightToLeft : isRightToLeft
    }

    var isSpread: Bool { spine > 0 }

    var leafSize: CGSize { CGSize(width: size.width - spine, height: size.height) }

    static func isTurnDirection(_ translation: CGPoint) -> Bool {
        abs(translation.x) * 1.5 > abs(translation.y)
    }

    var naturalLift: CGFloat { min(leafSize.width * 0.1, leafSize.height * 0.11) * tuning.liftScale }

    // Progress made toward the turned-to page, from the leaf's own starting side.
    func travel(of geometry: ReaderCurlGeometry) -> CGFloat {
        startsTurned ? 1 - geometry.progress : geometry.progress
    }

    func initialGeometry(corner: ReaderCurlGeometry.Corner) -> ReaderCurlGeometry {
        startsTurned ? .turned(size: leafSize, corner: corner) : .flat(size: leafSize, corner: corner)
    }

    func progressRate(for velocityX: CGFloat) -> CGFloat {
        (isRightToLeft ? velocityX : -velocityX) / max(size.width, 1)
    }

    func tracking(translation: CGPoint, corner: ReaderCurlGeometry.Corner) -> ReaderCurlGeometry {
        let progress = (startsTurned ? 1 : 0) + progressRate(for: translation.x) * tuning.trackingScale
        let inward = corner == .top ? translation.y : -translation.y
        let lift = min(max(naturalLift * 1.5 + inward * 0.45, naturalLift), naturalLift * 2)
        return .lifted(size: leafSize, corner: corner, progress: progress, lift: lift)
    }

    var leafToDisplay: CGAffineTransform {
        isRightToLeft
            ? CGAffineTransform(a: -1, b: 0, c: 0, d: 1, tx: size.width - spine, ty: 0)
            : CGAffineTransform(translationX: spine, y: 0)
    }

    func display(_ leafPoint: CGPoint) -> CGPoint { leafPoint.applying(leafToDisplay) }

    func leafPoint(fromDisplay point: CGPoint) -> CGPoint { point.applying(leafToDisplay.inverted()) }

    // The facing page that stays put while the leaf turns over it.
    var stationaryRect: CGRect {
        CGRect(x: isRightToLeft ? size.width - spine : 0, y: 0, width: spine, height: size.height)
    }

    var leafRect: CGRect {
        CGRect(x: isRightToLeft ? 0 : spine, y: 0, width: size.width - spine, height: size.height)
    }

    // Maps the later spread, drawn where it rests, onto the flap so its facing page reads correctly once turned.
    func backTransform(for geometry: ReaderCurlGeometry) -> CGAffineTransform {
        leafToDisplay.inverted()
            .concatenating(isSpread ? CGAffineTransform(scaleX: -1, y: 1) : .identity)
            .concatenating(geometry.reflection)
            .concatenating(leafToDisplay)
    }
}

nonisolated struct ReaderCurlMotion {
    let start: ReaderCurlGeometry
    let end: ReaderCurlGeometry
    let duration: Double
    private let initialSlope: CGFloat
    private let lift: CGFloat

    // `pace` below 1 shortens the landing, for back-to-back turns and constrained devices.
    init(layout: ReaderCurlLeafLayout, from start: ReaderCurlGeometry, committing: Bool, velocityX: CGFloat, pace: CGFloat = 1) {
        self.start = start
        lift = layout.naturalLift
        end = committing != layout.startsTurned
            ? .turned(size: start.size, corner: start.corner)
            : .flat(size: start.size, corner: start.corner)
        let delta = end.progress - start.progress
        let speed = max(0, layout.progressRate(for: velocityX) * (delta > 0 ? 1 : -1))
        let distance = abs(delta)
        let scale = layout.tuning.durationScale * min(max(pace, 0.1), 1)
        let base = (committing ? 0.34 : 0.25) * sqrt(distance) * scale
        duration = distance == 0 ? 0 : max(0.09 * min(scale, 1), min(base, 1.8 * distance / max(speed, 0.01)))
        initialSlope = min(2.5, speed * duration / max(distance, 0.001))
    }

    func geometry(at fraction: CGFloat) -> ReaderCurlGeometry {
        if fraction <= 0 { return start }
        if fraction >= 1 { return end }
        // Cubic Hermite interpolation carries the release speed into a stationary landing.
        let t = fraction
        let blend = t * t * (3 - 2 * t) + initialSlope * t * (1 - t) * (1 - t)
        let progress = start.progress + (end.progress - start.progress) * blend
        let arc = 4 * start.progress * (1 - start.progress)
        let initialLift = arc > 0.001 ? abs(start.cornerPoint.y - start.tip.y) / (arc * arc) : lift
        return .lifted(size: start.size, corner: start.corner, progress: progress, lift: initialLift + (lift - initialLift) * blend)
    }
}

nonisolated enum ReaderCurlReleasePolicy {
    static let travelThreshold: CGFloat = 0.2
    static let completingVelocity: CGFloat = 450
    static let cancellingVelocity: CGFloat = 250

    // `travel` is progress made toward the turned-to page; `velocity` is points per second in that direction.
    static func completes(travel: CGFloat, velocity: CGFloat) -> Bool {
        if velocity >= completingVelocity { return true }
        if velocity <= -cancellingVelocity { return false }
        return travel >= travelThreshold
    }
}
