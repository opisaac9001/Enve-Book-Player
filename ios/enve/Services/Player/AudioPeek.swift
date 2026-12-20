import AVFAudio
import Foundation

@MainActor
final class AudioPeek {
    private let player: AVAudioPlayer
    private let playback: any PlaybackControlling

    init?(url: URL, playback: any PlaybackControlling) {
        guard let player = try? AVAudioPlayer(contentsOf: url), player.duration > 0 else { return nil }
        self.player = player
        self.playback = playback
    }

    var duration: TimeInterval { player.duration }
    var isPlaying: Bool { player.isPlaying }
    var position: TimeInterval {
        get { player.currentTime }
        set { player.currentTime = newValue }
    }

    func play() -> Bool {
        guard !playback.snapshot.isPlaying else { return false }
        return player.play()
    }

    func pause() {
        player.pause()
    }
}
