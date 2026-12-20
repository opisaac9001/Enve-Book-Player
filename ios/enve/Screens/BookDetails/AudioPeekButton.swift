import SwiftUI

struct AudioPeekButton: View {
    let book: Book
    let playback: PlaybackEngine
    @Environment(\.hearth) private var hearth
    @Environment(\.scenePhase) private var scenePhase
    @State private var showing = false
    @State private var sample: AudioPeek?
    @State private var position: TimeInterval = 0
    @State private var playing = false
    @State private var error: String?

    var body: some View {
        QuietButton(title: "Peek at audio", systemImage: "ear") {
            position = 0
            error = nil
            sample = playback.audioPeek(for: book)
            showing = true
        }
        .sheet(isPresented: $showing, onDismiss: {
            sample?.pause()
            sample = nil
            playing = false
        }) {
            ScrollView {
                VStack(spacing: 16) {
                    Text("Peek at the first track")
                        .font(.hearthDisplay(23))
                        .foregroundStyle(hearth.text)
                    if let sample {
                        Text("Your place and listening history stay unchanged until you track from here.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                        Slider(value: Binding(get: { position }, set: {
                            position = $0
                            sample.position = $0
                        }), in: 0...sample.duration)
                            .accessibilityLabel("Sample position")
                            .accessibilityValue(HearthFormat.clock(position))
                            .tint(hearth.ember)
                        Text("\(HearthFormat.clock(position)) / \(HearthFormat.clock(sample.duration))")
                            .monospacedDigit()
                            .foregroundStyle(hearth.text)
                        QuietButton(title: playing ? "Pause" : "Play sample", systemImage: playing ? "pause" : "play") {
                            error = nil
                            if playing {
                                sample.pause()
                                playing = false
                            } else {
                                playing = sample.play()
                                if !playing { error = "Pause any active playback before trying again." }
                            }
                        }
                        if let error { Text(error).foregroundStyle(hearth.statusError) }
                        EmberButton(title: "Track from here") {
                            sample.pause()
                            showing = false
                            playback.play(book, from: sample.position)
                        }
                    } else {
                        Text("The first audio track is unavailable on this device.")
                            .foregroundStyle(hearth.textSecondary)
                    }
                    QuietButton(title: "Discard") { showing = false }
                }
                .padding(24)
                .multilineTextAlignment(.center)
            }
            .presentationDetents([.medium, .large])
            .presentationBackground(hearth.bg)
            .task(id: playing) {
                guard playing, let sample else { return }
                while !Task.isCancelled, sample.isPlaying {
                    position = sample.position
                    try? await Task.sleep(for: .milliseconds(250))
                }
                if !Task.isCancelled { playing = false }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase != .active { sample?.pause() }
            }
            .onDisappear { sample?.pause() }
        }
    }
}
