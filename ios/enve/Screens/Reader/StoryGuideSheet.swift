#if os(iOS)
import ReadiumShared
import SwiftUI

struct StoryGuideSheet: View {
    let context: LibrarianReadingContext
    let chapters: [ClassicTOCEntry]
    let open: (Locator) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var guide: StoryGuide?
    @State private var exploring = false
    @State private var loading = true

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Overline("Story Guide", color: hearth.ember)
                Spacer()
                GlyphButton(systemImage: "xmark", label: "Close Story Guide") { dismiss() }
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text(context.selectedName ?? "")
                        .font(.hearthDisplay(26, weight: .semibold))
                        .accessibilityAddTraits(.isHeader)
                    if let guide, !guide.sections.isEmpty {
                        Button("Explore the encyclopedia") { exploring = true }
                            .foregroundStyle(hearth.ember)
                    }
                    if loading {
                        ProgressView("Checking earlier passages on this device…")
                    } else if let guide, guide.count > 0 {
                        Text(guide.count == 1 ? "\(guide.kind) · 1 earlier mention" : "\(guide.kind) · \(guide.count) earlier mentions")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.textSecondary)
                        if guide.previousSectionsOnly {
                            Text("Only earlier sections are included.")
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                        }
                        if let first = guide.mentions.first {
                            Overline("First mention")
                            passage(first)
                        }
                        if guide.mentions.count > 1 {
                            Overline("Recent passages")
                            ForEach(guide.mentions.indices.dropFirst().reversed(), id: \.self) { index in
                                passage(guide.mentions[index])
                            }
                        }
                    } else if let guide {
                        Text(guide.previousSectionsOnly ? "No matches found in earlier sections." : "No earlier mentions found before this selection.")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.textSecondary)
                    } else {
                        Text("Couldn’t locate this selection in the book.")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.textSecondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.bottom, 20)
            }
        }
        .foregroundStyle(hearth.text)
        .padding(.horizontal, 24)
        .padding(.top, 20)
        .sheet(isPresented: $exploring) {
            if let guide { StoryEncyclopediaSheet(sections: guide.sections, initialQuery: context.selectedName ?? "") }
        }
        .task {
            guide = try? await context.storyGuide(chapters: chapters)
            loading = false
        }
    }

    private func passage(_ mention: StoryGuide.Mention) -> some View {
        Button {
            dismiss()
            open(mention.locator)
        } label: {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(mention.chapter)
                    Spacer()
                    Image(systemName: "arrow.up.right").accessibilityHidden(true)
                }
                .foregroundStyle(hearth.ember)
                .font(.hearthCaption)
                Text(mention.excerpt)
                    .font(.hearthDisplay(18, weight: .regular))
                    .lineSpacing(4)
                    .multilineTextAlignment(.leading)
            }
            .padding(16)
            .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusCover))
        }
        .buttonStyle(PressableStyle())
        .accessibilityHint("Open passage in book")
    }
}
#endif
