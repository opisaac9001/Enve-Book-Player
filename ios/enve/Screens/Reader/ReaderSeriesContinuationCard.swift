#if os(iOS)
import SwiftUI

struct ReaderSeriesContinuationCard: View {
    let plan: SeriesContinuation
    let isComic: Bool
    let tint: SwiftUI.Color
    var stop: SeriesContinuation.Stop?
    let onDismiss: () -> Void
    let onOpen: (Book) -> Void

    @Environment(\.hearth) private var hearth
    @State private var confirming = false

    private var unitName: String { isComic ? "Issue" : "Book" }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: "checkmark.seal.fill")
                    .font(.hearthUI(18, weight: .semibold))
                    .foregroundStyle(tint)
                    .frame(width: 28, height: 28)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    Overline("Finished")
                    Text(headline)
                        .font(.hearthDisplay(20, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .accessibilityAddTraits(.isHeader)
                    if let next = plan.next {
                        nextSummary(next)
                    }
                }
                Spacer(minLength: 8)
                Button(action: onDismiss) {
                    Image(systemName: "xmark")
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(hearth.textSecondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel(isComic ? "Dismiss next issue" : "Dismiss next book")
            }

            if !plan.missing.isEmpty || !plan.unavailable.isEmpty || stopNotice != nil {
                VStack(alignment: .leading, spacing: 6) {
                    if let stopNotice {
                        notice(systemImage: stopNotice.systemImage, text: stopNotice.text)
                    }
                    if !plan.missing.isEmpty {
                        notice(
                            systemImage: "square.dashed",
                            text: "Not in your library: \(plan.missing.map { "\(unitName.lowercased()) \($0)" }.joined(separator: ", "))"
                        )
                    }
                    ForEach(Array(plan.unavailable.prefix(3).enumerated()), id: \.offset) { _, entry in
                        notice(systemImage: "icloud.slash", text: "Can’t open now: \(describe(entry))")
                    }
                }
                .padding(.leading, 40)
            }

            HStack(spacing: 10) {
                if let next = plan.next {
                    EmberButton(
                        title: isComic ? "Read next issue" : "Read next",
                        systemImage: next.downloads ? "arrow.down.circle.fill" : "arrow.forward.circle.fill",
                        tint: tint
                    ) {
                        if plan.requiresConfirmation {
                            confirming = true
                        } else {
                            onOpen(next.book)
                        }
                    }
                    .disabled(isComic && !next.isOnDevice && !NetworkPolicyService.shared.isConnected)
                    .accessibilityHint(plan.requiresConfirmation ? "Asks before opening from another library or downloading" : "Opens \(next.book.title)")
                }
                QuietButton(title: plan.next == nil ? "Close" : "Not now", systemImage: plan.next == nil ? nil : "clock", action: onDismiss)
            }
        }
        .padding(18)
        .background {
            HearthChromeBackground(
                shape: .rounded(Hearth.radiusCard),
                fill: hearth.bgElevated.opacity(hearth.isInk ? 0.94 : 0.98),
                stroke: hearth.hairline,
                tint: tint,
                shadow: true
            )
        }
        .confirmationDialog(confirmationTitle, isPresented: $confirming, titleVisibility: .visible) {
            if let next = plan.next {
                Button(next.downloads ? "Download and read" : "Open from \(next.sourceName)") {
                    onOpen(next.book)
                }
            }
            Button("Not now", role: .cancel) {}
        } message: {
            Text(confirmationMessage)
        }
    }

    private var headline: String {
        if plan.next == nil { return isComic ? "The next issue isn’t available" : "The next book isn’t available" }
        return isComic ? "Read the next issue?" : "Continue the series?"
    }

    // Gaps, other libraries, downloads and unreachable issues already have their own lines and confirmation.
    private var stopNotice: (systemImage: String, text: String)? {
        guard let next = plan.next else { return nil }
        switch stop {
        case .special:
            return ("sparkles", "This one is a special, outside the numbered run.")
        case .ambiguousEdition:
            return ("square.on.square", "Your library holds more than one edition of this \(unitName.lowercased()).")
        case .requiredDownload where !next.downloads:
            return ("wifi.slash", "This \(unitName.lowercased()) isn’t downloaded, and you’re offline.")
        default:
            return nil
        }
    }

    private func nextSummary(_ next: SeriesContinuation.Step) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(next.label.map { "\(unitName) \($0) · \(next.book.title)" } ?? next.book.title)
                .font(.hearthUI(13, weight: .medium))
                .foregroundStyle(hearth.textSecondary)
                .lineLimit(2)
            Label(availability(next), systemImage: availabilityIcon(next))
                .font(.hearthCaption)
                .foregroundStyle(next.crossesSource || next.downloads ? hearth.text : hearth.textTertiary)
        }
        .accessibilityElement(children: .combine)
    }

    private func availability(_ next: SeriesContinuation.Step) -> String {
        if next.isOnDevice { return next.crossesSource ? "On this device · \(next.sourceName)" : "On this device" }
        if next.downloads { return "Downloads from \(next.sourceName) first" }
        return next.crossesSource ? "From \(next.sourceName)" : next.sourceName
    }

    private func availabilityIcon(_ next: SeriesContinuation.Step) -> String {
        if next.isOnDevice { return "iphone" }
        if next.downloads { return "arrow.down.circle" }
        return next.crossesSource ? "arrow.triangle.swap" : "cloud"
    }

    private var confirmationTitle: String {
        guard let next = plan.next else { return "" }
        return next.downloads ? "Download \(next.book.title)?" : "Open from \(next.sourceName)?"
    }

    private var confirmationMessage: String {
        guard let next = plan.next else { return "" }
        var parts: [String] = []
        if next.crossesSource {
            parts.append("This copy opens from a different library, \(next.sourceName).")
        }
        if next.downloads {
            parts.append("The file downloads to this device before it opens.")
        }
        return parts.joined(separator: " ")
    }

    private func describe(_ entry: SeriesContinuation.Unavailable) -> String {
        entry.label.map { "\(unitName.lowercased()) \($0), \(entry.title)" } ?? entry.title
    }

    private func notice(systemImage: String, text: String) -> some View {
        Label(text, systemImage: systemImage)
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }
}
#endif
