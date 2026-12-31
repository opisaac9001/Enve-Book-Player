#if os(iOS)
import SwiftUI

struct BookshelfSeriesSheet: View {
    let box: BookshelfSeries
    @State private var selected: Book?
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var style = Style.spines

    private enum Style: String, CaseIterable {
        case spines = "Spines"
        case covers = "Covers"
        case list = "List"
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                Text("\(box.finished) of \(box.volumes.count) finished")
                    .foregroundStyle(hearth.textSecondary)
                Picker("Show series as", selection: $style) {
                    ForEach(Style.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }
                .pickerStyle(.segmented)
                if let next = box.next {
                    Button { selected = next } label: {
                        Label("Next up · \(next.title)", systemImage: "arrow.right.circle.fill")
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .buttonStyle(.bordered)
                }
                ScrollViewReader { proxy in
                    Group {
                        if style == .list {
                            ScrollView {
                                LazyVStack(alignment: .leading, spacing: 8) { volumes }
                            }
                        } else {
                            ScrollView(.horizontal) {
                                LazyHStack(alignment: .bottom, spacing: 6) { volumes }
                            }
                            .fixedSize(horizontal: false, vertical: true)
                            ShelfLedge()
                        }
                    }
                    .id(style)
                    .onAppear {
                        if let next = box.next { proxy.scrollTo(next.uniqueId, anchor: .center) }
                    }
                }
                Spacer(minLength: 0)
            }
            .padding()
            .background(hearth.bg.ignoresSafeArea())
            .navigationTitle(box.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
            .navigationDestination(isPresented: Binding(
                get: { selected != nil },
                set: { if !$0 { selected = nil } }
            )) {
                if let selected { BookDetailScreen(book: selected) }
            }
        }
        .tint(hearth.ember)
    }

    private var volumes: some View {
        ForEach(box.volumes, id: \.uniqueId) { book in
            let number = book.comicMetadata?.issueLabel ?? book.seriesInfo?.sequence ?? "–"
            let label = [number, book.title, book.ebookFormat ?? book.mediaType.rawValue,
                         book.isFinished ? "Finished" : nil, book.comicMetadata?.section == .specials ? "Special" : nil]
                .compactMap { $0 }.joined(separator: " · ")
            Button { selected = book } label: {
                switch style {
                case .list:
                    HStack {
                        Text(label).multilineTextAlignment(.leading)
                        Spacer()
                        Image(systemName: "chevron.right")
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                case .covers:
                    VStack {
                        ShelfCoverCell(book: book, width: 104, cellRatio: nil)
                        Text(label).font(.caption).lineLimit(3)
                    }.frame(width: 112)
                case .spines:
                    let palette = DesignedCoverPalette(seed: book.stableId)
                    VStack {
                        Text(number).lineLimit(1).minimumScaleFactor(0.5)
                        Text(book.title).lineLimit(1)
                            .frame(width: 112, height: 28).rotationEffect(.degrees(90))
                            .frame(width: 28, height: 112)
                        Image(systemName: book.isFinished ? "checkmark.circle.fill" : "book.closed")
                    }
                    .font(.hearthDisplay(14, weight: .semibold))
                    .foregroundStyle(palette.ink)
                    .frame(width: 44, height: 192)
                    .background(LinearGradient(colors: [palette.deep, palette.base, palette.deep],
                                               startPoint: .leading, endPoint: .trailing), in: RoundedRectangle(cornerRadius: 4))
                }
            }
            .buttonStyle(.plain)
            .accessibilityLabel(label)
            .id(book.uniqueId)
        }
    }
}


struct BookshelfSlipcase: View {
    let box: BookshelfSeries
    let width: CGFloat
    let height: CGFloat
    let faceOut: Bool
    @State private var expanded = false

    var body: some View {
        let palette = DesignedCoverPalette(seed: box.title)
        Button { expanded = true } label: {
            VStack(spacing: 4) {
                if faceOut, let book = box.next ?? box.volumes.first {
                    ShelfCoverCell(book: book, width: min(width - 12, height * 0.46), cellRatio: 1.25, showsProgress: false)
                    Text(box.title).lineLimit(1)
                } else {
                    Image(systemName: "books.vertical.fill")
                    Text(box.title).lineLimit(1)
                        .frame(width: height - 62, height: 20).rotationEffect(.degrees(90))
                        .frame(width: 20, height: height - 62)
                }
                Text("\(box.volumes.count)").monospacedDigit()
                ProgressView(value: Double(box.finished), total: Double(box.volumes.count))
                    .tint(palette.ink).padding(.horizontal, 4)
            }
            .font(.hearthDisplay(12, weight: .semibold))
            .foregroundStyle(palette.ink)
            .frame(width: width, height: height)
            .background(LinearGradient(colors: [palette.deep, palette.base, palette.deep],
                                       startPoint: .leading, endPoint: .trailing), in: RoundedRectangle(cornerRadius: 4))
            .overlay(RoundedRectangle(cornerRadius: 4).inset(by: 2).stroke(palette.ink.opacity(0.5)))
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(box.title), series, \(box.finished) of \(box.volumes.count) finished")
        .sheet(isPresented: $expanded) {
            BookshelfSeriesSheet(box: box).enveEnvironment()
        }
    }
}
#endif
