#if os(iOS)
import Foundation

/// Scripts that read the first visible words of a reflowable resource and briefly mark a quoted line.
enum ReaderResumeScript {
    static let emphasisElementID = "enveResumeEmphasis"

    /// Returns JSON `{before, highlight, after}` taken verbatim from the text nodes, so Readium's text-quote
    /// anchoring (which matches against `body.textContent`) finds the same characters after a reflow.
    static let capture = """
        (function(){
            var body = document.body, vw = window.innerWidth, vh = window.innerHeight;
            if (!body || vw <= 0 || vh <= 0 || !document.caretRangeFromPoint) { return null; }
            var rtl = getComputedStyle(document.documentElement).direction === 'rtl';
            function charRect(node, offset) {
                var r = document.createRange();
                r.setStart(node, offset);
                r.setEnd(node, Math.min(offset + 1, node.length));
                return r.getBoundingClientRect();
            }
            function hit(x, y, minX, maxX) {
                var c = document.caretRangeFromPoint(x, y);
                if (!c || c.startContainer.nodeType !== 3) { return null; }
                var node = c.startContainer, data = node.data, i = c.startOffset;
                while (i > 0 && /\\S/.test(data.charAt(i - 1))) { i--; }
                while (i < data.length && /\\s/.test(data.charAt(i))) { i++; }
                if (i >= data.length) { return null; }
                var b = charRect(node, i);
                if (b.width <= 0 || b.height <= 0 || b.top < -1 || b.bottom > vh + 1) { return null; }
                if (b.left < minX - 1 || b.right > maxX + 1 || y < b.top - 2 || y > b.bottom + 2) { return null; }
                return { node: node, offset: i };
            }
            var start = null, half = vw / 2;
            var minX = rtl ? half : 0, maxX = rtl ? vw : half;
            outer: for (var y = 4; y < vh; y += 10) {
                for (var k = 0; k < 4; k++) {
                    var x = rtl ? vw - 6 - k * (half / 4) : 6 + k * (half / 4);
                    start = hit(x, y, minX, maxX);
                    if (start) { break outer; }
                }
            }
            if (!start) { return null; }
            var walker = document.createTreeWalker(body, NodeFilter.SHOW_TEXT), n;
            walker.currentNode = start.node;
            var highlight = start.node.data.slice(start.offset), after = '';
            while (highlight.length < 64 && (n = walker.nextNode())) { highlight += n.data; }
            if (highlight.length > 64) { after = highlight.slice(64); highlight = highlight.slice(0, 64); }
            var cut = highlight.search(/\\s\\S*$/);
            if (cut >= 24) { after = highlight.slice(cut) + after; highlight = highlight.slice(0, cut); }
            while (after.length < 32 && (n = walker.nextNode())) { after += n.data; }
            walker.currentNode = start.node;
            var before = start.node.data.slice(0, start.offset);
            while (before.length < 32 && (n = walker.previousNode())) { before = n.data + before; }
            return JSON.stringify({ before: before.slice(-32), highlight: highlight, after: after.slice(0, 32) });
        })();
        """

    /// Finds the quote on the visible page. With `draw`, overlays a soft band on its first line that clears itself
    /// on the next scroll or touch. Returns whether the quote is visible.
    static func locate(highlight: String, before: String?, color: String, draw: Bool, quiet: Bool) -> String {
        """
        (function(q, ctx, color, draw, quiet){
            var old = document.getElementById('\(emphasisElementID)');
            if (old) { old.remove(); }
            var body = document.body, vw = window.innerWidth, vh = window.innerHeight;
            if (!body || !q) { return false; }
            var nodes = [], full = '', w = document.createTreeWalker(body, NodeFilter.SHOW_TEXT), n;
            while ((n = w.nextNode())) { nodes.push([n, full.length]); full += n.data; }
            function at(index) {
                var lo = 0, hi = nodes.length - 1;
                while (lo < hi) { var mid = (lo + hi + 1) >> 1; if (nodes[mid][1] <= index) { lo = mid; } else { hi = mid - 1; } }
                return [nodes[lo][0], index - nodes[lo][1]];
            }
            var best = null, from = 0;
            for (var tries = 0; tries < 64; tries++) {
                var i = full.indexOf(q, from);
                if (i < 0) { break; }
                from = i + 1;
                var s = at(i), e = at(i + q.length - 1), r = document.createRange();
                r.setStart(s[0], s[1]);
                r.setEnd(e[0], e[1] + 1);
                var rects = r.getClientRects();
                if (!rects.length) { continue; }
                var f = rects[0];
                if (f.left < -1 || f.right > vw + 1 || f.top < -1 || f.bottom > vh + 1) { continue; }
                var score = ctx && full.slice(Math.max(0, i - ctx.length), i) === ctx ? 0 : 1;
                if (!best || score < best.score) { best = { score: score, rects: rects }; }
                if (score === 0) { break; }
            }
            if (!best) { return false; }
            if (!draw) { return true; }
            var first = best.rects[0], left = first.left, right = first.right;
            for (var j = 1; j < best.rects.length; j++) {
                var rect = best.rects[j];
                if (Math.abs(rect.top - first.top) > 2) { break; }
                left = Math.min(left, rect.left);
                right = Math.max(right, rect.right);
            }
            var band = document.createElement('div');
            band.id = '\(emphasisElementID)';
            band.setAttribute('aria-hidden', 'true');
            band.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483646;border-radius:3px;'
                + 'background:' + color + ';left:' + (left - 3) + 'px;top:' + (first.top - 1) + 'px;'
                + 'width:' + (right - left + 6) + 'px;height:' + (first.height + 2) + 'px;'
                + (quiet ? '' : 'opacity:0;transition:opacity 220ms ease-out;');
            body.appendChild(band);
            function clear() {
                band.remove();
                window.removeEventListener('scroll', clear, true);
                window.removeEventListener('touchstart', clear, true);
            }
            window.addEventListener('scroll', clear, true);
            window.addEventListener('touchstart', clear, { capture: true, passive: true });
            if (quiet) {
                setTimeout(clear, 1200);
            } else {
                requestAnimationFrame(function(){ band.style.opacity = '1'; });
                setTimeout(function(){ band.style.transition = 'opacity 700ms ease-in'; band.style.opacity = '0'; }, 1100);
                setTimeout(clear, 1900);
            }
            return true;
        })(\(literal(highlight)), \(literal(before ?? "")), \(literal(color)), \(draw), \(quiet));
        """
    }

    static func literal(_ value: String) -> String {
        guard let data = try? JSONEncoder().encode(value), let json = String(data: data, encoding: .utf8) else {
            return "\"\""
        }
        return json
    }
}
#endif
