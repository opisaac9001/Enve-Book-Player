#if os(iOS)
import SwiftUI

@MainActor
@Observable
final class ReaderDeliveryModel {
    struct Volume: Identifiable, Equatable {
        let id: Int
        let title: String
        let catalogFileID: Int?
    }

    enum Phase: Equatable {
        case loading, unsupported, ready
        case failed(String)
    }

    enum Note: Equatable {
        case accepted(String)
        case problem(String)
    }

    let volumes: [Volume]
    var destinationID: Int?
    private(set) var phase = Phase.loading
    private(set) var options: ReaderDelivery.Options?
    private(set) var files: [Int: [ReaderDelivery.File]] = [:]
    private(set) var chosen: [Int: Int] = [:]
    private(set) var notes: [Int: Note] = [:]
    private(set) var loadingVolumes: Set<Int> = []
    private(set) var isSending = false
    private(set) var sendError: String?
    private(set) var requests: [ReaderDelivery.Request] = []
    private(set) var hasOlderRequests = false
    private(set) var requestsError: String?
    private(set) var isRefreshing = false
    private(set) var updatingRequest: Int?

    private let deliveries: ReaderDeliveries
    private var didPreselect = false

    init(deliveries: ReaderDeliveries, books: [Book]) {
        self.deliveries = deliveries
        var volumes: [Volume] = []
        for book in books {
            guard let id = deliveries.bookID(for: book) else { continue }
            let fileID = deliveries.catalogFileID(for: book)
            if let index = volumes.firstIndex(where: { $0.id == id }) {
                if volumes[index].catalogFileID == nil, let fileID {
                    volumes[index] = Volume(id: id, title: volumes[index].title, catalogFileID: fileID)
                }
            } else {
                volumes.append(Volume(id: id, title: book.title, catalogFileID: fileID))
            }
        }
        self.volumes = volumes
    }

    var selectedDestination: ReaderDelivery.Destination? {
        options?.destinations.first { $0.id == destinationID }
    }

    var canSelectMore: Bool { chosen.count < (options?.maximumItems ?? 0) }

    var canSend: Bool {
        options?.canSend == true && selectedDestination != nil && !chosen.isEmpty && !isSending
    }

    func load() async {
        do {
            guard let options = try await deliveries.options() else {
                phase = .unsupported
                return
            }
            apply(options)
            phase = .ready
        } catch {
            guard let message = error.readerDeliveryMessage else { return }
            if phase == .ready { requestsError = message } else { phase = .failed(message) }
            return
        }
        if !didPreselect, let first = volumes.first {
            didPreselect = true
            await toggle(first.id)
        }
        await loadRequests()
    }

    func retry() async {
        phase = .loading
        await load()
    }

    func refresh() async {
        guard !isRefreshing else { return }
        isRefreshing = true
        defer { isRefreshing = false }
        await load()
    }

    func toggle(_ volumeID: Int) async {
        notes[volumeID] = nil
        if chosen.removeValue(forKey: volumeID) != nil { return }
        guard let options, canSelectMore, !loadingVolumes.contains(volumeID),
              let volume = volumes.first(where: { $0.id == volumeID }) else { return }
        let available: [ReaderDelivery.File]
        if let known = files[volumeID] {
            available = known
        } else {
            loadingVolumes.insert(volumeID)
            defer { loadingVolumes.remove(volumeID) }
            do {
                available = try await deliveries.files(bookID: volumeID, accepting: options.formats)
            } catch {
                if let message = error.readerDeliveryMessage { notes[volumeID] = .problem(message) }
                return
            }
            guard options.formats == self.options?.formats else { return }
            files[volumeID] = available
        }
        guard canSelectMore else { return }
        guard let file = available.first(where: { $0.id == volume.catalogFileID }) ?? available.first else {
            notes[volumeID] = .problem("No file in a format this reader accepts.")
            return
        }
        chosen[volumeID] = file.id
    }

    func choose(_ fileID: Int, for volumeID: Int) {
        guard chosen[volumeID] != nil, files[volumeID]?.contains(where: { $0.id == fileID }) == true else { return }
        chosen[volumeID] = fileID
    }

    func send() async {
        guard canSend, let destination = selectedDestination else { return }
        isSending = true
        sendError = nil
        defer { isSending = false }
        let selections = volumes.compactMap { volume in
            chosen[volume.id].map { ReaderDeliveries.Selection(bookID: volume.id, fileID: $0) }
        }
        do {
            let outcomes = try await deliveries.send(selections, to: destination)
            for (selection, outcome) in zip(selections, outcomes) {
                switch outcome.status {
                case .queued:
                    notes[selection.bookID] = .accepted("Queued for \(destination.label)")
                    chosen[selection.bookID] = nil
                case .duplicate:
                    notes[selection.bookID] = .accepted("Already queued for \(destination.label)")
                    chosen[selection.bookID] = nil
                case .rejected:
                    let reason = outcome.reason?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                    notes[selection.bookID] = .problem(reason.isEmpty ? "Enve Library declined this file." : reason)
                }
            }
        } catch {
            sendError = error.readerDeliveryMessage
            return
        }
        await loadRequests()
    }

    func update(_ request: ReaderDelivery.Request, _ action: ReaderDelivery.Action) async {
        guard updatingRequest == nil else { return }
        updatingRequest = request.id
        defer { updatingRequest = nil }
        var failure: String?
        do {
            try await deliveries.update(request.id, action)
        } catch {
            failure = error.readerDeliveryMessage
        }
        await loadRequests()
        if let failure { requestsError = failure }
    }

    private func apply(_ options: ReaderDelivery.Options) {
        if let current = self.options, current.formats != options.formats {
            files = [:]
            chosen = [:]
        }
        self.options = options
        if !options.destinations.contains(where: { $0.id == destinationID }) {
            destinationID = options.destinations.count == 1 ? options.destinations[0].id : nil
        }
    }

    private func loadRequests() async {
        do {
            let page = try await deliveries.requests(bookID: volumes.count == 1 ? volumes[0].id : nil)
            requests = page.requests
            hasOlderRequests = page.hasOlder
            requestsError = nil
        } catch {
            if let message = error.readerDeliveryMessage { requestsError = message }
        }
    }
}

struct ReaderDeliveryInbox: View {
    let session: ProfileSession
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                ForEach(session.hearthRoomConnections, id: \.id) { connection in
                    if let deliveries = ReaderDeliveries(session: session, connectionID: connection.id) {
                        NavigationLink(connection.name) {
                            ReaderDeliverySheet(deliveries: deliveries, books: [])
                        }
                    }
                }
            }
            .overlay {
                if !session.hearthRoomConnections.contains(where: { ReaderDeliveries(session: session, connectionID: $0.id) != nil }) {
                    ContentUnavailableView("Connect to Enve Library", systemImage: "envelope")
                }
            }
            .navigationTitle("Reader deliveries")
            .toolbar { Button("Done") { dismiss() } }
        }
    }
}

struct ReaderDeliverySheet: View {
    @State private var model: ReaderDeliveryModel
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    init(deliveries: ReaderDeliveries, books: [Book]) {
        _model = State(initialValue: ReaderDeliveryModel(deliveries: deliveries, books: books))
    }

    var body: some View {
        NavigationStack {
            content
                .scrollContentBackground(.hidden)
                .background(HearthBackground())
                .tint(hearth.ember)
                .navigationTitle(model.volumes.isEmpty ? "Reader deliveries" : "Send to reader")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Done") { dismiss() }
                    }
                    ToolbarItem(placement: .primaryAction) {
                        Button {
                            Task { await model.refresh() }
                        } label: {
                            Label("Refresh", systemImage: "arrow.clockwise")
                        }
                        .disabled(model.isRefreshing || model.phase == .loading)
                        .accessibilityIdentifier("detail.readerDeliveryRefresh")
                    }
                }
        }
        .task { await model.load() }
    }

    @ViewBuilder
    private var content: some View {
        switch model.phase {
        case .loading:
            ProgressView()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .unsupported:
            ContentUnavailableView(
                "Reader delivery isn’t available",
                systemImage: "paperplane",
                description: Text("This Enve Library server doesn’t offer sending to readers. Update the server, then refresh.")
            )
        case .failed(let message):
            ContentUnavailableView {
                Label("Couldn’t load reader delivery", systemImage: "exclamationmark.triangle")
            } description: {
                Text(message)
            } actions: {
                Button("Try Again") { Task { await model.retry() } }
            }
        case .ready:
            Form {
                if !model.volumes.isEmpty {
                    destinationSection
                    volumeSection
                    sendSection
                }
                requestSection
            }
            .refreshable { await model.refresh() }
        }
    }

    private var destinationSection: some View {
        Section {
            let destinations = model.options?.destinations ?? []
            if destinations.isEmpty {
                Text("No KOReader inbox is set up for this account. Add one in Enve Library, then refresh.")
                    .foregroundStyle(hearth.textSecondary)
            }
            ForEach(destinations) { destination in
                let isSelected = model.destinationID == destination.id
                Button {
                    model.destinationID = destination.id
                } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(destination.label)
                                .foregroundStyle(hearth.text)
                            Text(destination.kind.title)
                                .font(.hearthUI(13))
                                .foregroundStyle(hearth.textSecondary)
                        }
                        Spacer(minLength: 0)
                        if isSelected {
                            Image(systemName: "checkmark")
                                .foregroundStyle(hearth.ember)
                                .accessibilityHidden(true)
                        }
                    }
                    .contentShape(Rectangle())
                }
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        } header: {
            Text("Reader")
        } footer: {
            if model.options?.canSend == false {
                Text("This account isn’t allowed to send files to readers.")
            } else if let destination = model.selectedDestination {
                Text(destination.kind.verification)
            }
        }
        .disabled(model.isSending)
    }

    private var volumeSection: some View {
        Section {
            if model.volumes.isEmpty {
                Text("This book isn’t in the signed-in Enve Library.")
                    .foregroundStyle(hearth.textSecondary)
            }
            ForEach(model.volumes) { volume in
                volumeRow(volume)
                if let fileID = model.chosen[volume.id], let files = model.files[volume.id], files.count > 1 {
                    Picker("File", selection: Binding(get: { fileID }, set: { model.choose($0, for: volume.id) })) {
                        ForEach(files) { file in
                            Text(file.label).tag(file.id)
                        }
                    }
                }
            }
        } header: {
            Text(model.volumes.count > 1 ? "Volumes" : "File")
        } footer: {
            if model.volumes.count > 1, let limit = model.options?.maximumItems {
                Text("Choose up to \(limit) files for one request.")
            }
        }
        .disabled(model.isSending)
    }

    private func volumeRow(_ volume: ReaderDeliveryModel.Volume) -> some View {
        let fileID = model.chosen[volume.id]
        let file = model.files[volume.id]?.first { $0.id == fileID }
        return Button {
            Task { await model.toggle(volume.id) }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: fileID == nil ? "circle" : "checkmark.circle.fill")
                    .foregroundStyle(fileID == nil ? hearth.textTertiary : hearth.ember)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(volume.title)
                        .foregroundStyle(hearth.text)
                    switch model.notes[volume.id] {
                    case .accepted(let text)?:
                        Text(text)
                            .font(.hearthUI(13))
                            .foregroundStyle(hearth.statusOK)
                    case .problem(let text)?:
                        Text(text)
                            .font(.hearthUI(13))
                            .foregroundStyle(hearth.statusError)
                    case nil:
                        if let file {
                            Text(file.label)
                                .font(.hearthUI(13))
                                .foregroundStyle(hearth.textSecondary)
                        }
                    }
                }
                Spacer(minLength: 0)
                if model.loadingVolumes.contains(volume.id) { ProgressView() }
            }
            .contentShape(Rectangle())
        }
        .disabled(fileID == nil && !model.canSelectMore)
        .accessibilityAddTraits(fileID == nil ? [] : .isSelected)
    }

    private var sendSection: some View {
        Section {
            if model.isSending {
                ProgressView("Sending request…")
            } else {
                Button(model.chosen.count > 1 ? "Send \(model.chosen.count) files" : "Send to reader") {
                    Task { await model.send() }
                }
                .disabled(!model.canSend)
                .accessibilityIdentifier("detail.readerDeliverySend")
            }
            if let error = model.sendError {
                Text(error)
                    .foregroundStyle(hearth.statusError)
            }
        }
    }

    private var requestSection: some View {
        Section {
            if model.requests.isEmpty, model.requestsError == nil {
                Text(model.volumes.count == 1 ? "Nothing has been sent from this book yet." : "Nothing has been sent from this library yet.")
                    .foregroundStyle(hearth.textSecondary)
            }
            ForEach(model.requests) { request in
                requestRow(request)
            }
            if let error = model.requestsError {
                Text(error)
                    .foregroundStyle(hearth.statusError)
            }
        } header: {
            Text(model.volumes.count == 1 ? "Requests for this book" : "Recent requests")
        } footer: {
            Text(
                model.hasOlderRequests
                    ? "Showing the latest \(EnveLibraryProvider.readerDeliveryPageLimit) requests. Refresh to check for changes."
                    : "Refresh to check for changes."
            )
        }
    }

    private func requestRow(_ request: ReaderDelivery.Request) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(request.title ?? request.filename ?? "Book \(request.bookID)")
                .font(.hearthUI(16, weight: .medium))
                .foregroundStyle(hearth.text)
            Text([request.device, request.format.uppercased()].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · "))
                .font(.hearthUI(13))
                .foregroundStyle(hearth.textSecondary)
            Label(request.state.title, systemImage: request.state.glyph)
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(color(for: request.state))
            Text(request.state.verified)
                .font(.hearthUI(13))
                .foregroundStyle(hearth.textSecondary)
            if let reason = request.reason, !reason.isEmpty {
                Text(reason)
                    .font(.hearthUI(13))
                    .foregroundStyle(hearth.textSecondary)
            }
            if !request.isFileAvailable {
                Text("This file is no longer in the library.")
                    .font(.hearthUI(13))
                    .foregroundStyle(hearth.statusWarn)
            }
            if request.canRetry || request.canCancel {
                HStack(spacing: 20) {
                    if request.canRetry {
                        Button("Try again") { Task { await model.update(request, .retry) } }
                    }
                    if request.canCancel {
                        Button("Cancel request", role: .destructive) { Task { await model.update(request, .cancel) } }
                    }
                    if model.updatingRequest == request.id {
                        ProgressView()
                            .controlSize(.small)
                    }
                }
                .buttonStyle(.borderless)
                .font(.hearthUI(14, weight: .semibold))
                .disabled(model.updatingRequest != nil)
            }
        }
        .padding(.vertical, 4)
    }

    private func color(for state: ReaderDelivery.State) -> Color {
        switch state {
        case .pending: hearth.textSecondary
        case .transferring: hearth.ember
        case .acknowledged: hearth.statusOK
        case .failed: hearth.statusError
        case .expired: hearth.statusWarn
        case .cancelled, .unrecognized: hearth.textTertiary
        }
    }
}

private extension ReaderDelivery.File {
    var label: String {
        guard let filename, !filename.isEmpty else { return format.uppercased() }
        return filename
    }
}

private extension ReaderDelivery.Destination.Kind {
    var title: String {
        switch self {
        case .koreader: "KOReader inbox"
        }
    }

    var verification: String {
        switch self {
        case .koreader:
            "Acknowledged means this KOReader told Enve Library it received the file. Enve doesn’t check that the book was added or opened on the device. Email delivery and Kobo shelf sync are managed separately in Enve Library."
        }
    }
}

extension ReaderDelivery.State {
    var title: String {
        switch self {
        case .pending: "Pending"
        case .transferring: "Transferring"
        case .acknowledged: "Acknowledged"
        case .failed: "Failed"
        case .cancelled: "Cancelled"
        case .expired: "Expired"
        case .unrecognized: "Status unavailable"
        }
    }

    var glyph: String {
        switch self {
        case .pending: "clock"
        case .transferring: "arrow.down.circle"
        case .acknowledged: "checkmark.circle"
        case .failed: "exclamationmark.triangle"
        case .cancelled: "xmark.circle"
        case .expired: "hourglass"
        case .unrecognized: "questionmark.circle"
        }
    }

    var verified: String {
        switch self {
        case .pending: "Waiting for the reader to connect. Nothing has been transferred."
        case .transferring: "The reader started downloading. Receipt isn’t confirmed yet."
        case .acknowledged: "The reader confirmed it received the file."
        case .failed: "The file didn’t reach the reader."
        case .cancelled: "Cancelled before the reader confirmed receipt."
        case .expired: "The reader didn’t collect the file in time."
        case .unrecognized: "Update Enve to see this request’s status."
        }
    }
}
#endif
