#if os(iOS)
@preconcurrency import ReadiumNavigator
import SwiftUI
import UIKit
import WebKit

enum ReaderFocusTint: String, CaseIterable, Identifiable, Codable {
    case neutral, gold, green, blue, rose, purple
    var id: String { rawValue }

    var label: String {
        switch self {
        case .neutral: "Gray"
        case .gold: "Gold"
        case .green: "Green"
        case .blue: "Blue"
        case .rose: "Rose"
        case .purple: "Purple"
        }
    }

    private var rgb: (red: Int, green: Int, blue: Int) {
        switch self {
        case .neutral: (128, 128, 128)
        case .gold: (245, 190, 60)
        case .green: (80, 200, 120)
        case .blue: (90, 160, 250)
        case .rose: (245, 110, 140)
        case .purple: (165, 110, 245)
        }
    }

    var color: SwiftUI.Color {
        SwiftUI.Color(red: Double(rgb.red) / 255, green: Double(rgb.green) / 255, blue: Double(rgb.blue) / 255)
    }

    func cssRGBA(alpha: Double) -> String {
        "rgba(\(rgb.red),\(rgb.green),\(rgb.blue),\(String(format: "%.2f", alpha)))"
    }
}

enum ReaderRulerStyle: String, CaseIterable, Identifiable, Codable {
    case band, line
    var id: String { rawValue }

    var label: String {
        switch self {
        case .band: "Band"
        case .line: "Line"
        }
    }
}

struct ReaderRulerSettings: Codable, Equatable {
    static let positionRange = 0.05...0.95
    static let lineRange = 1...5
    static let opacityRange = 0.1...1.0
    static let thicknessRange = 1.0...8.0

    var isEnabled = false
    var style: ReaderRulerStyle = .band
    var tint: ReaderFocusTint = .neutral
    var position = 0.4
    var lines = 2
    var opacity = 0.5
    var thickness = 2.0

    init() {}

    enum CodingKeys: String, CodingKey {
        case isEnabled, style, tint, position, lines, opacity, thickness
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        isEnabled = (try? c.decode(Bool.self, forKey: .isEnabled)) ?? isEnabled
        if let raw = try? c.decode(String.self, forKey: .style), let value = ReaderRulerStyle(rawValue: raw) {
            style = value
        }
        if let raw = try? c.decode(String.self, forKey: .tint), let value = ReaderFocusTint(rawValue: raw) {
            tint = value
        }
        position = Self.clamped((try? c.decode(Double.self, forKey: .position)) ?? position, to: Self.positionRange)
        lines = min(max((try? c.decode(Int.self, forKey: .lines)) ?? lines, Self.lineRange.lowerBound), Self.lineRange.upperBound)
        opacity = Self.clamped((try? c.decode(Double.self, forKey: .opacity)) ?? opacity, to: Self.opacityRange)
        thickness = Self.clamped((try? c.decode(Double.self, forKey: .thickness)) ?? thickness, to: Self.thicknessRange)
    }

    private static func clamped(_ value: Double, to range: ClosedRange<Double>) -> Double {
        min(max(value, range.lowerBound), range.upperBound)
    }
}

struct ReaderRulerLayout: Equatable {
    let top: CGFloat
    let height: CGFloat

    // An estimate: both engines scale body text from the web view's 16px default, and publisher sizes vary.
    static func estimatedLineHeight(fontSize: Double, lineHeight: Double) -> CGFloat {
        CGFloat(16 * fontSize * lineHeight)
    }

    init(settings: ReaderRulerSettings, containerHeight: CGFloat, lineHeight: CGFloat) {
        let container = max(containerHeight, 0)
        let wanted: CGFloat
        switch settings.style {
        case .band: wanted = lineHeight * CGFloat(settings.lines)
        case .line: wanted = CGFloat(settings.thickness)
        }
        let resolved = min(max(wanted, 1), container / 2)
        height = resolved
        top = min(max(container * CGFloat(settings.position) - resolved / 2, 0), max(container - resolved, 0))
    }
}

enum ReaderDarkImageFilter: String, CaseIterable, Identifiable, Codable {
    case none, dim, invert
    var id: String { rawValue }

    var label: String {
        switch self {
        case .none: "Original"
        case .dim: "Dim"
        case .invert: "Invert"
        }
    }

    var readiumValue: ImageFilter? {
        switch self {
        case .none: nil
        case .dim: .darken
        case .invert: .invert
        }
    }
}

enum ReaderReadingFocusScript {
    static let minimumFontSizeRange = 0.0...24.0

    struct Configuration: Encodable, Equatable {
        let dialogue: String?
        let blend: String?
        let studio: String?
        let fontTags: Bool
    }

    static func configuration(for appearance: ClassicReaderAppearance) -> Configuration {
        let isDark = appearance.theme == .midnight
        let studioSettings = appearance.studio
        let styledDialogue = studioSettings.dialogueTextColor != nil || studioSettings.dialogueEmphasis != .none
        let dialogue = appearance.dialogueTint
            ? appearance.dialogueTintColor.cssRGBA(alpha: isDark ? 0.3 : 0.22)
            : styledDialogue ? "rgba(0,0,0,0.00)" : nil
        // Multiply lets a light page show through white image backgrounds; on Midnight only an
        // inverted image has a black background that screen blending can clear.
        let blend: String?
        if !appearance.blendImageBackgrounds {
            blend = nil
        } else if !isDark {
            blend = "multiply"
        } else if appearance.darkImageFilter == .invert {
            blend = "screen"
        } else {
            blend = nil
        }
        let studio = ReaderStudioCSS.make(for: appearance)
        return Configuration(
            dialogue: dialogue,
            blend: blend,
            studio: studio.isEmpty ? nil : studio,
            fontTags: !studioSettings.fontOverrides.sanitized().isEmpty
        )
    }

    static func needsScript(_ appearance: ClassicReaderAppearance) -> Bool {
        configuration(for: appearance) != Configuration(dialogue: nil, blend: nil, studio: nil, fontTags: false)
    }

    static func makeScript(for appearance: ClassicReaderAppearance) -> String {
        let data = (try? JSONEncoder().encode(configuration(for: appearance))) ?? Data("{}".utf8)
        let json = String(decoding: data, as: UTF8.self)
        return #"""
            (function() {
                var cfg = \#(json);
                (\#(applyToDocument))(document, cfg);
            })();
            """#
    }

    static let applyToDocument = #"""
            function(document, cfg) {
                if (!document || !document.defaultView) return;
                var window = document.defaultView;
                var Highlight = window.Highlight;
                var STYLE_ID = 'enve-reading-focus';
                var KEY = 'enve-dialogue';
                var css = '';
                if (cfg.dialogue) css += '::highlight(' + KEY + ') { background-color: ' + cfg.dialogue + '; }';
                if (cfg.blend) css += 'img, svg { mix-blend-mode: ' + cfg.blend + '; }';
                if (cfg.filter === 'invert') css += 'img, svg { filter: invert(1) hue-rotate(180deg) !important; }';
                if (cfg.filter === 'dim') css += 'img, svg { filter: brightness(0.65) !important; }';
                if (typeof cfg.studio === 'string') css += cfg.studio;
                var tagged = document.querySelectorAll('.enve-studio-serif,.enve-studio-sans,.enve-studio-mono');
                for (var t = 0; t < tagged.length; t++) {
                    tagged[t].classList.remove('enve-studio-serif', 'enve-studio-sans', 'enve-studio-mono');
                }
                if (cfg.fontTags && document.body) {
                    // Generic families can't be redefined in CSS, so elements are tagged by computed family.
                    var all = document.body.getElementsByTagName('*');
                    for (var e = 0; e < all.length && e < 20000; e++) {
                        var family = (window.getComputedStyle(all[e]).fontFamily || '').toLowerCase();
                        var kind = /monospace/.test(family) ? 'mono' : /sans-serif/.test(family) ? 'sans' : /serif/.test(family) ? 'serif' : null;
                        if (kind) all[e].classList.add('enve-studio-' + kind);
                    }
                }
                \#(ReaderTypographyCSS.dialogueParagraphTagger)
                var style = document.getElementById(STYLE_ID);
                if (css) {
                    if (!style) {
                        style = document.createElement('style');
                        style.id = STYLE_ID;
                        (document.head || document.documentElement).appendChild(style);
                    }
                    if (style.textContent !== css) style.textContent = css;
                } else if (style) {
                    style.remove();
                }

                var registry = window.CSS && window.CSS.highlights;
                if (!registry || typeof Highlight === 'undefined' || !document.body) return;
                if (!cfg.dialogue) { registry.delete(KEY); return; }

                var BLOCKS = 'p,li,dd,dt,blockquote,h1,h2,h3,h4,h5,h6,td,th,caption,figcaption,div,section,article,aside,body';
                var SKIPPED = 'script,style,pre,code,kbd,samp,textarea,rt,rp';
                var QUOTED = /“[^“”]*”|"[^"\n]*"|«[^«»]*»|„[^„“”]*[“”]|「[^「」]*」|『[^『』]*』|‘(?:[^‘’]|’(?=\p{L}))*’(?!\p{L})/gu;

                function locate(segments, offset, isEnd) {
                    for (var i = 0; i < segments.length; i++) {
                        var node = segments[i][0], start = segments[i][1], end = start + node.data.length;
                        if (isEnd ? (offset > start && offset <= end) : offset < end) return [node, offset - start];
                    }
                    return null;
                }

                var ranges = [], segments = [], text = '', block = null;
                function flush() {
                    QUOTED.lastIndex = 0;
                    var match;
                    while (segments.length && (match = QUOTED.exec(text)) !== null) {
                        var from = locate(segments, match.index, false);
                        var to = locate(segments, match.index + match[0].length, true);
                        if (!from || !to) continue;
                        var range = document.createRange();
                        range.setStart(from[0], from[1]);
                        range.setEnd(to[0], to[1]);
                        ranges.push(range);
                    }
                    segments = [];
                    text = '';
                }

                // Quotes often span <em>, <span> or bionic wrappers, so text is matched per block.
                var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                for (var node = walker.nextNode(); node; node = walker.nextNode()) {
                    var parent = node.parentElement;
                    if (!parent || parent.closest(SKIPPED)) continue;
                    var owner = parent.closest(BLOCKS);
                    if (owner !== block) { flush(); block = owner; }
                    segments.push([node, text.length]);
                    text += node.data;
                }
                flush();

                var highlight = new Highlight();
                for (var i = 0; i < ranges.length; i++) highlight.add(ranges[i]);
                highlight.priority = -1;
                registry.set(KEY, highlight);
            }
            """#

    // Readium owns its web views, so the preference is set on whichever ones are currently attached.
    static func applyMinimumFontSize(_ size: Double, under root: UIView) {
        let target = CGFloat(min(max(size, minimumFontSizeRange.lowerBound), minimumFontSizeRange.upperBound))
        var pending = [root]
        while let view = pending.popLast() {
            if let webView = view as? WKWebView {
                let preferences = webView.configuration.preferences
                if preferences.minimumFontSize != target { preferences.minimumFontSize = target }
            } else {
                pending.append(contentsOf: view.subviews)
            }
        }
    }
}
#endif
