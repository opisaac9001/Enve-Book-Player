import PDFKit
import SwiftUI

struct PlayerCompanionSheet: View {
    typealias Document = EnveLibraryProvider.CompanionDocument

    let book: Book
    let provider: EnveLibraryProvider
    let tint: Color
    var store: CompanionPDFPositionStore = .shared

    @Environment(\.hearth) private var hearth
    @State private var documents: [Document]?
    @State private var listError: String?
    @State private var opening: Document.ID?
    @State private var openError: String?
    @State private var opened: OpenedCompanion?

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("Companion PDFs")
                .navigationBarTitleDisplayMode(.inline)
                .navigationDestination(item: $opened) { companion in
                    CompanionPDFReader(companion: companion, connection: provider.connection, store: store, background: hearth.bgSunken)
                        .navigationTitle(companion.document.title)
                        .navigationBarTitleDisplayMode(.inline)
                        .ignoresSafeArea(edges: .bottom)
                }
        }
        .task(id: book.uniqueId) { await loadDocuments() }
        .alert("Couldn't open this PDF", isPresented: Binding(get: { openError != nil }, set: { if !$0 { openError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(openError ?? "")
        }
    }

    @ViewBuilder
    private var content: some View {
        if let documents, documents.isEmpty {
            ContentUnavailableView("No companion PDFs", systemImage: "doc.richtext",
                description: Text("Companion PDFs added to this audiobook in Enve Library appear here."))
        } else if let documents {
            List(documents) { document in
                Button {
                    Task { await open(document) }
                } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "doc.richtext")
                            .foregroundStyle(tint)
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(document.title)
                                .font(.hearthUI(16, weight: .medium))
                                .foregroundStyle(hearth.text)
                            if !document.version.isEmpty {
                                Text(document.version)
                                    .font(.hearthUI(13))
                                    .foregroundStyle(hearth.textSecondary)
                            }
                        }
                        Spacer(minLength: 0)
                        if opening == document.id { ProgressView() }
                    }
                    .contentShape(Rectangle())
                }
                .disabled(opening != nil)
                .listRowBackground(hearth.bgElevated)
                .accessibilityHint("Opens while playback continues")
            }
            .scrollContentBackground(.hidden)
        } else if let listError {
            ContentUnavailableView {
                Label("Couldn't load companions", systemImage: "exclamationmark.triangle")
            } description: {
                Text(listError)
            } actions: {
                Button("Try Again") { Task { await loadDocuments() } }
            }
        } else {
            ProgressView()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func loadDocuments() async {
        documents = nil
        listError = nil
        do {
            let loaded = try await provider.companionDocuments(for: book)
            guard !Task.isCancelled else { return }
            documents = loaded
        } catch {
            guard !Task.isCancelled else { return }
            listError = error.localizedDescription
        }
    }

    private func open(_ document: Document) async {
        opening = document.id
        defer { opening = nil }
        do {
            let data = try await provider.companionPDF(document)
            guard let pdf = PDFDocument(data: data), pdf.pageCount > 0 else { throw ProviderError.invalidResponse }
            opened = OpenedCompanion(document: document, pdf: pdf)
        } catch {
            openError = error.localizedDescription
        }
    }
}

private struct OpenedCompanion: Hashable, Identifiable {
    let document: EnveLibraryProvider.CompanionDocument
    let pdf: PDFDocument

    var id: String { document.id }
    static func == (lhs: Self, rhs: Self) -> Bool { lhs.document == rhs.document && lhs.pdf === rhs.pdf }
    func hash(into hasher: inout Hasher) { hasher.combine(document) }
}

private struct CompanionPDFReader: UIViewRepresentable {
    let companion: OpenedCompanion
    let connection: ServerConnection
    let store: CompanionPDFPositionStore
    let background: Color

    func makeCoordinator() -> Coordinator {
        Coordinator(companion: companion, connection: connection, store: store)
    }

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.displayMode = .singlePageContinuous
        view.displayDirection = .vertical
        view.autoScales = true
        view.backgroundColor = UIColor(background)
        view.document = companion.pdf
        context.coordinator.attach(view)
        return view
    }

    func updateUIView(_ view: PDFView, context: Context) {
        view.backgroundColor = UIColor(background)
    }

    static func dismantleUIView(_ view: PDFView, coordinator: Coordinator) {
        coordinator.persist()
        coordinator.detach()
    }

    final class Coordinator {
        private let companion: OpenedCompanion
        private let connection: ServerConnection
        private let store: CompanionPDFPositionStore
        private weak var view: PDFView?
        private var observers: [NSObjectProtocol] = []
        private var isRestoring = true

        init(companion: OpenedCompanion, connection: ServerConnection, store: CompanionPDFPositionStore) {
            self.companion = companion
            self.connection = connection
            self.store = store
        }

        func attach(_ view: PDFView) {
            self.view = view
            let saved = store.position(connection: connection, document: companion.document)
            // PDFView establishes its fitted scale during the first layout pass; restoring earlier is overwritten.
            DispatchQueue.main.async { [weak self, weak view] in
                guard let self, let view, let document = view.document else { return }
                if let saved, let page = document.page(at: min(saved.pageIndex, document.pageCount - 1)) {
                    view.scaleFactor = min(max(saved.scale, view.minScaleFactor), view.maxScaleFactor)
                    view.go(to: page)
                }
                isRestoring = false
            }
            // Zoom alone is saved when the reader closes, avoiding a write per pinch frame.
            observers = [
                NotificationCenter.default.addObserver(forName: .PDFViewPageChanged, object: view, queue: .main) { [weak self] _ in
                    MainActor.assumeIsolated { self?.persist() }
                },
            ]
        }

        func persist() {
            guard !isRestoring, let view, let document = view.document, let page = view.currentPage else { return }
            let index = document.index(for: page)
            guard index != NSNotFound else { return }
            store.save(
                .init(pageIndex: index, scale: Double(view.scaleFactor), updatedAt: Date()),
                connection: connection, document: companion.document
            )
        }

        func detach() {
            for observer in observers { NotificationCenter.default.removeObserver(observer) }
            observers = []
        }
    }
}
