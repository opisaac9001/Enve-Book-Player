#if !os(tvOS)
import SwiftUI

struct WebStoryDiscoverySection: View {
    let model: SourcesWebImportModel

    @Environment(\.hearth) private var hearth

    var body: some View {
        SourcesCard {
            Overline("Discover on Royal Road")
            Text("Use Search below to find a Royal Road title, or browse a list. Nothing loads until you choose.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { buttons }
                VStack(alignment: .leading, spacing: 10) { buttons }
            }
        }
        .disabled(model.isImporting)
    }

    @ViewBuilder
    private var buttons: some View {
        QuietButton(title: WebStoryDiscovery.trending.title, systemImage: "flame") { model.openDiscovery(.trending) }
            .accessibilityIdentifier("web-discovery-trending")
        QuietButton(title: WebStoryDiscovery.risingStars.title, systemImage: "sparkles") { model.openDiscovery(.risingStars) }
            .accessibilityIdentifier("web-discovery-rising")
    }
}

struct WebStoryChapterRangePicker: View {
    let chapters: [WebStoryChapter]
    @Binding var selection: WebStoryChapterSelection

    @Environment(\.hearth) private var hearth

    var body: some View {
        let range = selection.range(chapterCount: chapters.count)
        VStack(alignment: .leading, spacing: 8) {
            picker("First chapter", value: Binding(
                get: { range.lowerBound },
                set: { selection = WebStoryChapterSelection(first: $0, last: max($0, range.upperBound - 1)) }
            ))
            .accessibilityIdentifier("web-import-range-first")
            picker("Last chapter", value: Binding(
                get: { range.upperBound - 1 },
                set: { selection = WebStoryChapterSelection(first: min($0, range.lowerBound), last: $0) }
            ))
            .accessibilityIdentifier("web-import-range-last")
            Text("Chapters \(range.lowerBound + 1)–\(range.upperBound) of \(chapters.count). Partial imports aren’t followed for new chapters.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func picker(_ title: String, value: Binding<Int>) -> some View {
        LabeledContent {
            Picker(title, selection: value) {
                ForEach(chapters.indices, id: \.self) { index in
                    Text("\(index + 1). \(chapters[index].title)").tag(index)
                }
            }
            .pickerStyle(.menu)
            .labelsHidden()
            .tint(hearth.ember)
        } label: {
            Text(title)
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
        }
    }
}
#endif
