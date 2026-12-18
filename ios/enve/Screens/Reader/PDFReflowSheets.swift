#if os(iOS)
import SwiftUI
import UIKit

struct PDFReflowSampleSheet: View {
    let session: PDFReflowSession
    let pageLabel: (Int) -> String
    let onCleanup: (Int) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    Text("Two representative pages are converted first so you can check the result before processing the whole document.")
                        .font(.hearthUI(15))
                        .foregroundStyle(hearth.textSecondary)
                    findings
                    if session.isSampling, session.sample.isEmpty {
                        HStack(spacing: 10) {
                            ProgressView().tint(hearth.ember)
                            Text("Converting sample pages…")
                                .font(.hearthUI(15))
                                .foregroundStyle(hearth.textSecondary)
                        }
                    }
                    ForEach(session.sample, id: \.index) { page in
                        samplePage(page)
                    }
                }
                .padding(20)
            }
            .background(hearth.bg.ignoresSafeArea())
            .navigationTitle("Sample Pages")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Read Now") {
                        session.markSampleReviewed()
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Convert All") {
                        session.markSampleReviewed()
                        session.convertAll()
                        dismiss()
                    }
                    .disabled(session.sample.isEmpty)
                }
            }
            .tint(hearth.ember)
        }
        .task { await session.runSample() }
    }

    private var findings: some View {
        let ocrPages = session.scan?.pagesNeedingOCR ?? []
        let flags = Set(session.sample.flatMap(\.flags))
        return VStack(alignment: .leading, spacing: 10) {
            if !ocrPages.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    finding(
                        ocrPages.count == 1 ? "1 page has no selectable text and needs text recognition." : "\(ocrPages.count) pages have no selectable text and need text recognition.",
                        systemImage: "text.viewfinder",
                        color: hearth.statusWarn
                    )
                    Button("Review Scanned Pages") { onCleanup(ocrPages[0]) }
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.ember)
                }
            }
            if flags.contains(.columnOrderUncertain) {
                finding("The column order on a sample page couldn't be confirmed. Pages like it keep their original layout.", systemImage: "rectangle.split.2x1", color: hearth.statusWarn)
            }
            if flags.contains(.sparseText) {
                finding("A sample page has very little text. Compare it with the original.", systemImage: "text.badge.xmark", color: hearth.statusWarn)
            }
            if flags.contains(.complexContent) {
                finding("Tables, equations and figures are kept as zoomable crops of the original.", systemImage: "photo.on.rectangle", color: hearth.textSecondary)
            }
            if !session.sample.isEmpty, ocrPages.isEmpty, flags.isDisjoint(with: [.columnOrderUncertain, .sparseText]) {
                finding("The sample pages converted cleanly.", systemImage: "checkmark.circle", color: hearth.statusOK)
            }
        }
    }

    private func finding(_ text: String, systemImage: String, color: Color) -> some View {
        Label {
            Text(text).foregroundStyle(hearth.text)
        } icon: {
            Image(systemName: systemImage).foregroundStyle(color)
        }
        .font(.hearthUI(15))
    }

    private func samplePage(_ page: PDFReflowPage) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Page \(pageLabel(page.index))")
            if page.blocks.isEmpty {
                Text("This page has no text or images.")
                    .font(.hearthUI(15))
                    .foregroundStyle(hearth.textSecondary)
            }
            ForEach(Array(page.blocks.prefix(6).enumerated()), id: \.offset) { _, block in
                PDFReflowBlockView(block: block, fontScale: 0.85, highlights: [], imageURL: { session.imageURL(for: $0) })
            }
            if page.blocks.count > 6 {
                Text("\(page.blocks.count - 6) more sections on this page")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
            }
        }
        .padding(16)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
    }
}

struct PDFReflowConversionSheet: View {
    let session: PDFReflowSession
    let pageLabel: (Int) -> String

    @State private var confirmsDeletion = false
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    var body: some View {
        NavigationStack {
            List {
                Section {
                    LabeledContent("Pages ready", value: "\(session.convertedPages.count) of \(session.pageCount)")
                    ProgressView(value: session.convertedFraction)
                        .tint(hearth.ember)
                        .accessibilityLabel("Conversion progress")
                    if session.isConvertingAll {
                        Button("Cancel Conversion") { session.cancelConversion() }
                    } else {
                        Button("Convert Whole Document") { session.convertAll() }
                    }
                } footer: {
                    Text("Pages are converted one at a time, and background conversion pauses while you move through the original. The original PDF stays available throughout.")
                }
                if !session.failures.isEmpty {
                    Section("Failed Pages") {
                        ForEach(session.failures.keys.sorted(), id: \.self) { page in
                            LabeledContent("Page \(pageLabel(page))", value: session.failures[page] ?? "")
                        }
                        Button("Retry Failed Pages") { session.retryFailures() }
                    }
                }
                Section {
                    LabeledContent("Space used", value: ByteCountFormatter.string(fromByteCount: session.storageBytes, countStyle: .file))
                    Button("Delete Converted Files", role: .destructive) { confirmsDeletion = true }
                        .disabled(session.storageBytes == 0)
                } footer: {
                    Text("Converted text and image crops are kept in this profile's cache. Deleting them never changes the original PDF.")
                }
            }
            .scrollContentBackground(.hidden)
            .background(hearth.bg.ignoresSafeArea())
            .navigationTitle("Conversion")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .confirmationDialog("Delete converted files?", isPresented: $confirmsDeletion, titleVisibility: .visible) {
                Button("Delete", role: .destructive) {
                    Task { await session.removeDerivedFiles() }
                }
            } message: {
                Text("Pages will be converted again as you read.")
            }
            .tint(hearth.ember)
        }
        .task { await session.refreshStorage() }
    }
}

struct PDFReflowCleanupSheet: View {
    private struct PreviewKey: Equatable {
        var page: Int
        var cleanup: PDFReflowCleanup
    }

    let session: PDFReflowSession
    let pageLabel: (Int) -> String

    @State private var firstPage: Int
    @State private var lastPage: Int
    @State private var previewPage: Int
    @State private var cleanup: PDFReflowCleanup
    @State private var originalImage: UIImage?
    @State private var cleanedImage: UIImage?
    @State private var skewDegrees = 0.0
    @State private var recognizedText = ""
    @State private var previewError: String?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    init(session: PDFReflowSession, initialPage: Int, pageLabel: @escaping (Int) -> String) {
        self.session = session
        self.pageLabel = pageLabel
        let page = min(max(initialPage, 0), max(session.pageCount - 1, 0))
        _firstPage = State(initialValue: page)
        _lastPage = State(initialValue: page)
        _previewPage = State(initialValue: page)
        let current = session.cleanup(for: page)
        _cleanup = State(initialValue: current.isEmpty ? PDFReflowCleanup(deskew: true, trimMargins: true, recognizeText: true) : current)
    }

    private var lastIndex: Int { max(session.pageCount - 1, 0) }

    var body: some View {
        NavigationStack {
            Form {
                Section("Pages") {
                    Stepper("From page \(pageLabel(firstPage))", value: $firstPage, in: 0...lastIndex)
                    Stepper("To page \(pageLabel(lastPage))", value: $lastPage, in: firstPage...lastIndex)
                }
                Section {
                    Toggle("Straighten", isOn: $cleanup.deskew)
                    Toggle("Trim margins", isOn: $cleanup.trimMargins)
                    Toggle("Recognize text", isOn: $cleanup.recognizeText)
                } footer: {
                    Text("Clean-up changes only the converted copy of scanned pages. The original PDF is never modified.")
                }
                Section("Preview") {
                    if firstPage < lastPage {
                        Stepper("Preview page \(pageLabel(previewPage))", value: $previewPage, in: firstPage...lastPage)
                    }
                    previewContent
                }
            }
            .scrollContentBackground(.hidden)
            .background(hearth.bg.ignoresSafeArea())
            .navigationTitle("Clean Up Scans")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Apply") {
                        session.applyCleanup(cleanup, to: firstPage...lastPage)
                        dismiss()
                    }
                }
            }
            .tint(hearth.ember)
        }
        .onChange(of: firstPage) { _, first in
            lastPage = max(lastPage, first)
            previewPage = min(max(previewPage, first), lastPage)
        }
        .onChange(of: lastPage) { _, last in
            previewPage = min(max(previewPage, firstPage), last)
        }
        .task(id: PreviewKey(page: previewPage, cleanup: cleanup)) {
            await loadPreview()
        }
    }

    @ViewBuilder
    private var previewContent: some View {
        if let originalImage, let cleanedImage {
            HStack(alignment: .top, spacing: 12) {
                previewColumn("Original", image: originalImage)
                previewColumn("Cleaned", image: cleanedImage)
            }
            if abs(skewDegrees) >= 0.2 {
                Text(String(format: "Straightened by %.1f°", skewDegrees))
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            if cleanup.recognizeText {
                Text(recognizedText.isEmpty ? "No text was recognized on this page." : recognizedText)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(10)
                    .textSelection(.enabled)
            }
        } else if let previewError {
            Label(previewError, systemImage: "exclamationmark.triangle")
                .font(.hearthUI(15))
                .foregroundStyle(hearth.statusWarn)
        } else {
            HStack(spacing: 10) {
                ProgressView().tint(hearth.ember)
                Text("Preparing preview…")
                    .font(.hearthUI(15))
                    .foregroundStyle(hearth.textSecondary)
            }
        }
    }

    private func previewColumn(_ title: String, image: UIImage) -> some View {
        VStack(spacing: 6) {
            Image(uiImage: image)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                .accessibilityLabel("\(title) page \(pageLabel(previewPage))")
            Text(title)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .frame(maxWidth: .infinity)
    }

    private func loadPreview() async {
        previewError = nil
        do {
            let preview = try await session.cleanupPreview(page: previewPage, cleanup: cleanup)
            originalImage = UIImage(data: preview.original)
            cleanedImage = UIImage(data: preview.cleaned)
            skewDegrees = preview.skewDegrees
            recognizedText = preview.recognizedText
        } catch is CancellationError {
        } catch {
            originalImage = nil
            cleanedImage = nil
            previewError = error.localizedDescription
        }
    }
}

struct PDFReflowMarksSheet: View {
    let session: PDFReflowSession
    let results: [PDFReflowMarkResult]
    let pageLabel: (Int) -> String
    let onShowOriginal: (Int) -> Void
    let onShowInText: (PDFReflowAnchor) -> Void
    let onEditNote: (String) -> Void
    let onRemove: (String) -> Void

    @State private var pendingRemoval: PDFReflowMarkResult?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    private var matched: [PDFReflowMarkResult] {
        results.filter { if case .matched = $0.status { return true }; return false }
    }

    private var uncertain: [PDFReflowMarkResult] {
        results.filter {
            switch $0.status {
            case .ambiguous, .unmatched: true
            case .matched, .pending: false
            }
        }
    }

    private var pending: [PDFReflowMarkResult] {
        results.filter { $0.status == .pending }
    }

    var body: some View {
        let needsReview = uncertain.filter { !session.reviewedMarkIDs.contains($0.id) }
        let reviewed = uncertain.filter { session.reviewedMarkIDs.contains($0.id) }
        NavigationStack {
            List {
                Section {
                    LabeledContent("Matched", value: "\(matched.count)")
                    LabeledContent("Ambiguous", value: "\(results.filter { if case .ambiguous = $0.status { return true }; return false }.count)")
                    LabeledContent("Unmatched", value: "\(results.filter { $0.status == .unmatched }.count)")
                    LabeledContent("Pages not yet converted", value: "\(pending.count)")
                } footer: {
                    Text("Marks stay on the original PDF. Matched marks are shown in both views; uncertain ones are listed here until you choose where they belong or mark them reviewed.")
                }
                if !needsReview.isEmpty {
                    Section("Needs Review") {
                        ForEach(needsReview) { result in
                            row(result, reviewable: true)
                        }
                    }
                }
                if !matched.isEmpty {
                    Section("Matched") {
                        ForEach(matched) { result in
                            row(result, reviewable: false)
                        }
                    }
                }
                if !pending.isEmpty {
                    Section("Not Yet Converted") {
                        ForEach(pending) { result in
                            row(result, reviewable: false)
                        }
                    }
                }
                if !reviewed.isEmpty {
                    Section("Reviewed") {
                        ForEach(reviewed) { result in
                            row(result, reviewable: false)
                        }
                    }
                }
            }
            .confirmationDialog(
                "Delete this mark?",
                isPresented: Binding(get: { pendingRemoval != nil }, set: { if !$0 { pendingRemoval = nil } }),
                titleVisibility: .visible,
                presenting: pendingRemoval
            ) { result in
                Button("Delete", role: .destructive) { onRemove(result.id) }
            } message: { _ in
                Text("The highlight and its note are removed from the original PDF too.")
            }
            .scrollContentBackground(.hidden)
            .background(hearth.bg.ignoresSafeArea())
            .navigationTitle("Marks")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .tint(hearth.ember)
        }
    }

    private func row(_ result: PDFReflowMarkResult, reviewable: Bool) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("“\(result.mark.text)”")
                .font(.hearthUI(15))
                .foregroundStyle(hearth.text)
                .lineLimit(3)
            if let note = result.mark.note, !note.isEmpty {
                Label(note, systemImage: "note.text")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(4)
            }
            Text("Page \(pageLabel(result.mark.pageIndex)) · \(description(of: result.status))")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            HStack(spacing: 16) {
                if case .matched(let anchor) = result.status {
                    Button("Show in Text") { onShowInText(anchor) }
                }
                Button("Show Original") { onShowOriginal(result.mark.pageIndex) }
                let candidates = PDFReflowMarkMatcher.candidates(in: result.status)
                if !candidates.isEmpty {
                    Menu("Choose Location") {
                        ForEach(candidates, id: \.self) { anchor in
                            Button(candidateTitle(anchor)) { session.resolveMark(result.id, at: anchor) }
                        }
                    }
                }
                if reviewable {
                    Button("Mark Reviewed") { session.markReviewed(result.id) }
                }
            }
            .buttonStyle(.borderless)
            .font(.hearthUI(14, weight: .medium))
            .foregroundStyle(hearth.ember)
        }
        .padding(.vertical, 4)
        .swipeActions {
            Button("Delete", systemImage: "trash", role: .destructive) { pendingRemoval = result }
            Button("Note", systemImage: "note.text") { onEditNote(result.id) }
                .tint(hearth.ember)
        }
        .accessibilityElement(children: .contain)
        .accessibilityAction(named: "Edit note") { onEditNote(result.id) }
        .accessibilityAction(named: "Delete") { pendingRemoval = result }
    }

    private func candidateTitle(_ anchor: PDFReflowAnchor) -> String {
        let blocks = session.pages[anchor.page]?.blocks ?? []
        let snippet = blocks.indices.contains(anchor.block)
            ? PDFReflowLayoutAnalyzer.collapsed(blocks[anchor.block].searchableText).prefix(48)
            : nil
        return ["Page \(pageLabel(anchor.page))", snippet.map { "“\($0)…”" }].compactMap { $0 }.joined(separator: " · ")
    }

    private func description(of status: PDFReflowMarkStatus) -> String {
        switch status {
        case .matched: "Matched"
        case .ambiguous(let anchors): "Found in \(anchors.count) places"
        case .unmatched: "Not found near its page"
        case .pending: "Page not converted yet"
        }
    }
}
#endif
