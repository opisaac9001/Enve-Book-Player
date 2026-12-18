#if os(iOS)
import SwiftUI

struct DesignedCoverPalette {
    let base: Color
    let deep: Color
    let ink: Color

    init(seed: String) {
        var hash: UInt64 = 0xcbf29ce484222325
        for byte in seed.utf8 {
            hash ^= UInt64(byte)
            hash &*= 0x100000001b3
        }
        let hue = Double(hash % 360) / 360
        let saturation = 0.32 + Double((hash >> 12) % 24) / 100
        let brightness = 0.36 + Double((hash >> 24) % 22) / 100
        base = Color(hue: hue, saturation: saturation, brightness: brightness)
        deep = Color(hue: (hue + 0.06).truncatingRemainder(dividingBy: 1), saturation: min(saturation + 0.12, 1), brightness: brightness * 0.62)
        ink = Color(hue: hue, saturation: 0.08, brightness: 0.96)
    }
}

struct DesignedCover: View {
    let title: String
    let author: String?
    let seed: String
    let width: CGFloat

    var body: some View {
        let palette = DesignedCoverPalette(seed: seed)
        let inset = max(5, width * 0.1)
        ZStack(alignment: .topLeading) {
            LinearGradient(colors: [palette.base, palette.deep], startPoint: .top, endPoint: .bottom)
            VStack(alignment: .leading, spacing: max(3, width * 0.05)) {
                Text(title)
                    .font(.hearthDisplay(max(8, width * 0.12), weight: .semibold))
                    .lineLimit(width < 64 ? 3 : 5)
                    .minimumScaleFactor(0.6)
                    .multilineTextAlignment(.leading)
                Rectangle()
                    .fill(palette.ink.opacity(0.7))
                    .frame(width: width * 0.22, height: max(1, width * 0.012))
                if width >= 64, let author, !author.isEmpty {
                    Text(author.uppercased())
                        .font(.hearthUI(max(7, width * 0.062), weight: .semibold))
                        .tracking(0.8)
                        .lineLimit(2)
                        .minimumScaleFactor(0.7)
                }
            }
            .foregroundStyle(palette.ink)
            .padding(inset)
        }
        .accessibilityHidden(true)
    }
}

struct CoverLiftStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        let lifted = configuration.isPressed && !reduceMotion
        configuration.label
            .scaleEffect(lifted ? 1.035 : 1, anchor: .bottom)
            .rotation3DEffect(.degrees(lifted ? -7 : 0), axis: (x: 1, y: 0, z: 0), anchor: .bottom, perspective: 0.6)
            .offset(y: lifted ? -4 : 0)
            .opacity(configuration.isPressed && reduceMotion ? 0.85 : 1)
            .animation(lifted ? .snappy(duration: 0.2) : .snappy(duration: 0.14), value: configuration.isPressed)
    }
}

extension EnvironmentValues {
    @Entry var coverTransitionNamespace: Namespace.ID? = nil
}

extension View {
    func coverTransitionSource(_ id: String, corner: CGFloat = Hearth.radiusCover) -> some View {
        modifier(CoverTransitionSource(id: id, corner: corner))
    }

    func coverTransitionDestination(_ id: String) -> some View {
        modifier(CoverTransitionDestination(id: id))
    }
}

private struct CoverTransitionSource: ViewModifier {
    let id: String
    let corner: CGFloat

    @Environment(\.coverTransitionNamespace) private var namespace

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *), let namespace {
            content.matchedTransitionSource(id: id, in: namespace) { source in
                source.clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
            }
        } else {
            content
        }
    }
}

private struct CoverTransitionDestination: ViewModifier {
    let id: String

    @Environment(\.coverTransitionNamespace) private var namespace
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *), let namespace, !reduceMotion {
            content.navigationTransition(.zoom(sourceID: id, in: namespace))
        } else {
            content
        }
    }
}
#endif
