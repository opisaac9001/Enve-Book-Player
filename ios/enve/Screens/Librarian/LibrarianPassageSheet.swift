#if os(iOS)
import SwiftUI

struct LibrarianPassageSheet: View {
    let bookTitle: String
    let excerpt: String
    let onOpenInBook: () -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Source passage")
                        .font(.hearthDisplay(24, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .accessibilityAddTraits(.isHeader)
                    Text(bookTitle)
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(2)
                }
                Spacer(minLength: 8)
                GlyphButton(systemImage: "xmark", label: "Close passage preview") { dismiss() }
                    .accessibilityHint("Return to the Librarian conversation")
            }
            ScrollView {
                Text(excerpt)
                    .font(.hearthDisplay(19))
                    .foregroundStyle(hearth.text)
                    .lineSpacing(5)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            QuietButton(title: "Open in book", systemImage: "arrow.up.right") {
                onOpenInBook()
                dismiss()
            }
            .accessibilityHint("Leave the Librarian and go to this passage")
        }
        .padding(.horizontal, 24)
        .padding(.top, 26)
        .padding(.bottom, 16)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
}
#endif
