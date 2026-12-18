#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers

struct ReaderStreamAmbienceSection: View {
    @Binding var selectedID: String?
    let volume: Double
    let onPlay: () -> Void

    private enum Selection: Hashable {
        case local(UUID), stream(UUID)
    }

    @Environment(\.hearth) private var hearth
    @State private var isAdding = false
    @State private var isImporting = false
    @State private var title = ""
    @State private var address = ""
    @State private var saveError: String?

    private var ambience: ReaderSceneAmbiencePlayer { .shared }
    private var store: ReaderStreamStore { .shared }
    private var isOnline: Bool { ReaderStreamReachability.shared.isOnline }

    var body: some View {
        let streams = store.streams
        let sounds = store.localSounds
        let current = currentSelection
        VStack(alignment: .leading, spacing: 10) {
            Overline("Your sounds")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(sounds) { sound in
                        HearthChip(title: sound.title, isSelected: current == .local(sound.id)) {
                            choose(sound.id)
                        }
                        .contextMenu {
                            Button("Remove", systemImage: "trash", role: .destructive) { removeLocal(sound) }
                        }
                        .accessibilityValue(store.isAvailable(sound) ? "On this device" : "File missing")
                        .accessibilityIdentifier("reader-ambience-local-\(sound.id)")
                    }
                    ForEach(streams) { stream in
                        HearthChip(title: stream.title, isSelected: current == .stream(stream.id)) {
                            choose(stream.id)
                        }
                        .contextMenu {
                            Button("Remove", systemImage: "trash", role: .destructive) { remove(stream) }
                        }
                        .accessibilityValue(isOnline ? "Stream" : "Stream, needs a connection")
                        .accessibilityIdentifier("reader-ambience-stream-\(stream.id)")
                    }
                    HearthChip(title: "Add file", isSelected: false) {
                        PlatformHaptics.selection()
                        saveError = nil
                        isImporting = true
                    }
                    .accessibilityIdentifier("reader-ambience-local-add")
                    HearthChip(title: "Add stream", isSelected: isAdding) {
                        PlatformHaptics.selection()
                        isAdding.toggle()
                        saveError = nil
                    }
                    .accessibilityIdentifier("reader-ambience-stream-add")
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Your sounds")

            if isAdding { addForm }

            if let saveError, !isAdding {
                Text(saveError).font(.hearthCaption).foregroundStyle(hearth.ember)
            }

            switch current {
            case .local(let id):
                if let sound = store.localSound(id: id) { localControls(sound) }
            case .stream(let id):
                if let stream = store.stream(id: id) { streamControls(stream) }
            case nil:
                if sounds.isEmpty && streams.isEmpty {
                    caption("Add an audio file to play offline, or a public stream address.")
                }
            }
        }
        .fileImporter(isPresented: $isImporting, allowedContentTypes: [.audio]) { result in
            importFile(result)
        }
    }

    private var currentSelection: Selection? {
        if let id = ambience.localSoundID { return .local(id) }
        if let id = ambience.streamID { return .stream(id) }
        guard let id = selectedID.flatMap(UUID.init(uuidString:)) else { return nil }
        if store.localSound(id: id) != nil { return .local(id) }
        return store.stream(id: id) == nil ? nil : .stream(id)
    }

    private func localControls(_ sound: ReaderLocalSound) -> some View {
        let available = store.isAvailable(sound)
        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                if ambience.localSoundID == sound.id {
                    soundButton("Stop", systemImage: "stop.fill") { ambience.stop() }
                } else {
                    soundButton("Play", systemImage: "play.fill") {
                        onPlay()
                        ambience.play(sound, from: store.fileURL(for: sound), volume: volume)
                    }
                    .disabled(!available)
                    .accessibilityIdentifier("reader-ambience-local-play")
                }
                Spacer()
            }
            caption(available ? "On this device. Plays offline." : "This file is missing. Remove it and add it again.")
        }
    }

    private func streamControls(_ stream: ReaderStreamSource) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                if ambience.streamID == stream.id {
                    soundButton("Stop", systemImage: "stop.fill") { ambience.stop() }
                } else {
                    soundButton("Play stream", systemImage: "dot.radiowaves.left.and.right") {
                        onPlay()
                        ambience.play(stream, volume: volume)
                    }
                    .disabled(!isOnline)
                }
                Spacer()
            }
            if !isOnline {
                Label("Offline. This stream needs a connection.", systemImage: "wifi.slash")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.ember)
            } else if ambience.streamID == stream.id && ambience.isStreamBuffering {
                caption("Connecting…")
            } else if ambience.streamID == nil {
                caption("Streams only play when you tap Play.")
            }
        }
    }

    private var addForm: some View {
        VStack(alignment: .leading, spacing: 8) {
            TextField("Name", text: $title)
                .accessibilityIdentifier("reader-ambience-stream-name")
            TextField("https://", text: $address)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .accessibilityLabel("Stream address")
                .accessibilityIdentifier("reader-ambience-stream-address")
            if let saveError {
                Text(saveError).font(.hearthCaption).foregroundStyle(hearth.ember)
            }
            soundButton("Save", systemImage: "plus") { save() }
                .disabled(address.isEmpty)
        }
        .font(.hearthUI(14))
        .textFieldStyle(.roundedBorder)
    }

    private func caption(_ text: String) -> some View {
        Text(text)
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func soundButton(_ title: String, systemImage: String, action: @escaping () -> Void) -> some View {
        Button {
            PlatformHaptics.selection()
            action()
        } label: {
            Label(title, systemImage: systemImage)
                .font(.hearthUI(14, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .padding(.horizontal, 14)
                .frame(minHeight: 44)
                .background(hearth.bgElevated, in: Capsule())
                .overlay { Capsule().strokeBorder(hearth.hairline, lineWidth: 1) }
        }
        .buttonStyle(PressableStyle())
    }

    private func choose(_ next: UUID) {
        PlatformHaptics.selection()
        selectedID = next.uuidString
        saveError = nil
        ambience.clearError()
    }

    private func save() {
        do {
            selectedID = try store.add(title: title, address: address).id.uuidString
            title = ""
            address = ""
            saveError = nil
            isAdding = false
        } catch {
            saveError = error.localizedDescription
        }
    }

    private func importFile(_ result: Result<URL, Error>) {
        do {
            selectedID = try store.importLocalSound(from: result.get()).id.uuidString
            saveError = nil
        } catch let error as ReaderStreamStore.SaveError {
            saveError = error.localizedDescription
        } catch {
            saveError = ReaderStreamStore.SaveError.copyFailed.localizedDescription
        }
    }

    private func remove(_ stream: ReaderStreamSource) {
        do {
            try store.remove(id: stream.id)
            if ambience.streamID == stream.id { ambience.stop() }
            if selectedID == stream.id.uuidString { selectedID = nil }
        } catch {
            saveError = error.localizedDescription
        }
    }

    private func removeLocal(_ sound: ReaderLocalSound) {
        do {
            try store.removeLocalSound(id: sound.id)
            if ambience.localSoundID == sound.id { ambience.stop() }
            if selectedID == sound.id.uuidString { selectedID = nil }
        } catch {
            saveError = error.localizedDescription
        }
    }
}
#endif
