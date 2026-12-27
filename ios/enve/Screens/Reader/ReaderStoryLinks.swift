#if os(iOS)
@preconcurrency import ReadiumShared
import SwiftUI

struct ReaderStoryLinks: View {
    let model: ClassicReaderModel
    let hideFutureTitles: Bool
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var sections: [WebStoryLinkSection]?
    @State private var illustration: ReaderIllustration?
    @State private var unavailable = false
    @State private var includeLater = false

    static func index(in publication: Publication?) -> ReadiumShared.Link? {
        publication?.resources.first { WebStoryEPUBChapter.matches($0.href, "OEBPS/links.xhtml") }
    }

    var body: some View {
        NavigationStack {
            Group {
                if let sections {
                    let visible = visibleSections(sections)
                    List {
                        if !hideFutureTitles {
                            Toggle("Include later chapters", isOn: $includeLater)
                                .tint(hearth.ember)
                                .listRowBackground(hearth.bgElevated)
                        }
                        if visible.isEmpty {
                            Text("No links here yet")
                                .foregroundStyle(hearth.textSecondary)
                                .listRowBackground(hearth.bgElevated)
                        }
                        ForEach(visible.indices, id: \.self) { index in
                            let section = visible[index]
                            Section {
                                ForEach(section.links, id: \.url) { link in
                                    row(link)
                                }
                                .listRowBackground(hearth.bgElevated)
                            } header: {
                                Button {
                                    guard let chapter = model.readerPublication?.readingOrder.first(where: {
                                        WebStoryEPUBChapter.matches($0.href, "OEBPS/" + section.href)
                                    }) else { return }
                                    Task { await model.navigateTo(link: chapter) }
                                    dismiss()
                                } label: {
                                    Label(section.title, systemImage: "book")
                                }
                                .textCase(nil)
                                .foregroundStyle(hearth.ember)
                                .accessibilityHint("Go to this chapter")
                            }
                        }
                    }
                    .scrollContentBackground(.hidden)
                } else {
                    ProgressView().tint(hearth.ember)
                }
            }
            .background(hearth.bg)
            .navigationTitle("Links and media")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .task { sections = await readIndex() }
        .fullScreenCover(item: $illustration) { image in
            ReaderImageViewer(illustration: image, backdrop: model.effectiveAppearance.theme == .eink ? .white : .black) {
                illustration = nil
            }
        }
        .alert("Image unavailable", isPresented: $unavailable) { Button("OK") {} }
    }

    @ViewBuilder
    private func row(_ link: WebStoryLink) -> some View {
        if let path = link.offline {
            Button {
                Task {
                    let reference = ReaderIllustrationReference(href: "OEBPS/" + path, alt: link.label, caption: nil)
                    illustration = await model.loadIllustration(reference)
                    unavailable = illustration == nil
                }
            } label: {
                label(link, detail: "Saved offline", symbol: "arrow.up.left.and.arrow.down.right")
            }
        } else {
            SwiftUI.Link(destination: link.url) {
                label(link, detail: link.url.host ?? link.url.absoluteString, symbol: "arrow.up.right")
            }
        }
    }

    private func label(_ link: WebStoryLink, detail: String, symbol: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: link.symbol).foregroundStyle(hearth.ember).frame(width: 24)
            VStack(alignment: .leading, spacing: 4) {
                Text(link.label).font(.hearthBody).foregroundStyle(hearth.text)
                Text(detail).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
            }
            Spacer()
            Image(systemName: symbol).font(.hearthCaption).foregroundStyle(hearth.textTertiary)
        }
        .frame(minHeight: 44)
        .multilineTextAlignment(.leading)
    }

    private func readIndex() async -> [WebStoryLinkSection] {
        guard let publication = model.readerPublication, let link = Self.index(in: publication),
            let resource = publication.get(link),
            let data = try? await resource.read(range: 0..<UInt64(WebStoryLinks.maxIndexBytes + 1)).get() else { return [] }
        return await Task.detached(priority: .userInitiated) { WebStoryLinks.index(data) }.value
    }

    private func visibleSections(_ all: [WebStoryLinkSection]) -> [WebStoryLinkSection] {
        guard let publication = model.readerPublication else { return [] }
        let limit = includeLater && !hideFutureTitles ? publication.readingOrder.count : (model.currentChapterIndex ?? 0) + 1
        let visible = Set(publication.readingOrder.prefix(limit).map { $0.href })
        return all.filter { visible.contains($0.href) || visible.contains("OEBPS/" + $0.href) }
    }
}
#endif
