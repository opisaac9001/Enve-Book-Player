#if os(iOS)
import UIKit

@MainActor
protocol ReaderCurlLiveTurnHost: AnyObject {
    // Nil while a finger-tracked curl must not start.
    var liveCurlConfiguration: ReaderCurlLiveTurnController.Configuration? { get }
    var liveCurlLocation: String? { get }
    func pageForward() async
    func pageBackward() async
    func liveCurlStep(forward: Bool) async -> Bool
    func liveCurlRestore(_ location: String?, forward: Bool) async
}

// Finger-tracked curl over a renderer that can only show its destination by navigating, such as Readium.
// The renderer moves as the drag begins and stays mounted beneath the leaf; a cancelled curl restores the origin.
@MainActor
final class ReaderCurlLiveTurnController: NSObject {
    struct Configuration: Equatable {
        let isRightToLeft: Bool
        let showsSpread: Bool
        let paper: UIColor
    }

    private final class Session {
        let view: ReaderCurlView
        let forward: Bool
        let origin: String?
        let pace: CGFloat
        var navigation: Task<Bool, Never>?
        var moved: Bool?
        var blocked = false

        init(view: ReaderCurlView, forward: Bool, origin: String?, pace: CGFloat) {
            self.view = view
            self.forward = forward
            self.origin = origin
            self.pace = pace
        }
    }

    weak var host: (any ReaderCurlLiveTurnHost)?
    private let animator: ReaderPageTurnAnimator
    private var awaitingDirection = false
    private var deferredSwipe: (forward: Bool, sign: CGFloat)?
    private weak var readerView: UIView?
    private var pan: UIPanGestureRecognizer?
    private var session: Session?
    private var finishing: Task<Void, Never>?
    private var cadence = ReaderCurlCadence()

    init(animator: ReaderPageTurnAnimator) {
        self.animator = animator
    }

    func attach(to view: UIView) {
        guard readerView !== view else { return }
        detach()
        let pan = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
        pan.maximumNumberOfTouches = 1
        pan.delegate = self
        view.addGestureRecognizer(pan)
        self.pan = pan
        readerView = view
    }

    func detach() {
        drop()
        if let pan { pan.view?.removeGestureRecognizer(pan) }
        pan = nil
        readerView = nil
    }

    // Lands a released curl on its outcome or cancels one under the finger, then waits for the renderer to settle.
    func retire() async {
        drop()
        await finishing?.value
    }

    private func drop() {
        awaitingDirection = false
        deferredSwipe = nil
        guard let session else { return }
        if session.view.isSettling {
            session.view.finishSettle()
            return
        }
        finish(session, committing: false)
        if let pan, pan.state != .possible {
            pan.isEnabled = false
            pan.isEnabled = true
        }
    }

    @objc private func handlePan(_ gesture: UIPanGestureRecognizer) {
        if gesture.state == .began {
            session?.view.finishSettle()
            awaitingDirection = true
        }
        if awaitingDirection {
            guard gesture.state == .began || gesture.state == .changed || gesture.state == .ended else {
                awaitingDirection = false
                return
            }
            let translation = gesture.translation(in: readerView)
            guard abs(translation.x) >= 7, ReaderCurlLeafLayout.isTurnDirection(translation) else {
                if gesture.state == .ended { awaitingDirection = false }
                return
            }
            awaitingDirection = false
            begin(with: gesture, translation: translation)
            if gesture.state != .ended { return }
        }
        switch gesture.state {
        case .changed:
            guard let session, !session.blocked else { return }
            session.view.track(gesture)
        case .ended:
            if let swipe = deferredSwipe {
                deferredSwipe = nil
                guard let view = readerView, view.bounds.width > 0,
                    ReaderCurlReleasePolicy.completes(
                        travel: swipe.sign * gesture.translation(in: view).x / view.bounds.width,
                        velocity: swipe.sign * gesture.velocity(in: view).x
                    )
                else { return }
                Task { [weak host] in
                    if swipe.forward { await host?.pageForward() }
                    else { await host?.pageBackward() }
                }
                return
            }
            guard let session, !session.blocked else { return }
            session.view.track(gesture)
            let velocity = gesture.velocity(in: session.view).x
            settle(session, committing: session.view.shouldCommit(velocityX: velocity), velocityX: velocity)
        case .cancelled, .failed:
            deferredSwipe = nil
            guard let session, !session.blocked else { return }
            settle(session, committing: false)
        default:
            break
        }
    }

    private func begin(with gesture: UIPanGestureRecognizer, translation: CGPoint) {
        guard session == nil, let host, let configuration = host.liveCurlConfiguration,
            let view = readerView, let parent = view.superview, view.window != nil, !view.bounds.isEmpty
        else { return }

        let forward = configuration.isRightToLeft ? translation.x > 0 : translation.x < 0
        animator.retire()
        // A pending move or restore owns the renderer. Route the release through the tap queue.
        guard finishing == nil, !animator.isMoving, let before = view.snapshotView(afterScreenUpdates: false) else {
            deferredSwipe = (forward, translation.x < 0 ? -1 : 1)
            return
        }
        let size = view.bounds.size
        let leaf = ReaderCurlLeafLayout(
            size: size,
            spine: configuration.showsSpread ? size.width / 2 : 0,
            isRightToLeft: configuration.isRightToLeft,
            forward: forward,
            tuning: ReaderCurlPreferenceStore.shared.tuning
        )
        let start = gesture.location(in: view)
        let corner = ReaderCurlGeometry.corner(forTouchAt: CGPoint(x: start.x, y: start.y - translation.y), in: size)
        let initial = leaf.tracking(translation: translation, corner: corner)
        let curlView = ReaderCurlView(
            frame: view.convert(view.bounds, to: parent),
            layout: leaf,
            paper: configuration.paper,
            geometry: initial
        )
        curlView.setSource(before) { view.snapshotView(afterScreenUpdates: false) }
        curlView.onResize = { [weak self] in self?.drop() }
        parent.insertSubview(curlView, aboveSubview: view)

        let session = Session(
            view: curlView, forward: forward, origin: host.liveCurlLocation,
            pace: cadence.pace(at: CACurrentMediaTime())
        )
        self.session = session
        session.navigation = Task { [weak self, weak host, weak view] in
            let moved = await host?.liveCurlStep(forward: forward) ?? false
            session.moved = moved
            guard moved else {
                if let self, self.session === session {
                    session.blocked = true
                    self.settle(session, committing: false)
                }
                return false
            }
            guard leaf.isSpread else { return true }
            // WebKit reports navigation before the new spread has painted.
            try? await Task.sleep(for: .milliseconds(80))
            guard self?.session === session, let view else { return true }
            session.view.setSpreadFace(view.snapshotView(afterScreenUpdates: false))
            return true
        }
    }

    private func settle(_ session: Session, committing: Bool, velocityX: CGFloat = 0) {
        session.view.settle(committing: committing, velocityX: velocityX, pace: session.pace) { [weak self] in
            self?.finish(session, committing: committing)
        }
    }

    private func finish(_ session: Session, committing: Bool) {
        guard self.session === session else { return }
        self.session = nil
        session.view.invalidate()
        if let moved = session.moved, committing || !moved {
            session.view.removeFromSuperview()
            return
        }
        finishing = Task { [weak self, weak host = host] in
            let moved = await session.navigation?.value ?? false
            if moved, !committing { await host?.liveCurlRestore(session.origin, forward: session.forward) }
            session.view.removeFromSuperview()
            self?.finishing = nil
        }
    }
}

extension ReaderCurlLiveTurnController: UIGestureRecognizerDelegate {
    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        // Keep Readium from claiming a diagonal start before the thumb has moved across the page.
        gestureRecognizer !== pan || host?.liveCurlConfiguration != nil
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        var view = touch.view
        while let current = view, current !== readerView {
            if let scroll = current as? UIScrollView,
                scroll.isZooming || scroll.zoomScale > max(1, scroll.minimumZoomScale) { return false }
            view = current.superview
        }
        return true
    }

    // The renderer's own pans wait so a horizontal page drag is never split between two owners.
    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldBeRequiredToFailBy otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        guard gestureRecognizer === pan, otherGestureRecognizer is UIPanGestureRecognizer,
            let readerView, otherGestureRecognizer.view?.isDescendant(of: readerView) == true
        else { return false }
        return host?.liveCurlConfiguration != nil
    }
}
#endif
