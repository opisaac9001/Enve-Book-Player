#if os(iOS)
import UIKit

@MainActor
final class ReaderPageTurnAnimator {
    private(set) var isTurning = false
    private(set) var isMoving = false
    private var overlay: ReaderCurlView?
    private var transitionCompletion: CheckedContinuation<Void, Never>?
    private var queuedMoves: [(Bool) async -> Bool] = []
    private var cadence = ReaderCurlCadence()

    var queuedMoveCount: Int { queuedMoves.count }

    // A turn requested while the previous curl is only decorating moves at once and retires that curl.
    // One requested mid-move runs straight after it, without decoration, so every tap still lands.
    func turn(
        in view: UIView?,
        forward: Bool,
        isRightToLeft: Bool = false,
        spine: CGFloat = 0,
        paper: UIColor = .systemBackground,
        paperRect: CGRect? = nil,
        operation: @escaping (Bool) async -> Bool
    ) async -> Bool {
        guard !Task.isCancelled else { return false }
        let pace = cadence.pace(at: CACurrentMediaTime())
        guard !isMoving else {
            retire()
            queuedMoves.append(operation)
            return true
        }
        guard !isTurning else {
            retire()
            return await move(operation)
        }
        isTurning = true
        defer { isTurning = false }

        guard let view, view.window != nil, let parent = view.superview,
            !view.bounds.isEmpty,
            let before = view.snapshotView(afterScreenUpdates: false)
        else {
            return await move(operation)
        }

        let layout = ReaderCurlLeafLayout(
            size: view.bounds.size, spine: spine, isRightToLeft: isRightToLeft, forward: forward,
            tuning: ReaderCurlPreferenceStore.shared.tuning
        )
        let overlay = ReaderCurlView(
            frame: view.convert(view.bounds, to: parent),
            layout: layout,
            paper: paper,
            geometry: layout.initialGeometry(corner: .bottom),
            paperRect: paperRect
        )
        overlay.setSource(before) { view.snapshotView(afterScreenUpdates: false) }
        overlay.onResize = { [weak self] in self?.retire() }
        parent.insertSubview(overlay, aboveSubview: view)
        self.overlay = overlay
        defer {
            overlay.removeFromSuperview()
            if self.overlay === overlay { self.overlay = nil }
        }

        let moved = await move(operation)
        guard moved, self.overlay === overlay, !Task.isCancelled, !UIAccessibility.isReduceMotionEnabled,
            view.window != nil, view.superview === parent,
            view.convert(view.bounds, to: parent) == overlay.frame
        else { return moved }

        if layout.isSpread {
            overlay.setSpreadFace(view.snapshotView(afterScreenUpdates: true))
        }
        await withCheckedContinuation { continuation in
            transitionCompletion = continuation
            overlay.settle(committing: true, pace: pace) { [weak self] in self?.resumeTransition() }
        }
        return moved
    }

    func retire() {
        guard let overlay else { return }
        self.overlay = nil
        overlay.invalidate()
        overlay.removeFromSuperview()
        resumeTransition()
    }

    func cancelQueuedMoves() {
        queuedMoves.removeAll()
    }

    // A queued move that fails (the book's edge) drops the rest instead of replaying them later.
    private func move(_ operation: (Bool) async -> Bool) async -> Bool {
        isMoving = true
        defer { isMoving = false }
        let moved = await operation(false)
        var advancing = moved
        while !queuedMoves.isEmpty {
            let next = queuedMoves.removeFirst()
            guard advancing, !Task.isCancelled else { continue }
            advancing = await next(false)
        }
        return moved
    }

    private func resumeTransition() {
        let continuation = transitionCompletion
        transitionCompletion = nil
        continuation?.resume()
    }
}
#endif
