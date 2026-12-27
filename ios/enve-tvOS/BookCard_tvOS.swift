import SwiftUI

struct BookRoute_tvOS: Identifiable, Hashable {
    let book: Book
    var id: String { book.stableId }

    static func == (lhs: BookRoute_tvOS, rhs: BookRoute_tvOS) -> Bool {
        lhs.book.stableId == rhs.book.stableId
    }

    func hash(into hasher: inout Hasher) {
        hasher.combine(book.stableId)
    }
}

extension Book {
    var tvFormat: String {
        if epub3Features?.hasMediaOverlay == true || readAloudSourceStableId != nil { return "Read Along" }
        switch mediaType {
        case .audiobook: return "Audiobook"
        case .podcast: return "Podcast"
        case .ebook: return ebookFormat?.uppercased() ?? "Ebook"
        }
    }
}

struct TVBookArt: View {
    let book: Book
    @Environment(\.hearth) private var hearth

    @State private var artwork: UIImage?

    var body: some View {
        ZStack {
            if let artwork {
                Image(uiImage: artwork).resizable().scaledToFit()
            } else {
                LinearGradient(colors: [hearth.bgElevated, hearth.bgSunken], startPoint: .topLeading, endPoint: .bottomTrailing)
                VStack(spacing: 16) {
                    Image(systemName: book.mediaType == .ebook ? "book.closed" : "headphones")
                        .font(.title2)
                        .foregroundStyle(hearth.ember)
                    Text(book.title)
                        .font(.hearthDisplay(30))
                        .lineLimit(4)
                        .minimumScaleFactor(0.75)
                        .foregroundStyle(hearth.text)
                        .multilineTextAlignment(.center)
                }
                .padding(18)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(hearth.bgSunken)
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .accessibilityHidden(true)
        .task(id: book.coverURL) {
            let image = await CachedAsyncCoverImage.artwork(for: book, profile: .owner)
            if !Task.isCancelled { artwork = image }
        }
    }
}

struct BookCard_tvOS: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @FocusState private var isFocused: Bool
    let book: Book
    var width: CGFloat = 240
    var preview: ((Book) -> Void)?
    let onSelect: () -> Void

    var body: some View {
        Button(action: onSelect) {
            VStack(alignment: .leading, spacing: 12) {
                TVBookArt(book: book)
                    .frame(width: width, height: width * 1.15)
                    .overlay(alignment: .bottom) {
                        if book.progressPercentage > 0 {
                            ProgressView(value: min(1, book.progressPercentage))
                                .tint(hearth.ember)
                                .padding(10)
                        }
                    }
                    .overlay {
                        RoundedRectangle(cornerRadius: 14)
                            .stroke(isFocused ? hearth.text : hearth.hairline, lineWidth: isFocused ? 7 : 1)
                    }
                VStack(alignment: .leading, spacing: 4) {
                    Text(book.title)
                        .font(.system(size: 27, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2, reservesSpace: true)
                    Text(book.author ?? book.tvFormat)
                        .font(.system(size: 23))
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(1, reservesSpace: true)
                }
                .frame(width: width, alignment: .leading)
                .multilineTextAlignment(.leading)
            }
            .scaleEffect(isFocused && !reduceMotion ? 1.05 : 1)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.14), value: isFocused)
        }
        .buttonStyle(TVSurfaceButtonStyle())
        .focused($isFocused)
        .accessibilityValue(book.tvFormat)
        .task(id: isFocused) {
            guard isFocused, let preview else { return }
            try? await Task.sleep(for: .milliseconds(140))
            if !Task.isCancelled { preview(book) }
        }
    }
}
