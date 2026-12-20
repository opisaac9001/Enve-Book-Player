import SwiftUI

struct DetailFormatsSection: View {
    let book: Book
    let counterpart: Book?
    let tint: Color
    var readingSequence: [String]?
    var editions: [Book] = []

    @Environment(\.profileSession) private var capturedSession
    private var profileSession: ProfileSession { capturedSession ?? .owner }
    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var readAloudSource: Book?

    private var members: [Book] {
        var seen = Set<String>()
        return ([book, counterpart, readAloudSource].compactMap { $0 } + editions)
            .filter { seen.insert($0.uniqueId).inserted }
            .filter { profileSession.preferences.readingEnabled || TitleFormat($0) == .audiobook }
            .sorted { TitleFormat($0) < TitleFormat($1) }
    }

    var body: some View {
        Group {
            if members.count > 1 {
                VStack(alignment: .leading, spacing: 14) {
                    ShelfHeader(title: "Formats")
                    VStack(spacing: 14) {
                        ForEach(members, id: \.uniqueId) { member in
                            row(member)
                        }
                    }
                    .padding(14)
                    .background {
                        RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                            .fill(hearth.bgElevated)
                            .overlay(
                                RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                                    .strokeBorder(hearth.hairline, lineWidth: 1)
                            )
                    }
                    .padding(.horizontal, 24)
                }
            }
        }
        .task(id: book.readAloudSourceStableId) {
            guard let stableId = book.readAloudSourceStableId else {
                readAloudSource = nil
                return
            }
            readAloudSource = await engine.library.readAloudSourceBook(stableId: stableId)
        }
    }

    private func row(_ member: Book) -> some View {
        let format = TitleFormat(member)
        let isCurrent = member.uniqueId == book.uniqueId
        let actions = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: 8))
            : AnyLayout(HStackLayout(spacing: 8))
        return VStack(alignment: .leading, spacing: 10) {
            if isCurrent {
                summary(member, format: format, isCurrent: true)
            } else {
                NavigationLink {
                    BookDetailScreen(book: member, readingSequence: readingSequence)
                } label: {
                    summary(member, format: format, isCurrent: false)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityHint("Opens this format's own details")
            }
            actions {
                Button {
                    open(member, format: format)
                } label: {
                    DetailActionLabel(title: actionTitle(format), tint: tint) {
                        Image(systemName: format == .ebook ? "book" : "play.fill")
                    }
                }
                .buttonStyle(PressableStyle())
                .accessibilityIdentifier("detail-format-\(format.rawValue)")
                if engine.library.canDownload(member) {
                    DetailDownloadButton(book: member, tint: tint, formatName: format.label.lowercased())
                }
            }
        }
    }

    private func summary(_ member: Book, format: TitleFormat, isCurrent: Bool) -> some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 9, style: .continuous)
                    .fill(isCurrent ? tint.opacity(0.16) : hearth.emberSoft)
                    .frame(width: 34, height: 34)
                Image(systemName: format.glyph)
                    .font(.hearthUI(14, weight: .semibold))
                    .foregroundStyle(isCurrent ? tint : hearth.textSecondary)
            }
            .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 7) {
                    Text(format.label)
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    if isCurrent {
                        Text("Current")
                            .font(.hearthUI(10, weight: .semibold))
                            .foregroundStyle(tint)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(tint.opacity(0.14), in: Capsule())
                    }
                }
                Text("\(sourceName(member)) · \(resumeLine(member, format: format))")
                    .font(.hearthUI(12))
                    .foregroundStyle(hearth.textTertiary)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
            }

            Spacer(minLength: 8)

            if !isCurrent {
                Image(systemName: "chevron.right")
                    .font(.hearthUI(11, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
                    .accessibilityHidden(true)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private func actionTitle(_ format: TitleFormat) -> String {
        switch format {
        case .audiobook: "Listen"
        case .ebook: "Read"
        case .readAloud: "Read along"
        }
    }

    private func open(_ member: Book, format: TitleFormat) {
        PlatformHaptics.impact(.light)
        switch format {
        case .audiobook:
            engine.playback.resumeListening(member, presentPlayer: true)
        case .ebook:
            engine.playback.openEbook(member, readingSequence: readingSequence)
        case .readAloud:
            engine.playback.play(member)
        }
    }

    private func resumeLine(_ member: Book, format: TitleFormat) -> String {
        if member.isFinished { return "Finished" }
        if format == .audiobook, let duration = member.duration, duration > 0 {
            return member.currentTime > 1 ? HearthFormat.remaining(max(duration - member.currentTime, 0)) : "Not started"
        }
        let percent = Int((member.canonicalEbookProgress * 100).rounded())
        return percent > 0 ? "\(percent)% read" : "Not started"
    }

    private func sourceName(_ member: Book) -> String {
        if let connection = engine.library.sourceConnection(for: member) { return connection.name }
        if member.source == .local { return "On this device" }
        return member.backendName ?? member.source.rawValue.capitalized
    }
}
