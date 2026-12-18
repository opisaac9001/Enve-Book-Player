#if os(iOS)
import PhotosUI
import SwiftUI

struct StoryNearbyScreen: View {
    let session: ProfileSession

    private enum Mode { case send, receive }

    private struct Received {
        let data: Data
        let summary: String
    }

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(ProfileSwitchCoordinator.self) private var profiles

    @State private var mode: Mode?
    @State private var library: StoryArchive?
    @State private var selected = Set<String>()
    @State private var includeNotes = false
    @State private var confirmingNotes = false
    @State private var offer: StoryNearbyOffer?
    @State private var download: StoryNearbyDownload?
    @State private var received: Received?
    @State private var pastedCode = ""
    @State private var scanImage: PhotosPickerItem?
    @State private var operation: Task<Void, Never>?
    @State private var message: String?
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    header
                    switch mode {
                    case nil: modeChoice
                    case .send: sendContent
                    case .receive: receiveContent
                    }
                    if let message {
                        Text(message)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("story-nearby-message")
                    }
                    if let error { SourcesErrorText(message: error) }
                }
                .padding(24)
            }
            .scrollIndicators(.hidden)
            .background(HearthBackground())
            .accessibilityIdentifier("story-nearby-screen")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                        .foregroundStyle(hearth.ember)
                }
            }
        }
        .alert("Include your notes?", isPresented: $confirmingNotes) {
            Button("Include notes") { includeNotes = true }
            Button("Leave notes out", role: .cancel) { includeNotes = false }
        } message: {
            Text("Notes you wrote in the selected stories will be readable on the other device. Bookmarks and highlights with note text are only sent when notes are included.")
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { stopAll() }
        }
        .onChange(of: scanImage) { _, item in
            guard let item else { return }
            scanImage = nil
            run {
                guard let data = try await item.loadTransferable(type: Data.self) else { throw StoryNearbyError.invalidCode }
                let messages = await Task.detached(priority: .userInitiated) { ListeningPositionQRCode.messages(inImageData: data) }.value
                guard let code = messages.lazy.compactMap(StoryNearbyCode.init(text:)).first else { throw StoryNearbyError.invalidCode }
                try await receive(code)
            }
        }
        .onChange(of: message) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
        .onChange(of: error) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
        .onDisappear(perform: stopAll)
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 14) {
            Overline("Web stories")
            Text("Share nearby")
                .font(.hearthDisplay(26))
                .foregroundStyle(hearth.text)
                .accessibilityAddTraits(.isHeader)
            Text("Send stories directly to Enve on another device on the same Wi-Fi network. The transfer is encrypted and nothing changes until the receiving device approves it.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var modeChoice: some View {
        SourcesCard {
            EmberButton(title: "Send stories", systemImage: "qrcode", tint: nil) {
                mode = .send
                loadLibrary()
            }
            .accessibilityIdentifier("story-nearby-send")
            QuietButton(title: "Receive stories", systemImage: "qrcode.viewfinder") { mode = .receive }
                .accessibilityIdentifier("story-nearby-receive")
        }
    }

    @ViewBuilder
    private var sendContent: some View {
        if let offer {
            offerContent(offer)
        } else if let library {
            selectionContent(library)
        } else if operation != nil {
            ProgressView()
                .frame(maxWidth: .infinity)
                .accessibilityLabel("Preparing your stories")
        }
    }

    private func selectionContent(_ library: StoryArchive) -> some View {
        let notes = library.books.contains { selected.contains($0.id) && StoryNearbySelection.hasNotes($0) }
        return VStack(alignment: .leading, spacing: 18) {
            SourcesCard {
                HStack {
                    Overline("\(selected.count) of \(library.books.count) selected")
                    Spacer()
                    Button(selected.count == library.books.count ? "Select none" : "Select all") {
                        selected = selected.count == library.books.count ? [] : Set(library.books.map(\.id))
                    }
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.ember)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                    .accessibilityIdentifier("story-nearby-select-all")
                }
                ForEach(library.books, id: \.id) { story in
                    SourcesToggleRow(title: story.title, subtitle: subtitle(story), isOn: Binding(
                        get: { selected.contains(story.id) },
                        set: { if $0 { selected.insert(story.id) } else { selected.remove(story.id) } }
                    ))
                }
            }
            if notes {
                SourcesCard {
                    SourcesToggleRow(title: "Include notes", subtitle: "Off by default. Asks for confirmation before notes are added.",
                                     isOn: Binding(get: { includeNotes }, set: { if $0 { confirmingNotes = true } else { includeNotes = false } }))
                        .accessibilityIdentifier("story-nearby-include-notes")
                }
            }
            Text("Both devices must be on the same Wi-Fi network. The code works for three minutes.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            EmberButton(title: "Show QR code", systemImage: "qrcode", tint: nil) { beginOffer(library, notes: notes && includeNotes) }
                .disabled(selected.isEmpty || operation != nil)
                .accessibilityIdentifier("story-nearby-show-code")
        }
    }

    private func offerContent(_ offer: StoryNearbyOffer) -> some View {
        SourcesCard {
            switch offer.status {
            case .waiting:
                if let code = offer.code, let image = ListeningPositionQRCode.image(for: code.text) {
                    Image(uiImage: image)
                        .interpolation(.none)
                        .resizable()
                        .scaledToFit()
                        .frame(maxWidth: 240)
                        .frame(maxWidth: .infinity)
                        .accessibilityLabel("One-time story transfer QR code")
                }
                Text("On your other device, open Share nearby, choose Receive stories and scan this code. It expires in three minutes.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            case .sending(let fraction):
                ProgressView(value: fraction) { Text("Sending stories") }
                    .tint(hearth.ember)
                    .accessibilityValue("\(Int(fraction * 100)) percent")
            case .sent:
                Text("Stories sent. Review and approve them on the other device.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
            case .ended:
                Text("The transfer ended. Start again to show a new code.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
            }
            QuietButton(title: offerIsActive(offer) ? "Cancel transfer" : "Start again", systemImage: nil) {
                offer.close()
                self.offer = nil
            }
            .accessibilityIdentifier("story-nearby-cancel-offer")
        }
    }

    private func offerIsActive(_ offer: StoryNearbyOffer) -> Bool {
        offer.status != .sent && offer.status != .ended
    }

    private func subtitle(_ story: PortableStory) -> String {
        let chapters = story.chapters.count == 1 ? "1 chapter" : "\(story.chapters.count) chapters"
        return story.author.isEmpty ? chapters : "\(story.author) · \(chapters)"
    }

    private func loadLibrary() {
        run {
            let data = try await StoryTransfer(session: session).export()
            let archive = try await Task.detached(priority: .userInitiated) { try StoryArchiveCodec.decode(data) }.value
            try authorize()
            guard !archive.books.isEmpty else {
                mode = nil
                message = "There are no saved web stories to send."
                return
            }
            selected = archive.books.count == 1 ? [archive.books[0].id] : []
            includeNotes = false
            library = archive
        }
    }

    private func beginOffer(_ library: StoryArchive, notes: Bool) {
        let ids = selected
        run {
            let payload = try await Task.detached(priority: .userInitiated) {
                try StoryNearbySelection.payload(from: library, books: ids, includeNotes: notes)
            }.value
            try authorize()
            let outgoing = try await StoryNearbyOffer.start(payload: payload)
            do {
                try authorize()
                offer = outgoing
            } catch {
                outgoing.close()
                throw error
            }
        }
    }

    @ViewBuilder
    private var receiveContent: some View {
        if let received {
            approvalContent(received)
        } else if let download, operation != nil {
            SourcesCard {
                ProgressView(value: download.progress) { Text("Receiving stories") }
                    .tint(hearth.ember)
                    .accessibilityValue("\(Int(download.progress * 100)) percent")
                QuietButton(title: "Cancel transfer", systemImage: nil) { operation?.cancel() }
                .accessibilityIdentifier("story-nearby-cancel-receive")
            }
        } else {
            scanContent
        }
    }

    private var scanContent: some View {
        SourcesCard {
            if ListeningPositionCameraScanner.isSupported, operation == nil {
                ListeningPositionCameraScanner { text in
                    guard operation == nil, received == nil, let code = StoryNearbyCode(text: text) else { return }
                    run { try await receive(code) }
                }
                .frame(height: 260)
                .clipShape(.rect(cornerRadius: 14))
                .accessibilityLabel("Camera viewfinder for the story transfer code")
            }
            PhotosPicker(selection: $scanImage, matching: .images) {
                Label("Choose QR image", systemImage: "photo")
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .font(.hearthBody)
            .foregroundStyle(hearth.ember)
            .accessibilityIdentifier("story-nearby-image")
            SourcesField(label: "Transfer code", text: $pastedCode, placeholder: "enve-stories:1:…")
                .accessibilityIdentifier("story-nearby-code-field")
            let controls = dynamicTypeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
                : AnyLayout(HStackLayout(spacing: 12))
            controls {
                PasteButton(payloadType: String.self) { values in
                    pastedCode = values.first ?? ""
                }
                .labelStyle(.titleAndIcon)
                .buttonBorderShape(.capsule)
                .tint(hearth.ember)
                QuietButton(title: "Connect", systemImage: nil) {
                    guard let code = StoryNearbyCode(text: pastedCode) else {
                        error = StoryNearbyError.invalidCode.localizedDescription
                        return
                    }
                    run { try await receive(code) }
                }
                .disabled(pastedCode.isEmpty || operation != nil)
                .accessibilityIdentifier("story-nearby-connect")
            }
            if download != nil, operation == nil {
                QuietButton(title: "Try again", systemImage: "arrow.clockwise") {
                    guard let code = download?.code else { return }
                    run { try await receive(code) }
                }
                .accessibilityHint("Reconnects to the same code and continues from the verified part")
                .accessibilityIdentifier("story-nearby-retry")
            }
            Text("Scan the code shown by Enve on your other device. Both devices must be on the same Wi-Fi network.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func approvalContent(_ received: Received) -> some View {
        VStack(alignment: .leading, spacing: 18) {
            SourcesCard {
                Overline("Ready to merge")
                    .accessibilityAddTraits(.isHeader)
                Text(received.summary)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("story-nearby-summary")
                Text("Matching stories, chapters, progress, bookmarks, highlights and notes in this library will be merged. Only accept stories from devices you trust.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            EmberButton(title: "Merge into library", systemImage: "square.and.arrow.down", tint: nil) {
                let data = received.data
                run {
                    guard !session.sync.isEbookReaderOpen else { throw StoryTransferError.busy }
                    try authorize()
                    message = try await StoryTransfer(session: session).restore(data)
                    self.received = nil
                    download = nil
                }
            }
            .disabled(operation != nil)
            .accessibilityIdentifier("story-nearby-merge")
            QuietButton(title: "Discard", systemImage: nil) {
                self.received = nil
                download = nil
                message = "Nothing was changed."
            }
            .disabled(operation != nil)
            .accessibilityIdentifier("story-nearby-discard")
        }
    }

    private func receive(_ code: StoryNearbyCode) async throws {
        let current = download.flatMap { $0.code == code ? $0 : nil } ?? StoryNearbyDownload(code: code)
        download = current
        pastedCode = ""
        let data = try await current.receive()
        let summary = try await Task.detached(priority: .userInitiated) { try StoryTransfer.preview(data) }.value
        try authorize()
        received = Received(data: data, summary: summary)
    }

    private func authorize() throws {
        try Task.checkCancellation()
        try profiles.authorizeChanges(in: session)
    }

    private func stopAll() {
        operation?.cancel()
        offer?.close()
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        error = nil
        message = nil
        operation = Task {
            defer { operation = nil }
            do {
                try authorize()
                try await action()
            } catch is CancellationError {
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}
#endif
