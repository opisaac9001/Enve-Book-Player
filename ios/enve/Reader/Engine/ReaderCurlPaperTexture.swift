#if os(iOS)
import UIKit

// A seeded fibre tile, rendered once per paper tone, that tints the reverse of a turning leaf.
@MainActor
enum ReaderCurlPaperTexture {
    private static var cache: [Bool: UIColor] = [:]

    static func pattern(darkPaper: Bool) -> UIColor {
        if let cached = cache[darkPaper] { return cached }
        let color = UIColor(patternImage: tile(darkPaper: darkPaper))
        cache[darkPaper] = color
        return color
    }

    static func tile(darkPaper: Bool, side: Int = 96) -> UIImage {
        var generator = SplitMix(seed: 0x5EED_CAFE)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        let ink = darkPaper ? UIColor.white : UIColor.black
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { context in
            let cg = context.cgContext
            for _ in 0..<(side * side / 6) {
                let x = CGFloat(generator.next() % UInt64(side))
                let y = CGFloat(generator.next() % UInt64(side))
                let alpha = 0.02 + CGFloat(generator.next() % 60) / 1000
                cg.setFillColor(ink.withAlphaComponent(alpha).cgColor)
                cg.fill(CGRect(x: x, y: y, width: 1, height: 1))
            }
            cg.setLineWidth(0.5)
            for _ in 0..<(side / 4) {
                let start = CGPoint(x: CGFloat(generator.next() % UInt64(side)), y: CGFloat(generator.next() % UInt64(side)))
                let angle = CGFloat(generator.next() % 628) / 100
                let length = 3 + CGFloat(generator.next() % 9)
                cg.setStrokeColor(ink.withAlphaComponent(0.05).cgColor)
                cg.move(to: start)
                cg.addLine(to: CGPoint(x: start.x + cos(angle) * length, y: start.y + sin(angle) * length))
                cg.strokePath()
            }
        }
    }

    private struct SplitMix {
        var state: UInt64
        init(seed: UInt64) { state = seed }

        mutating func next() -> UInt64 {
            state &+= 0x9E37_79B9_7F4A_7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            return z ^ (z >> 31)
        }
    }
}
#endif
