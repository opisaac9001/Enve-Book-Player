@preconcurrency import ReadiumNavigator

// Readium can receive the spread request before it loads the first chapter.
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

    static func chapterStarts(enabled: Bool) -> String {
        """
        (function (enabled) {
            if (!enabled && !window.__enveSpreadStarts) return;
            var GAP = 'data-enve-spread-gap';
            var START = 'data-enve-spread-start';
            var OPS = 'http://www.idpf.org/2007/ops';
            var TYPES = /(^|\\s)(chapter|part)(\\s|$)/;
            var ROLES = /(^|\\s)doc-(chapter|part)(\\s|$)/;
            var root = document.documentElement;
            var state = window.__enveSpreadStarts || (window.__enveSpreadStarts = {});
            state.enabled = enabled;
            function marked(element) {
                var type = element.getAttributeNS(OPS, 'type') || element.getAttribute('epub:type') || '';
                return TYPES.test(type) || ROLES.test(element.getAttribute('role') || '');
            }
            function targets() {
                var found = [];
                if (!document.body) return found;
                var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_ELEMENT);
                while (walker.nextNode()) {
                    if (marked(walker.currentNode)) found.push(walker.currentNode);
                }
                return found;
            }
            function spreadActive() {
                var computed = getComputedStyle(root);
                return computed.columnCount === '2' && computed.writingMode === 'horizontal-tb';
            }
            function scroller() { return document.scrollingElement || root; }
            // WebKit reports right-to-left scroll positions as zero at the start and negative beyond it.
            function travelled(se) { return state.rtl ? -se.scrollLeft : se.scrollLeft; }
            function capture() {
                var se = scroller();
                var width = window.innerWidth;
                var offset = travelled(se);
                var position = { anchor: null, atStart: offset <= 1, atEnd: offset + width >= se.scrollWidth - 1 };
                var probes = [[0.25, 0.2], [0.25, 0.5], [0.75, 0.2], [0.75, 0.5]];
                for (var index = 0; index < probes.length && document.caretRangeFromPoint; index += 1) {
                    var range = document.caretRangeFromPoint(width * probes[index][0], window.innerHeight * probes[index][1]);
                    if (!range || range.startContainer.nodeType !== Node.TEXT_NODE) continue;
                    var rect = range.getBoundingClientRect();
                    if (rect.height > 0 && rect.left >= 0 && rect.left < width) {
                        position.anchor = range;
                        break;
                    }
                }
                return position;
            }
            function restore(position) {
                if (position.atStart) return;
                var se = scroller();
                var width = window.innerWidth;
                var offset = travelled(se);
                var target = null;
                if (position.anchor) {
                    var rect = position.anchor.getBoundingClientRect();
                    var edge = state.rtl ? width - rect.right : rect.left;
                    if (rect.height > 0) target = Math.floor((edge + offset + 1) / width) * width;
                }
                if (target === null && position.atEnd) target = se.scrollWidth - width;
                if (target !== null && Math.abs(target - offset) > 1) se.scrollLeft = state.rtl ? -target : target;
            }
            function clear() {
                var gaps = document.querySelectorAll('[' + GAP + ']');
                var starts = document.querySelectorAll('[' + START + ']');
                for (var index = 0; index < gaps.length; index += 1) gaps[index].remove();
                for (index = 0; index < starts.length; index += 1) starts[index].removeAttribute(START);
                return gaps.length > 0 || starts.length > 0;
            }
            function ensureStyle() {
                if (document.getElementById('enveSpreadChapterStarts')) return;
                var style = document.createElement('style');
                style.id = 'enveSpreadChapterStarts';
                style.textContent =
                    '[' + START + ']{-webkit-column-break-before:always !important;break-before:column !important}' +
                    '[' + GAP + ']{display:block !important;height:1px !important;margin:0 !important;padding:0 !important;' +
                    'border:0 !important;visibility:hidden !important;-webkit-user-select:none !important;' +
                    '-webkit-column-break-before:always !important;break-before:column !important}';
                (document.head || root).appendChild(style);
            }
            function signature() {
                return [state.enabled, window.innerWidth, window.innerHeight, root.getAttribute('style') || ''].join('|');
            }
            function layout(force) {
                if (!state.enabled && !state.applied) return;
                var current = signature();
                if (!force && state.signature === current) return;
                state.signature = current;
                state.rtl = getComputedStyle(root).direction === 'rtl';
                var position = capture();
                var changed = clear();
                state.applied = false;
                if (state.enabled && spreadActive()) {
                    ensureStyle();
                    var computed = getComputedStyle(root);
                    var gap = parseFloat(computed.columnGap) || 0;
                    var stride = (root.clientWidth - gap) / 2 + gap;
                    var list = targets();
                    for (var index = 0; index < list.length && stride > 0; index += 1) {
                        var element = list[index];
                        var display = getComputedStyle(element).display;
                        if (display === 'none' || display === 'contents' || display.indexOf('inline') === 0) continue;
                        element.setAttribute(START, '');
                        state.applied = true;
                        changed = true;
                        var rootRect = root.getBoundingClientRect();
                        var first = element.getClientRects()[0];
                        if (!first) continue;
                        var along = state.rtl
                            ? rootRect.left + root.clientLeft + root.clientWidth - (parseFloat(computed.paddingRight) || 0) - first.right
                            : first.left - (rootRect.left + root.clientLeft + (parseFloat(computed.paddingLeft) || 0));
                        if (Math.floor((along + 1) / stride) % 2 === 1) {
                            var spacer = document.createElement('div');
                            spacer.setAttribute(GAP, '');
                            spacer.setAttribute('aria-hidden', 'true');
                            element.parentNode.insertBefore(spacer, element);
                        }
                    }
                }
                if (changed) restore(position);
            }
            if (!state.hooked) {
                state.hooked = true;
                var pending = 0;
                var schedule = function (force) {
                    var token = ++pending;
                    requestAnimationFrame(function () {
                        requestAnimationFrame(function () { if (token === pending) layout(force); });
                    });
                };
                window.addEventListener('resize', function () { schedule(false); });
                window.addEventListener('load', function () { schedule(true); });
                new MutationObserver(function () { schedule(false); })
                    .observe(root, { attributes: true, attributeFilter: ['style'] });
                if (document.fonts) document.fonts.addEventListener('loadingdone', function () { schedule(true); });
            }
            layout(false);
        })(\(enabled));
        """
    }

    // A delayed stylesheet reflows the chapter after the initial restore, so it needs a second anchor pass.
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
