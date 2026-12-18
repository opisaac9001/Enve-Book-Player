#if os(iOS)
import QuartzCore
import UIKit

// Slots take full-size views of whole spreads: front and stationary show the earlier spread, back and turning
// the later one. An empty slot lets the live reader beneath show through.
@MainActor
final class ReaderCurlView: UIView {
    let layout: ReaderCurlLeafLayout

    private let underStationary = UIView()
    private let underTurning = UIView()
    private let frontContainer = UIView()
    private let frontMask = CAShapeLayer()
    private let underShadow = CAGradientLayer()
    private let underShadowMask = CAShapeLayer()
    private let flap = CAShapeLayer()
    private let backClip = UIView()
    private let backMask = CAShapeLayer()
    private let backContainer = UIView()
    private let flapShade = CAGradientLayer()
    private let reverseTexture = CALayer()
    private let stackShade = CAGradientLayer()
    private let fingerShade = CAGradientLayer()
    private let paper: UIColor
    private let shading: CGFloat
    private let quality: ReaderCurlQuality
    private let showsFinger: Bool
    private let detent: UIImpactFeedbackGenerator?
    private var pastThreshold = false
    private var settleLink: CADisplayLink?
    private var activeSettle: Settle?
    private var frames = 0
    private var droppedFrames = 0
    private var lastFrame: CFTimeInterval?

    private struct Settle {
        let motion: ReaderCurlMotion
        let committing: Bool
        let start: CFTimeInterval
        let completion: () -> Void
    }

    private(set) var geometry: ReaderCurlGeometry
    var onResize: (() -> Void)?

    var isSettling: Bool { activeSettle != nil }

    init(
        frame: CGRect, layout: ReaderCurlLeafLayout, paper: UIColor,
        geometry: ReaderCurlGeometry, paperRect: CGRect? = nil
    ) {
        self.layout = layout
        self.geometry = geometry
        self.paper = paper
        let highContrast = UIAccessibility.isDarkerSystemColorsEnabled
        let darkPaper = Self.luminance(of: paper) < 0.4
        shading = highContrast ? 0 : 1
        quality = ReaderCurlQualityMonitor.shared.level
        showsFinger = layout.tuning.fingerShadow && quality.drawsShadows && !highContrast
        detent = layout.tuning.haptics ? UIImpactFeedbackGenerator(style: .light) : nil
        super.init(frame: frame)
        detent?.prepare()
        isUserInteractionEnabled = false
        accessibilityElementsHidden = true
        clipsToBounds = true
        if let paperRect { layer.mask = Self.rectMask(paperRect, in: bounds) }
        autoresizingMask = [.flexibleWidth, .flexibleHeight]

        if layout.isSpread {
            underStationary.frame = layout.stationaryRect
            underStationary.bounds = layout.stationaryRect
            underStationary.clipsToBounds = true
            addSubview(underStationary)
        }
        underTurning.frame = layout.leafRect
        underTurning.bounds = layout.leafRect
        underTurning.clipsToBounds = true
        addSubview(underTurning)

        let outerEdge = layout.display(CGPoint(x: layout.leafSize.width, y: 0)).x / max(bounds.width, 1)
        let inward: CGFloat = layout.isRightToLeft ? 0.025 : -0.025
        stackShade.colors = [UIColor.black.withAlphaComponent(0.18 * shading).cgColor, UIColor.clear.cgColor]
        stackShade.startPoint = CGPoint(x: outerEdge, y: 0.5)
        stackShade.endPoint = CGPoint(x: outerEdge + inward, y: 0.5)
        stackShade.frame = bounds
        layer.addSublayer(stackShade)

        underShadow.colors = [UIColor.black.withAlphaComponent(0.35 * shading).cgColor, UIColor.clear.cgColor]
        underShadow.frame = bounds
        underShadowMask.frame = bounds
        underShadow.mask = underShadowMask
        layer.addSublayer(underShadow)

        frontContainer.backgroundColor = paper
        frontContainer.frame = bounds
        frontMask.frame = bounds
        frontContainer.layer.mask = frontMask
        addSubview(frontContainer)

        flap.frame = bounds
        flap.fillColor = paper.cgColor
        flap.shadowColor = UIColor.black.cgColor
        flap.shadowRadius = 9
        flap.shadowOffset = .zero
        if highContrast {
            flap.strokeColor = UIColor.label.cgColor
            flap.lineWidth = 1
        }
        layer.addSublayer(flap)

        backClip.frame = bounds
        backMask.frame = bounds
        backClip.layer.mask = backMask
        backContainer.layer.anchorPoint = .zero
        backContainer.frame = bounds
        backClip.addSubview(backContainer)
        addSubview(backClip)

        if layout.tuning.reverseTexture, quality.drawsTexture, !highContrast {
            reverseTexture.frame = bounds
            reverseTexture.backgroundColor = ReaderCurlPaperTexture.pattern(darkPaper: darkPaper).cgColor
            reverseTexture.opacity = layout.isSpread ? 0.35 : 1
            backClip.layer.addSublayer(reverseTexture)
        }

        flapShade.colors = [
            UIColor.black.withAlphaComponent(0.26).cgColor,
            UIColor.white.withAlphaComponent(darkPaper ? 0.19 : 0.42).cgColor,
            UIColor.white.withAlphaComponent(darkPaper ? 0.08 : 0.06).cgColor,
            UIColor.black.withAlphaComponent(darkPaper ? 0.12 : 0.09).cgColor,
            UIColor.white.withAlphaComponent(darkPaper ? 0.035 : 0).cgColor,
        ]
        flapShade.locations = [0, 0.08, 0.27, 0.64, 1]
        flapShade.isHidden = highContrast || !quality.drawsRollShade
        flapShade.frame = bounds
        backClip.layer.addSublayer(flapShade)

        fingerShade.type = .radial
        fingerShade.colors = [UIColor.black.withAlphaComponent(0.2).cgColor, UIColor.clear.cgColor]
        fingerShade.startPoint = CGPoint(x: 0.5, y: 0.5)
        fingerShade.endPoint = CGPoint(x: 1, y: 1)
        fingerShade.bounds = CGRect(x: 0, y: 0, width: 64, height: 64)
        fingerShade.opacity = 0
        fingerShade.isHidden = !showsFinger
        layer.addSublayer(fingerShade)

        apply(geometry)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.size != layout.size { onResize?() }
    }

    func setSource(_ source: UIView?, copy: () -> UIView?) {
        if layout.startsTurned {
            install(source, in: underTurning)
            setBack(copy())
        } else {
            install(source, in: frontContainer)
            if layout.isSpread {
                install(copy(), in: underStationary)
            } else if shading > 0 {
                setBack(copy())
            }
        }
    }

    func setDestination(_ snapshot: () -> UIView?) {
        if layout.startsTurned {
            install(snapshot(), in: frontContainer)
            install(snapshot(), in: underStationary)
        } else {
            install(snapshot(), in: underTurning)
            if layout.isSpread { setBack(snapshot()) }
        }
    }

    func setSpreadFace(_ view: UIView?) {
        if layout.startsTurned {
            install(view, in: frontContainer)
        } else {
            setBack(view)
        }
    }

    private func setBack(_ view: UIView?) {
        install(view, in: backContainer)
        backContainer.alpha = layout.isSpread ? 1 : 0.095
        flap.fillColor = layout.isSpread && view != nil ? UIColor.clear.cgColor : paper.cgColor
    }

    func track(_ gesture: UIPanGestureRecognizer) {
        apply(layout.tracking(translation: gesture.translation(in: self), corner: geometry.corner), touching: true)
    }

    func shouldCommit(velocityX: CGFloat) -> Bool {
        let velocity = layout.isRightToLeft ? velocityX : -velocityX
        return ReaderCurlReleasePolicy.completes(
            travel: layout.travel(of: geometry),
            velocity: layout.startsTurned ? -velocity : velocity
        )
    }

    // `touching` marks a finger on the leaf: it casts the finger shadow and ticks the release detent.
    func apply(_ geometry: ReaderCurlGeometry, touching: Bool = false) {
        self.geometry = geometry
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        defer { CATransaction.commit() }

        if touching {
            let past = layout.travel(of: geometry) >= ReaderCurlReleasePolicy.travelThreshold
            if past != pastThreshold {
                pastThreshold = past
                detent?.impactOccurred(intensity: past ? 0.7 : 0.4)
                detent?.prepare()
            }
        }
        if showsFinger {
            let tip = layout.display(geometry.tip)
            fingerShade.position = CGPoint(x: tip.x + 3, y: tip.y + 5)
            fingerShade.opacity = touching && geometry.isFolded ? 1 : 0
        }

        frontMask.path = path(geometry.frontPolygon)
        let flapPath = path(geometry.flapPolygon)
        flap.path = flapPath
        flap.shadowPath = flapPath
        backMask.path = flapPath
        backContainer.transform = layout.backTransform(for: geometry)
        underShadowMask.path = path(geometry.foldedPolygon)
        let lift = 4 * geometry.progress * (1 - geometry.progress)
        stackShade.opacity = Float(lift)
        underShadow.opacity = Float(lift)
        flap.shadowOpacity = quality.drawsShadows ? Float(0.24 * lift * shading) : 0

        let midpoint = geometry.foldMidpoint
        let normal = geometry.foldNormal
        let depth = max(geometry.foldDepth, 1)
        let shadowWidth = min(depth, 14 + 36 * lift)
        let rollWidth = min(depth, min(layout.leafSize.width * 0.18, 64) * (0.5 + 0.5 * lift) * layout.tuning.rollScale)
        underShadow.startPoint = unit(midpoint)
        underShadow.endPoint = unit(CGPoint(x: midpoint.x + normal.x * shadowWidth, y: midpoint.y + normal.y * shadowWidth))
        flapShade.startPoint = unit(midpoint)
        flapShade.endPoint = unit(CGPoint(x: midpoint.x - normal.x * rollWidth, y: midpoint.y - normal.y * rollWidth))
    }

    func settle(committing: Bool, velocityX: CGFloat = 0, pace: CGFloat = 1, completion: @escaping () -> Void) {
        let motion = ReaderCurlMotion(
            layout: layout, from: geometry, committing: committing, velocityX: velocityX,
            pace: pace * quality.durationScale
        )
        activeSettle = Settle(motion: motion, committing: committing, start: CACurrentMediaTime(), completion: completion)
        guard motion.duration > 0 else {
            finishSettle()
            return
        }
        if settleLink == nil {
            let link = CADisplayLink(target: self, selector: #selector(step(_:)))
            let rate = quality.frameRate
            link.preferredFrameRateRange = CAFrameRateRange(minimum: rate.minimum, maximum: rate.maximum, preferred: rate.preferred)
            link.add(to: .main, forMode: .common)
            settleLink = link
        }
    }

    func finishSettle() {
        guard let settle = activeSettle else { return }
        invalidate()
        apply(settle.motion.end)
        if settle.committing, settle.motion.duration > 0 { detent?.impactOccurred(intensity: 0.5) }
        settle.completion()
    }

    func invalidate() {
        if settleLink != nil {
            ReaderCurlQualityMonitor.shared.record(dropped: droppedFrames, frames: frames)
        }
        stopLink()
        activeSettle = nil
        frames = 0
        droppedFrames = 0
        lastFrame = nil
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil { finishSettle() }
    }

    @objc private func step(_ link: CADisplayLink) {
        guard let settle = activeSettle else { return }
        let interval = link.targetTimestamp - link.timestamp
        if let lastFrame, interval > 0 {
            frames += 1
            if link.timestamp - lastFrame > interval * 1.5 { droppedFrames += 1 }
        }
        lastFrame = link.timestamp
        let elapsed = (link.targetTimestamp - settle.start) / settle.motion.duration
        if elapsed >= 1 {
            finishSettle()
        } else {
            apply(settle.motion.geometry(at: elapsed))
        }
    }

    private func stopLink() {
        settleLink?.invalidate()
        settleLink = nil
    }

    private func install(_ view: UIView?, in container: UIView) {
        for subview in container.subviews { subview.removeFromSuperview() }
        guard let view else { return }
        view.frame = CGRect(origin: .zero, size: layout.size)
        container.addSubview(view)
    }

    private func unit(_ point: CGPoint) -> CGPoint {
        let mapped = layout.display(point)
        return CGPoint(x: mapped.x / max(bounds.width, 1), y: mapped.y / max(bounds.height, 1))
    }

    private func path(_ polygon: [CGPoint]) -> CGPath {
        let path = CGMutablePath()
        guard let first = polygon.first else { return path }
        path.move(to: layout.display(first))
        for point in polygon.dropFirst() { path.addLine(to: layout.display(point)) }
        path.closeSubpath()
        return path
    }

    private static func rectMask(_ rect: CGRect, in bounds: CGRect) -> CAShapeLayer {
        let mask = CAShapeLayer()
        mask.frame = bounds
        mask.path = CGPath(rect: rect, transform: nil)
        return mask
    }

    static func averageColor(of image: CGImage) -> UIColor {
        var pixel = [UInt8](repeating: 0, count: 4)
        let drawn = pixel.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress,
                width: 1,
                height: 1,
                bitsPerComponent: 8,
                bytesPerRow: 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { return false }
            context.interpolationQuality = .medium
            context.draw(image, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            return true
        }
        guard drawn else { return .white }
        return UIColor(
            red: CGFloat(pixel[0]) / 255,
            green: CGFloat(pixel[1]) / 255,
            blue: CGFloat(pixel[2]) / 255,
            alpha: 1
        )
    }

    private static func luminance(of color: UIColor) -> CGFloat {
        var red: CGFloat = 0
        var green: CGFloat = 0
        var blue: CGFloat = 0
        color.getRed(&red, green: &green, blue: &blue, alpha: nil)
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue
    }
}
#endif
