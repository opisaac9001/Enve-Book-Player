#if os(iOS)
import Foundation
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import UIKit

// Capture the text anchor after navigation settles. A new move cancels any pending restore.
@MainActor
final class ReaderResumeController {
    private(set) var anchor: ReaderResumeAnchor?
    private var anchorGeneration = 0
    private var generation = 0
    private var isPinned = false
    private var captureTask: Task<Void, Never>?
    private var restoreTask: Task<Void, Never>?
    private let quietMotion: () -> Bool
    private let isLayoutInProgress: () -> Bool
    private var preferredLocation: (() -> Locator?)?
    private var interactionStart: Locator?
    private let captureDelay: Duration
    private let emphasisColor = ReaderFocusTint.gold.cssRGBA(alpha: 0.24)

    init(
        quietMotion: @escaping () -> Bool,
        isLayoutInProgress: @escaping () -> Bool,
        preferredLocation: @escaping () -> Locator?,
        captureDelay: Duration = .milliseconds(220)
    ) {
        self.quietMotion = quietMotion
        self.isLayoutInProgress = isLayoutInProgress
        self.preferredLocation = preferredLocation
        self.captureDelay = captureDelay
    }

    func userDidNavigate(interactingAt location: Locator? = nil) {
        // Readium also reports a pointer down when the reader just opens the controls.
        if let location, preferredLocation?() != nil {
            interactionStart = location
            restoreTask?.cancel()
            return
        }
        preferredLocation = nil
        interactionStart = nil
        generation += 1
        isPinned = false
        captureTask?.cancel()
        restoreTask?.cancel()
    }

    /// Drops the anchor when something other than the reader moved the page, such as narration.
    func invalidate() {
        captureTask?.cancel()
        restoreTask?.cancel()
        anchor = nil
        isPinned = false
    }

    /// Call for every settled relocation of a reflowable book. A size change since capture restores the anchor;
    /// otherwise the new position is captured after a short pause.
    func noteRelocation(
        _ locator: Locator,
        in navigator: EPUBNavigatorViewController,
        isUserInitiated: Bool,
        isEligible: Bool
    ) {
        guard isEligible else { return invalidate() }
        if !isUserInitiated, restoreIfResized(in: navigator) { return }
        if isUserInitiated || ReaderLocationController.locationsDiffer(interactionStart, locator) {
            userDidNavigate()
        }
        guard !isPinned else { return }
        scheduleCapture(of: locator, in: navigator)
    }

    /// Readium reports viewport changes for scrolling too, so this only acts when the view size changed.
    func noteViewportChange(in navigator: EPUBNavigatorViewController) {
        _ = restoreIfResized(in: navigator)
    }

    /// Returns the text-anchored locator to restore after a layout change, or nil when the cached anchor no
    /// longer describes the current page and the caller should keep its own anchor.
    func layoutAnchor(current: Locator?) -> Locator? {
        restoreTask?.cancel()
        captureTask?.cancel()
        interactionStart = nil
        if let preferred = preferredLocation?() { return preferred }
        guard let anchor, let current, anchorGeneration == generation,
            anchor.isUsable(at: current, pinned: isPinned),
            let locator = anchor.locator
        else { return nil }
        isPinned = true
        return locator
    }

    /// Moves to `target`, then confirms the quoted words are on screen. Falls back once if the quote is missing
    /// from the reflowed resource. A reader move during the wait abandons both steps.
    func restore(_ target: Locator, fallback: Locator?, in navigator: EPUBNavigatorViewController) async {
        guard !Task.isCancelled else { return }
        let generation = generation
        anchor = anchor?.resized(to: navigator.view.bounds.size)
        _ = await navigator.go(to: target, options: .init(animated: false))
        guard let highlight = target.text.highlight, target != fallback,
            !Task.isCancelled, generation == self.generation
        else { return }
        let script = ReaderResumeScript.locate(
            highlight: highlight, before: target.text.before, color: emphasisColor, draw: false, quiet: true
        )
        if case .success(let visible) = await navigator.evaluateJavaScript(script), visible as? Bool == true { return }
        guard let fallback, !Task.isCancelled, generation == self.generation else { return }
        isPinned = false
        _ = await navigator.go(to: fallback, options: .init(animated: false))
    }

    /// Call once the reopened book has been placed. Waits for layout to settle, records the anchor, then marks the
    /// saved sentence if it is on screen, or the first visible line otherwise.
    func emphasizeOnOpen(savedLocator: Locator?, in navigator: EPUBNavigatorViewController) {
        restoreTask?.cancel()
        let generation = generation
        restoreTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(450))
            guard let self else { return }
            for _ in 0..<20 where isLayoutInProgress() {
                try? await Task.sleep(for: .milliseconds(100))
            }
            guard !Task.isCancelled, generation == self.generation, !isLayoutInProgress() else { return }
            let captured = await capture(in: navigator)
            guard !Task.isCancelled, generation == self.generation else { return }
            if let captured, !isPinned { store(captured) }
            let quiet = quietMotion()
            if let highlight = savedLocator?.text.highlight,
                await emphasize(highlight: highlight, before: savedLocator?.text.before, in: navigator, quiet: quiet)
            {
                return
            }
            guard let captured, !Task.isCancelled, generation == self.generation else { return }
            _ = await emphasize(highlight: captured.highlight, before: captured.before, in: navigator, quiet: quiet)
        }
    }

    private func restoreIfResized(in navigator: EPUBNavigatorViewController) -> Bool {
        guard !isLayoutInProgress() else { return false }
        let size = navigator.view.bounds.size
        guard let anchor, anchor.needsRestore(for: size), size.width > 0, size.height > 0 else { return false }
        captureTask?.cancel()
        restoreTask?.cancel()
        guard anchorGeneration == generation, let target = preferredLocation?() ?? anchor.locator else {
            self.anchor = nil
            return false
        }
        interactionStart = nil
        self.anchor = anchor.resized(to: size)
        isPinned = true
        let generation = generation
        restoreTask = Task { [weak self] in
            // Readium repaginates on its own after a resize; moving earlier is undone by that pass.
            try? await Task.sleep(for: .milliseconds(120))
            guard let self, !Task.isCancelled, generation == self.generation, !isLayoutInProgress() else { return }
            await restore(target, fallback: nil, in: navigator)
        }
        return true
    }

    private func scheduleCapture(of locator: Locator, in navigator: EPUBNavigatorViewController) {
        captureTask?.cancel()
        let generation = generation
        let delay = captureDelay
        captureTask = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard let self, !Task.isCancelled, generation == self.generation, !isPinned, !isLayoutInProgress(),
                let current = navigator.currentLocation,
                ReaderTOCIndex.normalizedResourcePath(current.href.string)
                    == ReaderTOCIndex.normalizedResourcePath(locator.href.string)
            else { return }
            let captured = await capture(in: navigator)
            guard let captured, !Task.isCancelled, generation == self.generation, !isPinned else { return }
            store(captured)
        }
    }

    private func store(_ captured: ReaderResumeAnchor) {
        anchor = captured
        anchorGeneration = generation
    }

    private func capture(in navigator: EPUBNavigatorViewController) async -> ReaderResumeAnchor? {
        guard case .success(let value) = await navigator.evaluateJavaScript(ReaderResumeScript.capture),
            let base = navigator.currentLocation
        else { return nil }
        return ReaderResumeAnchor(scriptResult: value, base: base, viewportSize: navigator.view.bounds.size)
    }

    private func emphasize(
        highlight: String,
        before: String?,
        in navigator: EPUBNavigatorViewController,
        quiet: Bool
    ) async -> Bool {
        let script = ReaderResumeScript.locate(
            highlight: highlight, before: before, color: emphasisColor, draw: true, quiet: quiet
        )
        guard case .success(let drawn) = await navigator.evaluateJavaScript(script) else { return false }
        return drawn as? Bool == true
    }
}
#endif
