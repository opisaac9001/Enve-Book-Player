@preconcurrency import ReadiumNavigator

/// Runs the spread stylesheet script once Readium has loaded a resource to run it in.
///
/// The reader requests the spread as soon as the canvas is book-shaped, which is often before the first
/// resource has loaded. Readium answers that call with `spreadNotLoaded`, so the script is retried until it
/// lands. A newer request on the same navigator supersedes a waiting one.
@MainActor
enum ReaderSpreadScript {
    static let attempts = 40
    static let retryDelay: Duration = .milliseconds(100)
    private static var issued = 0
    private static var generations: [ObjectIdentifier: Int] = [:]

    static func evaluate(_ script: String, in navigator: EPUBNavigatorViewController) {
        evaluate(
            on: navigator,
            { await $0.evaluateJavaScript(Self.reportingChange(script)) },
            reanchor: { navigator in
                guard let locator = navigator.currentLocation else { return }
                _ = await navigator.go(to: locator, options: .init(animated: false))
            }
        )
    }

    /// Wraps `script` so it returns whether it added or removed the spread style.
    static func reportingChange(_ script: String) -> String {
        """
        (function() {
            var before = !!document.getElementById('enveSpreadColumns');
            \(script)
            return before !== !!document.getElementById('enveSpreadColumns');
        })();
        """
    }

    /// Runs `attempt` until it is not `spreadNotLoaded`, the attempts run out, a newer request on `target`
    /// supersedes it, or `target` is released. A retried attempt that changed the layout calls `reanchor`,
    /// because the reflow lands after the reader has already restored its position.
    @discardableResult
    static func evaluate<Target: AnyObject>(
        on target: Target,
        retryDelay: Duration = retryDelay,
        _ attempt: @escaping @MainActor (Target) async -> Result<Any, Error>,
        reanchor: @escaping @MainActor (Target) async -> Void
    ) -> Task<Void, Never> {
        let key = ObjectIdentifier(target)
        issued += 1
        let mine = issued
        generations[key] = mine
        return Task { [weak target] in
            defer { if generations[key] == mine { generations[key] = nil } }
            for tried in 0..<attempts {
                guard generations[key] == mine, !Task.isCancelled else { return }
                var notLoaded = false
                do {
                    // Hold the navigator only for this attempt, never across the sleep.
                    guard let current = target else { return }
                    let result = await attempt(current)
                    if case .failure(EPUBNavigatorViewController.EPUBError.spreadNotLoaded) = result {
                        notLoaded = true
                    } else if case .success(let changed) = result, changed as? Bool == true, tried > 0,
                        generations[key] == mine
                    {
                        await reanchor(current)
                    }
                }
                guard notLoaded else { return }
                try? await Task.sleep(for: retryDelay)
            }
        }
    }
}
